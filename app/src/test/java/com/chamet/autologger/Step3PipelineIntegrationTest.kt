package com.chamet.autologger

import com.chamet.autologger.ai.AiScoringEngine
import com.chamet.autologger.ai.SpeedSignal
import com.chamet.autologger.data.importdata.BackupJsonCodec
import com.chamet.autologger.data.importdata.BackupParseResult
import com.chamet.autologger.data.importdata.RaceLogImporter
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.Step3CalibrationState
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import com.chamet.autologger.ocr.FrameStatus
import com.chamet.autologger.ocr.OcrDocument
import com.chamet.autologger.ocr.OcrElement
import com.chamet.autologger.ocr.OcrLine
import com.chamet.autologger.ocr.OcrBlock
import com.chamet.autologger.ocr.RaceOcrParser
import com.chamet.autologger.ocr.RaceSessionTracker
import com.chamet.autologger.ocr.TrackBarAnalysisResult
import com.chamet.autologger.ocr.TrackBarSegmentType
import com.chamet.autologger.ui.HistoryFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Step3PipelineIntegrationTest {

    @Test
    fun `RaceOcrParser extracts per-car odds and unknown spans without breaking STOCK vs CAR`() {
        val parser = RaceOcrParser()
        val blocks = listOf(
            OcrBlock(
                text = "EXP 1 ???",
                left = 40,
                top = 80,
                right = 980,
                bottom = 140,
                lines = listOf(
                    OcrLine(
                        text = "EXP 1 ???",
                        left = 40,
                        top = 80,
                        right = 980,
                        bottom = 140,
                        elements = listOf(
                            OcrElement("EXP", 40, 80, 140, 130),
                            OcrElement("1", 150, 80, 180, 130),
                            OcrElement("???", 350, 80, 950, 135)
                        )
                    )
                )
            ),
            OcrBlock(
                text = "STOCK CAR   CAR   SUV",
                left = 80,
                top = 520,
                right = 980,
                bottom = 580,
                lines = listOf(
                    OcrLine(
                        text = "STOCK CAR CAR SUV",
                        left = 80,
                        top = 520,
                        right = 980,
                        bottom = 580,
                        elements = listOf(
                            OcrElement("STOCK", 100, 520, 210, 570),
                            OcrElement("CAR", 215, 520, 290, 570),
                            OcrElement("CAR", 480, 520, 580, 570),
                            OcrElement("SUV", 790, 520, 890, 570)
                        )
                    )
                )
            ),
            OcrBlock(
                text = "2.15x   3.40x   4.80x",
                left = 80,
                top = 620,
                right = 980,
                bottom = 670,
                lines = listOf(
                    OcrLine(
                        text = "2.15x 3.40x 4.80x",
                        left = 80,
                        top = 620,
                        right = 980,
                        bottom = 670,
                        elements = listOf(
                            OcrElement("2.15x", 140, 620, 260, 665),
                            OcrElement("3.40x", 475, 620, 595, 665),
                            OcrElement("4.80x", 785, 620, 905, 665)
                        )
                    )
                )
            )
        )

        val frame = parser.parse(OcrDocument(blocks, frameWidth = 1080, frameHeight = 1920))
        assertEquals(TrackType.EXP, frame.trackType)
        assertEquals(1, frame.trackSlot)
        assertEquals(listOf(VehicleType.STOCK, VehicleType.CAR, VehicleType.SUV), frame.vehicles)
        assertEquals(2.15, frame.oddsByVehicle[VehicleType.STOCK] ?: 0.0, 0.01)
        assertEquals(3.40, frame.oddsByVehicle[VehicleType.CAR] ?: 0.0, 0.01)
        assertEquals(4.80, frame.oddsByVehicle[VehicleType.SUV] ?: 0.0, 0.01)
        assertTrue(frame.ocrContainsUnknownQuestionMarks)
        assertEquals(1, frame.trackBarUnknownSpans.size)
        assertTrue(frame.trackBarUnknownSpans.first().startFraction in 0.30f..0.36f)
    }

    @Test
    fun `RaceSessionTracker integrates betting track bar + odds then logs full revealed segments and trains Step 3`() {
        val tracker = RaceSessionTracker(AiScoringEngine())
        val parser = RaceOcrParser()

        // Betting frame: 10% EXP + 90% UNKNOWN + odds
        val bettingFrame = parser.parse(
            lines = listOf(
                OcrLine("EXP 1", left = 60, top = 120, right = 250, bottom = 160),
                OcrLine("SUPER MONSTER ORV", left = 80, top = 520, right = 950, bottom = 570),
                OcrLine("1.65x 3.20x 5.10x", left = 80, top = 620, right = 950, bottom = 670)
            )
        )
        val bettingBar = TrackBarAnalysisResult(
            percentages = mapOf(
                TrackBarSegmentType.EXP to 10.0,
                TrackBarSegmentType.UNKNOWN to 90.0
            ),
            segments = emptyList()
        )
        val bettingUpdate = tracker.processFrame(
            frame = bettingFrame,
            history = emptyList(),
            brainState = AiBrainState(),
            isAutoCapture = false,
            bypassDebounce = true,
            nowMillis = 1_000_000L,
            trackBarAnalysis = bettingBar
        )
        assertEquals(FrameStatus.LIVE_PREDICTION_READY, bettingUpdate.status)
        assertNotNull(bettingUpdate.hiddenTrackPrediction)
        assertNotNull(bettingUpdate.calibratedPrediction)

        // Race-end frame with YOU LOSE overlay and revealed 10% EXP + 90% HIGH bar
        val winFrame = parser.parse(
            lines = listOf(
                OcrLine("EXP 1", left = 60, top = 120, right = 250, bottom = 160),
                OcrLine("SUPER MONSTER ORV", left = 80, top = 520, right = 950, bottom = 570),
                OcrLine("YOU LOSE", left = 400, top = 900, right = 680, bottom = 950),
                OcrLine("SUPER won, Next 3 s", left = 360, top = 960, right = 720, bottom = 1005)
            )
        )
        val revealedBar = TrackBarAnalysisResult(
            percentages = mapOf(
                TrackBarSegmentType.EXP to 10.0,
                TrackBarSegmentType.HIGH to 90.0
            ),
            segments = emptyList()
        )
        val finishUpdate = tracker.processFrame(
            frame = winFrame,
            history = emptyList(),
            brainState = AiBrainState(),
            isAutoCapture = false,
            bypassDebounce = true,
            nowMillis = 1_020_000L,
            trackBarAnalysis = revealedBar
        )

        assertEquals(FrameStatus.ROUND_LOGGED, finishUpdate.status)
        val round = finishUpdate.loggedRound!!
        assertEquals(VehicleType.SUPER, round.winner)
        assertEquals(10.0, round.segmentPercentages[TrackType.EXP] ?: 0.0, 0.1)
        assertEquals(90.0, round.segmentPercentages[TrackType.HIGH] ?: 0.0, 0.1)
        assertEquals(1.65, round.oddsMap[VehicleType.SUPER] ?: 0.0, 0.01)
        assertTrue(round.speedSignal.isNotBlank())
        assertEquals(1, finishUpdate.updatedBrainState!!.step3Calibration.evaluatedRounds)
    }

    @Test
    fun `History export, Text Import, and JSON Backup round-trip preserve Step 3 segment percentages, odds, and calibration`() {
        val round = RaceRound(
            id = 1L,
            timestampMillis = 1_735_400_000_000L,
            formattedTimestamp = "2026-12-28 15:33:20",
            trackType = TrackType.DIRT,
            trackSlot = 2,
            vehicle1 = VehicleType.STOCK,
            vehicle2 = VehicleType.CAR,
            vehicle3 = VehicleType.ORV,
            winner = VehicleType.ORV,
            predictedWinner = VehicleType.ORV,
            predictedWinPercent = 52.0,
            predictionDetails = "ORV 52.0%",
            hitMissStatus = "HIT",
            segmentPercentages = mapOf(TrackType.EXP to 20.0, TrackType.DIRT to 80.0),
            predictedHiddenTracks = listOf("DIRT", "POT"),
            hiddenTrackHit = true,
            speedSignal = SpeedSignal.HIGH_CONFIDENCE.name,
            effectiveSpeedDetails = "ORV 52.0% (Spd 92 @1.90x)",
            oddsMap = mapOf(VehicleType.STOCK to 3.40, VehicleType.CAR to 4.10, VehicleType.ORV to 1.90)
        )
        val brain = AiBrainState(
            step3Calibration = Step3CalibrationState(
                speedWeight = 58.0,
                oddsWeight = 27.0,
                momentumWeight = 15.0,
                evaluatedRounds = 12,
                highConfidenceEvaluated = 8,
                highConfidenceHits = 6,
                hiddenTrackEvaluated = 10,
                hiddenTrackHits = 7
            )
        )

        // 1. Copyable text export -> RaceLogImporter round-trip
        val exportedText = HistoryFragment.buildExportText(listOf(round), brain)
        assertTrue(exportedText.contains("Track Mix: DIRT 80%, EXP 20%"))
        val imported = RaceLogImporter.prepareAndTrainImport(
            rawText = exportedText,
            existingRounds = emptyList(),
            currentBrain = AiBrainState(),
            trainAi = true
        )
        assertEquals(1, imported.importedCount)
        assertEquals(0, imported.failedLineCount)
        val impRound = imported.roundsToInsert.first()
        assertEquals(80.0, impRound.segmentPercentages[TrackType.DIRT] ?: 0.0, 0.1)
        assertEquals(20.0, impRound.segmentPercentages[TrackType.EXP] ?: 0.0, 0.1)
        assertEquals(1.90, impRound.oddsMap[VehicleType.ORV] ?: 0.0, 0.01)
        assertEquals(1, imported.updatedBrain.step3Calibration.evaluatedRounds)

        // 2. JSON Backup round-trip
        val json = BackupJsonCodec.serializeBackup(listOf(round), brain, exportedAtMillis = 1_735_401_000_000L)
        val parsed = BackupJsonCodec.parseBackup(json)
        assertTrue(parsed is BackupParseResult.Success)
        val payload = (parsed as BackupParseResult.Success).payload
        assertEquals(58.0, payload.brainState!!.step3Calibration.speedWeight, 0.01)
        assertEquals(12, payload.brainState!!.step3Calibration.evaluatedRounds)
        assertEquals(80.0, payload.rounds.first().segmentPercentages[TrackType.DIRT] ?: 0.0, 0.1)
        assertEquals(true, payload.rounds.first().hiddenTrackHit)
        assertEquals(1.90, payload.rounds.first().oddsMap[VehicleType.ORV] ?: 0.0, 0.01)
    }
}
