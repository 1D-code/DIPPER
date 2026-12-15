package com.example.dipperproxy

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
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
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import engine.Engine

/**
 * A small draggable floating icon that shows while Dipper is minimized.
 * Like a Messenger chat head: drag it anywhere, and on release it glides to the nearest
 * side of the screen and stays docked there (remembering the side and height for next
 * time). Tapping it (without dragging) brings MainActivity back to the front.
 */
class BubbleService : Service() {

    private var wm: WindowManager? = null
    private var bubble: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    private var snapAnim: ValueAnimator? = null
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            bubble?.setTextColor(if (Engine.isRunning()) Dipper.green else Dipper.muted)
            handler.postDelayed(this, 1000)
        }
    }

    private val prefs by lazy { getSharedPreferences("dipper_bubble", MODE_PRIVATE) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Dipper.loadTheme(this)
        if (bubble == null) showBubble()
        return START_NOT_STICKY
    }

    private fun screenW() = resources.displayMetrics.widthPixels
    private fun screenH() = resources.displayMetrics.heightPixels
    private fun edgeMargin() = Dipper.dp(this, 4)

    /** x for the left or right dock position. */
    private fun dockX(onRight: Boolean, size: Int): Int =
        if (onRight) screenW() - size - edgeMargin() else edgeMargin()

    /** Keep the bubble fully on screen vertically (leave room for the system bars). */
    private fun clampY(y: Int, size: Int): Int {
        val top = Dipper.dp(this, 24)
        val bottom = (screenH() - size - Dipper.dp(this, 48)).coerceAtLeast(top)
        return y.coerceIn(top, bottom)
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

        // Start docked where it was last left (default: right edge, a bit below the top).
        val startOnRight = prefs.getBoolean("right", true)
        val startY = prefs.getInt("y", Dipper.dp(this, 200))

        val lp = WindowManager.LayoutParams(
            size, size, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dockX(startOnRight, size)
            y = clampY(startY, size)
        }
        params = lp

        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f; var downY = 0f
        var startX = 0; var startYPos = 0
        var moved = false
        view.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnim?.cancel()
                    downX = e.rawX; downY = e.rawY
                    startX = lp.x; startYPos = lp.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - downX).toInt()
                    val dy = (e.rawY - downY).toInt()
                    if (kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop) moved = true
                    if (moved) {
                        lp.x = (startX + dx).coerceIn(0, (screenW() - size).coerceAtLeast(0))
                        lp.y = clampY(startYPos + dy, size)
                        try { wm?.updateViewLayout(v, lp) } catch (_: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) snapToEdge(v as TextView, lp, size) else openApp()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (moved) snapToEdge(v as TextView, lp, size)
                    true
                }
                else -> false
            }
        }

        manager.addView(view, lp)
        handler.post(refresh)
    }

    /** Glide to whichever side is closer and remember it. */
    private fun snapToEdge(v: TextView, lp: WindowManager.LayoutParams, size: Int) {
        val onRight = lp.x + size / 2 >= screenW() / 2
        val targetX = dockX(onRight, size)
        snapAnim?.cancel()
        snapAnim = ValueAnimator.ofInt(lp.x, targetX).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                lp.x = it.animatedValue as Int
                try { wm?.updateViewLayout(v, lp) } catch (_: Exception) {}
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    prefs.edit().putBoolean("right", onRight).putInt("y", lp.y).apply()
                }
            })
            start()
        }
    }

    private fun openApp() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        )
        stopSelf()
    }

    override fun onDestroy() {
        snapAnim?.cancel()
        handler.removeCallbacks(refresh)
        bubble?.let { v -> try { wm?.removeView(v) } catch (e: Exception) { /* already gone */ } }
        bubble = null
        super.onDestroy()
    }
}
