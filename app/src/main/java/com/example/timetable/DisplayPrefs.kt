package com.example.timetable

import android.content.Context

/** 周表可读性设置：字号 + 课程块里显示教室还是教师。 */
object DisplayPrefs {
    private const val SP = "display_prefs"
    private const val SCALE = "week_scale"
    private const val SUB = "course_sub"

    const val SUB_BOTH = "both"
    const val SUB_LOCATION = "location"
    const val SUB_TEACHER = "teacher"
    const val SUB_NONE = "none"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)

    fun weekScale(ctx: Context): Float =
        prefs(ctx).getFloat(SCALE, 1f).coerceIn(0.85f, 1.25f)

    fun setWeekScale(ctx: Context, scale: Float) {
        prefs(ctx).edit().putFloat(SCALE, scale.coerceIn(0.85f, 1.25f)).apply()
    }

    fun subMode(ctx: Context): String =
        prefs(ctx).getString(SUB, SUB_BOTH) ?: SUB_BOTH

    fun setSubMode(ctx: Context, mode: String) {
        prefs(ctx).edit().putString(SUB, mode).apply()
    }

    fun scaleLabel(scale: Float): String = when {
        scale < 0.97f -> "小"
        scale > 1.07f -> "大"
        else -> "标准"
    }

    fun subLabel(mode: String): String = when (mode) {
        SUB_LOCATION -> "只显示教室"
        SUB_TEACHER -> "只显示教师"
        SUB_NONE -> "不显示副标题"
        else -> "教室 + 教师"
    }
}
