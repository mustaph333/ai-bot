package com.jinxxs.phonecat

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * Minimal file provider so the system camera app can write the
 * eyes photo into xs's app-private cache (no androidx
 * FileProvider dependency). It serves ONLY files directly
 * inside cacheDir/eyes with a plain .jpg name — no path
 * traversal, nothing else on the phone is reachable through it.
 * The camera gets a one-shot URI grant for the temp photo;
 * CaptureActivity deletes the file right after looking.
 * Sentry photos (filesDir/sentry/sentry-<ts>.jpg) are also
 * served, read-only in practice, so Isaac can share the last
 * sentry photo from settings with a one-shot URI grant.
 */
class EyesFileProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    private fun fileFor(uri: Uri): File {
        val ctx = context ?: throw FileNotFoundException("no context")
        val segments = uri.pathSegments
        if (segments.size != 2) {
            throw FileNotFoundException("bad path")
        }
        val name = segments[1]
        val dir = when (segments[0]) {
            "eyes" -> {
                if (!name.matches(Regex("""photo-\d+\.jpg"""))) {
                    throw FileNotFoundException("bad name")
                }
                File(ctx.cacheDir, "eyes")
            }
            "sentry" -> {
                if (!name.matches(Regex("""sentry-\d+\.jpg"""))) {
                    throw FileNotFoundException("bad name")
                }
                File(ctx.filesDir, "sentry")
            }
            else -> throw FileNotFoundException("bad path")
        }
        val file = File(dir, name)
        // Belt and braces: resolved path must stay in the dir.
        if (file.canonicalFile.parentFile != dir.canonicalFile) {
            throw FileNotFoundException("outside allowed dir")
        }
        return file
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val file = fileFor(uri)
        file.parentFile?.mkdirs()
        val parcelMode = ParcelFileDescriptor.parseMode(mode)
        return ParcelFileDescriptor.open(file, parcelMode)
    }

    override fun getType(uri: Uri): String = "image/jpeg"

    override fun query(
        uri: Uri, projection: Array<out String>?,
        selection: String?, selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(
        uri: Uri, selection: String?, selectionArgs: Array<out String>?
    ): Int = 0

    override fun update(
        uri: Uri, values: ContentValues?,
        selection: String?, selectionArgs: Array<out String>?
    ): Int = 0

    companion object {
        const val AUTHORITY = "com.jinxxs.phonecat.eyes"
    }
}
