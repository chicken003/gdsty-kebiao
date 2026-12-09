package com.example.timetable

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 强智科技教务（广东生态工程职业学院 jw.gdsty.edu.cn/jsxsd）接口。
 *
 * 登录链路：
 *   GET  /jsxsd/                            拿 JSESSIONID，判断是否要验证码
 *   GET  /jsxsd/verifycode.servlet?t=...    验证码图片（同一个会话）
 *   POST /jsxsd/xk/LoginToXk                userAccount + RANDOMCODE + encoded
 *                                           其中 encoded = base64(学号) + "%%%" + base64(密码)
 *
 * 数据接口：
 *   GET  /jsxsd/xskb/xskb_list.do           个人课表（HTML 课表，table#kbtable）
 *   GET  /jsxsd/framework/xsMain.jsp        首页，用来抠姓名 / 学号
 */
object Endpoints {
    val EDU: String get() = School.eduHost

    const val LOGIN_PAGE = "/jsxsd/"
    const val LOGIN_POST = "/jsxsd/xk/LoginToXk"
    const val CAPTCHA = "/jsxsd/verifycode.servlet"
    const val HOME = "/jsxsd/framework/xsMain.jsp"
    const val TIMETABLE = "/jsxsd/xskb/xskb_list.do"
    const val TIMETABLE_ENTRY = "/jsxsd/xskb/xskb_list.do?Ves632DSdyV=NEW_XSD_PYGL"
}

class TimetableApi(private val ctx: Context) {

    private val prefs = ctx.getSharedPreferences("cookies", Context.MODE_PRIVATE)
    private val jar = PersistCookieJar(prefs)

    private val UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/122.0.0.0 Mobile Safari/537.36"

