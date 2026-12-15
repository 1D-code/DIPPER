package com.example.dipperproxy

import android.content.Intent
import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Base64
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import java.security.MessageDigest

/**
 * Burp's Decoder: transform text through encodings and hashes, chainable via Undo/Redo
 * the same way Repeater's editor is -- each button replaces the text, Undo steps back.
 * All of this is plain string math, nothing touches the network or Dipper's engine.
 */
class DecoderActivity : Activity() {

    private lateinit var editor: CodeView
    private lateinit var status: TextView
    private lateinit var undoBtn: ImageButton
    private lateinit var redoBtn: ImageButton

    private val history = ArrayList<String>()
    private var historyPos = 0
    private var applyingHistory = false
    private val debounce = Handler(Looper.getMainLooper())
    private val pushSnapshot = Runnable { pushHistory() }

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

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(Dipper.bg)
        }
        val topBar = Dipper.backBar(this, "DECODER", Dipper.purple)
        val minimize = Dipper.iconButton(this, R.drawable.ic_minimize, Dipper.muted).apply {
            setOnClickListener { Minimize.toOverlay(this@DecoderActivity) }
        }
        topBar.addView(minimize, LinearLayout.LayoutParams(dp(40), dp(40)).apply { leftMargin = dp(8) })

        editor = CodeView(this).apply {
            mode = CodeView.Mode.AUTO
            typeface = Typeface.MONOSPACE
            textSize = 13f
            setTextColor(Dipper.textColor)
            background = Dipper.rounded(this@DecoderActivity, Dipper.card)
            setGutterColors(Dipper.muted, Dipper.card2)
            setPadding(dp(10), dp(10), dp(44), dp(10))
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            hint = "Paste or type text, then pick an operation below"
            setHintTextColor(Dipper.muted)
            setText(intent.getStringExtra(EXTRA_TEXT).orEmpty())
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (applyingHistory) return
                    debounce.removeCallbacks(pushSnapshot)
                    debounce.postDelayed(pushSnapshot, 500)
                }
            })
        }
        history.add(editor.text.toString())
        val copyIcon = Dipper.iconButton(this, R.drawable.ic_copy, Dipper.muted, Dipper.card2).apply {
            setOnClickListener { Dipper.copy(this@DecoderActivity, "Dipper", editor.text.toString()) }
        }
        val editorBox = FrameLayout(this).apply {
            addView(editor, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(copyIcon, FrameLayout.LayoutParams(dp(34), dp(34)).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = dp(6); rightMargin = dp(6)
            })
        }

        status = TextView(this).apply {
            textSize = 11f
            setTextColor(Dipper.muted)
            setPadding(0, dp(6), 0, dp(6))
        }

        undoBtn = Dipper.iconButton(this, R.drawable.ic_undo, Dipper.textColor).apply { setOnClickListener { undo() } }
        redoBtn = Dipper.iconButton(this, R.drawable.ic_redo, Dipper.textColor).apply { setOnClickListener { redo() } }
        val clear = Dipper.iconButton(this, R.drawable.ic_trash, Dipper.red).apply {
            setOnClickListener { apply(""); status.text = "Cleared" }
        }
        val toolsRow = LinearLayout(this).apply {
            addView(undoBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(redoBtn, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(8) })
            addView(clear, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(8) })
        }

        fun opButton(label: String, color: Int, transform: (String) -> String): Button =
            Dipper.button(this, label, Dipper.card2, color).apply {
                textSize = 12f
                setOnClickListener { runOp(transform) }
            }

        val encodeRow = buttonRow(
            opButton("URL", Dipper.blue) { percentEncode(it) },
            opButton("Base64", Dipper.blue) { Base64.encodeToString(it.toByteArray(Charsets.UTF_8), Base64.NO_WRAP) },
            opButton("HTML", Dipper.blue) { htmlEncode(it) },
            opButton("Hex", Dipper.blue) { it.toByteArray(Charsets.UTF_8).joinToString("") { b -> "%02X".format(b) } },
            opButton("Gzip", Dipper.blue) { gzipEncode(it) },
        )
        val decodeRow = buttonRow(
            opButton("URL", Dipper.green) { percentDecode(it) },
            opButton("Base64", Dipper.green) { String(Base64.decode(it, Base64.DEFAULT), Charsets.UTF_8) },
            opButton("HTML", Dipper.green) { htmlDecode(it) },
            opButton("Hex", Dipper.green) { hexDecode(it) },
            opButton("Gzip", Dipper.green) { gzipDecode(it) },
        )
        val hashRow = buttonRow(
            opButton("MD5", Dipper.orange) { hash(it, "MD5") },
            opButton("SHA-1", Dipper.orange) { hash(it, "SHA-1") },
            opButton("SHA-256", Dipper.orange) { hash(it, "SHA-256") },
            opButton("SHA-512", Dipper.orange) { hash(it, "SHA-512") },
        )

        root.addView(topBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })
        root.addView(editorBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(status)
        root.addView(toolsRow, lp(top = 4, bottom = 8))
        root.addView(sectionLabel("ENCODE"))
        root.addView(encodeRow, lp(bottom = 6))
        root.addView(sectionLabel("DECODE"))
        root.addView(decodeRow, lp(bottom = 6))
        root.addView(sectionLabel("HASH (one-way)"))
        root.addView(hashRow)
        setContentView(root)
        updateUndoRedoButtons()
    }

    private fun lp(top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(top); bottomMargin = dp(bottom)
        }

    private fun sectionLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 10f
        setTextColor(Dipper.muted)
        letterSpacing = 0.1f
        setPadding(0, dp(2), 0, dp(2))
    }

    private fun buttonRow(vararg buttons: Button): HorizontalScrollView {
        val row = LinearLayout(this)
        buttons.forEachIndexed { i, b ->
            row.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply {
                if (i > 0) leftMargin = dp(6)
            })
        }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    // ---------------- operations ----------------

    private fun runOp(transform: (String) -> String) {
        val input = editor.text.toString()
        try {
            val result = transform(input)
            apply(result)
            status.setTextColor(Dipper.muted)
            status.text = "${result.length} characters"
        } catch (e: Exception) {
            status.setTextColor(Dipper.red)
            status.text = "Failed: ${e.message ?: e.toString()}"
        }
    }

    private fun apply(text: String) {
        applyingHistory = true
        editor.setText(text)
        editor.setSelection(text.length)
        applyingHistory = false
        pushHistory()
    }

    // ---------------- undo / redo (same pattern as Repeater) ----------------

    private fun pushHistory() {
        val text = editor.text.toString()
        if (history.getOrNull(historyPos) == text) return
        while (history.size > historyPos + 1) history.removeAt(history.size - 1)
        history.add(text)
        historyPos = history.size - 1
        updateUndoRedoButtons()
    }

    private fun undo() {
        debounce.removeCallbacks(pushSnapshot)
        pushHistory()
        if (historyPos <= 0) return
        historyPos--
        applyingHistory = true
        editor.setText(history[historyPos])
        editor.setSelection(history[historyPos].length)
        applyingHistory = false
        updateUndoRedoButtons()
    }

    private fun redo() {
        if (historyPos >= history.size - 1) return
        historyPos++
        applyingHistory = true
        editor.setText(history[historyPos])
        editor.setSelection(history[historyPos].length)
        applyingHistory = false
        updateUndoRedoButtons()
    }

    private fun updateUndoRedoButtons() {
        undoBtn.alpha = if (historyPos > 0) 1f else 0.4f
        redoBtn.alpha = if (historyPos < history.size - 1) 1f else 0.4f
    }

    override fun onDestroy() {
        debounce.removeCallbacks(pushSnapshot)
        super.onDestroy()
    }

    // ---------------- transforms ----------------

    private fun percentEncode(s: String): String {
        val safe = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.~"
        val sb = StringBuilder()
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = (b.toInt() and 0xFF)
            if (c < 128 && safe.indexOf(c.toChar()) >= 0) sb.append(c.toChar())
            else sb.append("%%%02X".format(c))
        }
        return sb.toString()
    }

    private fun percentDecode(s: String): String {
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val hex = s.substring(i + 1, i + 3)
                out.write(hex.toInt(16))
                i += 3
            } else {
                out.write(c.code)
                i++
            }
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun htmlEncode(s: String): String = buildString {
        for (c in s) {
            append(
                when (c) {
                    '&' -> "&amp;"
                    '<' -> "&lt;"
                    '>' -> "&gt;"
                    '"' -> "&quot;"
                    '\'' -> "&#39;"
                    else -> c.toString()
                }
            )
        }
    }

    private fun htmlDecode(s: String): String {
        var out = s
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
        out = Regex("&#(\\d+);").replace(out) { m -> m.groupValues[1].toInt().toChar().toString() }
        out = Regex("&#[xX]([0-9a-fA-F]+);").replace(out) { m -> m.groupValues[1].toInt(16).toChar().toString() }
        return out.replace("&amp;", "&") // must be last: a decoded entity must not be re-unescaped
    }

    private fun hexDecode(s: String): String {
        val clean = s.replace(Regex("[^0-9a-fA-F]"), "")
        require(clean.length % 2 == 0) { "hex string has an odd number of digits" }
        val bytes = ByteArray(clean.length / 2)
        for (i in bytes.indices) {
            bytes[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return String(bytes, Charsets.UTF_8)
    }

    private fun gzipEncode(s: String): String {
        val bos = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(bos).use { it.write(s.toByteArray(Charsets.UTF_8)) }
        return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
    }

    private fun gzipDecode(s: String): String {
        val bytes = Base64.decode(s, Base64.DEFAULT)
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPInputStream(bytes.inputStream()).use { it.copyTo(out) }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun hash(s: String, algo: String): String =
        MessageDigest.getInstance(algo).digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    companion object {
        const val EXTRA_TEXT = "text"
    }
}
