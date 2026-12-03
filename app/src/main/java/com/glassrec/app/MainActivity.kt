package com.glassrec.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {

    private var recordings by mutableStateOf<List<Recording>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val prefs = Prefs(this)

        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Ink, onPrimary = androidx.compose.ui.graphics.Color.White)) {
                val ctx = LocalContext.current
                val rec by RecorderService.state.collectAsStateWithLifecycle()

                // Muat ulang daftar saat satu rekaman selesai disimpan.
                LaunchedEffect(rec.savedCount) { refresh() }

                val projectionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartActivityForResult()
                ) { result ->
                    val data = result.data
                    if (result.resultCode == RESULT_OK && data != null) {
                        ContextCompat.startForegroundService(
                            ctx, RecorderService.startIntent(ctx, result.resultCode, data)
                        )
                        // Beri jalan ke layar yang ingin direkam.
                        moveTaskToBack(true)
                    } else {
                        Toast.makeText(ctx, "Izin rekam layar dibatalkan", Toast.LENGTH_SHORT).show()
                    }
                }

                fun launchProjection() {
                    val mpm = getSystemService(MediaProjectionManager::class.java)
                    projectionLauncher.launch(mpm.createScreenCaptureIntent())
                }

                val permissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions()
                ) { results ->
                    if (results[Manifest.permission.RECORD_AUDIO] == false) {
                        Toast.makeText(ctx, "Tanpa izin mikrofon, suara tidak akan direkam", Toast.LENGTH_LONG).show()
                    }
                    // Izin yang ditolak tidak menghalangi: service menurunkan fitur yang tidak diizinkan.
                    launchProjection()
                }

                fun startFlow() {
                    if ((prefs.overlay || prefs.facecam) && !Settings.canDrawOverlays(ctx)) {
                        requestOverlayPermission()
                        return
                    }
                    val need = buildList {
                        if (prefs.audioMode != AudioMode.NONE) add(Manifest.permission.RECORD_AUDIO)
                        if (prefs.facecam) add(Manifest.permission.CAMERA)
                        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                    }.filter {
                        ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED
                    }
                    if (need.isEmpty()) launchProjection() else permissionLauncher.launch(need.toTypedArray())
                }

                HomeScreen(
                    prefs = prefs,
                    rec = rec,
                    recordings = recordings,
                    onStart = { startFlow() },
                    onPauseResume = { startService(RecorderService.actionIntent(ctx, RecorderService.ACTION_PAUSE_RESUME)) },
                    onToggleMic = { startService(RecorderService.actionIntent(ctx, RecorderService.ACTION_TOGGLE_MIC)) },
                    onStop = { startService(RecorderService.actionIntent(ctx, RecorderService.ACTION_STOP)) },
                    onOverlayToggle = {
                        if (Settings.canDrawOverlays(ctx)) true else { requestOverlayPermission(); false }
                    },
                    onPlay = { open(it) },
                    onShare = { share(it) },
                    onDelete = { delete(it) }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        recordings = loadRecordings(this)
    }

    private fun requestOverlayPermission() {
        Toast.makeText(this, "Izinkan \"Tampil di atas aplikasi lain\" lalu kembali", Toast.LENGTH_LONG).show()
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }

    private fun open(r: Recording) {
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(r.uri, "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(i) }.onFailure {
            Toast.makeText(this, "Tidak ada pemutar video", Toast.LENGTH_SHORT).show()
        }
    }

    private fun share(r: Recording) {
        val i = Intent(Intent.ACTION_SEND).setType("video/mp4")
            .putExtra(Intent.EXTRA_STREAM, r.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "Bagikan rekaman"))
    }

    private fun delete(r: Recording) {
        val n = runCatching { contentResolver.delete(r.uri, null, null) }.getOrDefault(0)
        if (n == 0) Toast.makeText(this, "Tidak bisa menghapus file ini", Toast.LENGTH_SHORT).show()
        refresh()
    }
}
