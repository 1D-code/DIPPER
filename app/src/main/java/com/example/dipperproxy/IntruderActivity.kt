package com.example.dipperproxy

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import engine.Engine
import org.json.JSONObject

/**
 * Burp's actual Intruder: edit a captured request, replace one or more values with the
 * literal text FUZZ, paste a wordlist, and attack. Reuses the same raw-request format
 * and sending logic as Repeater, just run once per wordlist line.
 */
class IntruderActivity : Activity() {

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
            Toast.makeText(this, "This entry can't be attacked", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val draft = JSONObject(draftJson)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(Dipper.bg)
        }
        val topBar = Dipper.backBar(this, "INTRUDER", Dipper.purple)
        val minimize = Dipper.iconButton(this, R.drawable.ic_minimize, Dipper.muted).apply {
            setOnClickListener { Minimize.toOverlay(this@IntruderActivity) }
        }
        topBar.addView(minimize, LinearLayout.LayoutParams(dp(40), dp(40)).apply { leftMargin = dp(8) })

        val info = TextView(this).apply {
            textSize = 12f
            setTextColor(Dipper.muted)
            text = "Replace a value with FUZZ, add a wordlist, then tap Attack."
            setPadding(0, 0, 0, dp(8))
        }

        val editor = CodeView(this).apply {
            mode = CodeView.Mode.HTTP
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(Dipper.textColor)
            background = Dipper.rounded(this@IntruderActivity, Dipper.card)
            setGutterColors(Dipper.muted, Dipper.card2)
            setPadding(dp(10), dp(10), dp(44), dp(10))
            gravity = Gravity.TOP or Gravity.START
            // Same reasoning as Repeater: raw keyboard input, so FUZZ markers and any
            // payload characters survive typing exactly as written.
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setText(draft.getString("raw"))
        }
        val editorCopy = Dipper.iconButton(this, R.drawable.ic_copy, Dipper.muted, Dipper.card).apply {
            setOnClickListener { Dipper.copy(this@IntruderActivity, "Dipper request", editor.text.toString()) }
        }
        val editorBox = FrameLayout(this).apply {
            addView(editor, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(editorCopy, FrameLayout.LayoutParams(dp(34), dp(34)).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = dp(6); rightMargin = dp(6)
            })
        }

        var wordlistText = ""
        val wordStatus = TextView(this).apply {
            textSize = 12f
            setTextColor(Dipper.muted)
            text = WordlistManager.summary("")
        }
        val editWordlist = Dipper.button(this, "Edit Wordlist", Dipper.card2).apply {
            setOnClickListener {
                WordlistManager.editDialog(this@IntruderActivity, wordlistText, wordStatus) { wordlistText = it }
            }
        }
        val download = Dipper.iconButton(this, R.drawable.ic_download, Dipper.blue, Dipper.card2).apply {
            setOnClickListener {
                WordlistManager.showPicker(this@IntruderActivity, wordStatus) { wordlistText = it }
            }
        }
        val wordlistRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(editWordlist, LinearLayout.LayoutParams(0, dp(44), 1f))
            addView(download, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(8) })
        }

        val hide404 = CheckBox(this).apply {
            text = "Hide 404 responses"
            textSize = 13f
            setTextColor(Dipper.textColor)
            buttonTintList = ColorStateList.valueOf(Dipper.purple)
            isChecked = false
        }
        val insecure = CheckBox(this).apply {
            text = "Ignore certificate errors (self-signed / IP targets)"
            textSize = 13f
            setTextColor(Dipper.textColor)
            buttonTintList = ColorStateList.valueOf(Dipper.orange)
            isChecked = false
        }
        val status = TextView(this).apply { textSize = 12f; setTextColor(Dipper.muted) }
        val attack = Dipper.button(this, "Attack", Dipper.purple, Color.WHITE)
        attack.setOnClickListener {
            val raw = editor.text.toString()
            if (!raw.contains("FUZZ")) {
                status.setTextColor(Dipper.orange)
                status.text = "Mark a position with the literal text FUZZ first"
                return@setOnClickListener
            }
            if (wordlistText.isBlank()) {
                status.setTextColor(Dipper.orange)
                status.text = "Load or edit a wordlist first"
                return@setOnClickListener
            }
            attack.isEnabled = false
            status.setTextColor(Dipper.blue)
            status.text = "Attacking..."
            val hide = if (hide404.isChecked) "404" else ""
            Thread {
                val result = try {
                    JSONObject(Engine.intruder(raw, wordlistText, hide, insecure.isChecked))
                } catch (e: Exception) {
                    JSONObject().put("error", e.toString())
                }
                runOnUiThread {
                    attack.isEnabled = true
                    showResult(result, status)
                }
            }.start()
        }

        root.addView(topBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })
        root.addView(info)
        root.addView(editorBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(wordlistRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        root.addView(wordStatus, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })
        root.addView(hide404, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })
        root.addView(insecure, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(2) })
        root.addView(attack, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
        ).apply { topMargin = dp(8) })
        root.addView(status, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })
        setContentView(root)
    }

    private fun showResult(r: JSONObject, status: TextView) {
        val err = r.optString("error")
        if (err.isNotEmpty()) {
            status.setTextColor(Dipper.red)
            status.text = err
            return
        }
        val hits = r.optJSONArray("hits") ?: org.json.JSONArray()
        status.setTextColor(Dipper.green)
        status.text = "Tried ${r.optInt("total")} payloads in ${r.optLong("duration_ms")} ms -- ${hits.length()} shown"

        ReconResults.hits = hits
        ReconResults.urlTemplate = null // a hit here might be a POST body payload, not a clean GET-able URL
        ReconResults.title = "Intruder Results"
        startActivity(Intent(this, ResultsActivity::class.java))
    }

    companion object {
        const val EXTRA_FLOW_ID = "flow_id"
    }
}
