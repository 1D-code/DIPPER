package com.example.dipperproxy

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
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
        val out = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextColor(Dipper.green)
            setTextIsSelectable(true)
            setPadding(dp(10), dp(10), dp(44), dp(10))
        }
        val scroll = ScrollView(this).apply {
            background = Dipper.rounded(this@SourceActivity, Dipper.card)
            addView(out)
        }
        val copyIcon = Dipper.iconButton(this, R.drawable.ic_copy, Dipper.muted, Dipper.card2).apply {
            setOnClickListener { Dipper.copy(this@SourceActivity, "Dipper source", out.text.toString()) }
        }
        val box = FrameLayout(this).apply {
            addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(copyIcon, FrameLayout.LayoutParams(dp(34), dp(34)).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = dp(6); rightMargin = dp(6)
            })
        }

        root.addView(topBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })
        root.addView(urlText)
        root.addView(status)
        root.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        if (url.isEmpty()) {
            status.setTextColor(Dipper.red)
            status.text = "No URL given"
            return
        }
        fetch(url, status, out)
    }

    private fun fetch(url: String, status: TextView, out: TextView) {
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
                    out.text = if (body.isEmpty()) "(empty response)" else body
                }
            } catch (e: IOException) {
                runOnUiThread {
                    status.setTextColor(Dipper.red)
                    status.text = "Failed"
                    out.text = e.message ?: e.toString()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    status.setTextColor(Dipper.red)
                    status.text = "Failed"
                    out.text = e.message ?: e.toString()
                }
            }
        }.start()
    }

    companion object {
        const val EXTRA_URL = "url"
    }
}
