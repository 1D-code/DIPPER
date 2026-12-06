package com.example.dipperproxy

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Wordlists for File Buster and Intruder. A full list can run to tens of thousands of
 * lines, and an Android EditText showing that much text directly gets slow to type or
 * scroll in -- so the list is kept as a plain string behind a compact one-line summary,
 * and only appears in a full-size box inside a popup when you actually want to see or
 * edit it.
 */
object WordlistManager {

    enum class Tier(val label: String, val url: String?) {
        TINY("Tiny (built-in, ~40 words, no internet needed)", null),
        SMALL("Small (~700 words)", "https://raw.githubusercontent.com/danielmiessler/SecLists/master/Discovery/Web-Content/quickhits.txt"),
        MEDIUM("Medium (~4,700 words)", "https://raw.githubusercontent.com/danielmiessler/SecLists/master/Discovery/Web-Content/common.txt"),
        LARGE("Large (up to 20,000 words)", "https://raw.githubusercontent.com/danielmiessler/SecLists/master/Discovery/Web-Content/raft-large-words.txt"),
    }

    private const val MAX_LINES = 20_000

    private val tinyList = """
        admin
        login
        backup
        config
        .env
        .git
        .htaccess
        api
        api/v1
        test
        uploads
        images
        assets
        static
        js
        css
        robots.txt
        sitemap.xml
        .well-known/security.txt
        server-status
        phpinfo.php
        wp-admin
        wp-login.php
        dashboard
        console
        debug
        swagger
        docs
        README.md
        LICENSE
        package.json
        composer.json
        .DS_Store
        old
        temp
        tmp
        dev
        staging
        private
        secret
        internal
        health
    """.trimIndent()

    /** Summary text for the compact label: "N words loaded" plus a short preview. */
    fun summary(text: String): String {
        val lines = text.lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return "No wordlist loaded"
        val preview = lines.take(3).joinToString(", ")
        return "${lines.size} words loaded: $preview${if (lines.size > 3) ", ..." else ""}"
    }

    /** Shows a size-tier chooser, then loads the chosen list into onLoaded. Reports
     *  progress and failure in `status` itself, so callers don't need their own state. */
    fun showPicker(activity: Activity, status: TextView, onLoaded: (String) -> Unit) {
        val labels = Tier.values().map { it.label }.toTypedArray()
        AlertDialog.Builder(activity, Dipper.DARK_DIALOG)
            .setTitle("Choose a wordlist size")
            .setItems(labels) { _, which -> load(activity, Tier.values()[which], status, onLoaded) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun load(activity: Activity, tier: Tier, status: TextView, onLoaded: (String) -> Unit) {
        if (tier.url == null) {
            onLoaded(tinyList)
            status.setTextColor(Dipper.green)
            status.text = summary(tinyList)
            return
        }
        status.setTextColor(Dipper.blue)
        status.text = "Downloading ${tier.label}..."
        Thread {
            try {
                val conn = (URL(tier.url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                    requestMethod = "GET"
                }
                conn.connect()
                if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode} from ${tier.url}")
                val sb = StringBuilder()
                BufferedReader(InputStreamReader(conn.inputStream)).use { r ->
                    var line: String?
                    var count = 0
                    while (r.readLine().also { line = it } != null && count < MAX_LINES) {
                        sb.append(line).append('\n')
                        count++
                    }
                }
                conn.disconnect()
                val text = sb.toString()
                activity.runOnUiThread {
                    onLoaded(text)
                    status.setTextColor(Dipper.green)
                    status.text = summary(text)
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    status.setTextColor(Dipper.red)
                    status.text = "Download failed: ${e.message}"
                    Toast.makeText(activity, "Check your internet connection and try again", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    /** A full-size editor for the current wordlist, in a popup rather than inline, so
     *  the surrounding screen stays fast no matter how long the list is. */
    fun editDialog(activity: Activity, current: String, status: TextView, onSave: (String) -> Unit) {
        val dp = { v: Int -> Dipper.dp(activity, v) }
        val input = EditText(activity).apply {
            setText(current)
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(Dipper.textColor)
            background = Dipper.rounded(activity, Dipper.card2)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            minLines = 12
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        }
        AlertDialog.Builder(activity, Dipper.DARK_DIALOG)
            .setTitle("Edit wordlist")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val text = input.text.toString()
                onSave(text)
                status.setTextColor(Dipper.textColor)
                status.text = summary(text)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
