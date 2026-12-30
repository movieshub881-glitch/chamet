package com.chamet.autologger.ocr

import com.chamet.autologger.domain.model.Lucky28BrainState
import com.chamet.autologger.domain.model.Lucky28CellSnapshot
import com.chamet.autologger.domain.model.Lucky28FrameAnalysis
import com.chamet.autologger.domain.model.Lucky28TickState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Lucky28SessionTrackerTest {

    @Test
    fun processFrame_retainsCumulativeRoundRedBlacklistEvenAfterRedBarsClear() {
        val tracker = Lucky28SessionTracker()
        val earlyReds = setOf(0, 1, 2, 3, 7, 11)

        // Frame 1 (30s left): early reds visible
        val frame1 = Lucky28FrameAnalysis(
            isLucky28Screen = true,
            isBettingGridVisible = true,
            countdownSeconds = 30,
            poolDiamonds = 12_000_000L,
            playerCount = 410,
            cells = (0..27).map { n ->
                Lucky28CellSnapshot(
                    number = n,
                    tickState = if (n in earlyReds) Lucky28TickState.RED else Lucky28TickState.WHITE,
                    isRedNow = n in earlyReds,
                    whiteFillRatio = if (n in earlyReds) 0.0 else 0.45
                )
            },
            liveRedNumbers = earlyReds
        )

        val upd1 = tracker.processFrame(
            frame = frame1,
            frameWidth = 720,
            frameHeight = 1568,
            history = emptyList(),
            brainState = Lucky28BrainState(),
            nowMillis = 10_000L
        )
        assertEquals(earlyReds.sorted(), upd1.roundRedNumbers)
        assertNotNull(upd1.prediction)
        assertTrue(upd1.prediction!!.predictedNumbers.none { it in earlyReds })

        // Frame 2 (3s left): red bars vanished completely as pool grew
        val frame2 = Lucky28FrameAnalysis(
            isLucky28Screen = true,
            isBettingGridVisible = true,
            countdownSeconds = 3,
            poolDiamonds = 29_099_641L,
            playerCount = 517,
            cells = (0..27).map { n ->
                Lucky28CellSnapshot(
                    number = n,
                    tickState = Lucky28TickState.WHITE,
                    isRedNow = false,
                    whiteFillRatio = 0.50
                )
            },
            liveRedNumbers = emptySet()
        )

        val upd2 = tracker.processFrame(
            frame = frame2,
            frameWidth = 720,
            frameHeight = 1568,
            history = emptyList(),
            brainState = Lucky28BrainState(),
            nowMillis = 37_000L
        )

        assertTrue(upd2.liveRedNumbers.isEmpty())
        assertEquals(earlyReds.sorted(), upd2.roundRedNumbers)
        assertNotNull(upd2.prediction)
        assertTrue(
            "Transient early-round reds $earlyReds must stay excluded: ${upd2.prediction!!.predictedNumbers}",
            upd2.prediction!!.predictedNumbers.none { it in earlyReds }
        )
    }

    @Test
    fun processFrame_logsCompletedResultDeduplicatesAndResetsOnNewRound() {
        val tracker = Lucky28SessionTracker()
        val earlyReds = setOf(0, 1, 2, 3, 24, 25, 26, 27)
        val bettingFrame = Lucky28FrameAnalysis(
            isLucky28Screen = true,
            isBettingGridVisible = true,
            countdownSeconds = 12,
            poolDiamonds = 25_000_000L,
            playerCount = 500,
            cells = (0..27).map { n ->
                Lucky28CellSnapshot(
                    number = n,
                    tickState = if (n in earlyReds) Lucky28TickState.RED else Lucky28TickState.WHITE,
                    isRedNow = n in earlyReds,
                    whiteFillRatio = if (n in earlyReds) 0.0 else 0.50
                )
            },
            liveRedNumbers = earlyReds
        )

        tracker.processFrame(bettingFrame, 720, 1568, emptyList(), Lucky28BrainState(), nowMillis = 1_000L)

        // Result screen arrives: 9+4+3=16 (B/E)
        val resultFrame = Lucky28FrameAnalysis(
            isLucky28Screen = true,
            isBettingGridVisible = false,
            isResultScreenVisible = true,
            resultDigits = Triple(9, 4, 3),
            resultSum = 16,
            resultTags = "B/E",
            winnersCount = 322,
            poolDiamonds = 29_099_641L
        )

        val logUpd = tracker.processFrame(
            frame = resultFrame,
            frameWidth = 720,
            frameHeight = 1568,
            history = emptyList(),
            brainState = Lucky28BrainState(),
            nowMillis = 15_000L
        )

        assertNotNull(logUpd.loggedRound)
        assertEquals(16, logUpd.loggedRound!!.winnerSum)
        assertEquals("9+4+3=16", logUpd.loggedRound!!.digitsEquation)
        assertEquals(earlyReds.sorted(), logUpd.loggedRound!!.redExcludedNumbers)
        assertTrue(logUpd.loggedRound!!.predictedTop8.none { it in earlyReds })
        assertNotNull(logUpd.updatedBrainState)
        assertEquals(1, logUpd.updatedBrainState!!.evaluatedCount)

        // Repeated identical result banner frame 1.2s later must not double-log
        val dupUpd = tracker.processFrame(
            frame = resultFrame,
            frameWidth = 720,
            frameHeight = 1568,
            history = listOf(logUpd.loggedRound!!),
            brainState = logUpd.updatedBrainState!!,
            nowMillis = 16_200L
        )
        assertNull(dupUpd.loggedRound)
        assertNull(dupUpd.updatedBrainState)

        // Next betting round begins: roundCompleted=true & nonResultFramesSinceComplete >= 1 after result -> resets
        val nextRoundCleanGrid = Lucky28FrameAnalysis(
            isLucky28Screen = true,
            isBettingGridVisible = true,
            countdownSeconds = 40,
            poolDiamonds = 500_000L,
            playerCount = 480,
            cells = (0..27).map { Lucky28CellSnapshot(it, Lucky28TickState.WHITE, isRedNow = false, whiteFillRatio = 0.25) },
            liveRedNumbers = emptySet()
        )
        tracker.processFrame(
            nextRoundCleanGrid, 720, 1568, listOf(logUpd.loggedRound!!), logUpd.updatedBrainState!!, nowMillis = 20_000L
        )
        val afterResetUpd = tracker.processFrame(
            nextRoundCleanGrid, 720, 1568, listOf(logUpd.loggedRound!!), logUpd.updatedBrainState!!, nowMillis = 21_200L
        )
        assertTrue(afterResetUpd.roundRedNumbers.isEmpty())
    }

    @Test
    fun logManualWinner_tracksAgainstActiveRoundRedList() {
        val tracker = Lucky28SessionTracker()
        val earlyReds = setOf(0, 1, 2, 3, 24, 25, 26, 27)
        val gridFrame = Lucky28FrameAnalysis(
            isLucky28Screen = true,
            isBettingGridVisible = true,
            countdownSeconds = 18,
            cells = (0..27).map { n ->
                Lucky28CellSnapshot(
                    number = n,
                    tickState = if (n in earlyReds) Lucky28TickState.RED else Lucky28TickState.WHITE,
                    isRedNow = n in earlyReds,
                    whiteFillRatio = if (n in earlyReds) 0.0 else 0.50
                )
            },
            liveRedNumbers = earlyReds
        )
        tracker.processFrame(gridFrame, 720, 1568, emptyList(), Lucky28BrainState(), nowMillis = 5_000L)

        val manual = tracker.logManualWinner(
            winnerSum = 14,
            history = emptyList(),
            brainState = Lucky28BrainState(),
            nowMillis = 9_000L
        )

        assertNotNull(manual)
        assertNotNull(manual!!.loggedRound)
        assertEquals(14, manual.loggedRound!!.winnerSum)
        assertEquals(earlyReds.sorted(), manual.loggedRound!!.redExcludedNumbers)
        assertNotNull(manual.updatedBrainState)
        assertEquals(1, manual.updatedBrainState!!.evaluatedCount)
    }
}
