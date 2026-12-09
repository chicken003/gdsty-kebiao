package com.example.timetable

import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileParserTest {

    @Test
    fun parsesBootstrapLabelAndStaticValue() {
        val html = """
            <div class="form-group">
              <label class="control-label col-sm-2">姓名</label>
              <div class="col-sm-4"><p class="form-control-static">张三</p></div>
            </div>
            <div class="form-group">
              <label class="control-label col-sm-2">学号</label>
              <div class="col-sm-4"><p class="form-control-static">202500000001</p></div>
            </div>
            <div class="form-group">
              <label class="control-label col-sm-2">班级</label>
              <div class="col-sm-4"><p class="form-control-static">2025护理1班</p></div>
            </div>
            <div class="form-group">
              <label class="control-label col-sm-2">专业</label>
              <div class="col-sm-4"><p class="form-control-static">护理学</p></div>
            </div>
            <div class="form-group">
              <label class="control-label col-sm-2">学院</label>
              <div class="col-sm-4"><p class="form-control-static">护理学院</p></div>
            </div>
            <div class="form-group">
              <label class="control-label col-sm-2">年级</label>
              <div class="col-sm-4"><p class="form-control-static">2025级</p></div>
            </div>
        """.trimIndent()

        val p = ProfileParser.parse(html, "fallback-id")
        assertEquals("张三", p.name)
        assertEquals("202500000001", p.studentId)
        assertEquals("2025护理1班", p.className)
        assertEquals("护理学", p.major)
        assertEquals("护理学院", p.academy)
        assertEquals("2025", p.grade)
    }

    @Test
    fun parsesOldTableLayout() {
        val html = """
            <table><tr><td>姓名</td><td>李四</td></tr>
            <tr><td>班级</td><td>2025护理7班</td></tr>
            <tr><td>年级</td><td>2025</td></tr></table>
        """.trimIndent()

        val p = ProfileParser.parse(html, "fallback-id")
        assertEquals("李四", p.name)
        assertEquals("2025护理7班", p.className)
        assertEquals("2025", p.grade)
    }

    @Test
    fun stripsRequiredMarkerAndColonFromLabel() {
        val html = """
            <label>班级<span class="required">*</span>：</label>
            <p class="form-control-static">2025护理1班</p>
        """.trimIndent()

        val p = ProfileParser.parse(html, "fallback-id")
        assertEquals("2025护理1班", p.className)
    }
}
