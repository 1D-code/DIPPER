package com.example.dipperproxy

import android.content.Intent
import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Burp's Comparer: diff two pieces of text line by line. Fed either by pasting
 *  directly, or by "Send to Comparer" from History, which fills one slot at a time. */
class ComparerActivity : Activity() {

    private fun dp(v: Int) = Dipper.dp(this, v)

    // A floating minimize bubble started from any screen must not survive past
    // that screen -- otherwise it can sit on top of this screen's own buttons
    // (exactly what caused unresponsive taps on the Recon hub).
    override fun onResume() {
        super.onResume()
        stopService(Intent(this, BubbleService::class.java))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Dipper.loadTheme(this)
        window.statusBarColor = Dipper.bg
        window.navigationBarColor = Dipper.bg

        val (prefillA, prefillB) = if (ComparerInbox.hasAny()) ComparerInbox.take() else "" to ""

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(Dipper.bg)
        }
        val topBar = Dipper.backBar(this, "COMPARER", Dipper.purple)
        val minimize = Dipper.iconButton(this, R.drawable.ic_minimize, Dipper.muted).apply {
            setOnClickListener { Minimize.toOverlay(this@ComparerActivity) }
        }
        topBar.addView(minimize, LinearLayout.LayoutParams(dp(40), dp(40)).apply { leftMargin = dp(8) })

        fun slot(label: String, prefill: String): Pair<LinearLayout, CodeView> {
            val code = CodeView(this).apply {
                mode = CodeView.Mode.AUTO
                typeface = Typeface.MONOSPACE
                textSize = 12f
                setTextColor(Dipper.textColor)
                background = Dipper.rounded(this@ComparerActivity, Dipper.card2)
                setGutterColors(Dipper.muted, Dipper.card)
                setPadding(dp(6), dp(8), dp(8), dp(8))
                gravity = Gravity.TOP or Gravity.START
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                setText(prefill)
            }
            val title = TextView(this).apply {
                text = label
                textSize = 11f
                setTextColor(Dipper.muted)
                setPadding(0, 0, 0, dp(4))
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(title)
                addView(code, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150)))
            }
            return col to code
        }

        val (slot1View, slot1) = slot("TEXT 1", prefillA)
        val (slot2View, slot2) = slot("TEXT 2", prefillB)

        val status = TextView(this).apply {
            textSize = 12f
            setTextColor(Dipper.muted)
            setPadding(0, dp(8), 0, dp(8))
        }
        val compare = Dipper.button(this, "Compare", Dipper.purple, Color.WHITE)
        val result = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextColor(Dipper.textColor)
            setTextIsSelectable(true)
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val resultScroll = ScrollView(this).apply {
            background = Dipper.rounded(this@ComparerActivity, Dipper.card, 14)
            addView(result)
        }
        val copyIcon = Dipper.iconButton(this, R.drawable.ic_copy, Dipper.muted, Dipper.card2).apply {
            setOnClickListener { Dipper.copy(this@ComparerActivity, "Dipper diff", result.text.toString()) }
        }
        val resultBox = FrameLayout(this).apply {
            addView(resultScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(copyIcon, FrameLayout.LayoutParams(dp(34), dp(34)).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = dp(6); rightMargin = dp(6)
            })
        }

        compare.setOnClickListener {
            try {
                val ops = TextDiff.diff(slot1.text.toString(), slot2.text.toString())
                status.setTextColor(Dipper.green)
                status.text = TextDiff.summary(ops)
                result.text = renderDiff(ops)
            } catch (e: TextDiff.TooLargeException) {
                status.setTextColor(Dipper.red)
                status.text = "Too large to diff (${e.aLines} vs ${e.bLines} lines; max ${TextDiff.MAX_LINES} per side)"
                result.text = ""
            }
        }

        root.addView(topBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })
        root.addView(slot1View, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        root.addView(slot2View, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        root.addView(compare, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)))
        root.addView(status)
        root.addView(resultBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        if (prefillA.isNotEmpty() && prefillB.isNotEmpty()) compare.performClick()
    }

    private fun renderDiff(ops: List<TextDiff.Op>): CharSequence {
        val sb = SpannableStringBuilder()
        fun add(prefix: String, text: String, color: Int) {
            val start = sb.length
            sb.append(prefix).append(text).append('\n')
            sb.setSpan(ForegroundColorSpan(color), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        for (op in ops) {
            when (op) {
                is TextDiff.Op.Same -> add("  ", op.text, Dipper.muted)
                is TextDiff.Op.Removed -> add("- ", op.text, Dipper.red)
                is TextDiff.Op.Added -> add("+ ", op.text, Dipper.green)
            }
        }
        return sb
    }
}
