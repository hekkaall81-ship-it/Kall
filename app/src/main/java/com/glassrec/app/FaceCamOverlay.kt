package com.glassrec.app

import android.content.Context
import android.graphics.Outline
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner

/** Bulatan kamera depan yang melayang di atas layar (facecam). Bisa digeser. */
class FaceCamOverlay(private val ctx: Context, private val owner: LifecycleOwner) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private var view: FrameLayout? = null
    private var provider: ProcessCameraProvider? = null

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    private val params = WindowManager.LayoutParams(
        dp(120), dp(120),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = dp(16)
        y = dp(260)
    }

    fun show() {
        if (view != null) return
        val pv = PreviewView(ctx).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        val frame = FrameLayout(ctx).apply {
            addView(pv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, outline: Outline) {
                    outline.setOval(0, 0, v.width, v.height)
                }
            }
            elevation = dp(8).toFloat()
        }
        attachDrag(frame)
        try {
            wm.addView(frame, params)
            view = frame
        } catch (_: Throwable) {
            return
        }

        val future = ProcessCameraProvider.getInstance(ctx)
        future.addListener({
            try {
                val p = future.get()
                provider = p
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(pv.surfaceProvider) }
                p.unbindAll()
                p.bindToLifecycle(owner, CameraSelector.DEFAULT_FRONT_CAMERA, preview)
            } catch (_: Throwable) {
                // Perangkat tanpa kamera depan atau kamera sedang dipakai: abaikan.
            }
        }, ContextCompat.getMainExecutor(ctx))
    }

    private fun attachDrag(v: View) {
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x; startY = params.y
                    touchX = e.rawX; touchY = e.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (e.rawX - touchX).toInt()
                    params.y = startY + (e.rawY - touchY).toInt()
                    view?.let { runCatching { wm.updateViewLayout(it, params) } }
                    true
                }
                else -> false
            }
        }
    }

    fun hide() {
        runCatching { provider?.unbindAll() }
        provider = null
        view?.let { runCatching { wm.removeView(it) } }
        view = null
    }
}
