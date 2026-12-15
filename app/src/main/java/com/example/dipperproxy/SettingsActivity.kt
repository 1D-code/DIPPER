package com.example.dipperproxy

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import engine.Engine
import java.io.File
import java.security.MessageDigest

class SettingsActivity : Activity() {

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
        render()
    }

    /** Rebuilds the whole screen -- simplest way to show a theme change immediately. */
    private fun render() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(Dipper.bg)
        }
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        col.addView(themeCard())
        col.addView(behaviorCard(), lp(top = 14))
        col.addView(certCard(), lp(top = 14))

        scroll.addView(col)
        root.addView(Dipper.backBar(this, "SETTINGS", Dipper.blue), lp(bottom = 10))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun lp(top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(top); bottomMargin = dp(bottom)
        }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Dipper.blue)
        setPadding(0, 0, 0, dp(8))
    }

    private fun card(vararg views: android.view.View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = Dipper.rounded(this@SettingsActivity, Dipper.card, 14)
            views.forEach { addView(it, lp(bottom = 8)) }
        }

    // ---------------- theme ----------------

    private fun themeCard(): LinearLayout {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        ThemeName.values().forEachIndexed { i, t ->
            val active = t == Dipper.current
            val btn = Dipper.button(
                this, t.label,
                if (active) Dipper.blue else Dipper.card2,
                if (active) Dipper.bg else Dipper.muted
            ).apply {
                setOnClickListener {
                    Dipper.setTheme(this@SettingsActivity, t)
                    render() // rebuild with the new palette right away
                }
            }
            row.addView(btn, LinearLayout.LayoutParams(0, dp(48), 1f).apply { if (i > 0) leftMargin = dp(8) })
        }
        return card(sectionTitle("Theme"), row)
    }

    // ---------------- behavior ----------------

    private fun behaviorCard(): LinearLayout {
        val prefs = getSharedPreferences(ProxyService.PREFS, MODE_PRIVATE)
        val auto = CheckBox(this).apply {
            text = "Automatically switch the phone's proxy with Intercept"
            textSize = 13f
            setTextColor(Dipper.textColor)
            buttonTintList = ColorStateList.valueOf(Dipper.green)
            isChecked = prefs.getBoolean(ProxyService.KEY_AUTO_PROXY, true)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(ProxyService.KEY_AUTO_PROXY, on).apply() }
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
        val views = mutableListOf<android.view.View>(sectionTitle("Behavior"), auto, pass)
        if (!SystemProxy.canWrite(this)) {
            views.add(TextView(this).apply {
                textSize = 11f
                setTextColor(Dipper.muted)
                setTextIsSelectable(true)
                text = "Automatic switching needs a one-time permission. Run this on your " +
                    "computer with the phone connected, then reopen Dipper:\n\n" + SystemProxy.GRANT_CMD
            })
        }
        return card(*views.toTypedArray())
    }

    // ---------------- certificate ----------------

    private fun certCard(): LinearLayout {
        val fp = Engine.caFingerprint().take(8)
        val info = TextView(this).apply {
            textSize = 12f
            setTextColor(Dipper.muted)
            setTextIsSelectable(true)
            text = "Fingerprint: $fp"
        }
        val export = Dipper.button(this, "Export CA Certificate", Dipper.card2).apply {
            setOnClickListener { saveCaToDownloads() }
        }
        val open = Dipper.button(this, "Open Security Settings", Dipper.card2).apply {
            setOnClickListener { startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
        }
        return card(sectionTitle("Certificate"), info, export, open)
    }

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
                        "Open Security Settings, then Encryption & credentials > " +
                        "Install a certificate > CA certificate, and pick $fileName from Downloads.\n\n" +
                        "Remove any older Dipper certificates first: Encryption & credentials > User credentials."
                )
                .setPositiveButton("OK", null)
                .show()
        } catch (e: Exception) {
            Toast.makeText(this, "Failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
