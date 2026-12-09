package com.example.timetable

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 最小可用的崩溃记录：写到应用私有目录，方便用户把问题带回来。 */
object CrashLog {
    private const val FILE = "crash.log"
    private const val MAX = 4

    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())
                val text = "===== $time / ${thread.name} =====\n" +
                        e.stackTraceToString() + "\n\n"
                val f = File(app.filesDir, FILE)
                if (f.length() > 256 * 1024) f.delete()
                f.appendText(text, Charsets.UTF_8)
                rotate(app)
            }
            previous?.uncaughtException(thread, e)
        }
    }

    private fun rotate(ctx: Context) {
        val f = File(ctx.filesDir, FILE)
        if (!f.exists()) return
        val blocks = f.readText(Charsets.UTF_8).split("=====")
            .filter { it.isNotBlank() }
        if (blocks.size > MAX) {
            f.writeText(blocks.takeLast(MAX).joinToString("=====") { it }, Charsets.UTF_8)
        }
    }

    fun read(ctx: Context): String {
        val f = File(ctx.filesDir, FILE)
        return if (f.exists()) f.readText(Charsets.UTF_8).takeLast(4000) else ""
    }

    fun clear(ctx: Context) {
        runCatching { File(ctx.filesDir, FILE).delete() }
    }
}
