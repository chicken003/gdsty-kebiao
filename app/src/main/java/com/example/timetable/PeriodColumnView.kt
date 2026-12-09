package com.example.timetable

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/** 左侧固定列：节次 1-8 + 时间 + 午休分隔 */
class PeriodColumnView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyle: Int = 0
) : View(context, attrs, defStyle) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    val leftW = dp(44f)
    private var rowH = dp(84f)
    private val headerH = dp(52f)
    private val breakH = dp(24f)

    private val paintNum = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ThemeUtil.color(context, R.color.text); textSize = dp(14f); textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val paintTime = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ThemeUtil.color(context, R.color.text_faint); textSize = dp(8.5f); textAlign = Paint.Align.CENTER
    }
    private val paintBreak = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ThemeUtil.color(context, R.color.grid_break) }

    fun setRowHeight(h: Float) {
        if (Math.abs(h - rowH) < 0.5f) return
        rowH = h
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val brk = if (TimetableSpec.count > TimetableSpec.breakAfter) breakH else 0f
        val h = headerH + rowH * TimetableSpec.count + brk
        setMeasuredDimension(leftW.toInt(), h.toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        var y = headerH
        val hasBreak = TimetableSpec.count > TimetableSpec.breakAfter
        for (p in TimetableSpec.periods) {
            if (hasBreak && p.index == TimetableSpec.breakAfter + 1) {
                canvas.drawRect(0f, y, w, y + breakH, paintBreak)
                y += breakH
            }
            val cy = y + rowH / 2
            canvas.drawText(p.index.toString(), w / 2, cy - dp(4f), paintNum)
            canvas.drawText(p.start, w / 2, cy + dp(11f), paintTime)
            canvas.drawText(p.end, w / 2, cy + dp(21f), paintTime)
            y += rowH
        }
    }

    companion object {
        fun headerHDp() = 52f
        fun breakHDp() = 24f
    }
}
