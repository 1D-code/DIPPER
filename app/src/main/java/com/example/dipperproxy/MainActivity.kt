package com.example.dipperproxy

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import engine.Engine
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateFactory

class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val rows = LinkedHashMap<Long, JSONObject>()
    private var since = 0L
    private var shown: List<JSONObject> = emptyList()
    private var query = ""
    private var hideFailed = true
    private var scope: List<String> = emptyList()
    private var caCheckedAt = 0L
    private var caTrusted: Boolean? = null

    private lateinit var prefs: SharedPreferences
    private lateinit var status: TextView
    private lateinit var caStatus: TextView
    private lateinit var setupCard: View
    private lateinit var toggle: Button
    private lateinit var tabDash: Button
    private lateinit var tabHist: Button
    private lateinit var pageDash: View
    private lateinit var pageHist: View
    private lateinit var countText: TextView
    private lateinit var scopeInput: EditText
    private lateinit var scopeStatus: TextView
    private lateinit var adapter: ArrayAdapter<CharSequence>

    private val tick = object : Runnable {
        override fun run() {
            poll()
            handler.postDelayed(this, 500)
        }
    }

    private fun dp(v: Int) = Dipper.dp(this, v)

    private fun makeText(value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun lp(top: Int = 0, bottom: Int = 0, height: Int = ViewGroup.LayoutParams.WRAP_CONTENT) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height).apply {
            topMargin = dp(top)
            bottomMargin = dp(bottom)
        }

    private fun row(vararg views: View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            views.forEachIndexed { i, v ->
                addView(v, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                    if (i > 0) leftMargin = dp(8)
                })
            }
        }

    /** A row of small, fixed-size icon buttons -- for secondary actions that don't need
     *  to stretch full width. */
    private fun iconRow(vararg icons: View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            icons.forEachIndexed { i, v ->
                addView(v, LinearLayout.LayoutParams(dp(40), dp(40)).apply { if (i > 0) leftMargin = dp(8) })
            }
        }

    private fun card(vararg views: View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = Dipper.rounded(this@MainActivity, Dipper.card, 14)
            views.forEach { addView(it, lp(bottom = 8)) }
        }

    /** One tappable row of the Recon tool list: icon, name, one-line description. */
    private fun toolRow(icon: Int, name: String, desc: String, onClick: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = Dipper.rippleRounded(this@MainActivity, Dipper.card2, 10)
            isClickable = true
            setOnClickListener { onClick() }
            addView(ImageView(this@MainActivity).apply {
                setImageResource(icon)
                setColorFilter(Dipper.purple)
            }, LinearLayout.LayoutParams(dp(28), dp(28)))
            val texts = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(makeText(name, 14f, Dipper.textColor, true))
                addView(makeText(desc, 11f, Dipper.muted))
            }
            addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(12)
            })
            addView(makeText("\u203A", 22f, Dipper.muted))
        }

    /** Status text + color for a captured request (same meaning as in the History list). */
    private fun statusOf(o: JSONObject): Pair<String, Int> {
        val failed = o.optString("error").isNotEmpty()
        val code = o.optInt("status")
        val tunnel = o.optBoolean("tunnel")
        val done = o.optBoolean("done")
        val label = when {
            failed -> "ERR"
            tunnel -> "TUN"
            !done -> "..."
            else -> code.toString()
        }
        val color = when {
            failed || code >= 500 -> Dipper.red
            tunnel -> Dipper.blue
            !done -> Dipper.muted
            code >= 400 -> Dipper.orange
            code >= 300 -> Dipper.blue
            else -> Dipper.green
        }
        return label to color
    }

    /** Repeater and Intruder work on a captured request, so choose one first (the same
     *  thing "Send to..." does from History), then open the tool with it loaded. */
    private fun pickRequest(toolName: String, launch: (Long) -> Unit) {
        val all = rows.values
            .filter { it.getString("method") != "CONNECT" }
            .sortedByDescending { it.getLong("id") }
            .take(100)
        if (all.isEmpty()) {
            toast("No requests captured yet. Turn Intercept on and browse a page first, then pick one here.")
            return
        }
        val visible = ArrayList(all)
        var dialog: AlertDialog? = null

        val title = makeText(toolName.uppercase(), 16f, Dipper.purple, true)
        val subtitle = makeText("", 11f, Dipper.muted).apply { setPadding(0, dp(2), 0, dp(10)) }
        fun updateSubtitle() {
            subtitle.text = "Pick a request to load  \u00B7  showing ${visible.size} of ${all.size}"
        }
        updateSubtitle()

        val search = EditText(this).apply {
            hint = "Search host, path, method or status"
            setHintTextColor(Dipper.muted)
            setTextColor(Dipper.textColor)
            textSize = 13f
            isSingleLine = true
            background = Dipper.rounded(this@MainActivity, Dipper.card2, 10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        val listAdapter = object : ArrayAdapter<JSONObject>(this, 0, visible) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val o = getItem(position)!!
                val (label, color) = statusOf(o)

                val chip = TextView(context).apply {
                    text = label
                    textSize = 11f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(color)
                    gravity = Gravity.CENTER
                    setPadding(dp(7), dp(2), dp(7), dp(2))
                    background = Dipper.rounded(context, Dipper.card2, 6)
                }
                val method = TextView(context).apply {
                    text = o.getString("method")
                    textSize = 12f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Dipper.blue)
                }
                val host = TextView(context).apply {
                    text = o.getString("host")
                    textSize = 13f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Dipper.textColor)
                    isSingleLine = true
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                val idText = TextView(context).apply {
                    text = "#${o.getLong("id")}"
                    textSize = 11f
                    setTextColor(Dipper.muted)
                }
                val top = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(chip)
                    addView(method, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { leftMargin = dp(8) })
                    addView(host, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        leftMargin = dp(8); rightMargin = dp(8)
                    })
                    addView(idText)
                }
                val path = TextView(context).apply {
                    text = o.getString("path")
                    textSize = 11f
                    typeface = Typeface.MONOSPACE
                    setTextColor(Dipper.muted)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                    setPadding(0, dp(4), 0, 0)
                }
                return LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    background = Dipper.rounded(context, Dipper.card, 10)
                    addView(top)
                    addView(path)
                }
            }
        }

        val list = ListView(this).apply {
            this.adapter = listAdapter
            divider = null
            dividerHeight = dp(8)
            setOnItemClickListener { _, _, pos, _ ->
                val id = visible.getOrNull(pos)?.getLong("id") ?: return@setOnItemClickListener
                dialog?.dismiss()
                launch(id)
            }
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString().orEmpty().trim().lowercase()
                visible.clear()
                visible.addAll(if (q.isEmpty()) all else all.filter { FlowText.searchText(it).contains(q) })
                listAdapter.notifyDataSetChanged()
                updateSubtitle()
            }
        })

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(4))
            addView(title)
            addView(subtitle)
            addView(search, lp(bottom = 10))
            addView(list, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (resources.displayMetrics.heightPixels * 0.5).toInt()
            ))
        }

        val built = AlertDialog.Builder(this, Dipper.DARK_DIALOG)
            .setView(box)
            .setNegativeButton("Cancel", null)
            .create()
        dialog = built
        built.show()
    }

    private fun openRecon(tool: String) =
        startActivity(Intent(this, ReconActivity::class.java).putExtra(ReconActivity.EXTRA_TOOL, tool))

    // =========================================================
    // SCREEN
    // =========================================================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Dipper.loadTheme(this)
        window.statusBarColor = Dipper.bg
        window.navigationBarColor = Dipper.bg

        // Create (or load) this install's CA right away so the screen can say whether the phone trusts it.
        try {
            Engine.initCA(File(filesDir, "ca").path)
        } catch (e: Exception) {
            ProxyService.lastError = "CA: ${e.message}"
        }
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        if (!Engine.isRunning()) SystemProxy.clearIfOurs(this)

        prefs = getSharedPreferences(ProxyService.PREFS, MODE_PRIVATE)
        hideFailed = prefs.getBoolean("hide_failed", true)
        Engine.setPassthrough(prefs.getBoolean(ProxyService.KEY_PASSTHROUGH, true))
        scope = FlowText.loadScope(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setBackgroundColor(Dipper.bg)
        }

        val title = makeText("DIPPER", 26f, Dipper.textColor, true).apply {
            setPadding(0, dp(8), 0, dp(2))
        }
        val projectsBtn = Dipper.iconButton(this, R.drawable.ic_projects, Dipper.muted).apply {
            setOnClickListener {
                ProjectSidebar.show(this@MainActivity) {
                    scope = FlowText.loadScope(this@MainActivity)
                    scopeInput.setText(scope.joinToString("\n"))
                    refreshList()
                }
            }
        }
        val settingsBtn = Dipper.iconButton(this, R.drawable.ic_settings, Dipper.muted).apply {
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }
        val minimize = Dipper.iconButton(this, R.drawable.ic_minimize, Dipper.muted).apply {
            setOnClickListener { Minimize.toOverlay(this@MainActivity) }
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(projectsBtn, LinearLayout.LayoutParams(dp(40), dp(40)))
            addView(settingsBtn, LinearLayout.LayoutParams(dp(40), dp(40)).apply { leftMargin = dp(8) })
            addView(minimize, LinearLayout.LayoutParams(dp(40), dp(40)).apply { leftMargin = dp(8) })
        }
        val subtitle = makeText(
            "DIGITAL INSPECTION & PENETRATION PLATFORM FOR ETHICAL RECONNAISSANCE",
            9f, Dipper.blue, true
        ).apply {
            letterSpacing = 0.15f
            setPadding(0, 0, 0, dp(14))
        }

        tabDash = Dipper.button(this, "DASHBOARD", Dipper.blue, Dipper.bg).apply {
            setOnClickListener { showTab(false) }
        }
        tabHist = Dipper.button(this, "HISTORY", Dipper.card2, Dipper.muted).apply {
            setOnClickListener { showTab(true) }
        }

        // ---------------- dashboard page ----------------
        status = makeText("Checking proxy status...", 13f, Dipper.green).apply {
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = Dipper.rounded(this@MainActivity, Dipper.card)
        }
        caStatus = makeText("Checking certificate...", 12f, Dipper.muted).apply {
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = Dipper.rounded(this@MainActivity, Dipper.card)
        }

        // Setup card: certificate install only. Visible only until the certificate is
        // trusted -- after that, everything else (theme, toggles, re-export) lives in Settings.
        val setupHint = makeText("", 11f, Dipper.muted).apply { setTextIsSelectable(true) }
        val setupExport = Dipper.button(this, "Export CA Certificate", Dipper.card2).apply {
            setOnClickListener { saveCaToDownloads() }
        }
        val setupOpen = Dipper.button(this, "Open Security Settings", Dipper.card2).apply {
            setOnClickListener { startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
        }
        setupCard = card(
            makeText("SETUP", 14f, Dipper.orange, true),
            makeText("Install Dipper's certificate once, so HTTPS traffic can be inspected.", 12f, Dipper.muted),
            setupExport, setupOpen, setupHint
        )

        toggle = Dipper.button(this, "INTERCEPT IS OFF", Dipper.card2, Dipper.muted).apply {
            setOnClickListener { toggleProxy() }
        }

        // Scope: the one list used everywhere in the app (History filtering, and a quick
        // target fill in Recon) -- set it once, here, and it applies universally.
        scopeInput = EditText(this).apply {
            setText(scope.joinToString("\n"))
            hint = "example.com\n*.example.com  (blank = everything)"
            setHintTextColor(Dipper.muted)
            setTextColor(Dipper.textColor)
            textSize = 13f
            minLines = 2
            gravity = Gravity.TOP or Gravity.START
            background = Dipper.rounded(this@MainActivity, Dipper.card2)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val scopeSave = Dipper.button(this, "Save Scope", Dipper.blue, Dipper.bg).apply {
            setOnClickListener { setScope(scopeInput.text.toString().split("\n")) }
        }
        val scopeClear = Dipper.iconButton(this, R.drawable.ic_trash, Dipper.muted).apply {
            setOnClickListener { scopeInput.setText(""); setScope(emptyList()) }
        }
        scopeStatus = makeText("", 11f, Dipper.muted)
        val scopeCard = card(
            makeText("SCOPE", 14f, Dipper.blue, true),
            makeText("Applies everywhere in Dipper: History, Recon and Repeater all use this list.", 11f, Dipper.muted),
            scopeInput,
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(scopeSave, LinearLayout.LayoutParams(0, dp(44), 1f))
                addView(scopeClear, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(8) })
            },
            scopeStatus
        )

        // Recon tools as a plain list -- each row opens its own screen.
        val reconCard = card(
            makeText("RECON TOOLS", 14f, Dipper.purple, true),
            toolRow(R.drawable.ic_dig, "Dig", "DNS lookup for a host") { openRecon("dig") },
            toolRow(R.drawable.ic_portmap, "Port Map", "TCP connect port scan") { openRecon("portmap") },
            toolRow(R.drawable.ic_filebuster, "File Buster", "Find files and directories with a wordlist") { openRecon("buster") },
            toolRow(R.drawable.ic_bug, "Crawler", "Spider a site: links, forms, hidden paths") {
                startActivity(Intent(this, CrawlerActivity::class.java))
            },
            toolRow(R.drawable.ic_redo, "Repeater", "Pick a captured request, edit and resend it") {
                pickRequest("Repeater") { id ->
                    startActivity(Intent(this, RepeaterActivity::class.java).putExtra(RepeaterActivity.EXTRA_FLOW_ID, id))
                }
            },
            toolRow(R.drawable.ic_target, "Intruder", "Pick a captured request to fuzz") {
                pickRequest("Intruder") { id ->
                    startActivity(Intent(this, IntruderActivity::class.java).putExtra(IntruderActivity.EXTRA_FLOW_ID, id))
                }
            },
            toolRow(R.drawable.ic_decoder, "Decoder", "Encode, decode and hash text") {
                startActivity(Intent(this, DecoderActivity::class.java))
            },
            toolRow(R.drawable.ic_sequencer, "Sequencer", "Check how random session tokens are") {
                startActivity(Intent(this, SequencerActivity::class.java))
            },
            toolRow(R.drawable.ic_comparer, "Comparer", "Diff two pieces of text") {
                startActivity(Intent(this, ComparerActivity::class.java))
            }
        )

        val dash = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dash.addView(status, lp())
        dash.addView(caStatus, lp(top = 8))
        dash.addView(setupCard, lp(top = 8))
        dash.addView(toggle, lp(top = 8, height = dp(50)))
        dash.addView(scopeCard, lp(top = 8))
        dash.addView(reconCard, lp(top = 8, bottom = 12))
        pageDash = ScrollView(this).apply { addView(dash) }

        // ---------------- history page ----------------
        val search = EditText(this).apply {
            hint = "Filter by host, path, method or status"
            setHintTextColor(Dipper.muted)
            setTextColor(Dipper.textColor)
            textSize = 13f
            isSingleLine = true
            background = Dipper.rounded(this@MainActivity, Dipper.card)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString().orEmpty()
                    refreshList()
                }
            })
        }
        val hideCb = CheckBox(this).apply {
            text = "Hide noise (failed handshakes, pass-through tunnels)"
            textSize = 13f
            setTextColor(Dipper.textColor)
            buttonTintList = android.content.res.ColorStateList.valueOf(Dipper.green)
            isChecked = hideFailed
            setOnCheckedChangeListener { _, on ->
                hideFailed = on
                prefs.edit().putBoolean("hide_failed", on).apply()
                refreshList()
            }
        }
        val scopeIcon = Dipper.iconButton(this, R.drawable.ic_target, Dipper.blue).apply {
            setOnClickListener { editScope() }
        }
        val clearIcon = Dipper.iconButton(this, R.drawable.ic_trash, Dipper.red).apply {
            setOnClickListener {
                Engine.clearFlows()
                rows.clear()
                refreshList()
            }
        }
        countText = makeText("", 11f, Dipper.muted).apply { setPadding(dp(2), 0, 0, dp(6)) }

        adapter = object : ArrayAdapter<CharSequence>(
            this, android.R.layout.simple_list_item_1, ArrayList<CharSequence>()
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val item = (convertView as? TextView) ?: TextView(context)
                item.text = getItem(position)
                item.textSize = 12f
                item.setTextColor(Dipper.textColor)
                item.gravity = Gravity.CENTER_VERTICAL
                item.setPadding(dp(12), dp(14), dp(12), dp(14))
                item.background = Dipper.rounded(context, Dipper.card, 8)
                return item
            }
        }
        adapter.setNotifyOnChange(false)

        val list = ListView(this).apply {
            this.adapter = this@MainActivity.adapter
            divider = null
            dividerHeight = dp(6)
            setOnItemClickListener { _, _, pos, _ ->
                shown.getOrNull(pos)?.let { openFlow(it.getLong("id")) }
            }
            setOnItemLongClickListener { _, _, pos, _ ->
                shown.getOrNull(pos)?.let { rowMenu(it) }
                true
            }
        }

        val hist = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        hist.addView(search, lp())
        hist.addView(hideCb, lp(top = 4))
        hist.addView(iconRow(scopeIcon, clearIcon), lp(top = 6, bottom = 8))
        hist.addView(countText, lp())
        hist.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        pageHist = hist

        root.addView(titleRow)
        root.addView(subtitle)
        root.addView(row(tabDash, tabHist), lp(bottom = 10))
        root.addView(pageDash, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(pageHist, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        // setupHint's content depends on the permission state, filled in on first poll too,
        // but set once here so it's not blank before the first tick.
        setupHint.text = if (SystemProxy.canWrite(this)) "" else
            "Optional one-time setup so Intercept can switch the phone's proxy for you:\n\n" + SystemProxy.GRANT_CMD

        showTab(false) // always start on the Dashboard, not wherever you last left off
        refreshList()
    }

    private fun showTab(history: Boolean) {
        prefs.edit().putBoolean("tab_hist", history).apply()
        pageDash.visibility = if (history) View.GONE else View.VISIBLE
        pageHist.visibility = if (history) View.VISIBLE else View.GONE
        tabDash.background = Dipper.rounded(this, if (history) Dipper.card2 else Dipper.blue)
        tabDash.setTextColor(if (history) Dipper.muted else Dipper.bg)
        tabHist.background = Dipper.rounded(this, if (history) Dipper.blue else Dipper.card2)
        tabHist.setTextColor(if (history) Dipper.bg else Dipper.muted)
    }

    override fun onResume() {
        super.onResume()
        // Settings may have changed the theme or the scope; onCreate already set the
        // controls up once, so only the colors need a refresh -- a full recreate() would
        // also work but loses scroll position and is a visible flicker for no benefit here.
        Dipper.loadTheme(this)
        scope = FlowText.loadScope(this)
        scopeStatus.text = scopeLabel()
        stopService(Intent(this, BubbleService::class.java)) // reopening the app replaces the floating icon
        caCheckedAt = 0L
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    private fun toggleProxy() {
        val svc = Intent(this, ProxyService::class.java)
        if (Engine.isRunning()) {
            stopService(svc)
        } else {
            ProxyService.lastError = null
            startForegroundService(svc)
        }
    }

    // =========================================================
    // STATUS + LIVE UPDATES
    // =========================================================

    private fun poll() {
        val running = Engine.isRunning()

        // Pointed at Dipper while Dipper is stopped = internet looks dead. Fix it automatically.
        if (!running && SystemProxy.isOurs(this) && SystemProxy.canWrite(this)) {
            SystemProxy.clearIfOurs(this)
        }

        val now = System.currentTimeMillis()
        if (now - caCheckedAt > 3000) {
            caCheckedAt = now
            refreshCaStatus()
        }

        toggle.text = if (running) "INTERCEPT IS ON" else "INTERCEPT IS OFF"
        toggle.setTextColor(if (running) Dipper.bg else Dipper.muted)
        toggle.background = Dipper.rippleRounded(this, if (running) Dipper.green else Dipper.card2, 12)

        val effective = SystemProxy.effective(this)
        var warn = false
        val phoneProxy = when {
            effective == ProxyService.ADDR && running -> "Phone proxy: ON"
            effective == ProxyService.ADDR ->
                "Phone proxy: still points at Dipper but Dipper is stopped, so pages will not load. " +
                    "Set the Wi-Fi proxy to None, or tap Intercept Is Off to start it."
            effective != null -> "Phone proxy: set to $effective (not Dipper)"
            !SystemProxy.canWrite(this) -> "Phone proxy: manual setup required"
            else -> "Phone proxy: OFF"
        }
        if (effective == ProxyService.ADDR && !running) warn = true

        val err = ProxyService.lastError
        status.text = (if (running) "● PROXY RUNNING ON ${ProxyService.ADDR}" else "● PROXY STOPPED") +
            "\n$phoneProxy" + (if (err != null) "\nError: $err" else "")
        status.setTextColor(
            when {
                err != null || warn -> Dipper.red
                effective != null && effective != ProxyService.ADDR -> Dipper.orange
                running -> Dipper.green
                else -> Dipper.muted
            }
        )

        val result = JSONObject(Engine.changesJSON(since, 200L))
        since = result.getLong("seq")
        val flows = result.getJSONArray("flows")
        if (flows.length() == 0) return
        for (i in 0 until flows.length()) {
            val flow = flows.getJSONObject(i)
            rows[flow.getLong("id")] = flow
        }
        while (rows.size > 1000) rows.remove(rows.keys.first())
        refreshList()
    }

    // =========================================================
    // HISTORY LIST (search + scope + noise filter)
    // =========================================================

    private fun refreshList() {
        val all = rows.values.sortedByDescending { it.getLong("id") }
        val q = query.trim().lowercase()
        var hiddenFailed = 0
        val out = ArrayList<JSONObject>()
        for (o in all) {
            val noise = o.getString("method") == "CONNECT" &&
                (o.optString("error").isNotEmpty() || o.optBoolean("tunnel"))
            if (hideFailed && noise) {
                hiddenFailed++
                continue
            }
            if (!FlowText.inScope(o.getString("host"), scope)) continue
            if (q.isNotEmpty() && !FlowText.searchText(o).contains(q)) continue
            out.add(o)
        }
        shown = out
        adapter.clear()
        adapter.addAll(out.map { rowSpan(it) })
        adapter.notifyDataSetChanged()

        tabHist.text = "HISTORY (${all.size})"
        scopeStatus.text = scopeLabel()
        countText.text = "Showing ${out.size} of ${all.size}" +
            (if (hiddenFailed > 0) "  -  $hiddenFailed noisy connections hidden" else "")
    }

    private fun scopeLabel(): String =
        if (scope.isEmpty()) "Applies to all hosts" else "Applies to ${scope.size} host(s): ${scope.joinToString(", ")}"

    private fun rowSpan(o: JSONObject): CharSequence {
        val done = o.optBoolean("done")
        val failed = o.optString("error").isNotEmpty()
        val code = o.optInt("status")
        val tunnel = o.optBoolean("tunnel")
        val label = when {
            failed -> "ERR"
            tunnel -> "TUN"
            !done -> "..."
            else -> code.toString()
        }
        val labelColor = when {
            failed || code >= 500 -> Dipper.red
            tunnel -> Dipper.blue
            !done -> Dipper.muted
            code >= 400 -> Dipper.orange
            code >= 300 -> Dipper.blue
            else -> Dipper.green
        }
        val sb = SpannableStringBuilder()
        fun add(t: String, color: Int, bold: Boolean = false) {
            val start = sb.length
            sb.append(t)
            sb.setSpan(ForegroundColorSpan(color), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (bold) sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val id = o.getLong("id")
        val highlight = FlowNotes.getColor(this, id)
        if (highlight.isNotEmpty()) add("\u25CF ", FlowNotes.colorValue(highlight))
        add(label, labelColor, true)
        add("  ", Dipper.textColor)
        add(o.getString("method"), Dipper.blue, true)
        add("  ", Dipper.textColor)
        add(o.getString("host"), Dipper.textColor)
        add(o.getString("path"), Dipper.muted)
        if (FlowNotes.getNote(this, id).isNotEmpty()) add("  \uD83D\uDCDD", Dipper.muted)
        return sb
    }

    private fun openFlow(id: Long) {
        startActivity(Intent(this, FlowActivity::class.java).putExtra(FlowActivity.EXTRA_FLOW_ID, id))
    }

    private fun rowMenu(o: JSONObject) {
        val id = o.getLong("id")
        val host = FlowText.hostOnly(o.getString("host"))
        val items = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()

        items.add("Open")
        actions.add { openFlow(id) }
        items.add("Add $host to scope")
        actions.add { setScope(scope + host.lowercase()); toast("Scope now: ${scope.joinToString(", ")}") }
        items.add("Copy URL")
        actions.add { Dipper.copy(this, "Dipper URL", FlowText.url(o)) }
        val isConnect = o.getString("method") == "CONNECT"
        if (!isConnect) {
            items.add("Copy as cURL")
            actions.add {
                val json = Engine.getFlowJSON(id)
                if (json.isNotEmpty()) Dipper.copy(this, "Dipper cURL", FlowText.curl(JSONObject(json)))
            }
        }
        items.add("Highlight")
        actions.add { highlightPicker(id) }
        items.add(if (FlowNotes.getNote(this, id).isEmpty()) "Add Note" else "Edit Note")
        actions.add { notePrompt(id) }
        if (!isConnect) {
            items.add("Send to...")
            actions.add { sendToMenu(id) }
        }
        AlertDialog.Builder(this, Dipper.DARK_DIALOG)
            .setTitle("#$id  ${o.getString("method")}  $host")
            .setItems(items.toTypedArray()) { _, which -> actions[which]() }
            .show()
    }

    private fun sendToMenu(id: Long) {
        val tools = arrayOf("Repeater", "Intruder", "Sequencer", "Decoder", "Comparer")
        AlertDialog.Builder(this, Dipper.DARK_DIALOG)
            .setTitle("Send to")
            .setItems(tools) { _, which ->
                when (which) {
                    0 -> startActivity(Intent(this, RepeaterActivity::class.java).putExtra(RepeaterActivity.EXTRA_FLOW_ID, id))
                    1 -> startActivity(Intent(this, IntruderActivity::class.java).putExtra(IntruderActivity.EXTRA_FLOW_ID, id))
                    2 -> startActivity(Intent(this, SequencerActivity::class.java).putExtra(SequencerActivity.EXTRA_FLOW_ID, id))
                    3 -> {
                        val json = Engine.getFlowJSON(id)
                        val text = if (json.isNotEmpty()) FlowText.comparableText(JSONObject(json)) else ""
                        startActivity(Intent(this, DecoderActivity::class.java).putExtra(DecoderActivity.EXTRA_TEXT, text))
                    }
                    4 -> {
                        val json = Engine.getFlowJSON(id)
                        val text = if (json.isNotEmpty()) FlowText.comparableText(JSONObject(json)) else ""
                        ComparerInbox.push(text)
                        startActivity(Intent(this, ComparerActivity::class.java))
                    }
                }
            }
            .show()
    }

    private fun highlightPicker(id: Long) {
        val labels = FlowNotes.colorNames.map { it.second }.toTypedArray()
        AlertDialog.Builder(this, Dipper.DARK_DIALOG)
            .setTitle("Highlight")
            .setItems(labels) { _, which ->
                FlowNotes.setColor(this, id, FlowNotes.colorNames[which].first)
                refreshList()
            }
            .show()
    }

    private fun notePrompt(id: Long) {
        val input = EditText(this).apply {
            setText(FlowNotes.getNote(this@MainActivity, id))
            hint = "Note for this request"
            setHintTextColor(Dipper.muted)
            setTextColor(Dipper.textColor)
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
        }
        AlertDialog.Builder(this, Dipper.DARK_DIALOG)
            .setTitle("Note")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                FlowNotes.setNote(this, id, input.text.toString())
                refreshList()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun editScope() {
        val input = EditText(this).apply {
            setText(scope.joinToString("\n"))
            hint = "example.com\n*.example.com"
            setTextColor(Dipper.textColor)
            setHintTextColor(Dipper.muted)
            minLines = 4
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        AlertDialog.Builder(this, Dipper.DARK_DIALOG)
            .setTitle("Scope")
            .setMessage(
                "Applies everywhere in Dipper. One host per line. Use *.example.com to " +
                    "include subdomains. Leave empty to show everything."
            )
            .setView(input)
            .setPositiveButton("Save") { _, _ -> setScope(input.text.toString().split("\n")) }
            .setNegativeButton("Show all") { _, _ -> setScope(emptyList()) }
            .setNeutralButton("Cancel", null)
            .show()
    }

    private fun setScope(lines: List<String>) {
        FlowText.saveScope(this, lines)
        scope = FlowText.loadScope(this)
        scopeInput.setText(scope.joinToString("\n"))
        refreshList()
    }

    // =========================================================
    // CERTIFICATE
    // =========================================================

    /** true = installed on this phone, false = missing, null = could not check. */
    private fun isCaTrusted(): Boolean? = try {
        val der = File(File(filesDir, "ca"), "ca.der")
        if (!der.exists()) {
            null
        } else {
            val cert = der.inputStream().use {
                CertificateFactory.getInstance("X.509").generateCertificate(it)
            }
            val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
            store.getCertificateAlias(cert) != null
        }
    } catch (e: Exception) {
        null
    }

    private fun refreshCaStatus() {
        val fp = Engine.caFingerprint().take(8)
        caTrusted = isCaTrusted()
        // The setup card is the whole point of this requirement: show it only until the
        // certificate is actually trusted, then get out of the way -- Settings has it from here.
        setupCard.visibility = if (caTrusted == true) View.GONE else View.VISIBLE
        when (caTrusted) {
            true -> {
                caStatus.text = "● CERTIFICATE INSTALLED ($fp)\n" +
                    "Apps that trust user certificates (like Chrome) can be inspected."
                caStatus.setTextColor(Dipper.green)
            }
            false -> {
                caStatus.text = "● CERTIFICATE NOT INSTALLED ($fp)\n" +
                    "HTTPS will fail with ERR until setup below is finished."
                caStatus.setTextColor(Dipper.orange)
            }
            null -> {
                caStatus.text = "● CERTIFICATE STATUS UNKNOWN"
                caStatus.setTextColor(Dipper.muted)
            }
        }
    }

    /** Android 11+ won't let apps install CA certs, so we drop the file in Downloads and the user installs it by hand. */
    private fun saveCaToDownloads() {
        try {
            val dir = File(filesDir, "ca")
            Engine.initCA(dir.path)
            val der = File(dir, "ca.der").readBytes()
            val fileName = "dipper-ca-${Engine.caFingerprint().take(8)}.crt"

            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "application/x-x509-ca-cert")
                put(MediaStore.Downloads.RELATIVE_PATH, "Download")
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Could not create file in Downloads")
            contentResolver.openOutputStream(uri)!!.use { it.write(der) }

            val fingerprint = MessageDigest.getInstance("SHA-256").digest(der)
                .joinToString("") { "%02x".format(it) }
            AlertDialog.Builder(this, Dipper.DARK_DIALOG)
                .setTitle("Certificate Saved")
                .setMessage(
                    "File: $fileName\n\nSHA-256:\n$fingerprint\n\n" +
                        "Next steps:\n\n" +
                        "1. Open Security Settings.\n" +
                        "2. Find Encryption & credentials.\n" +
                        "3. Select Install a certificate.\n" +
                        "4. Choose CA certificate.\n" +
                        "5. Select $fileName from Downloads.\n\n" +
                        "Remove any older Dipper certificates first: Encryption & credentials > User credentials."
                )
                .setPositiveButton("OK", null)
                .show()
        } catch (e: Exception) {
            Toast.makeText(this, "Failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
