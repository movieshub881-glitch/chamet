package com.chamet.autologger.ai

import com.chamet.autologger.domain.model.Lucky28BrainState
import com.chamet.autologger.domain.model.Lucky28CellSnapshot
import com.chamet.autologger.domain.model.Lucky28Round
import com.chamet.autologger.domain.model.Lucky28TickState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Lucky28PredictionEngineTest {

    private val engine = Lucky28PredictionEngine()

    @Test
    fun predict_excludesAllRedNumbersAcrossExtremeInputs() {
        val roundRed = setOf(0, 1, 2, 3, 13, 14, 15, 24, 25, 26, 27)
        val liveRed = setOf(10, 11)
        val blacklisted = roundRed + liveRed

        val cells = (0..27).map { n ->
            when {
                n in blacklisted -> Lucky28CellSnapshot(
                    number = n,
                    tickState = Lucky28TickState.RED,
                    isRedNow = true,
                    whiteFillRatio = 0.0,
                    yellowOverflowRatio = 0.0,
                    totalFillRatio = 1.0
                )
                n in 16..21 -> Lucky28CellSnapshot(
                    number = n,
                    tickState = Lucky28TickState.WHITE,
                    isRedNow = false,
                    whiteFillRatio = 0.50,
                    yellowOverflowRatio = 0.0,
                    totalFillRatio = 0.50
                )
                else -> Lucky28CellSnapshot(
                    number = n,
                    tickState = Lucky28TickState.YELLOW,
                    isRedNow = false,
                    whiteFillRatio = 0.45,
                    yellowOverflowRatio = 0.22,
                    totalFillRatio = 0.67
                )
            }
        }

        val signals = Lucky28PredictionEngine.RoundAggregateSignals(
            roundRedNumbers = roundRed,
            liveRedNumbers = liveRed,
            redFramesByNumber = IntArray(28) { idx -> if (idx in blacklisted) 5 else 0 },
            yellowFramesByNumber = IntArray(28) { idx -> if (idx in setOf(4, 5, 6, 7, 8, 9)) 4 else 0 },
            recentAvgYellowByNumber = DoubleArray(28) { idx -> if (idx in 16..21) 0.0 else 0.22 },
            latestCells = cells,
            capturedFrameCount = 8
        )

        val result = engine.predict(signals, history = emptyList(), brainState = Lucky28BrainState())

        assertEquals(8, result.top8Predictions.size)
        assertTrue(result.predictedNumbers.none { it in blacklisted })
        assertTrue(result.allSafeRanked.none { it.number in blacklisted })
        assertTrue(result.safePoolNumbers.intersect(blacklisted).isEmpty())
    }

    @Test
    fun predict_whenFewerThan8SafeNumbersRemain_returnsOnlySafeNumbersNeverRed() {
        val roundRed = (0..22).toSet()
        val signals = Lucky28PredictionEngine.RoundAggregateSignals(
            roundRedNumbers = roundRed,
            liveRedNumbers = emptySet(),
            redFramesByNumber = IntArray(28) { if (it <= 22) 3 else 0 },
            latestCells = (0..27).map { n ->
                Lucky28CellSnapshot(
                    number = n,
                    tickState = if (n <= 22) Lucky28TickState.RED else Lucky28TickState.WHITE,
                    isRedNow = n <= 22,
                    whiteFillRatio = if (n <= 22) 0.0 else 0.48
                )
            },
            capturedFrameCount = 4
        )

        val result = engine.predict(signals)

        assertEquals(5, result.top8Predictions.size)
        assertEquals(setOf(23, 24, 25, 26, 27), result.predictedNumbers.toSet())
        assertTrue(result.predictedNumbers.none { it in roundRed })
    }

    @Test
    fun predict_whenAll28NumbersAreRed_returnsEmptyZeroLeak() {
        val allRed = (0..27).toSet()
        val result = engine.predict(
            Lucky28PredictionEngine.RoundAggregateSignals(
                roundRedNumbers = allRed,
                liveRedNumbers = allRed
            )
        )
        assertTrue(result.top8Predictions.isEmpty())
        assertTrue(result.allSafeRanked.isEmpty())
        assertTrue(result.safePoolNumbers.isEmpty())
    }

    @Test
    fun predict_andUpdateBrainOnResult_learnsOnlineWhilePreservingZeroRedViolations() {
        // Clip 2 style board: 0..3 and 14..27 showed red, winner sum = 10 (S/E)
        val roundRed = ((0..3) + (14..27)).toSet()
        val cells = (0..27).map { n ->
            if (n in roundRed) {
                Lucky28CellSnapshot(n, Lucky28TickState.RED, isRedNow = true, totalFillRatio = 1.0)
            } else {
                Lucky28CellSnapshot(
                    number = n,
                    tickState = Lucky28TickState.WHITE,
                    isRedNow = false,
                    whiteFillRatio = if (n in listOf(10, 11, 12, 13)) 0.52 else 0.35,
                    totalFillRatio = if (n in listOf(10, 11, 12, 13)) 0.52 else 0.35
                )
            }
        }
        val signals = Lucky28PredictionEngine.RoundAggregateSignals(
            roundRedNumbers = roundRed,
            liveRedNumbers = emptySet(),
            redFramesByNumber = IntArray(28) { if (it in roundRed) 6 else 0 },
            latestCells = cells,
            capturedFrameCount = 10
        )

        val history = listOf(
            Lucky28Round(
                timestampMillis = 1_000L,
                formattedTimestamp = "2026-12-30 20:30:45",
                digit1 = 8, digit2 = 7, digit3 = 5,
                winnerSum = 20
            )
        )

        val prediction = engine.predict(signals, history, Lucky28BrainState())
        assertEquals(8, prediction.top8Predictions.size)
        assertTrue(prediction.predictedNumbers.none { it in roundRed })
        assertTrue("Expected safe center S number 10 in Top 8, got ${prediction.predictedNumbers}", 10 in prediction.predictedNumbers)

        val updated = engine.updateBrainOnResult(
            currentBrain = Lucky28BrainState(),
            prediction = prediction,
            actualWinnerSum = 10,
            roundRedNumbers = roundRed
        )

        assertEquals(1, updated.evaluatedCount)
        assertEquals(1, updated.top8HitCount)
        assertEquals(1, updated.currentStreak)
        assertEquals(1, updated.bestStreak)
        assertEquals(1, updated.redAvoidedSuccessCount)
        val weightSum = updated.dicePriorWeight +
            updated.barSweetSpotWeight +
            updated.sideEdgeWeight +
            updated.parityEdgeWeight +
            updated.lowYellowWeight +
            updated.historyNeighborWeight
        assertEquals(100.0, weightSum, 0.05)

        // Verify red winner is counted accurately in redAvoidedSuccessCount without crashing
        val redWinnerBrain = engine.updateBrainOnResult(updated, prediction, actualWinnerSum = 0, roundRedNumbers = roundRed)
        assertEquals(2, redWinnerBrain.evaluatedCount)
        assertEquals(1, redWinnerBrain.top8HitCount)
        assertEquals(0, redWinnerBrain.currentStreak)
        assertEquals(1, redWinnerBrain.redAvoidedSuccessCount)
        assertFalse(0 in prediction.predictedNumbers)
    }
}
