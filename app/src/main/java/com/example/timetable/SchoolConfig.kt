package com.example.timetable

/**
 * 学校专属配置：广东生态工程职业学院（强智科技教务 jsxsd）
 *
 * 与肇医那套正方教务不同，广生态这套系统：
 *  - 没有 VPN 网关，公网可直接访问 https://jw.gdsty.edu.cn
 *  - 没有统一身份认证（CAS），用学号 + 密码直接登录教务
 *  - 登录入口是强智的 /jsxsd/，账号密码用 Base64 拼成 encoded 提交
 *  - 课表页是 /jsxsd/xskb/xskb_list.do，返回的是一张 HTML 课表（table#kbtable）
 */
object School {

    // ---------- 基本信息 ----------

    /** 学校全名，显示在登录页副标题 */
    const val displayName = "广东生态工程职业学院"

    /** 应用名，同时改 strings.xml 的 app_name 保持一致 */
    const val appName = "广生态课表"

    // ---------- 域名 ----------

    /** 无网关，留空 */
    const val gatewayHost = ""

    /** 无统一身份认证，留空 */
    const val ssoHost = ""

    /** 教务系统（强智 jsxsd） */
    const val eduHost = "https://jw.gdsty.edu.cn"

    // ---------- 入口与认证 ----------

    /** "none"：无需网关，直接访问教务系统 */
    const val gatewayType = "none"

    /** 无 CAS，留空 */
    const val casService = ""

    /** 登录页，用于探活与建立会话 Cookie */
    const val directProbePath = "/jsxsd/"

    /** 强智接口都挂在 /jsxsd 下，apiBase 只做文档说明，实际路径写在 Endpoints */
    const val apiBase = "/jsxsd"

    // ---------- 校历 ----------

    /**
     * 已核实的「教学第 1 周周一」。
     *
     * 广生态的校历把开学报到那一周算作第 1 周：
     * 2026—2027 学年第一学期第 3 周周日是 2026-09-20，
     * 因此第 1 周周一 = 2026-08-31（学生 9 月 7 日才开始上正课，即第 2 周）。
     * 未登记的学期会按学期编号自动推算，用户也可以点周标题手动改。
     */
    val verifiedStartMonday = mapOf(
        "2026-2027-1" to "2026-08-31"
    )

    /**
     * 校历上的作息时间（官方 2026—2027 学年校历「作息时间表」）。
     * 课表页面能解析到时间时会以页面为准，解析不到就用这份兜底。
     */
    val fallbackPeriods = listOf(
        Period(1, "08:30", "09:10"),
        Period(2, "09:20", "10:00"),
        Period(3, "10:20", "11:00"),
        Period(4, "11:10", "11:50"),
        Period(5, "12:20", "13:00"),
        Period(6, "13:10", "13:50"),
        Period(7, "14:10", "14:50"),
        Period(8, "15:00", "15:40"),
        Period(9, "16:00", "16:40"),
        Period(10, "16:50", "17:30"),
        Period(11, "18:30", "19:10"),
        Period(12, "19:20", "20:00"),
        Period(13, "20:10", "20:50"),
        Period(14, "21:00", "21:40")
    )
}
