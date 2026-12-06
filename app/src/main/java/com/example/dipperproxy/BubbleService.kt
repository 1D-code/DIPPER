package com.example.dipperproxy

import android.app.Service
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import engine.Engine

/**
 * A small draggable floating icon that shows while Dipper is minimized.
 * Tapping it (without dragging) brings MainActivity back to the front.
 */
class BubbleService : Service() {

    private var wm: WindowManager? = null
    private var bubble: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            bubble?.setTextColor(if (Engine.isRunning()) Dipper.green else Dipper.muted)
            handler.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Dipper.loadTheme(this)
        if (bubble == null) showBubble()
        return START_NOT_STICKY
    }

    private fun showBubble() {
        val manager = getSystemService(WINDOW_SERVICE) as WindowManager
        wm = manager
        val size = Dipper.dp(this, 48)

        val view = TextView(this).apply {
            text = "D"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(if (Engine.isRunning()) Dipper.green else Dipper.muted)
            background = Dipper.rounded(this@BubbleService, Dipper.card2, size / 2)
        }
        bubble = view

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

        val lp = WindowManager.LayoutParams(
            size, size, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = Dipper.dp(this@BubbleService, 16)
            y = Dipper.dp(this@BubbleService, 120)
        }
        params = lp

        var downX = 0f; var downY = 0f
        var startX = 0; var startY = 0
        var moved = false
        view.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = lp.x; startY = lp.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - downX).toInt()
                    val dy = (e.rawY - downY).toInt()
                    if (kotlin.math.abs(dx) > 6 || kotlin.math.abs(dy) > 6) moved = true
                    lp.x = startX + dx
                    lp.y = startY + dy
                    wm?.updateViewLayout(v, lp)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) openApp()
                    true
                }
                else -> false
            }
        }

        manager.addView(view, lp)
        handler.post(refresh)
    }

    private fun openApp() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        )
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(refresh)
        bubble?.let { v -> try { wm?.removeView(v) } catch (e: Exception) { /* already gone */ } }
        bubble = null
        super.onDestroy()
    }
}
