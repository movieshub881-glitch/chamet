package com.chamet.autologger.ocr

import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RaceSessionTrackerTest {

    @Test
    fun `requires 2 consecutive frames before confirming track slot and lineup`() {
        val tracker = RaceSessionTracker()
        val brain = AiBrainState()

        val noisyFlicker = ParsedOcrFrame(
            trackType = TrackType.EXP,
            trackSlot = 1,
            vehicles = listOf(VehicleType.CAR, VehicleType.ATV, VehicleType.SUV),
            winner = null,
            rawText = "EXP 1"
        )
        // First reading -> must wait for 2nd confirming frame
        val step1 = tracker.processFrame(
            frame = noisyFlicker,
            history = emptyList(),
            brainState = brain,
            isAutoCapture = true,
            nowMillis = 1_000_000L
        )
        assertEquals(FrameStatus.PENDING_CONSENSUS, step1.status)
        assertNull(step1.activeTrack)
        assertNull(step1.prediction)

        // Different flickering frame -> resets streak, still pending
        val realPreRace = ParsedOcrFrame(
            trackType = TrackType.DESS,
            trackSlot = 2,
            vehicles = listOf(VehicleType.ORV, VehicleType.SPORT, VehicleType.SUV),
            winner = null,
            rawText = "DESS 2"
        )
        val step2 = tracker.processFrame(
            frame = realPreRace,
            history = emptyList(),
            brainState = brain,
            isAutoCapture = true,
            nowMillis = 1_003_000L
        )
        assertEquals(FrameStatus.PENDING_CONSENSUS, step2.status)
        assertNull(step2.activeTrack)

        // Second consecutive matching frame -> confirmed & AI prediction active
        val step3 = tracker.processFrame(
            frame = realPreRace,
            history = emptyList(),
            brainState = brain,
            isAutoCapture = true,
            nowMillis = 1_006_000L
        )
        assertEquals(FrameStatus.LIVE_PREDICTION_READY, step3.status)
        assertEquals(TrackType.DESS, step3.activeTrack)
        assertEquals(2, step3.activeSlot)
        assertEquals(100, step3.ocrConfidencePercent)
        assertNotNull(step3.prediction)

        // Winner frame logs round, runs updateAIBrain, and deduplicates subsequent identical frame
        val winnerFrame = ParsedOcrFrame(
            trackType = null,
            trackSlot = null,
            vehicles = emptyList(),
            winner = VehicleType.ORV,
            rawText = "WINNER ORV"
        )
        val step4 = tracker.processFrame(
            frame = winnerFrame,
            history = emptyList(),
            brainState = brain,
            isAutoCapture = true,
            nowMillis = 1_009_000L
        )
        assertEquals(FrameStatus.ROUND_LOGGED, step4.status)
        assertNotNull(step4.loggedRound)
        assertNotNull(step4.updatedBrainState)
        assertEquals(1, step4.updatedBrainState?.evaluatedCount)

        val step5 = tracker.processFrame(
            frame = winnerFrame,
            history = listOf(step4.loggedRound!!),
            brainState = step4.updatedBrainState!!,
            isAutoCapture = true,
            nowMillis = 1_012_000L
        )
        assertEquals(FrameStatus.ALREADY_LOGGED_DUPLICATE, step5.status)
        assertNull(step5.loggedRound)
    }

    @Test
    fun `manual override and quick-save winner button immediately log and train AI brain`() {
        val tracker = RaceSessionTracker()
        val brain = AiBrainState()

        val overridden = tracker.applyManualOverride(
            track = TrackType.POT,
            slot = 3,
            lineup = listOf(VehicleType.MONSTER, VehicleType.SPORT, VehicleType.STOCK),
            history = emptyList(),
            brainState = brain
        )
        assertEquals(FrameStatus.LIVE_PREDICTION_READY, overridden.status)
        assertEquals(TrackType.POT, overridden.activeTrack)
        assertEquals(3, overridden.activeSlot)
        assertNotNull(overridden.prediction)

        val quickSaved = tracker.logManualWinner(
            winner = VehicleType.MONSTER,
            history = emptyList(),
            brainState = brain,
            nowMillis = 2_000_000L
        )
        assertNotNull(quickSaved)
        assertEquals(FrameStatus.ROUND_LOGGED, quickSaved!!.status)
        assertEquals(VehicleType.MONSTER, quickSaved.loggedRound?.winner)
        assertEquals(1, quickSaved.updatedBrainState?.evaluatedCount)
        assertEquals(1, quickSaved.updatedBrainState?.correctCount)
    }
}
