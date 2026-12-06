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
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** One named palette. Slot names describe the ROLE a color plays (success/running,
 *  heading/active-tab, tools accent), not a literal hue -- a theme is free to put an
 *  orange in the "green" slot. red/orange are deliberately left out: they always mean
 *  error/warning, in every theme, so alerts never blend in with the rest of the UI. */
private class Palette(
    val bg: Int, val card: Int, val card2: Int,
    val green: Int, val blue: Int, val purple: Int,
    val textColor: Int, val muted: Int,
)

enum class ThemeName(val label: String) {
    NEON("Neon"), BURP_CLASSIC("Classic"), MONO("Mono")
}

/** Shared palette and small UI helpers, so every screen looks the same. */
object Dipper {
    private val neon = Palette(
        bg = Color.rgb(11, 15, 25), card = Color.rgb(21, 29, 46), card2 = Color.rgb(32, 43, 64),
        green = Color.rgb(0, 255, 156), blue = Color.rgb(0, 217, 255), purple = Color.rgb(168, 85, 247),
        textColor = Color.rgb(229, 231, 235), muted = Color.rgb(156, 163, 175),
    )
    private val burpClassic = Palette(
        bg = Color.rgb(20, 20, 20), card = Color.rgb(32, 32, 32), card2 = Color.rgb(44, 44, 44),
        green = Color.rgb(255, 110, 39), blue = Color.rgb(224, 224, 224), purple = Color.rgb(255, 150, 90),
        textColor = Color.rgb(235, 235, 235), muted = Color.rgb(150, 150, 150),
    )
    private val mono = Palette(
        bg = Color.rgb(13, 13, 13), card = Color.rgb(26, 26, 26), card2 = Color.rgb(38, 38, 38),
        green = Color.rgb(255, 255, 255), blue = Color.rgb(212, 212, 212), purple = Color.rgb(163, 163, 163),
        textColor = Color.rgb(245, 245, 245), muted = Color.rgb(115, 115, 115),
    )
    private fun paletteFor(name: ThemeName) = when (name) {
        ThemeName.NEON -> neon
        ThemeName.BURP_CLASSIC -> burpClassic
        ThemeName.MONO -> mono
    }

    var bg = neon.bg; private set
    var card = neon.card; private set
    var card2 = neon.card2; private set
    var green = neon.green; private set
    var blue = neon.blue; private set
    var purple = neon.purple; private set
    var textColor = neon.textColor; private set
    var muted = neon.muted; private set
    val red = Color.rgb(255, 82, 82)    // always error, in every theme
    val orange = Color.rgb(255, 176, 32) // always warning, in every theme

    var current = ThemeName.NEON; private set

    /** Call this first thing in every Activity's onCreate, before building any view. */
    fun loadTheme(ctx: Context) {
        val saved = ctx.getSharedPreferences(ProxyService.PREFS, Context.MODE_PRIVATE)
            .getString("theme", ThemeName.NEON.name)
        current = try { ThemeName.valueOf(saved ?: ThemeName.NEON.name) } catch (e: Exception) { ThemeName.NEON }
        val p = paletteFor(current)
        bg = p.bg; card = p.card; card2 = p.card2
        green = p.green; blue = p.blue; purple = p.purple
        textColor = p.textColor; muted = p.muted
    }

    fun setTheme(ctx: Context, name: ThemeName) {
        ctx.getSharedPreferences(ProxyService.PREFS, Context.MODE_PRIVATE)
            .edit().putString("theme", name.name).apply()
        loadTheme(ctx)
    }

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

    /** A small circular icon button: back, minimize, copy, undo, redo. */
    fun iconButton(ctx: Context, iconRes: Int, fg: Int = textColor, bg: Int = card2, size: Int = 40): ImageButton =
        ImageButton(ctx).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(fg)
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            background = rippleRounded(ctx, bg, size / 2)
            val inset = dp(ctx, (size - 20) / 2).coerceAtLeast(0)
            setPadding(inset, inset, inset, inset)
            minimumWidth = dp(ctx, size)
            minimumHeight = dp(ctx, size)
            adjustViewBounds = true
        }

    /** Top bar with an always-visible Back button (system back gestures are not available
     *  in every window mode) and a small DIPPER wordmark, so the app's identity shows on
     *  every screen, not just the home screen. */
    fun backBar(activity: Activity, title: String, titleColor: Int): LinearLayout {
        val back = iconButton(activity, R.drawable.ic_back, blue, card2).apply {
            setOnClickListener { activity.finish() }
        }
        val eyebrow = TextView(activity).apply {
            text = "DIPPER"
            textSize = 9f
            letterSpacing = 0.12f
            setTextColor(muted)
        }
        val heading = TextView(activity).apply {
            text = title
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(titleColor)
        }
        val titleStack = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 14), 0, 0, 0)
            addView(eyebrow)
            addView(heading)
        }
        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(back, LinearLayout.LayoutParams(dp(activity, 40), dp(activity, 40)))
            addView(titleStack)
        }
    }

    fun copy(ctx: Context, label: String, value: String) {
        ctx.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(label, value))
        Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show()
    }
}
