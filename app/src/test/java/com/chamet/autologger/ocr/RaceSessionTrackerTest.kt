package com.chamet.autologger.ocr

import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RaceSessionTrackerTest {

    @Test
    fun `merges pre-race lineup with winner popup and prevents auto-capture duplicates`() {
        val tracker = RaceSessionTracker()

        // Frame 1: Betting/race screen (no winner yet)
        val preRaceFrame = ParsedOcrFrame(
            trackType = TrackType.DESS,
            trackSlot = 2,
            vehicles = listOf(VehicleType.ORV, VehicleType.SPORT, VehicleType.SUV),
            winner = null,
            rawText = ""
        )
        val step1 = tracker.processFrame(
            frame = preRaceFrame,
            history = emptyList(),
            isAutoCapture = true,
            nowMillis = 1_000_000L
        )
        assertEquals(FrameStatus.LIVE_PREDICTION_READY, step1.status)
        assertNotNull(step1.prediction)
        assertNull(step1.loggedRound)

        // Frame 2: Winner banner obscures track & lineup
        val winnerPopupFrame = ParsedOcrFrame(
            trackType = null,
            trackSlot = null,
            vehicles = emptyList(),
            winner = VehicleType.ORV,
            rawText = ""
        )
        val step2 = tracker.processFrame(
            frame = winnerPopupFrame,
            history = emptyList(),
            isAutoCapture = true,
            nowMillis = 1_003_000L
        )
        assertEquals(FrameStatus.ROUND_LOGGED, step2.status)
        assertNotNull(step2.loggedRound)
        assertEquals(TrackType.DESS, step2.loggedRound?.trackType)
        assertEquals(2, step2.loggedRound?.trackSlot)
        assertEquals(VehicleType.ORV, step2.loggedRound?.winner)

        // Frame 3: 3s later, same winner banner is still visible -> must NOT duplicate
        val step3 = tracker.processFrame(
            frame = winnerPopupFrame,
            history = listOf(step2.loggedRound!!),
            isAutoCapture = true,
            nowMillis = 1_006_000L
        )
        assertEquals(FrameStatus.ALREADY_LOGGED_DUPLICATE, step3.status)
        assertNull(step3.loggedRound)

        // Frame 4: New race starts with new lineup -> unlocks logging for next race
        val nextRaceFrame = ParsedOcrFrame(
            trackType = TrackType.HIGH,
            trackSlot = 1,
            vehicles = listOf(VehicleType.SUPER, VehicleType.MOTOR, VehicleType.CAR),
            winner = null,
            rawText = ""
        )
        val step4 = tracker.processFrame(
            frame = nextRaceFrame,
            history = listOf(step2.loggedRound!!),
            isAutoCapture = true,
            nowMillis = 1_012_000L
        )
        assertEquals(FrameStatus.LIVE_PREDICTION_READY, step4.status)

        val nextWinFrame = ParsedOcrFrame(
            trackType = TrackType.HIGH,
            trackSlot = 1,
            vehicles = listOf(VehicleType.SUPER, VehicleType.MOTOR, VehicleType.CAR),
            winner = VehicleType.SUPER,
            rawText = ""
        )
        val step5 = tracker.processFrame(
            frame = nextWinFrame,
            history = listOf(step2.loggedRound!!),
            isAutoCapture = true,
            nowMillis = 1_018_000L
        )
        assertEquals(FrameStatus.ROUND_LOGGED, step5.status)
        assertEquals(VehicleType.SUPER, step5.loggedRound?.winner)
    }
}
