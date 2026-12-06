package com.example.dipperproxy

import android.app.Activity
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/** Fetches a well-known public wordlist (SecLists' common.txt) on the phone's own
 *  network connection -- nothing to do with Dipper's own proxy socket. */
object WordlistDownloader {
    private const val COMMON_WORDLIST_URL =
        "https://raw.githubusercontent.com/danielmiessler/SecLists/master/Discovery/Web-Content/common.txt"
    private const val MAX_LINES = 20_000

    fun fetchInto(activity: Activity, button: android.view.View, words: EditText, status: TextView) {
        button.isEnabled = false
        status.setTextColor(Dipper.blue)
        status.text = "Downloading common.txt..."
        Thread {
            try {
                val conn = (URL(COMMON_WORDLIST_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                    requestMethod = "GET"
                }
                conn.connect()
                if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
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
                val n = text.lineSequence().count { it.isNotBlank() }
                activity.runOnUiThread {
                    words.setText(text)
                    status.setTextColor(Dipper.green)
                    status.text = "Loaded $n words from SecLists common.txt"
                    button.isEnabled = true
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    status.setTextColor(Dipper.red)
                    status.text = "Download failed: ${e.message}"
                    button.isEnabled = true
                    Toast.makeText(activity, "Check your internet connection and try again", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }
}
