package com.example.timetable

import android.content.Context
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * 用户自己的校历校正层。
 *
 * 教务校历可能配错、学校可能临时调整作息，所以这里允许覆盖：
 * - 第 1 周周一日期
 * - 当前周偏移（学校周次和实际教学周错位时用）
 * - 每节课的起止时间
 *
 * 只保存覆盖值，原始 meta/节次仍然保留；点“恢复教务默认”即可回到原样。
 */
object CalendarPrefs {
    private const val SP = "calendar_prefs"
    private const val START = "start_monday"
    private const val OFFSET = "week_offset"
    private const val PERIODS = "periods"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
    private val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)

    fun startMonday(ctx: Context): String? =
        prefs(ctx).getString(START, null)?.takeIf { it.length == 10 }

    fun setStartMonday(ctx: Context, date: String?) {
        val e = prefs(ctx).edit()
        if (date.isNullOrBlank()) e.remove(START) else e.putString(START, mondayOf(date))
        e.apply()
    }

    fun weekOffset(ctx: Context): Int = prefs(ctx).getInt(OFFSET, 0)

    fun setWeekOffset(ctx: Context, offset: Int) {
        if (offset == 0) prefs(ctx).edit().remove(OFFSET).apply()
        else prefs(ctx).edit().putInt(OFFSET, offset.coerceIn(-10, 10)).apply()
    }

    fun periods(ctx: Context): List<Period>? {
        val raw = prefs(ctx).getString(PERIODS, null) ?: return null
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val idx = o.optInt("index", 0)
                    val start = o.optString("start").take(5)
                    val end = o.optString("end").take(5)
                    if (idx > 0 && start.length == 5 && end.length == 5) add(Period(idx, start, end))
                }
            }.takeIf { it.size >= 4 }
        }.getOrNull()
    }

    fun setPeriods(ctx: Context, list: List<Period>) {
        val arr = JSONArray()
        list.sortedBy { it.index }.forEach {
            arr.put(org.json.JSONObject().put("index", it.index).put("start", it.start).put("end", it.end))
        }
        prefs(ctx).edit().putString(PERIODS, arr.toString()).apply()
    }

    fun clearStart(ctx: Context) = prefs(ctx).edit().remove(START).remove(OFFSET).apply()

    fun clearPeriods(ctx: Context) = prefs(ctx).edit().remove(PERIODS).apply()

    fun hasAny(ctx: Context): Boolean =
        startMonday(ctx) != null || prefs(ctx).contains(PERIODS) || weekOffset(ctx) != 0

    /**
     * 套用学校已核实的第 1 周周一（见 School.verifiedStartMonday）。
     * 校历起始日含注册周时，自动解析会整体错一周，这里先纠正；
     * 用户手动设置（startMonday 覆盖）优先级更高，在 apply() 里最后生效。
     */
    fun applyVerifiedStart(meta: Meta): Meta {
        val v = School.verifiedStartMonday[meta.semesterId] ?: return meta
        if (v == meta.startMonday) return meta
        val now = (daysBetween(v, today()) / 7 + 1).coerceIn(1, meta.maxWeek)
        return meta.copy(startMonday = v, nowWeek = now)
    }

    /** 把覆盖层套到教务 meta 上。 */
    fun apply(ctx: Context, meta: Meta): Meta {
        val start = startMonday(ctx) ?: meta.startMonday
        if (start.isBlank()) return meta
        val rawNow = (daysBetween(start, today()) / 7 + 1)
        val now = (rawNow + weekOffset(ctx)).coerceIn(1, meta.maxWeek)
        return meta.copy(startMonday = start, nowWeek = now)
    }

    fun formatPeriods(list: List<Period>): String =
        list.sortedBy { it.index }.joinToString("\n") { "${it.index} ${it.start} ${it.end}" }

    /** 接受每行 "1 08:20 09:05" 或 "1 08:20-09:05"。 */
    fun parsePeriods(text: String): List<Period>? {
        val out = ArrayList<Period>()
        for (line in text.lineSequence()) {
            val t = line.trim()
            if (t.isEmpty()) continue
            val m = Regex("^(\\d{1,2})\\s+((?:[01]?\\d|2[0-3]):[0-5]\\d)\\s*[-—~～至]?\\s*((?:[01]?\\d|2[0-3]):[0-5]\\d)$").find(t) ?: return null
            val idx = m.groupValues[1].toIntOrNull() ?: return null
            val start = m.groupValues[2].padStart(5, '0')
            val end = m.groupValues[3].padStart(5, '0')
            if (idx !in 1..20 || start >= end) return null
            out.add(Period(idx, start, end))
        }
        return out.takeIf { it.size >= 4 && it.map { p -> p.index }.distinct().size == it.size }
    }

    fun mondayOf(date: String): String {
        val d = runCatching { fmt.parse(date) }.getOrNull() ?: return date
        val c = Calendar.getInstance().apply { time = d }
        while (c.get(Calendar.DAY_OF_WEEK) != Calendar.MONDAY) c.add(Calendar.DAY_OF_MONTH, -1)
        return fmt.format(c.time)
    }

    private fun today(): String = fmt.format(java.util.Date())

    private fun daysBetween(a: String, b: String): Int {
        val t1 = runCatching { fmt.parse(a)?.time }.getOrNull() ?: return 0
        val t2 = runCatching { fmt.parse(b)?.time }.getOrNull() ?: return 0
        return Math.floorDiv(t2 - t1, 86400000L).toInt()
    }
}
