package com.glassrec.app

import android.annotation.SuppressLint
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/** Sumber suara yang direkam. */
enum class AudioMode(val label: String) {
    NONE("Tanpa suara"),
    INTERNAL("Suara aplikasi"),
    MIC("Mikrofon"),
    INTERNAL_AND_MIC("Aplikasi + Mikrofon")
}

data class RecordConfig(
    val width: Int,
    val height: Int,
    val dpi: Int,
    val fps: Int = 30,
    val videoBitrate: Int = 8_000_000,
    val audioMode: AudioMode = AudioMode.INTERNAL,
    val internalGain: Float = 1.0f,
    val micGain: Float = 1.0f
)

/**
 * Perekam layar: MediaProjection -> VirtualDisplay -> encoder H.264,
 * audio internal (AudioPlaybackCapture) dan/atau mikrofon -> mixer -> encoder AAC,
 * lalu digabung oleh MediaMuxer ke file descriptor.
 */
class ScreenRecorderEngine(
    private val projection: MediaProjection,
    private val config: RecordConfig,
    private val output: FileDescriptor,
    private val onError: (Throwable) -> Unit,
    private val onProjectionStopped: () -> Unit
) {
    companion object {
        private const val SAMPLE_RATE = 44_100
        private const val FRAMES_PER_CHUNK = 1024
        private const val MIME_VIDEO = MediaFormat.MIMETYPE_VIDEO_AVC
        private const val MIME_AUDIO = MediaFormat.MIMETYPE_AUDIO_AAC
    }

    @Volatile var micMuted = false
    @Volatile var internalMuted = false

    @Volatile private var running = false
    @Volatile private var failed = false

    private var muxer: MediaMuxer? = null
    private var videoEncoder: MediaCodec? = null
    private var audioEncoder: MediaCodec? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var internalRecord: AudioRecord? = null
    private var micRecord: AudioRecord? = null
    private var videoThread: Thread? = null
    private var audioThread: Thread? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            onProjectionStopped()
        }
    }

    // ---------- muxer ----------
    private val muxLock = Any()
    private var videoTrack = -1
    private var audioTrack = -1
    private var muxerStarted = false
    private var expectAudio = false

    private class Pending(val isVideo: Boolean, val data: ByteBuffer, val info: MediaCodec.BufferInfo)

    private val pending = ArrayList<Pending>()

    // ---------- timeline & pause ----------
    private val pauseLock = Any()
    private val pauses = ArrayList<LongArray>() // [startUs, endUs]; endUs = Long.MAX_VALUE bila sedang jeda
    private var startUs = 0L
    @Volatile private var paused = false
    private var lastVideoPts = 0L

    private fun nowUs() = System.nanoTime() / 1000

    /** Ubah waktu jam dinding menjadi waktu video (tanpa durasi jeda). -1 bila [drop] dan berada saat jeda. */
    private fun timeline(tUs: Long, drop: Boolean): Long = synchronized(pauseLock) {
        var offset = 0L
        for (p in pauses) {
            if (tUs >= p[0] && tUs < p[1]) {
                return if (drop) -1 else max(0, p[0] - startUs - offset)
            }
            if (tUs >= p[1]) offset += p[1] - p[0]
        }
        max(0, tUs - startUs - offset)
    }

    fun pause() {
        synchronized(pauseLock) {
            if (!running || paused) return
            pauses.add(longArrayOf(nowUs(), Long.MAX_VALUE))
            paused = true
        }
    }

    fun resume() {
        synchronized(pauseLock) {
            if (!running || !paused) return
            pauses.last()[1] = nowUs()
            paused = false
        }
    }

    val isPaused get() = paused

    // ---------- start ----------
    @SuppressLint("MissingPermission")
    fun start() {
        try {
            doStart()
        } catch (t: Throwable) {
            cleanup()
            throw t
        }
    }

    @SuppressLint("MissingPermission")
    private fun doStart() {
        startUs = nowUs()

        // Audio: siapkan dulu supaya tahu apakah track audio akan ada.
        val wantInternal = config.audioMode == AudioMode.INTERNAL || config.audioMode == AudioMode.INTERNAL_AND_MIC
        val wantMic = config.audioMode == AudioMode.MIC || config.audioMode == AudioMode.INTERNAL_AND_MIC
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val recBuf = max(minBuf, FRAMES_PER_CHUNK * 4) * 4

        if (wantInternal) {
            // Android 14+: callback wajib didaftarkan sebelum VirtualDisplay dibuat (dilakukan di bawah),
            // tetapi AudioRecord juga memerlukan projection yang valid.
            val capture = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            val fmt = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()
            val rec = AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(capture)
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(recBuf)
                .build()
            if (rec.state == AudioRecord.STATE_INITIALIZED) internalRecord = rec else rec.release()
        }
        if (wantMic) {
            val monoMin = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(
                MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                max(monoMin, FRAMES_PER_CHUNK * 2) * 4
            )
            if (rec.state == AudioRecord.STATE_INITIALIZED) micRecord = rec else rec.release()
        }
        expectAudio = internalRecord != null || micRecord != null

        if (expectAudio) {
            val af = MediaFormat.createAudioFormat(MIME_AUDIO, SAMPLE_RATE, 2).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
            }
            audioEncoder = MediaCodec.createEncoderByType(MIME_AUDIO).also {
                it.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                it.start()
            }
        }

        // Video
        val vf = MediaFormat.createVideoFormat(MIME_VIDEO, config.width, config.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, config.videoBitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, config.fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            // Ulangi frame terakhir saat layar diam supaya video tidak "membeku" dan audio tetap sinkron.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 200_000L)
        }
        val venc = MediaCodec.createEncoderByType(MIME_VIDEO)
        venc.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = venc.createInputSurface()
        venc.start()
        videoEncoder = venc

        muxer = MediaMuxer(output, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        projection.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))
        virtualDisplay = projection.createVirtualDisplay(
            "GlassRec",
            config.width, config.height, config.dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            surface, null, null
        )

        running = true
        videoThread = Thread({ videoLoop() }, "glassrec-video").also { it.start() }
        if (expectAudio) {
            audioThread = Thread({ audioLoop() }, "glassrec-audio").also { it.start() }
        }
    }

    // ---------- video ----------
    private fun videoLoop() {
        val enc = videoEncoder ?: return
        val info = MediaCodec.BufferInfo()
        try {
            while (true) {
                val idx = enc.dequeueOutputBuffer(info, 10_000)
                when {
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> onFormat(true, enc.outputFormat)
                    idx >= 0 -> {
                        val buf = enc.getOutputBuffer(idx)
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (buf != null && info.size > 0) {
                            val pts = timeline(info.presentationTimeUs, drop = true)
                            if (pts >= 0) {
                                lastVideoPts = max(pts, lastVideoPts + if (lastVideoPts == 0L && pts == 0L) 0 else 1)
                                info.presentationTimeUs = lastVideoPts
                                writeSample(true, buf, info)
                            }
                        }
                        enc.releaseOutputBuffer(idx, false)
                        if (eos) break
                    }
                }
            }
        } catch (t: Throwable) {
            fail(t)
        }
    }

    // ---------- audio ----------
    private fun readFully(rec: AudioRecord, dst: ShortArray, count: Int): Boolean {
        var off = 0
        while (off < count) {
            val n = rec.read(dst, off, count - off)
            if (n < 0) return false
            off += n
        }
        return true
    }

    private fun clamp(v: Int): Short = when {
        v > Short.MAX_VALUE -> Short.MAX_VALUE
        v < Short.MIN_VALUE -> Short.MIN_VALUE
        else -> v.toShort()
    }

    private fun audioLoop() {
        val enc = audioEncoder ?: return
        val internal = internalRecord
        val mic = micRecord
        val stereoIn = ShortArray(FRAMES_PER_CHUNK * 2)
        val monoIn = ShortArray(FRAMES_PER_CHUNK)
        val mixed = ShortArray(FRAMES_PER_CHUNK * 2)
        val info = MediaCodec.BufferInfo()
        val chunkUs = FRAMES_PER_CHUNK * 1_000_000L / SAMPLE_RATE

        var anchorUs = -1L
        var framesSince = 0L
        var lastEndUs = 0L

        try {
            internal?.startRecording()
            mic?.startRecording()

            while (running && !failed) {
                var ok = true
                if (internal != null) ok = readFully(internal, stereoIn, stereoIn.size)
                if (ok && mic != null) ok = readFully(mic, monoIn, monoIn.size)
                if (!ok) break

                if (paused) {
                    anchorUs = -1L
                    continue
                }

                if (anchorUs < 0) {
                    anchorUs = max(timeline(nowUs() - chunkUs, drop = false), lastEndUs)
                    framesSince = 0
                }
                val pts = anchorUs + framesSince * 1_000_000L / SAMPLE_RATE
                framesSince += FRAMES_PER_CHUNK
                lastEndUs = pts + chunkUs

                val ig = if (internalMuted) 0f else config.internalGain
                val mg = if (micMuted) 0f else config.micGain
                for (i in 0 until FRAMES_PER_CHUNK) {
                    var l = 0
                    var r = 0
                    if (internal != null) {
                        l += (stereoIn[2 * i] * ig).toInt()
                        r += (stereoIn[2 * i + 1] * ig).toInt()
                    }
                    if (mic != null) {
                        val m = (monoIn[i] * mg).toInt()
                        l += m
                        r += m
                    }
                    mixed[2 * i] = clamp(l)
                    mixed[2 * i + 1] = clamp(r)
                }

                queueAudio(enc, mixed, pts, 0)
                drainAudio(enc, info, false)
            }

            // Akhiri stream audio.
            queueAudio(enc, null, lastEndUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drainAudio(enc, info, true)
        } catch (t: Throwable) {
            fail(t)
        } finally {
            try { internal?.stop() } catch (_: Throwable) {}
            try { mic?.stop() } catch (_: Throwable) {}
        }
    }

    private fun queueAudio(enc: MediaCodec, data: ShortArray?, ptsUs: Long, flags: Int) {
        var tries = 0
        while (tries < 50) {
            val idx = enc.dequeueInputBuffer(10_000)
            if (idx >= 0) {
                val buf = enc.getInputBuffer(idx)!!
                buf.clear()
                var size = 0
                if (data != null) {
                    buf.order(ByteOrder.LITTLE_ENDIAN)
                    buf.asShortBuffer().put(data)
                    size = data.size * 2
                }
                enc.queueInputBuffer(idx, 0, size, ptsUs, flags)
                return
            }
            tries++
        }
    }

    private fun drainAudio(enc: MediaCodec, info: MediaCodec.BufferInfo, untilEos: Boolean) {
        var guard = 0
        while (true) {
            val idx = enc.dequeueOutputBuffer(info, if (untilEos) 10_000 else 0)
            when {
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> onFormat(false, enc.outputFormat)
                idx >= 0 -> {
                    val buf = enc.getOutputBuffer(idx)
                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (buf != null && info.size > 0) writeSample(false, buf, info)
                    enc.releaseOutputBuffer(idx, false)
                    if (eos) return
                }
                else -> {
                    if (!untilEos) return
                    if (++guard > 300) return // ~3 detik tanpa output, menyerah
                }
            }
        }
    }

    // ---------- muxer helpers ----------
    private fun onFormat(isVideo: Boolean, format: MediaFormat) {
        synchronized(muxLock) {
            val m = muxer ?: return
            if (isVideo) videoTrack = m.addTrack(format) else audioTrack = m.addTrack(format)
            if (videoTrack >= 0 && (!expectAudio || audioTrack >= 0)) {
                m.start()
                muxerStarted = true
                for (p in pending) writeNow(p.isVideo, p.data, p.info)
                pending.clear()
            }
        }
    }

    private fun writeNow(isVideo: Boolean, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        val m = muxer ?: return
        buf.position(info.offset)
        buf.limit(info.offset + info.size)
        m.writeSampleData(if (isVideo) videoTrack else audioTrack, buf, info)
    }

    private fun writeSample(isVideo: Boolean, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        synchronized(muxLock) {
            if (muxerStarted) {
                writeNow(isVideo, buf, info)
            } else {
                // Track lain belum siap: simpan salinannya dulu.
                buf.position(info.offset)
                buf.limit(info.offset + info.size)
                val copy = ByteBuffer.allocate(info.size)
                copy.put(buf)
                copy.flip()
                val i = MediaCodec.BufferInfo()
                i.set(0, info.size, info.presentationTimeUs, info.flags)
                pending.add(Pending(isVideo, copy, i))
            }
        }
    }

    private fun fail(t: Throwable) {
        if (failed) return
        failed = true
        onError(t)
    }

    // ---------- stop ----------
    fun stop() {
        if (!running && videoEncoder == null) return
        // Tutup periode jeda yang masih terbuka agar timeline konsisten.
        synchronized(pauseLock) {
            if (paused) {
                pauses.last()[1] = nowUs()
                paused = false
            }
        }
        running = false
        try { audioThread?.join(4000) } catch (_: InterruptedException) {}

        try { virtualDisplay?.release() } catch (_: Throwable) {}
        virtualDisplay = null
        try { videoEncoder?.signalEndOfInputStream() } catch (_: Throwable) {}
        try { videoThread?.join(4000) } catch (_: InterruptedException) {}

        cleanup()
    }

    private fun cleanup() {
        running = false
        try { projection.unregisterCallback(projectionCallback) } catch (_: Throwable) {}
        try { virtualDisplay?.release() } catch (_: Throwable) {}
        virtualDisplay = null
        try { videoEncoder?.stop() } catch (_: Throwable) {}
        try { videoEncoder?.release() } catch (_: Throwable) {}
        videoEncoder = null
        try { audioEncoder?.stop() } catch (_: Throwable) {}
        try { audioEncoder?.release() } catch (_: Throwable) {}
        audioEncoder = null
        try { internalRecord?.release() } catch (_: Throwable) {}
        try { micRecord?.release() } catch (_: Throwable) {}
        internalRecord = null
        micRecord = null
        synchronized(muxLock) {
            if (muxerStarted) {
                try { muxer?.stop() } catch (_: Throwable) {}
            }
            try { muxer?.release() } catch (_: Throwable) {}
            muxer = null
            muxerStarted = false
            pending.clear()
        }
    }
}
