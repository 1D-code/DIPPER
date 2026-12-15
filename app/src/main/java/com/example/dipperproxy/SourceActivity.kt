package com.example.dipperproxy

import android.content.Intent
import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Fetches a URL on the phone's own network connection (a plain GET, nothing to do with
 * Dipper's own proxy) and shows the raw response body as text -- the page's actual
 * source, not a rendered page, so nothing it contains (scripts included) ever runs.
 */
class SourceActivity : Activity() {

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

        val url = intent.getStringExtra(EXTRA_URL).orEmpty()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(Dipper.bg)
        }
        val topBar = Dipper.backBar(this, "SOURCE", Dipper.purple)
        val minimize = Dipper.iconButton(this, R.drawable.ic_minimize, Dipper.muted).apply {
            setOnClickListener { Minimize.toOverlay(this@SourceActivity) }
        }
        topBar.addView(minimize, LinearLayout.LayoutParams(dp(40), dp(40)).apply { leftMargin = dp(8) })

        val urlText = TextView(this).apply {
            text = url
            textSize = 11f
            setTextColor(Dipper.muted)
            setTextIsSelectable(true)
            setPadding(0, 0, 0, dp(6))
        }
        val status = TextView(this).apply {
            textSize = 12f
            setTextColor(Dipper.blue)
            text = "Fetching..."
            setPadding(0, 0, 0, dp(8))
        }
        val out = CodeView(this).apply {
            mode = CodeView.Mode.AUTO
            setReadOnlyDisplay()
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextColor(Dipper.green)
            background = Dipper.rounded(this@SourceActivity, Dipper.card)
            setGutterColors(Dipper.muted, Dipper.card2)
            setPadding(dp(10), dp(10), dp(44), dp(10))
        }
        var rawText = ""
        var prettyText: String? = null
        var showingPretty = true
        val copyIcon = Dipper.iconButton(this, R.drawable.ic_copy, Dipper.muted, Dipper.card2).apply {
            // Always the true raw bytes -- formatting is a display convenience, never
            // something that silently changes what gets copied out of a security tool.
            setOnClickListener { Dipper.copy(this@SourceActivity, "Dipper source", rawText) }
        }
        val box = FrameLayout(this).apply {
            addView(out, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(copyIcon, FrameLayout.LayoutParams(dp(34), dp(34)).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = dp(6); rightMargin = dp(6)
            })
        }

        lateinit var tabPretty: Button
        lateinit var tabRaw: Button
        fun showTab(pretty: Boolean) {
            showingPretty = pretty
            out.setText(if (pretty) (prettyText ?: rawText) else rawText)
            tabPretty.background = Dipper.rippleRounded(this, if (pretty) Dipper.blue else Dipper.card2)
            tabPretty.setTextColor(if (pretty) Dipper.bg else Dipper.muted)
            tabRaw.background = Dipper.rippleRounded(this, if (pretty) Dipper.card2 else Dipper.blue)
            tabRaw.setTextColor(if (pretty) Dipper.muted else Dipper.bg)
        }
        tabPretty = Dipper.button(this, "Pretty", Dipper.blue, Dipper.bg).apply { setOnClickListener { showTab(true) } }
        tabRaw = Dipper.button(this, "Raw", Dipper.card2, Dipper.muted).apply { setOnClickListener { showTab(false) } }
        val tabsRow = LinearLayout(this).apply {
            addView(tabPretty, LinearLayout.LayoutParams(0, dp(36), 1f))
            addView(tabRaw, LinearLayout.LayoutParams(0, dp(36), 1f).apply { leftMargin = dp(8) })
            visibility = View.GONE // shown once a pretty version is actually available
        }

        root.addView(topBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })
        root.addView(urlText)
        root.addView(status)
        root.addView(tabsRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })
        root.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        if (url.isEmpty()) {
            status.setTextColor(Dipper.red)
            status.text = "No URL given"
            return
        }
        fetch(url, status, out) { body ->
            rawText = body
            prettyText = FlowText.prettyJson(body) ?: FlowText.prettyHtml(body)
            if (prettyText != null) {
                tabsRow.visibility = View.VISIBLE
                showTab(true)
            } else {
                out.setText(body.ifEmpty { "(empty response)" })
            }
        }
    }

    private fun fetch(url: String, status: TextView, out: TextView, onBody: (String) -> Unit) {
        Thread {
            try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                }
                conn.connect()
                val code = conn.responseCode
                val stream = if (code in 200..399) conn.inputStream else conn.errorStream
                val sb = StringBuilder()
                var size = 0
                if (stream != null) {
                    BufferedReader(InputStreamReader(stream)).use { r ->
                        val buf = CharArray(8192)
                        while (true) {
                            val n = r.read(buf)
                            if (n < 0) break
                            sb.append(buf, 0, n)
                            size += n
                            if (size > 2_000_000) break // cap: this is a quick look, not a download manager
                        }
                    }
                }
                conn.disconnect()
                val body = sb.toString()
                runOnUiThread {
                    status.setTextColor(if (code in 200..399) Dipper.green else Dipper.orange)
                    status.text = "HTTP $code -- ${body.length} characters shown"
                    onBody(body)
                }
            } catch (e: IOException) {
                runOnUiThread {
                    status.setTextColor(Dipper.red)
                    status.text = "Failed"
                    out.setText(e.message ?: e.toString())
                }
            } catch (e: Exception) {
                runOnUiThread {
                    status.setTextColor(Dipper.red)
                    status.text = "Failed"
                    out.setText(e.message ?: e.toString())
                }
            }
        }.start()
    }

    companion object {
        const val EXTRA_URL = "url"
    }
}
