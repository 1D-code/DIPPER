package com.example.dipperproxy

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Editable
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.widget.EditText

/**
 * An EditText with a line-number gutter and HTTP/JSON/HTML syntax coloring, used
 * everywhere Dipper shows request/response/code-like text. The actual tokenizing logic
 * lives in SyntaxTokens, which is unit tested; this class is the thin, untestable glue
 * that draws the gutter and turns token offsets into real text spans.
 *
 * Always give this a BOUNDED height (weight in a LinearLayout, or a fixed dp height) --
 * never WRAP_CONTENT, and never wrap it in an outer ScrollView. It scrolls internally,
 * and the gutter only draws the currently visible line range, which is what keeps this
 * fast no matter how much text it holds. Giving a TextView an unbounded height to fit
 * everything at once is exactly what caused the wordlist-editor freeze earlier in this
 * project, and the fix there was the same fix as here: bound the height, scroll inside it.
 */
class CodeView(context: Context) : EditText(context) {

    enum class Mode { HTTP, JSON, HTML, AUTO, PLAIN }

    var mode: Mode = Mode.PLAIN
        set(value) { field = value; rehighlight() }

    private val gutterTextPaint = Paint().apply { isAntiAlias = true; textAlign = Paint.Align.RIGHT }
    private val gutterBgPaint = Paint()
    private var gutterWidthPx = 0f
    private var lastLineCountForGutter = -1
    private var lastTextSizeForGutter = -1f
    private var applyingSpans = false

    // Above this, skip highlighting (stay a fast plain editor) rather than re-tokenize
    // the whole thing on every keystroke of an enormous paste.
    private val maxHighlightLength = 300_000

