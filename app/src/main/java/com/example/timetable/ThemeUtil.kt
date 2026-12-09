package com.example.timetable

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat

/** 外观设置：跟随系统 / 浅色 / 深色 */
object ThemePrefs {
    const val FOLLOW = 0
    const val LIGHT = 1
    const val DARK = 2

    private const val SP = "ui"
    private const val KEY = "theme_mode"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)

    fun mode(ctx: Context): Int = prefs(ctx).getInt(KEY, FOLLOW)

    fun label(ctx: Context): String = when (mode(ctx)) {
        LIGHT -> "浅色"
        DARK -> "深色"
        else -> "跟随系统"
    }

    fun applyMode(ctx: Context) {
        AppCompatDelegate.setDefaultNightMode(
            when (mode(ctx)) {
                LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                DARK -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }

    fun setMode(ctx: Context, mode: Int) {
        prefs(ctx).edit().putInt(KEY, mode).apply()
        applyMode(ctx)
    }
}

object ThemeUtil {
    fun isNight(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

    fun color(ctx: Context, resId: Int): Int = ContextCompat.getColor(ctx, resId)

    fun applySystemBars(activity: Activity) {
        val night = isNight(activity)
        activity.window.statusBarColor = color(activity, R.color.bg)
        activity.window.navigationBarColor = color(activity, R.color.bg)
        val c = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        c.isAppearanceLightStatusBars = !night
        c.isAppearanceLightNavigationBars = !night
    }
}
