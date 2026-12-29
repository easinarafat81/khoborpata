package com.khoborpata.app

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * নিজস্ব FileProvider (manual build-এ AndroidX নেই বলে)।
 * শুধু cacheDir/updates/-এর .apk ফাইল install intent-কে পড়তে দেয় —
 * অন্য কোনো পথ/ফাইল এই provider দিয়ে খোলা যাবে না।
 * Manifest: authority com.khoborpata.app.fileprovider, exported=false,
 * grantUriPermissions=true; intent-এ FLAG_GRANT_READ_URI_PERMISSION থাকে।
 */
class ApkProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    private fun resolve(uri: Uri): File {
        val ctx = context ?: throw FileNotFoundException("context নেই")
        val name = uri.lastPathSegment ?: throw FileNotFoundException("ফাইলের নাম নেই")
        if (name.contains('/') || name.contains('\\') || !name.endsWith(".apk", ignoreCase = true)) {
            throw FileNotFoundException("অনুমোদিত ফাইল নয়")
        }
        val dir = File(ctx.cacheDir, "updates").canonicalFile
        val file = File(dir, name).canonicalFile
        if (file.parentFile != dir) throw FileNotFoundException("অনুমোদিত পথ নয়")
        return file
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("শুধু পড়া যাবে")
        val file = resolve(uri)
        if (!file.exists()) throw FileNotFoundException("ফাইল পাওয়া যায়নি")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = "application/vnd.android.package-archive"

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?
    ): Cursor {
        val file = runCatching { resolve(uri) }.getOrNull()
        val cols = projection?.toList() ?: listOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(cols.toTypedArray())
        cursor.addRow(cols.map { col ->
            when (col) {
                OpenableColumns.DISPLAY_NAME -> file?.name ?: "khoborpata.apk"
                OpenableColumns.SIZE -> file?.length() ?: 0L
                else -> null
            }
        }.toTypedArray())
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException("লেখা যাবে না")

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("লেখা যাবে না")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("মোছা যাবে না")

    companion object {
        const val AUTHORITY = "com.khoborpata.app.fileprovider"
        fun uriFor(file: File): Uri =
            Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(file.name).build()
    }
}
