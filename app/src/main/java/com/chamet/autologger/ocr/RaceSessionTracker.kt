package com.chamet.autologger.ocr

import com.chamet.autologger.ai.AiPredictionResult
import com.chamet.autologger.ai.AiScoringEngine
import com.chamet.autologger.ai.CalibratedPredictionResult
import com.chamet.autologger.ai.HiddenTrackPredictionResult
import com.chamet.autologger.ai.HiddenTrackPredictor
import com.chamet.autologger.ai.HiddenTrackTransitionTable
import com.chamet.autologger.ai.SelfTrainer
import com.chamet.autologger.ai.council.CouncilAnalysisSnapshot
import com.chamet.autologger.ai.council.CouncilConsensusEngine
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.SpeedMatrix
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class FrameStatus {
    NO_RACE_DETECTED,
    PENDING_CONSENSUS,
    LIVE_PREDICTION_READY,
    ROUND_LOGGED,
    ALREADY_LOGGED_DUPLICATE,
    WAITING_FOR_MISSING_FIELDS
}

data class SessionFrameUpdate(
    val status: FrameStatus,
    val statusMessage: String,
    val activeTrack: TrackType?,
    val activeSlot: Int?,
    val activeLineup: List<VehicleType>,
    val detectedWinner: VehicleType?,
    val prediction: AiPredictionResult?,
    val loggedRound: RaceRound?,
    val updatedBrainState: AiBrainState?,
    val ocrConfidencePercent: Int,
    val consensusInfo: String,
    val rawOcrDebugText: String,
    val cleanedOcrDebugText: String,
    val councilSnapshot: CouncilAnalysisSnapshot? = null,
    val trackBarAnalysis: TrackBarAnalysisResult? = null,
    val hiddenTrackPrediction: HiddenTrackPredictionResult? = null,
    val calibratedPrediction: CalibratedPredictionResult? = null,
    val oddsByVehicle: Map<VehicleType, Double> = emptyMap()
)

