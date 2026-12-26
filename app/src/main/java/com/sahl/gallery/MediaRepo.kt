package com.sahl.gallery

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.LruCache
import android.util.Size
import android.webkit.MimeTypeMap
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

data class MediaItem(
    val id: Long,
    val uriString: String,
    val name: String,
    val bucket: String,
    val dateAddedSec: Long,
    val sizeBytes: Long,
    val durationMs: Long,
    val isVideo: Boolean,
    val mimeType: String
) {
    val uri: Uri get() = Uri.parse(uriString)
}

data class Album(
    val name: String,
    val count: Int,
    val coverItem: MediaItem
)

sealed class TimelineEntry {
    data class Memories(val items: List<MediaItem>, val yearsAgoText: String) : TimelineEntry()
    data class Header(val title: String) : TimelineEntry()
    data class Item(val media: MediaItem) : TimelineEntry()
}

data class TrashedItem(
    val media: MediaItem,
    val daysRemaining: Int
)

data class ExifDetails(
    val summary: String,
    val latLong: DoubleArray?
)

enum class MediaFilter {
    ALL, PHOTOS, VIDEOS, FAVORITES, LARGE
}

enum class PhotoSort(val id: Int) {
    NEWEST(0), OLDEST(1), LARGEST(2), NAME(3);
    companion object { fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: NEWEST }
}

enum class AlbumSort(val id: Int) {
    COUNT(0), NAME(1), NEWEST(2);
    companion object { fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: COUNT }
}

