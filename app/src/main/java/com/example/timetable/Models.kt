package com.example.timetable

/** 一门课（一个时间块） */
data class CourseItem(
    val name: String,
    val teacher: String,
    val location: String,
    val day: Int,            // 1..7 周一..周日
    val block: String,       // 第三四节
    val startTime: String,   // 10:20
    val endTime: String,     // 11:50
    val weeks: Set<Int>,     // 上课周次
    val localId: String = "" // 本地手动课程的 id；教务课程为空
)

/** 某一周的课表 */
data class TimetableData(
    val week: Int,
    val semester: String,
    val dates: List<String>, // 7 个 yyyy-MM-dd，就是这一周
    val items: List<CourseItem>
)

/** 学期/周次等元信息 */
data class Meta(
    val semesterId: String,      // 2026-2027-1
    val semesterName: String,    // 2026-2027学年第一学期
    val nowWeek: Int,
    val maxWeek: Int,
    val jcmsId: String,          // 节次模式 id（强智用不到，留空）
    val startMonday: String = "" // 第 1 周周一的日期，用来推算每周 7 天
)

class SessionExpiredException(msg: String = "登录已失效") : Exception(msg)
class LoginFailedException(msg: String) : Exception(msg)

/** 登录页要求图形验证码，需要先取图给用户输入 */
class CaptchaRequiredException(msg: String = "需要输入验证码") : Exception(msg)

/** 验证码错了（或过期），换一张重试即可 */
class CaptchaInvalidException(msg: String = "验证码不正确") : Exception(msg)

/** 个人信息（来自强智 /jsxsd/framework/xsMain.jsp 等页面） */
data class Profile(
    val name: String,
    val studentId: String,
    val className: String,
    val major: String,
    val academy: String,
    val grade: String
)

/** 一条“某天某一节课”的具体日程，用于写入系统日历 */
data class Occurrence(
    val date: String,
    val week: Int,
    val course: CourseItem,
    val startMillis: Long,
    val endMillis: Long
)
