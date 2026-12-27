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
    fun `matches noisy vehicle OCR typos cleanly and prioritizes STOCK over CAR`() {
        assertEquals(VehicleType.STOCK, FuzzyMatcher.matchVehicle("STOCK CAR")?.value)
        assertEquals(VehicleType.STOCK, FuzzyMatcher.matchVehicle("ST0CK CAR")?.value)
        assertEquals(VehicleType.STOCK, FuzzyMatcher.matchVehicle("STOCKCAR")?.value)
        assertEquals(VehicleType.STOCK, FuzzyMatcher.matchVehicle("ST0CK")?.value)
        assertEquals(VehicleType.SPORT, FuzzyMatcher.matchVehicle("SPORTS CAR")?.value)
        assertEquals(VehicleType.SUPER, FuzzyMatcher.matchVehicle("SUPER CAR")?.value)
        assertEquals(VehicleType.MONSTER, FuzzyMatcher.matchVehicle("M0NSTER")?.value)
        assertEquals(VehicleType.MONSTER, FuzzyMatcher.matchVehicle("MON5T3R")?.value)
        assertEquals(VehicleType.SUPER, FuzzyMatcher.matchVehicle("5UPER")?.value)
        assertEquals(VehicleType.SPORT, FuzzyMatcher.matchVehicle("5PORT")?.value)
        assertEquals(VehicleType.MOTOR, FuzzyMatcher.matchVehicle("M0T0R")?.value)
        assertEquals(VehicleType.ORV, FuzzyMatcher.matchVehicle("0RV")?.value)
        assertEquals(VehicleType.SUV, FuzzyMatcher.matchVehicle("5UV")?.value)
        assertEquals(VehicleType.CAR, FuzzyMatcher.matchVehicle("C4R")?.value)
        assertEquals(VehicleType.ATV, FuzzyMatcher.matchVehicle("4TV")?.value)
    }

    @Test
    fun `extractPrioritizedVehicles prevents STOCK CAR or SPORTS CAR from leaking CAR`() {
        val spans = FuzzyMatcher.extractPrioritizedVehicles("1ST STOCK CAR  2ND SPORTS CAR  3RD CAR")
        assertEquals(listOf(VehicleType.STOCK, VehicleType.SPORT, VehicleType.CAR), spans.map { it.value })

        val singleStockCar = FuzzyMatcher.extractPrioritizedVehicles("WINNER: ST0CK CAR!")
        assertEquals(listOf(VehicleType.STOCK), singleStockCar.map { it.value })
    }

    @Test
    fun `strips YOU WIN YOU LOSE and numeric diamond rewards before vehicle extraction`() {
        val winExtracted = FuzzyMatcher.extractVehiclesFromWinnerZoneText(
            "CONGRATULATIONS! STOCK CAR YOU WIN +1,500 DIAMONDS CLAIM"
        )
        assertEquals(listOf(VehicleType.STOCK), winExtracted.map { it.value })

        val loseExtracted = FuzzyMatcher.extractVehiclesFromWinnerZoneText(
            "DEFEAT MONSTER Y0U L05E TRY AGAIN BET 200 REWARD 0"
        )
        assertEquals(listOf(VehicleType.MONSTER), loseExtracted.map { it.value })

        val chametLoseLine = FuzzyMatcher.extractVehiclesFromWinnerZoneText("SUV won, Next 3 s")
        assertEquals(listOf(VehicleType.SUV), chametLoseLine.map { it.value })

        val joinedWon = FuzzyMatcher.extractVehiclesFromWinnerZoneText("SUVWON, Next 3 s")
        assertEquals(listOf(VehicleType.SUV), joinedWon.map { it.value })

        assertEquals("", FuzzyMatcher.stripStatusBannersAndNumbers("YOU WIN +500 CLAIM"))
        assertEquals("", FuzzyMatcher.stripStatusBannersAndNumbers("YOU LOSE TRY AGAIN"))
        assertEquals("", FuzzyMatcher.stripStatusBannersAndNumbers("Reward 1"))
    }

    @Test
    fun `rejects common English stop words and substring track collisions`() {
        listOf("SPOT", "TOP", "LOT", "LESS", "BEST", "CHAT", "STAR", "LIGHT", "FIRST", "GAME", "LIVE")
            .forEach { word ->
                assertNull("Track should ignore $word", FuzzyMatcher.matchTrack(word))
                assertNull("Vehicle should ignore $word", FuzzyMatcher.matchVehicle(word))
            }

        assertNull(FuzzyMatcher.extractPrioritizedTrack("HIGHLIGHT EXPORT SPORT"))
    }
}
