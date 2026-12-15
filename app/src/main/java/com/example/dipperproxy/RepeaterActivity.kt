package com.example.dipperproxy

import android.content.Intent
import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import engine.Engine
import org.json.JSONObject

/** Edit a captured request and send it again, as many times as you like. */
class RepeaterActivity : Activity() {

    private lateinit var info: TextView
    private lateinit var editor: CodeView
    private lateinit var output: CodeView
    private lateinit var send: Button
    private lateinit var undoBtn: ImageButton
    private lateinit var redoBtn: ImageButton

    // Undo/redo: a snapshot is pushed ~500ms after typing pauses, not on every
    // keystroke, so Ctrl+Z steps through meaningful edits rather than single letters.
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

        val id = intent.getLongExtra(EXTRA_FLOW_ID, -1L)
        val draftJson = Engine.repeaterDraft(id)
        if (draftJson.isEmpty()) {
            Toast.makeText(this, "This entry can't be repeated", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val draft = JSONObject(draftJson)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(Dipper.bg)
        }

        val topBar = Dipper.backBar(this, "REPEATER", Dipper.purple)
        val minimize = Dipper.iconButton(this, R.drawable.ic_minimize, Dipper.muted).apply {
            setOnClickListener { Minimize.toOverlay(this@RepeaterActivity) }
        }
        topBar.addView(
            minimize,
            LinearLayout.LayoutParams(dp(40), dp(40)).apply { leftMargin = dp(8) }
        )

        info = TextView(this).apply {
            val warning = draft.optString("warning")
            if (warning.isNotEmpty()) {
                text = "Warning: $warning"
                setTextColor(Dipper.orange)
            } else {
                text = "Edit the request, then tap Send."
                setTextColor(Dipper.muted)
            }
            textSize = 12f
            setPadding(0, 0, 0, dp(8))
        }

        editor = CodeView(this).apply {
            mode = CodeView.Mode.HTTP
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(Dipper.textColor)
            background = Dipper.rounded(this@RepeaterActivity, Dipper.card)
            setGutterColors(Dipper.muted, Dipper.card2)
            setPadding(dp(10), dp(10), dp(44), dp(10)) // right padding clears the copy icon
            gravity = Gravity.TOP or Gravity.START
            // A payload like ' OR '1'='1'-- must survive typing byte-for-byte. Plain
            // TYPE_CLASS_TEXT still lets most keyboards apply "smart punctuation",
            // silently turning straight quotes into curly ones and -- into an em dash,
            // which breaks the payload without any visible warning. The password
            // variation tells keyboards this is a raw field and switches that off.
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setText(draft.getString("raw"))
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

        val editorCopy = Dipper.iconButton(this, R.drawable.ic_copy, Dipper.muted, Dipper.card).apply {
            setOnClickListener { Dipper.copy(this@RepeaterActivity, "Dipper request", editor.text.toString()) }
        }
        val editorBox = FrameLayout(this).apply {
            addView(editor, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(
                editorCopy,
                FrameLayout.LayoutParams(dp(34), dp(34)).apply {
                    gravity = Gravity.TOP or Gravity.END
                    topMargin = dp(6); rightMargin = dp(6)
                }
            )
        }

        undoBtn = Dipper.iconButton(this, R.drawable.ic_undo, Dipper.textColor).apply {
            setOnClickListener { undo() }
        }
        redoBtn = Dipper.iconButton(this, R.drawable.ic_redo, Dipper.textColor).apply {
            setOnClickListener { redo() }
        }
        send = Dipper.button(this, "Send", Dipper.purple, Color.WHITE).apply {
            setOnClickListener { doSend() }
        }

        output = CodeView(this).apply {
            mode = CodeView.Mode.HTTP
            setReadOnlyDisplay()
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(Dipper.green)
            background = Dipper.rounded(this@RepeaterActivity, Dipper.card)
            setGutterColors(Dipper.muted, Dipper.card2)
            setPadding(dp(10), dp(10), dp(44), dp(10))
        }
        val outputCopy = Dipper.iconButton(this, R.drawable.ic_copy, Dipper.muted, Dipper.card).apply {
            setOnClickListener { Dipper.copy(this@RepeaterActivity, "Dipper response", output.text.toString()) }
        }
        val outputBox = FrameLayout(this).apply {
            addView(output, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(
                outputCopy,
                FrameLayout.LayoutParams(dp(34), dp(34)).apply {
                    gravity = Gravity.TOP or Gravity.END
                    topMargin = dp(6); rightMargin = dp(6)
                }
            )
        }

        val fill = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(undoBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(redoBtn, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(8) })
            addView(send, LinearLayout.LayoutParams(0, dp(44), 1f).apply { leftMargin = dp(8) })
        }

        root.addView(topBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })
        root.addView(info)
        root.addView(editorBox, fill())
        root.addView(row, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8); bottomMargin = dp(8) })
        root.addView(outputBox, fill())
        setContentView(root)
        updateUndoRedoButtons()
    }

    // ---------------- undo / redo ----------------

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
        pushHistory() // capture whatever was typed right before Undo was tapped
        if (historyPos <= 0) return
        historyPos--
        applyTo(history[historyPos])
    }

    private fun redo() {
        if (historyPos >= history.size - 1) return
        historyPos++
        applyTo(history[historyPos])
    }

    private fun applyTo(text: String) {
        applyingHistory = true
        val pos = editor.selectionStart
        editor.setText(text)
        editor.setSelection(text.length.coerceAtMost(pos.coerceAtLeast(0)))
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

    // ---------------- sending ----------------

    private fun doSend() {
        send.isEnabled = false
        info.setTextColor(Dipper.blue)
        info.text = "Sending..."
        val raw = editor.text.toString()
        Thread {
            val result = try {
                JSONObject(Engine.repeaterSend(raw))
            } catch (e: Exception) {
                JSONObject().put("error", e.toString())
            }
            runOnUiThread {
                showResult(result)
                send.isEnabled = true
            }
        }.start()
    }

    private fun showResult(r: JSONObject) {
        val err = r.optString("error")
        if (err.isNotEmpty()) {
            info.setTextColor(Dipper.red)
            info.text = "Failed after ${r.optLong("duration_ms")} ms"
            output.setTextColor(Dipper.red)
            output.setText(err)
            return
        }
        val status = r.optInt("status")
        val note = r.optString("note")
        info.setTextColor(if (status in 200..399) Dipper.green else Dipper.orange)
        info.text = "$status  -  ${r.optLong("duration_ms")} ms  -  ${r.optLong("size")} bytes" +
            (if (note.isNotEmpty()) "\n$note" else "")
        output.setTextColor(Dipper.textColor)
        val raw = r.optString("raw")
        output.setText(if (raw.length > 100_000) raw.take(100_000) + "\n...(cut)" else raw)
    }

    companion object {
        const val EXTRA_FLOW_ID = "flow_id"
    }
}