class RaceSessionTracker(
    private val aiEngine: AiScoringEngine = AiScoringEngine(),
    private val consensusBuffer: OcrConsensusBuffer = OcrConsensusBuffer(requiredConsecutiveFrames = 2),
    private val selfTrainer: SelfTrainer = SelfTrainer()
) {
    private var lastPrediction: AiPredictionResult? = null
    private var lastCouncilSnapshot: CouncilAnalysisSnapshot? = null
    private var lastHiddenPrediction: HiddenTrackPredictionResult? = null
    private var lastCalibratedPrediction: CalibratedPredictionResult? = null
    private var lastTrackBarAnalysis: TrackBarAnalysisResult? = null
    private var lastBettingVisibleSegments: Map<TrackType, Double> = emptyMap()
    private var lastRevealedSegments: Map<TrackType, Double> = emptyMap()
    private var lastOddsByVehicle: Map<VehicleType, Double> = emptyMap()

    private var lastLoggedSignature: String? = null
    private var lastLoggedAtMillis: Long = 0L
    private var nonWinnerFramesSinceLog: Int = 0
    private var roundJustCompleted: Boolean = false
    private var hasLeftLoggedFinishScreen: Boolean = false
    private var lastQuickSaveSignature: String? = null
    private var lastQuickSaveAtMillis: Long = 0L

    private var currentTrack: TrackType? = null
    private var currentSlot: Int? = null
    private var currentLineup: List<VehicleType> = emptyList()

    fun getActiveLineup(): List<VehicleType> = currentLineup

    fun getPendingLineup(): List<VehicleType> = consensusBuffer.getPendingLineup()

    /**
     * Returns the best 3-car lineup in left-to-right card order for resolving a winner.
     * After a completed round, prefer any fresh pending 3-car lineup over the previous round's
     * stale confirmed lineup even if pre-race only caught 1 clean frame before betting locked.
     */
    fun getLineupForWinnerResolution(): List<VehicleType> {
        val pending = consensusBuffer.getPendingLineup()
        if (roundJustCompleted && pending.size == 3 && pending != currentLineup) {
            return pending
        }
        return currentLineup.takeIf { it.size == 3 }
            ?: pending.takeIf { it.size == 3 }
            ?: emptyList()
    }

    fun processFrame(
        frame: ParsedOcrFrame,
        history: List<RaceRound>,
        brainState: AiBrainState = AiBrainState(),
        isAutoCapture: Boolean,
        bypassDebounce: Boolean = false,
        nowMillis: Long = System.currentTimeMillis(),
        trackBarAnalysis: TrackBarAnalysisResult? = null,
        speedMatrix: SpeedMatrix = SpeedMatrix.DEFAULT
    ): SessionFrameUpdate {
        val consensus = consensusBuffer.submit(frame, bypassDebounce = bypassDebounce)
        val priorConfirmedLineup = currentLineup
        val priorNonWinnerFrames = nonWinnerFramesSinceLog

        // Reset round dedup lock when a new race lineup or track/slot gets confirmed without a winner
        if (frame.winner == null) {
            nonWinnerFramesSinceLog++
            if (roundJustCompleted && nonWinnerFramesSinceLog >= 1) {
                hasLeftLoggedFinishScreen = true
            }
            val newTrack = consensus.confirmedTrack
            val newSlot = consensus.confirmedSlot
            val newLineup = consensus.confirmedLineup

            val lineupChanged = newLineup.size == 3 &&
                currentLineup.size == 3 &&
                newLineup != currentLineup
            val trackChanged = newTrack != null && currentTrack != null && newTrack != currentTrack
            val slotChanged = newSlot != null && currentSlot != null && newSlot != currentSlot
            val sustainedGapBetweenRaces = nonWinnerFramesSinceLog >= 3 ||
                (roundJustCompleted && nonWinnerFramesSinceLog >= 2 && (nowMillis - lastLoggedAtMillis) >= 6_000L)
            if (lineupChanged || trackChanged || slotChanged || sustainedGapBetweenRaces) {
                lastLoggedSignature = null
                if (lineupChanged || trackChanged || slotChanged) {
                    lastBettingVisibleSegments = emptyMap()
                    lastRevealedSegments = emptyMap()
                    lastOddsByVehicle = emptyMap()
                    lastHiddenPrediction = null
                    lastCalibratedPrediction = null
                }
            }
        } else {
            nonWinnerFramesSinceLog = 0
        }

        if (consensus.confirmedTrack != null) currentTrack = consensus.confirmedTrack
        if (consensus.confirmedSlot != null) currentSlot = consensus.confirmedSlot
        if (consensus.confirmedLineup.size == 3) {
            if (consensus.confirmedLineup != priorConfirmedLineup) {
                roundJustCompleted = false
                hasLeftLoggedFinishScreen = false
                lastBettingVisibleSegments = emptyMap()
                lastRevealedSegments = emptyMap()
                lastOddsByVehicle = emptyMap()
                lastHiddenPrediction = null
                lastCalibratedPrediction = null
            }
            if (!roundJustCompleted) {
                currentLineup = consensus.confirmedLineup
            }
        }

        // If a race-end frame itself sees all 3 cars AND a matching winner, promote that fresh
        // lineup immediately (handles quick back-to-back races where pre-race didn't hit 2/2 frames)
        if (frame.winner != null && frame.vehicles.size == 3 && frame.winner in frame.vehicles) {
            if (currentLineup != frame.vehicles) {
                currentLineup = frame.vehicles
                lastLoggedSignature = null
                roundJustCompleted = false
                hasLeftLoggedFinishScreen = false
            }
            if (frame.trackType != null) currentTrack = frame.trackType
            if (frame.trackSlot != null && frame.trackSlot in 1..3) currentSlot = frame.trackSlot
        } else if (frame.winner != null) {
            val pendingLineup = consensusBuffer.getPendingLineup()
            val shouldPromotePending = pendingLineup.size == 3 &&
                frame.winner in pendingLineup &&
                (currentLineup.size < 3 || frame.winner !in currentLineup || (roundJustCompleted && pendingLineup != currentLineup))
            if (shouldPromotePending) {
                currentLineup = pendingLineup
                consensusBuffer.getPendingTrack()?.let { currentTrack = it }
                consensusBuffer.getPendingSlot()?.let { currentSlot = it }
                lastLoggedSignature = null
                roundJustCompleted = false
                hasLeftLoggedFinishScreen = false
            }
        }

        // Cross-validate detected winner against known 3-car lineup so stray UI text cannot override
        // an active round; once we have clearly moved past a logged finish banner, avoid letting
        // a stale completed-round lineup silently discard an explicit new-round winner.
        val validatedWinner = frame.winner?.let { candidateWinner ->
            if (currentLineup.size == 3 && candidateWinner !in currentLineup) {
                if (roundJustCompleted && hasLeftLoggedFinishScreen && priorNonWinnerFrames >= 2) {
                    currentLineup = if (frame.vehicles.size == 3 && candidateWinner in frame.vehicles) {
                        frame.vehicles
                    } else {
                        listOf(candidateWinner)
                    }
                    lastLoggedSignature = null
                    roundJustCompleted = false
                    candidateWinner
                } else {
                    null
                }
            } else {
                candidateWinner
            }
        }

        // If winner detected when lineup has 2 vehicles and winner wasn't in them yet, complete it
        if (validatedWinner != null && currentLineup.size == 2 && validatedWinner !in currentLineup) {
            currentLineup = currentLineup + validatedWinner
        }

        val track = currentTrack
        val slot = currentSlot
        val lineup = currentLineup
        val consensusLabel = buildConsensusInfo(consensus)

        // Update Step 3 track bar segments and OCR odds in memory
        if (frame.oddsByVehicle.isNotEmpty()) {
            val mergedOdds = LinkedHashMap<VehicleType, Double>(lastOddsByVehicle)
            for ((car, odd) in frame.oddsByVehicle) {
                mergedOdds[car] = odd
            }
            lastOddsByVehicle = mergedOdds
        }
        val activeOdds = lastOddsByVehicle.filterKeys { it in lineup }

        val effectiveBarAnalysis = trackBarAnalysis?.takeUnless { it.isDiscarded }
        if (effectiveBarAnalysis != null) {
            lastTrackBarAnalysis = effectiveBarAnalysis
            val (visibleSegments, unknownPct) = HiddenTrackPredictor.extractVisibleSegmentsFromAnalysis(
                analysis = effectiveBarAnalysis,
                fallbackVisibleTrack = track ?: frame.trackType
            )
            if (visibleSegments.isNotEmpty()) {
                if (unknownPct >= 8.0 && validatedWinner == null) {
                    lastBettingVisibleSegments = visibleSegments
                } else if (unknownPct < 15.0) {
                    lastRevealedSegments = visibleSegments
                }
            }
        }

        val resolvedPreSlot = (slot ?: 1).coerceIn(1, 3)
        var matchingCouncil = if (track != null && lineup.size == 3) {
            lastCouncilSnapshot?.takeIf {
                it.trackType == track &&
                    it.trackSlot == resolvedPreSlot &&
                    it.lineup.toSet() == lineup.toSet()
            }
        } else {
            null
        }

        var prediction = if (track != null && lineup.size == 3) {
            if (matchingCouncil != null && lastPrediction != null) {
                lastPrediction
            } else {
                val (freshSnap, freshPred) = evaluateLocalCouncilPair(
                    track = track,
                    slot = resolvedPreSlot,
                    lineup = lineup,
                    history = history,
                    brainState = brainState
                )
                matchingCouncil = freshSnap
                freshPred
            }
        } else {
            null
        }

        val step3Pair = if (track != null && lineup.size == 3) {
            evaluateStep3Pair(
                track = track,
                lineup = lineup,
                history = history,
                brainState = brainState,
                trackBarAnalysis = effectiveBarAnalysis ?: lastTrackBarAnalysis,
                oddsByVehicle = activeOdds,
                speedMatrix = speedMatrix
            )
        } else {
            null
        }
        val hiddenPred = step3Pair?.first
        val calibratedPred = step3Pair?.second

        if (validatedWinner == null) {
            val hasUnconfirmedCandidate = frame.trackType != null || frame.trackSlot != null || frame.vehicles.isNotEmpty()
            return when {
                prediction != null -> SessionFrameUpdate(
                    status = FrameStatus.LIVE_PREDICTION_READY,
                    statusMessage = calibratedPred?.shortStatusPill?.let {
                        "$it • ${track!!.name}-${slot ?: "?"}"
                    } ?: if (matchingCouncil != null) {
                        "${matchingCouncil.consensus.consensusBadge} • ${track!!.name}-${slot ?: "?"}"
                    } else {
                        "11-AI Ready • ${track!!.name}-${slot ?: "?"}"
                    },
                    activeTrack = track,
                    activeSlot = slot,
                    activeLineup = lineup,
                    detectedWinner = null,
                    prediction = prediction,
                    loggedRound = null,
                    updatedBrainState = null,
                    ocrConfidencePercent = consensus.confidencePercent,
                    consensusInfo = consensusLabel,
                    rawOcrDebugText = frame.rawText,
                    cleanedOcrDebugText = frame.debugSummary,
                    councilSnapshot = matchingCouncil,
                    trackBarAnalysis = effectiveBarAnalysis ?: lastTrackBarAnalysis,
                    hiddenTrackPrediction = hiddenPred,
                    calibratedPrediction = calibratedPred,
                    oddsByVehicle = activeOdds
                )
                hasUnconfirmedCandidate -> SessionFrameUpdate(
                    status = FrameStatus.PENDING_CONSENSUS,
                    statusMessage = "Verifying OCR ($consensusLabel)...",
                    activeTrack = track,
                    activeSlot = slot,
                    activeLineup = lineup,
                    detectedWinner = null,
                    prediction = null,
                    loggedRound = null,
                    updatedBrainState = null,
                    ocrConfidencePercent = consensus.confidencePercent,
                    consensusInfo = consensusLabel,
                    rawOcrDebugText = frame.rawText,
                    cleanedOcrDebugText = frame.debugSummary,
                    councilSnapshot = matchingCouncil,
                    trackBarAnalysis = effectiveBarAnalysis ?: lastTrackBarAnalysis,
                    oddsByVehicle = activeOdds
                )
                else -> SessionFrameUpdate(
                    status = FrameStatus.NO_RACE_DETECTED,
                    statusMessage = "No race screen detected",
                    activeTrack = track,
                    activeSlot = slot,
                    activeLineup = lineup,
                    detectedWinner = null,
                    prediction = prediction,
                    loggedRound = null,
                    updatedBrainState = null,
                    ocrConfidencePercent = consensus.confidencePercent,
                    consensusInfo = consensusLabel,
                    rawOcrDebugText = frame.rawText,
                    cleanedOcrDebugText = frame.debugSummary,
                    councilSnapshot = matchingCouncil,
                    trackBarAnalysis = effectiveBarAnalysis ?: lastTrackBarAnalysis
                )
            }
        }

        val resolvedTrack = track ?: consensusBuffer.getPendingTrack() ?: frame.trackType
        val resolvedSlot = (slot ?: consensusBuffer.getPendingSlot() ?: frame.trackSlot)
            ?.takeIf { it in 1..3 } ?: 1

        // Winner detected: require Track and 3-car Lineup; if Slot was obscured by the win/loss modal,
        // fall back cleanly to slot 1 so the completed round still logs instead of being dropped.
        if (resolvedTrack == null || lineup.size != 3) {
            return SessionFrameUpdate(
                status = FrameStatus.WAITING_FOR_MISSING_FIELDS,
                statusMessage = buildMissingHint(resolvedTrack, slot ?: frame.trackSlot, lineup, validatedWinner),
                activeTrack = resolvedTrack,
                activeSlot = slot ?: frame.trackSlot,
                activeLineup = lineup,
                detectedWinner = validatedWinner,
                prediction = prediction,
                loggedRound = null,
                updatedBrainState = null,
                ocrConfidencePercent = consensus.confidencePercent,
                consensusInfo = consensusLabel,
                rawOcrDebugText = frame.rawText,
                cleanedOcrDebugText = frame.debugSummary,
                councilSnapshot = lastCouncilSnapshot,
                trackBarAnalysis = effectiveBarAnalysis ?: lastTrackBarAnalysis,
                oddsByVehicle = activeOdds
            )
        }

        if (matchingCouncil == null || prediction == null) {
            val (freshSnap, freshPred) = evaluateLocalCouncilPair(
                track = resolvedTrack,
                slot = resolvedSlot,
                lineup = lineup,
                history = history,
                brainState = brainState
            )
            matchingCouncil = freshSnap
            prediction = freshPred
        }

        val finalStep3Pair = step3Pair ?: evaluateStep3Pair(
            track = resolvedTrack,
            lineup = lineup,
            history = history,
            brainState = brainState,
            trackBarAnalysis = effectiveBarAnalysis ?: lastTrackBarAnalysis,
            oddsByVehicle = activeOdds,
            speedMatrix = speedMatrix
        )

        return commitRoundAndLearn(
            track = resolvedTrack,
            slot = resolvedSlot,
            lineup = lineup,
            winner = validatedWinner,
            prediction = prediction,
            councilSnapshot = matchingCouncil,
            history = history,
            brainState = brainState,
            isAutoCapture = isAutoCapture,
            isManualQuickSave = false,
            consensusPercent = consensus.confidencePercent,
            consensusInfo = consensusLabel,
            rawText = frame.rawText,
            cleanedText = frame.debugSummary,
            nowMillis = nowMillis,
            trackBarAnalysis = effectiveBarAnalysis ?: lastTrackBarAnalysis,
            hiddenPrediction = finalStep3Pair.first,
            calibratedPrediction = finalStep3Pair.second,
            oddsByVehicle = activeOdds,
            speedMatrix = speedMatrix
        )
    }

    fun applyManualOverride(
        track: TrackType? = null,
        slot: Int? = null,
        lineup: List<VehicleType>? = null,
        history: List<RaceRound>,
        brainState: AiBrainState,
        speedMatrix: SpeedMatrix = SpeedMatrix.DEFAULT
    ): SessionFrameUpdate {
        consensusBuffer.applyManualOverride(track, slot, lineup)
        if (track != null) currentTrack = track
        if (slot != null && slot in 1..3) currentSlot = slot
        if (lineup != null && lineup.size == 3) {
            currentLineup = lineup
            roundJustCompleted = false
            hasLeftLoggedFinishScreen = false
        }

        lastLoggedSignature = null
        lastCouncilSnapshot = null
        lastHiddenPrediction = null
        lastCalibratedPrediction = null

        val activeT = currentTrack
        val activeS = currentSlot
        val activeL = currentLineup

        val pair = if (activeT != null && activeL.size == 3) {
            evaluateLocalCouncilPair(
                track = activeT,
                slot = activeS ?: 1,
                lineup = activeL,
                history = history,
                brainState = brainState
            )
        } else {
            null
        }
        val snapshot = pair?.first
        val prediction = pair?.second

        val step3Pair = if (activeT != null && activeL.size == 3) {
            evaluateStep3Pair(
                track = activeT,
                lineup = activeL,
                history = history,
                brainState = brainState,
                trackBarAnalysis = lastTrackBarAnalysis,
                oddsByVehicle = lastOddsByVehicle.filterKeys { it in activeL },
                speedMatrix = speedMatrix
            )
        } else {
            null
        }

        return SessionFrameUpdate(
            status = if (prediction != null) FrameStatus.LIVE_PREDICTION_READY else FrameStatus.WAITING_FOR_MISSING_FIELDS,
            statusMessage = if (step3Pair != null && activeT != null) {
                "${step3Pair.second.shortStatusPill} • ${activeT.name}-${activeS ?: "?"}"
            } else if (prediction != null) {
                "Manual Override • ${activeT!!.name}-${activeS ?: "?"}"
            } else {
                buildMissingHint(activeT, activeS, activeL, null)
            },
            activeTrack = activeT,
            activeSlot = activeS,
            activeLineup = activeL,
            detectedWinner = null,
            prediction = prediction,
            loggedRound = null,
            updatedBrainState = null,
            ocrConfidencePercent = 100,
            consensusInfo = snapshot?.consensus?.consensusBadge ?: "MANUAL",
            rawOcrDebugText = "",
            cleanedOcrDebugText = "Manual: ${activeT?.name ?: "--"}-${activeS ?: "?"} | ${activeL.joinToString(",") { it.name }}",
            councilSnapshot = snapshot,
            trackBarAnalysis = lastTrackBarAnalysis,
            hiddenTrackPrediction = step3Pair?.first,
            calibratedPrediction = step3Pair?.second,
            oddsByVehicle = lastOddsByVehicle.filterKeys { it in activeL }
        )
    }

    /**
     * Runs all 11 on-device Council models + Stacking Judge synchronously for a scenario (used by
     * in-app Council tab or live dashboard sync) and updates the active session's cached snapshot.
     */
    fun evaluateAndSetSnapshot(
        trackType: TrackType,
        trackSlot: Int,
        lineup: List<VehicleType>,
        history: List<RaceRound>,
        brainState: AiBrainState
    ): CouncilAnalysisSnapshot {
        val safeSlot = trackSlot.coerceIn(1, 3)
        val snapshot = CouncilConsensusEngine.evaluateCouncil(
            trackType = trackType,
            trackSlot = safeSlot,
            vehicles = lineup,
            history = history,
            brainState = brainState,
            aiScoringEngine = aiEngine
        )
        if (!roundJustCompleted) {
            lastCouncilSnapshot = snapshot
            lastPrediction = toConsensusAiPrediction(snapshot)
        }
        return snapshot
    }

    private fun evaluateStep3Pair(
        track: TrackType,
        lineup: List<VehicleType>,
        history: List<RaceRound>,
        brainState: AiBrainState,
        trackBarAnalysis: TrackBarAnalysisResult?,
        oddsByVehicle: Map<VehicleType, Double>,
        speedMatrix: SpeedMatrix
    ): Pair<HiddenTrackPredictionResult, CalibratedPredictionResult> {
        val persistedTable = HiddenTrackTransitionTable.fromJson(
            brainState.step3Calibration.transitionStateJson
        )
        val hiddenPred = HiddenTrackPredictor.predictFromBarAnalysis(
            analysis = trackBarAnalysis,
            fallbackVisibleTrack = track,
            history = history,
            persistedTable = persistedTable
        )
        val (visibleSegments, _) = HiddenTrackPredictor.extractVisibleSegmentsFromAnalysis(
            analysis = trackBarAnalysis,
            fallbackVisibleTrack = track
        )
        val calibratedPred = selfTrainer.evaluateLiveRace(
            candidates = lineup,
            scenarios = hiddenPred.scenarios,
            visibleTrackHint = track,
            visibleSegments = visibleSegments,
            oddsByVehicle = oddsByVehicle,
            history = history,
            speedMatrix = speedMatrix,
            calibration = brainState.step3Calibration,
            hiddenPrediction = hiddenPred
        )
        if (!roundJustCompleted) {
            lastHiddenPrediction = hiddenPred
            lastCalibratedPrediction = calibratedPred
        }
        return hiddenPred to calibratedPred
    }

    private fun evaluateLocalCouncilPair(
        track: TrackType,
        slot: Int,
        lineup: List<VehicleType>,
        history: List<RaceRound>,
        brainState: AiBrainState
    ): Pair<CouncilAnalysisSnapshot, AiPredictionResult> {
        val snapshot = CouncilConsensusEngine.evaluateCouncil(
            trackType = track,
            trackSlot = slot.coerceIn(1, 3),
            vehicles = lineup,
            history = history,
            brainState = brainState,
            aiScoringEngine = aiEngine
        )
        val prediction = toConsensusAiPrediction(snapshot)
        lastCouncilSnapshot = snapshot
        lastPrediction = prediction
        return snapshot to prediction
    }

    private fun toConsensusAiPrediction(snapshot: CouncilAnalysisSnapshot): AiPredictionResult {
        val localBaseline = snapshot.adaptBaseline
        val consensus = snapshot.consensus
        val mergedVehicles = localBaseline.predictions.map { basePred ->
            val blendedPct = consensus.blendedProbabilities[basePred.vehicle]
                ?: basePred.winProbabilityPercent
            basePred.copy(winProbabilityPercent = blendedPct)
        }.sortedByDescending { it.winProbabilityPercent }

        val topAdjusted = if (mergedVehicles.firstOrNull()?.vehicle != consensus.finalPick) {
            val winnerItem = mergedVehicles.firstOrNull { it.vehicle == consensus.finalPick }
            val topItem = mergedVehicles.firstOrNull()
            if (winnerItem != null && topItem != null &&
                kotlin.math.abs(winnerItem.winProbabilityPercent - topItem.winProbabilityPercent) < 0.05
            ) {
                listOf(winnerItem) + mergedVehicles.filter { it.vehicle != winnerItem.vehicle }
            } else {
                mergedVehicles
            }
        } else {
            mergedVehicles
        }

        return localBaseline.copy(
            predictions = topAdjusted,
            confidenceLabel = consensus.confidenceTier,
            providerName = "11-AI (${consensus.agreementShortLabel})",
            providerModel = "${snapshot.totalElapsedMs}ms",
            visionReason = consensus.summaryLine,
            agreementBadge = consensus.consensusBadge
        )
    }

    fun logManualWinner(
        winner: VehicleType,
        history: List<RaceRound>,
        brainState: AiBrainState,
        nowMillis: Long = System.currentTimeMillis(),
        speedMatrix: SpeedMatrix = SpeedMatrix.DEFAULT
    ): SessionFrameUpdate? {
        val track = currentTrack ?: return null
        val slot = currentSlot ?: 1
        val lineup = currentLineup
        if (lineup.size != 3 || winner !in lineup) return null

        val cachedSnapshot = lastCouncilSnapshot?.takeIf {
            it.trackType == track && it.trackSlot == slot &&
                it.lineup.toSet() == lineup.toSet()
        }
        val (snapshot, prediction) = if (cachedSnapshot != null) {
            cachedSnapshot to toConsensusAiPrediction(cachedSnapshot)
        } else {
            evaluateLocalCouncilPair(track, slot, lineup, history, brainState)
        }
        val activeOdds = lastOddsByVehicle.filterKeys { it in lineup }
        val step3Pair = evaluateStep3Pair(
            track = track,
            lineup = lineup,
            history = history,
            brainState = brainState,
            trackBarAnalysis = lastTrackBarAnalysis,
            oddsByVehicle = activeOdds,
            speedMatrix = speedMatrix
        )

        return commitRoundAndLearn(
            track = track,
            slot = slot,
            lineup = lineup,
            winner = winner,
            prediction = prediction,
            councilSnapshot = snapshot,
            history = history,
            brainState = brainState,
            isAutoCapture = false,
            isManualQuickSave = true,
            consensusPercent = 100,
            consensusInfo = "QUICK-LOG",
            rawText = "",
            cleanedText = "Quick-Log ${track.name}-$slot Win=${winner.name}",
            nowMillis = nowMillis,
            trackBarAnalysis = lastTrackBarAnalysis,
            hiddenPrediction = step3Pair.first,
            calibratedPrediction = step3Pair.second,
            oddsByVehicle = activeOdds,
            speedMatrix = speedMatrix
        )
    }

    private fun commitRoundAndLearn(
        track: TrackType,
        slot: Int,
        lineup: List<VehicleType>,
        winner: VehicleType,
        prediction: AiPredictionResult?,
        councilSnapshot: CouncilAnalysisSnapshot? = null,
        history: List<RaceRound> = emptyList(),
        brainState: AiBrainState,
        isAutoCapture: Boolean,
        isManualQuickSave: Boolean,
        consensusPercent: Int,
        consensusInfo: String,
        rawText: String,
        cleanedText: String,
        nowMillis: Long,
        trackBarAnalysis: TrackBarAnalysisResult? = null,
        hiddenPrediction: HiddenTrackPredictionResult? = null,
        calibratedPrediction: CalibratedPredictionResult? = null,
        oddsByVehicle: Map<VehicleType, Double> = emptyMap(),
        speedMatrix: SpeedMatrix = SpeedMatrix.DEFAULT
    ): SessionFrameUpdate {
        val signature = "${track.name}-$slot-${lineup.joinToString(",") { it.name }}-${winner.name}"
        val matchingCouncil = (councilSnapshot ?: lastCouncilSnapshot)?.takeIf {
            it.trackType == track &&
                it.trackSlot == slot &&
                it.lineup.toSet() == lineup.toSet()
        } ?: CouncilConsensusEngine.evaluateCouncil(
            trackType = track,
            trackSlot = slot,
            vehicles = lineup,
            history = history,
            brainState = brainState,
            aiScoringEngine = aiEngine
        )
        val effectivePrediction = prediction?.takeIf {
            it.trackType == track && it.trackSlot == slot &&
                it.predictions.map { p -> p.vehicle }.toSet() == lineup.toSet()
        } ?: toConsensusAiPrediction(matchingCouncil)

        val effectiveOdds = oddsByVehicle.ifEmpty { lastOddsByVehicle.filterKeys { it in lineup } }
        val activeHiddenPred = hiddenPrediction ?: lastHiddenPrediction
        val effectiveCalibrated = (calibratedPrediction ?: lastCalibratedPrediction)?.takeIf {
            it.candidates.toSet() == lineup.toSet()
        } ?: evaluateStep3Pair(
            track = track,
            lineup = lineup,
            history = history,
            brainState = brainState,
            trackBarAnalysis = trackBarAnalysis ?: lastTrackBarAnalysis,
            oddsByVehicle = effectiveOdds,
            speedMatrix = speedMatrix
        ).second

        val isDuplicateOcr = if (isManualQuickSave) {
            signature == lastQuickSaveSignature && (nowMillis - lastQuickSaveAtMillis) < QUICK_SAVE_DEBOUNCE_MS
        } else {
            val withinManualScanCooldown = (nowMillis - lastLoggedAtMillis) < MANUAL_OCR_DEDUP_COOLDOWN_MS
            signature == lastLoggedSignature && (isAutoCapture || withinManualScanCooldown)
        }

        if (isDuplicateOcr) {
            return SessionFrameUpdate(
                status = FrameStatus.ALREADY_LOGGED_DUPLICATE,
                statusMessage = "Winner ${winner.name} already logged",
                activeTrack = track,
                activeSlot = slot,
                activeLineup = lineup,
                detectedWinner = winner,
                prediction = effectivePrediction,
                loggedRound = null,
                updatedBrainState = null,
                ocrConfidencePercent = consensusPercent,
                consensusInfo = consensusInfo,
                rawOcrDebugText = rawText,
                cleanedOcrDebugText = cleanedText,
                councilSnapshot = matchingCouncil,
                trackBarAnalysis = trackBarAnalysis,
                hiddenTrackPrediction = activeHiddenPred,
                calibratedPrediction = effectiveCalibrated,
                oddsByVehicle = effectiveOdds
            )
        }

        val updatedCouncilBrain = CouncilConsensusEngine.updateCouncilAndModelBrain(
            currentBrain = brainState,
            snapshot = matchingCouncil,
            actualWinner = winner,
            aiScoringEngine = aiEngine
        )

        // Resolve ground-truth track segment percentages from finished bar capture or prior revealed frame
        val revealedSegments: Map<TrackType, Double> = run {
            val bar = trackBarAnalysis?.takeUnless { it.isDiscarded }
            if (bar != null) {
                val (segs, unknownPct) = HiddenTrackPredictor.extractVisibleSegmentsFromAnalysis(bar, track)
                if (segs.isNotEmpty() && unknownPct < 15.0) {
                    val sum = segs.values.sum().coerceAtLeast(1.0)
                    return@run segs.mapValues { (_, pct) -> (pct / sum) * 100.0 }
                }
            }
            if (lastRevealedSegments.isNotEmpty()) {
                val sum = lastRevealedSegments.values.sum().coerceAtLeast(1.0)
                lastRevealedSegments.mapValues { (_, pct) -> (pct / sum) * 100.0 }
            } else {
                mapOf(track to 100.0)
            }
        }

        val previousRoundTracks = history.maxByOrNull { it.timestampMillis }?.let { prev ->
            if (prev.segmentPercentages.isNotEmpty()) {
                prev.segmentPercentages.entries.sortedByDescending { it.value }.map { it.key }
            } else {
                listOf(prev.trackType)
            }
        } ?: emptyList()

        val trainerOutcome = selfTrainer.trainOnCompletedRound(
            calibration = updatedCouncilBrain.step3Calibration,
            actualWinner = winner,
            actualSegments = revealedSegments,
            visibleHintSegments = lastBettingVisibleSegments,
            previousRoundTracks = previousRoundTracks,
            prediction = effectiveCalibrated
        )
        val updatedBrain = updatedCouncilBrain.copy(
            step3Calibration = trainerOutcome.updatedCalibration
        )

        val formattedTime = formatTimestamp(nowMillis)
        val topPick = effectivePrediction.topPick
        val predictionDetails = effectivePrediction.predictions.joinToString(" | ") { pred ->
            String.format(
                Locale.US,
                "%s %.1f%% [%s]",
                pred.vehicle.name,
                pred.winProbabilityPercent,
                pred.reasonTag
            )
        }

        val hitMissStatus = when {
            topPick == null -> "N/A"
            topPick.vehicle == winner -> "HIT"
            else -> "MISS"
        }

        val memberOutcomes = buildMemberOutcomesForRound(
            matchingCouncil = matchingCouncil,
            prediction = effectivePrediction,
            winner = winner
        )
        val councilAgreement = matchingCouncil.consensus.consensusBadge
        val councilSummary = matchingCouncil.consensus.summaryLine

        val newRound = RaceRound(
            timestampMillis = nowMillis,
            formattedTimestamp = formattedTime,
            trackType = track,
            trackSlot = slot,
            vehicle1 = lineup[0],
            vehicle2 = lineup[1],
            vehicle3 = lineup[2],
            winner = winner,
            predictedWinner = topPick?.vehicle,
            predictedWinPercent = topPick?.winProbabilityPercent,
            predictionDetails = predictionDetails,
            hitMissStatus = hitMissStatus,
            councilAgreement = councilAgreement,
            councilSummary = councilSummary,
            memberOutcomes = memberOutcomes,
            segmentPercentages = revealedSegments,
            predictedHiddenTracks = effectiveCalibrated.predictedHiddenTracks,
            hiddenTrackHit = trainerOutcome.hiddenTrackHit,
            speedSignal = trainerOutcome.speedSignal.name,
            effectiveSpeedDetails = trainerOutcome.effectiveSpeedDetails,
            oddsMap = effectiveOdds
        )

        lastLoggedSignature = signature
        lastLoggedAtMillis = nowMillis
        nonWinnerFramesSinceLog = 0
        roundJustCompleted = true
        hasLeftLoggedFinishScreen = false
        lastCouncilSnapshot = null
        if (isManualQuickSave) {
            lastQuickSaveSignature = signature
            lastQuickSaveAtMillis = nowMillis
        }

        return SessionFrameUpdate(
            status = FrameStatus.ROUND_LOGGED,
            statusMessage = "Logged ${track.name}-$slot • WIN: ${winner.name} ($hitMissStatus)",
            activeTrack = track,
            activeSlot = slot,
            activeLineup = lineup,
            detectedWinner = winner,
            prediction = effectivePrediction,
            loggedRound = newRound,
            updatedBrainState = updatedBrain,
            ocrConfidencePercent = consensusPercent,
            consensusInfo = consensusInfo,
            rawOcrDebugText = rawText,
            cleanedOcrDebugText = cleanedText,
            councilSnapshot = matchingCouncil,
            trackBarAnalysis = trackBarAnalysis,
            hiddenTrackPrediction = activeHiddenPred,
            calibratedPrediction = effectiveCalibrated,
            oddsByVehicle = effectiveOdds
        )
    }

    private fun buildMemberOutcomesForRound(
        matchingCouncil: CouncilAnalysisSnapshot?,
        prediction: AiPredictionResult?,
        winner: VehicleType
    ): List<com.chamet.autologger.domain.model.CouncilMemberRoundOutcome> {
        if (matchingCouncil != null) {
            val outcomes = CouncilConsensusEngine.buildMemberOutcomes(matchingCouncil, winner)
            if (outcomes.isNotEmpty()) return outcomes
        }

        val fallbackPick = prediction?.topPick ?: return emptyList()
        return listOf(
            com.chamet.autologger.domain.model.CouncilMemberRoundOutcome(
                providerId = com.chamet.autologger.ai.council.LocalAiModelId.ADAPT_BOT.id,
                providerLabel = com.chamet.autologger.ai.council.LocalAiModelId.ADAPT_BOT.displayName,
                modelId = com.chamet.autologger.ai.council.LocalAiModelId.ADAPT_BOT.shortCode,
                pickedVehicle = fallbackPick.vehicle,
                pickedPercent = fallbackPick.winProbabilityPercent,
                statusLabel = "ACTIVE",
                hitMissStatus = if (fallbackPick.vehicle == winner) "HIT" else "MISS"
            )
        )
    }

    fun reset() {
        consensusBuffer.reset()
        currentTrack = null
        currentSlot = null
        currentLineup = emptyList()
        lastPrediction = null
        lastCouncilSnapshot = null
        lastHiddenPrediction = null
        lastCalibratedPrediction = null
        lastTrackBarAnalysis = null
        lastBettingVisibleSegments = emptyMap()
        lastRevealedSegments = emptyMap()
        lastOddsByVehicle = emptyMap()
        lastLoggedSignature = null
        lastLoggedAtMillis = 0L
        nonWinnerFramesSinceLog = 0
        roundJustCompleted = false
        hasLeftLoggedFinishScreen = false
        lastQuickSaveSignature = null
        lastQuickSaveAtMillis = 0L
    }

    private fun buildConsensusInfo(c: ConsensusSnapshot): String {
        val t = c.trackVotes.coerceAtMost(c.requiredVotes)
        val s = c.slotVotes.coerceAtMost(c.requiredVotes)
        val l = c.lineupVotes.coerceAtMost(c.requiredVotes)
        return "T:$t/${c.requiredVotes} S:$s/${c.requiredVotes} C:$l/${c.requiredVotes}"
    }

    private fun buildMissingHint(
        track: TrackType?,
        slot: Int?,
        lineup: List<VehicleType>,
        winner: VehicleType?
    ): String {
        val missing = mutableListOf<String>()
        if (track == null) missing.add("Track")
        if (slot == null) missing.add("Slot")
        if (lineup.size < 3) missing.add("Cars(${lineup.size}/3)")
        val prefix = if (winner != null) "Win:${winner.name} • " else ""
        return "${prefix}Need: ${missing.joinToString(", ")}"
    }

    companion object {
        private const val MANUAL_OCR_DEDUP_COOLDOWN_MS = 45_000L
        private const val QUICK_SAVE_DEBOUNCE_MS = 2_000L

        fun formatTimestamp(millis: Long): String {
            val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            return formatter.format(Date(millis))
        }
    }
}
