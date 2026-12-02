package com.example.dipperproxy

import android.Manifest
import android.content.Context
import android.net.ConnectivityManager
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * Switches the phone's global HTTP proxy on and off.
 * Needs WRITE_SECURE_SETTINGS, granted once from a computer:
 *   adb shell pm grant com.example.dipperproxy android.permission.WRITE_SECURE_SETTINGS
 */
object SystemProxy {
    private const val KEY = "http_proxy"
    const val GRANT_CMD =
        "adb shell pm grant com.example.dipperproxy android.permission.WRITE_SECURE_SETTINGS"

    fun canWrite(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    /** True only if the phone is currently pointed at OUR proxy (not someone else's). */
    fun isOurs(ctx: Context): Boolean =
        try {
            Settings.Global.getString(ctx.contentResolver, KEY) == ProxyService.ADDR
        } catch (e: Exception) {
            false
        }

    fun set(ctx: Context): Boolean =
        try {
            canWrite(ctx) && Settings.Global.putString(ctx.contentResolver, KEY, ProxyService.ADDR)
        } catch (e: Exception) {
            false
        }

    /** Only clears our own setting, so a proxy the user configured elsewhere is never wiped. */
    fun clearIfOurs(ctx: Context) {
        try {
            if (canWrite(ctx) && isOurs(ctx)) {
                Settings.Global.putString(ctx.contentResolver, KEY, ":0")
            }
        } catch (e: Exception) {
            // nothing more we can do
        }
    }

    /** The proxy the phone is effectively using right now (global OR set on the Wi-Fi network), or null. */
    fun effective(ctx: Context): String? =
        try {
            val p = ctx.getSystemService(ConnectivityManager::class.java).defaultProxy
            when {
                p == null -> null
                p.host.isNullOrEmpty() -> "PAC script"
                else -> "${p.host}:${p.port}"
            }
        } catch (e: Exception) {
            null
        }
}
