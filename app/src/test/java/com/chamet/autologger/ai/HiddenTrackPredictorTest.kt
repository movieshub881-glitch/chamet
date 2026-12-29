package com.chamet.autologger.ai

import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import com.chamet.autologger.ocr.TrackBarAnalysisResult
import com.chamet.autologger.ocr.TrackBarSegmentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenTrackPredictorTest {

    @Test
    fun `sparse history uses smooth prior across all remaining tracks and sums scenarios to 1`() {
        val fewRounds = listOf(
            sampleRound(
                ts = 1_000L,
                track = TrackType.EXP,
                segments = mapOf(TrackType.EXP to 20.0, TrackType.HIGH to 80.0),
                winner = VehicleType.SPORT
            )
        )

        val result = HiddenTrackPredictor.predict(
            visibleSegments = mapOf(TrackType.EXP to 25.0),
            unknownPercent = 75.0,
            previousRoundTracks = listOf(TrackType.HIGH),
            history = fewRounds,
            maxScenarios = 5
        )

        assertTrue(result.usedSparsePrior)
        assertEquals(5, result.topHiddenCandidates.size)
        assertFalse(result.topHiddenCandidates.any { it.hiddenTrack == TrackType.EXP })

        val candSum = result.topHiddenCandidates.sumOf { it.probability }
        assertEquals(1.0, candSum, 0.001)

        val scenarioProbSum = result.scenarios.sumOf { it.probability }
        assertEquals(1.0, scenarioProbSum, 0.001)

        result.scenarios.forEach { sc ->
            assertEquals(1.0, sc.trackMix.values.sum(), 0.001)
            assertTrue(sc.trackMix.containsKey(TrackType.EXP))
        }
    }

    @Test
    fun `mature conditional frequency and markov transition prioritize recurring EXP plus DIRT pattern`() {
        val history = mutableListOf<RaceRound>()
        var ts = 1_000_000L
        repeat(18) {
            history.add(
                sampleRound(
                    ts = ts,
                    track = TrackType.HIGH,
                    segments = mapOf(TrackType.HIGH to 100.0),
                    winner = VehicleType.SUPER
                )
            )
            ts += 60_000L
            history.add(
                sampleRound(
                    ts = ts,
                    track = TrackType.DIRT,
                    segments = mapOf(TrackType.EXP to 10.0, TrackType.DIRT to 90.0),
                    winner = VehicleType.ORV
                )
            )
            ts += 60_000L
        }

        val result = HiddenTrackPredictor.predict(
            visibleSegments = mapOf(TrackType.EXP to 10.0),
            unknownPercent = 90.0,
            previousRoundTracks = listOf(TrackType.HIGH),
            history = history,
            maxScenarios = 4
        )

        assertFalse(result.usedSparsePrior)
        assertEquals(TrackType.DIRT, result.topHiddenCandidates.first().hiddenTrack)
        assertTrue(result.topHiddenCandidates.first().probability > 0.30)

        val topScenario = result.scenarios.first()
        assertEquals(0.10, topScenario.trackMix[TrackType.EXP] ?: 0.0, 0.05)
        assertEquals(0.90, topScenario.trackMix[TrackType.DIRT] ?: 0.0, 0.05)
        assertTrue(topScenario.name.contains("Scenario A"))
        assertTrue(topScenario.name.contains("Dirt"))
    }

    @Test
    fun `transition table round-trips cleanly through JSON and predictFromBarAnalysis maps unknown pct`() {
        var table = HiddenTrackTransitionTable()
        repeat(6) {
            table = HiddenTrackPredictor.recordObservation(
                table = table,
                revealedMixPercent = mapOf(TrackType.DESS to 15.0, TrackType.DIRT to 85.0),
                previousRoundTracks = listOf(TrackType.POT),
                visibleHint = TrackType.DESS to 15.0
            )
        }

        val encoded = table.toJson()
        val decoded = HiddenTrackTransitionTable.fromJson(encoded)
        assertEquals(6, decoded.totalRoundsObserved)

        val analysis = TrackBarAnalysisResult(
            percentages = mapOf(
                TrackBarSegmentType.DESS to 15.0,
                TrackBarSegmentType.UNKNOWN to 85.0
            ),
            segments = emptyList()
        )
        val (visible, unknown) = HiddenTrackPredictor.extractVisibleSegmentsFromAnalysis(
            analysis = analysis,
            fallbackVisibleTrack = TrackType.DESS
        )
        assertEquals(15.0, visible[TrackType.DESS] ?: 0.0, 0.01)
        assertEquals(85.0, unknown, 0.01)

        val pred = HiddenTrackPredictor.predict(
            visibleSegments = visible,
            unknownPercent = unknown,
            previousRoundTracks = listOf(TrackType.POT),
            history = emptyList(),
            persistedTable = decoded
        )
        assertEquals(TrackType.DIRT, pred.topHiddenCandidates.first().hiddenTrack)
    }

    private fun sampleRound(
        ts: Long,
        track: TrackType,
        segments: Map<TrackType, Double>,
        winner: VehicleType
    ): RaceRound = RaceRound(
        timestampMillis = ts,
        formattedTimestamp = "2026-12-28 10:00:00",
        trackType = track,
        trackSlot = 1,
        vehicle1 = VehicleType.SPORT,
        vehicle2 = VehicleType.ORV,
        vehicle3 = VehicleType.SUPER,
        winner = winner,
        segmentPercentages = segments
    )
}
