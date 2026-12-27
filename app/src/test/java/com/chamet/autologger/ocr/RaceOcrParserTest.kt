package com.chamet.autologger.ocr

import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RaceOcrParserTest {

    private val parser = RaceOcrParser()

    @Test
    fun `detects winning vehicle when YOU WIN and reward amounts appear right underneath`() {
        val doc = OcrDocument(
            frameWidth = 1080,
            frameHeight = 1920,
            blocks = listOf(
                OcrBlock(
                    text = "HIGH 2",
                    left = 380, top = 120, right = 680, bottom = 170,
                    lines = listOf(OcrLine("HIGH 2", 380, 120, 680, 170))
                ),
                OcrBlock(
                    text = "STOCK CAR\nYOU WIN\n+1,500 CLAIM",
                    left = 260, top = 520, right = 820, bottom = 740,
                    lines = listOf(
                        OcrLine("STOCK CAR", 320, 520, 740, 575),
                        OcrLine("YOU WIN", 360, 605, 700, 655),
                        OcrLine("+1,500 CLAIM", 340, 680, 730, 730)
                    )
                ),
                OcrBlock(
                    text = "MOTOR  STOCK CAR  ATV",
                    left = 80, top = 1380, right = 980, bottom = 1440,
                    lines = listOf(
                        OcrLine(
                            text = "MOTOR STOCK CAR ATV",
                            left = 80, top = 1380, right = 980, bottom = 1440,
                            elements = listOf(
                                OcrElement("MOTOR", 80, 1380, 250, 1440),
                                OcrElement("STOCK", 390, 1380, 540, 1440),
                                OcrElement("CAR", 550, 1380, 650, 1440),
                                OcrElement("ATV", 820, 1380, 960, 1440)
                            )
                        )
                    )
                )
            )
        )

        val result = parser.parse(
            document = doc,
            knownLineup = listOf(VehicleType.MOTOR, VehicleType.STOCK, VehicleType.ATV)
        )

        assertEquals(TrackType.HIGH, result.trackType)
        assertEquals(2, result.trackSlot)
        assertEquals(VehicleType.STOCK, result.winner)
    }

    @Test
    fun `detects winning vehicle when YOU LOSE appears underneath and ignores MY BET line`() {
        val doc = OcrDocument(
            frameWidth = 1080,
            frameHeight = 1920,
            blocks = listOf(
                OcrBlock(
                    text = "DIRT 3",
                    left = 380, top = 120, right = 680, bottom = 170,
                    lines = listOf(OcrLine("DIRT 3", 380, 120, 680, 170))
                ),
                OcrBlock(
                    text = "SPORT",
                    left = 380, top = 510, right = 680, bottom = 565,
                    lines = listOf(OcrLine("SPORT", 380, 510, 680, 565))
                ),
                OcrBlock(
                    text = "YOU LOSE\nTRY AGAIN",
                    left = 340, top = 600, right = 720, bottom = 720,
                    lines = listOf(
                        OcrLine("YOU LOSE", 360, 600, 700, 650),
                        OcrLine("TRY AGAIN", 350, 665, 710, 715)
                    )
                ),
                OcrBlock(
                    text = "MY BET: ORV 200",
                    left = 260, top = 1120, right = 820, bottom = 1180,
                    lines = listOf(OcrLine("MY BET: ORV 200", 260, 1120, 820, 1180))
                )
            )
        )

        val result = parser.parse(
            document = doc,
            knownLineup = listOf(VehicleType.ORV, VehicleType.SPORT, VehicleType.MONSTER)
        )

        assertEquals(TrackType.DIRT, result.trackType)
        assertEquals(3, result.trackSlot)
        assertEquals(VehicleType.SPORT, result.winner)
    }

    @Test
    fun `cross-validation restricts winner to known lineup when stray UI banner contains SUPER`() {
        val doc = OcrDocument(
            frameWidth = 1080,
            frameHeight = 1920,
            blocks = listOf(
                OcrBlock(
                    text = "POT 1",
                    left = 100, top = 100, right = 300, bottom = 150,
                    lines = listOf(OcrLine("POT 1", 100, 100, 300, 150))
                ),
                OcrBlock(
                    text = "SUPER WIN! +999",
                    left = 300, top = 500, right = 780, bottom = 550,
                    lines = listOf(OcrLine("SUPER WIN! +999", 300, 500, 780, 550))
                ),
                OcrBlock(
                    text = "MONSTER",
                    left = 340, top = 590, right = 740, bottom = 640,
                    lines = listOf(OcrLine("MONSTER", 340, 590, 740, 640))
                )
            )
        )

        val result = parser.parse(
            document = doc,
            knownLineup = listOf(VehicleType.MOTOR, VehicleType.MONSTER, VehicleType.SUV)
        )

        assertEquals(VehicleType.MONSTER, result.winner)
    }

    @Test
    fun `stock car win never falsely resolves to CAR across split elements or wrapped lines`() {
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
}
