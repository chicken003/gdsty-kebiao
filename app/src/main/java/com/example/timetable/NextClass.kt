package com.example.timetable

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 「下一节课」的共享计算，供首页卡片和桌面小组件使用。
 * 只读本地缓存（meta + 周课表），不发起网络请求；
 * 未来 14 天内有任何一周缓存缺失就返回 null，避免把“没加载”误判成“没课”。
 */
object NextClass {

    fun find(ctx: Context): Occurrence? {
        val api = TimetableApi(ctx.applicationContext)
        val meta = api.cachedMeta() ?: return null
        val now = System.currentTimeMillis()
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        val cal = Calendar.getInstance()

        for (offset in 0..13) {
            cal.time = Date()
            cal.add(Calendar.DAY_OF_YEAR, offset)
            val date = cal.time
            val dateStr = fmt.format(date)
            val week = weekFor(meta, date)
            val data = api.cachedWeek(meta, week) ?: return null
            val dow = weekdayOf(date)
            val items = data.items
                .filter { it.day == dow }
                .sortedBy { it.startTime }
            for (c in items) {
                val s = millisAt(dateStr, c.startTime) ?: continue
                val e = millisAt(dateStr, c.endTime) ?: continue
                if (e > now) return Occurrence(dateStr, week, c, s, e)
            }
        }
        return null
    }

    /**
     * 一次算清「下一节课、今天、明天」，供桌面小组件使用。
     * find + day(0) + day(1) 三个入口各自会新建 Api 并重复解析同一周的缓存 JSON；
     * 这里合并成一次，meta 只解析一次、每个周缓存只解析一次，降低组件每分钟刷新的 CPU / GC。
     */
    class Snapshot(
        val next: Occurrence?,
        val today: List<Occurrence>?,
        val tomorrow: List<Occurrence>?,
        /** 从明天起第一个「有课」的日子；今天已上完或今天没课时，首页和小组件用它 */
        val nextDay: DayPlan?
    )

    /** 某一天的全部课程，外加是第几天（1 = 明天）。 */
    class DayPlan(val offset: Int, val date: String, val week: Int, val list: List<Occurrence>)

    fun snapshot(ctx: Context): Snapshot {
        val api = TimetableApi(ctx.applicationContext)
        val meta = api.cachedMeta() ?: return Snapshot(null, null, null, null)
        val now = System.currentTimeMillis()
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        val cal = Calendar.getInstance()
        val weekData = HashMap<Int, TimetableData?>()

        fun dataForWeek(week: Int): TimetableData? {
            if (weekData.containsKey(week)) return weekData[week]
            val d = api.cachedWeek(meta, week)
            weekData[week] = d
            return d
        }

        fun dayOccurrences(offset: Int): List<Occurrence>? {
            cal.time = Date(now)
            cal.add(Calendar.DAY_OF_YEAR, offset)
            val date = cal.time
            val dateStr = fmt.format(date)
            val week = weekFor(meta, date)
            val data = dataForWeek(week) ?: return null
            val dow = weekdayOf(date)
            return data.items
                .filter { it.day == dow }
                .sortedBy { it.startTime }
                .mapNotNull { c ->
                    val s = millisAt(dateStr, c.startTime) ?: return@mapNotNull null
                    val e = millisAt(dateStr, c.endTime) ?: return@mapNotNull null
                    Occurrence(dateStr, week, c, s, e)
                }
        }

        var next: Occurrence? = null
        for (offset in 0..13) {
            val occs = dayOccurrences(offset) ?: break
            next = occs.firstOrNull { it.endMillis > now }
            if (next != null) break
        }

        var nextDay: DayPlan? = null
        for (offset in 1..13) {
            val occs = dayOccurrences(offset) ?: break
            if (occs.isNotEmpty()) {
                cal.time = Date(now)
                cal.add(Calendar.DAY_OF_YEAR, offset)
                nextDay = DayPlan(offset, fmt.format(cal.time), occs.first().week, occs)
                break
            }
        }

        return Snapshot(next, dayOccurrences(0), dayOccurrences(1), nextDay)
    }

    /** 列表标题：1 = 明日课程，2 = 后天课程，更远显示「M月D日 · 周X 课程」 */
    fun dayHead(offset: Int, date: String): String = when (offset) {
        1 -> "明日课程"
        2 -> "后天课程"
        else -> "${relativeDay(date)} · ${weekdayLabel(date)}"
    }

