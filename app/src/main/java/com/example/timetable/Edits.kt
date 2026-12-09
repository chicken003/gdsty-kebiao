package com.example.timetable

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * 本地调课层。
 *
 * 教务同步仍然只负责“原始课表”，这里保存的是用户自己的增删改：
 * - ADD  手动加课（可以只加某一周，也可以整学期重复）
 * - REPLACE 修改某门教务课程（按原课程的 名称+星期+起止时间 定位）
 * - HIDE  删除某门教务课程（同样按原课程定位）
 *
 * 每次解析周课时都会在教务结果之上合并这一层，所以重新同步不会覆盖本地修改。
 */
object LocalEdits {
    private const val SP = "local_edits"
    private const val VERSION = "version"

    data class Entry(
        val id: String,
        val kind: String,
        val sourceKey: String,
        val item: CourseItem,
        val weeks: Set<Int>,
        val createdAt: Long
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)

    private fun namespace(ctx: Context, semesterId: String): String {
        val user = Creds.activeUser(ctx).ifBlank { "local" }
        return "$user|$semesterId"
    }

    fun version(ctx: Context): Int = prefs(ctx).getInt(VERSION, 0)

    private fun bump(ctx: Context) {
        prefs(ctx).edit().putInt(VERSION, version(ctx) + 1).apply()
    }

    fun key(item: CourseItem): String =
        // 不把起止时间放进 key：用户校正节次时间后，原来的调课/删除仍要能匹配上
        "${item.name}|${item.day}"

