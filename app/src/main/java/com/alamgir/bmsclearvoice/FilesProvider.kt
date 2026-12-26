package com.alamgir.bmsclearvoice

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File

/** Lets other apps open received files on Android 8 and 9 (only files in our "received" folder). */
class FilesProvider : ContentProvider() {
    companion object {
        fun dir(c: Context): File = File(c.filesDir, "received").also { it.mkdirs() }
        fun uri(f: File): Uri = Uri.parse("content://com.alamgir.bmsclearvoice.files/" + Uri.encode(f.name))
    }

    private fun file(uri: Uri) = File(dir(context!!), File(uri.lastPathSegment ?: "").name)

    override fun onCreate() = true
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val f = file(uri)
        return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>(f.name, f.length())) }
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
}
