package com.example.timetable

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * 本地课表备份 / 分享码：
 * - 只导出课表、备注、本地调课、校历/提醒/显示设置
 * - 绝不导出账号、密码、Cookie
 * - 分享码只带课表原始数据与本地调课，不带私人备注
 */
object Backup {
    private const val VERSION = 1
    private val ALL_SECTIONS = listOf(
        "cache", "course_notes", "local_edits",
        "calendar_prefs", "reminder_prefs", "display_prefs", "ui"
    )
    private val SHARE_SECTIONS = listOf("cache", "local_edits")

    fun suggestedName(): String =
        "广生态课表备份-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.CHINA).format(Date()) + ".json"

    fun export(ctx: Context, uri: Uri): Boolean = runCatching {
        val root = snapshot(ctx, share = false)
        ctx.contentResolver.openOutputStream(uri)?.use { it.write(root.toString().toByteArray()) }
            ?: return false
        true
    }.getOrDefault(false)

    /** 返回 null 表示成功，否则是给用户看的错误原因。 */
    fun import(ctx: Context, uri: Uri): String? = runCatching {
        val text = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: return "读不到这个文件"
        restore(ctx, JSONObject(text))
    }.getOrElse { "导入失败：${it.message ?: "文件格式不对"}" }

    fun snapshot(ctx: Context, share: Boolean): JSONObject {
        val root = JSONObject()
            .put("app", "广生态课表")
            .put("version", VERSION)
            .put("exportedAt", System.currentTimeMillis())
        for (name in if (share) SHARE_SECTIONS else ALL_SECTIONS) {
            val prefs = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
            val section = JSONObject()
            prefs.all.forEach { (key, value) ->
                // 周缓存可以丢掉，整学期 raw 会重新解析；避免备份里同一份 JSON 重复几十遍
                if (name == "cache" && key.startsWith("w_")) return@forEach
                if (name == "cache" && key == "cookies") return@forEach
                if (share && name == "cache" && key == "owner") return@forEach
                section.put(key, encode(value))
            }
            root.put(name, section)
        }
        return root
    }

    fun restore(ctx: Context, root: JSONObject): String? = runCatching {
        if (root.optInt("version", 0) <= 0) return "不是广生态课表的备份文件"
        for (name in ALL_SECTIONS) {
            val section = root.optJSONObject(name) ?: continue
            val prefs = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
            val e = prefs.edit()
            e.clear()
            section.keys().forEach { key ->
                val wrapper = section.optJSONObject(key) ?: return@forEach
                when (wrapper.optString("t")) {
                    "s" -> e.putString(key, wrapper.optString("v"))
                    "i" -> e.putInt(key, wrapper.optInt("v"))
                    "l" -> e.putLong(key, wrapper.optLong("v"))
                    "f" -> e.putFloat(key, wrapper.optDouble("v").toFloat())
                    "b" -> e.putBoolean(key, wrapper.optBoolean("v"))
                    "ss" -> {
                        val arr = wrapper.optJSONArray("v") ?: JSONArray()
                        val set = HashSet<String>()
                        for (i in 0 until arr.length()) set.add(arr.optString(i))
                        e.putStringSet(key, set)
                    }
                }
            }
            e.apply()
        }
        val local = ctx.getSharedPreferences("local_edits", Context.MODE_PRIVATE)
        local.edit().putInt("version", local.getInt("version", 0) + 1).apply()
        null
    }.getOrElse { "导入失败：${it.message ?: "文件格式不对"}" }

    /** 生成可粘贴的分享码；只含课表，不含备注和账号。 */
    fun shareCode(ctx: Context): String? = runCatching {
        val raw = snapshot(ctx, share = true).toString()
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(raw.toByteArray(Charsets.UTF_8)) }
        Base64.encodeToString(bos.toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP)
    }.getOrNull()

    fun importCode(ctx: Context, code: String): String? = runCatching {
        val clean = code.trim().replace(Regex("\\s"), "")
        val bytes = Base64.decode(clean, Base64.URL_SAFE or Base64.NO_WRAP)
        val raw = GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes().toString(Charsets.UTF_8) }
        restore(ctx, JSONObject(raw))
    }.getOrElse { "分享码无效或已损坏" }

    private fun encode(value: Any?): JSONObject = when (value) {
        is String -> JSONObject().put("t", "s").put("v", value)
        is Int -> JSONObject().put("t", "i").put("v", value)
        is Long -> JSONObject().put("t", "l").put("v", value)
        is Float -> JSONObject().put("t", "f").put("v", value.toDouble())
        is Boolean -> JSONObject().put("t", "b").put("v", value)
        is Set<*> -> {
            val arr = JSONArray()
            value.forEach { arr.put(it.toString()) }
            JSONObject().put("t", "ss").put("v", arr)
        }
        else -> JSONObject().put("t", "s").put("v", value.toString())
    }
}
