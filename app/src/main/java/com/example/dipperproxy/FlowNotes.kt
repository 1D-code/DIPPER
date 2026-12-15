package com.example.dipperproxy

import android.content.Context
import org.json.JSONObject

/** Per-flow annotations (a highlight color and a free-text note), keyed by flow id.
 *  Lives entirely on the Android side -- the Go engine's flow store knows nothing about
 *  this, so a note survives exactly as long as the flow itself does and is gone once
 *  History is cleared. */
object FlowNotes {
    val colorNames = listOf("" to "None", "red" to "Red", "orange" to "Orange", "green" to "Green", "blue" to "Blue")

    private fun store(ctx: Context) = ctx.getSharedPreferences(ProxyService.PREFS, Context.MODE_PRIVATE)

    private fun all(ctx: Context): JSONObject =
        try { JSONObject(store(ctx).getString("flow_notes", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }

    private fun persist(ctx: Context, obj: JSONObject) {
        store(ctx).edit().putString("flow_notes", obj.toString()).apply()
    }

    fun getNote(ctx: Context, id: Long): String =
        all(ctx).optJSONObject(id.toString())?.optString("note", "") ?: ""

    fun getColor(ctx: Context, id: Long): String =
        all(ctx).optJSONObject(id.toString())?.optString("color", "") ?: ""

    fun setNote(ctx: Context, id: Long, note: String) {
        val obj = all(ctx)
        val entry = obj.optJSONObject(id.toString()) ?: JSONObject()
        entry.put("note", note)
        obj.put(id.toString(), entry)
        persist(ctx, obj)
    }

    fun setColor(ctx: Context, id: Long, color: String) {
        val obj = all(ctx)
        val entry = obj.optJSONObject(id.toString()) ?: JSONObject()
        entry.put("color", color)
        obj.put(id.toString(), entry)
        persist(ctx, obj)
    }

    fun colorValue(name: String): Int = when (name) {
        "red" -> Dipper.red
        "orange" -> Dipper.orange
        "green" -> Dipper.green
        "blue" -> Dipper.blue
        else -> Dipper.muted
    }
}
