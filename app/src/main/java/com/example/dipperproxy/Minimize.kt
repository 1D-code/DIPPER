package com.example.dipperproxy

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast

/** Shrinks Dipper to a small floating icon so you can keep using another app
 *  (for example while recording or in a split/PiP layout) and tap back in later. */
object Minimize {
    fun toOverlay(activity: Activity) {
        if (!canDrawOverlays(activity)) {
            Toast.makeText(
                activity,
                "Allow \"Display over other apps\" for Dipper, then tap Minimize again.",
                Toast.LENGTH_LONG
            ).show()
            activity.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${activity.packageName}")
                )
            )
            return
        }
        activity.startService(Intent(activity, BubbleService::class.java))
        activity.moveTaskToBack(true)
    }

    fun canDrawOverlays(activity: Activity): Boolean =
        Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(activity)
}
