package com.glassrec.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.LifecycleService
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class RecStatus { IDLE, RECORDING, PAUSED }

data class RecState(
    val status: RecStatus = RecStatus.IDLE,
    val elapsedMs: Long = 0,
    val micMuted: Boolean = false,
    val hasMic: Boolean = false,
    /** Naik setiap kali satu rekaman selesai disimpan, dipakai UI untuk memuat ulang daftar. */
    val savedCount: Int = 0
)

class RecorderService : LifecycleService() {

    companion object {
        const val ACTION_START = "com.glassrec.app.START"
        const val ACTION_PAUSE_RESUME = "com.glassrec.app.PAUSE_RESUME"
        const val ACTION_STOP = "com.glassrec.app.STOP"
        const val ACTION_TOGGLE_MIC = "com.glassrec.app.TOGGLE_MIC"
        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"
        private const val CHANNEL_ID = "glassrec_recording"
        private const val NOTIF_ID = 42

        val state = MutableStateFlow(RecState())

        fun startIntent(ctx: Context, resultCode: Int, data: Intent): Intent =
            Intent(ctx, RecorderService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_CODE, resultCode)
                .putExtra(EXTRA_DATA, data)

        fun actionIntent(ctx: Context, action: String): Intent =
            Intent(ctx, RecorderService::class.java).setAction(action)
    }

    private val main = Handler(Looper.getMainLooper())
    private var engine: ScreenRecorderEngine? = null
    private var projection: MediaProjection? = null
    private var pfd: ParcelFileDescriptor? = null
    private var outUri: Uri? = null
    private var overlay: OverlayController? = null
    private var faceCam: FaceCamOverlay? = null
    private var hasMic = false
    private var stopping = false

    // Penghitung waktu (tanpa durasi jeda)
    private var accumulatedMs = 0L
    private var segmentStart = 0L

    private val ticker = object : Runnable {
        override fun run() {
            publish()
            main.postDelayed(this, 500)
        }
    }

