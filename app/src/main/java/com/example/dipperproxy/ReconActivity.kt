package com.example.dipperproxy

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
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
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import engine.Engine
import org.json.JSONArray
import org.json.JSONObject

/**
 * Recon tools, reimplemented natively in Go rather than wrapping the real nmap/ffuf
 * binaries (too large and uncertain to cross-compile and verify for Android here).
 * Dig = nslookup/dig; Port Map = nmap -sT (connect scan only, no OS/service fingerprinting);
 * File Buster = ffuf/dirbuster (substitutes wordlist lines for FUZZ in a URL); Burp jumps
 * back to the intercepting proxy, which is the rest of this app.
 */
class ReconActivity : Activity() {

    private enum class Tool { DIG, PORTMAP, BUSTER }
    private var active = Tool.DIG

    private lateinit var tabDig: ImageButton
    private lateinit var tabPort: ImageButton
    private lateinit var tabBurp: ImageButton
    private lateinit var tabBuster: ImageButton
    private lateinit var tabDecoder: ImageButton
    private lateinit var tabSequencer: ImageButton
    private lateinit var tabComparer: ImageButton
    private lateinit var digPanel: View
    private lateinit var portPanel: View
    private lateinit var busterPanel: View
    private lateinit var panelScroll: ScrollView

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

        // Opened from the Recon list on the main screen with one tool chosen: show just
        // that tool. With no tool given, fall back to the old all-tools screen.
        val requested: Tool? = when (intent.getStringExtra(EXTRA_TOOL)) {
            "dig" -> Tool.DIG
            "portmap" -> Tool.PORTMAP
            "buster" -> Tool.BUSTER
            else -> null
        }
        val screenTitle = when (requested) {
            Tool.DIG -> "DIG"
            Tool.PORTMAP -> "PORT MAP"
            Tool.BUSTER -> "FILE BUSTER"
            null -> "RECON"
        }
        val topBar = Dipper.backBar(this, screenTitle, Dipper.purple)
        val minimize = Dipper.iconButton(this, R.drawable.ic_minimize, Dipper.muted).apply {
            setOnClickListener { Minimize.toOverlay(this@ReconActivity) }
        }
        topBar.addView(minimize, LinearLayout.LayoutParams(dp(40), dp(40)).apply { leftMargin = dp(8) })

        val scope = FlowText.loadScope(this)
        digPanel = dnsCard(scope)
        portPanel = portScanCard(scope)
        busterPanel = fuzzCard()

        tabDig = toolButton(R.drawable.ic_dig, "Dig") { select(Tool.DIG) }
        tabPort = toolButton(R.drawable.ic_portmap, "Port Map") { select(Tool.PORTMAP) }
        tabBurp = toolButton(R.drawable.ic_bug, "Burp") {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            finish()
        }
        tabBuster = toolButton(R.drawable.ic_filebuster, "File Buster") { select(Tool.BUSTER) }
        tabDecoder = toolButton(R.drawable.ic_decoder, "Decoder") {
            startActivity(Intent(this, DecoderActivity::class.java))
        }
        tabSequencer = toolButton(R.drawable.ic_sequencer, "Sequencer") {
            startActivity(Intent(this, SequencerActivity::class.java))
        }
        tabComparer = toolButton(R.drawable.ic_comparer, "Comparer") {
            startActivity(Intent(this, ComparerActivity::class.java))
        }

