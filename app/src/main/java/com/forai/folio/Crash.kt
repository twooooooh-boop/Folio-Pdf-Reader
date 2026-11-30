package com.forai.folio

import android.app.Application
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Keeps the last crash and recent errors on the device so they can be shared as a report. */
object Crash {
    private lateinit var dir: File
    private var version = "?"

    fun install(app: Application) {
        dir = File(app.filesDir, "crash")
        dir.mkdirs()
        version = try {
            app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "?"
        } catch (_: Exception) {
            "?"
        }
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                File(dir, "crash.txt").writeText(header() + "CRASH on thread ${t.name}\n" + trace(e))
            } catch (_: Throwable) {
            }
            prev?.uncaughtException(t, e)
        }
    }

    private fun trace(e: Throwable): String {
        val sw = StringWriter()
        e.printStackTrace(PrintWriter(sw))
        return sw.toString()
    }

    private fun header(): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        return "Folio $version  |  ${Build.MANUFACTURER} ${Build.MODEL}  |  Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})  |  $time\n"
    }

    /** Remembers a handled error (the ones that show an error dialog). */
    fun note(title: String, e: Throwable?) {
        try {
            val f = File(dir, "errors.txt")
            var old = if (f.exists()) f.readText() else ""
            if (old.length > 60000) old = old.takeLast(30000)
            f.writeText(old + "\n" + header() + title + "\n" + (if (e != null) trace(e) else "") )
        } catch (_: Throwable) {
        }
    }

    fun pendingCrash(): String? = try {
        val f = File(dir, "crash.txt")
        if (f.exists() && f.length() > 0) f.readText() else null
    } catch (_: Exception) {
        null
    }

    fun clearCrash() {
        try {
            File(dir, "crash.txt").delete()
        } catch (_: Exception) {
        }
    }

    /** Everything worth sending: the last crash, recent handled errors and device details. */
    fun report(): String {
        val sb = StringBuilder(header())
        pendingCrash()?.let { sb.append("\n--- last crash ---\n").append(it) }
        try {
            val f = File(dir, "errors.txt")
            if (f.exists()) sb.append("\n--- recent errors ---\n").append(f.readText().takeLast(20000))
        } catch (_: Exception) {
        }
        return sb.toString().take(60000)
    }
}
