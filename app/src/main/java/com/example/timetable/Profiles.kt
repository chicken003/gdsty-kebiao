package com.example.timetable

import android.content.Context
import org.json.JSONObject

/** 本地多课表：把当前整套课表存成命名副本，可切换、删除。 */
object Profiles {
    private const val SP = "profiles"
    private const val KEY = "items"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)

    fun list(ctx: Context): List<String> = runCatching {
        val o = JSONObject(prefs(ctx).getString(KEY, "{}") ?: "{}")
        o.keys().asSequence().sorted().toList()
    }.getOrDefault(emptyList())

    fun save(ctx: Context, name: String): Boolean = runCatching {
        val clean = name.trim().take(24)
        if (clean.isBlank()) return false
        val o = JSONObject(prefs(ctx).getString(KEY, "{}") ?: "{}")
        o.put(clean, Backup.snapshot(ctx, share = false))
        prefs(ctx).edit().putString(KEY, o.toString()).apply()
        true
    }.getOrDefault(false)

    fun load(ctx: Context, name: String): String? = runCatching {
        val o = JSONObject(prefs(ctx).getString(KEY, "{}") ?: "{}")
        val snap = o.optJSONObject(name) ?: return "副本不存在"
        Backup.restore(ctx, snap)
    }.getOrElse { "恢复失败：${it.message ?: "副本损坏"}" }

    fun delete(ctx: Context, name: String) {
        val o = JSONObject(prefs(ctx).getString(KEY, "{}") ?: "{}")
        o.remove(name)
        prefs(ctx).edit().putString(KEY, o.toString()).apply()
    }
}
