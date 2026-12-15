package com.example.dipperproxy

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** A named, saved scope -- "Client A: *.clienta.com" -- that can be switched to later.
 *  Selecting a project just writes its scope into the same shared scope storage every
 *  other screen already reads, so nothing else needs to know projects exist. */
data class Project(var name: String, var scope: String)

object ProjectManager {
    private fun store(ctx: Context) = ctx.getSharedPreferences(ProxyService.PREFS, Context.MODE_PRIVATE)

    fun load(ctx: Context): MutableList<Project> {
        val raw = store(ctx).getString("projects", "[]") ?: "[]"
        val arr = try { JSONArray(raw) } catch (e: Exception) { JSONArray() }
        val out = mutableListOf<Project>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(Project(o.optString("name"), o.optString("scope")))
        }
        return out
    }

    fun save(ctx: Context, projects: List<Project>) {
        val arr = JSONArray()
        for (p in projects) arr.put(JSONObject().put("name", p.name).put("scope", p.scope))
        store(ctx).edit().putString("projects", arr.toString()).apply()
    }

    fun activeName(ctx: Context): String = store(ctx).getString("active_project", "") ?: ""

    fun setActiveName(ctx: Context, name: String) {
        store(ctx).edit().putString("active_project", name).apply()
    }
}
