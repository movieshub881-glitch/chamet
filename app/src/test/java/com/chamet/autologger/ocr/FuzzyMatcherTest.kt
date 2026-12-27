package com.chamet.autologger.ocr

import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FuzzyMatcherTest {

    @Test
    fun `matches noisy game-font OCR track typos cleanly`() {
        assertEquals(TrackType.HIGH, FuzzyMatcher.matchTrack("HlGH")?.value)
        assertEquals(TrackType.HIGH, FuzzyMatcher.matchTrack("H1GH")?.value)
        assertEquals(TrackType.DIRT, FuzzyMatcher.matchTrack("0IRT")?.value)
        assertEquals(TrackType.DIRT, FuzzyMatcher.matchTrack("D1RT")?.value)
        assertEquals(TrackType.DESS, FuzzyMatcher.matchTrack("DE5S")?.value)
        assertEquals(TrackType.DESS, FuzzyMatcher.matchTrack("DESERT")?.value)
        assertEquals(TrackType.POT, FuzzyMatcher.matchTrack("P0T")?.value)
        assertEquals(TrackType.BUMPY, FuzzyMatcher.matchTrack("8UMPY")?.value)
        assertEquals(TrackType.BUMPY, FuzzyMatcher.matchTrack("BUMPV")?.value)
        assertEquals(TrackType.EXP, FuzzyMatcher.matchTrack("3XP")?.value)
    }

    @Test
    fun `matches noisy vehicle OCR typos cleanly`() {
        assertEquals(VehicleType.MONSTER, FuzzyMatcher.matchVehicle("M0NSTER")?.value)
        assertEquals(VehicleType.MONSTER, FuzzyMatcher.matchVehicle("MON5T3R")?.value)
        assertEquals(VehicleType.SUPER, FuzzyMatcher.matchVehicle("5UPER")?.value)
        assertEquals(VehicleType.SPORT, FuzzyMatcher.matchVehicle("5PORT")?.value)
        assertEquals(VehicleType.STOCK, FuzzyMatcher.matchVehicle("ST0CK")?.value)
        assertEquals(VehicleType.MOTOR, FuzzyMatcher.matchVehicle("M0T0R")?.value)
        assertEquals(VehicleType.ORV, FuzzyMatcher.matchVehicle("0RV")?.value)
        assertEquals(VehicleType.SUV, FuzzyMatcher.matchVehicle("5UV")?.value)
        assertEquals(VehicleType.CAR, FuzzyMatcher.matchVehicle("C4R")?.value)
        assertEquals(VehicleType.ATV, FuzzyMatcher.matchVehicle("4TV")?.value)
    }

    @Test
    fun `rejects common English stop words and unrelated UI labels`() {
        listOf("SPOT", "TOP", "LOT", "LESS", "BEST", "CHAT", "STAR", "LIGHT", "FIRST", "GAME", "LIVE")
            .forEach { word ->
                assertNull("Track should ignore $word", FuzzyMatcher.matchTrack(word))
                assertNull("Vehicle should ignore $word", FuzzyMatcher.matchVehicle(word))
            }
    }
}
