package com.example.timetable

import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.RadioButton
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import android.widget.ArrayAdapter

/** 手动加课 / 调课 / 换教室 / 删除。 */
class CourseEditActivity : AppCompatActivity() {
    private lateinit var api: TimetableApi
    private var semesterId = ""
    private var maxWeek = 20
    private var currentWeek = 1
    private var editing = false
    private var localId = ""
    private var original: CourseItem? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeUtil.applySystemBars(this)
        setContentView(R.layout.activity_course_edit)
        api = TimetableApi(this)
        val meta = api.cachedMeta()
        if (meta == null) {
            Toast.makeText(this, "本地还没有课表，请先登录同步一次", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        semesterId = meta.semesterId
        maxWeek = meta.maxWeek.coerceAtLeast(1)
        currentWeek = intent.getIntExtra("week", meta.nowWeek).coerceIn(1, maxWeek)
        editing = intent.getBooleanExtra("editing", false)
        localId = intent.getStringExtra("localId").orEmpty()

        val name = intent.getStringExtra("name").orEmpty()
        val teacher = intent.getStringExtra("teacher").orEmpty()
        val location = intent.getStringExtra("location").orEmpty()
        val day = intent.getIntExtra("day", 1)
        val start = intent.getStringExtra("start").orEmpty()
        val end = intent.getStringExtra("end").orEmpty()
        val weeks = intent.getStringExtra("weeks").orEmpty()
        original = if (editing) CourseItem(
            name = name, teacher = teacher.ifBlank { "—" }, location = location.ifBlank { "—" },
            day = day.coerceIn(1, 7), block = "", startTime = start, endTime = end,
            weeks = parseWeeks(weeks), localId = localId
        ) else null

        findViewById<TextView>(R.id.tvEditTitle).text = if (editing) "编辑课程" else "手动加课"
        findViewById<TextView>(R.id.tvEditSub).text =
            if (editing) "保存后只改本地课表，不会改动教务系统；重新同步也不会覆盖。"
            else "用于临时调课、补课、实验课或换教室。"
        val edName = findViewById<EditText>(R.id.edName)
        val edTeacher = findViewById<EditText>(R.id.edTeacher)
        val edLocation = findViewById<EditText>(R.id.edLocation)
        val edStart = findViewById<EditText>(R.id.edStart)
        val edEnd = findViewById<EditText>(R.id.edEnd)
        val edWeeks = findViewById<EditText>(R.id.edWeeks)
        val spDay = findViewById<Spinner>(R.id.spDay)
        val rbThisWeek = findViewById<RadioButton>(R.id.rbThisWeek)
        val rbWhole = findViewById<RadioButton>(R.id.rbWhole)
        val btnDelete = findViewById<TextView>(R.id.btnDelete)

        spDay.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
        )
        spDay.setSelection((day.coerceIn(1, 7)) - 1)

        edName.setText(name)
        edTeacher.setText(teacher.takeIf { it != "—" }.orEmpty())
        edLocation.setText(location.takeIf { it != "—" }.orEmpty())
        edStart.setText(start)
        edEnd.setText(end)
        edWeeks.setText(weeks.ifBlank { "1-$maxWeek" })
        rbThisWeek.text = "仅这一次（只改第 $currentWeek 周）"
        if (!editing) {
            rbThisWeek.isChecked = false
            rbWhole.isChecked = true
        } else {
            rbWhole.isChecked = true
        }
        btnDelete.visibility = if (editing) View.VISIBLE else View.GONE

        findViewById<TextView>(R.id.btnSave).setOnClickListener {
            save(edName, edTeacher, edLocation, edStart, edEnd, edWeeks, spDay, rbThisWeek)
        }
        btnDelete.setOnClickListener { confirmDelete(rbThisWeek) }
    }

    private fun save(
        edName: EditText, edTeacher: EditText, edLocation: EditText,
        edStart: EditText, edEnd: EditText, edWeeks: EditText,
        spDay: Spinner, rbThisWeek: RadioButton
    ) {
        val name = edName.text.toString().trim()
        if (name.isEmpty()) { toast("课程名称不能为空"); return }
        val startRaw = edStart.text.toString().trim()
        val endRaw = edEnd.text.toString().trim()
        if (!validTime(startRaw) || !validTime(endRaw)) { toast("时间格式应为 08:30"); return }
        val start = normalizeTime(startRaw)
        val end = normalizeTime(endRaw)
        if (minutes(start) >= minutes(end)) { toast("结束时间要晚于开始时间"); return }
        val day = spDay.selectedItemPosition + 1
        val weeks = if (rbThisWeek.isChecked) setOf(currentWeek) else parseWeeks(edWeeks.text.toString())
        if (weeks.isEmpty()) { toast("周次格式不对，例如 1-16 或 1,3,5"); return }

        val (from, to) = TimetableSpec.span(start, end)
        val item = CourseItem(
            name = name,
            teacher = edTeacher.text.toString().trim().ifBlank { "—" },
            location = edLocation.text.toString().trim().ifBlank { "—" },
            day = day,
            block = TimetableSpec.labelFor(from, to),
            startTime = start,
            endTime = end,
            weeks = weeks
        )
        if (editing && localId.isNotBlank()) {
            LocalEdits.updateEntry(this, semesterId, localId, item, weeks)
        } else if (editing && original != null) {
            LocalEdits.replace(this, semesterId, original!!, item, weeks)
        } else {
            LocalEdits.add(this, semesterId, item, weeks)
        }
        toast(if (editing) "已保存本地修改" else "已加入本地课表")
        finish()
    }

    private fun confirmDelete(rbThisWeek: RadioButton) {
        val whole = !rbThisWeek.isChecked
        AlertDialog.Builder(this)
            .setTitle("删除课程")
            .setMessage(if (whole) "删除这门课在整学期的显示？" else "只删除第 $currentWeek 周这一次？")
            .setPositiveButton("删除") { _, _ ->
                val item = original ?: return@setPositiveButton
                if (localId.isNotBlank()) {
                    LocalEdits.removeEntry(this, semesterId, localId)
                } else {
                    val weeks = if (whole) item.weeks.ifEmpty { (1..maxWeek).toSet() } else setOf(currentWeek)
                    LocalEdits.hide(this, semesterId, item, weeks)
                }
                toast("已从本地课表删除")
                finish()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun parseWeeks(text: String): Set<Int> {
        val out = HashSet<Int>()
        val t = text.replace("周", "").replace("，", ",")
        val single = t.contains("单")
        val double = t.contains("双")
        Regex("(\\d+)\\s*(?:[-~～—－至]\\s*(\\d+))?").findAll(t).forEach { m ->
            val a = m.groupValues[1].toIntOrNull() ?: return@forEach
            val b = m.groupValues[2].toIntOrNull() ?: a
            for (w in a..b) {
                if (w !in 1..maxWeek) continue
                if (single && w % 2 == 0) continue
                if (double && w % 2 == 1) continue
                out.add(w)
            }
        }
        return out
    }

    private fun validTime(t: String) = Regex("^([01]?\\d|2[0-3]):[0-5]\\d$").matches(t)

    private fun normalizeTime(t: String): String {
        val p = t.split(":")
        return "${p[0].padStart(2, '0')}:${p[1]}"
    }

    private fun minutes(t: String): Int {
        val p = t.split(":")
        return (p.getOrNull(0)?.toIntOrNull() ?: 0) * 60 + (p.getOrNull(1)?.toIntOrNull() ?: 0)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
