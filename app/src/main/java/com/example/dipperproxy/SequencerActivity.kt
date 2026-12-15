package com.example.dipperproxy

import android.content.Intent
import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import engine.Engine
import org.json.JSONObject
import kotlin.math.ln

/**
 * Burp's Sequencer, scoped honestly: real Sequencer runs a certified statistical battery
 * (FIPS tests, chi-square, etc.) that this does not attempt to reproduce. What's here is
 * a small set of plain, verifiable checks -- duplicate detection, length consistency, and
 * a real Shannon-entropy estimate per character position -- which is enough to catch the
 * mistakes that actually show up in practice (predictable or short tokens, outright
 * repeats) without overclaiming certified rigor.
 */
class SequencerActivity : Activity() {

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
        val draftJson = if (id >= 0) Engine.repeaterDraft(id) else ""

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(Dipper.bg)
        }
        val topBar = Dipper.backBar(this, "SEQUENCER", Dipper.purple)
        val minimize = Dipper.iconButton(this, R.drawable.ic_minimize, Dipper.muted).apply {
            setOnClickListener { Minimize.toOverlay(this@SequencerActivity) }
        }
        topBar.addView(minimize, LinearLayout.LayoutParams(dp(40), dp(40)).apply { leftMargin = dp(8) })

        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val reportBox = reportBox()

        if (draftJson.isNotEmpty()) {
            col.addView(captureCard(JSONObject(draftJson).getString("raw"), reportBox))
            col.addView(View(this), lp(top = 12)) // spacer
        }
        col.addView(manualCard(reportBox))
        col.addView(reportBox, lp(top = 12))
        col.addView(TextView(this).apply { text = ""; setPadding(0, 0, 0, dp(20)) })

        scroll.addView(col)
        root.addView(topBar, lp(bottom = 10))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun lp(top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(top); bottomMargin = dp(bottom)
        }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Dipper.purple)
        setPadding(0, 0, 0, dp(6))
    }

    private fun card(vararg views: View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = Dipper.rounded(this@SequencerActivity, Dipper.card, 14)
            views.forEach { addView(it, lp(bottom = 8)) }
        }

    // ---------------- capture mode ----------------

    private fun captureCard(rawDraft: String, reportBox: TextView): LinearLayout {
        val editor = CodeView(this).apply {
            mode = CodeView.Mode.HTTP
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(Dipper.textColor)
            background = Dipper.rounded(this@SequencerActivity, Dipper.card2)
            setGutterColors(Dipper.muted, Dipper.card)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setText(rawDraft)
        }
        val startField = EditText(this).apply {
            hint = "Text right before the token, e.g. session="
            setHintTextColor(Dipper.muted)
            setTextColor(Dipper.textColor)
            textSize = 12f
            isSingleLine = true
            background = Dipper.rounded(this@SequencerActivity, Dipper.card2)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        val endField = EditText(this).apply {
            hint = "Text right after the token, e.g. ; (blank = rest of line/body)"
            setHintTextColor(Dipper.muted)
            setTextColor(Dipper.textColor)
            textSize = 12f
            isSingleLine = true
            background = Dipper.rounded(this@SequencerActivity, Dipper.card2)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        val countField = EditText(this).apply {
            hint = "Samples (default 100, max 500)"
            setHintTextColor(Dipper.muted)
            setTextColor(Dipper.textColor)
            textSize = 12f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_NUMBER
            background = Dipper.rounded(this@SequencerActivity, Dipper.card2)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        val insecure = CheckBox(this).apply {
            text = "Ignore certificate errors (self-signed / IP targets)"
            textSize = 13f
            setTextColor(Dipper.textColor)
            buttonTintList = ColorStateList.valueOf(Dipper.orange)
        }
        val status = TextView(this).apply { textSize = 12f; setTextColor(Dipper.muted) }
        val run = Dipper.button(this, "Capture", Dipper.purple, Color.WHITE)
        run.setOnClickListener {
            val count = countField.text.toString().toLongOrNull() ?: 100L
            run.isEnabled = false
            status.setTextColor(Dipper.blue)
            status.text = "Capturing..."
            Thread {
                val r = try {
                    JSONObject(Engine.capture(editor.text.toString(), startField.text.toString(), endField.text.toString(), count, insecure.isChecked))
                } catch (e: Exception) {
                    JSONObject().put("error", e.toString())
                }
                runOnUiThread {
                    run.isEnabled = true
                    val err = r.optString("error")
                    if (err.isNotEmpty()) {
                        status.setTextColor(Dipper.red)
                        status.text = err
                        return@runOnUiThread
                    }
                    val tokensArr = r.optJSONArray("tokens")
                    val tokens = (0 until (tokensArr?.length() ?: 0)).map { tokensArr!!.getString(it) }
                    val errCount = r.optJSONArray("errors")?.length() ?: 0
                    status.setTextColor(if (tokens.isEmpty()) Dipper.red else Dipper.green)
                    status.text = "Captured ${tokens.size} of ${r.optLong("total")} in ${r.optLong("duration_ms")} ms" +
                        (if (errCount > 0) " ($errCount failed -- check the markers)" else "")
                    if (tokens.isNotEmpty()) reportBox.text = render(analyze(tokens))
                }
            }.start()
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = Dipper.rounded(this@SequencerActivity, Dipper.card, 14)
            addView(sectionTitle("Capture"), lp(bottom = 8))
            addView(
                TextView(this@SequencerActivity).apply {
                    text = "Sends this request repeatedly (unchanged) and pulls a token out of each " +
                        "response using the start/end markers below."
                    textSize = 11f; setTextColor(Dipper.muted)
                },
                lp(bottom = 8)
            )
            addView(editor, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(130)).apply { bottomMargin = dp(8) })
            listOf(startField, endField, countField, insecure, run, status).forEach { addView(it, lp(bottom = 8)) }
        }
    }

    // ---------------- manual mode ----------------

    private fun manualCard(reportBox: TextView): LinearLayout {
        val paste = CodeView(this).apply {
            mode = CodeView.Mode.PLAIN
            hint = "Paste tokens here, one per line"
            setHintTextColor(Dipper.muted)
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(Dipper.textColor)
            background = Dipper.rounded(this@SequencerActivity, Dipper.card2)
            setGutterColors(Dipper.muted, Dipper.card)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            minLines = 6
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        }
        val status = TextView(this).apply { textSize = 12f; setTextColor(Dipper.muted) }
        val analyze = Dipper.button(this, "Analyze", Dipper.purple, Color.WHITE)
        analyze.setOnClickListener {
            val tokens = paste.text.toString().split("\n").map { it.trim() }.filter { it.isNotEmpty() }
            if (tokens.size < 2) {
                status.setTextColor(Dipper.orange)
                status.text = "Paste at least 2 tokens to get a meaningful analysis"
                return@setOnClickListener
            }
            status.setTextColor(Dipper.green)
            status.text = "Analyzed ${tokens.size} tokens"
            reportBox.text = render(analyze(tokens))
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = Dipper.rounded(this@SequencerActivity, Dipper.card, 14)
            addView(sectionTitle("Manual"), lp(bottom = 8))
            addView(
                TextView(this@SequencerActivity).apply {
                    text = "Already have tokens from History or somewhere else? Paste them directly."
                    textSize = 11f; setTextColor(Dipper.muted)
                },
                lp(bottom = 8)
            )
            addView(paste, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(160)).apply { bottomMargin = dp(8) })
            listOf(analyze, status).forEach { addView(it, lp(bottom = 8)) }
        }
    }

    // ---------------- report ----------------

    private fun reportBox(): TextView = TextView(this).apply {
        typeface = Typeface.MONOSPACE
        textSize = 12f
        setTextColor(Dipper.textColor)
        setTextIsSelectable(true)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        background = Dipper.rounded(this@SequencerActivity, Dipper.card, 14)
        text = "Capture or paste tokens above to see a report here."
    }

    private data class Report(
        val count: Int,
        val lengths: Map<Int, Int>,
        val duplicates: Int,
        val alphabetSize: Int,
        val mostCommonLength: Int,
        val sampledAtLength: Int,
        val avgEntropyBitsPerChar: Double,
        val estimatedTotalEntropyBits: Double,
        val warnings: List<String>,
    )

    /** Shannon entropy per character position, computed only over tokens at the most
     *  common length (mixing lengths would misalign positions and give nonsense). */
    private fun analyze(tokens: List<String>): Report {
        val lengths = tokens.groupingBy { it.length }.eachCount()
        val duplicates = tokens.size - tokens.toSet().size
        val alphabet = tokens.joinToString("").toSet()
        val mostCommonLength = lengths.maxByOrNull { it.value }?.key ?: 0
        val sameLength = tokens.filter { it.length == mostCommonLength }

        var avgEntropy = 0.0
        if (mostCommonLength > 0 && sameLength.size > 1) {
            var total = 0.0
            for (pos in 0 until mostCommonLength) {
                val counts = HashMap<Char, Int>()
                for (t in sameLength) counts[t[pos]] = (counts[t[pos]] ?: 0) + 1
                val n = sameLength.size.toDouble()
                var posEntropy = 0.0
                for (c in counts.values) {
                    val p = c / n
                    posEntropy -= p * (ln(p) / ln(2.0))
                }
                total += posEntropy
            }
            avgEntropy = total / mostCommonLength
        }

        val warnings = mutableListOf<String>()
        if (duplicates > 0) {
            warnings.add("$duplicates exact duplicate token(s). A real source of randomness should essentially never repeat in a small sample.")
        }
        if (alphabet.size <= 2 && tokens.isNotEmpty()) {
            warnings.add("Only ${alphabet.size} distinct character(s) used across every sample.")
        }
        if (lengths.size > 1) {
            warnings.add("Length varies across samples (${lengths.keys.sorted().joinToString(", ")}); " +
                "the entropy estimate below only covers the ${sameLength.size} of ${tokens.size} tokens that are $mostCommonLength characters long.")
        }
        if (sameLength.size > 1 && mostCommonLength > 0 && avgEntropy < 2.0) {
            warnings.add("Average entropy per character is low (${"%.2f".format(avgEntropy)} bits). " +
                "A healthy alphanumeric token usually has well above 4 bits per character.")
        }

        return Report(
            tokens.size, lengths, duplicates, alphabet.size, mostCommonLength, sameLength.size,
            avgEntropy, avgEntropy * mostCommonLength, warnings
        )
    }

    private fun render(r: Report): String {
        val sb = StringBuilder()
        sb.append("Samples:        ${r.count}\n")
        sb.append("Duplicates:     ${r.duplicates}\n")
        sb.append("Alphabet size:  ${r.alphabetSize} distinct characters\n")
        sb.append("Lengths seen:   ${r.lengths.entries.sortedByDescending { it.value }.joinToString(", ") { "${it.key} chars x${it.value}" }}\n")
        if (r.sampledAtLength > 1) {
            sb.append("\nEntropy estimate (over the ${r.sampledAtLength} tokens at the most common length, ${r.mostCommonLength} chars):\n")
            sb.append("  ${"%.2f".format(r.avgEntropyBitsPerChar)} bits/character\n")
            sb.append("  ~${"%.0f".format(r.estimatedTotalEntropyBits)} bits total per token\n")
        } else {
            sb.append("\n(Need at least 2 same-length tokens for an entropy estimate.)\n")
        }
        if (r.warnings.isNotEmpty()) {
            sb.append("\n--- Worth a closer look ---\n")
            r.warnings.forEach { sb.append("\u26A0 ").append(it).append("\n") }
        } else {
            sb.append("\nNo obvious red flags in these simple checks. This is not a certified " +
                "randomness test -- it's a plain entropy and duplicate check, not Burp's full statistical battery.\n")
        }
        return sb.toString().trimEnd()
    }

    companion object {
        const val EXTRA_FLOW_ID = "flow_id"
    }
}
