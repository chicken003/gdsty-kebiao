package com.example.timetable

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private val api by lazy { TimetableApi(this) }

    private var meta: Meta? = null
    private var week: Int = 1
    private var userPickedWeek = false
    private var lastTodayDate = ""
    private var needRelogin = false
    private var localVersion = 0
    private var offlineMode = false
    private val cache = HashMap<Int, TimetableData>()

    private lateinit var pageWeek: View
    private lateinit var pageToday: View
    private lateinit var pageProfile: View

    private lateinit var weekGrid: WeekGridView
    private lateinit var periodColumn: PeriodColumnView
    private lateinit var weekScroll: ScrollView
    private lateinit var tvWeek: TextView
    private lateinit var progress: ProgressBar
    private lateinit var tvEmpty: TextView

    private lateinit var indicator: View
    private lateinit var tabToday: View
    private lateinit var tabWeek: View
    private lateinit var tabProfile: View
    private var currentTab = 1

    // ---- 2.0 动效状态 ----
    /** 某页是不是第一次打开：第一次给更足的「托起」入场，之后切页只用轻推 */
    private val enteredTabs = booleanArrayOf(false, false, false)
    /** 本次渲染出来、还没播放入场动画的元素 */
    private val pendingReveal = ArrayList<View>()
    private var profileStaggered = false
    /** 翻周方向：-1 上一周，1 下一周，0 表示不是用户翻周（例如启动时加载） */
    private var weekShiftDir = 0
    private val density by lazy { resources.displayMetrics.density }

    // 底栏手势
    private var downX = 0f
    private var isDragging = false
    private var indicatorW = 0
    private val tabCenters = floatArrayOf(0f, 0f, 0f)

    private val iconIds = intArrayOf(R.id.icToday, R.id.icWeek, R.id.icProfile)
    private val labelIds = intArrayOf(R.id.tvTabToday, R.id.tvTabWeek, R.id.tvTabProfile)

    private val quotes = arrayOf(
        "知识让人头秃",
        "别让被窝赢了今天",
        "今天也要好好上课",
        "坚持一下，快放假了",
        "课表在手，天下我有",
        "别睡了，起来上课",
        "努力的人运气不会太差"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        ThemeUtil.applySystemBars(this)
        lastTodayDate = dateStrOf(Date())
        localVersion = LocalEdits.version(this)

        pageWeek = findViewById(R.id.pageWeek)
        pageToday = findViewById(R.id.pageToday)
        pageProfile = findViewById(R.id.pageProfile)

        weekGrid = findViewById(R.id.weekGrid)
        periodColumn = findViewById(R.id.periodColumn)
        weekScroll = findViewById(R.id.weekScroll)
        tvWeek = findViewById(R.id.tvWeek)
        progress = findViewById(R.id.progress)
        tvEmpty = findViewById(R.id.tvEmpty)

        indicator = findViewById(R.id.navIndicator)
        tabToday = findViewById(R.id.tabToday)
        tabWeek = findViewById(R.id.tabWeek)
        tabProfile = findViewById(R.id.tabProfile)

        weekGrid.onCourseClick = { item -> showDetail(item) }

        findViewById<ImageView>(R.id.btnPrevWeek).setOnClickListener {
            if (week > 1) { week--; userPickedWeek = true; weekShiftDir = -1; showWeek() }
        }
        findViewById<ImageView>(R.id.btnNextWeek).setOnClickListener {
            val max = meta?.maxWeek ?: 30
            if (week < max) { week++; userPickedWeek = true; weekShiftDir = 1; showWeek() }
        }
        findViewById<ImageView>(R.id.btnRefresh).setOnClickListener { sync(true) }
        tvWeek.setOnClickListener { pickStartMonday() }

        setupBarTouch()
        setupMotion()

        pageProfile.findViewById<TextView>(R.id.btnLogout).setOnClickListener {
            if (offlineMode) {
                startActivity(Intent(this, LoginActivity::class.java))
                finish()
            } else {
                confirmLogout()
            }
        }
        pageProfile.findViewById<TextView>(R.id.btnCalendar).setOnClickListener {
            startActivity(Intent(this, ImportActivity::class.java))
        }
        pageProfile.findViewById<TextView>(R.id.btnTheme).apply {
            text = "外观：${ThemePrefs.label(this@MainActivity)}"
            setOnClickListener { pickTheme() }
        }
        pageProfile.findViewById<TextView>(R.id.btnClearCred).setOnClickListener { confirmClearCred() }
        pageProfile.findViewById<TextView>(R.id.btnClearCache).setOnClickListener { confirmClearCache() }
        pageProfile.findViewById<TextView>(R.id.btnWidget).setOnClickListener { showWidgetHelp() }
        pageWeek.findViewById<TextView>(R.id.btnAddCourse).setOnClickListener {
            startCourseEdit(null, editing = false, targetWeek = week)
        }
        pageProfile.findViewById<TextView>(R.id.btnAbout).setOnClickListener { showAbout() }

        pageToday.findViewById<View>(R.id.tomorrowCard).setOnClickListener {
            if (dayOffset != 1) {
                dayOffset = 1
                renderDayTabs()
                buildTodayForSelected()
                pageToday.findViewById<ScrollView>(R.id.todayScroll).smoothScrollTo(0, 0)
            }
        }

        Reminders.ensureChannel(this)

        // 行高按屏幕自适应：尽量整屏放下全部节次，不需要上下滑
        weekScroll.doOnLayout { fitWeekRows() }

        val cm = api.cachedMeta()
        if (cm != null) {
            meta = cm
            week = cm.nowWeek
            api.cachedWeek(cm, week)?.let {
                cache[week] = it
                renderWeek(it)
                buildToday(it)
            }
        }

        // 恢复旋转/重建前的页面状态，避免回到默认页
        if (savedInstanceState != null) {
            val st = savedInstanceState
            currentTab = st.getInt("tab", 0)
            dayOffset = st.getInt("dayOffset", 0)
            userPickedWeek = st.getBoolean("userPickedWeek", false)
            if (userPickedWeek) week = st.getInt("week", week)
            offlineMode = st.getBoolean("offline", false)
        } else {
            // 首次进入：今天已经上完或今天没课时，直接停在下一个有课日
            dayOffset = NextClass.bestStartOffset(this)
        }

        if (!api.hasSession()) {
            if (cm != null && cache[cm.nowWeek] != null) {
                offlineMode = true
                switchTab(currentTab)
                setupOfflineProfile()
                buildToday(cache[weekFor(dateAtOffset(dayOffset))] ?: cache[cm.nowWeek])
            } else {
                backToLogin()
            }
            return
        }

        switchTab(currentTab)
        sync(false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", currentTab)
        outState.putInt("dayOffset", dayOffset)
        outState.putInt("week", week)
        outState.putBoolean("userPickedWeek", userPickedWeek)
        outState.putBoolean("offline", offlineMode)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // 旋转后重新按新屏幕高度算行高，并复位底栏指示器
        weekScroll.post { fitWeekRows() }
        resetPageTransforms()
        layoutIndicator(false)
        ThemeUtil.applySystemBars(this)
    }

    private fun fitWeekRows() {
        val h = weekScroll.height
        if (h <= 0) return
        val d = resources.displayMetrics.density
        val reserved = 100f * d        // 给底部悬浮栏留位
        val header = 52f * d
        val brk = if (TimetableSpec.count > TimetableSpec.breakAfter) 24f * d else 0f
        val n = TimetableSpec.count.coerceAtLeast(1).toFloat()
        val minRow = if (TimetableSpec.count > 8) 44f * d else 54f * d
        val rowH = ((h - reserved - header - brk) / n).coerceIn(minRow, 110f * d)
        periodColumn.setRowHeight(rowH)
        weekGrid.setRowHeight(rowH)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) layoutIndicator(false)
    }

    override fun onResume() {
        super.onResume()
        // 跨天（或手动改了系统时间）时，当日页要跟着变
        val d = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())
        if (d != lastTodayDate) {
            lastTodayDate = d
            dayOffset = 0
            refreshToday()
        }
        // 从“手动调课/校历校正”页面回来时，用本地覆盖层重新算一遍
        val lv = LocalEdits.version(this)
        if (lv != localVersion) {
            localVersion = lv
            reloadLocalChanges()
        }
        if (currentTab == 0) startCountdown()
    }

    override fun onPause() {
        stopCountdown()
        super.onPause()
    }

    // ---------------- 底栏 ----------------

    /**
     * 2.0：页签不再「瞬间显示 / 瞬间消失」。
     * 第一次打开某页时整页从下方托起，之后来回切换则顺着指示器移动的方向轻推，
     * 旧页朝反方向淡出。位移都控制在 9–18dp，只为让眼睛跟得上，不做整屏横移。
     */
    private fun switchTab(index: Int, animate: Boolean = true) {
        val pages = arrayOf(pageToday, pageWeek, pageProfile)
        val from = currentTab
        currentTab = index
        val dir = when {
            index > from -> 1
            index < from -> -1
            else -> 0
        }

        for (i in pages.indices) {
            val p = pages[i]
            p.animate().cancel()
            if (i == index) {
                p.visibility = View.VISIBLE
                if (!enteredTabs[i]) {
                    enteredTabs[i] = true
                    p.alpha = 1f
                    p.translationX = 0f
                    p.translationY = 0f
                    // 「我的」页由里面的卡片各自错峰入场，整页不再淡入，避免双层淡入显得拖沓
                    if (animate && i != 2) Motion.pageIn(p)
                } else if (animate && dir != 0) {
                    Motion.slideIn(p, dir * 14f)
                } else {
                    p.alpha = 1f
                    p.translationX = 0f
                    p.translationY = 0f
                }
            } else if (p.visibility == View.VISIBLE) {
                if (animate && dir != 0) {
                    Motion.slideOut(p, -dir * 9f) {
                        // 只有「这一页确实不再是当前页」时才隐藏并复位；
                        // 否则用户在动画途中切回来，会被这里钉成 alpha=1，把新动画打断。
                        if (currentTab != i) {
                            p.visibility = View.GONE
                            p.alpha = 1f
                            p.translationX = 0f
                            p.translationY = 0f
                        }
                    }
                } else {
                    p.visibility = View.GONE
                    p.alpha = 1f
                    p.translationX = 0f
                    p.translationY = 0f
                }
            }
        }

        if (index == 0) startCountdown() else stopCountdown()
        layoutIndicator(animate)
        if (index == 2) staggerProfileOnce()
    }

    /** 给可点的卡片和按钮统一挂按压反馈：按下略缩、松手弹回 */
    private fun setupMotion() {
        listOf(R.id.nextCard, R.id.tomorrowCard).forEach { id ->
            Motion.pressable(pageToday.findViewById<View>(id), 0.976f)
        }
        listOf(
            R.id.btnTheme, R.id.btnWidget, R.id.btnCalendar,
            R.id.btnClearCache, R.id.btnClearCred, R.id.btnLogout, R.id.btnAbout
        ).forEach { id ->
            Motion.pressable(pageProfile.findViewById<View>(id), 0.965f)
        }
        listOf(R.id.btnPrevWeek, R.id.btnNextWeek, R.id.btnRefresh).forEach { id ->
            Motion.pressable(pageWeek.findViewById<View>(id), 0.86f)
        }
        // 「＋」是字，不缩放，只压暗，避免中文在缩放时发虚
        pageWeek.findViewById<TextView>(R.id.btnAddCourse).let { Motion.pressDim(it) }
    }

    /** 我的页只有第一次进入时整体做一次错峰入场，之后来回切不再重复播 */
    private fun staggerProfileOnce() {
        if (profileStaggered) return
        profileStaggered = true
        val scroll = (pageProfile as? ViewGroup)?.getChildAt(0) as? ScrollView ?: return
        val col = scroll.getChildAt(0) as? LinearLayout ?: return
        val views = ArrayList<View>(col.childCount)
        for (i in 0 until col.childCount) views.add(col.getChildAt(i))
        Motion.stagger(views, step = 28, dy = 14f, dur = 220, maxDelay = 240)
    }

    /** 旋转屏幕后把页面的临时位移与透明度清干净，免得动画残在半路 */
    private fun resetPageTransforms() {
        arrayOf(pageToday, pageWeek, pageProfile).forEach {
            it.animate().cancel()
            it.alpha = 1f
            it.translationX = 0f
            it.translationY = 0f
        }
    }

    /**
     * 指示器换成柔性弹簧：起手快、收尾慢慢贴到目标位置，只过冲一点点，
     * 比原来 Overshoot 1.05 那种「弹两下」更像玻璃在滑动。
     */
    private fun layoutIndicator(animate: Boolean) {
        val bar = findViewById<View>(R.id.bottomBar)
        bar.post {
            val tabs = arrayOf(tabToday, tabWeek, tabProfile)
            val tab = tabs[currentTab]
            if (tab.width <= 0) return@post
            val iw = (tab.width * 0.8f).toInt()
            indicatorW = iw
            val lp = indicator.layoutParams
            if (lp.width != iw) {
                lp.width = iw
                indicator.layoutParams = lp
                indicator.requestLayout()
            }
            // 记录三个标签的中心（相对底栏），供拖动/点按判定用
            val barLoc = IntArray(2)
            bar.getLocationInWindow(barLoc)
            for (i in tabs.indices) {
                val loc = IntArray(2)
                tabs[i].getLocationInWindow(loc)
                tabCenters[i] = loc[0] - barLoc[0] + tabs[i].width / 2f
            }
            val targetX = tabCenters[currentTab] - iw / 2f
            indicator.post {
                indicator.animate().cancel()
                if (animate && Motion.allowed(this@MainActivity)) {
                    // 划过时玻璃被「点亮」一瞬，停下来正好回到常态
                    indicator.alpha = 0.82f
                    indicator.animate()
                        .x(targetX)
                        .alpha(1f)
                        .setDuration(Motion.ms(this@MainActivity, 320))
                        .setInterpolator(Motion.SPRING)
                        .start()
                } else {
                    indicator.x = targetX
                    indicator.alpha = 1f
                }
            }
        }
        paintTabColors(currentTab)
    }

    // ---------------- 底栏手势（点按 + 拖动） ----------------

    private fun setupBarTouch() {
        val bar = findViewById<View>(R.id.bottomBar)
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        bar.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x
                    isDragging = false
                    if (tabCenters[2] > 0f) pressIcon(nearestTab(e.x))
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!isDragging && Math.abs(e.x - downX) > slop) isDragging = true
                    if (isDragging) {
                        moveIndicatorTo(e.x)
                        paintTabColors(nearestTab(e.x))
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    switchTab(nearestTab(e.x))
                    releaseIcons()
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    switchTab(currentTab)
                    releaseIcons()
                    isDragging = false
                    true
                }
                else -> false
            }
        }
    }

    private fun nearestTab(x: Float): Int {
        var best = 0
        var bestD = Float.MAX_VALUE
        for (i in tabCenters.indices) {
            val d = Math.abs(tabCenters[i] - x)
            if (d < bestD) {
                bestD = d
                best = i
            }
        }
        return best
    }

    /** 拖动过程中让高光跟着手指走（限制在最左/最右标签之间） */
    private fun moveIndicatorTo(x: Float) {
        if (indicatorW <= 0 || tabCenters[2] <= 0f) return
        val minX = tabCenters[0] - indicatorW / 2f
        val maxX = tabCenters[2] - indicatorW / 2f
        indicator.animate().cancel()
        indicator.x = (x - indicatorW / 2f).coerceIn(minX, maxX)
    }

    /** 按下时把对应图标压小一点，松手用弹簧顶回去——比整块高亮更「跟手」 */
    private fun pressIcon(index: Int) {
        if (!Motion.allowed(this)) return
        val iv = findViewById<ImageView>(iconIds[index])
        iv.animate().cancel()
        iv.animate()
            .scaleX(0.86f)
            .scaleY(0.86f)
            .setDuration(Motion.ms(this, 90))
            .setInterpolator(Motion.STANDARD)
            .start()
    }

    private fun releaseIcons() {
        if (!Motion.allowed(this)) return
        for (id in iconIds) {
            val iv = findViewById<ImageView>(id)
            iv.animate().cancel()
            iv.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(Motion.ms(this, 240))
                .setInterpolator(Motion.SPRING)
                .start()
        }
    }

    private fun paintTabColors(selected: Int) {
        for (i in 0 until 3) {
            val on = i == selected
            findViewById<ImageView>(iconIds[i]).setColorFilter(
                if (on) ThemeUtil.color(this, R.color.text) else ThemeUtil.color(this, R.color.text_dim)
            )
            findViewById<TextView>(labelIds[i]).setTextColor(
                if (on) ThemeUtil.color(this, R.color.text) else ThemeUtil.color(this, R.color.text_dim)
            )
        }
    }

    // ---------------- 同步 ----------------

    private fun sync(force: Boolean) {
        if (offlineMode) {
            toast("当前是离线模式，登录后才能同步教务课表")
            return
        }
        progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            var ok = false
            var attempt = 0
            needRelogin = false
            while (attempt < 2 && !ok) {
                try {
                    val m = api.fetchMeta()
                    meta = m
                    // 先保证服务器"当前周"有数据（它同时提供日期锚点）
                    if (cache[m.nowWeek] == null) {
                        cache[m.nowWeek] = api.fetchWeek(m, m.nowWeek)
                        freshWeeks.add(m.nowWeek)
                    }
                    val tw = targetWeekForToday()
                    if (!userPickedWeek) week = tw
                    val d = cache[week] ?: api.fetchWeek(m, week).also {
                        cache[week] = it
                        freshWeeks.add(week)
                    }
                    renderWeek(d)
                    refreshToday()
                    loadProfile()
                    if (force) {
                        val local = LocalEdits.count(this@MainActivity, m.semesterId)
                        toast(if (local > 0) "已刷新；检测到本地修改，教务同步不会覆盖" else "已刷新")
                    }
                    ok = true
                } catch (e: Exception) {
                    attempt++
                    if (attempt < 2 && silentLogin()) continue
                    toast("同步失败：${friendly(e)}")
                    lastDataError = friendly(e)
                    buildToday(cache[weekFor(dateAtOffset(dayOffset))] ?: cache[week])
                }
            }
            progress.visibility = View.GONE
            if (!ok && needRelogin) {
                toast("登录已失效，请重新登录")
                backToLogin()
            }
        }
    }

    /**
     * 会话过期时尝试用保存的账号静默重登。
     * 强智登录页强制图形验证码，静默重登必然失败，所以失败后要回登录页。
     */
    private suspend fun silentLogin(): Boolean {
        val c = Creds.read(this)
        if (c[2].isBlank() || c[3].isBlank()) {
            needRelogin = true
            return false
        }
        return try {
            api.login(c[0], c[1], c[2], c[3])
            true
        } catch (e: Exception) {
            needRelogin = true
            false
        }
    }

    private fun friendly(e: Exception): String {
        val msg = e.message ?: ""
        return if (msg.contains("DOCTYPE") || msg.contains("JSONObject") || msg.contains("JSON")) {
            "会话已过期，请重新登录"
        } else msg.ifEmpty { "网络异常" }
    }

    // ---------------- 周课表 ----------------

    /** 校历起始日可能含注册周；点周标题手动改第 1 周周一，整学期随之重排。 */
    private fun pickStartMonday() {
        val m = meta ?: return
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        val cal = Calendar.getInstance()
        runCatching { fmt.parse(m.startMonday)?.let { cal.time = it } }
        android.app.DatePickerDialog(
            this,
            { _, y, mo, d ->
                val date = String.format(Locale.CHINA, "%04d-%02d-%02d", y, mo + 1, d)
                CalendarPrefs.setStartMonday(this, date)
                val nm = CalendarPrefs.apply(this, m)
                meta = nm
                cache.clear()
                week = nm.nowWeek
                userPickedWeek = false
                showWeek()
                refreshToday()
                toast("第 1 周周一已改为 ${nm.startMonday}，课表已重排")
            },
            cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)
        ).apply { setTitle("第 1 周周一日期") }.show()
    }

    private fun showWeek() {
        val m = meta ?: return
        tvWeek.text = getString(R.string.week_fmt, week)
        cache[week]?.let { renderWeek(it); return }
        api.cachedWeek(m, week)?.let { cache[week] = it; renderWeek(it); return }
        if (offlineMode) {
            toast("本地没有缓存这一周，登录后可拉取")
            return
        }
        progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val d = api.fetchWeek(m, week)
                cache[week] = d
                freshWeeks.add(week)
                if (d.week == week) renderWeek(d)
            } catch (e: SessionExpiredException) {
                toast("登录已失效，请重新登录"); backToLogin()
            } catch (e: Exception) {
                toast("第 $week 周加载失败：${friendly(e)}")
                tvEmpty.visibility = View.VISIBLE
            } finally {
                progress.visibility = View.GONE
            }
        }
    }

    private fun renderWeek(d: TimetableData) {
        tvWeek.text = getString(R.string.week_fmt, d.week)
        val colors = CourseColors.assign(this, d.items.map { it.name })
        weekGrid.setData(d, d.week == targetWeekForToday(), colors)
        tvEmpty.visibility = if (d.items.isEmpty()) View.VISIBLE else View.GONE
        // 按 ← / → 翻周时，整块周表顺着翻页方向轻推入位；启动加载不算翻周
        if (weekShiftDir != 0) {
            Motion.slideIn(weekScroll, weekShiftDir * 24f, 280)
            Motion.reveal(tvWeek, dy = 5f, dur = 200)
            weekShiftDir = 0
        }
    }

    private fun showDetail(item: CourseItem) {
        val (from, to) = TimetableSpec.span(item.startTime, item.endTime)
        val note = Notes.get(this, meta?.semesterId ?: "", item.name)
        val localTag = if (item.localId.isNotBlank()) "\n本地修改/手动课程" else ""
        AlertDialog.Builder(this)
            .setTitle(item.name)
            .setMessage(
                "教师：${item.teacher}\n" +
                        "地点：${item.location}\n" +
                        "时间：周${"一二三四五六日"[item.day - 1]} ${TimetableSpec.labelFor(from, to)} ${item.startTime}-${item.endTime}\n" +
                        "周次：${formatWeeks(item.weeks)}" +
                        localTag +
                        if (note.isBlank()) "" else "\n备注：$note"
            )
            .setItems(arrayOf("编辑课程 / 换教室", "删除课程", "备注")) { _, which ->
                when (which) {
                    0 -> startCourseEdit(item, editing = true, targetWeek = targetWeekFor())
                    1 -> confirmDeleteCourse(item, targetWeekFor())
                    2 -> editNote(item)
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun targetWeekFor(): Int {
        return if (currentTab == 0) weekFor(dateAtOffset(dayOffset)) else week
    }

    private fun startCourseEdit(item: CourseItem?, editing: Boolean, targetWeek: Int = -1) {
        val m = meta ?: run { toast("请先加载课表"); return }
        val useWeek = if (targetWeek > 0) targetWeek else week
        val i = Intent(this, CourseEditActivity::class.java).apply {
            putExtra("editing", editing)
            putExtra("week", useWeek)
            if (item != null) {
                putExtra("name", item.name)
                putExtra("teacher", item.teacher)
                putExtra("location", item.location)
                putExtra("day", item.day)
                putExtra("start", item.startTime)
                putExtra("end", item.endTime)
                putExtra("weeks", item.weeks.sorted().joinToString(","))
                putExtra("localId", item.localId)
            }
        }
        if (m.semesterId.isBlank()) return
        startActivity(i)
    }

    private fun confirmDeleteCourse(item: CourseItem, targetWeek: Int = -1) {
        val m = meta ?: return
        val useWeek = if (targetWeek > 0) targetWeek else week
        val needsScope = item.localId.isBlank()
        if (!needsScope) {
            AlertDialog.Builder(this)
                .setTitle("删除本地课程")
                .setMessage("删除后可以从备份恢复；不会影响教务系统。")
                .setPositiveButton("删除") { _, _ ->
                    LocalEdits.removeEntry(this, m.semesterId, item.localId)
                    reloadLocalChanges()
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("删除课程")
            .setMessage("只删除这一次，还是整学期都隐藏这门课？")
            .setItems(arrayOf("仅删除本周这一次", "整学期都隐藏")) { _, which ->
                val weeks = if (which == 0) setOf(useWeek)
                else item.weeks.ifEmpty { (1..m.maxWeek).toSet() }
                LocalEdits.hide(this, m.semesterId, item, weeks)
                reloadLocalChanges()
                toast("已从本地课表删除")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun formatWeeks(weeks: Set<Int>): String {
        if (weeks.isEmpty()) return "每周"
        val sorted = weeks.sorted()
        val out = ArrayList<String>()
        var a = sorted[0]; var b = a
        for (x in sorted.drop(1)) {
            if (x == b + 1) b = x else { out.add(if (a == b) "$a" else "$a-$b"); a = x; b = x }
        }
        out.add(if (a == b) "$a" else "$a-$b")
        return out.joinToString(",") + "周"
    }

    private fun editNote(item: CourseItem) {
        val d = resources.displayMetrics.density
        val input = android.widget.EditText(this).apply {
            setText(Notes.get(this@MainActivity, meta?.semesterId ?: "", item.name))
            hint = "例如：带实训服 / 交实验报告"
            setSingleLine(true)
            filters = arrayOf(android.text.InputFilter.LengthFilter(60))
            setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
        }
        val wrapper = android.widget.FrameLayout(this).apply {
            setPadding((20 * d).toInt(), (4 * d).toInt(), (20 * d).toInt(), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("${item.name} · 私人备注")
            .setView(wrapper)
            .setPositiveButton("保存") { _, _ ->
                Notes.set(this, meta?.semesterId ?: "", item.name, input.text.toString())
                buildTodayForSelected()
                toast("备注已保存")
            }
            .setNeutralButton("删除") { _, _ ->
                Notes.remove(this, meta?.semesterId ?: "", item.name)
                buildTodayForSelected()
                toast("备注已删除")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---------------- 当日课表 ----------------

    private var dayOffset = 0
    private var nextOccurrence: Occurrence? = null
    private var countdownJob: kotlinx.coroutines.Job? = null
    private var lastDataError: String? = null
    private val freshWeeks = HashSet<Int>()
    private var lastProgressMinute = -1

    private fun dateAtOffset(offset: Int): Date =
        Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, offset) }.time

    private fun weekdayOf(date: Date): Int =
        when (Calendar.getInstance().apply { time = date }.get(Calendar.DAY_OF_WEEK)) {
            Calendar.MONDAY -> 1; Calendar.TUESDAY -> 2; Calendar.WEDNESDAY -> 3
            Calendar.THURSDAY -> 4; Calendar.FRIDAY -> 5; Calendar.SATURDAY -> 6
            Calendar.SUNDAY -> 7; else -> 1
        }

    private fun dayName(offset: Int) = when (offset) {
        0 -> "今天"
        1 -> "明天"
        else -> "后天"
    }

    private fun fullDateLabel(date: Date): String {
        val c = Calendar.getInstance().apply { time = date }
        return "${c.get(Calendar.MONTH) + 1}月${c.get(Calendar.DAY_OF_MONTH)}日 " +
                "周${"一二三四五六日"[weekdayOf(date) - 1]}"
    }

    private fun dateStrOf(date: Date): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(date)

    private fun relativeDay(dateStr: String): String {
        val today = dateStrOf(Date())
        return when (dateStr) {
            today -> "今天"
            Dates.shift(today, 1) -> "明天"
            Dates.shift(today, 2) -> "后天"
            else -> Dates.short(dateStr)
        }
    }

    private fun millisAt(dateStr: String, hhmm: String): Long? = runCatching {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).parse("$dateStr $hhmm")?.time
    }.getOrNull()

    private fun buildToday(d: TimetableData?) {
        updateDataStatus()
        updateNextCard()
        updateTodayProgress()
        updateTomorrowSummary()
        renderDayList(d)
        NextClassWidgetProvider.refresh(this)
    }

    private fun buildTodayForSelected() {
        val w = weekFor(dateAtOffset(dayOffset))
        val d = dataForWeek(w)
        if (d != null) buildToday(d) else refreshToday()
    }

    /**
     * 2.0：先把这一天的节点全部画出来，画完再统一做错峰入场。
     * 切「今天 / 明天 / 后天」时课程行会依次浮上来，而不是整块突然替换。
     */
    private fun renderDayList(d: TimetableData?) {
        pendingReveal.clear()
        renderDayListBody(d)
        Motion.stagger(pendingReveal)
    }

    /** 只画选中那一天的列表和顶部日期 */
    private fun renderDayListBody(d: TimetableData?) {
        val date = dateAtOffset(dayOffset)
        val weekday = weekdayOf(date)
        val dateStr = dateStrOf(date)

        pageToday.findViewById<TextView>(R.id.tvTodayDate).text = fullDateLabel(date)
        val doy = SimpleDateFormat("D", Locale.CHINA).format(date).toIntOrNull() ?: 0
        pageToday.findViewById<TextView>(R.id.tvTodayQuote).text = when {
            dayOffset == 0 -> quotes[doy % quotes.size]
            dayOffset == 1 -> "提前看看明天，准备更从容"
            else -> "再往后看一天，心里有数"
        }

        renderDayTabs()

        val list = pageToday.findViewById<LinearLayout>(R.id.todayList)
        list.removeAllViews()

        if (d == null) {
            addEmptyState(
                list,
                "本周课表尚未加载",
                "点右上角刷新；这里不会把“没加载出来”当成“没课”"
            )
            return
        }

        val dayItems = d.items.filter { it.day == weekday }
        if (dayItems.isEmpty()) {
            val first = TimetableSpec.periods.firstOrNull()?.start ?: "08:20"
            val last = TimetableSpec.periods.lastOrNull()?.end ?: "21:00"
            val n = nextOccurrence
            val sub = if (n != null && n.date != dateStr) {
                "下一节：${relativeDay(n.date)} ${n.course.startTime}｜${n.course.name}｜${shortLoc(n.course.location)}"
            } else if (dayOffset < 2) {
                "$first–$last 都是空闲，可以提前看看后面几天"
            } else {
                "$first–$last 都是空闲，好好休息准备下一周"
            }
            addEmptyState(list, "${dayName(dayOffset)}没有课", sub)
            return
        }

        val slots = arrayOfNulls<CourseItem>(TimetableSpec.count + 1)
        for (c in dayItems) {
            val (f, t) = TimetableSpec.span(c.startTime, c.endTime)
            for (p in f..t) if (p in 1..TimetableSpec.count) slots[p] = c
        }
        val colors = CourseColors.assign(this, d.items.map { it.name })

        val n = TimetableSpec.count
        addSection(list, "上午课程")
        addRange(list, 1, minOf(TimetableSpec.breakAfter, n), slots, colors, dateStr)
        if (n > TimetableSpec.breakAfter) {
            addSection(list, "下午课程")
            addRange(list, TimetableSpec.breakAfter + 1, minOf(8, n), slots, colors, dateStr)
        }
        if (n > 8) {
            addSection(list, "晚上课程")
            addRange(list, 9, n, slots, colors, dateStr)
        }
    }

    // ---------------- 下一节课 ----------------

    private fun dataForWeek(w: Int): TimetableData? =
        cache[w] ?: meta?.let { api.cachedWeek(it, w) }?.also { cache[w] = it }

    private fun findNextOccurrence(): Occurrence? {
        val now = System.currentTimeMillis()
        for (offset in 0..13) {
            val date = dateAtOffset(offset)
            val dateStr = dateStrOf(date)
            val week = weekFor(date)
            val data = dataForWeek(week) ?: return null
            val items = data.items
                .filter { it.day == weekdayOf(date) }
                .sortedBy { it.startTime }
            for (c in items) {
                val s = millisAt(dateStr, c.startTime) ?: continue
                val e = millisAt(dateStr, c.endTime) ?: continue
                if (e > now) return Occurrence(dateStr, week, c, s, e)
            }
        }
        return null
    }

    private fun twoDigits(v: Int) = String.format(Locale.CHINA, "%02d", v)

    private fun durationText(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val days = total / 86400
        val hours = (total % 86400) / 3600
        val minutes = (total % 3600) / 60
        val seconds = total % 60
        return when {
            days > 0 -> "$days 天 ${twoDigits(hours.toInt())} 小时 ${twoDigits(minutes.toInt())} 分 ${twoDigits(seconds.toInt())} 秒"
            hours > 0 -> "$hours 小时 ${twoDigits(minutes.toInt())} 分 ${twoDigits(seconds.toInt())} 秒"
            else -> "${twoDigits(minutes.toInt())} 分 ${twoDigits(seconds.toInt())} 秒"
        }
    }

    private fun countdownLabel(n: Occurrence, now: Long): String = when {
        now < n.startMillis -> "还有 ${durationText(n.startMillis - now)}"
        now < n.endMillis -> "进行中 · 还剩 ${durationText(n.endMillis - now)}"
        else -> "已结束"
    }

    private fun updateNextCard() {
        val n = findNextOccurrence()
        nextOccurrence = n

        val label = pageToday.findViewById<TextView>(R.id.tvNextLabel)
        val name = pageToday.findViewById<TextView>(R.id.tvNextName)
        val day = pageToday.findViewById<TextView>(R.id.tvNextDay)
        val time = pageToday.findViewById<TextView>(R.id.tvNextTime)
        val place = pageToday.findViewById<TextView>(R.id.tvNextPlace)
        val countdown = pageToday.findViewById<TextView>(R.id.tvNextCountdown)

        if (n == null) {
            label.text = "下一节课"
            name.text = "暂未查询到后续课程"
            day.text = ""
            time.text = "可能课表还没加载完，或已到学期末尾"
            time.setTextColor(ThemeUtil.color(this, R.color.text_dim))
            place.text = ""
            countdown.text = "—"
            return
        }

        val now = System.currentTimeMillis()
        label.text = if (now in n.startMillis until n.endMillis) "正在上课" else "下一节课"
        val (f, t) = TimetableSpec.span(n.course.startTime, n.course.endTime)
        // 只有真的换了一门课才浮入；同一节课的刷新不晃
        if (name.text.toString() != n.course.name) {
            name.text = n.course.name
            Motion.reveal(name, dy = 6f, dur = 210)
        }
        day.text = "${relativeDay(n.date)} · ${Dates.short(n.date)} 周${"一二三四五六日"[weekdayOf(dateAtParse(n.date)) - 1]}"
        time.text = "${n.course.startTime}–${n.course.endTime} · ${TimetableSpec.labelFor(f, t)}"
        time.setTextColor(ThemeUtil.color(this@MainActivity, R.color.text))
        place.text = listOfNotNull(
            n.course.location.ifBlank { null },
            n.course.teacher.ifBlank { null }
        ).joinToString(" · ")
        countdown.text = countdownLabel(n, now)
    }

    private fun dateAtParse(dateStr: String): Date =
        runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).parse(dateStr) }.getOrNull() ?: Date()

    private fun tickCountdown() {
        val n = nextOccurrence ?: return
        val now = System.currentTimeMillis()
        if (now >= n.endMillis) {
            updateNextCard()
            updateTodayProgress()
            return
        }
        pageToday.findViewById<TextView>(R.id.tvNextCountdown).text = countdownLabel(n, now)

        val minute = (now / 60000).toInt()
        if (minute != lastProgressMinute) {
            lastProgressMinute = minute
            // 秒数每秒换字，只在跨分钟时点亮一次：看得出在走，又不闪
            Motion.pulse(pageToday.findViewById(R.id.tvNextCountdown), low = 0.42f, dur = 260)
            // 跨天只发生在分钟边界，放到这里检查，避免每秒都 new 日期对象做格式化
            val todayStr = dateStrOf(Date())
            if (todayStr != lastTodayDate) {
                lastTodayDate = todayStr
                dayOffset = 0
                refreshToday()
                return
            }
            updateTodayProgress()
        }
    }

    private fun startCountdown() {
        if (countdownJob?.isActive == true) return
        countdownJob = lifecycleScope.launch {
            while (isActive) {
                tickCountdown()
                kotlinx.coroutines.delay(1000)
            }
        }
    }

    private fun stopCountdown() {
        countdownJob?.cancel()
        countdownJob = null
    }

    // ---------------- 今日进度 / 明天摘要 ----------------

    private fun updateTodayProgress() {
        val week = weekFor(dateAtOffset(0))
        val data = cache[week]
        val progress = pageToday.findViewById<TextView>(R.id.tvProgress)
        val sub = pageToday.findViewById<TextView>(R.id.tvProgressSub)

        if (data == null) {
            progress.text = "今日进度待加载"
            sub.text = "本周课表尚未加载，刷新后再看"
            return
        }

        val items = data.items.filter { it.day == weekdayOf(dateAtOffset(0)) }
        val total = periodCount(items)
        val now = System.currentTimeMillis()
        val today = dateStrOf(Date())

        val completed = items.sumOf { c ->
            val (f, t) = TimetableSpec.span(c.startTime, c.endTime)
            val end = millisAt(today, c.endTime) ?: 0L
            if (end <= now) (t - f + 1).coerceAtLeast(1) else 0
        }
        progress.text = if (total == 0) "今日 0 节课" else "今日已完成 $completed/$total 节"

        val ongoing = items.firstOrNull {
            val s = millisAt(today, it.startTime) ?: 0L
            val e = millisAt(today, it.endTime) ?: 0L
            now in s until e
        }
        val later = items
            .mapNotNull { c ->
                val s = millisAt(today, c.startTime) ?: return@mapNotNull null
                if (s > now) s to c else null
            }
            .minByOrNull { it.first }

        sub.text = when {
            ongoing != null -> "进行中：${ongoing.name} · ${ongoing.endTime} 下课"
            total == 0 -> "今天没有课"
            later != null -> "下一节：${later.second.startTime} ${later.second.name}"
            else -> "今天的课已全部结束"
        }
    }

    private fun updateTomorrowSummary() {
        val tomorrow = dateAtOffset(1)
        val week = weekFor(tomorrow)
        val data = dataForWeek(week)
        val title = pageToday.findViewById<TextView>(R.id.tvTomorrowTitle)
        val sub = pageToday.findViewById<TextView>(R.id.tvTomorrowSub)

        if (data == null) {
            title.text = "明天课表待加载"
            sub.text = "点右上角刷新，或稍后再试"
            return
        }

        val items = data.items
            .filter { it.day == weekdayOf(tomorrow) }
            .sortedBy { it.startTime }
        val count = periodCount(items)

        if (count == 0) {
            title.text = "明天没课"
            sub.text = "可以睡个懒觉，也可以提前看看后天"
            return
        }

        title.text = "明天"
        sub.text = items.map { it.name }.distinct().joinToString("、")
    }

    private fun updateDataStatus() {
        val tv = pageToday.findViewById<TextView>(R.id.tvDataStatus)
        val ts = Cache.lastUpdate(this)
        val time = if (ts > 0) SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(ts)) else ""
        val week = weekFor(dateAtOffset(dayOffset))
        val hasData = dataForWeek(week) != null
        val fresh = freshWeeks.contains(week)

        if (offlineMode) {
            tv.text = "离线模式 · 本地课表" + if (time.isNotEmpty()) " · $time" else ""
            tv.setTextColor(ThemeUtil.color(this, R.color.text_dim))
            return
        }

        tv.text = when {
            lastDataError != null -> if (hasData) "$lastDataError · 显示缓存${if (time.isNotEmpty()) " $time" else ""}" else lastDataError
            !hasData -> "本周课表尚未加载"
            ts <= 0 -> "课表尚未更新"
            else -> "课表更新于 $time" + if (!fresh) " · 缓存" else ""
        }
        tv.setTextColor(
            if (lastDataError != null) ThemeUtil.color(this, R.color.danger)
            else ThemeUtil.color(this, R.color.text_faint)
        )
    }

    /** 今天/明天/后天三个切换块，带上当天课程节数 */
    private fun renderDayTabs() {
        val bar = pageToday.findViewById<LinearLayout>(R.id.dayTabs)
        bar.removeAllViews()
        val d = resources.displayMetrics.density

        for (i in 0..2) {
            val date = dateAtOffset(i)
            val selected = i == dayOffset

            val tab = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER
                setBackgroundResource(if (selected) R.drawable.bg_day_tab_on else R.drawable.bg_day_tab_off)
                isClickable = true
                isFocusable = true
                setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt())
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginStart = if (i == 0) 0 else (5 * d).toInt()
                    marginEnd = if (i == 2) 0 else (5 * d).toInt()
                }
            }

            val weekData = dataForWeek(weekFor(date))
            val count = weekData?.items
                ?.filter { it.day == weekdayOf(date) }
                ?.let { periodCount(it) }

            val title = TextView(this).apply {
                text = when {
                    count == null -> dayName(i)
                    count == 0 -> "${dayName(i)} 无课"
                    else -> "${dayName(i)} ${count}节"
                }
                textSize = 13f
                setTextColor(if (selected) ThemeUtil.color(context, R.color.on_accent) else ThemeUtil.color(context, R.color.text_dim))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                gravity = android.view.Gravity.CENTER
                isSingleLine = true
            }
            val sub = TextView(this).apply {
                text = buildString {
                    append("${Calendar.getInstance().apply { time = date }.get(Calendar.MONTH) + 1}/")
                    append(Calendar.getInstance().apply { time = date }.get(Calendar.DAY_OF_MONTH))
                    append(" 周${"一二三四五六日"[weekdayOf(date) - 1]}")
                }
                textSize = 10f
                setTextColor(if (selected) ThemeUtil.color(context, R.color.tab_selected_sub) else ThemeUtil.color(context, R.color.text_faint))
                gravity = android.view.Gravity.CENTER
                setPadding(0, (1 * d).toInt(), 0, 0)
                isSingleLine = true
            }

            tab.addView(title)
            tab.addView(sub)
            tab.setOnClickListener {
                if (dayOffset == i) return@setOnClickListener
                dayOffset = i
                renderDayTabs()
                buildTodayForSelected()
                pageToday.findViewById<ScrollView>(R.id.todayScroll).smoothScrollTo(0, 0)
            }
            bar.addView(tab)
        }
        // 切今天/明天/后天时，三个胶囊整体轻轻浮一下，和下面的列表错峰呼应
        Motion.reveal(bar, dy = 5f, dur = 190)
    }

    private fun periodCount(items: List<CourseItem>): Int =
        items.sumOf {
            val (f, t) = TimetableSpec.span(it.startTime, it.endTime)
            (t - f + 1).coerceAtLeast(1)
        }

    private fun addEmptyState(parent: LinearLayout, title: String, sub: String) {
        val d = resources.displayMetrics.density
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            setBackgroundResource(R.drawable.bg_card_soft)
            setPadding((24 * d).toInt(), (30 * d).toInt(), (24 * d).toInt(), (30 * d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * d).toInt() }
        }
        card.addView(TextView(this).apply {
            text = title
            textSize = 18f
            setTextColor(ThemeUtil.color(context, R.color.text))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = android.view.Gravity.CENTER
        })
        card.addView(TextView(this).apply {
            text = sub
            textSize = 12f
            setTextColor(ThemeUtil.color(context, R.color.text_dim))
            gravity = android.view.Gravity.CENTER
            setPadding(0, (8 * d).toInt(), 0, 0)
        })
        parent.addView(card)
        pendingReveal.add(card)
    }

    /**
     * 某一天属于第几周。
     * 不信任服务器的 nowWeek（它会被每次课表请求改写成"你请求的那一周"），
     * 而是拿任意一份已缓存课表的真实日期当锚点，按天数差推算。
     */
    private fun weekFor(date: Date): Int {
        val m = meta ?: return week
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        // 优先用任意一份缓存课表的真实日期当锚点
        cache.entries.minByOrNull { it.key }?.let { (w, d) ->
            d.dates.firstOrNull()?.let { monday ->
                runCatching {
                    val a = fmt.parse(monday)!!.time
                    val t = fmt.parse(fmt.format(date))!!.time
                    val days = Math.floorDiv(t - a, 86400000L).toInt()
                    return (w + Math.floorDiv(days, 7)).coerceIn(1, m.maxWeek)
                }
            }
        }
        // 清空内存缓存（例如刚调完课）时，用校历第 1 周周一重新算
        if (m.startMonday.isNotBlank()) {
            runCatching {
                val a = fmt.parse(m.startMonday)!!.time
                val t = fmt.parse(fmt.format(date))!!.time
                val days = Math.floorDiv(t - a, 86400000L)
                return (1 + Math.floorDiv(days, 7)).toInt().coerceIn(1, m.maxWeek)
            }
        }
        return m.nowWeek
    }

    private fun targetWeekForToday(): Int = weekFor(Date())

    private fun refreshToday() {
        val m = meta ?: return
        if (offlineMode) {
            val w = weekFor(dateAtOffset(dayOffset))
            buildToday(dataForWeek(w) ?: dataForWeek(m.nowWeek))
            return
        }
        lifecycleScope.launch {
            var error: String? = null
            var attempt = 0

            // 只准备"本周 + 下周"，足够覆盖下一节课和近三日，不扫整个学期
            while (attempt < 3) {
                val current = weekFor(dateAtOffset(0))
                val next = (current + 1).coerceAtMost(m.maxWeek)
                val need = listOf(current, next).distinct().filter { cache[it] == null }
                if (need.isEmpty()) break

                var failed = false
                for (w in need) {
                    runCatching { api.fetchWeek(m, w) }
                        .onSuccess {
                            cache[w] = it
                            freshWeeks.add(w)
                        }
                        .onFailure {
                            failed = true
                            if (error == null) error = friendly(it as? Exception ?: Exception(it))
                        }
                }
                if (failed) break
                attempt++
            }

            lastDataError = error
            buildToday(cache[weekFor(dateAtOffset(dayOffset))])
        }
    }

    private fun addSection(parent: LinearLayout, title: String) {
        val tv = TextView(this)
        tv.text = title
        tv.setTextColor(ThemeUtil.color(this, R.color.text_dim))
        tv.textSize = 12f
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = (22 * resources.displayMetrics.density).toInt()
        lp.bottomMargin = (6 * resources.displayMetrics.density).toInt()
        tv.layoutParams = lp
        parent.addView(tv)
        pendingReveal.add(tv)
    }

    private fun addRange(
        parent: LinearLayout, from: Int, to: Int,
        slots: Array<CourseItem?>, colors: Map<String, Int>,
        dateStr: String
    ) {
        var p = from
        while (p <= to) {
            val c = slots[p]
            var end = p
            while (end + 1 <= to && slots[end + 1] == c) end++
            addRow(parent, p, end, c, colors, dateStr)
            p = end + 1
        }
    }

    private fun addRow(
        parent: LinearLayout, from: Int, to: Int,
        c: CourseItem?, colors: Map<String, Int>,
        dateStr: String
    ) {
        val row = layoutInflater.inflate(R.layout.item_today, parent, false)
        val tvStart = row.findViewById<TextView>(R.id.rowStart)
        val tvEnd = row.findViewById<TextView>(R.id.rowEnd)
        val tvName = row.findViewById<TextView>(R.id.rowName)
        val tvSub = row.findViewById<TextView>(R.id.rowSub)
        val tvStatus = row.findViewById<TextView>(R.id.rowStatus)
        val bar = row.findViewById<View>(R.id.rowBar)
        val bell = row.findViewById<ImageView>(R.id.rowBell)
        val tvNote = row.findViewById<TextView>(R.id.rowNote)

        tvStart.text = TimetableSpec.periods[from - 1].start
        tvEnd.text = TimetableSpec.periods[to - 1].end

        if (c == null) {
            tvName.text = "空闲"
            tvName.setTextColor(ThemeUtil.color(this, R.color.text_faint))
            tvSub.text = TimetableSpec.labelFor(from, to)
            tvStatus.text = ""
            bar.setBackgroundColor(ThemeUtil.color(this, R.color.line))
            bell.visibility = View.GONE
            tvNote.visibility = View.GONE
        } else {
            tvName.text = c.name
            tvName.setTextColor(ThemeUtil.color(this@MainActivity, R.color.text))
            tvSub.text = "${TimetableSpec.labelFor(from, to)} | ${shortLoc(c.location)} | ${c.teacher}"
            tvStatus.text = statusText(c, dateStr)
            bar.setBackgroundColor(CourseColors.accentOf(c.name, colors))
            bell.visibility = View.VISIBLE
            bindBell(bell, c, dateStr)
            val note = Notes.get(this, meta?.semesterId ?: "", c.name)
            if (note.isBlank()) {
                tvNote.visibility = View.GONE
            } else {
                tvNote.visibility = View.VISIBLE
                tvNote.text = "备注：$note"
            }
            row.setOnClickListener { showDetail(c) }
        }
        parent.addView(row)
        pendingReveal.add(row)
        // 空闲行不可点，就不挂按压反馈，免得多一次点击判定
        if (c != null) Motion.pressable(row, 0.982f)
    }

    private fun shortLoc(loc: String): String {
        val m = Regex("^([\\u4e00-\\u9fa5A-Za-z]*\\d*[-]{1,2}\\d+[A-Za-z]?)").find(loc)
        return m?.groupValues?.get(1)?.replace("--", "-") ?: loc
    }

    private fun statusText(c: CourseItem, dateStr: String): String {
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())
        if (dateStr != today) return if (dateStr < today) "已结束" else "未开始"
        val now = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date())
        return when {
            now > c.endTime -> "已结束"
            now >= c.startTime -> "进行中"
            else -> "未开始"
        }
    }

    private fun bindBell(bell: ImageView, c: CourseItem, date: String) {
        val key = Reminders.key(date, c)
        val on = Reminders.isOn(this, key)
        bell.setImageResource(if (on) R.drawable.ic_bell_on else R.drawable.ic_bell_off)
        bell.setColorFilter(if (on) ThemeUtil.color(this, R.color.bell_on) else ThemeUtil.color(this, R.color.text_faint))
        bell.setOnClickListener {
            if (Reminders.isOn(this, key)) {
                Reminders.setOn(this, key, false)
                Reminders.cancel(this, key)
                bell.setImageResource(R.drawable.ic_bell_off)
                bell.setColorFilter(ThemeUtil.color(this, R.color.text_faint))
                toast("已关闭提醒")
            } else {
                enableReminder(bell, c, date, key)
            }
        }
    }

    private data class PendingReminder(
        val bell: ImageView?,
        val course: CourseItem,
        val date: String,
        val key: String
    )

    /** 正在等通知权限的那次铃铛点击；拿到权限后自动补上，不用再点一次 */
    private var pendingReminder: PendingReminder? = null

    private fun enableReminder(bell: ImageView?, c: CourseItem, date: String, key: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingReminder = PendingReminder(bell, c, date, key)
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
            toast("请先允许通知，允许后会自动开好提醒")
            return
        }
        var lead = ReminderPrefs.leadFor(this, c.name)
        if (lead < 0) {
            // 旧版本曾把这门课设为"不提醒"，而那个设置入口已移除；
            // 这里自动恢复为跟随默认提前时间，避免铃铛永远点不开。
            ReminderPrefs.setCourseLead(this, c.name, -2)
            lead = ReminderPrefs.leadFor(this, c.name)
        }
        val trigger = triggerTime(date, c.startTime, lead)
        if (trigger == null) {
            toast("这节课已经开始了，来不及提醒")
            return
        }
        Reminders.setOn(this, key, true)
        Reminders.schedule(
            this, key, trigger,
            if (lead == 0) "马上上课：${c.name}" else "$lead 分钟后上课：${c.name}",
            "${c.startTime} 在 ${c.location}，老师：${c.teacher}"
        )
        bell?.setImageResource(R.drawable.ic_bell_on)
        bell?.setColorFilter(ThemeUtil.color(this, R.color.bell_on))
        toast("已设置：${ReminderPrefs.label(lead)}")
        // 精确闹钟权限没给时，提醒只能按"大概时间"投递，提示一次免得以为没生效
        if (Build.VERSION.SDK_INT >= 31) {
            val am = getSystemService(android.app.AlarmManager::class.java)
            if (am != null && !am.canScheduleExactAlarms()) {
                toast("建议开启「闹钟和提醒」权限，否则提醒可能不准点")
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 1001) return
        val p = pendingReminder ?: return
        pendingReminder = null
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            // 刚拿到通知权限，直接把刚才点的那节课排好，不用用户再点一次
            enableReminder(p.bell, p.course, p.date, p.key)
        } else {
            toast("没有通知权限，提醒弹不出来；去系统设置里打开后再点铃铛")
        }
    }

    private fun triggerTime(date: String, start: String, leadMinutes: Int): Long? {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
        val t = runCatching { fmt.parse("$date $start")!!.time }.getOrNull() ?: return null
        val at = t - leadMinutes * 60_000L
        return if (at > System.currentTimeMillis() + 5000) at else null
    }

    // ---------------- 个人信息 ----------------

    private fun loadProfile() {
        if (!api.hasSession()) {
            setupOfflineProfile()
            return
        }
        lifecycleScope.launch {
            val hint = pageProfile.findViewById<TextView>(R.id.tvProfileHint)
            try {
                val p = api.fetchProfile()
                pageProfile.findViewById<TextView>(R.id.tvAvatar).text = p.name.take(1)
                pageProfile.findViewById<TextView>(R.id.tvName).text = p.name
                pageProfile.findViewById<TextView>(R.id.tvStudentId).text = "学号 ${p.studentId}"
                pageProfile.findViewById<TextView>(R.id.tvClass).text = "班级　${p.className}"
                pageProfile.findViewById<TextView>(R.id.tvMajor).text = "专业　${p.major}"
                pageProfile.findViewById<TextView>(R.id.tvAcademy).text = "学院　${p.academy}"
                pageProfile.findViewById<TextView>(R.id.tvGrade).text =
                    if (p.grade == "—") "年级　—" else "年级　${p.grade} 级"

                val missing = listOf(p.className, p.major, p.academy, p.grade).any { it == "—" }
                hint.text = if (missing) "班级等资料没抓全，点这里重新抓取" else ""
                hint.setOnClickListener { if (missing) loadProfile() }
            } catch (e: Exception) {
                hint.text = "资料加载失败：${friendly(e)}"
            }
        }
    }

    private fun pickTheme() {
        val modes = arrayOf(ThemePrefs.FOLLOW, ThemePrefs.LIGHT, ThemePrefs.DARK)
        val labels = arrayOf("跟随系统", "浅色", "深色")
        val current = modes.indexOf(ThemePrefs.mode(this))
        AlertDialog.Builder(this)
            .setTitle("外观")
            .setSingleChoiceItems(labels, if (current >= 0) current else 0) { d, which ->
                d.dismiss()
                ThemePrefs.setMode(this, modes[which])
                // AppCompat 会自动重建 Activity，这里不需要手动刷新
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showAbout() {
        val version = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull() ?: "1.9.4"
        AlertDialog.Builder(this)
            .setTitle("关于广生态课表")
            .setMessage(
                "版本 $version\n\n" +
                        "这是一个只做课表的本地工具：查看下一节课、今日/本周课表、桌面小组件，可选导入系统日历。\n\n" +
                        "课表只保存在本机，账号密码用 Android Keystore 加密；不会上传到学校教务以外的服务器。\n\n" +
                        "这一版已经精简掉复杂的高级设置，只保留常用的入口。\n\n" +
                        "界面基于开源项目 Yurizz/school-timetable-bootstrap（MIT 许可）改造。\n\n" +
                        "本应用与广东生态工程职业学院官方无关。"
            )
            .setPositiveButton("知道了", null)
            .show()
    }

    private fun showWidgetHelp() {
        AlertDialog.Builder(this)
            .setTitle("添加桌面小组件")
            .setMessage(
                "1. 长按桌面空白处（或双指捏合），选择「小部件 / 窗口小工具」。\n" +
                        "2. 找到「广生态课表」，把「下一节课与上课倒计时」拖到桌面。\n\n" +
                        "小组件显示下一节课、时间教室和实时倒计时，点右上角可手动刷新，点卡片打开 App。\n\n" +
                        "数据来自 App 已缓存的课表，先在 App 里登录更新一次课表。若小组件长期不更新，请在系统设置中允许本 App 后台运行 / 自启动。"
            )
            .setPositiveButton("知道了", null)
            .show()
    }

    private fun confirmClearCred() {
        if (!Creds.hasSaved(this)) {
            toast("本机没有保存的账号密码")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("清除保存的账号密码？")
            .setMessage("将删除本机保存的学号和密码，下次打开需要重新输入。当前登录状态不受影响。")
            .setNegativeButton("取消", null)
            .setPositiveButton("清除") { _, _ ->
                Creds.clearCredentials(this)
                toast("已清除本机保存的账号密码")
            }
            .show()
    }

    private fun setupOfflineProfile() {
        pageProfile.findViewById<TextView>(R.id.tvAvatar).text = "离"
        pageProfile.findViewById<TextView>(R.id.tvName).text = "离线课表"
        pageProfile.findViewById<TextView>(R.id.tvStudentId).text = "未登录 · 读取本地缓存"
        pageProfile.findViewById<TextView>(R.id.tvClass).text = "当前没有教务会话"
        pageProfile.findViewById<TextView>(R.id.tvMajor).text = "课表、备注仍可查看"
        pageProfile.findViewById<TextView>(R.id.tvAcademy).text = "小组件也会继续显示"
        pageProfile.findViewById<TextView>(R.id.tvGrade).text = ""
        pageProfile.findViewById<TextView>(R.id.tvProfileHint).text = "登录后可同步教务最新课表；退出登录不会删除本地课表。"
        pageProfile.findViewById<TextView>(R.id.btnLogout).text = "登录并同步"
    }

    private fun reloadLocalChanges() {
        val m = api.cachedMeta() ?: return
        meta = m
        cache.clear()
        val selectedWeek = weekFor(dateAtOffset(dayOffset))
        if (!userPickedWeek) week = selectedWeek
        val selected = dataForWeek(selectedWeek)
        val current = api.cachedWeek(m, week) ?: selected
        if (current != null) {
            cache[week] = current
            renderWeek(current)
            buildToday(selected ?: current)
        } else {
            showWeek()
        }
        NextClassWidgetProvider.refresh(this)
    }

    private fun confirmClearCache() {
        AlertDialog.Builder(this)
            .setTitle("清除本地课表？")
            .setMessage("会删除本机缓存的课表、整学期原始数据和备注展示所依赖的节次信息，不影响系统日历里已导入的日程。下次登录后可重新拉取。")
            .setNegativeButton("取消", null)
            .setPositiveButton("清除") { _, _ ->
                Cache.clearAll(this)
                cache.clear()
                NextClassWidgetProvider.refresh(this)
                toast("本地课表已清除")
                if (offlineMode) backToLogin()
            }
            .show()
    }

    private fun confirmLogout() {
        AlertDialog.Builder(this)
            .setTitle("退出登录")
            .setMessage("会清除登录会话和本机保存的账号密码，但会保留本地课表，之后仍可离线查看。确定吗？")
            .setPositiveButton("退出") { _, _ ->
                api.reset()
                Creds.clearCredentials(this)
                backToLogin()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun backToLogin() {
        startActivity(Intent(this, LoginActivity::class.java))
        finish()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
