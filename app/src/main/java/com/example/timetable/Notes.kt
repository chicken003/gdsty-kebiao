package com.example.timetable

import android.content.Context
import org.json.JSONObject

/**
 * 每门课的私人备注，仅保存在本机。
 * 按「学号 + 学期 + 课程名」隔离，换账号/换学期不会串。
 */
object Notes {
    private const val SP = "course_notes"
    private const val KEY = "map"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)

    private fun key(ctx: Context, semester: String, courseName: String): String {
        val account = Creds.activeUser(ctx)
        return "$account|$semester|$courseName"
    }

    fun get(ctx: Context, semester: String, courseName: String): String {
        val map = load(ctx)
        return map[key(ctx, semester, courseName)] ?: ""
    }

    fun set(ctx: Context, semester: String, courseName: String, text: String) {
        val map = load(ctx)
        val k = key(ctx, semester, courseName)
        val v = text.trim()
        if (v.isEmpty()) map.remove(k) else map[k] = v
        save(ctx, map)
    }

    fun remove(ctx: Context, semester: String, courseName: String) {
        val map = load(ctx)
        map.remove(key(ctx, semester, courseName))
        save(ctx, map)
    }

    private fun load(ctx: Context): MutableMap<String, String> {
        val out = HashMap<String, String>()
        runCatching {
            val o = JSONObject(prefs(ctx).getString(KEY, "{}") ?: "{}")
            o.keys().forEach { k -> out[k] = o.optString(k, "") }
        }
        return out
    }

    private fun save(ctx: Context, map: Map<String, String>) {
        val o = JSONObject()
        map.forEach { (k, v) -> if (v.isNotBlank()) o.put(k, v) }
        prefs(ctx).edit().putString(KEY, o.toString()).apply()
    }
}
