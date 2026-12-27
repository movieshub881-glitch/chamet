package com.chamet.autologger.ocr

import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RaceOcrParserTest {

    private val parser = RaceOcrParser()

    @Test
    fun `stock car win never falsely resolves to CAR across split elements or wrapped lines`() {
        // Case 1: "STOCK CAR WINS!" split into elements ["STOCK", "CAR", "WINS!"]
        // where "CAR" sits physically closer to "WINS!" than "STOCK"
        val splitWinnerDoc = OcrDocument(
            frameWidth = 1080,
            frameHeight = 1920,
            blocks = listOf(
                OcrBlock(
                    text = "HIGH-2",
                    left = 400, top = 120, right = 680, bottom = 170,
                    lines = listOf(
                        OcrLine(
                            text = "HIGH-2",
                            left = 400, top = 120, right = 680, bottom = 170,
                            elements = listOf(OcrElement("HIGH-2", 400, 120, 680, 170))
                        )
                    )
                ),
                OcrBlock(
                    text = "STOCK CAR  SUV  MOTOR",
                    left = 80, top = 400, right = 980, bottom = 450,
                    lines = listOf(
                        OcrLine(
                            text = "STOCK CAR SUV MOTOR",
                            left = 80, top = 400, right = 980, bottom = 450,
                            elements = listOf(
                                OcrElement("STOCK", 80, 400, 220, 450),
                                OcrElement("CAR", 230, 400, 320, 450),
                                OcrElement("SUV", 450, 400, 560, 450),
                                OcrElement("MOTOR", 760, 400, 940, 450)
                            )
                        )
                    )
                ),
                OcrBlock(
                    text = "STOCK CAR WINS!",
                    left = 240, top = 800, right = 820, bottom = 860,
                    lines = listOf(
                        OcrLine(
                            text = "STOCK CAR WINS!",
                            left = 240, top = 800, right = 820, bottom = 860,
                            elements = listOf(
                                OcrElement("STOCK", 240, 800, 420, 860),
                                OcrElement("CAR", 435, 800, 560, 860),
                                OcrElement("WINS!", 580, 800, 820, 860)
                            )
                        )
                    )
                )
            )
        )

        val res1 = parser.parse(splitWinnerDoc)
        assertEquals(TrackType.HIGH, res1.trackType)
        assertEquals(2, res1.trackSlot)
        assertEquals(listOf(VehicleType.STOCK, VehicleType.SUV, VehicleType.MOTOR), res1.vehicles)
        assertEquals(VehicleType.STOCK, res1.winner)

        // Case 2: Narrow card wrapping "STOCK\nCAR" inside a winner banner
        val wrappedWinnerDoc = OcrDocument(
            frameWidth = 1080,
            frameHeight = 1920,
            blocks = listOf(
                OcrBlock(
                    text = "DIRT 1",
                    left = 80, top = 120, right = 260, bottom = 165,
                    lines = listOf(OcrLine("DIRT 1", 80, 120, 260, 165))
                ),
                OcrBlock(
                    text = "STOCK CAR vs CAR vs ATV",
                    left = 80, top = 360, right = 960, bottom = 410,
                    lines = listOf(
                        OcrLine("STOCK CAR", 80, 360, 300, 410),
                        OcrLine("CAR", 440, 360, 550, 410),
                        OcrLine("ATV", 760, 360, 880, 410)
                    )
                ),
                OcrBlock(
                    text = "WINNER\nSTOCK\nCAR",
                    left = 360, top = 660, right = 680, bottom = 840,
                    lines = listOf(
                        OcrLine("WINNER", 360, 660, 680, 710),
                        OcrLine("STOCK", 380, 725, 640, 770),
                        OcrLine("CAR", 410, 780, 610, 825)
                    )
                )
            )
        )

        val res2 = parser.parse(wrappedWinnerDoc)
        assertEquals(listOf(VehicleType.STOCK, VehicleType.CAR, VehicleType.ATV), res2.vehicles)
        assertEquals(VehicleType.STOCK, res2.winner)
    }

    @Test
    fun `maps bounding-box spatial elements top-to-bottom and left-to-right across 3 slots`() {
        val doc = OcrDocument(
            frameWidth = 1080,
            frameHeight = 1920,
            blocks = listOf(
                OcrBlock(
                    text = "0IRT",
                    left = 780, top = 220, right = 940, bottom = 270,
                    lines = listOf(
                        OcrLine(
                            text = "0IRT",
                            left = 780, top = 220, right = 940, bottom = 270,
                            elements = listOf(OcrElement("0IRT", 780, 220, 940, 270))
                        )
                    )
                ),
                OcrBlock(
                    text = "M0NSTER",
                    left = 760, top = 620, right = 980, bottom = 670,
                    lines = listOf(
                        OcrLine(
                            text = "M0NSTER",
                            left = 760, top = 620, right = 980, bottom = 670,
                            elements = listOf(OcrElement("M0NSTER", 760, 620, 980, 670))
                        )
                    )
                ),
                OcrBlock(
                    text = "5PORT",
                    left = 100, top = 622, right = 260, bottom = 668,
                    lines = listOf(
                        OcrLine(
                            text = "5PORT",
                            left = 100, top = 622, right = 260, bottom = 668,
                            elements = listOf(OcrElement("5PORT", 100, 622, 260, 668))
                        )
                    )
                ),
                OcrBlock(
                    text = "0RV",
                    left = 460, top = 625, right = 590, bottom = 668,
                    lines = listOf(
                        OcrLine(
                            text = "0RV",
                            left = 460, top = 625, right = 590, bottom = 668,
                            elements = listOf(OcrElement("0RV", 460, 625, 590, 668))
                        )
                    )
                )
            )
        )

        val result = parser.parse(doc)

        assertEquals(TrackType.DIRT, result.trackType)
        assertEquals(3, result.trackSlot)
        assertEquals(
            listOf(VehicleType.SPORT, VehicleType.ORV, VehicleType.MONSTER),
            result.vehicles
        )
    }

    @Test
    fun `parses complete race frame with explicit slot and noisy track typos`() {
        val lines = listOf(
            OcrLine("TRACK: HlGH-2", left = 40, top = 100, right = 400, bottom = 145),
            OcrLine("M0TOR", left = 50, top = 300, right = 200, bottom = 340),
            OcrLine("SPORT", left = 250, top = 305, right = 400, bottom = 345),
            OcrLine("MONSTER", left = 450, top = 302, right = 650, bottom = 342),
            OcrLine("WINNER: SPORT", left = 180, top = 500, right = 500, bottom = 560)
        )

        val result = parser.parse(lines)

        assertEquals(TrackType.HIGH, result.trackType)
        assertEquals(2, result.trackSlot)
        assertEquals(listOf(VehicleType.MOTOR, VehicleType.SPORT, VehicleType.MONSTER), result.vehicles)
        assertEquals(VehicleType.SPORT, result.winner)
    }

    @Test
    fun `parses all track types and avoids POT false match inside SPORT`() {
        val noPotText = """
            SLOT 3
            SPORT
            CAR
            SUV
        """.trimIndent()
        val res1 = parser.parseRawText(noPotText)
        assertNull(res1.trackType)
        assertEquals(3, res1.trackSlot)

        val trackSamples = mapOf(
            "EXP 1" to (TrackType.EXP to 1),
            "0IRT #2" to (TrackType.DIRT to 2),
            "DE5S-3" to (TrackType.DESS to 3),
            "DESERT 1" to (TrackType.DESS to 1),
            "8UMPY:2" to (TrackType.BUMPY to 2),
            "P0T 3" to (TrackType.POT to 3)
        )

        trackSamples.forEach { (raw, expected) ->
            val parsed = parser.parseRawText("$raw\nATV\nORV\nSTOCK")
            assertEquals("Failed track for $raw", expected.first, parsed.trackType)
            assertEquals("Failed slot for $raw", expected.second, parsed.trackSlot)
        }
    }

    @Test
    fun `handles compound vehicle names and two-line winner banner`() {
        val twoLineBanner = listOf(
            OcrLine("P0T-1", left = 30, top = 60, right = 160, bottom = 100),
            OcrLine("SPORTS CAR", left = 60, top = 220, right = 240, bottom = 260),
            OcrLine("0RV", left = 60, top = 320, right = 140, bottom = 360),
            OcrLine("5UV", left = 60, top = 420, right = 140, bottom = 460),
            OcrLine("WINNER!", left = 240, top = 520, right = 420, bottom = 560),
            OcrLine("ORV", left = 250, top = 580, right = 390, bottom = 620)
        )

        val resBanner = parser.parse(twoLineBanner)
        assertEquals(TrackType.POT, resBanner.trackType)
        assertEquals(1, resBanner.trackSlot)
        assertEquals(listOf(VehicleType.SPORT, VehicleType.ORV, VehicleType.SUV), resBanner.vehicles)
        assertEquals(VehicleType.ORV, resBanner.winner)
    }
}
