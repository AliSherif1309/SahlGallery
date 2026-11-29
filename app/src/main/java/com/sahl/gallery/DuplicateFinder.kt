package com.sahl.gallery

import android.content.Context
import android.graphics.Bitmap
import android.util.Size
import java.io.File

data class ScanResult(
    val duplicateGroups: List<List<MediaItem>>,
    val blurryOrDark: List<MediaItem>
)

/**
 * Full-library perceptual difference-hash (dHash) duplicate + blurry/dark detector
 * with a persistent local cache (`dhash_cache_v1.tsv`).
 */
object DuplicateFinder {
    private data class CachedMetrics(
        val sizeBytes: Long,
        val dateAddedSec: Long,
        val hash: Long,
        val sharpness: Float,
        val meanLuma: Float
    )

    fun computeDHash(pixels9x8: IntArray): Long {
        if (pixels9x8.size < 72) return 0L
        var hash = 0L
        var bit = 0
        for (y in 0 until 8) {
            val rowStart = y * 9
            for (x in 0 until 8) {
                val c1 = pixels9x8[rowStart + x]
                val c2 = pixels9x8[rowStart + x + 1]
                val l1 = 77 * ((c1 ushr 16) and 0xFF) + 150 * ((c1 ushr 8) and 0xFF) + 29 * (c1 and 0xFF)
                val l2 = 77 * ((c2 ushr 16) and 0xFF) + 150 * ((c2 ushr 8) and 0xFF) + 29 * (c2 and 0xFF)
                if (l1 > l2) {
                    hash = hash or (1L shl bit)
                }
                bit++
            }
        }
        return hash
    }

    fun computeSharpness(pixels: IntArray, width: Int, height: Int): Float {
        if (width < 3 || height < 3 || pixels.size < width * height) return 0f
        var sumSq = 0.0
        var count = 0
        for (y in 1 until height - 1) {
            val row = y * width
            for (x in 1 until width - 1) {
                val i = row + x
                val c = luma(pixels[i])
                val up = luma(pixels[i - width])
                val dn = luma(pixels[i + width])
                val lf = luma(pixels[i - 1])
                val rt = luma(pixels[i + 1])
                val lap = 4 * c - up - dn - lf - rt
                sumSq += lap * lap.toDouble()
                count++
            }
        }
        return if (count > 0) (sumSq / count).toFloat() else 0f
    }

    fun computeMeanLuma(pixels: IntArray): Float {
        if (pixels.isEmpty()) return 0f
        var sum = 0L
        for (c in pixels) {
            sum += luma(c)
        }
        return sum.toFloat() / pixels.size.toFloat()
    }

    private fun luma(c: Int): Int {
        val r = (c ushr 16) and 0xFF
        val g = (c ushr 8) and 0xFF
        val b = c and 0xFF
        return (77 * r + 150 * g + 29 * b) ushr 8
    }

    fun hammingDistance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    fun orderGroupSharpestFirst(itemsWithSharpness: List<Pair<MediaItem, Float>>): List<MediaItem> =
        itemsWithSharpness.sortedByDescending { it.second }.map { it.first }

    fun scanLibrary(
        context: Context,
        photos: List<MediaItem>,
        onProgress: ((done: Int, total: Int) -> Unit)? = null
    ): ScanResult {
        val candidates = photos.filter { !it.isVideo }
        val cacheFile = File(context.filesDir, "dhash_cache_v1.tsv")
        val cache = loadCache(cacheFile)
        val newCache = HashMap<Long, CachedMetrics>(candidates.size)

        val hashed = ArrayList<Triple<MediaItem, Long, Float>>(candidates.size)
        val blurryOrDark = ArrayList<MediaItem>()
        val buf9x8 = IntArray(72)
        val total = candidates.size

        candidates.forEachIndexed { index, item ->
            val cached = cache[item.id]
            val metrics = if (cached != null && cached.sizeBytes == item.sizeBytes && cached.dateAddedSec == item.dateAddedSec) {
                cached
            } else {
                val bmp = try {
                    context.contentResolver.loadThumbnail(item.uri, Size(64, 64), null)
                } catch (_: Exception) {
                    null
                }
                if (bmp != null) {
                    val w = bmp.width
                    val h = bmp.height
                    val px = IntArray(w * h)
                    bmp.getPixels(px, 0, w, 0, 0, w, h)
                    val sharp = computeSharpness(px, w, h)
                    val mean = computeMeanLuma(px)

                    val scaled = Bitmap.createScaledBitmap(bmp, 9, 8, true)
                    scaled.getPixels(buf9x8, 0, 9, 0, 0, 9, 8)
                    scaled.recycle()
                    if (bmp !== scaled) bmp.recycle()
                    CachedMetrics(item.sizeBytes, item.dateAddedSec, computeDHash(buf9x8), sharp, mean)
                } else {
                    null
                }
            }

            if (metrics != null) {
                newCache[item.id] = metrics
                hashed.add(Triple(item, metrics.hash, metrics.sharpness))
                if (metrics.sharpness < 18f || metrics.meanLuma < 16f) {
                    blurryOrDark.add(item)
                }
            }

            if (index % 25 == 0 || index == total - 1) {
                onProgress?.invoke(index + 1, total)
            }
        }

        saveCache(cacheFile, newCache)

        val used = BooleanArray(hashed.size)
        val groups = ArrayList<List<MediaItem>>()
        for (i in hashed.indices) {
            if (used[i]) continue
            val (itemA, hashA, sharpA) = hashed[i]
            val group = mutableListOf(itemA to sharpA)
            for (j in i + 1 until hashed.size) {
                if (used[j]) continue
                if (hammingDistance(hashA, hashed[j].second) <= 6) {
                    used[j] = true
                    group.add(hashed[j].first to hashed[j].third)
                }
            }
            if (group.size > 1) {
                used[i] = true
                groups.add(orderGroupSharpestFirst(group))
            }
        }
        return ScanResult(groups, blurryOrDark)
    }

    private fun loadCache(file: File): Map<Long, CachedMetrics> {
        if (!file.exists()) return emptyMap()
        val map = HashMap<Long, CachedMetrics>()
        try {
            file.forEachLine { line ->
                val parts = line.split('\t')
                if (parts.size >= 6) {
                    val id = parts[0].toLongOrNull() ?: return@forEachLine
                    val size = parts[1].toLongOrNull() ?: return@forEachLine
                    val date = parts[2].toLongOrNull() ?: return@forEachLine
                    val hash = parts[3].toLongOrNull() ?: return@forEachLine
                    val sharp = parts[4].toFloatOrNull() ?: return@forEachLine
                    val luma = parts[5].toFloatOrNull() ?: return@forEachLine
                    map[id] = CachedMetrics(size, date, hash, sharp, luma)
                }
            }
        } catch (_: Exception) { }
        return map
    }

    private fun saveCache(file: File, map: Map<Long, CachedMetrics>) {
        try {
            file.bufferedWriter().use { out ->
                for ((id, m) in map) {
                    out.write("$id\t${m.sizeBytes}\t${m.dateAddedSec}\t${m.hash}\t${m.sharpness}\t${m.meanLuma}\n")
                }
            }
        } catch (_: Exception) { }
    }
}
