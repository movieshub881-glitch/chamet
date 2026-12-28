package com.chamet.autologger.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BitmapPreprocessorTest {

    @Test
    fun `maps visible overlay screen rect accurately across 2 percent top crop and 1280 scaling`() {
        // 1440 x 3120 screen: topCrop = (3120 * 0.02).toInt() = 62 -> cropH = 3058
        // Scaled width = 1280 -> ratio = 1280 / 1440 = 0.8888889 -> outputHeight = (3058 * ratio) = 2718
        val bounds = BitmapPreprocessor.computeOutputMaskBounds(
            sourceWidth = 1440,
            sourceHeight = 3120,
            topCropPx = 62,
            outputWidth = 1280,
            outputHeight = 2718,
            overlayLeft = 24,
            overlayTop = 180,
            overlayRight = 210,
            overlayBottom = 366,
            paddingPx = 6
        )

        assertNotNull(bounds)
        val mask = bounds!!
        // Left = ((24 - 6) * 1280 / 1440) = 16
        assertEquals(16, mask.left)
        // Top = ((180 - 62 - 6) * 2718 / 3058) = (112 * 2718 / 3058) = 99
        assertEquals(99, mask.top)
        assertTrue(mask.contains(100, 200))
        assertFalse(mask.contains(10, 200))
    }

    @Test
    fun `clamps partially off-screen overlay rects and ignores empty rects`() {
        val clamped = BitmapPreprocessor.computeOutputMaskBounds(
            sourceWidth = 1080,
            sourceHeight = 1920,
            topCropPx = 38,
            outputWidth = 1080,
            outputHeight = 1882,
            overlayLeft = 0,
            overlayTop = 10,
            overlayRight = 150,
            overlayBottom = 140,
            paddingPx = 6
        )

        assertNotNull(clamped)
        assertEquals(0, clamped!!.left)
        assertEquals(0, clamped.top)
        assertEquals(156, clamped.right)
        assertEquals(108, clamped.bottom)

        assertNull(
            BitmapPreprocessor.computeOutputMaskBounds(
                sourceWidth = 1080,
                sourceHeight = 1920,
                topCropPx = 38,
                outputWidth = 1080,
                outputHeight = 1882,
                overlayLeft = 100,
                overlayTop = 100,
                overlayRight = 100,
                overlayBottom = 200
            )
        )
    }

    @Test
    fun `computeScaledDimensions caps largest side to 720px without upscaling smaller bitmaps`() {
        val (wPortrait, hPortrait) = BitmapPreprocessor.computeScaledDimensions(1080, 2400, 720)
        assertEquals(720, hPortrait)
        assertEquals(324, wPortrait)

        val (wLandscape, hLandscape) = BitmapPreprocessor.computeScaledDimensions(1920, 1080, 720)
        assertEquals(720, wLandscape)
        assertEquals(405, hLandscape)

        val (wSmall, hSmall) = BitmapPreprocessor.computeScaledDimensions(480, 640, 720)
        assertEquals(480, wSmall)
        assertEquals(640, hSmall)
    }
}
