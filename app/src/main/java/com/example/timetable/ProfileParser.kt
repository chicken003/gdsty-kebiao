package com.example.timetable

import org.json.JSONObject

/**
 * 强智 / 通用个人信息解析。
 *
 * 页面不是 input 表单，而是 Bootstrap 的「label + form-control-static」：
 *   <label>班级</label>
 *   <p class="form-control-static">2025护理1班</p>
 * 老版本也有两列表格，所以两种都兼容。
 */
object ProfileParser {

    private val labelRe = Regex(
        "<label[^>]*>(.*?)</label>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val staticRe = Regex(
        "<(?:p|span|div)[^>]*class=\"[^\"]*form-control-static[^\"]*\"[^>]*>(.*?)</(?:p|span|div)>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val inputRe = Regex("<input[^>]*>", RegexOption.IGNORE_CASE)
    private val rowRe = Regex(
        "<tr[^>]*>(.*?)</tr>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val cellRe = Regex(
        "<t[hd][^>]*>(.*?)</t[hd]>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    fun parse(raw: String, fallbackId: String): Profile {
        if (raw.trimStart().startsWith("{")) {
            val o = JSONObject(raw).optJSONObject("xsxx") ?: JSONObject(raw)
            return Profile(
                name = pick(o, "XM", "xm", "Xm").ifEmpty { "同学" },
                studentId = pick(o, "XH", "xh", "Xh").ifEmpty { fallbackId },
                className = pick(o, "BJMC", "bjmc", "bjMc", "bj").ifEmpty { "—" },
                major = pick(o, "ZYMC", "zymc", "zyMc", "zy").ifEmpty { "—" },
                academy = pick(o, "YXMC", "yxmc", "yxMc", "yx").ifEmpty { "—" },
                grade = normalizeGrade(pick(o, "NJ", "nj", "Nj"))
            )
        }

        val fields = htmlFields(raw)

        fun field(vararg labels: String): String {
            for (label in labels) {
                val direct = fields[label]
                if (!direct.isNullOrBlank()) return direct
            }
            return ""
        }

        return Profile(
            name = field("姓名", "学生姓名").ifEmpty {
                htmlField(raw, listOf("xm", "XM")).ifEmpty { "同学" }
            },
            studentId = field("学号", "考生号").ifEmpty {
                htmlField(raw, listOf("xh", "XH")).ifEmpty { fallbackId }
            },
            className = field("班级", "班级名称", "行政班", "行政班级", "所在班级").ifEmpty {
                htmlField(raw, listOf("bjmc", "BJMC")).ifEmpty { "—" }
            },
            major = field("专业", "专业名称", "所学专业").ifEmpty {
                htmlField(raw, listOf("zymc", "ZYMC")).ifEmpty { "—" }
            },
            academy = field("学院", "院系", "学院名称", "所在学院", "系部", "系（部）").ifEmpty {
                htmlField(raw, listOf("yxmc", "YXMC")).ifEmpty { "—" }
            },
            grade = normalizeGrade(
                field("年级", "所在年级").ifEmpty {
                    htmlField(raw, listOf("nj", "NJ"))
                }
            )
        )
    }

    fun htmlFields(html: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val labels = labelRe.findAll(html).toList()
        val statics = staticRe.findAll(html).toList()

        for ((i, label) in labels.withIndex()) {
            val key = clean(label.groupValues[1])
            if (key.isEmpty()) continue
            val start = label.range.last + 1
            val end = labels.getOrNull(i + 1)?.range?.first ?: html.length
            if (start >= end) continue
            val segment = html.substring(start, end)

            val static = statics.firstOrNull { it.range.first in start until end }
            val value = when {
                static != null -> clean(static.groupValues[1])
                else -> {
                    val attr = Regex("value\\s*=\\s*([\"'])(.*?)\\1", RegexOption.IGNORE_CASE)
                    val v = inputRe.findAll(segment)
                        .mapNotNull { attr.find(it.value)?.groupValues?.get(2) }
                        .firstOrNull { it.isNotBlank() }
                        .orEmpty()
                    clean(v)
                }
            }
            if (value.isNotEmpty()) out[key] = value
        }

        // 老式表格：<tr><td>班级</td><td>2025护理1班</td></tr>
        for (row in rowRe.findAll(html)) {
            val cells = cellRe.findAll(row.groupValues[1]).toList()
            var i = 0
            while (i + 1 < cells.size) {
                val key = clean(cells[i].groupValues[1])
                val value = clean(cells[i + 1].groupValues[1])
                if (key.isNotEmpty() && value.isNotEmpty()) out.putIfAbsent(key, value)
                i += 2
            }
        }

        return out
    }

    /** 2025 / 2025级 / 2025 级 → 都统一成 2025 */
    fun normalizeGrade(v: String): String {
        var s = v.trim()
        s = s.removeSuffix("级").trim()
        s = s.removeSuffix("年级").trim()
        return s.ifEmpty { "—" }
    }

    private fun pick(o: JSONObject, vararg keys: String): String {
        keys.forEach {
            val v = o.optString(it).trim()
            if (v.isNotEmpty()) return v
        }
        return ""
    }

    private fun htmlField(html: String, ids: List<String>): String {
        for (id in ids) {
            val tagRe = Regex(
                "<input[^>]*\\bid\\s*=\\s*([\"'])$id\\1[^>]*>",
                RegexOption.IGNORE_CASE
            )
            val tag = tagRe.find(html)?.value ?: continue
            val v = Regex("value\\s*=\\s*([\"'])(.*?)\\1", RegexOption.IGNORE_CASE)
                .find(tag)?.groupValues?.get(2)
            if (!v.isNullOrBlank()) return v.trim()
        }
        return ""
    }

    private fun clean(s: String): String {
        var t = s.replace(Regex("<[^>]+>"), " ")
        t = t.replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("\u00A0", " ")
        t = t.replace(Regex("\\s+"), " ").trim()
        // 去掉 label 末尾的必填星号、冒号，可能还夹着空格
        t = t.replace(Regex("\\s*(?:[：:*]\\s*)+$"), "").trim()
        return t
    }
}
