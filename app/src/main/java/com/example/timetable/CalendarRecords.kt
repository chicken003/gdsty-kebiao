package com.example.timetable

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 本 App 写入系统日历后留下的事件记录，用来精确删除。
 * 只保存事件 ID、日历 ID、标题、开始时间，不保存课程以外的东西。
 */
object CalendarRecords {
    private const val SP = "calendar_records"
    private const val KEY = "items"

    data class Rec(
        val id: Long,
        val calendarId: Long,
        val title: String,
        val startMillis: Long
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)

    fun all(ctx: Context): List<Rec> {
        val out = ArrayList<Rec>()
        runCatching {
            val arr = JSONArray(prefs(ctx).getString(KEY, "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optLong("id", -1)
                if (id <= 0) continue
                out.add(
                    Rec(
                        id = id,
                        calendarId = o.optLong("calendarId", -1),
                        title = o.optString("title", ""),
                        startMillis = o.optLong("start", 0)
                    )
                )
            }
        }
        return out
    }

    @Synchronized
    fun add(ctx: Context, recs: List<Rec>) {
        if (recs.isEmpty()) return
        val map = LinkedHashMap<Long, Rec>()
        all(ctx).forEach { map[it.id] = it }
        recs.forEach { map[it.id] = it }
        save(ctx, map.values.toList())
    }

    @Synchronized
    fun remove(ctx: Context, ids: Set<Long>) {
        if (ids.isEmpty()) return
        save(ctx, all(ctx).filter { it.id !in ids })
    }

    fun clear(ctx: Context) {
        prefs(ctx).edit().remove(KEY).apply()
    }

    private fun save(ctx: Context, recs: List<Rec>) {
        val arr = JSONArray()
        recs.forEach { r ->
            arr.put(
                JSONObject()
                    .put("id", r.id)
                    .put("calendarId", r.calendarId)
                    .put("title", r.title)
                    .put("start", r.startMillis)
            )
        }
        prefs(ctx).edit().putString(KEY, arr.toString()).apply()
    }
}
