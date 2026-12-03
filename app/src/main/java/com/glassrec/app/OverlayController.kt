package com.glassrec.app

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Panel kontrol melayang bergaya kaca: waktu, jeda/lanjut, bisukan mic, stop. Bisa digeser. */
class OverlayController(
    private val ctx: Context,
    private val onPauseResume: () -> Unit,
    private val onToggleMic: () -> Unit,
    private val onStop: () -> Unit
) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private var root: LinearLayout? = null
    private var timer: TextView? = null
    private var pauseBtn: ImageView? = null
    private var micBtn: ImageView? = null

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = dp(16)
        y = dp(140)
    }

    private fun button(icon: Int, onClick: () -> Unit) = ImageView(ctx).apply {
        setImageResource(icon)
        setPadding(dp(9), dp(9), dp(9), dp(9))
        layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
        setOnClickListener { onClick() }
    }

    fun show() {
        if (root != null) return
        val bg = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xE6FFFFFF.toInt(), 0x99FFFFFF.toInt())
        ).apply {
            cornerRadius = dp(40).toFloat()
            setStroke(dp(1), 0xCCFFFFFF.toInt())
        }
        val t = TextView(ctx).apply {
            text = "00:00"
            setTextColor(0xFF0A0A0F.toInt())
            textSize = 13f
            setPadding(dp(12), 0, dp(6), 0)
            gravity = Gravity.CENTER_VERTICAL
        }
        val p = button(R.drawable.ic_pause, onPauseResume)
        val m = button(R.drawable.ic_mic, onToggleMic)
        val s = button(R.drawable.ic_stop, onStop)

        val r = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bg
            elevation = dp(10).toFloat()
            setPadding(dp(6), dp(4), dp(8), dp(4))
            addView(t)
            addView(p)
            addView(m)
            addView(s)
        }
        attachDrag(r)
        timer = t; pauseBtn = p; micBtn = m; root = r
        try {
            wm.addView(r, params)
        } catch (_: Throwable) {
            root = null
        }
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
                    root?.let { runCatching { wm.updateViewLayout(it, params) } }
                    true
                }
                else -> false
            }
        }
    }

    fun update(paused: Boolean, elapsedMs: Long, micMuted: Boolean, hasMic: Boolean) {
        timer?.text = formatTime(elapsedMs)
        pauseBtn?.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
        micBtn?.visibility = if (hasMic) View.VISIBLE else View.GONE
        micBtn?.alpha = if (micMuted) 0.3f else 1f
    }

    fun hide() {
        root?.let { runCatching { wm.removeView(it) } }
        root = null
    }
}

fun formatTime(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}
