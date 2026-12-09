package com.example.timetable

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import androidx.core.content.ContextCompat
import java.util.TimeZone

/**
 * 把课表写进系统日历。
 *
 * 安全原则：
 * 1. 新版每批写入后立即保存事件 ID，删除时优先按 ID 精确删除；
 * 2. 同时保留 [MARK] 备注标记，作为旧版数据的兜底；
 * 3. 删除只针对本 App 的记录或带标记的日程，绝不按日期/账户清空用户日历。
 */
object CalendarSync {

    const val MARK = "[广生态课表]"

    data class CalendarInfo(
        val id: Long,
        val displayName: String,
        val accountName: String,
        val primary: Boolean
    )

    data class ImportOutcome(val inserted: Int, val skipped: Int, val failed: Int)
    data class DeleteInfo(val total: Int, val recorded: Int, val legacyOnly: Int)

    fun hasPermission(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** 所有可写（至少是协作者权限）且可见的日历 */
    fun writableCalendars(ctx: Context): List<CalendarInfo> {
        val out = ArrayList<CalendarInfo>()
        val projection = arrayOf(
            Calendars._ID,
            Calendars.CALENDAR_DISPLAY_NAME,
            Calendars.ACCOUNT_NAME,
            Calendars.IS_PRIMARY
        )
        val selection = "${Calendars.CALENDAR_ACCESS_LEVEL}>=? AND ${Calendars.VISIBLE}=1"
        val args = arrayOf(Calendars.CAL_ACCESS_CONTRIBUTOR.toString())

        runCatching {
            ctx.contentResolver.query(
                Calendars.CONTENT_URI,
                projection,
                selection,
                args,
                "${Calendars.IS_PRIMARY} DESC, ${Calendars.CALENDAR_DISPLAY_NAME} ASC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: "日历"
                    val account = c.getString(2).orEmpty()
                    out.add(
                        CalendarInfo(
                            id = c.getLong(0),
                            displayName = name,
                            accountName = account,
                            primary = c.getInt(3) == 1
                        )
                    )
                }
            }
        }
        return out
    }

    /** 同一时间段里已经由本 App 写过的日程（标题|开始时间），用来去重 */
    fun existingKeys(ctx: Context, fromMillis: Long, toMillis: Long): Set<String> {
        val keys = HashSet<String>()
        val selection = "${Events.DESCRIPTION} LIKE ? AND ${Events.DTSTART}>=? AND ${Events.DTSTART}<?"
        val args = arrayOf("$MARK%", fromMillis.toString(), toMillis.toString())
        runCatching {
            ctx.contentResolver.query(
                Events.CONTENT_URI,
                arrayOf(Events.TITLE, Events.DTSTART),
                selection,
                args,
                null
            )?.use { c ->
                while (c.moveToNext()) {
                    keys.add("${c.getString(0).orEmpty()}|${c.getLong(1)}")
                }
            }
        }
        return keys
    }

