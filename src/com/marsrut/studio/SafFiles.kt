package com.marsrut.studio

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/** Reading and writing documents the user picked through the system file picker (Storage Access Framework). */
object SafFiles {
    /** Keeps read and write access to [uri] after a restart, so "Yadda saxla" can overwrite it later. */
    fun keepAccess(cr: ContentResolver, uri: Uri) {
        try {
            cr.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } catch (_: Exception) {
        }
    }

    fun readText(cr: ContentResolver, uri: Uri): String {
        cr.openInputStream(uri)?.use { stream ->
            val buf = ByteArrayOutputStream()
            val arr = ByteArray(16384)
            var n: Int
            while (stream.read(arr).also { n = it } != -1) buf.write(arr, 0, n)
            return buf.toString(StandardCharsets.UTF_8.name())
        }
        return ""
    }

    /** Replaces the whole document with [bytes] ("wt" truncates); throws if it cannot be opened. */
    fun writeBytes(cr: ContentResolver, uri: Uri, bytes: ByteArray) {
        cr.openOutputStream(uri, "wt")?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: throw IllegalStateException("Fayla yazmaq mümkün olmadı")
    }

    fun displayName(cr: ContentResolver, uri: Uri): String {
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0) ?: ""
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "data.bak"
    }
}
