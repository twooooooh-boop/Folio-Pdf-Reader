package com.forai.folio

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File

/** Serves files from cache/share so a PDF can be shared or opened in other apps. */
class ShareProvider : ContentProvider() {
    override fun onCreate() = true

    private fun isScan(uri: Uri) = uri.pathSegments.size >= 2 && uri.pathSegments[0] == "scan"

    private fun file(uri: Uri): File {
        val name = File(uri.lastPathSegment ?: throw SecurityException("bad uri")).name
        return File(File(context!!.cacheDir, if (isScan(uri)) "scan" else "share"), name)
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val f = file(uri)
        if (mode.contains('w')) {
            // Only the scanner's own folder may be written to (the camera app saves photos there).
            if (!isScan(uri)) throw SecurityException("read only")
            f.parentFile?.mkdirs()
            return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE)
        }
        if (!f.exists()) throw java.io.FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor {
        val f = file(uri)
        val c = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
        c.addRow(arrayOf<Any>(f.name, f.length()))
        return c
    }

    override fun getType(uri: Uri) = if (uri.lastPathSegment?.endsWith(".json") == true) "application/json" else "application/pdf"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}