    /**
     * 分批写入；每批成功后立刻记录事件 ID，避免中途失败后无法精确删除。
     * 返回新增、跳过重复、失败条数。
     */
    fun importEvents(
        ctx: Context,
        calendarId: Long,
        occurrences: List<Occurrence>,
        skipKeys: Set<String>
    ): ImportOutcome {
        if (occurrences.isEmpty()) return ImportOutcome(0, 0, 0)

        val items = occurrences.filter { "${it.course.name}|${it.startMillis}" !in skipKeys }
        val skipped = occurrences.size - items.size
        if (items.isEmpty()) return ImportOutcome(0, skipped, 0)

        val zone = TimeZone.getDefault().id
        var inserted = 0
        var failed = 0
        var index = 0

        while (index < items.size) {
            val end = minOf(index + 50, items.size)
            val ops = ArrayList<ContentProviderOperation>(end - index)
            for (i in index until end) {
                val o = items[i]
                val desc = buildString {
                    append(MARK)
                    append('\n')
                    append("第").append(o.week).append("周")
                    if (o.course.teacher.isNotBlank()) append("　教师：").append(o.course.teacher)
                    if (o.course.location.isNotBlank()) append("　地点：").append(o.course.location)
                }

                val values = ContentValues().apply {
                    put(Events.CALENDAR_ID, calendarId)
                    put(Events.TITLE, o.course.name)
                    put(Events.DESCRIPTION, desc)
                    put(Events.EVENT_LOCATION, o.course.location)
                    put(Events.DTSTART, o.startMillis)
                    put(Events.DTEND, o.endMillis)
                    put(Events.EVENT_TIMEZONE, zone)
                    put(Events.HAS_ALARM, 0)
                    put(Events.ALL_DAY, 0)
                    put(Events.AVAILABILITY, Events.AVAILABILITY_BUSY)
                }
                ops.add(
                    ContentProviderOperation.newInsert(Events.CONTENT_URI)
                        .withValues(values)
                        .build()
                )
            }

            val chunkSize = end - index
            try {
                val results = ctx.contentResolver.applyBatch(CalendarContract.AUTHORITY, ops)
                val recs = ArrayList<CalendarRecords.Rec>()
                results.forEachIndexed { i, r ->
                    val uri = r.uri ?: return@forEachIndexed
                    val item = items[index + i]
                    recs.add(
                        CalendarRecords.Rec(
                            id = ContentUris.parseId(uri),
                            calendarId = calendarId,
                            title = item.course.name,
                            startMillis = item.startMillis
                        )
                    )
                }
                if (recs.isNotEmpty()) CalendarRecords.add(ctx, recs)
                inserted += recs.size
                failed += chunkSize - recs.size
            } catch (e: Exception) {
                // 这批整体失败：如实返回，不假装成功
                failed += chunkSize
            }
            index = end
        }
        return ImportOutcome(inserted, skipped, failed)
    }

    /** 删除前的统计：总共能删多少、其中多少是有 ID 记录、多少是旧版只能靠标记 */
    fun deleteInfo(ctx: Context): DeleteInfo {
        val records = CalendarRecords.all(ctx)
        val recIds = records.map { it.id }.toSet()
        val liveRec = existingEventIds(ctx, recIds)
        val markerIds = markerEventIds(ctx)
        val total = (liveRec + markerIds).size
        return DeleteInfo(
            total = total,
            recorded = liveRec.size,
            legacyOnly = (markerIds - liveRec).size
        )
    }

    /**
     * 一键删除本 App 的日程：
     * 先按保存的事件 ID 精确删除，再按 [MARK] 兜底删除旧版数据；
     * 绝不触碰其他来源的日程。
     */
    fun deleteAll(ctx: Context): Int {
        var deleted = 0
        val records = CalendarRecords.all(ctx)

        val recIds = records.map { it.id }.toSet()
        val live = existingEventIds(ctx, recIds)
        for (id in live) deleted += deleteEvent(ctx, id)

        // 剩下的带标记日程：旧版没有 ID，或 ID 删除失败时的兜底
        for (id in markerEventIds(ctx)) deleted += deleteEvent(ctx, id)

        CalendarRecords.clear(ctx)
        return deleted
    }

    private fun deleteEvent(ctx: Context, id: Long): Int = runCatching {
        ctx.contentResolver.delete(ContentUris.withAppendedId(Events.CONTENT_URI, id), null, null)
    }.getOrDefault(0)

    private fun markerEventIds(ctx: Context): Set<Long> {
        val ids = HashSet<Long>()
        runCatching {
            ctx.contentResolver.query(
                Events.CONTENT_URI,
                arrayOf(Events._ID),
                "${Events.DESCRIPTION} LIKE ?",
                arrayOf("$MARK%"),
                null
            )?.use { c ->
                while (c.moveToNext()) ids.add(c.getLong(0))
            }
        }
        return ids
    }

    private fun existingEventIds(ctx: Context, ids: Set<Long>): Set<Long> {
        if (ids.isEmpty()) return emptySet()
        val out = HashSet<Long>()
        val all = ids.toList()
        var index = 0
        while (index < all.size) {
            val end = minOf(index + 100, all.size)
            val chunk = all.subList(index, end)
            val placeholders = chunk.joinToString(",") { "?" }
            runCatching {
                ctx.contentResolver.query(
                    Events.CONTENT_URI,
                    arrayOf(Events._ID),
                    "${Events._ID} IN ($placeholders)",
                    chunk.map { it.toString() }.toTypedArray(),
                    null
                )?.use { c ->
                    while (c.moveToNext()) out.add(c.getLong(0))
                }
            }
            index = end
        }
        return out
    }
}
