package com.example.timetable

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import java.util.Calendar

/** 右侧可横向滚动的 7 天课表 */
class WeekGridView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyle: Int = 0
) : View(context, attrs, defStyle) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val colW = dp(62f)
    private var rowH = dp(84f)
    private val headerH = dp(52f)
    private val breakH = dp(24f)
    private val pad = dp(3f)
    private val corner = dp(12f)

    private var data: TimetableData? = null
    private var highlightToday = true
    private var colors: Map<String, Int> = emptyMap()
    private var textScale = 1f
    private var subMode = DisplayPrefs.SUB_BOTH
    var onCourseClick: ((CourseItem) -> Unit)? = null

    private val paintLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ThemeUtil.color(context, R.color.line); strokeWidth = dp(1f)
    }
    private val paintHead = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ThemeUtil.color(context, R.color.text); textSize = dp(12.5f); textAlign = Paint.Align.CENTER
    }
    private val paintHeadToday = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ThemeUtil.color(context, R.color.highlight); textSize = dp(12.5f); textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val paintDate = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ThemeUtil.color(context, R.color.text_faint); textSize = dp(9.5f); textAlign = Paint.Align.CENTER
    }
    private val paintDateToday = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ThemeUtil.color(context, R.color.highlight); textSize = dp(9.5f); textAlign = Paint.Align.CENTER
    }
    private val paintCard = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paintName = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ThemeUtil.color(context, R.color.course_cell_text); textSize = dp(10.5f); isFakeBoldText = true
    }
    private val paintSub = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ThemeUtil.color(context, R.color.course_cell_sub); textSize = dp(8.5f)
    }
    private val paintBreak = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ThemeUtil.color(context, R.color.grid_break) }
    private val paintBreakText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ThemeUtil.color(context, R.color.text_faint); textSize = dp(10f); textAlign = Paint.Align.CENTER
    }
    private val paintTri = Paint(Paint.ANTI_ALIAS_FLAG)

    /** 点击时掠过格子的一层白，用来替代方框式的「按下」效果 */
    private val paintFlash = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private var flashRect: RectF? = null
    private var flashAlpha = 0f
    private var flashAnim: ValueAnimator? = null

    private val hits = ArrayList<Pair<RectF, CourseItem>>()

    fun setData(d: TimetableData, isCurrentWeek: Boolean, colorMap: Map<String, Int>) {
        data = d
        highlightToday = isCurrentWeek
        colors = colorMap
        textScale = DisplayPrefs.weekScale(context)
        subMode = DisplayPrefs.subMode(context)
        requestLayout()
        invalidate()
    }

    fun setRowHeight(h: Float) {
        if (Math.abs(h - rowH) < 0.5f) return
        rowH = h
        requestLayout()
        invalidate()
    }

    private fun hasBreak(): Boolean = TimetableSpec.count > TimetableSpec.breakAfter

    private fun rowTop(period: Int): Float {
        var y = headerH
        if (hasBreak() && period > TimetableSpec.breakAfter) y += breakH
        y += (period - 1) * rowH
        return y
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val brk = if (hasBreak()) breakH else 0f
        setMeasuredDimension(
            (colW * 7).toInt(),
            (headerH + rowH * TimetableSpec.count + brk).toInt()
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        hits.clear()
        val d = data
        val names = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
        val today = todayIndex()

        for (i in 0 until 7) {
            val cx = colW * i + colW / 2
            val isToday = highlightToday && i + 1 == today
            canvas.drawText(names[i], cx, dp(21f), if (isToday) paintHeadToday else paintHead)
            if (d != null && d.dates.size >= 7) {
                canvas.drawText(Dates.short(d.dates[i]), cx, dp(38f), if (isToday) paintDateToday else paintDate)
            }
        }

        val brk = if (hasBreak()) breakH else 0f
        val bottom = headerH + rowH * TimetableSpec.count + brk
        for (i in 0..7) {
            val x = colW * i
            canvas.drawLine(x, headerH, x, bottom, paintLine)
        }
        var y = headerH
        for (p in TimetableSpec.periods) {
            if (hasBreak() && p.index == TimetableSpec.breakAfter + 1) {
                canvas.drawRect(0f, y, colW * 7, y + breakH, paintBreak)
                canvas.drawText("午 休", colW * 3.5f, y + breakH * 0.7f, paintBreakText)
                y += breakH
            }
            canvas.drawLine(0f, y, colW * 7, y, paintLine)
            y += rowH
        }
        canvas.drawLine(0f, y, colW * 7, y, paintLine)

        val items = d?.items ?: return
        for (item in items) {
            if (item.day !in 1..7) continue
            val (from, to) = TimetableSpec.span(item.startTime, item.endTime)
            val l = colW * (item.day - 1) + pad
            val r = colW * item.day - pad
            val t = rowTop(from) + pad
            val b = rowTop(to) + rowH - pad
            if (b - t < dp(28f)) continue

            val c = intArrayOf(
                CourseColors.bgOf(context, item.name, colors),
                CourseColors.accentOf(item.name, colors)
            )
            paintCard.color = c[0]
            val rect = RectF(l, t, r, b)
            canvas.drawRoundRect(rect, corner, corner, paintCard)

            paintTri.color = c[1]
            val path = Path()
            path.moveTo(r - dp(12f), b)
            path.lineTo(r, b - dp(12f))
            path.lineTo(r, b)
            path.close()
            canvas.save()
            canvas.clipRect(rect)
            canvas.drawPath(path, paintTri)
            canvas.restore()

            val tx = l + dp(5f)
            var ty = t + dp(11f) + dp(3f * textScale)
            val maxW = r - l - dp(8f)
            paintName.textSize = dp(10.5f * textScale)
            val nameLines = if (subMode == DisplayPrefs.SUB_NONE) 4 else 3
            wrap(item.name, paintName, maxW, nameLines).forEach { line ->
                canvas.drawText(line, tx, ty, paintName)
                ty += dp(12.5f * textScale)
            }
            paintSub.textSize = dp(8.5f * textScale)
            if (subMode != DisplayPrefs.SUB_NONE) {
                if (subMode == DisplayPrefs.SUB_BOTH || subMode == DisplayPrefs.SUB_LOCATION) {
                    canvas.drawText(ellipsize("@" + shortLocation(item.location), paintSub, maxW), tx, ty + dp(1f), paintSub)
                    ty += dp(12f * textScale)
                }
                if (subMode == DisplayPrefs.SUB_BOTH || subMode == DisplayPrefs.SUB_TEACHER) {
                    canvas.drawText(ellipsize(item.teacher, paintSub, maxW), tx, ty + dp(1f), paintSub)
                }
            }

            hits.add(rect to item)
        }

        // 2.0：被点的格子先亮一下再褪去，让「点到了哪一格」有明确回声
        val fr = flashRect
        if (fr != null && flashAlpha > 0.004f) {
            paintFlash.alpha = (flashAlpha * 255f).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(fr, corner, corner, paintFlash)
        }
    }

    private fun todayIndex(): Int =
        when (Calendar.getInstance().get(Calendar.DAY_OF_WEEK)) {
            Calendar.MONDAY -> 1; Calendar.TUESDAY -> 2; Calendar.WEDNESDAY -> 3
            Calendar.THURSDAY -> 4; Calendar.FRIDAY -> 5; Calendar.SATURDAY -> 6
            Calendar.SUNDAY -> 7; else -> 0
        }

    private fun shortLocation(loc: String): String {
        if (loc.isEmpty()) return ""
        val m = Regex("^([\\u4e00-\\u9fa5A-Za-z]*\\d*[-]{1,2}\\d+[A-Za-z]?)").find(loc)
        return m?.groupValues?.get(1)?.replace("--", "-") ?: loc
    }

    private fun wrap(text: String, p: Paint, maxWidth: Float, maxLines: Int): List<String> {
        if (text.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        var rest = text
        while (rest.isNotEmpty() && out.size < maxLines) {
            val n = p.breakText(rest, true, maxWidth, null)
            if (n <= 0) break
            val chunk = rest.substring(0, n)
            if (n < rest.length && out.size == maxLines - 1) {
                out.add(chunk.dropLast(1) + "…")
                return out
            }
            out.add(chunk)
            rest = rest.substring(n)
        }
        return out
    }

    private fun ellipsize(text: String, p: Paint, maxWidth: Float): String {
        if (p.measureText(text) <= maxWidth) return text
        var s = text
        while (s.length > 1 && p.measureText("$s…") > maxWidth) s = s.dropLast(1)
        return "$s…"
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP) {
            hits.forEach { (rect, item) ->
                if (rect.contains(event.x, event.y)) {
                    flash(rect)
                    onCourseClick?.invoke(item)
                    return true
                }
            }
        }
        return true
    }

    /** 点中的格子亮一下再褪去（0.26 → 0，260ms），成本只有一次重绘 */
    private fun flash(rect: RectF) {
        if (!Motion.allowed(context)) return
        flashRect = RectF(rect)
        flashAnim?.cancel()
        flashAnim = ValueAnimator.ofFloat(0.26f, 0f).apply {
            duration = 260
            addUpdateListener {
                flashAlpha = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }
}
