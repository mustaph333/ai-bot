package com.jinxxs.phonecat

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * Serves ONLY the downloaded update APK from cache/updates
 * to Android's installer (content://…fileprovider/<name>).
 * Hand-rolled so Bro needs no extra library for updates.
 * Exported=false + grantUriPermissions: only an app Bro
 * explicitly hands the URI to (the installer) can read it,
 * and only a plain .apk file name inside cache/updates —
 * no paths, no other files, ever.
 */
class BroFileProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    private fun resolve(uri: Uri): File {
        val ctx = context ?: throw FileNotFoundException("no context")
        val name = uri.lastPathSegment
            ?: throw FileNotFoundException("no file")
        if (name.contains('/') || name.contains('\\') ||
            name.contains("..") || !name.endsWith(".apk")
        ) {
            throw FileNotFoundException("not an update apk")
        }
        val dir = File(ctx.cacheDir, "updates")
        val file = File(dir, name)
        if (file.canonicalPath !=
            File(dir.canonicalPath, name).canonicalPath ||
            !file.isFile
        ) {
            throw FileNotFoundException("not found")
        }
        return file
    }

    override fun openFile(
        uri: Uri, mode: String
    ): ParcelFileDescriptor =
        ParcelFileDescriptor.open(
            resolve(uri), ParcelFileDescriptor.MODE_READ_ONLY)

    override fun getType(uri: Uri): String =
        "application/vnd.android.package-archive"

    override fun query(
        uri: Uri, projection: Array<out String>?,
        selection: String?, selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun insert(
        uri: Uri, values: ContentValues?
    ): Uri? = null

    override fun delete(
        uri: Uri, selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    override fun update(
        uri: Uri, values: ContentValues?, selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0
}
