package com.example.timetable

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat

object Reminders {
    private const val SP = "reminders"
    private const val UNIFIED_KEYS = "unified_keys"
    const val CHANNEL = "class_reminder"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)

    fun key(date: String, c: CourseItem) = "$date|${c.name}|${c.startTime}"

    fun isOn(ctx: Context, key: String) = prefs(ctx).getBoolean(key, false)

    fun setOn(ctx: Context, key: String, on: Boolean) {
        prefs(ctx).edit().putBoolean(key, on).apply()
    }

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(CHANNEL, "上课提醒", NotificationManager.IMPORTANCE_HIGH)
            ch.description = "按统一设置或单门课设置，在上课前提醒"
            ctx.getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
        }
    }

    fun schedule(ctx: Context, key: String, atMillis: Long, title: String, text: String) {
        ensureChannel(ctx)
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pending(ctx, key, title, text)
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                if (am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
                }
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
            }
        } catch (e: SecurityException) {
            am.set(AlarmManager.RTC_WAKEUP, atMillis, pi)
        }
    }

    fun cancel(ctx: Context, key: String) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(pending(ctx, key, "", ""))
    }

    /**
     * 重新按“统一提前时间 + 单课覆盖”排未来 14 天的提醒。
     * 先取消上一次统一排的全部 key，避免关闭总开关后还在响。
     */
    fun refreshUnified(ctx: Context) {
        ensureChannel(ctx)
        cancelUnified(ctx)
        if (!ReminderPrefs.enabled(ctx)) return

        val keys = HashSet<String>()
        for (o in NextClass.upcoming(ctx, 14)) {
            val lead = ReminderPrefs.leadFor(ctx, o.course.name)
            if (lead < 0) continue
            val at = o.startMillis - lead * 60_000L
            if (at <= System.currentTimeMillis() + 3_000L) continue
            val key = key(o.date, o.course)
            val title = when (lead) {
                0 -> "马上上课：${o.course.name}"
                else -> "$lead 分钟后上课：${o.course.name}"
            }
            val text = "${o.course.startTime} 在 ${o.course.location}，老师：${o.course.teacher}"
            schedule(ctx, key, at, title, text)
            setOn(ctx, key, true)
            keys.add(key)
        }
        prefs(ctx).edit().putStringSet(UNIFIED_KEYS, keys).apply()
    }

    fun cancelUnified(ctx: Context) {
        val old = prefs(ctx).getStringSet(UNIFIED_KEYS, emptySet()) ?: emptySet()
        old.forEach { key ->
            cancel(ctx, key)
            setOn(ctx, key, false)
        }
        prefs(ctx).edit().remove(UNIFIED_KEYS).apply()
    }

    private fun pending(ctx: Context, key: String, title: String, text: String): PendingIntent {
        val i = Intent(ctx, ReminderReceiver::class.java).apply {
            action = key
            putExtra("title", title)
            putExtra("text", text)
            putExtra("key", key)
        }
        return PendingIntent.getBroadcast(
            ctx, key.hashCode(), i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val title = intent.getStringExtra("title") ?: "上课提醒"
        val text = intent.getStringExtra("text") ?: ""
        val key = intent.getStringExtra("key") ?: ""
        if (key.isNotEmpty()) Reminders.setOn(context, key, false)
        Reminders.ensureChannel(context)

        val open = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val content = PendingIntent.getActivity(
            context, 0, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val n = NotificationCompat.Builder(context, Reminders.CHANNEL)
            .setSmallIcon(R.drawable.ic_bell_on)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(content)
            .setAutoCancel(true)
            .build()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { nm.notify(key.hashCode(), n) }
    }
}
