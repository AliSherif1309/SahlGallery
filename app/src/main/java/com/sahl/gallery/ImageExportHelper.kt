package com.sahl.gallery

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File

enum class CompressPreset(val label: String, val maxBytes: Long?, val maxEdgePx: Int?) {
    UNDER_500KB("< 500 KB", 500L * 1024L, 1600),
    UNDER_1MB("< 1 MB", 1024L * 1024L, 2048),
    MAX_1080P("1080p", null, 1920),
    CUSTOM("Custom", null, null)
}

data class ExportResult(
    val uri: Uri,
    val sizeBytes: Long,
    val width: Int,
    val height: Int
)

object ImageExportHelper {
    private const val MAX_SHARED_CACHE_FILES = 10
    private const val MAX_SHARED_CACHE_AGE_MS = 24L * 60L * 60L * 1000L

    private fun pruneSharedCache(dir: File, nowMs: Long = System.currentTimeMillis()) {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        val cutoff = nowMs - MAX_SHARED_CACHE_AGE_MS
        val kept = ArrayList<File>(files.size)
        for (f in files) {
            if (f.lastModified() < cutoff) {
                try { f.delete() } catch (_: Exception) { }
            } else {
                kept.add(f)
            }
        }
        if (kept.size > MAX_SHARED_CACHE_FILES) {
            kept.sortByDescending { it.lastModified() }
            for (i in MAX_SHARED_CACHE_FILES until kept.size) {
                try { kept[i].delete() } catch (_: Exception) { }
            }
        }
    }

    fun stripMetadataToCache(context: Context, item: MediaItem): Uri? {
        val bmp = MediaRepo.decodeSampledBitmap(context, item.uri, maxPixels = 16_000_000L) ?: return null
        return try {
            val dir = File(context.cacheDir, "shared").apply { mkdirs() }
            val outFile = File(dir, "clean_${System.currentTimeMillis()}.jpg")
            val ok = outFile.outputStream().use { os ->
                val compressed = bmp.compress(Bitmap.CompressFormat.JPEG, 95, os)
                os.flush()
                compressed
            }
            if (!ok) {
                try { outFile.delete() } catch (_: Exception) { }
                return null
            }
            pruneSharedCache(dir)
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
        } catch (_: Exception) {
            null
        } finally {
            bmp.recycle()
        }
    }

    fun compressImage(
        context: Context,
        item: MediaItem,
        preset: CompressPreset,
        customQuality: Int = 80,
        saveToGallery: Boolean = false
    ): ExportResult? {
        var bmp = MediaRepo.decodeSampledBitmap(context, item.uri, maxPixels = 16_000_000L) ?: return null
        try {
            val maxEdge = preset.maxEdgePx
            if (maxEdge != null && (bmp.width > maxEdge || bmp.height > maxEdge)) {
                val scale = maxEdge.toFloat() / maxOf(bmp.width, bmp.height).toFloat()
                val nw = (bmp.width * scale).toInt().coerceAtLeast(1)
                val nh = (bmp.height * scale).toInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(bmp, nw, nh, true)
                if (scaled !== bmp) bmp.recycle()
                bmp = scaled
            }

            val baos = ByteArrayOutputStream()
            var q = if (preset == CompressPreset.CUSTOM) customQuality.coerceIn(10, 100) else 90
            bmp.compress(Bitmap.CompressFormat.JPEG, q, baos)

            val budget = preset.maxBytes
            if (budget != null) {
                while (baos.size() > budget && q > 25) {
                    q -= 10
                    baos.reset()
                    bmp.compress(Bitmap.CompressFormat.JPEG, q, baos)
                }
                if (baos.size() > budget) {
                    val ratio = kotlin.math.sqrt(budget.toDouble() / baos.size().toDouble()).toFloat().coerceIn(0.35f, 0.9f)
                    val nw = (bmp.width * ratio).toInt().coerceAtLeast(1)
                    val nh = (bmp.height * ratio).toInt().coerceAtLeast(1)
                    val smaller = Bitmap.createScaledBitmap(bmp, nw, nh, true)
                    if (smaller !== bmp) bmp.recycle()
                    bmp = smaller
                    baos.reset()
                    bmp.compress(Bitmap.CompressFormat.JPEG, q.coerceAtLeast(55), baos)
                }
            }

            val bytes = baos.toByteArray()
            val outW = bmp.width
            val outH = bmp.height

            val uri: Uri = if (saveToGallery) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "IMG_${System.currentTimeMillis()}_compressed")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/SahlGallery")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                }
                val cr = context.contentResolver
                val dest = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
                try {
                    val out = cr.openOutputStream(dest) ?: throw java.io.IOException("Cannot open output stream")
                    out.use {
                        it.write(bytes)
                        it.flush()
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val updated = cr.update(dest, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                        if (updated <= 0) throw java.io.IOException("Failed to clear IS_PENDING")
                    }
                    dest
                } catch (e: Exception) {
                    try { cr.delete(dest, null, null) } catch (_: Exception) { }
                    throw e
                }
            } else {
                val dir = File(context.cacheDir, "shared").apply { mkdirs() }
                val outFile = File(dir, "compressed_${System.currentTimeMillis()}.jpg")
                outFile.writeBytes(bytes)
                pruneSharedCache(dir)
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
            }
            return ExportResult(uri, bytes.size.toLong(), outW, outH)
        } catch (_: Exception) {
            return null
        } finally {
            bmp.recycle()
        }
    }
}