    /**
     * 首页近三日默认停在第一天有课的日子：
     * 今天还有没上完的课就停在今天，否则找明天、后天；三天都没课才回到今天。
     */
    fun bestStartOffset(ctx: Context): Int {
        val now = System.currentTimeMillis()
        val today = day(ctx, 0)
        if (today != null && today.any { it.endMillis > now }) return 0
        for (offset in 1..2) {
            val list = day(ctx, offset) ?: continue
            if (list.isNotEmpty()) return offset
        }
        return 0
    }

    /** 未来 N 天内的所有课程，用于统一提醒；缓存缺失的周直接跳过。 */
    fun upcoming(ctx: Context, days: Int = 14): List<Occurrence> {
        val api = TimetableApi(ctx.applicationContext)
        val meta = api.cachedMeta() ?: return emptyList()
        val now = System.currentTimeMillis()
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        val cal = Calendar.getInstance()
        val out = ArrayList<Occurrence>()
        for (offset in 0 until days.coerceIn(1, 30)) {
            cal.time = Date()
            cal.add(Calendar.DAY_OF_YEAR, offset)
            val date = cal.time
            val dateStr = fmt.format(date)
            val week = weekFor(meta, date)
            val data = api.cachedWeek(meta, week) ?: continue
            val dow = weekdayOf(date)
            data.items.filter { it.day == dow }.forEach { c ->
                val s = millisAt(dateStr, c.startTime) ?: return@forEach
                val e = millisAt(dateStr, c.endTime) ?: return@forEach
                if (e > now) out.add(Occurrence(dateStr, week, c, s, e))
            }
        }
        return out.sortedBy { it.startMillis }
    }

    /** 今天所有课程；缓存缺失返回 null（与“今天没课”区分） */
    fun today(ctx: Context): List<Occurrence>? = day(ctx, 0)

    /** 相对今天第 offset 天的课程；offset=0 今天、1 明天。缓存缺失返回 null */
    fun day(ctx: Context, offset: Int): List<Occurrence>? {
        val api = TimetableApi(ctx.applicationContext)
        val meta = api.cachedMeta() ?: return null
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        val date = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, offset) }.time
        val dateStr = fmt.format(date)
        val week = weekFor(meta, date)
        val data = api.cachedWeek(meta, week) ?: return null
        val dow = weekdayOf(date)
        return data.items
            .filter { it.day == dow }
            .sortedBy { it.startTime }
            .mapNotNull { c ->
                val s = millisAt(dateStr, c.startTime) ?: return@mapNotNull null
                val e = millisAt(dateStr, c.endTime) ?: return@mapNotNull null
                Occurrence(dateStr, week, c, s, e)
            }
    }

    /** 把剩余毫秒压成“X 小时 Y 分”，首页卡片倒计时使用 */
    fun wordsPrefix(ms: Long, ongoing: Boolean): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val days = total / 86400
        val hours = (total % 86400) / 3600
        val minutes = (total % 3600) / 60
        val head = if (ongoing) "进行中 · 还剩" else "还有"
        return buildString {
            append(head)
            if (days > 0) append(" $days 天")
            if (days > 0 || hours > 0) append(" $hours 小时")
            append(" $minutes 分")
        }
    }

    private fun weekFor(meta: Meta, date: Date): Int {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        if (meta.startMonday.isNotBlank()) {
            return runCatching {
                val a = fmt.parse(meta.startMonday)!!.time
                val t = fmt.parse(fmt.format(date))!!.time
                val days = Math.floorDiv(t - a, 86400000L)
                (1 + Math.floorDiv(days, 7)).toInt().coerceIn(1, meta.maxWeek)
            }.getOrDefault(meta.nowWeek)
        }
        return meta.nowWeek
    }

    private fun weekdayOf(date: Date): Int =
        when (Calendar.getInstance().apply { time = date }.get(Calendar.DAY_OF_WEEK)) {
            Calendar.MONDAY -> 1; Calendar.TUESDAY -> 2; Calendar.WEDNESDAY -> 3
            Calendar.THURSDAY -> 4; Calendar.FRIDAY -> 5; Calendar.SATURDAY -> 6
            Calendar.SUNDAY -> 7; else -> 1
        }

    private fun millisAt(dateStr: String, hhmm: String): Long? = runCatching {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).parse("$dateStr $hhmm")?.time
    }.getOrNull()

    fun weekdayLabel(dateStr: String): String = runCatching {
        val d = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).parse(dateStr)!!
        "周${"一二三四五六日"[weekdayOf(d) - 1]}"
    }.getOrDefault("")

    fun relativeDay(dateStr: String): String {
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())
        return when (dateStr) {
            today -> "今天"
            Dates.shift(today, 1) -> "明天"
            Dates.shift(today, 2) -> "后天"
            else -> Dates.short(dateStr)
        }
    }
}