        val gridRow1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 3f
            addView(labeledTool(tabDig, "Dig"), eq())
            addView(labeledTool(tabPort, "Port Map"), eq(8))
            addView(labeledTool(tabBurp, "Burp"), eq(8))
        }
        val gridRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 3f
            addView(labeledTool(tabBuster, "File Buster"), eq())
            addView(labeledTool(tabDecoder, "Decoder"), eq(8))
            addView(labeledTool(tabSequencer, "Sequencer"), eq(8))
        }
        val gridRow3 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 3f
            addView(labeledTool(tabComparer, "Comparer"), eq())
            addView(View(this@ReconActivity), eq(8))
            addView(View(this@ReconActivity), eq(8))
        }
        val toolGrid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(gridRow1, lp(bottom = 10))
            addView(gridRow2, lp(bottom = 10))
            addView(gridRow3)
        }

        val scroll = ScrollView(this)
        panelScroll = scroll
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(digPanel)
        col.addView(portPanel)
        col.addView(busterPanel)
        col.addView(TextView(this).apply { text = ""; setPadding(0, 0, 0, dp(20)) }) // breathing room
        scroll.addView(col)

        root.addView(topBar, lp(bottom = 10))
        if (requested == null) root.addView(toolGrid, lp(bottom = 12))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        select(requested ?: Tool.DIG)
    }

    private fun eq(leftMargin: Int = 0) =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { this.leftMargin = dp(leftMargin) }

    private fun toolButton(icon: Int, label: String, onClick: () -> Unit): ImageButton =
        Dipper.iconButton(this, icon, Dipper.muted, Dipper.card2, size = 44).apply {
            contentDescription = label
            setOnClickListener { onClick() }
        }

    private fun labeledTool(btn: ImageButton, label: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            // Make the whole cell (icon + caption) tappable, not just the 44dp icon.
            isClickable = true
            setOnClickListener { btn.performClick() }
            addView(btn, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(TextView(this@ReconActivity).apply {
                text = label
                textSize = 9f
                gravity = Gravity.CENTER_HORIZONTAL
                setTextColor(Dipper.muted)
                setPadding(0, dp(3), 0, 0)
            })
        }

    private fun select(tool: Tool) {
        active = tool
        // Tapping a tab should reveal its panel: drop the keyboard (it can sit over the
        // panel) and scroll back to the top so the newly shown card is actually in view.
        currentFocus?.clearFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(window.decorView.windowToken, 0)
        if (::panelScroll.isInitialized) panelScroll.scrollTo(0, 0)
        digPanel.visibility = if (tool == Tool.DIG) View.VISIBLE else View.GONE
        portPanel.visibility = if (tool == Tool.PORTMAP) View.VISIBLE else View.GONE
        busterPanel.visibility = if (tool == Tool.BUSTER) View.VISIBLE else View.GONE
        val tabs = listOf(tabDig to Tool.DIG, tabPort to Tool.PORTMAP, tabBuster to Tool.BUSTER)
        for ((btn, t) in tabs) {
            val on = t == tool
            btn.background = Dipper.rippleRounded(this, if (on) Dipper.purple else Dipper.card2, 22)
            btn.imageTintList = ColorStateList.valueOf(if (on) Color.WHITE else Dipper.muted)
        }
    }

    // ---------------- shared helpers ----------------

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

    private fun field(hint: String, monospace: Boolean = false, lines: Int = 1): EditText = EditText(this).apply {
        this.hint = hint
        setHintTextColor(Dipper.muted)
        setTextColor(Dipper.textColor)
        textSize = 13f
        if (monospace) typeface = Typeface.MONOSPACE
        background = Dipper.rounded(this@ReconActivity, Dipper.card)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        if (lines > 1) {
            minLines = lines
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        } else {
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        }
    }

    private fun outputBox(): TextView = TextView(this).apply {
        typeface = Typeface.MONOSPACE
        textSize = 12f
        setTextColor(Dipper.green)
        setTextIsSelectable(true)
        setPadding(dp(10), dp(10), dp(10), dp(10))
        text = ""
    }

    private fun card(vararg views: View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = Dipper.rounded(this@ReconActivity, Dipper.card, 14)
            views.forEach { addView(it, lp(bottom = 8)) }
        }

    private fun runInBackground(button: Button, status: TextView, busyText: String, work: () -> Unit) {
        button.isEnabled = false
        status.setTextColor(Dipper.blue)
        status.text = busyText
        Thread {
            try {
                work()
            } finally {
                runOnUiThread { button.isEnabled = true }
            }
        }.start()
    }

    // ---------------- Dig (DNS lookup) ----------------

    private fun dnsCard(scope: List<String>): LinearLayout {
        val host = field("Host or URL, e.g. example.com").apply {
            if (scope.size == 1) setText(scope[0])
        }
        val status = TextView(this).apply { textSize = 12f; setTextColor(Dipper.muted) }
        val out = outputBox()
        val run = Dipper.button(this, "Lookup", Dipper.purple, Color.WHITE)

        fun doLookup(raw: String) {
            val h = FlowText.cleanHost(raw)
            if (h.isEmpty()) { status.text = "Enter a host first"; status.setTextColor(Dipper.orange); return }
            runInBackground(run, status, "Looking up $h...") {
                val r = JSONObject(Engine.dnsLookup(h))
                runOnUiThread { renderDns(r, status, out) }
            }
        }
        run.setOnClickListener { doLookup(host.text.toString()) }

        // Auto-dig: if what's typed/pasted already looks like a URL (has a scheme or a
        // path), clean it and run the lookup without waiting for a button tap.
        val debounce = Handler(Looper.getMainLooper())
        var pending: Runnable? = null
        host.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                pending?.let { debounce.removeCallbacks(it) }
                val text = s?.toString().orEmpty()
                if (!FlowText.looksLikeUrl(text)) return
                val r = Runnable {
                    val cleaned = FlowText.cleanHost(text)
                    if (cleaned.isNotEmpty() && cleaned != text) {
                        host.setText(cleaned)
                        host.setSelection(cleaned.length)
                    }
                    doLookup(cleaned)
                }
                pending = r
                debounce.postDelayed(r, 500)
            }
        })

        return card(sectionTitle("Dig"), host, run, status, out)
    }

    private fun renderDns(r: JSONObject, status: TextView, out: TextView) {
        val err = r.optString("error")
        if (err.isNotEmpty() && r.optJSONArray("a") == null && r.optJSONArray("aaaa") == null) {
            status.setTextColor(Dipper.red)
            status.text = "Failed (${r.optLong("duration_ms")} ms)"
            out.setTextColor(Dipper.red)
            out.text = err
            return
        }
        status.setTextColor(Dipper.green)
        status.text = "Done in ${r.optLong("duration_ms")} ms"
        out.setTextColor(Dipper.textColor)
        val sb = StringBuilder()
        fun section(label: String, arr: JSONArray?) {
            if (arr == null || arr.length() == 0) return
            sb.append(label).append(":\n")
            for (i in 0 until arr.length()) sb.append("  ").append(arr.getString(i)).append("\n")
        }
        section("A", r.optJSONArray("a"))
        section("AAAA", r.optJSONArray("aaaa"))
        if (r.optString("cname").isNotEmpty()) sb.append("CNAME:\n  ${r.getString("cname")}\n")
        section("MX", r.optJSONArray("mx"))
        section("NS", r.optJSONArray("ns"))
        section("TXT", r.optJSONArray("txt"))
        out.text = if (sb.isEmpty()) "(no records found)" else sb.toString().trimEnd()
    }

    // ---------------- Port Map (port scan) ----------------

    private fun portScanCard(scope: List<String>): LinearLayout {
        val host = field("Host or IP, e.g. 192.168.1.1").apply {
            if (scope.size == 1) setText(scope[0])
        }
        val ports = field("Ports (blank = common list), e.g. 22,80,8000-8100")
        val status = TextView(this).apply { textSize = 12f; setTextColor(Dipper.muted) }
        val out = outputBox()
        val run = Dipper.button(this, "Scan", Dipper.purple, Color.WHITE)

        run.setOnClickListener {
            val h = FlowText.cleanHost(host.text.toString())
            if (h.isEmpty()) { status.text = "Enter a host first"; status.setTextColor(Dipper.orange); return@setOnClickListener }
            val p = ports.text.toString().trim()
            runInBackground(run, status, "Scanning $h...") {
                val r = JSONObject(Engine.portScan(h, p))
                runOnUiThread { renderScan(r, status, out) }
            }
        }
        return card(
            sectionTitle("Port Map"),
            TextView(this).apply {
                text = "TCP connect scan (like nmap -sT). Open ports with no passive banner get " +
                    "one HTTP probe for a Server header. No OS fingerprinting, no raw/SYN scanning."
                textSize = 11f; setTextColor(Dipper.muted); setPadding(0, 0, 0, dp(4))
            },
            host, ports, run, status, out
        )
    }

    private fun renderScan(r: JSONObject, status: TextView, out: TextView) {
        val err = r.optString("error")
        if (err.isNotEmpty()) {
            status.setTextColor(Dipper.red)
            status.text = "Failed"
            out.setTextColor(Dipper.red)
            out.text = err
            return
        }
        val open = r.optJSONArray("open") ?: JSONArray()
        status.setTextColor(Dipper.green)
        status.text = "Scanned ${r.optInt("scanned")} ports in ${r.optLong("duration_ms")} ms -- " +
            "${open.length()} open, ${r.optInt("closed")} closed, ${r.optInt("filtered")} filtered"
        out.setTextColor(Dipper.textColor)
        if (open.length() == 0) {
            out.text = "(no open ports found)"
            return
        }
        val sb = StringBuilder()
        for (i in 0 until open.length()) {
            val p = open.getJSONObject(i)
            sb.append(p.optInt("port"))
            val svc = p.optString("service")
            if (svc.isNotEmpty()) sb.append("  ").append(svc)
            sb.append("\n")
            val banner = p.optString("banner")
            if (banner.isNotEmpty()) sb.append("    ").append(banner).append("\n")
        }
        out.text = sb.toString().trimEnd()
    }

    // ---------------- File Buster (content/directory fuzzing) ----------------

    private fun fuzzCard(): LinearLayout {
        var wordlistText = ""
        val url = field("URL with FUZZ, e.g. https://example.com/FUZZ")
        val wordStatus = TextView(this).apply {
            textSize = 12f
            setTextColor(Dipper.muted)
            text = WordlistManager.summary("")
        }

        // Declared before anything that touches wordlistText, so every place that
        // changes it (Edit, Download, or typing extensions) can call this -- a local
        // function can't be called from a closure written earlier in the same scope.
        // Known extensions as tick boxes, plus a free-text box for anything else. Both feed
        // one combined list, so ticking ".php" and also typing ".php" doesn't try it twice.
        val knownExts = listOf(
            ".php", ".html", ".js", ".txt",
            ".json", ".xml", ".asp", ".aspx",
            ".jsp", ".bak", ".old", ".zip",
            ".sql", ".env", ".log", ".conf"
        )
        val extChecks = knownExts.map { ext ->
            CheckBox(this).apply {
                text = ext
                textSize = 12f
                setTextColor(Dipper.textColor)
                buttonTintList = ColorStateList.valueOf(Dipper.purple)
            }
        }
        val extensions = field("Other extensions, e.g. .cgi, .tar.gz  (comma separated)")
        val extCount = TextView(this).apply { textSize = 11f; setTextColor(Dipper.muted) }
        val fuzzWordCap = 5000 // must match the cap in engine/recon.go's Fuzz

        fun mergedExtensionText(): String {
            val picked = extChecks.filter { it.isChecked }.map { it.text.toString() }
            val typed = extensions.text.toString().split(Regex("[,;\\s]+"))
                .filter { it.isNotEmpty() }
                .map { if (it.startsWith(".")) it else ".$it" }
            return (picked + typed).distinctBy { it.lowercase() }.joinToString(", ")
        }
        fun currentExtensions() = WordlistExtensions.parseExtensions(mergedExtensionText())

        fun refreshExtCount() {
            val exts = currentExtensions()
            if (exts.isEmpty()) {
                extCount.text = ""
                return
            }
            val count = WordlistExtensions.expandedCount(wordlistText, exts)
            extCount.setTextColor(if (count > fuzzWordCap) Dipper.orange else Dipper.muted)
            extCount.text = "${exts.joinToString(", ")} -- $count total requests" +
                if (count > fuzzWordCap) " (capped to $fuzzWordCap)" else ""
        }
        extensions.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { refreshExtCount() }
        })
        extChecks.forEach { it.setOnCheckedChangeListener { _, _ -> refreshExtCount() } }

        val clearExts = TextView(this).apply {
            text = "Clear"
            textSize = 12f
            setTextColor(Dipper.blue)
            setPadding(dp(8), dp(4), 0, dp(4))
            setOnClickListener {
                extChecks.forEach { it.isChecked = false }
                extensions.setText("")
            }
        }
        val extHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@ReconActivity).apply {
                text = "Try these file extensions"
                textSize = 12f
                setTextColor(Dipper.muted)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(clearExts)
        }
        val extGrid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            for (rowChecks in extChecks.chunked(4)) {
                addView(LinearLayout(this@ReconActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    for (cb in rowChecks) {
                        addView(cb, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    }
                })
            }
        }
        val extBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(extHeader)
            addView(extGrid)
            addView(extensions, lp(top = 4))
        }

        val editBtn = Dipper.button(this, "Edit Wordlist", Dipper.card2).apply {
            setOnClickListener {
                WordlistManager.editDialog(this@ReconActivity, wordlistText, wordStatus) {
                    wordlistText = it
                    refreshExtCount()
                }
            }
        }
        val download = Dipper.iconButton(this, R.drawable.ic_download, Dipper.blue, Dipper.card2).apply {
            setOnClickListener {
                WordlistManager.showPicker(this@ReconActivity, wordStatus) {
                    wordlistText = it
                    refreshExtCount()
                }
            }
        }
        val wordlistRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(editBtn, LinearLayout.LayoutParams(0, dp(44), 1f))
            addView(download, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(8) })
        }

        val status = TextView(this).apply { textSize = 12f; setTextColor(Dipper.muted) }
        val run = Dipper.button(this, "Bust", Dipper.purple, Color.WHITE)
        val viewResults = Dipper.button(this, "View Results", Dipper.card2, Dipper.muted).apply {
            isEnabled = false
            setOnClickListener {
                startActivity(Intent(this@ReconActivity, ResultsActivity::class.java))
            }
        }
        val hide404 = CheckBox(this).apply {
            text = "Hide 404 responses"
            textSize = 13f
            setTextColor(Dipper.textColor)
            buttonTintList = ColorStateList.valueOf(Dipper.purple)
            isChecked = true
        }
        val insecure = CheckBox(this).apply {
            text = "Ignore certificate errors (self-signed / IP targets)"
            textSize = 13f
            setTextColor(Dipper.textColor)
            buttonTintList = ColorStateList.valueOf(Dipper.orange)
            isChecked = false
        }

        run.setOnClickListener {
            val u = url.text.toString().trim()
            if (u.isEmpty()) { status.text = "Enter a URL first"; status.setTextColor(Dipper.orange); return@setOnClickListener }
            if (wordlistText.isBlank()) { status.text = "Load or edit a wordlist first"; status.setTextColor(Dipper.orange); return@setOnClickListener }
            val exts = currentExtensions()
            val finalWordlist = WordlistExtensions.expand(wordlistText, exts)
            val hide = if (hide404.isChecked) "404" else ""
            viewResults.isEnabled = false
            runInBackground(run, status, "Busting...") {
                val r = JSONObject(Engine.fuzz(u, finalWordlist, hide, insecure.isChecked))
                runOnUiThread { renderFuzz(r, u, status, viewResults) }
            }
        }
        return card(
            sectionTitle("File Buster"),
            TextView(this).apply {
                text = "Finds files and directories by trying each wordlist entry in place of FUZZ. " +
                    "Add extensions below to test file types (.php, .env, .bak, ...) without a separate " +
                    "wordlist for each. Results open on their own screen -- tap a hit there to view its page source."
                textSize = 11f; setTextColor(Dipper.muted); setPadding(0, 0, 0, dp(4))
            },
            url, wordlistRow, wordStatus, extBox, extCount, hide404, insecure, run, status, viewResults
        )
    }

    private fun renderFuzz(r: JSONObject, urlTemplate: String, status: TextView, viewResults: Button) {
        val err = r.optString("error")
        if (err.isNotEmpty()) {
            status.setTextColor(Dipper.red)
            status.text = err
            return
        }
        val hits = r.optJSONArray("hits") ?: JSONArray()
        status.setTextColor(Dipper.green)
        status.text = "Tried ${r.optInt("total")} words in ${r.optLong("duration_ms")} ms -- ${hits.length()} shown"

        ReconResults.hits = hits
        ReconResults.urlTemplate = urlTemplate
        ReconResults.title = "File Buster Results"
        viewResults.isEnabled = hits.length() > 0
        viewResults.background = Dipper.rippleRounded(this, if (hits.length() > 0) Dipper.purple else Dipper.card2, 12)
        viewResults.setTextColor(if (hits.length() > 0) Color.WHITE else Dipper.muted)
        if (hits.length() > 0) {
            startActivity(Intent(this, ResultsActivity::class.java))
        }
    }

    companion object {
        const val EXTRA_TOOL = "tool"
    }
}
