package com.forai.folio

import android.app.Application
import android.os.Handler
import android.os.Looper
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import java.io.File
import java.util.concurrent.Executors

/** Tiny helpers for background work and hopping back to the UI thread. */
object Bg {
    val io = Executors.newFixedThreadPool(2)
    val text = Executors.newSingleThreadExecutor()
    val ui = Handler(Looper.getMainLooper())
}

class FolioApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Crash.install(this)
        PDFBoxResourceLoader.init(this)
        Prefs.init(this)
        // Work files from earlier sessions are never needed again.
        Bg.io.execute {
            try {
                File(cacheDir, "work").deleteRecursively()
                File(cacheDir, "share").deleteRecursively()
                File(cacheDir, "scan").listFiles()?.forEach { if (it.name.startsWith("out_")) it.delete() }
            } catch (_: Exception) {
            }
        }
    }
}
