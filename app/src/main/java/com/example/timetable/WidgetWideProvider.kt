package com.example.timetable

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
 * 4×2 宽版小组件：左右分栏。
 * 左边只回答「下一节课是什么、第几节、几点到几点」，右边是今天（今天没课则为明天）的课程清单，
 * 用一条竖线分开。与其他尺寸共用同一套配色、字号阶梯和「第X节」写法，只是信息密度不同。
 */
class WidgetWideProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { update(context, manager, it) }
        WidgetCommon.scheduleTick(context, WidgetWideProvider::class.java)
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
            val ids = manager.getAppWidgetIds(ComponentName(context, WidgetWideProvider::class.java))
            ids.forEach { update(context, manager, it) }
            WidgetCommon.scheduleTick(context, WidgetWideProvider::class.java)
        }
    }

    private fun update(context: Context, manager: AppWidgetManager, id: Int) {
        runCatching { updateInner(context, manager, id) }
            .onFailure {
                val views = RemoteViews(context.packageName, R.layout.widget_next_wide)
                WidgetCommon.bindClicks(context, views, R.id.widgetRoot, R.id.btnWidgetRefresh, WidgetWideProvider::class.java)
                views.setTextViewText(R.id.tvWidgetTitle, "小组件异常")
                views.setTextColor(R.id.tvWidgetTitle, ContextCompat.getColor(context, R.color.danger))
                views.setTextViewText(R.id.tvWidgetName, "读取本地课表失败")
                views.setTextViewText(R.id.tvWidgetTime, "点右上角刷新，或打开 App 检查")
                ROW_IDS.forEach { views.setViewVisibility(it, View.GONE) }
                manager.updateAppWidget(id, views)
            }
    }

    private fun updateInner(context: Context, manager: AppWidgetManager, id: Int) {
        val s = WidgetCommon.snap(context)
        val views = RemoteViews(context.packageName, R.layout.widget_next_wide)
        val accent = ContextCompat.getColor(context, R.color.accent)
        val dim = ContextCompat.getColor(context, R.color.text_dim)
        val faint = ContextCompat.getColor(context, R.color.text_faint)
        val danger = ContextCompat.getColor(context, R.color.danger)
        WidgetCommon.bindClicks(context, views, R.id.widgetRoot, R.id.btnWidgetRefresh, WidgetWideProvider::class.java)

        // 左栏：下一节课
        when {
            s.next == null -> {
                views.setTextViewText(R.id.tvWidgetTitle, "下一节课")
                views.setTextColor(R.id.tvWidgetTitle, dim)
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
                    if (s.today == null) "打开 App 同步一次" else "点刷新或打开 App"
                )
            }
            else -> {
                val o = s.next
                val ongoing = s.now in o.startMillis until o.endMillis
                val (from, to) = TimetableSpec.span(o.course.startTime, o.course.endTime)
                views.setTextViewText(R.id.tvWidgetTitle, if (ongoing) "正在上课" else "下一节课")
                views.setTextColor(R.id.tvWidgetTitle, if (ongoing) accent else dim)
                views.setTextViewText(R.id.tvWidgetName, o.course.name.ifBlank { "未命名课程" })
                views.setTextColor(R.id.tvWidgetName, ContextCompat.getColor(context, R.color.text))
                views.setTextViewText(
                    R.id.tvWidgetTime,
                    "第${if (from == to) "$from" else "$from-$to"}节  ${o.course.startTime}–${o.course.endTime}  " +
                            NextClass.relativeDay(o.date)
                )
            }
        }

        // 右栏：今天还有课就看今天，今天上完或没课就看下一个有课日
        views.setTextViewText(R.id.tvWideHead, if (s.today == null) "本地缓存未加载" else s.head)
        views.setTextViewTextSize(R.id.tvWidgetName, TypedValue.COMPLEX_UNIT_SP, 18f)

        for (i in ROW_IDS.indices) {
            val row = ROW_IDS[i]
            if (i < s.list.size) {
                val o = s.list[i]
                val (from, to) = TimetableSpec.span(o.course.startTime, o.course.endTime)
                val label = if (from == to) "第${from}节" else "第${from}-${to}节"
                views.setTextViewText(row, "$label  ${o.course.name}")
                views.setTextColor(
                    row,
                    when {
                        s.now in o.startMillis until o.endMillis -> accent
                        s.next != null && o.startMillis == s.next.startMillis -> accent
                        o.endMillis < s.now -> faint
                        else -> dim
                    }
                )
                views.setViewVisibility(row, View.VISIBLE)
            } else {
                views.setViewVisibility(row, View.GONE)
            }
        }
        if (s.list.isEmpty() && s.today != null) {
            views.setTextViewText(ROW_IDS[0], "未来两周都没有课")
            views.setTextColor(ROW_IDS[0], faint)
            views.setViewVisibility(ROW_IDS[0], View.VISIBLE)
        }

        manager.updateAppWidget(id, views)
    }

    companion object {
        private val ROW_IDS = intArrayOf(R.id.tvWideRow1, R.id.tvWideRow2, R.id.tvWideRow3, R.id.tvWideRow4)
    }
}
