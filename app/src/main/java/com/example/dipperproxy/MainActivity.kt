package com.example.dipperproxy

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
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

    private lateinit var prefs: SharedPreferences
    private lateinit var status: TextView
    private lateinit var caStatus: TextView
    private lateinit var setupHint: TextView
    private lateinit var toggle: Button
    private lateinit var tabDash: Button
    private lateinit var tabHist: Button
    private lateinit var pageDash: View
    private lateinit var pageHist: View
    private lateinit var countText: TextView
    private lateinit var scopeBtn: Button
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

    // =========================================================
    // SCREEN
    // =========================================================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        scope = (prefs.getString("scope", "") ?: "").split("\n")
            .map { it.trim() }.filter { it.isNotEmpty() }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setBackgroundColor(Dipper.bg)
        }

        val title = makeText("DIPPER", 26f, Dipper.textColor, true).apply {
            setPadding(0, dp(8), 0, dp(2))
        }
        val minimize = Dipper.iconButton(this, "\u2013", Dipper.muted).apply {
            setOnClickListener { Minimize.toOverlay(this@MainActivity) }
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(minimize, LinearLayout.LayoutParams(dp(40), dp(40)))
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
        setupHint = makeText("", 12f, Dipper.muted).apply {
            setTextIsSelectable(true)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = Dipper.rounded(this@MainActivity, Dipper.card)
            text = "ONE-TIME SETUP\n\nRun this command on your computer while your phone " +
                "is connected, then reopen the app:\n\n" + SystemProxy.GRANT_CMD
        }
        val auto = CheckBox(this).apply {
            text = "Automatically switch phone proxy"
            textSize = 13f
            setTextColor(Dipper.textColor)
            buttonTintList = ColorStateList.valueOf(Dipper.green)
            isChecked = prefs.getBoolean(ProxyService.KEY_AUTO_PROXY, true)
            setOnCheckedChangeListener { _, on ->
                prefs.edit().putBoolean(ProxyService.KEY_AUTO_PROXY, on).apply()
            }
        }
        val pass = CheckBox(this).apply {
            text = "Let apps that reject Dipper's certificate connect directly (not inspected)"
            textSize = 13f
            setTextColor(Dipper.textColor)
            buttonTintList = ColorStateList.valueOf(Dipper.green)
            isChecked = prefs.getBoolean(ProxyService.KEY_PASSTHROUGH, true)
            setOnCheckedChangeListener { _, on ->
                prefs.edit().putBoolean(ProxyService.KEY_PASSTHROUGH, on).apply()
                Engine.setPassthrough(on)
            }
        }
        toggle = Dipper.button(this, "Start Proxy", Dipper.green, Dipper.bg).apply {
            setOnClickListener { toggleProxy() }
        }
        val saveCa = Dipper.button(this, "Export CA Certificate", Dipper.card2).apply {
            setOnClickListener { saveCaToDownloads() }
        }
        val openSettings = Dipper.button(this, "Open Security Settings", Dipper.card2).apply {
            setOnClickListener { startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
        }

        val dash = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dash.addView(status, lp())
        dash.addView(caStatus, lp(top = 8))
        dash.addView(setupHint, lp(top = 8))
        dash.addView(auto, lp(top = 4))
        dash.addView(pass, lp(top = 2))
        dash.addView(toggle, lp(top = 8, height = dp(50)))
        dash.addView(saveCa, lp(top = 8, height = dp(50)))
        dash.addView(openSettings, lp(top = 8, height = dp(50)))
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
            buttonTintList = ColorStateList.valueOf(Dipper.green)
            isChecked = hideFailed
            setOnCheckedChangeListener { _, on ->
                hideFailed = on
                prefs.edit().putBoolean("hide_failed", on).apply()
                refreshList()
            }
        }
        scopeBtn = Dipper.button(this, "Scope: all hosts", Dipper.card2, Dipper.blue).apply {
            setOnClickListener { editScope() }
        }
        val clear = Dipper.button(this, "Clear History", Dipper.card2, Dipper.red).apply {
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
        hist.addView(row(scopeBtn, clear), lp(top = 4, bottom = 8))
        hist.addView(countText, lp())
        hist.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        pageHist = hist

        root.addView(titleRow)
        root.addView(subtitle)
        root.addView(row(tabDash, tabHist), lp(bottom = 10))
        root.addView(pageDash, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(pageHist, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        showTab(prefs.getBoolean("tab_hist", false))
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

        toggle.text = if (running) "Stop Proxy" else "Start Proxy"
        toggle.setTextColor(if (running) android.graphics.Color.WHITE else Dipper.bg)
        toggle.background = Dipper.rounded(this, if (running) Dipper.red else Dipper.green)

        val canWrite = SystemProxy.canWrite(this)
        setupHint.visibility = if (canWrite) View.GONE else View.VISIBLE

        val effective = SystemProxy.effective(this)
        var warn = false
        val phoneProxy = when {
            effective == ProxyService.ADDR && running -> "Phone proxy: ON"
            effective == ProxyService.ADDR ->
                "Phone proxy: still points at Dipper but Dipper is stopped, so pages will not load. " +
                    "Set the Wi-Fi proxy to None, or tap Start Proxy."
            effective != null -> "Phone proxy: set to $effective (not Dipper)"
            !canWrite -> "Phone proxy: manual setup required"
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
        scopeBtn.text = if (scope.isEmpty()) "Scope: all hosts" else "Scope: ${scope.size} host(s)"
        countText.text = "Showing ${out.size} of ${all.size}" +
            (if (hiddenFailed > 0) "  -  $hiddenFailed noisy connections hidden" else "")
    }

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
        add(label, labelColor, true)
        add("  ", Dipper.textColor)
        add(o.getString("method"), Dipper.blue, true)
        add("  ", Dipper.textColor)
        add(o.getString("host"), Dipper.textColor)
        add(o.getString("path"), Dipper.muted)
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
        actions.add { setScope(scope + host.lowercase()); toast("Showing only: ${scope.joinToString(", ")}") }
        items.add("Copy URL")
        actions.add { Dipper.copy(this, "Dipper URL", FlowText.url(o)) }
        if (o.getString("method") != "CONNECT") {
            items.add("Copy as cURL")
            actions.add {
                val json = Engine.getFlowJSON(id)
                if (json.isNotEmpty()) Dipper.copy(this, "Dipper cURL", FlowText.curl(JSONObject(json)))
            }
            items.add("Send to Repeater")
            actions.add {
                startActivity(
                    Intent(this, RepeaterActivity::class.java)
                        .putExtra(RepeaterActivity.EXTRA_FLOW_ID, id)
                )
            }
        }
        AlertDialog.Builder(this, Dipper.DARK_DIALOG)
            .setTitle("#$id  ${o.getString("method")}  $host")
            .setItems(items.toTypedArray()) { _, which -> actions[which]() }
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
                "Only show these hosts. One per line. Use *.example.com to include " +
                    "subdomains. Leave empty to show everything."
            )
            .setView(input)
            .setPositiveButton("Save") { _, _ -> setScope(input.text.toString().split("\n")) }
            .setNegativeButton("Show all") { _, _ -> setScope(emptyList()) }
            .setNeutralButton("Cancel", null)
            .show()
    }

    private fun setScope(lines: List<String>) {
        scope = lines.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        prefs.edit().putString("scope", scope.joinToString("\n")).apply()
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
        when (isCaTrusted()) {
            true -> {
                caStatus.text = "● CERTIFICATE INSTALLED ($fp)\n" +
                    "Apps that trust user certificates (like Chrome) can be inspected."
                caStatus.setTextColor(Dipper.green)
            }
            false -> {
                caStatus.text = "● CERTIFICATE NOT INSTALLED ($fp)\n" +
                    "HTTPS will fail with ERR until you tap Export CA Certificate " +
                    "and install it in Security settings."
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
                        "Remove any older MobileProxy/Dipper certificates first: " +
                        "Encryption & credentials > User credentials."
                )
                .setPositiveButton("OK", null)
                .show()
        } catch (e: Exception) {
            Toast.makeText(this, "Failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