    override fun onBind(intent: Intent): IBinder? = super.onBind(intent)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> {
                val code = intent.getIntExtra(EXTRA_CODE, 0)
                val data = IntentCompat.getParcelableExtra(intent, EXTRA_DATA, Intent::class.java)
                if (data == null) {
                    fallbackStop()
                } else {
                    startRecording(code, data)
                }
            }
            ACTION_PAUSE_RESUME -> togglePause()
            ACTION_TOGGLE_MIC -> toggleMic()
            ACTION_STOP -> stopRecording(null)
            else -> if (engine == null) fallbackStop()
        }
        return START_NOT_STICKY
    }

    private fun granted(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    /** Dipanggil bila service dinyalakan tanpa rekaman: tetap harus memenuhi kontrak foreground service. */
    private fun fallbackStop() {
        stopSelf()
    }

    // ---------------------------------------------------------------- start

    private fun startRecording(code: Int, data: Intent) {
        if (engine != null) return
        val prefs = Prefs(this)

        var mode = prefs.audioMode
        val micAllowed = granted(Manifest.permission.RECORD_AUDIO)
        if (!micAllowed) mode = AudioMode.NONE
        val useCam = prefs.facecam && granted(Manifest.permission.CAMERA) && Settings.canDrawOverlays(this)

        createChannel()
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (mode != AudioMode.NONE) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (useCam) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        try {
            startForeground(NOTIF_ID, buildNotification(RecStatus.RECORDING), type)
        } catch (t: Throwable) {
            toast("Tidak bisa memulai layanan perekam: ${t.message}")
            fallbackStop()
            return
        }

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val proj = try {
            mpm.getMediaProjection(code, data)
        } catch (t: Throwable) {
            null
        }
        if (proj == null) {
            toast("Izin rekam layar ditolak")
            finishService()
            return
        }
        projection = proj

        // Ukuran layar -> kelipatan 16 agar aman untuk encoder.
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(dm)
        val scale = prefs.scale / 100f
        val w = ((dm.widthPixels * scale).toInt() / 16 * 16).coerceAtLeast(16)
        val h = ((dm.heightPixels * scale).toInt() / 16 * 16).coerceAtLeast(16)

        val config = RecordConfig(
            width = w, height = h, dpi = dm.densityDpi,
            fps = prefs.fps,
            videoBitrate = prefs.bitrateMbps * 1_000_000,
            audioMode = mode
        )

        val target = createOutput()
        if (target == null) {
            toast("Gagal membuat file rekaman")
            finishService()
            return
        }
        outUri = target.first
        pfd = target.second

        val eng = ScreenRecorderEngine(
            projection = proj,
            config = config,
            output = target.second.fileDescriptor,
            onError = { t -> main.post { toast("Rekaman berhenti: ${t.message}"); stopRecording(t) } },
            onProjectionStopped = { main.post { stopRecording(null) } }
        )
        try {
            eng.start()
        } catch (t: Throwable) {
            toast("Gagal memulai rekaman: ${t.message}")
            discardOutput()
            finishService()
            return
        }
        engine = eng
        hasMic = mode == AudioMode.MIC || mode == AudioMode.INTERNAL_AND_MIC

        accumulatedMs = 0
        segmentStart = SystemClock.elapsedRealtime()

        if (prefs.overlay && Settings.canDrawOverlays(this)) {
            overlay = OverlayController(
                this,
                onPauseResume = { togglePause() },
                onToggleMic = { toggleMic() },
                onStop = { stopRecording(null) }
            ).also { it.show() }
        }
        if (useCam) {
            faceCam = FaceCamOverlay(this, this).also { it.show() }
        }

        publish()
        main.post(ticker)
    }

    // ---------------------------------------------------------------- kontrol

    private fun togglePause() {
        val eng = engine ?: return
        if (eng.isPaused) {
            eng.resume()
            segmentStart = SystemClock.elapsedRealtime()
        } else {
            eng.pause()
            accumulatedMs += SystemClock.elapsedRealtime() - segmentStart
        }
        publish()
        updateNotification()
    }

    private fun toggleMic() {
        val eng = engine ?: return
        eng.micMuted = !eng.micMuted
        publish()
    }

    private fun elapsed(): Long {
        val eng = engine ?: return accumulatedMs
        return if (eng.isPaused) accumulatedMs else accumulatedMs + SystemClock.elapsedRealtime() - segmentStart
    }

    private fun publish() {
        val eng = engine
        val status = when {
            eng == null -> RecStatus.IDLE
            eng.isPaused -> RecStatus.PAUSED
            else -> RecStatus.RECORDING
        }
        val muted = eng?.micMuted ?: false
        val el = elapsed()
        state.value = state.value.copy(status = status, elapsedMs = el, micMuted = muted, hasMic = hasMic)
        overlay?.update(status == RecStatus.PAUSED, el, muted, hasMic)
    }

    // ---------------------------------------------------------------- stop

    private fun stopRecording(error: Throwable?) {
        val eng = engine
        if (eng == null || stopping) return
        stopping = true
        main.removeCallbacks(ticker)
        overlay?.hide(); overlay = null
        faceCam?.hide(); faceCam = null

        // Menutup encoder/muxer bisa makan beberapa detik: lakukan di thread terpisah.
        Thread({
            try { eng.stop() } catch (_: Throwable) {}
            main.post { finalizeOutput(); finishService() }
        }, "glassrec-stop").start()
    }

    private fun finalizeOutput() {
        runCatching { pfd?.close() }
        pfd = null
        val uri = outUri
        outUri = null
        if (uri != null) {
            val size = runCatching {
                contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
            }.getOrDefault(0L)
            if (size <= 0L) {
                runCatching { contentResolver.delete(uri, null, null) }
                toast("Rekaman terlalu singkat, tidak disimpan")
            } else {
                val v = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                runCatching { contentResolver.update(uri, v, null, null) }
                toast("Rekaman disimpan di Movies/GlassRec")
                state.value = state.value.copy(savedCount = state.value.savedCount + 1)
            }
        }
    }

    private fun discardOutput() {
        runCatching { pfd?.close() }
        pfd = null
        outUri?.let { runCatching { contentResolver.delete(it, null, null) } }
        outUri = null
    }

    private fun finishService() {
        engine = null
        runCatching { projection?.stop() }
        projection = null
        stopping = false
        hasMic = false
        accumulatedMs = 0
        state.value = state.value.copy(status = RecStatus.IDLE, elapsedMs = 0, micMuted = false, hasMic = false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        main.removeCallbacks(ticker)
        overlay?.hide(); overlay = null
        faceCam?.hide(); faceCam = null
        engine?.let { e ->
            // Service dimatikan sistem saat rekaman berjalan: tutup file dengan rapi.
            runCatching { e.stop() }
            finalizeOutput()
            runCatching { projection?.stop() }
            engine = null
            state.value = state.value.copy(status = RecStatus.IDLE, elapsedMs = 0)
        }
        super.onDestroy()
    }

    // ---------------------------------------------------------------- output

    private fun createOutput(): Pair<Uri, ParcelFileDescriptor>? {
        val name = "GlassRec_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/GlassRec")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        val p = try {
            contentResolver.openFileDescriptor(uri, "rw")
        } catch (_: Throwable) {
            null
        }
        if (p == null) {
            runCatching { contentResolver.delete(uri, null, null) }
            return null
        }
        return uri to p
    }

    // ---------------------------------------------------------------- notifikasi

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Perekaman layar", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun pending(action: String, req: Int): PendingIntent =
        PendingIntent.getService(
            this, req, actionIntent(this, action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun buildNotification(status: RecStatus): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val paused = status == RecStatus.PAUSED
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_record)
            .setContentTitle(if (paused) "Rekaman dijeda" else "Sedang merekam layar")
            .setContentText("GlassRec")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                if (paused) R.drawable.ic_play else R.drawable.ic_pause,
                if (paused) "Lanjut" else "Jeda",
                pending(ACTION_PAUSE_RESUME, 1)
            )
            .addAction(R.drawable.ic_stop, "Stop", pending(ACTION_STOP, 2))
            .build()
    }

    private fun updateNotification() {
        val status = if (engine?.isPaused == true) RecStatus.PAUSED else RecStatus.RECORDING
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(status))
    }

    private fun toast(msg: String) {
        Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show()
    }
}