    init {
        // EditText's default gravity is center_vertical, which pushes the text down
        // whenever the box is taller than the text. The gutter is drawn from the top,
        // so the numbers drifted away from their lines. Pin the text to the top so the
        // text and the gutter share one origin.
        gravity = Gravity.TOP or Gravity.START

        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                updateGutterWidth()
                if (!applyingSpans) rehighlight()
            }
        })
        // Size the gutter immediately so it shows even before any text is typed.
        updateGutterWidth()
    }

    /** Makes this box selectable and scrollable but not typeable -- for showing a
     *  captured response or fetched source, as opposed to editing a request. */
    fun setReadOnlyDisplay() {
        isCursorVisible = false
        keyListener = null
        // setTextIsSelectable installs its own focus + movement-method handling to make
        // long-press selection and the copy toolbar work; it must be called LAST, or a
        // later movementMethod assignment silently replaces it and selection breaks.
        setTextIsSelectable(true)
    }

    fun setGutterColors(textColor: Int, bgColor: Int) {
        gutterTextPaint.color = textColor
        gutterBgPaint.color = bgColor
        invalidate()
    }

    /** Call after changing Dipper's theme, so the gutter picks up new colors without
     *  needing to recreate the view. */
    fun refreshGutterColors(textColor: Int, bgColor: Int) = setGutterColors(textColor, bgColor)

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    // The gutter's width is added at the level TextView uses to place BOTH the text and
    // the hint. Overriding this (instead of fiddling with setPadding) means no caller --
    // setPadding, setPaddingRelative, or a background drawable with its own padding --
    // can ever push the text or the placeholder underneath the line numbers.
    override fun getCompoundPaddingLeft(): Int = super.getCompoundPaddingLeft() + gutterInset()

    private fun gutterInset(): Int = if (gutterWidthPx > 0f) gutterWidthPx.toInt() + dp(6) else 0

    private fun updateGutterWidth() {
        val lc = realLineCount().coerceAtLeast(1)
        if (lc == lastLineCountForGutter && textSize == lastTextSizeForGutter) return
        lastLineCountForGutter = lc
        lastTextSizeForGutter = textSize
        val digits = lc.toString().length.coerceAtLeast(2)
        gutterTextPaint.textSize = textSize * 0.82f
        val digitWidth = gutterTextPaint.measureText("0")
        gutterWidthPx = digitWidth * digits + dp(14)
        requestLayout()
        invalidate()
    }

    /** Number of real lines (separated by \n), not wrapped screen rows. */
    private fun realLineCount(): Int {
        val t = text ?: return 1
        var n = 1
        for (i in 0 until t.length) if (t[i] == '\n') n++
        return n
    }

    override fun onDraw(canvas: Canvas) {
        val lay = layout
        if (lay != null && gutterWidthPx > 0f && lay.lineCount > 0) {
            // Keep the gutter font in step with the text (size/typeface can change
            // after the width was last computed).
            gutterTextPaint.textSize = textSize * 0.82f
            gutterTextPaint.typeface = typeface

            val firstLine = lay.getLineForVertical(scrollY).coerceIn(0, lay.lineCount - 1)
            val lastLine = lay.getLineForVertical(scrollY + height).coerceIn(0, lay.lineCount - 1)
            canvas.drawRect(
                scrollX.toFloat(), scrollY.toFloat(),
                scrollX + gutterWidthPx, (scrollY + height).toFloat(), gutterBgPaint
            )

            // Number real lines, not wrapped rows: a long line that wraps onto several
            // screen rows keeps one number on its first row. Find the number of the line
            // that contains the first visible row so numbering is right when scrolled.
            val content: CharSequence = text ?: ""
            var lineNo = 1
            val firstStart = lay.getLineStart(firstLine)
            for (k in 0 until firstStart.coerceAtMost(content.length)) if (content[k] == '\n') lineNo++

            for (i in firstLine..lastLine) {
                val start = lay.getLineStart(i)
                val startsRealLine = start == 0 || start > content.length || content[start - 1] == '\n'
                if (i > firstLine && startsRealLine) lineNo++
                if (startsRealLine) {
                    // extendedPaddingTop is exactly the offset the text itself is drawn at,
                    // so the number lands on the same baseline as its line.
                    val baseline = lay.getLineBaseline(i).toFloat() + extendedPaddingTop
                    canvas.drawText(lineNo.toString(), scrollX + gutterWidthPx - dp(8), baseline, gutterTextPaint)
                }
            }
        }
        super.onDraw(canvas)
    }

    private fun effectiveMode(content: String): Mode {
        if (mode != Mode.AUTO) return mode
        val t = content.trimStart()
        return when {
            Regex("^[A-Za-z]+\\s+\\S+\\s+HTTP/").containsMatchIn(t) || t.startsWith("HTTP") -> Mode.HTTP
            t.startsWith("{") || t.startsWith("[") -> Mode.JSON
            t.startsWith("<") -> Mode.HTML
            else -> Mode.PLAIN
        }
    }

    fun rehighlight() {
        val e = text ?: return
        if (e.length > maxHighlightLength) return
        applyingSpans = true
        for (s in e.getSpans(0, e.length, ForegroundColorSpan::class.java)) e.removeSpan(s)
        for (s in e.getSpans(0, e.length, StyleSpan::class.java)) e.removeSpan(s)
        val content = e.toString()
        val spans = when (effectiveMode(content)) {
            Mode.HTTP -> SyntaxTokens.http(content)
            Mode.JSON -> SyntaxTokens.json(content)
            Mode.HTML -> SyntaxTokens.html(content)
            Mode.PLAIN, Mode.AUTO -> SyntaxTokens.detect(content)
        }
        for (s in spans) {
            if (s.start < 0 || s.end > e.length || s.start >= s.end) continue
            e.setSpan(ForegroundColorSpan(colorFor(s.color)), s.start, s.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (s.bold) e.setSpan(StyleSpan(Typeface.BOLD), s.start, s.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        applyingSpans = false
    }

    // Fixed, theme-independent syntax colors -- like a real code editor's token colors,
    // these deliberately do NOT follow Dipper.blue/purple/etc. Mono theme collapses
    // those cosmetic slots into near-identical grays by design (so red/orange stay the
    // only colors that mean "error"), which made every highlighted token look the same
    // shade of gray. All three app themes keep a dark bg/card, so a fixed saturated
    // palette reads clearly no matter which theme is active.
    private fun colorFor(c: SyntaxTokens.TokColor): Int = when (c) {
        SyntaxTokens.TokColor.METHOD -> SYN_CYAN
        SyntaxTokens.TokColor.STATUS_2XX -> SYN_GREEN
        SyntaxTokens.TokColor.STATUS_3XX -> SYN_CYAN
        SyntaxTokens.TokColor.STATUS_4XX -> SYN_ORANGE
        SyntaxTokens.TokColor.STATUS_5XX -> SYN_RED
        SyntaxTokens.TokColor.HEADER_NAME -> SYN_VIOLET
        SyntaxTokens.TokColor.JSON_KEY -> SYN_CYAN
        SyntaxTokens.TokColor.JSON_STRING -> SYN_GREEN
        SyntaxTokens.TokColor.JSON_NUMBER -> SYN_ORANGE
        SyntaxTokens.TokColor.JSON_LITERAL -> SYN_VIOLET
        SyntaxTokens.TokColor.JSON_PUNCT -> SYN_GRAY
        SyntaxTokens.TokColor.HTML_TAG -> SYN_CYAN
        SyntaxTokens.TokColor.HTML_ATTR -> SYN_VIOLET
        SyntaxTokens.TokColor.HTML_ATTR_VALUE -> SYN_GREEN
        SyntaxTokens.TokColor.HTML_COMMENT -> SYN_GRAY
    }

    companion object {
        private val SYN_CYAN = Color.rgb(0, 217, 255)
        private val SYN_GREEN = Color.rgb(0, 255, 156)
        private val SYN_ORANGE = Color.rgb(255, 176, 32)
        private val SYN_RED = Color.rgb(255, 99, 99)
        private val SYN_VIOLET = Color.rgb(187, 134, 252)
        private val SYN_GRAY = Color.rgb(140, 140, 145)
    }
}
