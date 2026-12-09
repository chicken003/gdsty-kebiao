package com.example.timetable

import java.util.Locale

/**
 * 强智课表页（/jsxsd/xskb/xskb_list.do）的解析器。
 *
 * 页面是一张 table#kbtable：
 *  - 每一行是一个「大节」，行首那格写「第一大节 / 第1,2节」和时间
 *  - 每一列是星期一到星期日
 *  - 格子里的 div.kbcontent 是一门课，用 <font title="老师/周次/节次/教室"> 分段
 *
 * 解析只依赖页面结构，不依赖登录，所以可以单独跑单元测试。
 */
object QzKbParser {

    private data class CellCourse(
        val name: String,
        val teacher: String,
        val location: String,
        val from: Int,
        val to: Int,
        val weeks: Set<Int>
    )

    fun parse(html: String, periods: List<Period>, week: Int): List<CourseItem> {
        val periodCount = periods.size.coerceAtLeast(1)
        val out = ArrayList<CourseItem>()

        for (row in Regex("<tr[^>]*>([\\s\\S]*?)</tr>", RegexOption.IGNORE_CASE).findAll(extractTable(html))) {
            val rowHtml = row.groupValues[1]
            val rowPeriods = rowPeriodRange(rowHtml)
            var col = 0
            var cursor = 0
            var labelCols = 0
            var cellsInRow = 0

            while (true) {
                val open = Regex("<(td|th)\\b[^>]*>", RegexOption.IGNORE_CASE).find(rowHtml, cursor) ?: break
                val tagName = open.groupValues[1].lowercase(Locale.ROOT)
                val closeTag = "</$tagName>"
                val start = open.range.last + 1
                val end = rowHtml.indexOf(closeTag, start, ignoreCase = true)
                if (end < 0) break

                val tag = open.value
                val cell = rowHtml.substring(start, end)
                val colspan = Regex("colspan\\s*=\\s*\"?\\s*(\\d+)", RegexOption.IGNORE_CASE)
                    .find(tag)?.groupValues?.get(1)?.toIntOrNull()?.coerceAtLeast(1) ?: 1

                val hasCourse = cell.contains("kbcontent", ignoreCase = true)
                if (cellsInRow == 0 && !hasCourse) labelCols = colspan

                if (hasCourse) {
                    for (cc in parseCellCourses(cell, rowPeriods)) {
                        val day = if (labelCols > 0) col else col + 1
                        if (day !in 1..7) continue
                        if (cc.from !in 1..periodCount || cc.to !in 1..periodCount) continue
                        if (cc.weeks.isNotEmpty() && week !in cc.weeks) continue
                        out.add(
                            CourseItem(
                                name = cc.name,
                                teacher = cc.teacher,
                                location = cc.location,
                                day = day,
                                block = TimetableSpec.labelFor(cc.from, cc.to),
                                startTime = periods[cc.from - 1].start,
                                endTime = periods[cc.to - 1].end,
                                weeks = cc.weeks
                            )
                        )
                    }
                }

                col += colspan
                cellsInRow++
                cursor = end + closeTag.length
            }
        }
        return out
    }

    private fun extractTable(html: String): String {
        val byId = Regex("<table[^>]*id=\"kbtable\"", RegexOption.IGNORE_CASE).find(html)?.range?.first
        val byClass = Regex("<table[^>]*class=\"[^\"]*Nsb_r_list", RegexOption.IGNORE_CASE).find(html)?.range?.first
        val from = byId ?: byClass ?: return html
        val end = html.indexOf("</table>", from, ignoreCase = true)
        return if (end > 0) html.substring(from, end) else html.substring(from)
    }

    /** 行首那一列会写「第一大节 / 第1,2节」，用来兜底推断节次 */
    private fun rowPeriodRange(rowHtml: String): Pair<Int, Int>? {
        val label = cleanHtml(rowHtml.substringBefore("</t"))
        if (!label.contains("节")) return null
        val nums = Regex("(\\d{1,2})\\s*(?:[、,，]\\s*(\\d{1,2}))?\\s*节")
            .find(label) ?: return null
        val a = nums.groupValues[1].toIntOrNull() ?: return null
        val b = nums.groupValues[2].toIntOrNull() ?: a
        return a to b
    }

