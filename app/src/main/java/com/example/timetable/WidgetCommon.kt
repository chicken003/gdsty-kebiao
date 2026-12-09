package com.example.timetable

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/**
 * 三个尺寸小组件共用的一点小工具：点击跳转、手动刷新、每分钟对齐刷新、取一份本地课表快照。
 * 只读取本地缓存，不发网络请求。
 */
object WidgetCommon {
    const val ACTION_REFRESH = "com.example.timetable.widget.REFRESH"
    const val ACTION_TICK = "com.example.timetable.widget.TICK"

    /** 一次计算，三种尺寸各自取用，保证三个组件的口径完全一致 */
    class Snap(
        val next: Occurrence?,
        val today: List<Occurrence>?,
        val tomorrow: List<Occurrence>?,
        val list: List<Occurrence>,
        val head: String,
        val now: Long,
        /** 列表不是「今天」时为那天的日期（yyyy-MM-dd），今天为 null */
        val dayDate: String? = null
    )

    fun snap(ctx: Context): Snap {
        val s = NextClass.snapshot(ctx)
        val next = s.next
        val today = s.today
        val tomorrow = s.tomorrow
        val now = System.currentTimeMillis()
        val todayRemaining = today?.any { it.endMillis > now } == true

        val list: List<Occurrence>
        val head: String
        val dayDate: String?
        when {
            // 今天还有没上完的课：照常显示今天
            !today.isNullOrEmpty() && todayRemaining -> {
                list = today
                head = "今日课程"
                dayDate = null
            }
            // 今天已上完 / 今天没课：往后找第一个有课的日子
            s.nextDay != null -> {
                list = s.nextDay.list
                head = NextClass.dayHead(s.nextDay.offset, s.nextDay.date)
                dayDate = s.nextDay.date
            }
            else -> {
                list = emptyList()
                head = if (today == null) "本地缓存未加载" else "近期没有课"
                dayDate = null
            }
        }
        return Snap(next, today, tomorrow, list, head, now, dayDate)
    }

    fun bindClicks(ctx: Context, views: RemoteViews, rootId: Int, refreshId: Int, cls: Class<*>) {
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(rootId, open)

        val refresh = PendingIntent.getBroadcast(
            ctx, 1,
            Intent(ACTION_REFRESH).setClass(ctx, cls),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(refreshId, refresh)
    }

    /** 每分钟对齐一次：跨节次、跨天时自动换行。用非精确闹钟交给系统批量对齐，更省电。 */
    fun scheduleTick(ctx: Context, cls: Class<*>) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val next = (System.currentTimeMillis() / 60_000 + 1) * 60_000 + 800
        val pi = tickIntent(ctx, cls)
        runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC, next, pi) }
    }

    fun cancelTick(ctx: Context, cls: Class<*>) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        runCatching { am.cancel(tickIntent(ctx, cls)) }
    }

    private fun tickIntent(ctx: Context, cls: Class<*>): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, 2,
            Intent(ACTION_TICK).setClass(ctx, cls),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
}
