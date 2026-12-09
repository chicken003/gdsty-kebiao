package com.example.timetable

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 强智课表页解析回归测试。
 * 样本按 jsxsd/xskb/xskb_list.do 的真实结构手写：table#kbtable + div.kbcontent + font[title]。
 */
class QzKbParserTest {

    private val sample = """
        <html><body>
        <table id="kbtable" class="Nsb_r_list Nsb_table">
          <tr><th>时间</th><th>星期一</th><th>星期二</th><th>星期三</th><th>星期四</th><th>星期五</th><th>星期六</th><th>星期日</th></tr>
          <tr style="height:120px">
            <th>第一大节&nbsp;<br>(08:30-09:10)<br>(09:20-10:00)</th>
            <td><div class="kbcontent">高等数学<br><font title="老师">张三</font><br><font title="周次">1-16(周)</font><br><font title="节次">[0102节]</font><br><font title="教室">教学楼A201</font><br></div></td>
            <td>&nbsp;</td>
            <td><div class="kbcontent">大学英语<br><font title="老师">李四</font><br><font title="周次">1-16(单)</font><br><font title="节次">[0102节]</font><br><font title="教室">B104</font><br></div></td>
            <td>&nbsp;</td><td>&nbsp;</td><td>&nbsp;</td><td>&nbsp;</td>
          </tr>
          <tr style="height:120px">
            <th>第三大节&nbsp;<br>(12:20-13:00)<br>(13:10-13:50)</th>
            <td>&nbsp;</td><td>&nbsp;</td>
            <td><div class="kbcontent">生态学基础<br><font title="老师">王五</font><br><font title="周次">1-16(周)</font><br><font title="节次">[0506节]</font><br><font title="教室">实训楼302</font><br></div></td>
            <td>&nbsp;</td><td>&nbsp;</td><td>&nbsp;</td><td>&nbsp;</td>
          </tr>
          <tr><td colspan="8">备注：本课表仅供参考</td></tr>
        </table>
        </body></html>
    """.trimIndent()

    @Test
    fun `解析出课程、星期、节次与时间`() {
        val list = QzKbParser.parse(sample, School.fallbackPeriods, week = 3)

        assertEquals(3, list.size)

        val math = list.first { it.name == "高等数学" }
        assertEquals(1, math.day)
        assertEquals("张三", math.teacher)
        assertEquals("教学楼A201", math.location)
        assertEquals("第1-2节", math.block)
        assertEquals("08:30", math.startTime)
        assertEquals("10:00", math.endTime)

        val eco = list.first { it.name == "生态学基础" }
        assertEquals(3, eco.day)
        assertEquals("第5-6节", eco.block)
        assertEquals("12:20", eco.startTime)
        assertEquals("13:50", eco.endTime)
    }

    @Test
    fun `单周课程只在奇数周出现`() {
        val odd = QzKbParser.parse(sample, School.fallbackPeriods, week = 5)
        assertTrue(odd.any { it.name == "大学英语" })

        val even = QzKbParser.parse(sample, School.fallbackPeriods, week = 6)
        assertTrue(even.none { it.name == "大学英语" })
    }

    @Test
    fun `超出周次的课程会被过滤`() {
        val late = QzKbParser.parse(sample, School.fallbackPeriods, week = 20)
        assertTrue(late.isEmpty())
    }

    @Test
    fun `节次与周次文本的容错解析`() {
        assertEquals(1 to 2, QzKbParser.parsePeriodSpan("[0102节]"))
        assertEquals(7 to 8, QzKbParser.parsePeriodSpan("第7-8节"))
        assertEquals(1 to 16, QzKbParser.parsePeriodSpan("1-16周")?.let { it.first to it.second })
        assertEquals(setOf(1, 3, 5, 7, 9), QzKbParser.parseWeeks("1,3,5-9周(单)"))
        assertEquals(setOf(1, 2, 3, 4), QzKbParser.parseWeeks("1-4(周)"))
    }
}