    private val client = OkHttpClient.Builder()
        .cookieJar(jar)
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            chain.proceed(
                chain.request().newBuilder()
                    .header("User-Agent", UA)
                    .header("Accept-Language", "zh-CN,zh;q=0.9")
                    .build()
            )
        }
        .build()

    var token: String
        get() = prefs.getString("token", "") ?: ""
        private set(v) { prefs.edit().putString("token", v).apply() }

    private var periodsLoaded = false

    fun hasSession(): Boolean = token.isNotEmpty()

    fun reset() {
        jar.clear()
        token = ""
        periodsLoaded = false
    }

    // ---------------- 基础请求 ----------------

    private fun exec(req: Request): String =
        client.newCall(req).execute().use { resp -> resp.body?.string() ?: "" }

    private fun get(url: String, headers: Map<String, String> = emptyMap()): String {
        val b = Request.Builder().url(url).get()
        headers.forEach { (k, v) -> b.header(k, v) }
        return exec(b.build())
    }

    private fun post(url: String, body: RequestBody, headers: Map<String, String> = emptyMap()): String {
        val b = Request.Builder().url(url).post(body)
        headers.forEach { (k, v) -> b.header(k, v) }
        return exec(b.build())
    }

    private fun postForm(url: String, params: List<Pair<String, String>>, headers: Map<String, String> = emptyMap()): String {
        val form = FormBody.Builder()
        params.forEach { (k, v) -> form.add(k, v) }
        return post(url, form.build(), headers)
    }

    /** 被踢回登录页（会话过期或压根没登录） */
    private fun isLoginPage(body: String): Boolean =
        body.contains("id=\"userAccount\"") ||
                (body.contains("name=\"encoded\"") && body.contains("RANDOMCODE"))

    /** 拿到的是不是课表页（强智课表是 table#kbtable + div.kbcontent） */
    private fun looksLikeTimetable(body: String): Boolean =
        body.contains("kbtable") || body.contains("kbcontent") || body.contains("个人课表")

    // ---------------- 登录 ----------------

    /**
     * 登录。
     *
     * @param yzm 图形验证码（广生态登录页强制要求，必须先调 captchaBitmap 取图）
     * @param clearSession true 表示丢弃旧 Cookie 重新开始；带验证码重试时要传 false，
     *                     否则会把验证码所在的会话一起清掉，验证码立刻失效。
     */
    suspend fun login(
        vpnUser: String,
        vpnPass: String,
        user: String,
        pass: String,
        yzm: String = "",
        clearSession: Boolean = true,
        onStep: (String) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        if (clearSession) reset() else token = ""
        if (user.isBlank() || pass.isBlank()) throw LoginFailedException("请填写学号和密码")

        onStep("正在打开教务系统…")
        val page = if (clearSession || prefs.getString("login_page_ready", "") != "1") {
            get(Endpoints.EDU + Endpoints.LOGIN_PAGE)
        } else {
            // 验证码是上一轮先取好的，这里不再碰登录页，避免会话被刷新
            ""
        }
        if (clearSession && page.isBlank()) throw LoginFailedException("教务系统无响应，稍后再试")
        val needCaptcha = page.isEmpty() || page.contains("RANDOMCODE")
        if (yzm.isBlank() && needCaptcha) throw CaptchaRequiredException()

        onStep("正在加密账号密码…")
        val encoded = encodeInp(user) + "%%%" + encodeInp(pass)

        onStep("正在登录…")
        val resp = postForm(
            Endpoints.EDU + Endpoints.LOGIN_POST,
            listOf(
                "userAccount" to user,
                "userPassword" to "",
                "RANDOMCODE" to yzm,
                "encoded" to encoded,
                "pwdstr1" to "",
                "pwdstr2" to ""
            ),
            mapOf(
                "Referer" to (Endpoints.EDU + Endpoints.LOGIN_PAGE),
                "Origin" to Endpoints.EDU
            )
        )

        // 失败时强智会把提示塞在 #showMsg 里，例如「验证码错误!!」「用户名或密码错误」
        // 注意：失败页本身就是登录页，正文里到处都有「请输入验证码」，不能用 contains("验证码") 判断
        val tip = extractTip(resp)
        when {
            tip.contains("验证码") || resp.contains("验证码错误") || resp.contains("验证码不正确") ->
                throw CaptchaInvalidException(tip.ifBlank { "验证码不正确" })

            tip.contains("密码") || tip.contains("用户") || tip.contains("账号") ->
                throw LoginFailedException(tip.ifBlank { "学号或密码不正确" })

            resp.contains("密码错误") || resp.contains("密码不正确") ||
                    resp.contains("用户名或密码") || resp.contains("账号或密码") ||
                    resp.contains("用户不存在") || resp.contains("用户名不存在") ->
                throw LoginFailedException(tip.ifBlank { "学号或密码不正确" })

            tip.contains("锁定") || resp.contains("锁定") || resp.contains("次数过多") ->
                throw LoginFailedException(tip.ifBlank { "登录失败次数过多，账号可能被锁定" })
        }

        onStep("正在校验会话…")
        val probe = get(Endpoints.EDU + Endpoints.TIMETABLE_ENTRY)
        if (probe.isBlank() || !looksLikeTimetable(probe)) {
            throw LoginFailedException(
                tip.ifBlank { "登录没通过：课表页没打开，请先用浏览器确认账号能正常登录" }
            )
        }

        prefs.edit().putString("yhm", user).putString("login_page_ready", "").apply()
        token = "ok"
        onStep("登录成功")
    }

    /** 取验证码图片。必须和随后的登录 POST 用同一个会话，所以这里不清 Cookie。 */
    suspend fun captchaBitmap(): Bitmap? = withContext(Dispatchers.IO) {
        try {
            get(Endpoints.EDU + Endpoints.LOGIN_PAGE)
            prefs.edit().putString("login_page_ready", "1").apply()
            val req = Request.Builder()
                .url(Endpoints.EDU + Endpoints.CAPTCHA + "?t=" + System.currentTimeMillis())
                .header("Referer", Endpoints.EDU + Endpoints.LOGIN_PAGE)
                .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                .build()
            val bytes = client.newCall(req).execute().use { r ->
                if (r.isSuccessful) r.body?.bytes() else null
            } ?: return@withContext null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        }
    }

    /** 强智错误页把提示塞在 #showMsg 里（个别部署用 alert），抠出来给用户看原文 */
    private fun extractTip(html: String): String {
        val patterns = listOf(
            // 优先 #showMsg：失败页本身是登录页，alert 里还有「用户名不能为空」这类前端校验文案
            Regex("id=\"showMsg\"[^>]*>([\\s\\S]{0,120}?)</", RegexOption.IGNORE_CASE),
            Regex("<font[^>]*color=\"red\"[^>]*>([\\s\\S]{0,120}?)</font>", RegexOption.IGNORE_CASE),
            Regex("alert\\(\\s*\"([^\"]{2,80})\"\\s*\\)"),
            Regex("alert\\(\\s*'([^']{2,80})'\\s*\\)")
        )
        for (p in patterns) {
            val raw = p.find(html)?.groupValues?.get(1) ?: continue
            val text = QzKbParser.cleanHtml(raw)
            if (text.isNotEmpty() && text.none { it == '<' || it == '{' }) return text
        }
        return ""
    }

    /**
     * 强智的 encodeInp：标准 Base64（前端 conwork.js 里就是这么算的）。
     * 中文密码按 UTF-8 编码，结果和浏览器一致。
     */
    private fun encodeInp(s: String): String =
        Base64.encodeToString(s.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    // ---------------- 元信息（学期 / 周次 / 作息） ----------------

    suspend fun fetchMeta(): Meta = withContext(Dispatchers.IO) {
        val page = get(Endpoints.EDU + Endpoints.TIMETABLE_ENTRY)
        if (page.isBlank() || isLoginPage(page)) throw SessionExpiredException()

        val sem = parseSemester(page)
            ?: throw LoginFailedException("没读到学期信息（学校可能改版了），请截图反馈")

        val startMonday = School.verifiedStartMonday[sem.id] ?: guessStartMonday(sem.id)
        val maxWeek = parseMaxWeek(page) ?: 20
        val nowWeek = (daysBetween(startMonday, today()) / 7 + 1).coerceIn(1, maxWeek)

        applyPeriodsFromPage(page)

        val meta = CalendarPrefs.applyVerifiedStart(
            Meta(
                semesterId = sem.id,
                semesterName = sem.name,
                nowWeek = nowWeek,
                maxWeek = maxWeek,
                jcmsId = "",
                startMonday = startMonday
            )
        )

        Cache.putMeta(
            ctx,
            JSONObject()
                .put("semesterId", meta.semesterId)
                .put("semesterName", meta.semesterName)
                .put("nowWeek", meta.nowWeek)
                .put("maxWeek", meta.maxWeek)
                .put("jcmsId", meta.jcmsId)
                .put("startMonday", meta.startMonday)
                .toString()
        )
        CalendarPrefs.apply(ctx, meta)
        meta
    }

    fun cachedMeta(): Meta? {
        restorePeriods()
        val raw = Cache.getMeta(ctx) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            val meta = Meta(
                semesterId = o.optString("semesterId"),
                semesterName = o.optString("semesterName"),
                nowWeek = o.optInt("nowWeek", 1),
                maxWeek = o.optInt("maxWeek", 20),
                jcmsId = o.optString("jcmsId"),
                startMonday = o.optString("startMonday")
            )
            CalendarPrefs.apply(ctx, CalendarPrefs.applyVerifiedStart(meta))
        }.getOrNull()
    }

    // ---------------- 作息 ----------------

    /** 校历/节次设置改过后，强制重新读取一次覆盖层。 */
    fun reloadPeriods() {
        periodsLoaded = false
        restorePeriods()
    }

    /** 冷启动时先用上次缓存的作息，避免界面上先按默认节次算一遍高度 */
    private fun restorePeriods() {
        if (periodsLoaded) return
        CalendarPrefs.periods(ctx)?.let {
            TimetableSpec.setPeriods(it)
            periodsLoaded = true
            return
        }
        val raw = Cache.getPeriods(ctx) ?: run {
            TimetableSpec.setPeriods(School.fallbackPeriods)
            periodsLoaded = true
            return
        }
        runCatching {
            val arr = JSONArray(raw)
            val list = ArrayList<Period>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val start = o.optString("qssj").trim().take(5)
                val end = o.optString("jssj").trim().take(5)
                val num = o.optString("jcmc").toIntOrNull() ?: (i + 1)
                if (start.isNotEmpty() && end.isNotEmpty()) list.add(Period(num, start, end))
            }
            if (list.size >= 4) {
                TimetableSpec.setPeriods(list.sortedBy { it.index })
                periodsLoaded = true
            } else {
                TimetableSpec.setPeriods(School.fallbackPeriods)
                periodsLoaded = true
            }
        }.onFailure {
            TimetableSpec.setPeriods(School.fallbackPeriods)
            periodsLoaded = true
        }
    }

    /**
     * 强智课表页第一列（第一大节 / 第1,2节）里会带上课时间，如「(08:30-09:10)」。
     * 能解析到就用页面上的，解析不到就用校历兜底。
     */
    private fun applyPeriodsFromPage(page: String) {
        if (periodsLoaded && TimetableSpec.periods.isNotEmpty() &&
            TimetableSpec.periods.size > School.fallbackPeriods.size
        ) return
        CalendarPrefs.periods(ctx)?.let {
            TimetableSpec.setPeriods(it)
            periodsLoaded = true
            return
        }
        val parsed = parsePeriodsFromPage(page)
        val list = if (parsed.size >= 4) parsed else School.fallbackPeriods
        TimetableSpec.setPeriods(list)
        periodsLoaded = true
        val save = JSONArray()
        list.forEach {
            save.put(
                JSONObject()
                    .put("jcmc", it.index.toString())
                    .put("qssj", it.start)
                    .put("jssj", it.end)
            )
        }
        Cache.putPeriods(ctx, save.toString())
    }

    private fun parsePeriodsFromPage(page: String): List<Period> {
        val out = LinkedHashMap<Int, Period>()
        for (row in Regex("<tr[^>]*>([\\s\\S]*?)</tr>", RegexOption.IGNORE_CASE).findAll(page)) {
            val rowHtml = row.groupValues[1]
            val labelText = QzKbParser.cleanHtml(rowHtml.substringBefore("</t"))
            if (!labelText.contains("节")) continue
            val nums = Regex("第?\\s*(\\d{1,2})\\s*(?:[、,，]\\s*(\\d{1,2}))?\\s*节")
                .findAll(labelText)
                .flatMap { m ->
                    val a = m.groupValues[1].toIntOrNull()
                    val b = m.groupValues[2].toIntOrNull()
                    if (a == null) emptyList() else if (b == null) listOf(a) else listOf(a, b)
                }
                .toList()
            val times = Regex("(\\d{1,2}:\\d{2})\\s*[-~～—]\\s*(\\d{1,2}:\\d{2})")
                .findAll(labelText)
                .map { it.groupValues[1] to it.groupValues[2] }
                .toList()
            if (nums.isEmpty() || times.size != nums.size) continue
            nums.forEachIndexed { i, n -> out[n] = Period(n, times[i].first, times[i].second) }
        }
        return out.values.sortedBy { it.index }
    }

    // ---------------- 某一周的课表 ----------------

    suspend fun fetchWeek(meta: Meta, week: Int): TimetableData = withContext(Dispatchers.IO) {
        val raw = fetchRaw(meta)
        Cache.putWeek(ctx, meta.semesterId, week, raw)
        Cache.putSemesterRaw(ctx, meta.semesterId, raw)
        parseWeek(raw, meta, week)
    }

    /** 只发一次请求拿整学期原始课表，供导入日历时按周拆开用 */
    private fun fetchRaw(meta: Meta): String {
        restorePeriods()

        val raw = postForm(
            Endpoints.EDU + Endpoints.TIMETABLE,
            listOf(
                "xnxq01id" to meta.semesterId,
                "zc" to "0",
                "sfFd" to "1"
            ),
            mapOf("Referer" to (Endpoints.EDU + Endpoints.TIMETABLE_ENTRY))
        )

        if (isLoginPage(raw)) throw SessionExpiredException()
        if (!looksLikeTimetable(raw)) {
            throw LoginFailedException("课表接口返回异常（可能会话过期或学校改版）")
        }
        return raw
    }

    /**
     * 取某段日期内的所有具体上课日程。
     * 只请求一次整学期课表，然后按周把课程展开成一条条带日期的事件。
     */
    suspend fun fetchOccurrences(meta: Meta, fromDate: String, toDate: String): List<Occurrence> =
        withContext(Dispatchers.IO) {
            if (meta.startMonday.isBlank()) throw LoginFailedException("缺少学期起始日期，请先刷新课表")

            val startMonday = meta.startMonday
            val fromWeek = ((daysBetween(startMonday, fromDate) / 7) + 1).coerceIn(1, meta.maxWeek)
            val toWeek = ((daysBetween(startMonday, toDate) / 7) + 1).coerceIn(1, meta.maxWeek)

            val raw = fetchRaw(meta)
            val out = ArrayList<Occurrence>()

            for (w in fromWeek..toWeek) {
                val data = parseWeek(raw, meta, w)
                for (c in data.items) {
                    val date = shift(startMonday, (w - 1) * 7 + (c.day - 1))
                    if (date < fromDate || date > toDate) continue
                    val s = dateTimeMillis(date, c.startTime) ?: continue
                    val e = dateTimeMillis(date, c.endTime) ?: continue
                    out.add(
                        Occurrence(
                            date = date,
                            week = w,
                            course = c,
                            startMillis = s,
                            endMillis = if (e > s) e else s + 45 * 60 * 1000L
                        )
                    )
                }
            }
            out.sortedWith(compareBy({ it.startMillis }, { it.course.name }))
        }

    private fun dateTimeMillis(date: String, time: String): Long? = runCatching {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).parse("$date $time")?.time
    }.getOrNull()

    fun cachedWeek(meta: Meta, week: Int): TimetableData? {
        restorePeriods()
        val raw = Cache.getWeek(ctx, meta.semesterId, week)
        if (raw != null) {
            runCatching { parseWeek(raw, meta, week) }.getOrNull()?.let { return it }
        }
        // 没缓存过教务原始数据时，本地手动课仍然要能离线显示
        val local = LocalEdits.apply(ctx, emptyList(), meta.semesterId, week)
        if (local.isEmpty()) return null
        val monday = shift(meta.startMonday, (week - 1) * 7)
        return TimetableData(week, meta.semesterName, (0 until 7).map { shift(monday, it) }, local)
    }

    private fun parseWeek(raw: String, meta: Meta, week: Int): TimetableData {
        val items = QzKbParser.parse(raw, TimetableSpec.periods, week)

        val monday = shift(meta.startMonday, (week - 1) * 7)
        val dates = (0 until 7).map { shift(monday, it) }
        val merged = LocalEdits.apply(ctx, items, meta.semesterId, week)

        return TimetableData(week, meta.semesterName, dates, merged)
    }

    // ---------------- 强智课表 HTML 解析 ----------------

    // ---------------- 学期与周次解析 ----------------

    private data class Semester(val id: String, val name: String)

    private fun parseSemester(page: String): Semester? {
        val select = Regex(
            "<select[^>]*(?:id|name)=\"xnxq01id\"[^>]*>([\\s\\S]*?)</select>",
            RegexOption.IGNORE_CASE
        ).find(page)?.groupValues?.get(1)

        val options = select?.let {
            Regex("<option[^>]*value=\"([^\"]+)\"[^>]*>([\\s\\S]*?)</option>", RegexOption.IGNORE_CASE)
                .findAll(it)
                .map { m ->
                    Triple(m.value.contains("selected", true), m.groupValues[1], QzKbParser.cleanHtml(m.groupValues[2]))
                }
                .filter { (_, v, _) -> Regex("^\\d{4}-\\d{4}-\\d$").matches(v) }
                .toList()
        }.orEmpty()

        options.firstOrNull { it.first }?.let { return Semester(it.second, it.third) }
        options.firstOrNull()?.let { return Semester(it.second, it.third) }

        // 没有下拉框：从页面文案里找「2026-2027学年第一学期」
        val text = QzKbParser.cleanHtml(page)
        val m = Regex("(\\d{4})\\s*-\\s*(\\d{4})\\s*学年\\s*(第[一二三12]学期)").find(text) ?: return null
        val term = when {
            m.groupValues[3].contains("一") || m.groupValues[3].contains("1") -> 1
            m.groupValues[3].contains("二") || m.groupValues[3].contains("2") -> 2
            else -> 3
        }
        val id = "${m.groupValues[1]}-${m.groupValues[2]}-$term"
        return Semester(id, "${m.groupValues[1]}-${m.groupValues[2]}学年${m.groupValues[3]}")
    }

    private fun parseMaxWeek(page: String): Int? {
        val fromRanges = Regex("(\\d{1,2})\\s*-\\s*(\\d{1,2})\\s*\\(?\\s*周")
            .findAll(page)
            .mapNotNull { it.groupValues[2].toIntOrNull() }
            .toList()
        val fromSingle = Regex("第\\s*(\\d{1,2})\\s*周")
            .findAll(page)
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .toList()
        val max = (fromRanges + fromSingle).maxOrNull() ?: return null
        return max.coerceIn(1, 30)
    }

    /**
     * 没登记过的学期，按「第 1 周周一」的经验推算：
     * 第一学期取 9 月 1 日所在那一周的周一；第二学期取 3 月 1 日所在那一周的周一。
     */
    private fun guessStartMonday(semesterId: String): String {
        val parts = semesterId.split("-")
        val year = parts.getOrNull(0)?.toIntOrNull() ?: return today()
        val term = parts.getOrNull(2)?.toIntOrNull() ?: 1
        return if (term == 2) mondayOf("${year + 1}-03-01") else mondayOf("$year-09-01")
    }

    // ---------------- 个人信息 ----------------

    suspend fun fetchProfile(): Profile = withContext(Dispatchers.IO) {
        val fallbackId = prefs.getString("yhm", "") ?: ""
        val pages = listOf(Endpoints.HOME, Endpoints.TIMETABLE_ENTRY)
        var best: Profile? = null
        for (url in pages) {
            try {
                val raw = get(Endpoints.EDU + url, mapOf("Referer" to (Endpoints.EDU + Endpoints.HOME)))
                if (raw.isBlank() || isLoginPage(raw)) continue
                val p = parseProfile(raw, fallbackId)
                if (best == null || profileScore(p) > profileScore(best!!)) best = p
                if (p.name != "同学" && p.className != "—") break
            } catch (_: Exception) {
                // 换下一个页面继续试
            }
        }
        best ?: Profile("同学", fallbackId, "—", "—", "—", "—")
    }

    private fun profileScore(p: Profile): Int {
        var n = 0
        if (p.name != "同学" && p.name.isNotBlank()) n++
        if (p.className != "—") n++
        if (p.major != "—") n++
        if (p.academy != "—") n++
        if (p.grade != "—") n++
        return n
    }

    private fun parseProfile(raw: String, fallbackId: String): Profile {
        if (raw.trimStart().startsWith("{")) {
            val o = JSONObject(raw).optJSONObject("xsxx") ?: JSONObject(raw)
            return Profile(
                name = pick(o, "XM", "xm", "Xm").ifEmpty { "同学" },
                studentId = pick(o, "XH", "xh", "Xh").ifEmpty { fallbackId },
                className = pick(o, "BJMC", "bjmc", "bjMc", "bj", "BJMC_EX").ifEmpty { "—" },
                major = pick(o, "ZYMC", "zymc", "zyMc", "zy").ifEmpty { "—" },
                academy = pick(o, "YXMC", "yxmc", "yxMc", "yx").ifEmpty { "—" },
                grade = normalizeGrade(pick(o, "NJ", "nj", "Nj"))
            )
        }

        val fields = htmlProfileFields(raw)

        fun field(vararg labels: String): String {
            for (label in labels) {
                val direct = fields[label]
                if (!direct.isNullOrBlank()) return direct
            }
            return ""
        }

        return Profile(
            name = field("姓名", "学生姓名").ifEmpty {
                htmlWelcomeName(raw).ifEmpty { htmlField(raw, listOf("xm", "XM")).ifEmpty { "同学" } }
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

    /** 强智首页右上角一般写「欢迎您，张三」或「张三 同学」 */
    private fun htmlWelcomeName(html: String): String {
        val text = QzKbParser.cleanHtml(html)
        val p1 = Regex("欢迎[您你]?[，,：:]?\\s*([\\u4e00-\\u9fa5]{2,4})").find(text)?.groupValues?.get(1)
        val p2 = Regex("([\\u4e00-\\u9fa5]{2,4})\\s*同学").find(text)?.groupValues?.get(1)
        return p1 ?: p2 ?: ""
    }

    /** 2025 / 2025级 / 2025 级 → 都统一成 2025 */
    private fun normalizeGrade(v: String): String {
        var s = v.trim()
        s = s.removeSuffix("级").trim()
        s = s.removeSuffix("年级").trim()
        return s.ifEmpty { "—" }
    }

    private val labelRe = Regex("<label[^>]*>(.*?)</label>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val staticRe = Regex(
        "<(?:p|span|div)[^>]*class=\"[^\"]*form-control-static[^\"]*\"[^>]*>(.*?)</(?:p|span|div)>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val inputRe = Regex("<input[^>]*>", RegexOption.IGNORE_CASE)
    private val rowRe = Regex("<tr[^>]*>(.*?)</tr>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val cellRe = Regex("<t[hd][^>]*>(.*?)</t[hd]>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    /**
     * 个人信息页可能是 Bootstrap 表单，也可能是老式两列表格：
     * <tr><td>班级</td><td>2025护理1班</td></tr>
     */
    private fun htmlProfileFields(html: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val labels = labelRe.findAll(html).toList()
        val statics = staticRe.findAll(html).toList()

        for ((i, label) in labels.withIndex()) {
            val key = QzKbParser.cleanHtml(label.groupValues[1])
            if (key.isEmpty()) continue
            val start = label.range.last + 1
            val end = labels.getOrNull(i + 1)?.range?.first ?: html.length
            if (start >= end) continue
            val segment = html.substring(start, end)

            val static = statics.firstOrNull { it.range.first in start until end }
            val value = when {
                static != null -> QzKbParser.cleanHtml(static.groupValues[1])
                else -> {
                    val inputs = inputRe.findAll(segment).toList()
                    val v = inputs.firstOrNull {
                        Regex("value\\s*=\\s*([\"'])(.*?)\\1", RegexOption.IGNORE_CASE)
                            .find(it.value)?.groupValues?.get(2)?.trim().orEmpty().isNotEmpty()
                    }?.let {
                        Regex("value\\s*=\\s*([\"'])(.*?)\\1", RegexOption.IGNORE_CASE)
                            .find(it.value)?.groupValues?.get(2)
                    } ?: ""
                    QzKbParser.cleanHtml(v)
                }
            }
            if (value.isNotEmpty()) out[key] = value
        }

        for (row in rowRe.findAll(html)) {
            val cells = cellRe.findAll(row.groupValues[1]).toList()
            var i = 0
            while (i + 1 < cells.size) {
                val key = QzKbParser.cleanHtml(cells[i].groupValues[1])
                val value = QzKbParser.cleanHtml(cells[i + 1].groupValues[1])
                if (key.isNotEmpty() && value.isNotEmpty() && key.length <= 8) out.putIfAbsent(key, value)
                i += 2
            }
        }

        return out
    }

    private fun pick(o: JSONObject, vararg keys: String): String {
        keys.forEach { k ->
            val v = o.optString(k).trim()
            if (v.isNotEmpty()) return v
        }
        return ""
    }

    private fun htmlField(html: String, ids: List<String>): String {
        for (id in ids) {
            val tag = Regex("<input[^>]*id=\"$id\"[^>]*>", RegexOption.IGNORE_CASE).find(html)?.value
            if (tag != null) {
                val v = Regex("value=\"([^\"]*)\"", RegexOption.IGNORE_CASE)
                    .find(tag)?.groupValues?.get(1)
                if (!v.isNullOrBlank()) return v
            }
            val span = Regex("<span[^>]*id=\"$id\"[^>]*>([^<]*)</span>", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1)
            if (!span.isNullOrBlank()) return span.trim()
        }
        return ""
    }

    // ---------------- 工具 ----------------

    private fun today(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(java.util.Date())

    private fun mondayOf(date: String): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        val d = fmt.parse(date) ?: return date
        val c = Calendar.getInstance()
        c.time = d
        while (c.get(Calendar.DAY_OF_WEEK) != Calendar.MONDAY) {
            c.add(Calendar.DAY_OF_MONTH, -1)
        }
        return fmt.format(c.time)
    }

    private fun daysBetween(a: String, b: String): Int {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        val t1 = fmt.parse(a)?.time ?: return 0
        val t2 = fmt.parse(b)?.time ?: return 0
        return Math.floorDiv(t2 - t1, 86400000L).toInt()
    }
}

/** 日期工具 */
object Dates {
    private val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)

    fun shift(date: String, days: Int): String = runCatching {
        val d = fmt.parse(date)!!
        val c = Calendar.getInstance()
        c.time = d
        c.add(Calendar.DAY_OF_MONTH, days)
        fmt.format(c.time)
    }.getOrDefault(date)

    /** 2026-11-30 -> 11/30 */
    fun short(date: String): String = runCatching {
        val parts = date.split("-")
        "${parts[1].toInt()}/${parts[2].toInt()}"
    }.getOrDefault(date)
}

private fun shift(date: String, days: Int): String = Dates.shift(date, days)
