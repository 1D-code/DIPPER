package com.example.dipperproxy

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Burp-style crawler screen. The crawling itself lives in Crawler (plain network code);
 * this class is the UI: options, a live results list, and a details dialog per page.
 * Only crawl sites you are authorized to test.
 */
class CrawlerActivity : Activity() {

    private val pages = ArrayList<Crawler.Page>()          // UI thread only
    private val pending = ArrayList<Crawler.Page>()        // filled by worker threads, guarded by itself
    private val flushScheduled = AtomicBoolean(false)
    @Volatile private var queuedNow = 0
    private var crawler: Crawler? = null
    private var running = false
    private val ui = Handler(Looper.getMainLooper())

    private lateinit var urlField: EditText
    private lateinit var maxPagesField: EditText
    private lateinit var maxDepthField: EditText
    private lateinit var cbSubdomains: CheckBox
    private lateinit var cbRobots: CheckBox
    private lateinit var cbJs: CheckBox
    private lateinit var cbCert: CheckBox
    private lateinit var options: View
    private lateinit var optionsToggle: TextView
    private lateinit var run: Button
    private lateinit var status: TextView
    private lateinit var adapter: ArrayAdapter<CharSequence>

    private fun dp(v: Int) = Dipper.dp(this, v)

    // Same rule as the other tool screens: a leftover minimize bubble must not sit on top of this one.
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

        val topBar = Dipper.backBar(this, "CRAWLER", Dipper.purple)
        val minimize = Dipper.iconButton(this, R.drawable.ic_minimize, Dipper.muted).apply {
            setOnClickListener { Minimize.toOverlay(this@CrawlerActivity) }
        }
        topBar.addView(minimize, LinearLayout.LayoutParams(dp(40), dp(40)).apply { leftMargin = dp(8) })

        // ---- inputs ----
        urlField = field("Start URL, e.g. https://example.com", InputType.TYPE_TEXT_VARIATION_URI)
        val scope = FlowText.loadScope(this)
        if (scope.size == 1) urlField.setText("https://" + FlowText.cleanHost(scope[0].removePrefix("*.")))

        maxPagesField = field("200", InputType.TYPE_CLASS_NUMBER).apply { setText("200") }
        maxDepthField = field("3", InputType.TYPE_CLASS_NUMBER).apply { setText("3") }
        val numbers = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(labeled("Max pages (1-2000)", maxPagesField), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(labeled("Max depth (0-10)", maxDepthField),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
        }
        cbSubdomains = check("Include subdomains", Dipper.purple, false)
        cbRobots = check("Read robots.txt and sitemap.xml for hidden paths", Dipper.purple, true)
        cbJs = check("Look for endpoints inside JavaScript files", Dipper.purple, true)
        cbCert = check("Ignore certificate errors (self-signed / IP targets)", Dipper.orange, false)

        val hint = TextView(this).apply {
            text = "Follows links on the start host, lists the forms it finds (it never submits them), " +
                "and respects your Scope list. Only crawl sites you are allowed to test."
            textSize = 11f
            setTextColor(Dipper.muted)
        }
        val optionsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(numbers, lp(bottom = 4))
            addView(cbSubdomains)
            addView(cbRobots)
            addView(cbJs)
            addView(cbCert)
            addView(hint, lp(top = 4))
        }
        options = optionsBox

        optionsToggle = TextView(this).apply {
            textSize = 12f
            setTextColor(Dipper.blue)
            setPadding(0, dp(8), 0, dp(8))
            setOnClickListener { setOptionsVisible(options.visibility != View.VISIBLE) }
        }
        setOptionsVisible(true)

        run = Dipper.button(this, "Start Crawl", Dipper.purple, Color.WHITE).apply {
            setOnClickListener { if (running) stopCrawl() else startCrawl() }
        }
        status = TextView(this).apply {
            textSize = 12f
            setTextColor(Dipper.muted)
            setPadding(0, dp(8), 0, dp(6))
        }

