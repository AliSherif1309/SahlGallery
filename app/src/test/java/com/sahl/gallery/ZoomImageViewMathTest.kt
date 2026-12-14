package com.sahl.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomImageViewMathTest {
    @Test
    fun computeFitCenterResetsScaleCleanlyAcrossAspectRatioChanges() {
        val thumbFit = ZoomFitCalculator.computeFitCenter(1080f, 2400f, 360f, 360f)
        assertNotNull(thumbFit)
        assertEquals(3.0f, thumbFit!!.scale, 0.0001f)
        assertEquals(0f, thumbFit.translateX, 0.01f)
        assertEquals(660f, thumbFit.translateY, 0.01f)

        val fullLandscapeFit = ZoomFitCalculator.computeFitCenter(1080f, 2400f, 4000f, 3000f)
        assertNotNull(fullLandscapeFit)
        assertEquals(0.27f, fullLandscapeFit!!.scale, 0.0001f)
        assertEquals(0f, fullLandscapeFit.translateX, 0.01f)
        assertEquals(795f, fullLandscapeFit.translateY, 0.01f)

        val fullPortraitFit = ZoomFitCalculator.computeFitCenter(1080f, 2400f, 1500f, 4000f)
        assertNotNull(fullPortraitFit)
        assertEquals(0.6f, fullPortraitFit!!.scale, 0.0001f)
        assertEquals(90f, fullPortraitFit.translateX, 0.01f)
        assertEquals(0f, fullPortraitFit.translateY, 0.01f)
    }

    @Test
    fun computeFitCenterReturnsNullForNonPositiveDimensions() {
        assertNull(ZoomFitCalculator.computeFitCenter(0f, 2400f, 1000f, 1000f))
        assertNull(ZoomFitCalculator.computeFitCenter(1080f, 0f, 1000f, 1000f))
        assertNull(ZoomFitCalculator.computeFitCenter(1080f, 2400f, 0f, 1000f))
        assertNull(ZoomFitCalculator.computeFitCenter(1080f, 2400f, 1000f, -1f))
    }

    @Test
    fun shouldResetFitDetectsDimensionChangesAndIgnoresSameSize() {
        assertTrue(ZoomFitCalculator.shouldResetFit(360, 360, 4000, 3000))
        assertTrue(ZoomFitCalculator.shouldResetFit(4000, 3000, 3000, 4000))
        assertTrue(ZoomFitCalculator.shouldResetFit(4000, 3000, 0, 0))
        assertFalse(ZoomFitCalculator.shouldResetFit(4000, 3000, 4000, 3000))
    }

    @Test
    fun constrainTranslationCentersUnzoomedAndClampsZoomedPan() {
        val centered = ZoomFitCalculator.constrainTranslation(
            tx = 50f,
            ty = -20f,
            contentWidth = 800f,
            contentHeight = 1200f,
            viewWidth = 1080f,
            viewHeight = 2400f
        )
        assertEquals(140f, centered.first, 0.01f)
        assertEquals(600f, centered.second, 0.01f)

        val clampedMin = ZoomFitCalculator.constrainTranslation(
            tx = -2000f,
            ty = -3000f,
            contentWidth = 2000f,
            contentHeight = 3000f,
            viewWidth = 1080f,
            viewHeight = 2400f
        )
        assertEquals(-920f, clampedMin.first, 0.01f)
        assertEquals(-600f, clampedMin.second, 0.01f)

        val clampedMax = ZoomFitCalculator.constrainTranslation(
            tx = 250f,
            ty = 400f,
            contentWidth = 2000f,
            contentHeight = 3000f,
            viewWidth = 1080f,
            viewHeight = 2400f
        )
        assertEquals(0f, clampedMax.first, 0.01f)
        assertEquals(0f, clampedMax.second, 0.01f)
    }
}
