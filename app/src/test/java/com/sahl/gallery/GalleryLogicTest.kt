package com.sahl.gallery

import android.graphics.RectF
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class GalleryLogicTest {
    private fun item(
        id: Long,
        name: String,
        bucket: String,
        dateSec: Long,
        size: Long = 100_000L,
        isVideo: Boolean = false
    ) = MediaItem(
        id = id,
        uriString = "content://media/external/images/media/$id",
        name = name,
        bucket = bucket,
        dateAddedSec = dateSec,
        sizeBytes = size,
        durationMs = if (isVideo) 65_000L else 0L,
        isVideo = isVideo,
        mimeType = if (isVideo) "video/mp4" else "image/jpeg"
    )

    @Test
    fun albumAggregationSortsByCount() {
        val list = listOf(
            item(1, "a.jpg", "Camera", 100),
            item(2, "b.jpg", "SahlCamera", 200),
            item(3, "c.jpg", "SahlCamera", 300)
        )
        val albums = MediaRepo.buildAlbums(list)
        assertEquals(2, albums.size)
        assertEquals("SahlCamera", albums[0].name)
        assertEquals(2, albums[0].count)
    }

    @Test
    fun filterItemsSupportsTypeFavoritesAndQuery() {
        val list = listOf(
            item(1, "sunset.jpg", "Camera", 100, size = 20_000_000L),
            item(2, "clip.mp4", "SahlCamera", 200, isVideo = true),
            item(3, "doc.png", "Screenshots", 300)
        )
        val favs = setOf(3L)
        assertEquals(1, MediaRepo.filterItems(list, MediaFilter.VIDEOS, "", favs).size)
        assertEquals(1, MediaRepo.filterItems(list, MediaFilter.FAVORITES, "", favs).size)
        assertEquals(1, MediaRepo.filterItems(list, MediaFilter.LARGE, "", favs).size)
        assertEquals(1, MediaRepo.filterItems(list, MediaFilter.ALL, "sahl", favs).size)
    }

    @Test
    fun dateGroupingCreatesTodayAndYesterdayHeaders() {
        val nowMs = 1_700_000_000_000L
        val nowSec = nowMs / 1000L
        val list = listOf(
            item(1, "today.jpg", "Camera", nowSec - 60),
            item(2, "yest.jpg", "Camera", nowSec - 86_400L)
        )
        val grouped = MediaRepo.groupByDate(list, "Today", "Yesterday", nowMs)
        assertTrue(grouped[0] is TimelineEntry.Header)
        assertEquals("Today", (grouped[0] as TimelineEntry.Header).title)
        assertTrue(grouped.any { it is TimelineEntry.Header && it.title == "Yesterday" })
    }

    @Test
    fun cropAndDurationFormattingWork() {
        val rect = PhotoEditorMath.computeCenteredCropRect(4000, 3000, 1f)
        assertEquals(3000, rect.width)
        assertEquals(3000, rect.height)
        assertEquals(500, rect.left)
        assertEquals("1:05", MediaRepo.formatDuration(65_000L))
    }

    @Test
    fun duplicateHashDetectsIdenticalAndDifferentImages() {
        val gradientA = IntArray(72) { idx ->
            val x = idx % 9
            val v = x * 25
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val gradientB = IntArray(72) { idx ->
            val x = idx % 9
            val v = x * 24 + 5
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val reverse = IntArray(72) { idx ->
            val x = 8 - (idx % 9)
            val v = x * 25
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val hA = DuplicateFinder.computeDHash(gradientA)
        val hB = DuplicateFinder.computeDHash(gradientB)
        val hRev = DuplicateFinder.computeDHash(reverse)
        assertEquals(0, DuplicateFinder.hammingDistance(hA, hB))
        assertTrue(DuplicateFinder.hammingDistance(hA, hRev) > 20)
    }

    @Test
    fun sortingAndPinnedAlbumsWork() {
        val items = listOf(
            item(1, "z.jpg", "Camera", 100, size = 500),
            item(2, "a.jpg", "Downloads", 300, size = 200),
            item(3, "m.jpg", "Downloads", 200, size = 900)
        )
        assertEquals("a.jpg", MediaRepo.sortMedia(items, PhotoSort.NAME).first().name)
        assertEquals(3L, MediaRepo.sortMedia(items, PhotoSort.LARGEST).first().id)
        assertEquals(1L, MediaRepo.sortMedia(items, PhotoSort.OLDEST).first().id)

        val albums = MediaRepo.buildAlbums(items)
        val sortedByNamePinned = MediaRepo.sortAlbums(albums, AlbumSort.NAME, setOf("Downloads"))
        assertEquals("Downloads", sortedByNamePinned.first().name)
        val sortedCameraPinned = MediaRepo.sortAlbums(albums, AlbumSort.COUNT, setOf("Camera"))
        assertEquals("Camera", sortedCameraPinned.first().name)
    }

    @Test
    fun straightenScaleAndCropConstraintWork() {
        assertEquals(1f, PhotoEditorMath.computeStraightenScale(1000, 1000, 0f), 0.001f)
        val scale15 = PhotoEditorMath.computeStraightenScale(1000, 1000, 15f)
        assertTrue(scale15 > 1.2f)

        val constrained = PhotoEditorMath.constrainCropRect(RectF(-0.2f, 0.1f, 0.8f, 0.9f), 1f)
        assertTrue(constrained.left >= 0f && constrained.right <= 1f)
        assertEquals(constrained.width(), constrained.height(), 0.01f)
    }

    @Test
    fun excludedAlbumsAndOnThisDayWork() {
        val list = listOf(
            item(1, "a.jpg", "Camera", 100),
            item(2, "b.jpg", "WhatsApp Images", 200)
        )
        val filtered = MediaRepo.filterOutExcluded(list, setOf("WhatsApp Images"))
        assertEquals(1, filtered.size)
        assertEquals("Camera", filtered[0].bucket)

        val cal = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 29, 10, 0, 0) }
        val nowMs = cal.timeInMillis
        val calLastYear = Calendar.getInstance().apply { set(2025, Calendar.NOVEMBER, 29, 14, 0, 0) }
        val calOtherDay = Calendar.getInstance().apply { set(2025, Calendar.NOVEMBER, 28, 14, 0, 0) }
        val memories = MediaRepo.findOnThisDay(
            listOf(
                item(10, "same.jpg", "Camera", calLastYear.timeInMillis / 1000L),
                item(11, "diff.jpg", "Camera", calOtherDay.timeInMillis / 1000L),
                item(12, "today.jpg", "Camera", nowMs / 1000L)
            ),
            nowMs = nowMs
        )
        assertEquals(1, memories.size)
        assertEquals(10L, memories[0].id)
    }

    @Test
    fun sharpnessAndDarkDetectionWork() {
        val darkFlat = IntArray(25) { 0xFF050505.toInt() }
        val sharpCheck = IntArray(25) { i -> if (i % 2 == 0) 0xFFFFFFFF.toInt() else 0xFF000000.toInt() }
        assertTrue(DuplicateFinder.computeMeanLuma(darkFlat) < 10f)
        assertEquals(0f, DuplicateFinder.computeSharpness(darkFlat, 5, 5), 0.01f)
        assertTrue(DuplicateFinder.computeSharpness(sharpCheck, 5, 5) > 1000f)

        val ordered = DuplicateFinder.orderGroupSharpestFirst(
            listOf(item(1, "blurry.jpg", "Camera", 100) to 5f, item(2, "sharp.jpg", "Camera", 90) to 120f)
        )
        assertEquals(2L, ordered[0].id)
    }

    @Test
    fun effectiveDatePrefersDateTakenOverDateAdded() {
        assertEquals(1700000000L, MediaRepo.resolveEffectiveDateSec(1700000000_000L, 1750000000L))
        assertEquals(1750000000L, MediaRepo.resolveEffectiveDateSec(0L, 1750000000L))
    }

    @Test
    fun mergeOrPrependMaintainsDescendingOrderWithoutDuplicates() {
        val existing = listOf(
            item(2, "b.jpg", "SahlCamera", 200),
            item(1, "a.jpg", "Camera", 100)
        )
        val newest = item(3, "c.jpg", "SahlCamera", 300)
        val prepended = MediaRepo.mergeOrPrepend(existing, newest)
        assertEquals(listOf(3L, 2L, 1L), prepended.map { it.id })

        val updated = item(2, "b_updated.jpg", "SahlCamera", 250)
        val replaced = MediaRepo.mergeOrPrepend(prepended, updated)
        assertEquals(listOf(3L, 2L, 1L), replaced.map { it.id })
        assertEquals("b_updated.jpg", replaced[1].name)

        val older = item(4, "old.jpg", "Camera", 150)
        val inserted = MediaRepo.mergeOrPrepend(replaced, older)
        assertEquals(listOf(3L, 2L, 4L, 1L), inserted.map { it.id })
    }
}
