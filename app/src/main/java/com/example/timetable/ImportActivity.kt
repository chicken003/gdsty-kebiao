package com.example.timetable

import android.Manifest
import android.app.DatePickerDialog
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 导入系统日历：
 * 选日期范围 -> 预览条数 -> 二次确认 -> 批量写入；
 * 删除只删带 [CalendarSync.MARK] 标记的日程。
 */
class ImportActivity : AppCompatActivity() {

    companion object {
        private const val REQ_CALENDAR = 2001
    }

    private val api by lazy { TimetableApi(this) }
    private val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)

    private var meta: Meta? = null
    private var fromDate: String = ""
    private var toDate: String = ""
    private var occurrences: List<Occurrence> = emptyList()
    private var calendars: List<CalendarSync.CalendarInfo> = emptyList()
    private var selected: CalendarSync.CalendarInfo? = null
    private var busy = false

    private lateinit var tvStart: TextView
    private lateinit var tvEnd: TextView
    private lateinit var tvCalendar: TextView
    private lateinit var tvPreview: TextView
    private lateinit var tvStatus: TextView
    private lateinit var progress: ProgressBar
    private lateinit var btnImport: TextView
    private lateinit var btnDelete: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_import)
        ThemeUtil.applySystemBars(this)

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        tvStart = findViewById(R.id.tvStart)
        tvEnd = findViewById(R.id.tvEnd)
        tvCalendar = findViewById(R.id.tvCalendar)
        tvPreview = findViewById(R.id.tvPreview)
        tvStatus = findViewById(R.id.tvStatus)
        progress = findViewById(R.id.progress)
        btnImport = findViewById(R.id.btnImport)
        btnDelete = findViewById(R.id.btnDelete)

        findViewById<View>(R.id.rowStart).setOnClickListener { pickDate(true) }
        findViewById<View>(R.id.rowEnd).setOnClickListener { pickDate(false) }
        findViewById<View>(R.id.rowCalendar).setOnClickListener { pickCalendar() }
        btnImport.setOnClickListener { confirmImport() }
        btnDelete.setOnClickListener { confirmDelete() }

        setImportEnabled(false)
        tvPreview.text = "正在读取课表…"

        meta = api.cachedMeta()
        if (meta == null) {
            tvPreview.text = "还没有课表数据，请先在首页刷新一次课表再回来。"
            return
        }
        setupDefaultRange()
        renderDates()

        if (CalendarSync.hasPermission(this)) {
            loadCalendars()
            refreshPreview()
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR),
                REQ_CALENDAR
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_CALENDAR) return
        if (CalendarSync.hasPermission(this)) {
            loadCalendars()
            refreshPreview()
        } else {
            tvPreview.text = "没有日历权限，无法写入系统日历。"
            tvStatus.text = "可以在系统设置里给「广生态课表」开启日历权限后重试。"
        }
    }

    // ---------------- 日期 ----------------

    private fun setupDefaultRange() {
        val m = meta ?: return
        val today = fmt.format(Date())
        fromDate = today

        val semesterEnd = if (m.startMonday.isNotBlank()) {
            Dates.shift(m.startMonday, m.maxWeek * 7 - 1)
        } else {
            Dates.shift(today, 28)
        }
        // 默认给四周，够看“后面几天”，又不至于一次写太多
        val fourWeeks = Dates.shift(today, 28)
        toDate = if (fourWeeks < semesterEnd) fourWeeks else semesterEnd
        if (toDate < fromDate) toDate = Dates.shift(fromDate, 7)
    }

    private fun renderDates() {
        tvStart.text = fromDate
        tvEnd.text = toDate
    }

    private fun pickDate(isStart: Boolean) {
        val base = runCatching { fmt.parse(if (isStart) fromDate else toDate) }.getOrNull() ?: Date()
        val c = Calendar.getInstance().apply { time = base }
        val dialog = DatePickerDialog(
            this,
            { _, y, m, d ->
                val picked = String.format(Locale.CHINA, "%04d-%02d-%02d", y, m + 1, d)
                if (isStart) {
                    fromDate = picked
                    if (toDate < fromDate) toDate = Dates.shift(fromDate, 7)
                } else {
                    toDate = picked
                    if (toDate < fromDate) fromDate = toDate
                }
                renderDates()
                refreshPreview()
            },
            c.get(Calendar.YEAR),
            c.get(Calendar.MONTH),
            c.get(Calendar.DAY_OF_MONTH)
        )
        dialog.show()
    }

    private fun refreshPreview() {
        val m = meta ?: return
        if (fromDate.isBlank() || toDate.isBlank()) return
        occurrences = emptyList()
        setImportEnabled(false)
        tvPreview.text = "正在计算 $fromDate 至 $toDate 的课程…"
        progress.visibility = View.VISIBLE

        lifecycleScope.launch {
            val result = runCatching { api.fetchOccurrences(m, fromDate, toDate) }
            progress.visibility = View.GONE
            result.onSuccess {
                occurrences = it
                if (it.isEmpty()) {
                    tvPreview.text = "这个时间段没有课（可能是假期或课表未排到）。"
                } else {
                    tvPreview.text = "该时间段共 ${it.size} 条课程日程，将写入下面的日历。"
                }
                setImportEnabled(it.isNotEmpty() && selected != null)
            }.onFailure {
                tvPreview.text = "读取课表失败：${friendly(it)}"
            }
        }
    }

    // ---------------- 日历账户 ----------------

    private fun loadCalendars() {
        calendars = CalendarSync.writableCalendars(this)
        selected = calendars.firstOrNull { it.primary } ?: calendars.firstOrNull()
        if (selected == null) {
            tvCalendar.text = "没有可写日历"
            tvStatus.text = "系统里还没有可写入的日历账户。请先打开「日历」App 添加一个本地或邮箱账户。"
            setImportEnabled(false)
            return
        }
        renderCalendar()
    }

    private fun renderCalendar() {
        val s = selected ?: return
        tvCalendar.text = s.displayName
        if (calendars.size > 1) {
            tvStatus.text = "共 ${calendars.size} 个可写日历，点“写入日历”可以换。"
        }
    }

    private fun pickCalendar() {
        if (calendars.isEmpty()) {
            Toast.makeText(this, "没有可写入的日历", Toast.LENGTH_SHORT).show()
            return
        }
        val names = calendars.map {
            if (it.accountName.isBlank() || it.accountName == it.displayName) it.displayName
            else "${it.displayName}（${it.accountName}）"
        }.toTypedArray()
        val current = calendars.indexOfFirst { it.id == selected?.id }
        AlertDialog.Builder(this)
            .setTitle("写入哪个日历")
            .setSingleChoiceItems(names, if (current >= 0) current else 0) { d, which ->
                selected = calendars[which]
                renderCalendar()
                setImportEnabled(occurrences.isNotEmpty() && !busy)
                d.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---------------- 导入 ----------------

    private fun confirmImport() {
        if (busy) return
        val cal = selected
        if (cal == null) {
            Toast.makeText(this, "没有可写入的日历", Toast.LENGTH_SHORT).show(); return
        }
        if (occurrences.isEmpty()) {
            Toast.makeText(this, "这个时间段没有课程", Toast.LENGTH_SHORT).show(); return
        }
        if (!CalendarSync.hasPermission(this)) {
            Toast.makeText(this, "缺少日历权限", Toast.LENGTH_SHORT).show(); return
        }

        val msg = "时间段：$fromDate 至 $toDate\n" +
                "日程数量：${occurrences.size} 条\n" +
                "写入日历：${cal.displayName}\n\n" +
                "只会新增本 App 的课程日程，不会修改或删除你日历里已有的任何安排；" +
                "同一课程同一时间重复导入会自动跳过。"

        AlertDialog.Builder(this)
            .setTitle("确认导入？")
            .setMessage(msg)
            .setNegativeButton("取消", null)
            .setPositiveButton("确认导入") { _, _ -> doImport(cal) }
            .show()
    }

    private fun doImport(cal: CalendarSync.CalendarInfo) {
        busy = true
        setImportEnabled(false)
        progress.visibility = View.VISIBLE
        tvStatus.text = "正在写入日历…"

        lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val from = occurrences.first().startMillis
                    val to = occurrences.last().endMillis + 1
                    val existing = CalendarSync.existingKeys(this@ImportActivity, from, to)
                    CalendarSync.importEvents(this@ImportActivity, cal.id, occurrences, existing)
                }
            }
            busy = false
            progress.visibility = View.GONE
            setImportEnabled(occurrences.isNotEmpty())
            result.onSuccess { r ->
                val tail = if (r.failed > 0) "\n有 ${r.failed} 条写入失败，可以稍后重试。" else ""
                tvStatus.text = "完成：新增 ${r.inserted} 条，跳过重复 ${r.skipped} 条。$tail\n打开系统「日历」就能看到这些课程。"
                Toast.makeText(this@ImportActivity, "已导入 ${r.inserted} 条日程", Toast.LENGTH_SHORT).show()
            }.onFailure {
                tvStatus.text = "导入失败：${friendly(it)}"
            }
        }
    }

    // ---------------- 删除 ----------------

    private fun confirmDelete() {
        if (busy) return
        if (!CalendarSync.hasPermission(this)) {
            Toast.makeText(this, "缺少日历权限", Toast.LENGTH_SHORT).show(); return
        }
        val info = CalendarSync.deleteInfo(this)
        if (info.total == 0) {
            Toast.makeText(
                this,
                "没有找到可识别的本 App 日程；旧版导入且备注被手动改过的日程无法识别",
                Toast.LENGTH_LONG
            ).show(); return
        }

        val legacyTip = if (info.legacyOnly > 0) {
            "\n\n其中 ${info.legacyOnly} 条是旧版本导入、没有保存事件 ID 的日程，只能按「${CalendarSync.MARK}」备注标记识别；" +
                    "如果你手动改过这些日程的备注，可能无法删除。"
        } else ""

        AlertDialog.Builder(this)
            .setTitle("删除已导入的日程？")
            .setMessage("将删除本 App 导入的 ${info.total} 条课程日程（有事件 ID 的 ${info.recorded} 条）。\n\n" +
                    "不会删除你手动添加的、其他 App 写入的日程。" + legacyTip)
            .setNegativeButton("取消", null)
            .setPositiveButton("确认删除") { _, _ -> doDelete() }
            .show()
    }

    private fun doDelete() {
        busy = true
        btnDelete.isEnabled = false
        progress.visibility = View.VISIBLE
        tvStatus.text = "正在删除…"

        lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) { CalendarSync.deleteAll(this@ImportActivity) }
            }
            busy = false
            btnDelete.isEnabled = true
            progress.visibility = View.GONE
            result.onSuccess {
                tvStatus.text = "已删除 $it 条本 App 导入的日程，其他日程未受影响。"
                Toast.makeText(this@ImportActivity, "已删除 $it 条", Toast.LENGTH_SHORT).show()
            }.onFailure {
                tvStatus.text = "删除失败：${friendly(it)}"
            }
        }
    }

    // ---------------- 工具 ----------------

    private fun setImportEnabled(enabled: Boolean) {
        btnImport.isEnabled = enabled && !busy
        btnImport.alpha = if (btnImport.isEnabled) 1f else 0.45f
    }

    private fun friendly(t: Throwable): String = when (t) {
        is SessionExpiredException -> "登录已失效，请回首页重新登录后再导入"
        is LoginFailedException -> t.message ?: "读取失败"
        else -> t.message ?: t.javaClass.simpleName
    }
}
