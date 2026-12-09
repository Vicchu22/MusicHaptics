package com.vchu.musichaptics

import android.app.Application
import android.util.Log

/** Saves the crash report so the next launch can show it. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { getSharedPreferences("crash", MODE_PRIVATE).edit().putString("t", Log.getStackTraceString(e)).commit() } catch (_: Throwable) {}
            prev?.uncaughtException(t, e)
        }
    }
}
