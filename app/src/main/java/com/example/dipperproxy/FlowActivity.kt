package com.example.dipperproxy

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import engine.Engine
import org.json.JSONObject

/** One captured request/response, readable and copyable. */
class FlowActivity : Activity() {

    private lateinit var flow: JSONObject
    private lateinit var content: CodeView
    private lateinit var tabReq: Button
    private lateinit var tabResp: Button
    private var reqText = ""
    private var respText = ""
    private var showingReq = true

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
        val json = Engine.getFlowJSON(id)
        if (json.isEmpty()) {
            Toast.makeText(this, "This entry is no longer available", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        flow = JSONObject(json)
        val method = flow.getString("method")
        val isConnect = method == "CONNECT"
        val isTunnel = flow.optBoolean("tunnel")
        val evicted = if (flow.optBoolean("body_evicted"))
            "[older bodies are discarded to save memory]\n\n" else ""
        val status = flow.optInt("status")
        val error = flow.optString("error")

        val reqH = flow.optJSONObject("req_headers")
        val respH = flow.optJSONObject("resp_headers")
        if (isConnect) {
            reqText = if (isTunnel) {
                "This connection was passed through WITHOUT inspection.\n\n" +
                    "An earlier connection from this app to ${flow.getString("host")} rejected the " +
                    "Dipper certificate (the app does not trust user certificates, or it pins its own).\n" +
                    "Instead of breaking the app, Dipper tunnelled it straight to the real server.\n\n" +
                    "Sent by the app:      ${flow.optLong("req_size")} bytes\n" +
                    "Received from server: ${flow.optLong("resp_size")} bytes\n\n" +
                    "You can turn this off on the Dashboard."
            } else {
                "No request or response was captured.\n\n" +
                    "The TLS handshake failed, so Dipper never saw inside this connection.\n" +
                    "Usually the app does not trust the Dipper certificate, or it pins its own."
            }
            respText = reqText
        } else {
            reqText = evicted + "$method ${flow.getString("path")} HTTP/1.1\n" +
                "Host: ${flow.getString("host")}\n" +
                FlowText.headersText(reqH) + "\n" +
                FlowText.body(flow.optString("req_body"), reqH, flow.optBoolean("req_truncated"))
            respText = if (status == 0 && error.isNotEmpty()) {
                "(no response)"
            } else {
                evicted + "HTTP $status\n" + FlowText.headersText(respH) + "\n" +
                    FlowText.body(flow.optString("resp_body"), respH, flow.optBoolean("resp_truncated"))
            }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(Dipper.bg)
        }

        val title = Dipper.backBar(this, "#$id   $method", Dipper.blue)
        val url = TextView(this).apply {
            text = FlowText.url(flow)
            textSize = 12f
            setTextColor(Dipper.textColor)
            setTextIsSelectable(true)
            setPadding(0, dp(4), 0, dp(4))
        }
        val statusColor = when {
            error.isNotEmpty() -> Dipper.red
            isTunnel -> Dipper.blue
            status >= 500 -> Dipper.red
            status >= 400 -> Dipper.orange
            status >= 300 -> Dipper.blue
            else -> Dipper.green
        }
        val summary = TextView(this).apply {
            text = if (error.isNotEmpty()) "ERROR: $error"
            else if (isTunnel) "PASSED THROUGH (not inspected)   -   ${flow.optLong("duration_ms")} ms   -   " +
                "sent ${flow.optLong("req_size")} B, received ${flow.optLong("resp_size")} B"
            else "$status   -   ${flow.optLong("duration_ms")} ms   -   ${flow.optLong("resp_size")} bytes"
            textSize = 12f
            setTextColor(statusColor)
            setPadding(0, 0, 0, dp(8))
        }

        tabReq = Dipper.button(this, "REQUEST", Dipper.blue, Dipper.bg).apply {
            setOnClickListener { show(true) }
        }
        tabResp = Dipper.button(this, "RESPONSE", Dipper.card2, Dipper.muted).apply {
            setOnClickListener { show(false) }
        }
        val copyIcon = Dipper.iconButton(this, R.drawable.ic_copy, Dipper.muted, Dipper.card2).apply {
            setOnClickListener { Dipper.copy(this@FlowActivity, "Dipper", if (showingReq) reqText else respText) }
        }

        content = CodeView(this).apply {
            mode = CodeView.Mode.HTTP
            setReadOnlyDisplay()
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(Dipper.textColor)
            background = Dipper.rounded(this@FlowActivity, Dipper.card)
            setGutterColors(Dipper.muted, Dipper.card2)
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }

        val curlBtn = Dipper.button(this, "cURL", Dipper.card2, Dipper.blue).apply {
            setOnClickListener { Dipper.copy(this@FlowActivity, "Dipper cURL", FlowText.curl(flow)) }
        }
        val repeaterBtn = Dipper.button(this, "Repeater", Dipper.purple, Color.WHITE).apply {
            setOnClickListener {
                startActivity(
                    Intent(this@FlowActivity, RepeaterActivity::class.java)
                        .putExtra(RepeaterActivity.EXTRA_FLOW_ID, id)
                )
            }
        }
        val intruderBtn = Dipper.iconButton(this, R.drawable.ic_lightning, Color.WHITE, Dipper.purple).apply {
            setOnClickListener {
                startActivity(
                    Intent(this@FlowActivity, IntruderActivity::class.java)
                        .putExtra(IntruderActivity.EXTRA_FLOW_ID, id)
                )
            }
        }

        root.addView(title, lp(bottom = 8))
        root.addView(url)
        root.addView(summary)
        if (!isConnect) {
            val tabsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(tabReq, LinearLayout.LayoutParams(0, dp(48), 1f))
                addView(tabResp, LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(8) })
                addView(copyIcon, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(8) })
            }
            root.addView(tabsRow, lp(bottom = 8))
        }
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val connectCopy = Dipper.button(this, "Copy", Dipper.card2)
        if (isConnect) {
            root.addView(row(connectCopy.apply { setOnClickListener { Dipper.copy(this@FlowActivity, "Dipper", reqText) } }), lp(top = 8))
        } else {
            val actionsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(curlBtn, LinearLayout.LayoutParams(0, dp(48), 1f))
                addView(repeaterBtn, LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(8) })
                addView(intruderBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(8) })
            }
            root.addView(actionsRow, lp(top = 8))
        }
        setContentView(root)
        show(true)
    }

    private fun lp(top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(top)
            bottomMargin = dp(bottom)
        }

    private fun row(vararg views: android.view.View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            views.forEachIndexed { i, v ->
                addView(v, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                    if (i > 0) leftMargin = dp(8)
                })
            }
        }

    private fun show(request: Boolean) {
        showingReq = request
        content.setText(if (request) reqText else respText)
        tabReq.background = Dipper.rounded(this, if (request) Dipper.blue else Dipper.card2)
        tabReq.setTextColor(if (request) Dipper.bg else Dipper.muted)
        tabResp.background = Dipper.rounded(this, if (request) Dipper.card2 else Dipper.blue)
        tabResp.setTextColor(if (request) Dipper.muted else Dipper.bg)
    }

    companion object {
        const val EXTRA_FLOW_ID = "flow_id"
    }
}
