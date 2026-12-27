package com.chamet.autologger.ocr

import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RaceOcrParserTest {

    private val parser = RaceOcrParser()

    @Test
    fun `parses complete race frame with track slot vehicles and winner`() {
        val lines = listOf(
            OcrLine("TRACK: HIGH-2", left = 40, top = 100, right = 400, bottom = 145),
            OcrLine("MOTOR", left = 50, top = 300, right = 200, bottom = 340),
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
            "DIRT #2" to (TrackType.DIRT to 2),
            "DESS-3" to (TrackType.DESS to 3),
            "DESERT 1" to (TrackType.DESS to 1),
            "BUMPY:2" to (TrackType.BUMPY to 2),
            "POT 3" to (TrackType.POT to 3)
        )

        trackSamples.forEach { (raw, expected) ->
            val parsed = parser.parseRawText("$raw\nATV\nORV\nSTOCK")
            assertEquals("Failed track for $raw", expected.first, parsed.trackType)
            assertEquals("Failed slot for $raw", expected.second, parsed.trackSlot)
        }
    }

    @Test
    fun `handles OCR lookalike typos and compound car names without false duplicates`() {
        val lines = listOf(
            OcrLine("H1GH", left = 40, top = 80, right = 180, bottom = 120),
            OcrLine("2", left = 200, top = 85, right = 230, bottom = 125),
            OcrLine("SPORTS CAR", left = 40, top = 260, right = 240, bottom = 300),
            OcrLine("SUPERCAR", left = 260, top = 260, right = 440, bottom = 300),
            OcrLine("CAR", left = 480, top = 260, right = 600, bottom = 300)
        )

        val result = parser.parse(lines)

        assertEquals(TrackType.HIGH, result.trackType)
        assertEquals(2, result.trackSlot)
        assertEquals(listOf(VehicleType.SPORT, VehicleType.SUPER, VehicleType.CAR), result.vehicles)
        assertNull(result.winner)
    }

    @Test
    fun `parses two-line winner banner and multi-rank line accurately`() {
        val twoLineBanner = listOf(
            OcrLine("POT-1", left = 30, top = 60, right = 160, bottom = 100),
            OcrLine("ATV", left = 60, top = 220, right = 140, bottom = 260),
            OcrLine("ORV", left = 60, top = 320, right = 140, bottom = 360),
            OcrLine("SUV", left = 60, top = 420, right = 140, bottom = 460),
            OcrLine("WINNER!", left = 240, top = 520, right = 420, bottom = 560),
            OcrLine("ORV", left = 250, top = 580, right = 390, bottom = 620)
        )

        val resBanner = parser.parse(twoLineBanner)
        assertEquals(TrackType.POT, resBanner.trackType)
        assertEquals(1, resBanner.trackSlot)
        assertEquals(listOf(VehicleType.ATV, VehicleType.ORV, VehicleType.SUV), resBanner.vehicles)
        assertEquals(VehicleType.ORV, resBanner.winner)

        val rankLine = parser.parseRawText("EXP 3\n1ST STOCK  2ND CAR  3RD SUV")
        assertEquals(VehicleType.STOCK, rankLine.winner)
    }
}