    fun entries(ctx: Context, semesterId: String): List<Entry> {
        val raw = prefs(ctx).getString(namespace(ctx, semesterId), null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val itemObj = o.optJSONObject("item") ?: continue
                    val weeks = HashSet<Int>()
                    val wa = o.optJSONArray("weeks") ?: JSONArray()
                    for (j in 0 until wa.length()) weeks.add(wa.optInt(j))
                    add(
                        Entry(
                            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                            kind = o.optString("kind", "ADD"),
                            sourceKey = o.optString("sourceKey"),
                            item = itemFromJson(itemObj),
                            weeks = weeks,
                            createdAt = o.optLong("createdAt")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun save(ctx: Context, semesterId: String, list: List<Entry>) {
        val arr = JSONArray()
        list.forEach { e ->
            val o = JSONObject()
                .put("id", e.id)
                .put("kind", e.kind)
                .put("sourceKey", e.sourceKey)
                .put("item", itemToJson(e.item))
                .put("createdAt", e.createdAt)
            val wa = JSONArray()
            e.weeks.sorted().forEach { wa.put(it) }
            o.put("weeks", wa)
            arr.put(o)
        }
        prefs(ctx).edit().putString(namespace(ctx, semesterId), arr.toString()).apply()
        bump(ctx)
    }

    fun add(ctx: Context, semesterId: String, item: CourseItem, weeks: Set<Int>): CourseItem {
        val id = UUID.randomUUID().toString()
        val fixed = item.copy(localId = id, weeks = weeks)
        val list = entries(ctx, semesterId).toMutableList()
        list.add(Entry(id, "ADD", "", fixed, weeks, System.currentTimeMillis()))
        save(ctx, semesterId, list)
        return fixed
    }

    fun replace(ctx: Context, semesterId: String, source: CourseItem, item: CourseItem, weeks: Set<Int>) {
        val id = UUID.randomUUID().toString()
        val fixed = item.copy(localId = id, weeks = weeks)
        val list = entries(ctx, semesterId).toMutableList()
        // 同一个原课程、同一周只保留最新一次修改，避免叠出两份
        list.removeAll { it.kind == "REPLACE" && it.sourceKey == key(source) && it.weeks.any { w -> weeks.contains(w) } }
        list.add(Entry(id, "REPLACE", key(source), fixed, weeks, System.currentTimeMillis()))
        save(ctx, semesterId, list)
    }

    fun hide(ctx: Context, semesterId: String, source: CourseItem, weeks: Set<Int>) {
        val list = entries(ctx, semesterId).toMutableList()
        list.removeAll { it.kind == "HIDE" && it.sourceKey == key(source) && it.weeks.any { w -> weeks.contains(w) } }
        val item = source.copy(weeks = weeks, localId = "")
        list.add(Entry(UUID.randomUUID().toString(), "HIDE", key(source), item, weeks, System.currentTimeMillis()))
        save(ctx, semesterId, list)
    }

    /** 编辑一个已经存在的本地条目（手动课或调课结果）。 */
    fun updateEntry(ctx: Context, semesterId: String, id: String, item: CourseItem, weeks: Set<Int>) {
        val list = entries(ctx, semesterId).toMutableList()
        val i = list.indexOfFirst { it.id == id }
        if (i < 0) return
        val old = list[i]
        list[i] = old.copy(item = item.copy(localId = id, weeks = weeks), weeks = weeks)
        save(ctx, semesterId, list)
    }

    /** 删除一个本地条目（手动课删除、或撤销一次调课）。 */
    fun removeEntry(ctx: Context, semesterId: String, id: String) {
        val list = entries(ctx, semesterId).toMutableList()
        list.removeAll { it.id == id }
        save(ctx, semesterId, list)
    }

    fun removeAll(ctx: Context, semesterId: String) {
        prefs(ctx).edit().remove(namespace(ctx, semesterId)).apply()
        bump(ctx)
    }

    fun count(ctx: Context, semesterId: String): Int =
        entries(ctx, semesterId).count { it.kind != "HIDE" }

    /** 把本地层合并到某一周的教务课程上。 */
    fun apply(ctx: Context, base: List<CourseItem>, semesterId: String, week: Int): List<CourseItem> {
        val entries = entries(ctx, semesterId).filter { it.weeks.contains(week) }
        if (entries.isEmpty()) return base.sortedWith(compareBy({ it.day }, { it.startTime }))

        val hiddenKeys = entries.filter { it.kind == "HIDE" }.map { it.sourceKey }.toSet()
        val out = ArrayList<CourseItem>()
        for (course in base) {
            val k = key(course)
            if (k in hiddenKeys) continue
            val replacement = entries.lastOrNull { it.kind == "REPLACE" && it.sourceKey == k }
            if (replacement != null) {
                out.add(replacement.item)
            } else {
                out.add(course)
            }
        }
        entries.filter { it.kind == "ADD" }.forEach { out.add(it.item) }
        // REPLACE 只替换原课程；如果原课程本周没有（比如临时调课），也允许显示出来
        entries.filter { it.kind == "REPLACE" }.forEach { e ->
            if (e.sourceKey !in hiddenKeys && out.none { it.localId == e.item.localId }) out.add(e.item)
        }
        return out.distinctBy { "${it.localId}|${it.name}|${it.day}|${it.startTime}|${it.endTime}" }
            .sortedWith(compareBy({ it.day }, { it.startTime }))
    }

    private fun itemToJson(c: CourseItem): JSONObject {
        val a = JSONArray()
        c.weeks.sorted().forEach { a.put(it) }
        return JSONObject()
            .put("name", c.name)
            .put("teacher", c.teacher)
            .put("location", c.location)
            .put("day", c.day)
            .put("block", c.block)
            .put("startTime", c.startTime)
            .put("endTime", c.endTime)
            .put("weeks", a)
            .put("localId", c.localId)
    }

    private fun itemFromJson(o: JSONObject): CourseItem {
        val weeks = HashSet<Int>()
        val a = o.optJSONArray("weeks") ?: JSONArray()
        for (i in 0 until a.length()) weeks.add(a.optInt(i))
        return CourseItem(
            name = o.optString("name"),
            teacher = o.optString("teacher", "—"),
            location = o.optString("location", "—"),
            day = o.optInt("day", 1),
            block = o.optString("block"),
            startTime = o.optString("startTime"),
            endTime = o.optString("endTime"),
            weeks = weeks,
            localId = o.optString("localId")
        )
    }
}
