package com.sift.clean

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Lets another app read one file, and only while Swift hands it over ("Open" in the viewer): one that was
 * opened from the cloud (content://<app>.cloud/<id>/<name>), or one of the phone that Android does not
 * have in its own list of files (content://<app>.cloud/phone/<path>/<name>). Not exported.
 */
class CloudFiles : ContentProvider() {
    companion object {
        fun uri(ctx: Context, id: String, name: String): Uri = Uri.Builder().scheme("content").authority("${ctx.packageName}.cloud").appendPath(id).appendPath(name).build()

        private const val PHONE = "phone"
        fun uri(ctx: Context, f: File): Uri = Uri.Builder().scheme("content").authority("${ctx.packageName}.cloud").appendPath(PHONE).appendPath(f.absolutePath).appendPath(named(f)).build()

        /** The name for other apps, which go by the ending: "DOC-WA0001." gets the one that fits its content. */
        fun named(f: File): String = if (FileType.ending(f.name).isNotEmpty()) f.name else FileType.real(f).let { if (it.isEmpty()) f.name else f.name.trimEnd('.', ' ') + ".$it" }

        /** Only the files a person can see, never those of an app. */
        private fun seen(path: String): File? = try {
            File(path).canonicalFile.takeIf { f -> f.isFile && f.path.startsWith("/storage/") && !f.path.contains("/Android/data/") && !f.path.contains("/Android/obb/") }
        } catch (_: java.io.IOException) { null }
    }

    /** The name is only for show: the id or the path alone decides, and it is checked there. */
    private fun file(uri: Uri): File? = uri.pathSegments.let { p -> if (p.size == 3 && p[0] == PHONE) seen(p[1]) else if (p.size == 2) Cloud.opened(context!!, p[0]) else null }

    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("read only")
        return ParcelFileDescriptor.open(file(uri) ?: throw FileNotFoundException("not here"), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String? = file(uri)?.let { ViewerActivity.mime(it) }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? {
        val f = file(uri) ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols, 1).apply {
            addRow(cols.map<String, Any?> { c -> when (c) { OpenableColumns.DISPLAY_NAME -> named(f); OpenableColumns.SIZE -> f.length(); else -> null } })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0
}
