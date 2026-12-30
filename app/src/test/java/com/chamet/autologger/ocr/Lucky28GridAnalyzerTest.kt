package com.chamet.autologger.ocr

import com.chamet.autologger.domain.model.Lucky28GridGeometry
import com.chamet.autologger.domain.model.Lucky28TickState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class Lucky28GridAnalyzerTest {

    private class ArrayPixelGrid(
        override val width: Int,
        override val height: Int,
        private val pixels: IntArray
    ) : Lucky28GridAnalyzer.PixelGrid {
        override fun getPixel(x: Int, y: Int): Int = pixels[y * width + x]
    }

    private val analyzer = Lucky28GridAnalyzer()

    private val geometry = Lucky28GridGeometry(
        x0 = 65f,
        dx = 98f,
        y0 = 816f,
        dy = 96f,
        inlierCount = 27,
        isCalibratedFromOcr = true
    )

    @Test
    fun analyzeGrid_distinguishesRedYellowWhiteAndEmptyBars() {
        val w = 720
        val h = 1568
        val purpleBg = rgb(100, 57, 136)
        val redBar = rgb(230, 81, 128)
        val yellowBar = rgb(250, 200, 66)
        val whiteBar = rgb(245, 245, 245)

        val pixels = IntArray(w * h) { purpleBg }

        // Cells 7 and 11 -> Full RED underline bar
        drawBar(pixels, w, h, cellNum = 7, color = redBar, startOffset = -28, endOffset = 28)
        drawBar(pixels, w, h, cellNum = 11, color = redBar, startOffset = -28, endOffset = 28)

        // Cell 14 -> WHITE left + YELLOW overflow past midpoint tick
        drawBar(pixels, w, h, cellNum = 14, color = whiteBar, startOffset = -28, endOffset = 0)
        drawBar(pixels, w, h, cellNum = 14, color = yellowBar, startOffset = 1, endOffset = 14)

        // Cell 16 -> WHITE safe fill up to midpoint tick
        drawBar(pixels, w, h, cellNum = 16, color = whiteBar, startOffset = -28, endOffset = 0)

        // Cell 20 -> No bar (pure purple background)

        val scan = analyzer.analyzeGrid(ArrayPixelGrid(w, h, pixels), geometry)

        assertEquals(28, scan.cells.size)
        assertEquals(setOf(7, 11), scan.liveRedNumbers)
        assertEquals(Lucky28TickState.RED, scan.cells[7].tickState)
        assertTrue(scan.cells[7].isRedNow)
        assertEquals(Lucky28TickState.RED, scan.cells[11].tickState)
        assertEquals(Lucky28TickState.YELLOW, scan.cells[14].tickState)
        assertTrue(scan.cells[14].yellowOverflowRatio > 0.15)
        assertEquals(Lucky28TickState.WHITE, scan.cells[16].tickState)
        assertFalse(scan.cells[16].isRedNow)
        assertEquals(Lucky28TickState.NONE, scan.cells[20].tickState)
    }

    @Test
    fun analyzeGrid_skipsCellsCoveredByFloatingOverlayMaskBounds() {
        val w = 720
        val h = 1568
        val purpleBg = rgb(100, 57, 136)
        val redBar = rgb(230, 81, 128)
        val pixels = IntArray(w * h) { purpleBg }

        // Draw red bar under cell 16 (row=2, col=2 => cx=261, cy=1008, nominalBarY=1051)
        drawBar(pixels, w, h, cellNum = 16, color = redBar, startOffset = -28, endOffset = 28)

        val row = 16 / 7
        val col = 16 % 7
        val cx = geometry.centerXFor(col).roundToInt()
        val barY = (geometry.centerYFor(row) + geometry.dy * 0.448f).roundToInt()

        val mask = BitmapPreprocessor.MaskBounds(
            left = cx - 40,
            top = barY - 25,
            right = cx + 40,
            bottom = barY + 25
        )

        val scan = analyzer.analyzeGrid(ArrayPixelGrid(w, h, pixels), geometry, maskedRect = mask)

        assertTrue(scan.cells[16].isMaskedByOverlay)
        assertFalse(16 in scan.liveRedNumbers)
        assertEquals(1, scan.maskedCellCount)
    }

    private fun drawBar(
        pixels: IntArray,
        w: Int,
        h: Int,
        cellNum: Int,
        color: Int,
        startOffset: Int,
        endOffset: Int
    ) {
        val row = cellNum / 7
        val col = cellNum % 7
        val cx = geometry.centerXFor(col).roundToInt()
        val cy = geometry.centerYFor(row).roundToInt()
        val barY = (cy + geometry.dy * 0.448f).roundToInt()
        for (y in (barY - 1).coerceAtLeast(0)..(barY + 2).coerceAtMost(h - 1)) {
            for (x in (cx + startOffset).coerceAtLeast(0)..(cx + endOffset).coerceAtMost(w - 1)) {
                pixels[y * w + x] = color
            }
        }
    }

    private fun rgb(r: Int, g: Int, b: Int): Int {
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
