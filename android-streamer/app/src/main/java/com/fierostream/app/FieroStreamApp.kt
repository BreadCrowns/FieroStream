package com.fierostream.app

import android.app.Application
import com.fierostream.app.engine.RemoteLogReporter
import java.io.File

class FieroStreamApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val crashFile = File(filesDir, "last_crash.txt")
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            val trace = "Thread: ${thread.name}\n\n${throwable.stackTraceToString()}"
            runCatching { crashFile.writeText(trace) }
            runCatching { RemoteLogReporter.sendCrash(trace) }
            prevHandler?.uncaughtException(thread, throwable)
        }
    }
}