        // ---- results list ----
        adapter = object : ArrayAdapter<CharSequence>(
            this, android.R.layout.simple_list_item_1, ArrayList<CharSequence>()
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val item = (convertView as? TextView) ?: TextView(context)
                item.text = getItem(position)
                item.textSize = 12f
                item.setTextColor(Dipper.textColor)
                item.gravity = Gravity.CENTER_VERTICAL
                item.setPadding(dp(12), dp(10), dp(12), dp(10))
                item.background = Dipper.rounded(context, Dipper.card, 8)
                return item
            }
        }
        adapter.setNotifyOnChange(false)
        val list = ListView(this).apply {
            this.adapter = this@CrawlerActivity.adapter
            divider = null
            dividerHeight = dp(6)
            setOnItemClickListener { _, _, pos, _ -> pages.getOrNull(pos)?.let { showDetails(it) } }
        }

        val copyAll = Dipper.button(this, "Copy all URLs", Dipper.card2, Dipper.textColor).apply {
            setOnClickListener {
                if (pages.isEmpty()) {
                    status.text = "Nothing to copy yet"
                } else {
                    Dipper.copy(this@CrawlerActivity, "Dipper crawl", pages.joinToString("\n") { it.url })
                    status.text = "Copied ${pages.size} URLs"
                }
            }
        }

        root.addView(topBar, lp(bottom = 10))
        root.addView(urlField, lp())
        root.addView(optionsToggle)
        root.addView(options, lp(bottom = 6))
        root.addView(run, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
        root.addView(status)
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(copyAll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(8) })
        setContentView(root)
    }

    override fun onDestroy() {
        crawler?.stop()
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---------------- running a crawl ----------------

    private val listener = object : Crawler.Listener {
        override fun onPage(page: Crawler.Page) {
            synchronized(pending) { pending.add(page) }
            scheduleFlush()
        }

        override fun onProgress(fetched: Int, queued: Int) {
            queuedNow = queued
        }

        override fun onFinished(stopped: Boolean) {
            ui.post {
                flush()
                setRunning(false)
                showSummary(stopped)
            }
        }
    }

    private fun startCrawl() {
        var raw = urlField.text.toString().trim()
        if (raw.isEmpty()) {
            status.setTextColor(Dipper.orange)
            status.text = "Enter a start URL first"
            return
        }
        if (!raw.contains("://")) raw = "https://$raw"
        val cfg = Crawler.Config(
            startUrl = raw,
            maxPages = (maxPagesField.text.toString().toIntOrNull() ?: 200).coerceIn(1, 2000),
            maxDepth = (maxDepthField.text.toString().toIntOrNull() ?: 3).coerceIn(0, 10),
            includeSubdomains = cbSubdomains.isChecked,
            useRobotsAndSitemap = cbRobots.isChecked,
            parseJs = cbJs.isChecked,
            ignoreCertErrors = cbCert.isChecked,
            scope = FlowText.loadScope(this)
        )

        pages.clear()
        synchronized(pending) { pending.clear() }
        adapter.clear()
        adapter.notifyDataSetChanged()

        val c = Crawler(cfg, listener)
        try {
            c.start()
        } catch (e: IllegalArgumentException) {
            status.setTextColor(Dipper.red)
            status.text = e.message ?: "Could not start"
            return
        }
        crawler = c
        setRunning(true)
        setOptionsVisible(false)
        status.setTextColor(Dipper.blue)
        status.text = "Crawling..."
    }

    private fun stopCrawl() {
        crawler?.stop()
        status.setTextColor(Dipper.muted)
        status.text = "Stopping..."
    }

    private fun setRunning(on: Boolean) {
        running = on
        run.text = if (on) "Stop" else "Start Crawl"
        run.background = Dipper.rippleRounded(this, if (on) Dipper.red else Dipper.purple, 12)
        run.setTextColor(Color.WHITE)
    }

    private fun scheduleFlush() {
        if (flushScheduled.compareAndSet(false, true)) {
            ui.postDelayed({
                flushScheduled.set(false)
                flush()
            }, 250)
        }
    }

    /** Move newly found pages from the worker-thread buffer into the list (UI thread). */
    private fun flush() {
        val batch = synchronized(pending) {
            val b = ArrayList(pending)
            pending.clear()
            b
        }
        if (batch.isNotEmpty()) {
            for (p in batch) {
                pages.add(p)
                adapter.add(rowSpan(p))
            }
            adapter.notifyDataSetChanged()
        }
        if (running) {
            status.setTextColor(Dipper.blue)
            status.text = "Crawling... ${pages.size} fetched, $queuedNow waiting"
        }
    }

    private fun showSummary(stopped: Boolean) {
        val ok = pages.count { it.status in 200..299 }
        val redirects = pages.count { it.status in 300..399 }
        val clientErr = pages.count { it.status in 400..499 }
        val serverErr = pages.count { it.status in 500..599 }
        val failed = pages.count { it.status == 0 }
        val forms = pages.sumOf { it.forms.size }
        status.setTextColor(Dipper.green)
        status.text = (if (stopped) "Stopped: " else "Done: ") + "${pages.size} URLs  " +
            "($ok ok, $redirects redirect, $clientErr 4xx, $serverErr 5xx, $failed failed)  -  $forms forms"
    }

    // ---------------- list rows + details ----------------

    private fun rowSpan(p: Crawler.Page): CharSequence {
        val label = if (p.status == 0) "ERR" else p.status.toString()
        val color = when {
            p.status == 0 || p.status >= 500 -> Dipper.red
            p.status >= 400 -> Dipper.orange
            p.status >= 300 -> Dipper.blue
            else -> Dipper.green
        }
        val sb = SpannableStringBuilder()
        fun add(t: String, c: Int, bold: Boolean = false) {
            val start = sb.length
            sb.append(t)
            sb.setSpan(ForegroundColorSpan(c), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (bold) sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        add(label, color, true)
        add("  ", Dipper.textColor)
        add(p.url.substringAfter("://"), Dipper.textColor)
        if (p.forms.isNotEmpty()) add("  [${p.forms.size} form${if (p.forms.size == 1) "" else "s"}]", Dipper.purple)
        return sb
    }

    private fun showDetails(p: Crawler.Page) {
        val sb = StringBuilder()
        sb.append(p.url).append("\n\n")
        sb.append(if (p.status == 0) "Failed: ${p.error}" else "Status: ${p.status}").append('\n')
        if (p.contentType.isNotEmpty()) sb.append("Type: ").append(p.contentType).append('\n')
        sb.append("Size: ${p.size} bytes\n")
        sb.append("Depth: ${p.depth}\n")
        sb.append("Found on: ${p.foundOn}\n")
        if (p.location.isNotEmpty()) sb.append("Redirects to: ").append(p.location).append('\n')
        sb.append("Links found on this page: ${p.linkCount}\n")
        if (p.forms.isNotEmpty()) {
            sb.append("\nForms (not submitted):\n")
            for (f in p.forms) {
                sb.append("  ${f.method} ${f.action}\n")
                if (f.fields.isNotEmpty()) sb.append("    fields: ${f.fields.joinToString(", ")}\n")
            }
        }
        AlertDialog.Builder(this, Dipper.DARK_DIALOG)
            .setTitle("Page")
            .setMessage(sb.toString())
            .setPositiveButton("Copy URL") { _, _ -> Dipper.copy(this, "Dipper URL", p.url) }
            .setNegativeButton("Close", null)
            .show()
    }

    // ---------------- small UI helpers ----------------

    private fun setOptionsVisible(visible: Boolean) {
        options.visibility = if (visible) View.VISIBLE else View.GONE
        optionsToggle.text = if (visible) "Options  \u25B4" else "Options  \u25BE"
    }

    private fun lp(top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(top); bottomMargin = dp(bottom)
        }

    private fun field(hint: String, inputKind: Int): EditText = EditText(this).apply {
        this.hint = hint
        setHintTextColor(Dipper.muted)
        setTextColor(Dipper.textColor)
        textSize = 13f
        isSingleLine = true
        background = Dipper.rounded(this@CrawlerActivity, Dipper.card)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        inputType = if (inputKind == InputType.TYPE_CLASS_NUMBER) {
            InputType.TYPE_CLASS_NUMBER
        } else {
            InputType.TYPE_CLASS_TEXT or inputKind or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
    }

    private fun labeled(label: String, input: EditText): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(this@CrawlerActivity).apply {
            text = label
            textSize = 11f
            setTextColor(Dipper.muted)
            setPadding(0, 0, 0, dp(3))
        })
        addView(input)
    }

    private fun check(label: String, tint: Int, checked: Boolean): CheckBox = CheckBox(this).apply {
        text = label
        textSize = 13f
        setTextColor(Dipper.textColor)
        buttonTintList = ColorStateList.valueOf(tint)
        isChecked = checked
    }
}
