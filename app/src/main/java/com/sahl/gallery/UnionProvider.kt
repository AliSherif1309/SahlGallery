package com.sahl.gallery

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

/**
 * Sahl Union door of Sahl Gallery (only apps signed with the Sahl key can open it):
 *   content://com.sahl.gallery.union/recent?limit=20 -> id, name, mime, date, uri
 */
class UnionProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val c = context ?: return null
        if (uri.pathSegments.firstOrNull() != "recent") return null
        val limit = (uri.getQueryParameter("limit")?.toIntOrNull() ?: 20).coerceIn(1, 50)
        val out = MatrixCursor(arrayOf("id", "name", "mime", "date", "uri"))
        try {
            val filesUri = MediaStore.Files.getContentUri("external")
            val cols = ArrayList<String>(8).apply {
                add(MediaStore.Files.FileColumns._ID)
                add(MediaStore.Files.FileColumns.DISPLAY_NAME)
                add(MediaStore.Files.FileColumns.MIME_TYPE)
                add(MediaStore.Files.FileColumns.DATE_MODIFIED)
                add(MediaStore.Files.FileColumns.MEDIA_TYPE)
                add(MediaStore.MediaColumns.RELATIVE_PATH)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    add(MediaStore.MediaColumns.IS_PENDING)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    add(MediaStore.MediaColumns.IS_TRASHED)
                }
            }
            val selBuilder = StringBuilder("(${MediaStore.Files.FileColumns.MEDIA_TYPE}=? OR ${MediaStore.Files.FileColumns.MEDIA_TYPE}=?)")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                selBuilder.append(" AND (${MediaStore.MediaColumns.IS_PENDING}=0 OR ${MediaStore.MediaColumns.IS_PENDING} IS NULL)")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                selBuilder.append(" AND (${MediaStore.MediaColumns.IS_TRASHED}=0 OR ${MediaStore.MediaColumns.IS_TRASHED} IS NULL)")
            }
            val args = arrayOf(
                MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
                MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
            )
            c.contentResolver.query(filesUri, cols.toTypedArray(), selBuilder.toString(), args, "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC")?.use { cur ->
                val iId = cur.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val iName = cur.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val iMime = cur.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
                val iDate = cur.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)
                val iType = cur.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                val iRel = cur.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                val iPend = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) cur.getColumnIndex(MediaStore.MediaColumns.IS_PENDING) else -1
                val iTrash = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) cur.getColumnIndex(MediaStore.MediaColumns.IS_TRASHED) else -1

                var count = 0
                while (cur.moveToNext() && count < limit) {
                    if (iPend >= 0 && cur.getInt(iPend) != 0) continue
                    if (iTrash >= 0 && cur.getInt(iTrash) != 0) continue
                    val rel = if (iRel >= 0) cur.getString(iRel) ?: "" else ""
                    if (rel.split('/').any { it.startsWith(".") }) continue
                    val name = cur.getString(iName) ?: ""
                    if (name.startsWith(".")) continue

                    val id = cur.getLong(iId)
                    val mime = cur.getString(iMime) ?: ""
                    val date = cur.getLong(iDate) * 1000L
                    val mediaType = cur.getInt(iType)
                    val base = if (mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO)
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    else
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    val itemUri = ContentUris.withAppendedId(base, id).toString()
                    out.addRow(arrayOf<Any>(id, name, mime, date, itemUri))
                    count++
                }
            }
        } catch (_: Exception) { }
        return out
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