    private fun parseCellCourses(cell: String, rowPeriods: Pair<Int, Int>?): List<CellCourse> {
        val out = ArrayList<CellCourse>()
        for (block in extractDivsByClass(cell, "kbcontent")) {
            val titles = HashMap<String, String>()
            var firstNameEnd = block.length
            val tagged = Regex(
                "<(font|span|p|b)[^>]*title=\"([^\"]+)\"[^>]*>([\\s\\S]*?)</\\1>",
                RegexOption.IGNORE_CASE
            ).findAll(block).toList()
            for (m in tagged) {
                titles[m.groupValues[2]] = cleanHtml(m.groupValues[3])
                if (m.range.first < firstNameEnd) firstNameEnd = m.range.first
            }

            val name = cleanHtml(block.substring(0, firstNameEnd))
                .lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
                ?: continue
            if (name.isEmpty()) continue
            // 强智的格子里还有 kbcontent1 这类空壳 div，没有课程字段的一律跳过
            if (titles.isEmpty()) continue

            val teacher = pickTitle(titles, "老师", "教师", "任课教师")
            val location = pickTitle(titles, "教室", "地点", "上课地点")
            val weekText = pickTitle(titles, "周次", "周次(节次)", "上课周次")
            val periodText = pickTitle(titles, "节次", "节/周", "周次(节次)", "上课节次")

            val span = parsePeriodSpan(periodText) ?: rowPeriods ?: (1 to 1)
            val weeks = parseWeeks(weekText)

            out.add(
                CellCourse(
                    name = name,
                    teacher = teacher.ifBlank { "—" },
                    location = location.ifBlank { "—" },
                    from = span.first,
                    to = span.second,
                    weeks = weeks
                )
            )
        }
        return out
    }

    private fun pickTitle(map: Map<String, String>, vararg keys: String): String {
        for (k in keys) {
            map[k]?.takeIf { it.isNotBlank() }?.let { return it }
        }
        for ((k, v) in map) {
            if (keys.any { k.contains(it) } && v.isNotBlank()) return v
        }
        return ""
    }

    /** "[0102节]" / "[01-02节]" / "第1-2节" / "1,2节" → 节次区间 */
    fun parsePeriodSpan(text: String): Pair<Int, Int>? {
        if (text.isBlank()) return null
        // 强智常见的连写编码：0102 表示第 1、2 节
        Regex("\\d{4,}").find(text)?.value?.let { digits ->
            val pairs = digits.chunked(2).mapNotNull { it.toIntOrNull() }
            if (pairs.size >= 2) return pairs.first() to pairs.last()
        }
        val nums = Regex("\\d{1,2}").findAll(text).mapNotNull { it.value.toIntOrNull() }.toList()
        return when {
            nums.size >= 2 -> nums.first() to nums.last()
            nums.size == 1 -> nums[0] to nums[0]
            else -> null
        }
    }

    /** "1-16周" / "1-16(周)" / "1-16周(单)" / "1,3,5-9周" / "1-8周,10-16周" / "1~16周" */
    fun parseWeeks(zcd: String): Set<Int> {
        val out = HashSet<Int>()
        if (zcd.isBlank()) return out
        val single = zcd.contains("单")
        val double = zcd.contains("双")
        Regex("(\\d{1,2})\\s*(?:[-~～—－至]\\s*(\\d{1,2}))?").findAll(zcd).forEach { m ->
            val a = m.groupValues[1].toIntOrNull() ?: return@forEach
            val b = m.groupValues[2].toIntOrNull() ?: a
            for (w in a..b) {
                if (single && w % 2 == 0) continue
                if (double && w % 2 == 1) continue
                out.add(w)
            }
        }
        return out
    }

    /** 用 div 深度扫描取出所有 class 含关键字的 div 内容，避免非贪婪正则被嵌套 div 截断 */
    private fun extractDivsByClass(html: String, classKeyword: String): List<String> {
        val out = ArrayList<String>()
        var cursor = 0
        val openRe = Regex("<div\\b[^>]*>", RegexOption.IGNORE_CASE)
        while (true) {
            val open = openRe.find(html, cursor) ?: break
            val target = open.value.contains(classKeyword, ignoreCase = true)
            val bodyStart = open.range.last + 1
            var depth = 1
            var scan = bodyStart
            var bodyEnd = -1
            while (depth > 0) {
                val nextOpen = html.indexOf("<div", scan, ignoreCase = true)
                val nextClose = html.indexOf("</div>", scan, ignoreCase = true)
                if (nextClose < 0) break
                if (nextOpen in 0 until nextClose) {
                    depth++
                    scan = nextOpen + 4
                } else {
                    depth--
                    if (depth == 0) bodyEnd = nextClose
                    scan = nextClose + 6
                }
            }
            if (target && bodyEnd > bodyStart) out.add(html.substring(bodyStart, bodyEnd))
            cursor = if (bodyEnd > 0) bodyEnd + 6 else bodyStart
        }
        return out
    }

    fun cleanHtml(s: String): String {
        var t = s.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        t = t.replace(Regex("<[^>]+>"), " ")
        t = t.replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
        t = t.replace("\u00A0", " ")
        t = t.replace(Regex("[ \\t\\r]+"), " ").trim()
        t = t.trimEnd('：', ':', '*').trim()
        return t
    }
}
