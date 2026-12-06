package com.example.dipperproxy

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/** Holds the results of the last run, set just before starting ResultsActivity so a
 *  (possibly large) list never has to travel through an Intent extra. urlTemplate
 *  non-null means each hit has a real URL (File Buster) and tapping it opens that
 *  page's raw source; null means there's no single clean URL per hit (Intruder). */
object ReconResults {
    var hits: JSONArray = JSONArray()
    var urlTemplate: String? = null
    var title: String = "Results"
}

class ResultsActivity : Activity() {

    private var all: List<JSONObject> = emptyList()
    private var shown: List<JSONObject> = emptyList()
    private lateinit var adapter: ArrayAdapter<CharSequence>
    private lateinit var countText: TextView

    private fun dp(v: Int) = Dipper.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Dipper.loadTheme(this)
        window.statusBarColor = Dipper.bg
        window.navigationBarColor = Dipper.bg

        all = (0 until ReconResults.hits.length()).map { ReconResults.hits.getJSONObject(it) }
        shown = all

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(Dipper.bg)
        }

        val search = EditText(this).apply {
            hint = "Filter results"
            setHintTextColor(Dipper.muted)
            setTextColor(Dipper.textColor)
            textSize = 13f
            isSingleLine = true
            background = Dipper.rounded(this@ResultsActivity, Dipper.card)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { filter(s?.toString().orEmpty()) }
            })
        }
        countText = TextView(this).apply {
            textSize = 11f
            setTextColor(Dipper.muted)
            setPadding(dp(2), dp(6), 0, dp(6))
        }

        adapter = object : ArrayAdapter<CharSequence>(this, android.R.layout.simple_list_item_1, ArrayList()) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val item = (convertView as? TextView) ?: TextView(context)
                item.text = getItem(position)
                item.textSize = 12f
                item.typeface = Typeface.MONOSPACE
                item.setTextColor(Dipper.textColor)
                item.setPadding(dp(12), dp(12), dp(12), dp(12))
                item.background = Dipper.rounded(context, Dipper.card, 8)
                return item
            }
        }
        val list = ListView(this).apply {
            this.adapter = this@ResultsActivity.adapter
            divider = null
            dividerHeight = dp(6)
            setOnItemClickListener { _, _, pos, _ -> shown.getOrNull(pos)?.let { openHit(it) } }
        }

        val topBar = Dipper.backBar(this, ReconResults.title, Dipper.purple)
        root.addView(topBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })
        root.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(countText)
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        filter("")
    }

    private fun filter(q: String) {
        val needle = q.trim().lowercase()
        shown = if (needle.isEmpty()) all else all.filter { rowText(it).lowercase().contains(needle) }
        adapter.clear()
        adapter.addAll(shown.map { rowSpan(it) })
        countText.text = "Showing ${shown.size} of ${all.size}"
    }

    private fun rowText(h: JSONObject): String =
        "${h.optString("word")} ${h.optInt("status")} ${h.optString("error")}"

    private fun rowSpan(h: JSONObject): CharSequence {
        val status = h.optInt("status")
        val err = h.optString("error")
        val color = when {
            err.isNotEmpty() -> Dipper.red
            status in 200..299 -> Dipper.green
            status in 300..399 -> Dipper.blue
            status in 400..499 -> Dipper.orange
            status >= 500 -> Dipper.red
            else -> Dipper.muted
        }
        val sb = SpannableStringBuilder()
        fun add(t: String, c: Int, bold: Boolean = false) {
            val start = sb.length
            sb.append(t)
            sb.setSpan(ForegroundColorSpan(c), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (bold) sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        add(if (err.isNotEmpty()) "ERR" else status.toString(), color, true)
        add("  ", Dipper.textColor)
        add(h.optString("word"), Dipper.textColor)
        if (err.isEmpty()) {
            add("   ${h.optLong("size")}B  ${h.optLong("duration_ms")}ms", Dipper.muted)
        } else {
            add("   $err", Dipper.muted)
        }
        return sb
    }

    private fun openHit(h: JSONObject) {
        val template = ReconResults.urlTemplate
        if (template != null) {
            val url = template.replace("FUZZ", h.optString("word"))
            startActivity(Intent(this, SourceActivity::class.java).putExtra(SourceActivity.EXTRA_URL, url))
            return
        }
        // Intruder: no single clean URL per hit (could be a POST with the payload in the
        // body or a header), so show what we captured instead of fetching anything again.
        val err = h.optString("error")
        val body = StringBuilder()
            .append("Word: ${h.optString("word")}\n")
            .append(if (err.isNotEmpty()) "Error: $err\n" else "Status: ${h.optInt("status")}\n")
            .append("Size: ${h.optLong("size")} bytes\n")
            .append("Time: ${h.optLong("duration_ms")} ms")
        AlertDialog.Builder(this, Dipper.DARK_DIALOG)
            .setTitle("Result")
            .setMessage(body.toString())
            .setPositiveButton("Copy word") { _, _ -> Dipper.copy(this, "Dipper", h.optString("word")) }
            .setNegativeButton("Close", null)
            .show()
    }
}
