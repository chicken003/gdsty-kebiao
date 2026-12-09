package com.example.timetable

import android.app.Application

class KbApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ThemePrefs.applyMode(this)
        CrashLog.install(this)
    }
}
