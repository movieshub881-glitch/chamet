package com.chamet.autologger.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class Lucky28OcrParserTest {

    private val parser = Lucky28OcrParser()

    @Test
    fun parse_bettingGridWithUniqueAnchorsAndRepeatedZeros_calibratesSquareLattice() {
        val frameW = 720
        val frameH = 1568
        val blocks = mutableListOf<OcrBlock>()

        // Header stats: player count top-left, pool diamonds below left, countdown below right
        blocks.add(
            OcrBlock(
                text = "539",
                left = 48, top = 630, right = 110, bottom = 665,
                lines = listOf(OcrLine("539", 48, 630, 110, 665))
            )
        )
        blocks.add(
            OcrBlock(
                text = "35,494,508",
                left = 68, top = 702, right = 230, bottom = 735,
                lines = listOf(OcrLine("35,494,508", 68, 702, 230, 735))
            )
        )
        blocks.add(
            OcrBlock(
                text = "31s",
                left = 590, top = 700, right = 660, bottom = 735,
                lines = listOf(OcrLine("31s", 590, 700, 660, 735))
            )
        )
        blocks.add(
            OcrBlock(
                text = "S B E O",
                left = 70, top = 740, right = 650, bottom = 780,
                lines = listOf(
                    OcrLine(
                        text = "S B E O",
                        left = 70, top = 740, right = 650, bottom = 780,
                        elements = listOf(
                            OcrElement("S", 95, 742, 130, 778),
                            OcrElement("B", 260, 742, 295, 778),
                            OcrElement("E", 425, 742, 460, 778),
                            OcrElement("O", 585, 742, 620, 778)
                        )
                    )
                )
            )
        )

        // 4x7 grid headers (0..27) plus small repeated "0" diamond counters underneath cells
        val x0 = 65
        val dx = 98
        val y0 = 816
        val dy = 96
        for (row in 0 until 4) {
            val headerEls = mutableListOf<OcrElement>()
            val zeroEls = mutableListOf<OcrElement>()
            for (col in 0 until 7) {
                val n = row * 7 + col
                val cx = x0 + col * dx
                val cy = y0 + row * dy
                headerEls.add(OcrElement(n.toString(), cx - 15, cy - 16, cx + 15, cy + 16)) // h = 32
                zeroEls.add(OcrElement("0", cx - 6, cy + 50, cx + 8, cy + 62)) // h = 12 (diamond bet counter)
            }
            blocks.add(
                OcrBlock(
                    text = headerEls.joinToString(" ") { it.text },
                    left = 40, top = y0 + row * dy - 16, right = 680, bottom = y0 + row * dy + 16,
                    lines = listOf(
                        OcrLine(
                            text = headerEls.joinToString(" ") { it.text },
                            left = 40, top = y0 + row * dy - 16, right = 680, bottom = y0 + row * dy + 16,
                            elements = headerEls
                        )
                    )
                )
            )
            blocks.add(
                OcrBlock(
                    text = "0 0 0 0 0 0 0",
                    left = 40, top = y0 + row * dy + 50, right = 680, bottom = y0 + row * dy + 62,
                    lines = listOf(
                        OcrLine(
                            text = "0 0 0 0 0 0 0",
                            left = 40, top = y0 + row * dy + 50, right = 680, bottom = y0 + row * dy + 62,
                            elements = zeroEls
                        )
                    )
                )
            )
        }

        blocks.add(
            OcrBlock(
                text = "Senior  Play",
                left = 40, top = 1360, right = 680, bottom = 1410,
                lines = listOf(OcrLine("Senior  Play", 40, 1360, 680, 1410))
            )
        )

        val meta = parser.parse(
            OcrDocument(
                frameWidth = frameW,
                frameHeight = frameH,
                blocks = blocks
            )
        )

        assertTrue(meta.isLucky28Screen)
        assertTrue(meta.isBettingGridVisible)
        assertFalse(meta.isResultScreenVisible)
        assertEquals(31, meta.countdownSeconds)
        assertEquals(35_494_508L, meta.poolDiamonds)
        assertEquals(539, meta.playerCount)
        assertEquals("Senior", meta.roomTier)

        val geom = meta.gridGeometry
        assertNotNull(geom)
        assertTrue(geom!!.isCalibratedFromOcr)
        assertTrue(geom.inlierCount >= 20)
        assertTrue(abs(geom.x0 - 65f) < 3f)
        assertTrue(abs(geom.dx - 98f) < 3f)
        assertTrue(abs(geom.y0 - 816f) < 3f)
        assertTrue(abs(geom.dy - 96f) < 3f)
    }

    @Test
    fun parse_bettingGridWithoutDigits_fallsBackToSbeoGeometry() {
        val doc = OcrDocument(
            frameWidth = 720,
            frameHeight = 1568,
            blocks = listOf(
                OcrBlock(
                    text = "24s",
                    left = 590, top = 700, right = 660, bottom = 735,
                    lines = listOf(OcrLine("24s", 590, 700, 660, 735))
                ),
                OcrBlock(
                    text = "S B E O",
                    left = 70, top = 740, right = 650, bottom = 780,
                    lines = listOf(
                        OcrLine(
                            text = "S B E O",
                            left = 70, top = 740, right = 650, bottom = 780,
                            elements = listOf(
                                OcrElement("S", 95, 742, 130, 778),
                                OcrElement("B", 260, 742, 295, 778),
                                OcrElement("E", 425, 742, 460, 778),
                                OcrElement("O", 585, 742, 620, 778)
                            )
                        )
                    )
                ),
                OcrBlock(
                    text = "Senior  Play",
                    left = 40, top = 1360, right = 680, bottom = 1410,
                    lines = listOf(OcrLine("Senior  Play", 40, 1360, 680, 1410))
                )
            )
        )

        val meta = parser.parse(doc)

        assertTrue(meta.isLucky28Screen)
        assertTrue(meta.isBettingGridVisible)
        assertNotNull(meta.gridGeometry)
        assertFalse(meta.gridGeometry!!.isCalibratedFromOcr)
        assertEquals(24, meta.countdownSeconds)
    }

    @Test
    fun parse_resultBannerEquation_extractsDigitsSumTagsAndWinnersCount() {
        val doc = OcrDocument(
            frameWidth = 720,
            frameHeight = 1568,
            blocks = listOf(
                OcrBlock(
                    text = "35,494,508",
                    left = 68, top = 702, right = 230, bottom = 735,
                    lines = listOf(OcrLine("35,494,508", 68, 702, 230, 735))
                ),
                OcrBlock(
                    text = "8+7+5= 20 B/E\nWINNERS 318",
                    left = 180, top = 860, right = 560, bottom = 1120,
                    lines = listOf(
                        OcrLine("8+7+5= 20 B/E", 200, 880, 520, 940),
                        OcrLine("WINNERS 318", 240, 1020, 480, 1080)
                    )
                )
            )
        )

        val meta = parser.parse(doc)

        assertTrue(meta.isLucky28Screen)
        assertTrue(meta.isResultScreenVisible)
        assertFalse(meta.isBettingGridVisible)
        assertEquals(Triple(8, 7, 5), meta.resultDigits)
        assertEquals(20, meta.resultSum)
        assertEquals("B/E", meta.resultTags)
        assertEquals(318, meta.winnersCount)
    }

    @Test
    fun parse_chametRaceScreen_returnsIsLucky28False() {
        val doc = OcrDocument(
            frameWidth = 1080,
            frameHeight = 1920,
            blocks = listOf(
                OcrBlock("CLAIM", 860, 160, 1020, 210, listOf(OcrLine("CLAIM", 860, 160, 1020, 210))),
                OcrBlock("HIGH 2", 380, 120, 680, 170, listOf(OcrLine("HIGH 2", 380, 120, 680, 170))),
                OcrBlock("MOTORS", 320, 520, 740, 575, listOf(OcrLine("MOTORS", 320, 520, 740, 575)))
            )
        )

        val meta = parser.parse(doc)

        assertFalse(meta.isLucky28Screen)
        assertFalse(meta.isBettingGridVisible)
        assertFalse(meta.isResultScreenVisible)
    }
}
