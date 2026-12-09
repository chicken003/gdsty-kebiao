package com.example.timetable

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CalendarPrefsTest {
    @Test
    fun parsePeriods_acceptsNormalLines() {
        val list = CalendarPrefs.parsePeriods(
            """
            1 08:20 09:05
            2 09:15-10:00
            3 10:20 11:05
            4 11:15 12:00
            5 14:00 14:45
            """.trimIndent()
        )
        assertNotNull(list)
        assertEquals(5, list!!.size)
        assertEquals("08:20", list[0].start)
        assertEquals("10:00", list[1].end)
    }

    @Test
    fun parsePeriods_rejectsBadOrShortInput() {
        assertNull(CalendarPrefs.parsePeriods("1 08:20 09:05"))
        assertNull(CalendarPrefs.parsePeriods("1 08:20 09:05\n2 09:15 10:00\n3 10:20 11:00\n4 11:10 12:00\n4 14:00 14:45"))
        assertNull(CalendarPrefs.parsePeriods("1 08:20 09:05\n2 09:15 10:00\n3 10:20 11:00\n4 11:10 10:00"))
    }

    @Test
    fun localEditKey_doesNotDependOnPeriodTimes() {
        val a = CourseItem("护理学基础", "王老师", "1-101", 1, "第1-2节", "08:20", "09:05", setOf(1, 2))
        val b = a.copy(startTime = "08:30", endTime = "09:15")
        assertEquals(LocalEdits.key(a), LocalEdits.key(b))
    }

    @Test
    fun mondayOf_normalizesAnyDay() {
        assertEquals("2026-09-07", CalendarPrefs.mondayOf("2026-09-07"))
        assertEquals("2026-09-07", CalendarPrefs.mondayOf("2026-09-13"))
    }

    @Test
    fun verifiedStart_usesOfficialCalendarWeekOne() {
        // 广生态 2026-2027 第一学期：第 3 周周日是 9-20，反推第 1 周周一 = 8-31
        val meta = Meta(
            semesterId = "2026-2027-1",
            semesterName = "2026-2027学年第一学期",
            nowWeek = 14,
            maxWeek = 21,
            jcmsId = "",
            startMonday = "2026-09-14"
        )
        assertEquals("2026-08-31", CalendarPrefs.applyVerifiedStart(meta).startMonday)
        // 未登记的学期不受影响
        val other = meta.copy(semesterId = "2026-2027-2")
        assertEquals("2026-09-14", CalendarPrefs.applyVerifiedStart(other).startMonday)
    }
}
