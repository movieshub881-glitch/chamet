package com.chamet.autologger.ocr

import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RaceOcrParserTest {

    private val parser = RaceOcrParser()

    @Test
    fun `detects winning vehicle when YOU WIN CLAIM and BET appear on screen`() {
        val doc = OcrDocument(
            frameWidth = 1080,
            frameHeight = 1920,
            blocks = listOf(
                OcrBlock(
                    text = "CLAIM",
                    left = 860, top = 160, right = 1020, bottom = 210,
                    lines = listOf(OcrLine("CLAIM", 860, 160, 1020, 210))
                ),
                OcrBlock(
                    text = "HIGH 2",
                    left = 380, top = 120, right = 680, bottom = 170,
                    lines = listOf(OcrLine("HIGH 2", 380, 120, 680, 170))
                ),
                OcrBlock(
                    text = "STOCK CAR\nYOU WIN\nBET 100 +1,500",
                    left = 260, top = 520, right = 820, bottom = 760,
                    lines = listOf(
                        OcrLine("STOCK CAR", 320, 520, 740, 575),
                        OcrLine("YOU WIN", 360, 605, 700, 655),
                        OcrLine("BET 100 +1,500", 300, 685, 780, 735)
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
    fun `detects winning vehicle when stylized VOU WIN or Y0U L05E appears underneath with tall card`() {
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
                    left = 380, top = 460, right = 680, bottom = 515,
                    lines = listOf(OcrLine("SPORT", 380, 460, 680, 515))
                ),
                OcrBlock(
                    text = "Y0U L05E\nTRY AGAIN",
                    left = 340, top = 960, right = 720, bottom = 1080,
                    lines = listOf(
                        OcrLine("Y0U L05E", 360, 960, 700, 1010),
                        OcrLine("TRY AGAIN", 350, 1025, 710, 1075)
                    )
                ),
                OcrBlock(
                    text = "MY BET: ORV 200",
                    left = 260, top = 1140, right = 820, bottom = 1190,
                    lines = listOf(OcrLine("MY BET: ORV 200", 260, 1140, 820, 1190))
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
    fun `handles single-line mixed BET and YOU WIN with vehicle cleanly`() {
        val line = OcrLine("STOCK CAR BET 100 YOU WIN +300", 120, 600, 920, 660)
        val result = parser.parse(
            lines = listOf(OcrLine("EXP 1", 120, 120, 320, 160), line),
            knownLineup = listOf(VehicleType.STOCK, VehicleType.SUV, VehicleType.CAR)
        )
        assertEquals(VehicleType.STOCK, result.winner)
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

    @Test
    fun `detects YOU LOSE with SUV won Next 3 s and flags YOU WIN outcome anchor without text car`() {
        val loseDoc = OcrDocument(
            frameWidth = 899,
            frameHeight = 1024,
            blocks = listOf(
                OcrBlock(
                    text = "YOU LOSE\nSUV won, Next 3 s",
                    left = 200, top = 840, right = 700, bottom = 990,
                    lines = listOf(
                        OcrLine("YOU LOSE", 250, 845, 650, 910),
                        OcrLine("SUV won, Next 3 s", 270, 935, 630, 985)
                    )
                )
            )
        )
        val loseRes = parser.parse(
            document = loseDoc,
            knownLineup = listOf(VehicleType.ORV, VehicleType.SUV, VehicleType.STOCK)
        )
        assertEquals(VehicleType.SUV, loseRes.winner)
        assertEquals(true, loseRes.hasOutcomeBanner)
        assertEquals(845, loseRes.outcomeAnchorTopY)

        // Real Chamet YOU WIN popup: zero car text anywhere, only YOU WIN + Reward 1 + card totals
        val winDoc = OcrDocument(
            frameWidth = 879,
            frameHeight = 1024,
            blocks = listOf(
                OcrBlock(
                    text = "10,613,391",
                    left = 130, top = 390, right = 270, bottom = 420,
                    lines = listOf(OcrLine("10,613,391", 130, 390, 270, 420))
                ),
                OcrBlock(
                    text = "YOU WIN\nReward 1",
                    left = 260, top = 810, right = 620, bottom = 945,
                    lines = listOf(
                        OcrLine("YOU WIN", 270, 815, 610, 880),
                        OcrLine("Reward 1", 340, 900, 540, 940)
                    )
                )
            )
        )
        val winRes = parser.parse(
            document = winDoc,
            knownLineup = listOf(VehicleType.ORV, VehicleType.MONSTER, VehicleType.SUV)
        )
        assertNull(winRes.winner)
        assertEquals(true, winRes.hasOutcomeBanner)
        assertEquals(815, winRes.outcomeAnchorTopY)
    }

    @Test
    fun `keeps left-to-right lineup order across 48px integer bucket boundaries`() {
        val doc = OcrDocument(
            frameWidth = 1080,
            frameHeight = 1920,
            blocks = listOf(
                OcrBlock(
                    text = "SUV",
                    left = 780, top = 456, right = 940, bottom = 496, // centerY = 476 (476/48 = 9)
                    lines = listOf(OcrLine("SUV", 780, 456, 940, 496))
                ),
                OcrBlock(
                    text = "ORV",
                    left = 80, top = 464, right = 220, bottom = 504, // centerY = 484 (484/48 = 10!)
                    lines = listOf(OcrLine("ORV", 80, 464, 220, 504))
                ),
                OcrBlock(
                    text = "MONSTER",
                    left = 420, top = 462, right = 660, bottom = 502, // centerY = 482 (482/48 = 10!)
                    lines = listOf(OcrLine("MONSTER", 420, 462, 660, 502))
                )
            )
        )

        val result = parser.parse(doc)
        assertEquals(
            listOf(VehicleType.ORV, VehicleType.MONSTER, VehicleType.SUV),
            result.vehicles
        )
    }
}
