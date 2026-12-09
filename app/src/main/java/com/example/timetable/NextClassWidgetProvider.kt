package com.example.timetable

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat

/**
 * 桌面小组件：
 * - 固定 2×2，只显示课程：隐藏时间、教室、教师和小标题，只留「第X节 + 课程名」；
 * - 上半部分：最近的一节课（大字）；
 * - 下半部分：课程列表。今天还有课就看今天，今天上完或今天没课就看下一个有课日；
 * - 只使用桌面支持的静态控件，不依赖列表/翻页等集合控件，避免部分桌面加载失败；
 * - 读取失败/没有缓存时，小组件内会直接显示异常原因，不再是一块空白。
 */
class NextClassWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { update(context, manager, it) }
        scheduleTick(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle?
    ) {
        update(context, appWidgetManager, appWidgetId)
        scheduleTick(context)
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        scheduleTick(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        cancelTick(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_REFRESH, ACTION_TICK -> {
                val manager = AppWidgetManager.getInstance(context)
                val ids = manager.getAppWidgetIds(ComponentName(context, NextClassWidgetProvider::class.java))
                if (ids.isEmpty()) {
                    cancelTick(context)
                    return
                }
                ids.forEach { update(context, manager, it) }
                scheduleTick(context)
            }
        }
    }

    companion object {
        private const val ACTION_REFRESH = "com.example.timetable.widget.REFRESH"
        private const val ACTION_TICK = "com.example.timetable.widget.TICK"

        private val ROW_IDS = intArrayOf(
            R.id.tvCourse1, R.id.tvCourse2, R.id.tvCourse3, R.id.tvCourse4, R.id.tvCourse5,
            R.id.tvCourse6, R.id.tvCourse7, R.id.tvCourse8, R.id.tvCourse9, R.id.tvCourse10
        )

        /** App 内课表有更新时调用，刷新三种尺寸的全部小组件 */
        fun refresh(context: Context) {
            listOf(
                NextClassWidgetProvider::class.java,
                WidgetWideProvider::class.java,
                WidgetBigProvider::class.java
            ).forEach { cls ->
                runCatching {
                    context.sendBroadcast(Intent(ACTION_REFRESH).setClass(context, cls))
                }
            }
        }

        private fun update(context: Context, manager: AppWidgetManager, id: Int) {
            try {
                updateInner(context, manager, id)
            } catch (t: Throwable) {
                showError(context, manager, id)
            }
        }

        private fun updateInner(context: Context, manager: AppWidgetManager, id: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_next_class)
            val accent = ContextCompat.getColor(context, R.color.accent)
            val dim = ContextCompat.getColor(context, R.color.text_dim)
            val faint = ContextCompat.getColor(context, R.color.text_faint)
            val danger = ContextCompat.getColor(context, R.color.danger)

            bindBase(context, views)

            // 2×2 是固定条目，不再按高度猜尺寸（MIUI 返回像素值会让 dp 判断失效，
            // 导致时间/教室/老师又都挤进来）。这里固定走紧凑模式：只留「第X节 课程名」。
            // 想放更多课，直接添加 4×2 或 4×4 条目。
            val maxRows = 3
            val nameSize = 16f
            val rowSize = 12f
            views.setViewVisibility(R.id.tvWidgetTime, View.GONE)
            views.setViewVisibility(R.id.tvWidgetPlace, View.GONE)
            views.setViewVisibility(R.id.tvTodayHead, View.GONE)
            views.setTextViewTextSize(R.id.tvWidgetName, TypedValue.COMPLEX_UNIT_SP, nameSize)
            ROW_IDS.forEach { views.setTextViewTextSize(it, TypedValue.COMPLEX_UNIT_SP, rowSize) }

            val s = NextClass.snapshot(context)
            val next = s.next
            val today = s.today
            val tomorrow = s.tomorrow
            val now = System.currentTimeMillis()

            // ---------- 最近的一节课（大字） ----------
            if (next == null) {
                if (today == null) {
                    views.setTextViewText(R.id.tvWidgetTitle, "小组件暂无数据")
                    views.setTextColor(R.id.tvWidgetTitle, danger)
                    views.setTextViewText(R.id.tvWidgetName, "本地课表还没缓存")
                    views.setTextViewText(R.id.tvWidgetTime, "打开 App 登录并同步一次")
                    views.setTextViewText(R.id.tvWidgetPlace, "同步后小组件可离线显示")
                    views.setViewVisibility(R.id.tvWidgetPlace, View.GONE)
                } else {
                    val empty = today.isEmpty() && tomorrow.isNullOrEmpty()
                    views.setTextViewText(R.id.tvWidgetTitle, if (empty) "近期没有课" else "下一节课")
                    views.setTextColor(R.id.tvWidgetTitle, dim)
                    views.setTextViewText(
                        R.id.tvWidgetName,
                        when {
                            empty -> "这两天都没有课"
                            today.isNotEmpty() -> "今天的课已结束"
                            else -> "今天没有课"
                        }
                    )
                    views.setTextViewText(R.id.tvWidgetTime, "点右上角刷新，或打开 App 查看完整课表")
                    views.setTextViewText(R.id.tvWidgetPlace, "")
                }
            } else {
                val ongoing = now in next.startMillis until next.endMillis
                val (from, to) = TimetableSpec.span(next.course.startTime, next.course.endTime)

                views.setTextViewText(R.id.tvWidgetTitle, if (ongoing) "正在上课" else "下一节课")
                views.setTextColor(R.id.tvWidgetTitle, if (ongoing) accent else dim)
                views.setTextViewText(R.id.tvWidgetName, next.course.name.ifBlank { "未命名课程" })
                views.setTextViewText(
                    R.id.tvWidgetTime,
                    "${NextClass.relativeDay(next.date)} ${NextClass.weekdayLabel(next.date)} · " +
                            "${next.course.startTime}–${next.course.endTime} · ${TimetableSpec.labelFor(from, to)}"
                )
                val place = listOfNotNull(
                    next.course.location.ifBlank { null },
                    next.course.teacher.ifBlank { null }
                ).joinToString(" · ")
                views.setTextViewText(R.id.tvWidgetPlace, place)
                views.setViewVisibility(R.id.tvWidgetPlace, View.GONE)
            }

            // ---------- 课程列表：今天还有课就看今天，今天上完/没课就看下一个有课日 ----------
            var list: List<Occurrence> = emptyList()
            var head = "近期没有课"
            val todayRemaining = today?.any { it.endMillis > now } == true
            if (!today.isNullOrEmpty() && todayRemaining) {
                list = today
                head = "今日课程"
            } else if (s.nextDay != null) {
                list = s.nextDay.list
                head = NextClass.dayHead(s.nextDay.offset, s.nextDay.date)
            }

            views.setTextViewText(
                R.id.tvTodayHead,
                if (today == null) "本地缓存未加载" else head
            )

            for (i in ROW_IDS.indices) {
                val row = ROW_IDS[i]
                if (i < maxRows && i < list.size) {
                    val o = list[i]
                    val marker = when {
                        now in o.startMillis until o.endMillis -> "▶ "
                        next != null && o.startMillis == next.startMillis -> "▶ "
                        else -> ""
                    }
                    val (from, to) = TimetableSpec.span(o.course.startTime, o.course.endTime)
                    val label = TimetableSpec.labelFor(from, to)
                    // 2×2：只要「第几节 + 课程名」，不写上课时间和教室
                    views.setTextViewText(row, "$marker$label  ${o.course.name}")
                    views.setTextColor(
                        row,
                        when {
                            now in o.startMillis until o.endMillis -> accent
                            next != null && o.startMillis == next.startMillis -> accent
                            o.endMillis < now -> faint
                            else -> dim
                        }
                    )
                    views.setViewVisibility(row, View.VISIBLE)
                } else {
                    views.setViewVisibility(row, View.GONE)
                }
            }
            // 没有课也要留一行说明，否则会显得空
            if (list.isEmpty() && today != null) {
                views.setTextViewText(ROW_IDS[0], "这两天都没课")
                views.setTextColor(ROW_IDS[0], faint)
                views.setViewVisibility(ROW_IDS[0], View.VISIBLE)
            }

            manager.updateAppWidget(id, views)
        }

        private fun showError(context: Context, manager: AppWidgetManager, id: Int) {
            runCatching {
                val views = RemoteViews(context.packageName, R.layout.widget_next_class)
                bindBase(context, views)
                views.setTextViewText(R.id.tvWidgetTitle, "小组件异常")
                views.setTextColor(R.id.tvWidgetTitle, ContextCompat.getColor(context, R.color.danger))
                views.setTextViewText(R.id.tvWidgetName, "读取本地课表失败")
                views.setTextViewText(R.id.tvWidgetTime, "点右上角刷新；仍失败请打开 App 检查")
                views.setTextViewText(R.id.tvWidgetPlace, "可能是缓存损坏、未登录或系统限制")
                views.setViewVisibility(R.id.tvWidgetPlace, View.GONE)
                ROW_IDS.forEach { views.setViewVisibility(it, View.GONE) }
                manager.updateAppWidget(id, views)
            }
        }

        private fun bindBase(context: Context, views: RemoteViews) {
            val open = PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widgetRoot, open)

            val refreshPi = PendingIntent.getBroadcast(
                context, 1,
                Intent(ACTION_REFRESH).setClass(context, NextClassWidgetProvider::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.btnWidgetRefresh, refreshPi)
        }

        /** 每分钟对齐一次：跨节次、跨天时刷新列表。用非精确闹钟交给系统批量对齐，更省电。 */
        private fun scheduleTick(context: Context) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val now = System.currentTimeMillis()
            val next = (now / 60_000 + 1) * 60_000 + 800
            val pi = tickIntent(context)
            runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC, next, pi) }
        }

        private fun cancelTick(context: Context) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            runCatching { am.cancel(tickIntent(context)) }
        }

        private fun tickIntent(context: Context): PendingIntent =
            PendingIntent.getBroadcast(
                context, 2,
                Intent(ACTION_TICK).setClass(context, NextClassWidgetProvider::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
    }
}
