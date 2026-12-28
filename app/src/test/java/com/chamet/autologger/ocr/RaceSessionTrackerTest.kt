package com.chamet.autologger.ocr

import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RaceSessionTrackerTest {

    @Test
    fun `requires 2 consecutive frames logs structured round details and blocks duplicate screen scans`() {
        val tracker = RaceSessionTracker()
        val brain = AiBrainState()

        val noisyFlicker = ParsedOcrFrame(
            trackType = TrackType.EXP,
            trackSlot = 1,
            vehicles = listOf(VehicleType.CAR, VehicleType.ATV, VehicleType.SUV),
            winner = null,
            rawText = "EXP 1"
        )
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

        // Stray winner outside active lineup [ORV, SPORT, SUV] must be rejected
        val strayWinnerFrame = ParsedOcrFrame(
            trackType = null,
            trackSlot = null,
            vehicles = emptyList(),
            winner = VehicleType.SUPER,
            rawText = "SUPER WIN"
        )
        val strayCheck = tracker.processFrame(
            frame = strayWinnerFrame,
            history = emptyList(),
            brainState = brain,
            isAutoCapture = true,
            nowMillis = 1_007_500L
        )
        assertEquals(FrameStatus.LIVE_PREDICTION_READY, strayCheck.status)
        assertNull(strayCheck.loggedRound)

        val winnerFrame = ParsedOcrFrame(
            trackType = null,
            trackSlot = null,
            vehicles = emptyList(),
            winner = VehicleType.ORV,
            rawText = "ORV\nYOU WIN\n+500"
        )
        val step4 = tracker.processFrame(
            frame = winnerFrame,
            history = emptyList(),
            brainState = brain,
            isAutoCapture = true,
            nowMillis = 1_009_000L
        )
        assertEquals(FrameStatus.ROUND_LOGGED, step4.status)
        val logged = step4.loggedRound!!
        assertEquals("HIT", logged.hitMissStatus)
        assertTrue(logged.predictionDetails.contains("ORV"))
        assertTrue(logged.predictionDetails.contains("SPORT"))
        assertTrue(logged.predictionDetails.contains("SUV"))
        val copyable = logged.toCopyableText(rowNumber = 1)
        assertTrue(copyable.contains("Round #1"))
        assertTrue(copyable.contains("Status: HIT"))
        assertTrue(copyable.contains("Actual Winner: ORV"))

        // Auto-capture stays debounced on repeated frames
        val step5 = tracker.processFrame(
            frame = winnerFrame,
            history = listOf(logged),
            brainState = step4.updatedBrainState!!,
            isAutoCapture = true,
            nowMillis = 1_012_000L
        )
        assertEquals(FrameStatus.ALREADY_LOGGED_DUPLICATE, step5.status)
        assertNull(step5.loggedRound)

        // Manual OCR scan within 45s on same unchanged winner screen is also debounced
        val step6 = tracker.processFrame(
            frame = winnerFrame,
            history = listOf(logged),
            brainState = step4.updatedBrainState!!,
            isAutoCapture = false,
            nowMillis = 1_020_000L
        )
        assertEquals(FrameStatus.ALREADY_LOGGED_DUPLICATE, step6.status)
        assertNull(step6.loggedRound)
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
            winner = VehicleType.STOCK,
            history = emptyList(),
            brainState = brain,
            nowMillis = 2_000_000L
        )
        assertNotNull(quickSaved)
        assertEquals(FrameStatus.ROUND_LOGGED, quickSaved!!.status)
        assertEquals(VehicleType.STOCK, quickSaved.loggedRound?.winner)
        assertEquals("MISS", quickSaved.loggedRound?.hitMissStatus)
        assertEquals(1, quickSaved.updatedBrainState?.evaluatedCount)
        assertEquals(0, quickSaved.updatedBrainState?.correctCount)
    }

    @Test
    fun `back-to-back race with 1 pre-race frame promotes pending lineup when YOU LOSE winner arrives`() {
        val tracker = RaceSessionTracker()
        val brain = AiBrainState()

        // Race 1 confirmed
        val race1Pre = ParsedOcrFrame(
            trackType = TrackType.HIGH,
            trackSlot = 2,
            vehicles = listOf(VehicleType.MOTOR, VehicleType.SPORT, VehicleType.MONSTER),
            winner = null,
            rawText = "HIGH 2"
        )
        tracker.processFrame(race1Pre, emptyList(), brain, isAutoCapture = true, nowMillis = 10_000L)
        tracker.processFrame(race1Pre, emptyList(), brain, isAutoCapture = true, nowMillis = 13_000L)

        // Race 2 only gets 1 pre-race frame (stays 1/2 pending in consensus buffer)
        val race2SinglePre = ParsedOcrFrame(
            trackType = TrackType.BUMPY,
            trackSlot = 1,
            vehicles = listOf(VehicleType.ATV, VehicleType.ORV, VehicleType.STOCK),
            winner = null,
            rawText = "BUMPY 1"
        )
        tracker.processFrame(race2SinglePre, emptyList(), brain, isAutoCapture = true, nowMillis = 20_000L)

        // Race 2 ends with modal covering track/slot/other cars, showing STOCK + YOU LOSE
        val race2Win = ParsedOcrFrame(
            trackType = null,
            trackSlot = null,
            vehicles = emptyList(),
            winner = VehicleType.STOCK,
            rawText = "STOCK CAR\nYOU LOSE"
        )
        val res = tracker.processFrame(race2Win, emptyList(), brain, isAutoCapture = true, nowMillis = 26_000L)

        assertEquals(FrameStatus.ROUND_LOGGED, res.status)
        assertNotNull(res.loggedRound)
        assertEquals(TrackType.BUMPY, res.loggedRound?.trackType)
        assertEquals(1, res.loggedRound?.trackSlot)
        assertEquals(VehicleType.STOCK, res.loggedRound?.winner)
    }

    @Test
    fun `cold-start single pre-race frame pending lineup promotes cleanly on YOU WIN visual winner`() {
        val tracker = RaceSessionTracker()
        val brain = AiBrainState()

        val firstPreRace = ParsedOcrFrame(
            trackType = TrackType.EXP,
            trackSlot = 2,
            vehicles = listOf(VehicleType.ORV, VehicleType.MONSTER, VehicleType.SUV),
            winner = null,
            rawText = "EXP 2\nORV MONSTER SUV"
        )
        val pendingStep = tracker.processFrame(
            firstPreRace,
            emptyList(),
            brain,
            isAutoCapture = true,
            nowMillis = 5_000L
        )
        assertEquals(FrameStatus.PENDING_CONSENSUS, pendingStep.status)
        assertEquals(listOf(VehicleType.ORV, VehicleType.MONSTER, VehicleType.SUV), tracker.getPendingLineup())

        // Visual podium matcher resolves SUV even though YOU WIN screen has zero vehicle text
        val youWinResolved = ParsedOcrFrame(
            trackType = null,
            trackSlot = null,
            vehicles = emptyList(),
            winner = VehicleType.SUV,
            rawText = "10,613,391\n17,140,132\n35,927,550\nYOU WIN\nReward 1",
            hasOutcomeBanner = true,
            outcomeAnchorTopY = 780
        )
        val res = tracker.processFrame(
            youWinResolved,
            emptyList(),
            brain,
            isAutoCapture = true,
            nowMillis = 18_000L
        )
        assertEquals(FrameStatus.ROUND_LOGGED, res.status)
        assertEquals(TrackType.EXP, res.loggedRound?.trackType)
        assertEquals(2, res.loggedRound?.trackSlot)
        assertEquals(VehicleType.SUV, res.loggedRound?.winner)
    }

    @Test
    fun `consecutive identical races log properly after sustained non-winner frames`() {
        val tracker = RaceSessionTracker()
        val brain = AiBrainState()
        val preFrame = ParsedOcrFrame(
            trackType = TrackType.HIGH,
            trackSlot = 1,
            vehicles = listOf(VehicleType.ORV, VehicleType.MONSTER, VehicleType.SUV),
            winner = null,
            rawText = "HIGH 1"
        )
        val winFrame = ParsedOcrFrame(
            trackType = null,
            trackSlot = null,
            vehicles = emptyList(),
            winner = VehicleType.SUV,
            rawText = "YOU WIN\nReward 1",
            hasOutcomeBanner = true
        )

        tracker.processFrame(preFrame, emptyList(), brain, true, nowMillis = 1_000L)
        tracker.processFrame(preFrame, emptyList(), brain, true, nowMillis = 4_000L)
        val log1 = tracker.processFrame(winFrame, emptyList(), brain, true, nowMillis = 12_000L)
        assertEquals(FrameStatus.ROUND_LOGGED, log1.status)

        // 3 consecutive non-winner frames simulate a brand new race cycle even with identical track & lineup
        tracker.processFrame(preFrame, listOf(log1.loggedRound!!), log1.updatedBrainState!!, true, nowMillis = 20_000L)
        tracker.processFrame(preFrame, listOf(log1.loggedRound!!), log1.updatedBrainState!!, true, nowMillis = 23_000L)
        tracker.processFrame(preFrame, listOf(log1.loggedRound!!), log1.updatedBrainState!!, true, nowMillis = 26_000L)

        val log2 = tracker.processFrame(winFrame, listOf(log1.loggedRound!!), log1.updatedBrainState!!, true, nowMillis = 36_000L)
        assertEquals(FrameStatus.ROUND_LOGGED, log2.status)
    }

    @Test
    fun `round 2 YOU WIN resolves card index against fresh 1-frame pending lineup instead of round 1 stale lineup`() {
        val tracker = RaceSessionTracker()
        val brain = AiBrainState()

        val r1Pre = ParsedOcrFrame(
            trackType = TrackType.HIGH,
            trackSlot = 1,
            vehicles = listOf(VehicleType.ORV, VehicleType.MONSTER, VehicleType.SUV),
            winner = null,
            rawText = "HIGH 1"
        )
        val r1Win = ParsedOcrFrame(
            trackType = null,
            trackSlot = null,
            vehicles = emptyList(),
            winner = VehicleType.SUV,
            rawText = "YOU WIN\nReward 1",
            hasOutcomeBanner = true
        )
        tracker.processFrame(r1Pre, emptyList(), brain, true, nowMillis = 1_000L)
        tracker.processFrame(r1Pre, emptyList(), brain, true, nowMillis = 4_000L)
        val log1 = tracker.processFrame(r1Win, emptyList(), brain, true, nowMillis = 12_000L)
        assertEquals(FrameStatus.ROUND_LOGGED, log1.status)

        // Round 2 betting catches only 1 clean pre-race frame with same cars in shuffled card order
        val r2SinglePre = ParsedOcrFrame(
            trackType = TrackType.HIGH,
            trackSlot = 1,
            vehicles = listOf(VehicleType.SUV, VehicleType.ORV, VehicleType.MONSTER),
            winner = null,
            rawText = "HIGH 1"
        )
        tracker.processFrame(r2SinglePre, listOf(log1.loggedRound!!), log1.updatedBrainState!!, true, nowMillis = 20_000L)
        // Racing frame with zero car text does NOT overwrite pending lineup
        val r2Race = ParsedOcrFrame(
            trackType = null,
            trackSlot = null,
            vehicles = emptyList(),
            winner = null,
            rawText = "RACE IN PROGRESS"
        )
        tracker.processFrame(r2Race, listOf(log1.loggedRound!!), log1.updatedBrainState!!, true, nowMillis = 23_000L)

        // OverlayCaptureService queries getLineupForWinnerResolution() on YOU WIN: must prefer R2's shuffled order!
        val resolutionLineup = tracker.getLineupForWinnerResolution()
        assertEquals(listOf(VehicleType.SUV, VehicleType.ORV, VehicleType.MONSTER), resolutionLineup)

        // Card 2 (MONSTER) wins Round 2 visually -> must log MONSTER cleanly
        val r2Win = ParsedOcrFrame(
            trackType = null,
            trackSlot = null,
            vehicles = emptyList(),
            winner = resolutionLineup[2],
            rawText = "YOU WIN\nReward 1",
            hasOutcomeBanner = true
        )
        val log2 = tracker.processFrame(r2Win, listOf(log1.loggedRound!!), log1.updatedBrainState!!, true, nowMillis = 27_000L)
        assertEquals(FrameStatus.ROUND_LOGGED, log2.status)
        assertEquals(VehicleType.MONSTER, log2.loggedRound?.winner)
    }

    @Test
    fun `stale round 1 lineup does not discard round 2 YOU LOSE winner after leaving previous finish banner`() {
        val tracker = RaceSessionTracker()
        val brain = AiBrainState()

        val r1Pre = ParsedOcrFrame(
            trackType = TrackType.DIRT,
            trackSlot = 2,
            vehicles = listOf(VehicleType.ORV, VehicleType.MONSTER, VehicleType.SUV),
            winner = null,
            rawText = "DIRT 2"
        )
        val r1Win = ParsedOcrFrame(null, null, emptyList(), VehicleType.ORV, "ORV won")
        tracker.processFrame(r1Pre, emptyList(), brain, true, nowMillis = 1_000L)
        tracker.processFrame(r1Pre, emptyList(), brain, true, nowMillis = 4_000L)
        val log1 = tracker.processFrame(r1Win, emptyList(), brain, true, nowMillis = 12_000L)
        assertEquals(FrameStatus.ROUND_LOGGED, log1.status)

        // Round 2 betting/racing never captures a complete 3-car list (only partial text for 2 frames)
        val r2Partial = ParsedOcrFrame(null, null, listOf(VehicleType.STOCK, VehicleType.ATV), null, "STOCK ATV")
        tracker.processFrame(r2Partial, listOf(log1.loggedRound!!), log1.updatedBrainState!!, true, nowMillis = 18_000L)
        tracker.processFrame(r2Partial, listOf(log1.loggedRound!!), log1.updatedBrainState!!, true, nowMillis = 21_000L)

        // Round 2 finishes with YOU LOSE / STOCK won, Next 3 s (not in round 1's [ORV, MONSTER, SUV])
        val r2Lose = ParsedOcrFrame(null, null, emptyList(), VehicleType.STOCK, "YOU LOSE\nSTOCK won, Next 3 s", hasOutcomeBanner = true)
        val res = tracker.processFrame(r2Lose, listOf(log1.loggedRound!!), log1.updatedBrainState!!, true, nowMillis = 28_000L)
        assertEquals(VehicleType.STOCK, res.detectedWinner)
    }
}
