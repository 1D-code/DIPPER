package com.example.dipperproxy

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** Shared palette and small UI helpers, so every screen looks the same. */
object Dipper {
    val bg = Color.rgb(11, 15, 25)          // #0B0F19  background
    val card = Color.rgb(21, 29, 46)        // #151D2E  surface
    val card2 = Color.rgb(32, 43, 64)       // #202B40  raised surface
    val green = Color.rgb(0, 255, 156)      // #00FF9C  running / success
    val blue = Color.rgb(0, 217, 255)       // #00D9FF  headings / info
    val purple = Color.rgb(168, 85, 247)    // #A855F7  Repeater / tools
    val red = Color.rgb(255, 82, 82)
    val orange = Color.rgb(255, 176, 32)
    val textColor = Color.rgb(229, 231, 235)
    val muted = Color.rgb(156, 163, 175)

    const val DARK_DIALOG = android.R.style.Theme_DeviceDefault_Dialog_Alert

    fun dp(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    fun rounded(ctx: Context, color: Int, radius: Int = 12): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(ctx, radius).toFloat()
        }

    /** Same rounded shape, but with a touch ripple -- every tappable surface gets one. */
    fun rippleRounded(ctx: Context, color: Int, radius: Int = 12): RippleDrawable {
        val shape = rounded(ctx, color, radius)
        return RippleDrawable(ColorStateList.valueOf(Color.argb(70, 255, 255, 255)), shape, shape)
    }

    fun button(ctx: Context, label: String, fill: Int, fg: Int = textColor): Button =
        Button(ctx).apply {
            text = label
            textSize = 13f
            isAllCaps = false
            setTextColor(fg)
            background = rippleRounded(ctx, fill, 12)
            minimumHeight = dp(ctx, 48)
            stateListAnimator = null
        }

    /** A small circular glyph button: minimize, copy, undo, redo. */
    fun iconButton(ctx: Context, glyph: String, fg: Int, bg: Int = card2, size: Int = 40): Button =
        Button(ctx).apply {
            text = glyph
            textSize = 16f
            isAllCaps = false
            setTextColor(fg)
            setPadding(0, 0, 0, 0)
            background = rippleRounded(ctx, bg, size / 2)
            minWidth = dp(ctx, size)
            minimumWidth = dp(ctx, size)
            minHeight = dp(ctx, size)
            minimumHeight = dp(ctx, size)
            stateListAnimator = null
        }

    /** Top bar with an always-visible Back button (system back gestures are not available in every window mode). */
    fun backBar(activity: Activity, title: String, titleColor: Int): LinearLayout {
        val back = button(activity, "\u2190  Back", card2, blue).apply {
            setPadding(dp(activity, 16), 0, dp(activity, 16), 0)
            setOnClickListener { activity.finish() }
        }
        val heading = TextView(activity).apply {
            text = title
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(titleColor)
            setPadding(dp(activity, 14), 0, 0, 0)
        }
        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(back, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 48)))
            addView(heading)
        }
    }

    fun copy(ctx: Context, label: String, value: String) {
        ctx.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(label, value))
        Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show()
    }
}