object MediaRepo {
    // LIFO queue so newly visible thumbnails decode before stale off-screen ones during fast scrolls/scrubs
    private val thumbQueue = object : LinkedBlockingDeque<Runnable>() {
        override fun offer(e: Runnable): Boolean = offerFirst(e)
    }
    private val thumbPool = ThreadPoolExecutor(
        4,
        4,
        30L,
        TimeUnit.SECONDS,
        thumbQueue
    )
    private val thumbCache = object : LruCache<Long, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt().coerceIn(8192, 65536)
    ) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount / 1024
    }
    private val viewerCache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024 / 6).toInt().coerceIn(16384, 98304)
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    fun clearCache() {
        thumbCache.evictAll()
        viewerCache.evictAll()
    }

    fun getCachedViewerBitmap(key: String): Bitmap? {
        val cached = viewerCache.get(key)
        return if (cached != null && !cached.isRecycled) cached else null
    }

    fun putCachedViewerBitmap(key: String, bitmap: Bitmap) {
        if (!bitmap.isRecycled) {
            viewerCache.put(key, bitmap)
        }
    }

    fun resolveEffectiveDateSec(dateTakenMs: Long, dateAddedSec: Long): Long =
        if (dateTakenMs > 0L) dateTakenMs / 1000L else dateAddedSec

    fun mergeOrPrepend(existing: List<MediaItem>, item: MediaItem): List<MediaItem> {
        if (existing.isEmpty()) return listOf(item)
        val hasId = existing.any { it.id == item.id }
        if (!hasId && item.dateAddedSec >= existing.first().dateAddedSec) {
            return ArrayList<MediaItem>(existing.size + 1).apply {
                add(item)
                addAll(existing)
            }
        }
        val out = ArrayList<MediaItem>(existing.size + if (hasId) 0 else 1)
        var inserted = false
        for (cur in existing) {
            if (cur.id == item.id) continue
            if (!inserted && item.dateAddedSec >= cur.dateAddedSec) {
                out.add(item)
                inserted = true
            }
            out.add(cur)
        }
        if (!inserted) out.add(item)
        return out
    }

    fun loadMediaByUri(context: Context, uri: Uri, includeHidden: Boolean = false): MediaItem? {
        val uriStr = uri.toString()
        val detectedMime = try { context.contentResolver.getType(uri) } catch (_: Exception) { null }
        val isVideo = uriStr.contains("/video/") || detectedMime?.startsWith("video/") == true
        val cols = ArrayList<String>(11).apply {
            add(MediaStore.MediaColumns._ID)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            add(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            add(MediaStore.MediaColumns.DATE_ADDED)
            add(MediaStore.MediaColumns.DATE_TAKEN)
            add(MediaStore.MediaColumns.SIZE)
            add(MediaStore.MediaColumns.MIME_TYPE)
            add(MediaStore.MediaColumns.RELATIVE_PATH)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.MediaColumns.IS_PENDING)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                add(MediaStore.MediaColumns.IS_TRASHED)
            }
            if (isVideo) {
                add(MediaStore.Video.VideoColumns.DURATION)
            }
        }
        return try {
            context.contentResolver.query(uri, cols.toTypedArray(), null, null, null)?.use { c ->
                if (!c.moveToFirst()) return null
                val iPend = c.getColumnIndex(MediaStore.MediaColumns.IS_PENDING)
                if (iPend >= 0 && c.getInt(iPend) != 0) return null
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val iTrash = c.getColumnIndex(MediaStore.MediaColumns.IS_TRASHED)
                    if (iTrash >= 0 && c.getInt(iTrash) != 0) return null
                }
                val iRel = c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                val rel = if (iRel >= 0) c.getString(iRel) ?: "" else ""
                if (!includeHidden && rel.split('/').any { it.startsWith(".") }) return null

                val id = c.getLong(c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID))
                val name = c.getString(c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)) ?: "media"
                val bucket = c.getString(c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)) ?: "Other"
                val dateAdded = c.getLong(c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED))
                val iTaken = c.getColumnIndex(MediaStore.MediaColumns.DATE_TAKEN)
                val takenMs = if (iTaken >= 0) c.getLong(iTaken) else 0L
                val size = c.getLong(c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE))
                val mime = c.getString(c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE))
                    ?: detectedMime
                    ?: if (isVideo) "video/*" else "image/*"
                val iDur = if (isVideo) c.getColumnIndex(MediaStore.Video.VideoColumns.DURATION) else -1
                val dur = if (iDur >= 0) c.getLong(iDur) else 0L

                val baseUri = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                val canonicalUri = ContentUris.withAppendedId(baseUri, id)
                MediaItem(
                    id = id,
                    uriString = canonicalUri.toString(),
                    name = name,
                    bucket = bucket,
                    dateAddedSec = resolveEffectiveDateSec(takenMs, dateAdded),
                    sizeBytes = size,
                    durationMs = dur,
                    isVideo = isVideo,
                    mimeType = mime
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    fun canonicalMediaKey(uri: Uri): String {
        val raw = uri.toString()
        if (uri.authority == MediaStore.AUTHORITY) {
            val id = try { ContentUris.parseId(uri) } catch (_: Exception) { -1L }
            if (id >= 0L) {
                val base = if (raw.contains("/video/")) {
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                } else if (raw.contains("/images/")) {
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                } else {
                    null
                }
                if (base != null) {
                    return ContentUris.withAppendedId(base, id).toString()
                }
            }
        }
        return raw
    }

    fun buildFallbackItem(context: Context, uri: Uri, fallbackMime: String? = null, nowSec: Long = System.currentTimeMillis() / 1000L): MediaItem {
        val mime = fallbackMime
            ?: try { context.contentResolver.getType(uri) } catch (_: Exception) { null }
            ?: if (uri.toString().contains("/video/")) "video/*" else "image/*"
        val isVideo = mime.startsWith("video/") || uri.toString().contains("/video/")
        var displayName = uri.lastPathSegment ?: "media"
        var size = 0L
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val iName = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val iSize = c.getColumnIndex(OpenableColumns.SIZE)
                    if (iName >= 0) c.getString(iName)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                    if (iSize >= 0) size = c.getLong(iSize)
                }
            }
        } catch (_: Exception) { }
        val parsedId = try { ContentUris.parseId(uri) } catch (_: Exception) { -1L }
        val id = if (parsedId >= 0L) parsedId else uri.toString().hashCode().toLong()
        return MediaItem(
            id = id,
            uriString = uri.toString(),
            name = displayName,
            bucket = "",
            dateAddedSec = nowSec,
            sizeBytes = size,
            durationMs = 0L,
            isVideo = isVideo,
            mimeType = mime
        )
    }

    fun loadBucketMedia(context: Context, bucketName: String, includeHidden: Boolean = false): List<MediaItem> {
        if (bucketName.isBlank()) return emptyList()
        val list = ArrayList<MediaItem>(64)
        val projection = ArrayList<String>(12).apply {
            add(MediaStore.Files.FileColumns._ID)
            add(MediaStore.Files.FileColumns.MEDIA_TYPE)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            add(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            add(MediaStore.MediaColumns.DATE_ADDED)
            add(MediaStore.MediaColumns.DATE_TAKEN)
            add(MediaStore.MediaColumns.SIZE)
            add(MediaStore.Video.VideoColumns.DURATION)
            add(MediaStore.MediaColumns.MIME_TYPE)
            add(MediaStore.MediaColumns.RELATIVE_PATH)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.MediaColumns.IS_PENDING)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                add(MediaStore.MediaColumns.IS_TRASHED)
            }
        }
        val selBuilder = StringBuilder(
            "(${MediaStore.Files.FileColumns.MEDIA_TYPE}=? OR ${MediaStore.Files.FileColumns.MEDIA_TYPE}=?) AND ${MediaStore.MediaColumns.BUCKET_DISPLAY_NAME}=?"
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            selBuilder.append(" AND (${MediaStore.MediaColumns.IS_PENDING}=0 OR ${MediaStore.MediaColumns.IS_PENDING} IS NULL)")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            selBuilder.append(" AND (${MediaStore.MediaColumns.IS_TRASHED}=0 OR ${MediaStore.MediaColumns.IS_TRASHED} IS NULL)")
        }
        val args = arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
            bucketName
        )
        try {
            context.contentResolver.query(
                MediaStore.Files.getContentUri("external"),
                projection.toTypedArray(),
                selBuilder.toString(),
                args,
                "${MediaStore.MediaColumns.DATE_ADDED} DESC"
            )?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val iType = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                val iName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val iBucket = c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                val iDate = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                val iTaken = c.getColumnIndex(MediaStore.MediaColumns.DATE_TAKEN)
                val iSize = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val iDur = c.getColumnIndexOrThrow(MediaStore.Video.VideoColumns.DURATION)
                val iMime = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val iRel = c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                val iPend = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) c.getColumnIndex(MediaStore.MediaColumns.IS_PENDING) else -1
                val iTrash = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) c.getColumnIndex(MediaStore.MediaColumns.IS_TRASHED) else -1

                while (c.moveToNext()) {
                    if (iPend >= 0 && c.getInt(iPend) != 0) continue
                    if (iTrash >= 0 && c.getInt(iTrash) != 0) continue
                    val rel = if (iRel >= 0) c.getString(iRel) ?: "" else ""
                    if (!includeHidden && rel.split('/').any { it.startsWith(".") }) continue
                    val id = c.getLong(iId)
                    val type = c.getInt(iType)
                    val isVideo = type == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    val baseUri = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    val uri = ContentUris.withAppendedId(baseUri, id)
                    val takenMs = if (iTaken >= 0) c.getLong(iTaken) else 0L
                    val effectiveDateSec = resolveEffectiveDateSec(takenMs, c.getLong(iDate))
                    list.add(
                        MediaItem(
                            id = id,
                            uriString = uri.toString(),
                            name = c.getString(iName) ?: "media",
                            bucket = c.getString(iBucket) ?: bucketName,
                            dateAddedSec = effectiveDateSec,
                            sizeBytes = c.getLong(iSize),
                            durationMs = if (isVideo) c.getLong(iDur) else 0L,
                            isVideo = isVideo,
                            mimeType = c.getString(iMime) ?: if (isVideo) "video/*" else "image/*"
                        )
                    )
                }
            }
        } catch (_: Exception) { }
        list.sortByDescending { it.dateAddedSec }
        return list
    }

    fun loadExternalViewerContext(
        context: Context,
        openedUri: Uri,
        fallbackMime: String?,
        isCameraRoll: Boolean,
        sessionUris: List<Uri>
    ): List<MediaItem> {
        val openedItem = loadMediaByUri(context, openedUri, includeHidden = true)
        val bucketName = openedItem?.bucket?.takeIf { it.isNotBlank() }

        val baseItems: List<MediaItem> = when {
            bucketName != null -> loadBucketMedia(context, bucketName, includeHidden = false)
            isCameraRoll -> {
                val all = loadAllMedia(context, includeHidden = false)
                val cam = all.filter {
                    it.bucket.equals("SahlCamera", ignoreCase = true) ||
                        it.bucket.equals("Camera", ignoreCase = true)
                }
                if (cam.isNotEmpty()) cam else all
            }
            else -> emptyList()
        }

        val byKey = LinkedHashMap<String, MediaItem>(baseItems.size + sessionUris.size + 1)
        for (item in baseItems) {
            byKey[canonicalMediaKey(item.uri)] = item
        }

        val nowSec = System.currentTimeMillis() / 1000L
        sessionUris.forEachIndexed { idx, sUri ->
            val key = canonicalMediaKey(sUri)
            if (!byKey.containsKey(key)) {
                val resolved = loadMediaByUri(context, sUri, includeHidden = true)
                    ?: buildFallbackItem(context, sUri, null, nowSec = nowSec - idx)
                byKey[canonicalMediaKey(resolved.uri)] = resolved
            }
        }

        val openedKey = canonicalMediaKey(openedUri)
        if (!byKey.containsKey(openedKey)) {
            val resolved = openedItem ?: buildFallbackItem(context, openedUri, fallbackMime, nowSec = nowSec)
            byKey[canonicalMediaKey(resolved.uri)] = resolved
        }

        return byKey.values.sortedByDescending { it.dateAddedSec }
    }

    fun preloadThumbnail(context: Context, item: MediaItem) {
        if (getCachedThumbnail(item.id) != null) return
        try {
            val bmp = context.contentResolver.loadThumbnail(item.uri, Size(256, 256), null)
            thumbCache.put(item.id, bmp)
        } catch (_: Exception) { }
    }

    fun loadAllMedia(context: Context, includeHidden: Boolean = false): List<MediaItem> {
        val list = ArrayList<MediaItem>(256)
        val projection = ArrayList<String>(11).apply {
            add(MediaStore.Files.FileColumns._ID)
            add(MediaStore.Files.FileColumns.MEDIA_TYPE)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            add(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            add(MediaStore.MediaColumns.DATE_ADDED)
            add(MediaStore.MediaColumns.DATE_TAKEN)
            add(MediaStore.MediaColumns.SIZE)
            add(MediaStore.Video.VideoColumns.DURATION)
            add(MediaStore.MediaColumns.MIME_TYPE)
            add(MediaStore.MediaColumns.RELATIVE_PATH)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.MediaColumns.IS_PENDING)
            }
        }
        val baseSel = "(${MediaStore.Files.FileColumns.MEDIA_TYPE}=? OR ${MediaStore.Files.FileColumns.MEDIA_TYPE}=?)"
        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "$baseSel AND (${MediaStore.MediaColumns.IS_PENDING}=0 OR ${MediaStore.MediaColumns.IS_PENDING} IS NULL)"
        } else {
            baseSel
        }
        val args = arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
        )
        try {
            context.contentResolver.query(
                MediaStore.Files.getContentUri("external"),
                projection.toTypedArray(),
                selection,
                args,
                "${MediaStore.MediaColumns.DATE_ADDED} DESC"
            )?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val iType = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                val iName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val iBucket = c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                val iDate = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                val iTaken = c.getColumnIndex(MediaStore.MediaColumns.DATE_TAKEN)
                val iSize = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val iDur = c.getColumnIndexOrThrow(MediaStore.Video.VideoColumns.DURATION)
                val iMime = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val iRel = c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                val iPend = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) c.getColumnIndex(MediaStore.MediaColumns.IS_PENDING) else -1

                while (c.moveToNext()) {
                    if (iPend >= 0 && c.getInt(iPend) != 0) continue
                    val rel = if (iRel >= 0) c.getString(iRel) ?: "" else ""
                    if (!includeHidden && rel.split('/').any { it.startsWith(".") }) continue
                    val id = c.getLong(iId)
                    val type = c.getInt(iType)
                    val isVideo = type == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    val baseUri = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    val uri = ContentUris.withAppendedId(baseUri, id)
                    val takenMs = if (iTaken >= 0) c.getLong(iTaken) else 0L
                    val effectiveDateSec = resolveEffectiveDateSec(takenMs, c.getLong(iDate))
                    list.add(
                        MediaItem(
                            id = id,
                            uriString = uri.toString(),
                            name = c.getString(iName) ?: "media",
                            bucket = c.getString(iBucket) ?: "Other",
                            dateAddedSec = effectiveDateSec,
                            sizeBytes = c.getLong(iSize),
                            durationMs = if (isVideo) c.getLong(iDur) else 0L,
                            isVideo = isVideo,
                            mimeType = c.getString(iMime) ?: if (isVideo) "video/*" else "image/*"
                        )
                    )
                }
            }
        } catch (_: Exception) { }
        list.sortByDescending { it.dateAddedSec }
        return list
    }

    fun getCachedThumbnail(id: Long): Bitmap? {
        val cached = thumbCache.get(id)
        return if (cached != null && !cached.isRecycled) cached else null
    }

    class ThumbnailRequest internal constructor(
        private val signal: CancellationSignal,
        private val future: Future<*>
    ) {
        fun cancel() {
            try { signal.cancel() } catch (_: Exception) { }
            future.cancel(false)
        }
    }

    fun loadThumbnailAsync(context: Context, item: MediaItem, onLoaded: (Long, Bitmap?) -> Unit): ThumbnailRequest? {
        val cached = getCachedThumbnail(item.id)
        if (cached != null) {
            onLoaded(item.id, cached)
            return null
        }
        val appCtx = context.applicationContext ?: context
        val signal = CancellationSignal()
        val future = thumbPool.submit {
            if (signal.isCanceled) return@submit
            val bmp = try {
                appCtx.contentResolver.loadThumbnail(item.uri, Size(256, 256), signal)
            } catch (_: Exception) {
                null
            }
            if (bmp != null) {
                thumbCache.put(item.id, bmp)
            }
            if (!signal.isCanceled) {
                onLoaded(item.id, bmp)
            }
        }
        return ThumbnailRequest(signal, future)
    }

    fun buildAlbums(items: List<MediaItem>): List<Album> {
        val map = LinkedHashMap<String, MutableList<MediaItem>>()
        for (item in items) {
            map.getOrPut(item.bucket) { ArrayList() }.add(item)
        }
        return map.entries.map { (name, list) ->
            Album(name = name, count = list.size, coverItem = list.first())
        }.sortedByDescending { it.count }
    }

    fun sortMedia(items: List<MediaItem>, sort: PhotoSort): List<MediaItem> = when (sort) {
        PhotoSort.NEWEST -> items.sortedByDescending { it.dateAddedSec }
        PhotoSort.OLDEST -> items.sortedBy { it.dateAddedSec }
        PhotoSort.LARGEST -> items.sortedByDescending { it.sizeBytes }
        PhotoSort.NAME -> items.sortedBy { it.name.lowercase(Locale.US) }
    }

    fun sortAlbums(albums: List<Album>, sort: AlbumSort, pinned: Set<String>): List<Album> {
        val comparator = Comparator<Album> { a, b ->
            val aPinned = pinned.contains(a.name)
            val bPinned = pinned.contains(b.name)
            if (aPinned != bPinned) return@Comparator if (aPinned) -1 else 1
            when (sort) {
                AlbumSort.COUNT -> b.count.compareTo(a.count)
                AlbumSort.NAME -> a.name.lowercase(Locale.US).compareTo(b.name.lowercase(Locale.US))
                AlbumSort.NEWEST -> b.coverItem.dateAddedSec.compareTo(a.coverItem.dateAddedSec)
            }
        }
        return albums.sortedWith(comparator)
    }

    fun getPinnedAlbums(context: Context): MutableSet<String> {
        val sp = context.getSharedPreferences("sahl_gallery_prefs", Context.MODE_PRIVATE)
        return (sp.getStringSet("pinned_albums", emptySet()) ?: emptySet()).toMutableSet()
    }

    fun togglePinnedAlbum(context: Context, name: String): Boolean {
        val pinned = getPinnedAlbums(context)
        val added = if (pinned.contains(name)) {
            pinned.remove(name)
            false
        } else {
            pinned.add(name)
            true
        }
        context.getSharedPreferences("sahl_gallery_prefs", Context.MODE_PRIVATE)
            .edit()
            .putStringSet("pinned_albums", pinned)
            .apply()
        return added
    }

    fun filterItems(
        items: List<MediaItem>,
        filter: MediaFilter,
        query: String,
        favorites: Set<Long>
    ): List<MediaItem> {
        val q = query.trim().lowercase(Locale.US)
        return items.filter { item ->
            val matchFilter = when (filter) {
                MediaFilter.ALL -> true
                MediaFilter.PHOTOS -> !item.isVideo
                MediaFilter.VIDEOS -> item.isVideo
                MediaFilter.FAVORITES -> favorites.contains(item.id)
                MediaFilter.LARGE -> item.sizeBytes >= 10L * 1024L * 1024L
            }
            val matchQuery = q.isEmpty() ||
                item.name.lowercase(Locale.US).contains(q) ||
                item.bucket.lowercase(Locale.US).contains(q)
            matchFilter && matchQuery
        }
    }

    fun groupByDate(
        items: List<MediaItem>,
        todayLabel: String,
        yesterdayLabel: String,
        nowMs: Long = System.currentTimeMillis()
    ): List<TimelineEntry> {
        if (items.isEmpty()) return emptyList()
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val todayYear = cal.get(Calendar.YEAR)
        val todayDay = cal.get(Calendar.DAY_OF_YEAR)

        cal.add(Calendar.DAY_OF_YEAR, -1)
        val yestYear = cal.get(Calendar.YEAR)
        val yestDay = cal.get(Calendar.DAY_OF_YEAR)

        val monthFmt = SimpleDateFormat("MMMM yyyy", Locale.getDefault())
        val out = ArrayList<TimelineEntry>(items.size + 16)
        var lastHeader = ""

        for (item in items) {
            cal.timeInMillis = item.dateAddedSec * 1000L
            val y = cal.get(Calendar.YEAR)
            val d = cal.get(Calendar.DAY_OF_YEAR)
            val header = when {
                y == todayYear && d == todayDay -> todayLabel
                y == yestYear && d == yestDay -> yesterdayLabel
                else -> monthFmt.format(Date(item.dateAddedSec * 1000L))
            }
            if (header != lastHeader) {
                out.add(TimelineEntry.Header(header))
                lastHeader = header
            }
            out.add(TimelineEntry.Item(item))
        }
        return out
    }

    fun getFavorites(context: Context): MutableSet<Long> {
        val sp = context.getSharedPreferences("sahl_gallery_favs", Context.MODE_PRIVATE)
        val raw = sp.getStringSet("ids", emptySet()) ?: emptySet()
        return raw.mapNotNull { it.toLongOrNull() }.toMutableSet()
    }

    fun toggleFavorite(context: Context, id: Long): Boolean {
        val favs = getFavorites(context)
        val added = if (favs.contains(id)) {
            favs.remove(id)
            false
        } else {
            favs.add(id)
            true
        }
        context.getSharedPreferences("sahl_gallery_favs", Context.MODE_PRIVATE)
            .edit()
            .putStringSet("ids", favs.map { it.toString() }.toSet())
            .apply()
        return added
    }

    fun sanitizeAlbumName(albumName: String): String {
        val sb = StringBuilder(albumName.length)
        for (ch in albumName) {
            if (ch.code < 32 || ch.code == 127) continue
            if (ch == '/' || ch == '\\') continue
            sb.append(ch)
        }
        var cleaned = sb.toString()
        while (cleaned.contains("..")) {
            cleaned = cleaned.replace("..", "")
        }
        cleaned = cleaned.trim().trim('.')
        return cleaned.ifBlank { "SahlGallery" }
    }

    fun copyToAlbum(context: Context, item: MediaItem, albumName: String): Uri? {
        val safeAlbum = sanitizeAlbumName(albumName)
        val relPath = if (item.isVideo) "Movies/$safeAlbum" else "Pictures/$safeAlbum"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, item.name)
            put(MediaStore.MediaColumns.MIME_TYPE, item.mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val baseUri = if (item.isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val cr = context.contentResolver
        val destUri = cr.insert(baseUri, values) ?: return null
        return try {
            val input = cr.openInputStream(item.uri) ?: throw IOException("Cannot open source stream")
            input.use { ins ->
                val output = cr.openOutputStream(destUri) ?: throw IOException("Cannot open destination stream")
                output.use { out ->
                    ins.copyTo(out)
                    out.flush()
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val updated = cr.update(destUri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                if (updated <= 0) throw IOException("Failed to clear IS_PENDING")
            }
            destUri
        } catch (_: Exception) {
            try { cr.delete(destUri, null, null) } catch (_: Exception) { }
            null
        }
    }

    fun readExifSummary(context: Context, item: MediaItem): String = readExifDetails(context, item).summary

    fun readExifDetails(context: Context, item: MediaItem): ExifDetails {
        val sb = StringBuilder()
        sb.append(item.name).append('\n')
        sb.append("Album: ").append(item.bucket).append('\n')
        sb.append("Size: ").append(formatBytes(item.sizeBytes)).append('\n')
        sb.append("Date: ").append(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(item.dateAddedSec * 1000L))).append('\n')
        var latLong: DoubleArray? = null
        if (!item.isVideo) {
            try {
                context.contentResolver.openInputStream(item.uri)?.use { stream ->
                    val exif = ExifInterface(stream)
                    val w = exif.getAttribute(ExifInterface.TAG_IMAGE_WIDTH)
                    val h = exif.getAttribute(ExifInterface.TAG_IMAGE_LENGTH)
                    if (w != null && h != null && w != "0") sb.append("Resolution: ${w}×${h}\n")
                    val model = exif.getAttribute(ExifInterface.TAG_MODEL)
                    if (!model.isNullOrBlank()) sb.append("Camera: $model\n")
                    val iso = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
                    val f = exif.getAttribute(ExifInterface.TAG_F_NUMBER)
                    val exp = exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)
                    val focal = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH)
                    val details = listOfNotNull(
                        iso?.let { "ISO $it" },
                        f?.let { "f/$it" },
                        exp?.let { "${it}s" },
                        focal?.let { "${it}mm" }
                    )
                    if (details.isNotEmpty()) sb.append(details.joinToString(" · ")).append('\n')
                    latLong = exif.latLong
                    latLong?.let { ll ->
                        sb.append(String.format(Locale.US, "GPS: %.5f, %.5f", ll[0], ll[1]))
                    }
                }
            } catch (_: Exception) { }
        }
        return ExifDetails(sb.toString().trim(), latLong)
    }

    fun getExcludedAlbums(context: Context): Set<String> =
        context.getSharedPreferences("sahl_gallery_prefs", Context.MODE_PRIVATE)
            .getStringSet("excluded_albums", emptySet()) ?: emptySet()

    fun isAlbumExcluded(context: Context, bucket: String): Boolean =
        getExcludedAlbums(context).contains(bucket)

    fun toggleExcludedAlbum(context: Context, bucket: String): Boolean {
        val current = getExcludedAlbums(context).toMutableSet()
        val nowExcluded = if (current.contains(bucket)) {
            current.remove(bucket)
            false
        } else {
            current.add(bucket)
            true
        }
        context.getSharedPreferences("sahl_gallery_prefs", Context.MODE_PRIVATE)
            .edit().putStringSet("excluded_albums", current).apply()
        return nowExcluded
    }

    fun filterOutExcluded(items: List<MediaItem>, excludedAlbums: Set<String>): List<MediaItem> {
        if (excludedAlbums.isEmpty()) return items
        return items.filter { it.bucket !in excludedAlbums }
    }

    fun findOnThisDay(items: List<MediaItem>, nowMs: Long = System.currentTimeMillis()): List<MediaItem> {
        val nowCal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val curYear = nowCal.get(Calendar.YEAR)
        val curMonth = nowCal.get(Calendar.MONTH)
        val curDay = nowCal.get(Calendar.DAY_OF_MONTH)
        val cal = Calendar.getInstance()
        return items.filter { item ->
            cal.timeInMillis = item.dateAddedSec * 1000L
            cal.get(Calendar.YEAR) < curYear &&
                cal.get(Calendar.MONTH) == curMonth &&
                cal.get(Calendar.DAY_OF_MONTH) == curDay
        }
    }

    fun loadTrashedMedia(context: Context): List<TrashedItem> {
        val list = ArrayList<TrashedItem>()
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.SIZE,
            MediaStore.Video.VideoColumns.DURATION,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_EXPIRES
        )
        val args = android.os.Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.Files.FileColumns.MEDIA_TYPE}=? OR ${MediaStore.Files.FileColumns.MEDIA_TYPE}=?")
            putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(
                MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
                MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
            ))
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${MediaStore.MediaColumns.DATE_ADDED} DESC")
        }
        val nowSec = System.currentTimeMillis() / 1000L
        try {
            context.contentResolver.query(
                MediaStore.Files.getContentUri("external"),
                projection,
                args,
                null
            )?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val iType = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                val iName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val iBucket = c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                val iDate = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                val iSize = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val iDur = c.getColumnIndexOrThrow(MediaStore.Video.VideoColumns.DURATION)
                val iMime = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val iExp = c.getColumnIndex(MediaStore.MediaColumns.DATE_EXPIRES)
                while (c.moveToNext()) {
                    val id = c.getLong(iId)
                    val isVideo = c.getInt(iType) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    val baseUri = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    val uri = ContentUris.withAppendedId(baseUri, id)
                    val expSec = if (iExp >= 0) c.getLong(iExp) else (nowSec + 30L * 86400L)
                    val days = (((expSec - nowSec) / 86400L).toInt()).coerceIn(0, 30)
                    val media = MediaItem(
                        id = id,
                        uriString = uri.toString(),
                        name = c.getString(iName) ?: "",
                        bucket = c.getString(iBucket) ?: "Trash",
                        dateAddedSec = c.getLong(iDate),
                        sizeBytes = c.getLong(iSize),
                        durationMs = c.getLong(iDur),
                        isVideo = isVideo,
                        mimeType = c.getString(iMime) ?: if (isVideo) "video/mp4" else "image/jpeg"
                    )
                    list.add(TrashedItem(media, days))
                }
            }
        } catch (_: Exception) { }
        return list
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }

    fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val m = totalSec / 60
        val s = totalSec % 60
        return String.format(Locale.US, "%d:%02d", m, s)
    }

    fun decodeSampledBitmap(context: Context, uri: Uri, maxPixels: Long = 16_000_000L): Bitmap? {
        return try {
            val cr = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val total = bounds.outWidth.toLong() * bounds.outHeight.toLong()
            if (total <= 0L) return null
            var sample = 1
            while (total / (sample * sample) > maxPixels) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
            val rot = try {
                cr.openInputStream(uri)?.use { s ->
                    when (ExifInterface(s).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                        else -> 0f
                    }
                } ?: 0f
            } catch (_: Exception) { 0f }
            if (rot == 0f) return bmp
            val m = Matrix().apply { postRotate(rot) }
            Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true).also {
                if (it !== bmp) bmp.recycle()
            }
        } catch (_: Exception) {
            null
        }
    }

    // --- Private Vault (app-private storage) ---
    fun vaultDir(context: Context): File = File(context.filesDir, "vault").apply { mkdirs() }

    fun listVaultFiles(context: Context): List<File> =
        vaultDir(context).listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun moveToVault(context: Context, item: MediaItem): File? {
        return try {
            val ext = item.name.substringAfterLast('.', if (item.isVideo) "mp4" else "jpg")
            val dest = File(vaultDir(context), "VAULT_${System.currentTimeMillis()}.$ext")
            context.contentResolver.openInputStream(item.uri)?.use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            dest
        } catch (_: Exception) {
            null
        }
    }

    fun detectVaultMimeType(file: File): String {
        val ext = file.extension.lowercase(Locale.US)
        val fromMap = if (ext.isNotEmpty()) {
            try { MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) } catch (_: Exception) { null }
        } else null
        if (!fromMap.isNullOrBlank() && (fromMap.startsWith("video/") || fromMap.startsWith("image/"))) {
            return fromMap
        }
        return when (ext) {
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "3gp", "3gpp" -> "video/3gpp"
            "mov" -> "video/quicktime"
            "avi" -> "video/x-msvideo"
            "ts", "mts" -> "video/mp2t"
            "mpeg", "mpg" -> "video/mpeg"
            "flv" -> "video/x-flv"
            "wmv" -> "video/x-ms-wmv"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            "avif" -> "image/avif"
            "bmp" -> "image/bmp"
            "dng" -> "image/x-adobe-dng"
            "jpg", "jpeg" -> "image/jpeg"
            else -> "image/jpeg"
        }
    }

    fun isVaultVideoFile(file: File): Boolean = detectVaultMimeType(file).startsWith("video/")

    fun restoreFromVault(context: Context, file: File): Boolean {
        if (!file.exists() || !file.isFile) return false
        val mime = detectVaultMimeType(file)
        val isVideo = mime.startsWith("video/")
        val displayName = file.name.removePrefix("VAULT_").ifBlank { file.name }
        val relPath = if (isVideo) "Movies/SahlGallery" else "Pictures/SahlGallery"
        val collection = if (isVideo) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val cr = context.contentResolver
        val uri = cr.insert(collection, values) ?: return false
        return try {
            val expectedSize = file.length()
            val copied = file.inputStream().use { input ->
                val out = cr.openOutputStream(uri) ?: throw IOException("Cannot open output stream")
                out.use { output ->
                    val bytes = input.copyTo(output)
                    output.flush()
                    bytes
                }
            }
            if (copied < expectedSize) {
                throw IOException("Incomplete restore copy: $copied < $expectedSize")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val updated = cr.update(
                    uri,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null,
                    null
                )
                if (updated <= 0) throw IOException("Failed to clear IS_PENDING")
            }
            file.delete()
            true
        } catch (_: Exception) {
            try { cr.delete(uri, null, null) } catch (_: Exception) { }
            false
        }
    }

    fun shareUri(context: Context, uri: Uri, mimeType: String) {
        val i = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(i, null))
    }

    fun shareMultiple(context: Context, items: List<MediaItem>) {
        if (items.isEmpty()) return
        if (items.size == 1) {
            shareUri(context, items[0].uri, items[0].mimeType)
            return
        }
        val allImages = items.all { !it.isVideo }
        val allVideos = items.all { it.isVideo }
        val mime = when {
            allImages -> "image/*"
            allVideos -> "video/*"
            else -> "*/*"
        }
        val uris = ArrayList<Uri>(items.size)
        items.forEach { uris.add(it.uri) }
        val i = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = mime
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(i, null))
    }
}
