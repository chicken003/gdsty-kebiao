package com.example.timetable

import android.content.Context

/** 统一课前提醒的设置：总开关 + 默认提前分钟 + 单门课覆盖。 */
object ReminderPrefs {
    private const val SP = "reminder_prefs"
    private const val ENABLED = "global_enabled"
    private const val LEAD = "global_lead"
    private const val COURSE_PREFIX = "course_"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)

    fun enabled(ctx: Context): Boolean = prefs(ctx).getBoolean(ENABLED, false)

    fun setEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(ENABLED, on).apply()
    }

    fun globalLead(ctx: Context): Int = prefs(ctx).getInt(LEAD, 10).coerceIn(0, 120)

    fun setGlobalLead(ctx: Context, minutes: Int) {
        prefs(ctx).edit().putInt(LEAD, minutes.coerceIn(0, 120)).apply()
    }

    /** -2 表示跟随全局；-1 表示这门课不提醒；>=0 表示单独提前分钟。 */
    fun courseLead(ctx: Context, name: String): Int =
        prefs(ctx).getInt(COURSE_PREFIX + name, -2)

    fun setCourseLead(ctx: Context, name: String, value: Int) {
        val e = prefs(ctx).edit()
        if (value == -2) e.remove(COURSE_PREFIX + name) else e.putInt(COURSE_PREFIX + name, value.coerceIn(-1, 120))
        e.apply()
    }

    /** 返回 -1 表示这门课不提醒。 */
    fun leadFor(ctx: Context, name: String): Int {
        val own = courseLead(ctx, name)
        return when {
            own == -2 -> globalLead(ctx)
            else -> own
        }
    }

    fun label(minutes: Int): String = when (minutes) {
        -1 -> "不提醒"
        0 -> "上课时提醒"
        else -> "提前 $minutes 分钟"
    }
}
