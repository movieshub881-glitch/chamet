package com.chamet.autologger.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PodiumWinnerMatcherTest {

    @Test
    fun `matches podium car against right card even inside full-screen phone frame with bright top video`() {
        val w = 540
        val h = 1170
        val canvas = MutableRgbGrid(w, h)

        // Top half: bright white streamer live-room clutter (must not confuse card finder!)
        canvas.fillRect(0, 0, w, 450, rgb(245, 245, 245))
        // Bottom sheet dark royal-blue podium backdrop (y = 500..1120)
        canvas.fillRect(0, 500, w, 1120, rgb(14, 16, 150))
        // Navigation bar at very bottom
        canvas.fillRect(0, 1120, w, 1170, rgb(12, 12, 15))

        // 3 horizontal cards inside modal (cards y = 720..774)
        // Card 0: cream white bg + Yellow-Olive car sprite
        canvas.fillRect(6, 720, 174, 774, rgb(242, 240, 234))
        canvas.fillRect(14, 730, 62, 764, rgb(210, 190, 45))
        // Card 1: mint white bg + Bright Green monster truck sprite
        canvas.fillRect(186, 720, 354, 774, rgb(236, 252, 240))
        canvas.fillRect(194, 728, 242, 766, rgb(35, 195, 60))
        // Card 2: pale pink-white bg + Purple SUV sprite (WINNER!)
        canvas.fillRect(366, 720, 534, 774, rgb(252, 238, 252))
        canvas.fillRect(374, 730, 422, 764, rgb(165, 55, 220))

        // Center podium car above glowing cyan podium disc: Purple SUV sprite!
        canvas.fillRect(205, 845, 335, 922, rgb(168, 56, 222))
        // Glowing cyan podium oval rim
        canvas.fillRect(180, 926, 360, 952, rgb(95, 215, 250))

        // Outcome anchor Y ("YOU WIN") sits cleanly below podium disc at y = 962
        val match = PodiumWinnerMatcher.matchWinningCardInGrid(
            grid = canvas,
            outcomeAnchorTopY = 962
        )

        assertNotNull(match)
        assertEquals(2, match!!.cardIndex)
    }

    @Test
    fun `handles sky-blue winning car without erasing it as royal-blue backdrop`() {
        val w = 480
        val h = 560
        val canvas = MutableRgbGrid(w, h)
        canvas.fillRect(0, 0, w, h, rgb(18, 16, 152))

        // Cards row y = 180..228
        canvas.fillRect(6, 180, 154, 228, rgb(245, 245, 245))
        canvas.fillRect(14, 188, 56, 220, rgb(40, 190, 55)) // Card 0: green
        canvas.fillRect(166, 180, 314, 228, rgb(245, 245, 245))
        canvas.fillRect(174, 190, 216, 218, rgb(55, 165, 230)) // Card 1: sky blue!
        canvas.fillRect(326, 180, 474, 228, rgb(245, 245, 245))
        canvas.fillRect(334, 188, 376, 220, rgb(215, 45, 45)) // Card 2: red

        // Podium displays sky-blue car at center above cyan disc
        canvas.fillRect(170, 290, 310, 345, rgb(52, 162, 228))
        canvas.fillRect(155, 348, 325, 372, rgb(110, 220, 252))

        val match = PodiumWinnerMatcher.matchWinningCardInGrid(
            grid = canvas,
            outcomeAnchorTopY = 390
        )

        assertNotNull(match)
        assertEquals(1, match!!.cardIndex)
    }

    @Test
    fun `rejects non-podium frames when neither glowing disc nor blue podium backdrop exists`() {
        val w = 480
        val h = 560
        val canvas = MutableRgbGrid(w, h)
        // Bright tan dirt race track instead of dark-blue winner podium modal
        canvas.fillRect(0, 0, w, h, rgb(185, 145, 95))
        canvas.fillRect(6, 180, 154, 228, rgb(245, 245, 245))
        canvas.fillRect(14, 188, 56, 220, rgb(200, 50, 50))
        canvas.fillRect(166, 180, 314, 228, rgb(245, 245, 245))
        canvas.fillRect(174, 188, 216, 220, rgb(50, 180, 60))
        canvas.fillRect(326, 180, 474, 228, rgb(245, 245, 245))
        canvas.fillRect(334, 188, 376, 220, rgb(165, 55, 220))

        val match = PodiumWinnerMatcher.matchWinningCardInGrid(
            grid = canvas,
            outcomeAnchorTopY = 400
        )

        assertNull(match)
    }

    @Test
    fun `strictVisualOnly detects podium card even when ML Kit completely missed YOU WIN and Reward text`() {
        val w = 540
        val h = 1170
        val canvas = MutableRgbGrid(w, h)
        canvas.fillRect(0, 0, w, 460, rgb(245, 245, 245))
        canvas.fillRect(0, 500, w, 1120, rgb(14, 16, 150))
        canvas.fillRect(6, 720, 174, 774, rgb(242, 240, 234))
        canvas.fillRect(14, 730, 62, 764, rgb(210, 190, 45))
        canvas.fillRect(186, 720, 354, 774, rgb(236, 252, 240))
        canvas.fillRect(194, 728, 242, 766, rgb(35, 195, 60))
        canvas.fillRect(366, 720, 534, 774, rgb(252, 238, 252))
        canvas.fillRect(374, 730, 422, 764, rgb(165, 55, 220))
        canvas.fillRect(205, 845, 335, 922, rgb(168, 56, 222))
        // Bright pale-cyan glowing rim highlight
        canvas.fillRect(180, 926, 360, 952, rgb(212, 244, 255))

        val match = PodiumWinnerMatcher.matchWinningCardInGrid(
            grid = canvas,
            outcomeAnchorTopY = null,
            strictVisualOnly = true
        )

        assertNotNull(match)
        assertEquals(2, match!!.cardIndex)
    }

    @Test
    fun `skips solid masked floating bubble region without corrupting card matching`() {
        val w = 540
        val h = 1170
        val canvas = MutableRgbGrid(w, h)
        canvas.fillRect(0, 0, w, 460, rgb(245, 245, 245))
        canvas.fillRect(0, 500, w, 1120, rgb(14, 16, 150))

        // 3 cards + podium matching Card 1 (green)
        canvas.fillRect(6, 720, 174, 774, rgb(242, 240, 234))
        canvas.fillRect(14, 730, 62, 764, rgb(210, 190, 45))
        canvas.fillRect(186, 720, 354, 774, rgb(236, 252, 240))
        canvas.fillRect(194, 728, 242, 766, rgb(35, 195, 60))
        canvas.fillRect(366, 720, 534, 774, rgb(252, 238, 252))
        canvas.fillRect(374, 730, 422, 764, rgb(165, 55, 220))
        canvas.fillRect(205, 845, 335, 922, rgb(38, 198, 62))
        canvas.fillRect(180, 926, 360, 952, rgb(95, 215, 250))

        // Floating bubble parked at left edge overlapping part of Card 0 & left flank, masked solid dark
        val mask = BitmapPreprocessor.MaskBounds(left = 0, top = 710, right = 90, bottom = 860)
        canvas.fillRect(mask.left, mask.top, mask.right, mask.bottom, rgb(10, 14, 24))

        val match = PodiumWinnerMatcher.matchWinningCardInGrid(
            grid = canvas,
            outcomeAnchorTopY = 962,
            maskedRect = mask
        )

        assertNotNull(match)
        assertEquals(1, match!!.cardIndex)
    }

    private fun rgb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private class MutableRgbGrid(
        override val width: Int,
        override val height: Int
    ) : PodiumWinnerMatcher.PixelGrid {
        private val data = IntArray(width * height)

        override fun rgb(x: Int, y: Int): Int = data[y * width + x]

        fun fillRect(x1: Int, y1: Int, x2: Int, y2: Int, color: Int) {
            val sx = x1.coerceIn(0, width)
            val ex = x2.coerceIn(sx, width)
            val sy = y1.coerceIn(0, height)
            val ey = y2.coerceIn(sy, height)
            for (y in sy until ey) {
                val offset = y * width
                for (x in sx until ex) {
                    data[offset + x] = color
                }
            }
        }
    }
}
