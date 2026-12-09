package com.example.timetable

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat

/**
 * 4×4 大尺寸小组件：真正能当课表用的一块。
 * 顶部一行是「今日 / 明日 + 第几周 + 共几节」，接着是下一节课（课程名、节次时间、教室教师），
 * 下面按当天全部课程排 8 行：左边「第X-X节」，中间课程名，右边教室。
 * 与 4×2 的区别不是把字放大，而是把「教室」这一列单独拿出来、并补上周次信息。
 */
class WidgetBigProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { update(context, manager, it) }
        WidgetCommon.scheduleTick(context, WidgetBigProvider::class.java)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle?
    ) {
        update(context, appWidgetManager, appWidgetId)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == WidgetCommon.ACTION_REFRESH || intent.action == WidgetCommon.ACTION_TICK) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, WidgetBigProvider::class.java))
            ids.forEach { update(context, manager, it) }
            WidgetCommon.scheduleTick(context, WidgetBigProvider::class.java)
        }
    }

    private fun update(context: Context, manager: AppWidgetManager, id: Int) {
        runCatching { updateInner(context, manager, id) }
            .onFailure {
                val views = RemoteViews(context.packageName, R.layout.widget_next_big)
                WidgetCommon.bindClicks(context, views, R.id.widgetRoot, R.id.btnWidgetRefresh, WidgetBigProvider::class.java)
                views.setTextViewText(R.id.tvBigHead, "小组件异常")
                views.setTextColor(R.id.tvBigHead, ContextCompat.getColor(context, R.color.danger))
                views.setTextViewText(R.id.tvWidgetName, "读取本地课表失败")
                views.setTextViewText(R.id.tvWidgetTime, "点右上角刷新，或打开 App 检查")
                views.setTextViewText(R.id.tvBigWeek, "")
                ROW_IDS.forEach { views.setViewVisibility(it, View.GONE) }
                ROOM_IDS.forEach { views.setViewVisibility(it, View.GONE) }
                manager.updateAppWidget(id, views)
            }
    }

    private fun updateInner(context: Context, manager: AppWidgetManager, id: Int) {
        val s = WidgetCommon.snap(context)
        val views = RemoteViews(context.packageName, R.layout.widget_next_big)
        val accent = ContextCompat.getColor(context, R.color.accent)
        val dim = ContextCompat.getColor(context, R.color.text_dim)
        val faint = ContextCompat.getColor(context, R.color.text_faint)
        val danger = ContextCompat.getColor(context, R.color.danger)
        WidgetCommon.bindClicks(context, views, R.id.widgetRoot, R.id.btnWidgetRefresh, WidgetBigProvider::class.java)

        val week = s.list.firstOrNull()?.week ?: s.next?.week
        views.setTextViewText(R.id.tvBigHead, if (s.today == null) "本地缓存未加载" else s.head)
        views.setTextColor(R.id.tvBigHead, faint)
        views.setTextViewText(
            R.id.tvBigWeek,
            when {
                s.today == null -> ""
                week != null -> "第${week}周 · ${s.list.size} 节"
                else -> "${s.list.size} 节"
            }
        )

        when {
            s.next == null -> {
                views.setTextViewText(
                    R.id.tvWidgetName,
                    when {
                        s.today == null -> "本地课表还没缓存"
                        s.today.isEmpty() && s.tomorrow.isNullOrEmpty() -> "这两天都没有课"
                        s.today.isNotEmpty() -> "今天的课已结束"
                        else -> "今天没有课"
                    }
                )
                views.setTextColor(R.id.tvWidgetName, if (s.today == null) danger else dim)
                views.setTextViewText(
                    R.id.tvWidgetTime,
                    if (s.today == null) "打开 App 登录并同步一次" else "点右上角刷新，查看完整课表"
                )
                views.setTextViewText(R.id.tvWidgetPlace, "")
                views.setViewVisibility(R.id.tvWidgetPlace, View.GONE)
            }
            else -> {
                val o = s.next
                val ongoing = s.now in o.startMillis until o.endMillis
                val (from, to) = TimetableSpec.span(o.course.startTime, o.course.endTime)
                views.setTextViewText(R.id.tvWidgetName, o.course.name.ifBlank { "未命名课程" })
                views.setTextColor(R.id.tvWidgetName, if (ongoing) accent else ContextCompat.getColor(context, R.color.text))
                views.setTextViewText(
                    R.id.tvWidgetTime,
                    "${if (ongoing) "正在上课" else "下一节课"} · " +
                            "第${if (from == to) "$from" else "$from-$to"}节 ${o.course.startTime}–${o.course.endTime} · " +
                            NextClass.relativeDay(o.date)
                )
                val place = listOfNotNull(
                    o.course.location.ifBlank { null },
                    o.course.teacher.ifBlank { null }
                ).joinToString(" · ")
                views.setTextViewText(R.id.tvWidgetPlace, place)
                views.setViewVisibility(R.id.tvWidgetPlace, if (place.isNotBlank()) View.VISIBLE else View.GONE)
            }
        }

        for (i in ROW_IDS.indices) {
            val row = ROW_IDS[i]
            val room = ROOM_IDS[i]
            if (i < s.list.size) {
                val o = s.list[i]
                val (from, to) = TimetableSpec.span(o.course.startTime, o.course.endTime)
                views.setTextViewText(row, "第${if (from == to) "$from" else "$from-$to"}节  ${o.course.name}")
                views.setTextViewText(room, o.course.location.ifBlank { "—" })
                views.setTextColor(
                    row,
                    when {
                        s.now in o.startMillis until o.endMillis -> accent
                        s.next != null && o.startMillis == s.next.startMillis -> accent
                        o.endMillis < s.now -> faint
                        else -> dim
                    }
                )
                views.setTextColor(room, faint)
                views.setViewVisibility(row, View.VISIBLE)
                views.setViewVisibility(room, View.VISIBLE)
            } else {
                views.setViewVisibility(row, View.GONE)
                views.setViewVisibility(room, View.GONE)
            }
        }
        if (s.list.isEmpty() && s.today != null) {
            views.setTextViewText(ROW_IDS[0], "未来两周都没有课")
            views.setTextColor(ROW_IDS[0], faint)
            views.setViewVisibility(ROW_IDS[0], View.VISIBLE)
            views.setViewVisibility(ROOM_IDS[0], View.GONE)
        }

        manager.updateAppWidget(id, views)
    }

    companion object {
        private val ROW_IDS = intArrayOf(
            R.id.tvBigRow1, R.id.tvBigRow2, R.id.tvBigRow3, R.id.tvBigRow4,
            R.id.tvBigRow5, R.id.tvBigRow6, R.id.tvBigRow7, R.id.tvBigRow8
        )
        private val ROOM_IDS = intArrayOf(
            R.id.tvBigRoom1, R.id.tvBigRoom2, R.id.tvBigRoom3, R.id.tvBigRoom4,
            R.id.tvBigRoom5, R.id.tvBigRoom6, R.id.tvBigRoom7, R.id.tvBigRoom8
        )
    }
}
