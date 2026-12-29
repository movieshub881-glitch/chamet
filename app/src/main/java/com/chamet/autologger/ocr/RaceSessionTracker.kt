package com.chamet.autologger.ocr

import com.chamet.autologger.ai.AiPredictionResult
import com.chamet.autologger.ai.AiScoringEngine
import com.chamet.autologger.ai.cloud.AiProvider
import com.chamet.autologger.ai.council.CouncilAnalysisSnapshot
import com.chamet.autologger.ai.council.CouncilMemberStatus
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.CouncilMemberRoundOutcome
import com.chamet.autologger.domain.model.RaceRound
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
    val councilSnapshot: CouncilAnalysisSnapshot? = null
)

class RaceSessionTracker(
    private val aiEngine: AiScoringEngine = AiScoringEngine(),
    private val consensusBuffer: OcrConsensusBuffer = OcrConsensusBuffer(requiredConsecutiveFrames = 2)
) {
    private var lastPrediction: AiPredictionResult? = null
    private var lastCouncilSnapshot: CouncilAnalysisSnapshot? = null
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
        nowMillis: Long = System.currentTimeMillis()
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

        val resolvedPreSlot = (slot ?: 1).coerceIn(1, 3)
        val matchingCouncil = if (track != null && lineup.size == 3) {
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
                lastCouncilSnapshot = null
                aiEngine.predict(
                    trackType = track,
                    trackSlot = resolvedPreSlot,
                    candidates = lineup,
                    history = history,
                    brainState = brainState
                ).also { lastPrediction = it }
            }
        } else {
            null
        }

        if (validatedWinner == null) {
            val hasUnconfirmedCandidate = frame.trackType != null || frame.trackSlot != null || frame.vehicles.isNotEmpty()
            return when {
                prediction != null -> SessionFrameUpdate(
                    status = FrameStatus.LIVE_PREDICTION_READY,
                    statusMessage = if (matchingCouncil != null) {
                        "${matchingCouncil.consensus.agreementShortLabel} • ${track!!.name}-${slot ?: "?"}"
                    } else {
                        "AI Ready • ${track!!.name}-${slot ?: "?"}"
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
                    councilSnapshot = matchingCouncil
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
                    councilSnapshot = matchingCouncil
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
                    councilSnapshot = matchingCouncil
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
                councilSnapshot = lastCouncilSnapshot
            )
        }

        if (prediction == null) {
            prediction = aiEngine.predict(
                trackType = resolvedTrack,
                trackSlot = resolvedSlot,
                candidates = lineup,
                history = history,
                brainState = brainState
            ).also { lastPrediction = it }
        }

        return commitRoundAndLearn(
            track = resolvedTrack,
            slot = resolvedSlot,
            lineup = lineup,
            winner = validatedWinner,
            prediction = prediction,
            brainState = brainState,
            isAutoCapture = isAutoCapture,
            isManualQuickSave = false,
            consensusPercent = consensus.confidencePercent,
            consensusInfo = consensusLabel,
            rawText = frame.rawText,
            cleanedText = frame.debugSummary,
            nowMillis = nowMillis
        )
    }

    fun applyManualOverride(
        track: TrackType? = null,
        slot: Int? = null,
        lineup: List<VehicleType>? = null,
        history: List<RaceRound>,
        brainState: AiBrainState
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

        val activeT = currentTrack
        val activeS = currentSlot
        val activeL = currentLineup

        val prediction = if (activeT != null && activeL.size == 3) {
            aiEngine.predict(
                trackType = activeT,
                trackSlot = activeS ?: 1,
                candidates = activeL,
                history = history,
                brainState = brainState
            ).also { lastPrediction = it }
        } else {
            null
        }

        return SessionFrameUpdate(
            status = if (prediction != null) FrameStatus.LIVE_PREDICTION_READY else FrameStatus.WAITING_FOR_MISSING_FIELDS,
            statusMessage = if (prediction != null) {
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
            consensusInfo = "MANUAL",
            rawOcrDebugText = "",
            cleanedOcrDebugText = "Manual: ${activeT?.name ?: "--"}-${activeS ?: "?"} | ${activeL.joinToString(",") { it.name }}",
            councilSnapshot = null
        )
    }

    /**
     * Merges a Cloud Vision AI JSON prediction into the active session before race end.
     * Preserves local 6-factor metadata per candidate so AI brain online weight updates keep
     * working when the race winner is subsequently logged.
     */
    fun applyCloudVisionPrediction(
        cloudPrediction: com.chamet.autologger.ai.cloud.ParsedVisionPrediction,
        providerBadgeName: String,
        history: List<RaceRound>,
        brainState: AiBrainState,
        providerModel: String = "",
        statusNote: String? = null
    ): SessionFrameUpdate? {
        if (roundJustCompleted) return null

        val targetTrack = currentTrack ?: cloudPrediction.detectedTrack ?: return null
        val targetSlot = (currentSlot ?: cloudPrediction.detectedSlot)?.takeIf { it in 1..3 } ?: 1
        val targetLineup = when {
            currentLineup.size == 3 -> currentLineup
            cloudPrediction.detectedCars.size == 3 -> cloudPrediction.detectedCars
            else -> return null
        }

        // Adopt any OCR-missing track/slot/lineup discovered visually by Vision AI
        if (currentTrack == null || currentSlot == null || currentLineup.size < 3) {
            consensusBuffer.applyManualOverride(
                track = targetTrack.takeIf { currentTrack == null },
                slot = targetSlot.takeIf { currentSlot == null },
                lineup = targetLineup.takeIf { currentLineup.size < 3 }
            )
            currentTrack = targetTrack
            currentSlot = targetSlot
            currentLineup = targetLineup
        }

        val localBaseline = aiEngine.predict(
            trackType = targetTrack,
            trackSlot = targetSlot,
            candidates = targetLineup,
            history = history,
            brainState = brainState
        )

        val mergedVehicles = localBaseline.predictions.map { basePred ->
            val cloudPct = cloudPrediction.probabilities[basePred.vehicle]
                ?: basePred.winProbabilityPercent
            basePred.copy(
                winProbabilityPercent = cloudPct,
                reasonTag = if (basePred.vehicle == cloudPrediction.predictedWinner &&
                    cloudPrediction.reason.isNotBlank()
                ) {
                    cloudPrediction.reason
                } else {
                    basePred.reasonTag
                }
            )
        }.sortedByDescending { it.winProbabilityPercent }

        // Align explicit winner preference on identical ties
        val topAdjusted = if (mergedVehicles.firstOrNull()?.vehicle != cloudPrediction.predictedWinner) {
            val winnerItem = mergedVehicles.firstOrNull { it.vehicle == cloudPrediction.predictedWinner }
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

        val mergedResult = localBaseline.copy(
            predictions = topAdjusted,
            confidenceLabel = cloudPrediction.confidence,
            providerName = providerBadgeName,
            providerModel = providerModel,
            visionReason = cloudPrediction.reason
        ).also { lastPrediction = it }

        val headlineStatus = if (!statusNote.isNullOrBlank()) {
            statusNote
        } else {
            "$providerBadgeName • ${targetTrack.name}-$targetSlot"
        }

        return SessionFrameUpdate(
            status = FrameStatus.LIVE_PREDICTION_READY,
            statusMessage = headlineStatus,
            activeTrack = targetTrack,
            activeSlot = targetSlot,
            activeLineup = targetLineup,
            detectedWinner = null,
            prediction = mergedResult,
            loggedRound = null,
            updatedBrainState = null,
            ocrConfidencePercent = 100,
            consensusInfo = providerBadgeName,
            rawOcrDebugText = "",
            cleanedOcrDebugText = "$providerBadgeName ($providerModel): ${targetTrack.name}-$targetSlot | ${
                topAdjusted.joinToString(", ") {
                    "${it.vehicle.name}=${String.format(Locale.US, "%.0f%%", it.winProbabilityPercent)}"
                }
            }"
        )
    }

    /**
     * Merges a live (progressive or settled) Multi-AI Council snapshot into the active session.
     * Preserves all 6 Local Adaptive AI factor scores on each candidate so AI brain online weight
     * nudging remains intact when the winner is logged.
     */
    fun applyCouncilSnapshot(
        snapshot: CouncilAnalysisSnapshot,
        statusNote: String? = null
    ): SessionFrameUpdate? {
        if (roundJustCompleted) return null

        val targetTrack = currentTrack ?: snapshot.trackType
        val targetSlot = (currentSlot ?: snapshot.trackSlot).coerceIn(1, 3)
        val targetLineup = when {
            currentLineup.size == 3 -> currentLineup
            snapshot.lineup.size == 3 -> snapshot.lineup
            else -> return null
        }

        if (currentTrack == null || currentSlot == null || currentLineup.size < 3) {
            consensusBuffer.applyManualOverride(
                track = targetTrack.takeIf { currentTrack == null },
                slot = targetSlot.takeIf { currentSlot == null },
                lineup = targetLineup.takeIf { currentLineup.size < 3 }
            )
            currentTrack = targetTrack
            currentSlot = targetSlot
            currentLineup = targetLineup
        }

        val localBaseline = snapshot.localBaseline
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

        val providerTitle = if (consensus.activeResponderCount > 1) {
            "Council (${consensus.activeResponderCount}/4)"
        } else {
            snapshot.members.firstOrNull { it.status == CouncilMemberStatus.ACTIVE }?.provider?.badgeName
                ?: AiProvider.LOCAL_AI.badgeName
        }

        val mergedResult = localBaseline.copy(
            predictions = topAdjusted,
            confidenceLabel = consensus.confidenceTier,
            providerName = providerTitle,
            providerModel = "",
            visionReason = consensus.summaryLine,
            agreementBadge = consensus.consensusBadge
        ).also { lastPrediction = it }

        lastCouncilSnapshot = snapshot

        val headlineStatus = when {
            !statusNote.isNullOrBlank() -> statusNote
            snapshot.isSettled -> "Council (${consensus.agreementShortLabel}) • ${targetTrack.name}-$targetSlot"
            else -> "Council Thinking • ${targetTrack.name}-$targetSlot"
        }

        return SessionFrameUpdate(
            status = FrameStatus.LIVE_PREDICTION_READY,
            statusMessage = headlineStatus,
            activeTrack = targetTrack,
            activeSlot = targetSlot,
            activeLineup = targetLineup,
            detectedWinner = null,
            prediction = mergedResult,
            loggedRound = null,
            updatedBrainState = null,
            ocrConfidencePercent = 100,
            consensusInfo = consensus.consensusBadge,
            rawOcrDebugText = "",
            cleanedOcrDebugText = "${consensus.consensusBadge}: ${targetTrack.name}-$targetSlot | ${
                topAdjusted.joinToString(", ") {
                    "${it.vehicle.name}=${String.format(Locale.US, "%.0f%%", it.winProbabilityPercent)}"
                }
            }",
            councilSnapshot = snapshot
        )
    }

    fun logManualWinner(
        winner: VehicleType,
        history: List<RaceRound>,
        brainState: AiBrainState,
        nowMillis: Long = System.currentTimeMillis()
    ): SessionFrameUpdate? {
        val track = currentTrack ?: return null
        val slot = currentSlot ?: 1
        val lineup = currentLineup
        if (lineup.size != 3 || winner !in lineup) return null

        val prediction = lastPrediction?.takeIf {
            it.trackType == track && it.trackSlot == slot &&
                it.predictions.map { p -> p.vehicle }.toSet() == lineup.toSet()
        } ?: aiEngine.predict(track, slot, lineup, history, brainState)

        return commitRoundAndLearn(
            track = track,
            slot = slot,
            lineup = lineup,
            winner = winner,
            prediction = prediction,
            brainState = brainState,
            isAutoCapture = false,
            isManualQuickSave = true,
            consensusPercent = 100,
            consensusInfo = "QUICK-LOG",
            rawText = "",
            cleanedText = "Quick-Log ${track.name}-$slot Win=${winner.name}",
            nowMillis = nowMillis
        )
    }

    private fun commitRoundAndLearn(
        track: TrackType,
        slot: Int,
        lineup: List<VehicleType>,
        winner: VehicleType,
        prediction: AiPredictionResult?,
        brainState: AiBrainState,
        isAutoCapture: Boolean,
        isManualQuickSave: Boolean,
        consensusPercent: Int,
        consensusInfo: String,
        rawText: String,
        cleanedText: String,
        nowMillis: Long
    ): SessionFrameUpdate {
        val signature = "${track.name}-$slot-${lineup.joinToString(",") { it.name }}-${winner.name}"
        val matchingCouncil = lastCouncilSnapshot?.takeIf {
            it.trackType == track &&
                it.trackSlot == slot &&
                it.lineup.toSet() == lineup.toSet()
        }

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
                prediction = prediction,
                loggedRound = null,
                updatedBrainState = null,
                ocrConfidencePercent = consensusPercent,
                consensusInfo = consensusInfo,
                rawOcrDebugText = rawText,
                cleanedOcrDebugText = cleanedText,
                councilSnapshot = matchingCouncil
            )
        }

        val updatedBrain = if (prediction != null) {
            aiEngine.updateAIBrain(
                currentBrain = brainState,
                prediction = prediction,
                actualWinner = winner
            )
        } else {
            null
        }

        val formattedTime = formatTimestamp(nowMillis)
        val topPick = prediction?.topPick
        val predictionDetails = prediction?.predictions?.joinToString(" | ") { pred ->
            String.format(
                Locale.US,
                "%s %.1f%% [%s]",
                pred.vehicle.name,
                pred.winProbabilityPercent,
                pred.reasonTag
            )
        }.orEmpty()

        val hitMissStatus = when {
            topPick == null -> "N/A"
            topPick.vehicle == winner -> "HIT"
            else -> "MISS"
        }

        val memberOutcomes = buildMemberOutcomesForRound(
            matchingCouncil = matchingCouncil,
            prediction = prediction,
            winner = winner
        )
        val councilAgreement = matchingCouncil?.consensus?.consensusBadge
            ?: prediction?.agreementBadge?.takeIf { it.isNotBlank() }
            ?: if (topPick != null) "1/1 Local • ${prediction.confidenceLabel}" else ""
        val councilSummary = matchingCouncil?.consensus?.summaryLine
            ?: prediction?.visionReason.orEmpty()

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
            memberOutcomes = memberOutcomes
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
            prediction = prediction,
            loggedRound = newRound,
            updatedBrainState = updatedBrain,
            ocrConfidencePercent = consensusPercent,
            consensusInfo = consensusInfo,
            rawOcrDebugText = rawText,
            cleanedOcrDebugText = cleanedText,
            councilSnapshot = matchingCouncil
        )
    }

    private fun buildMemberOutcomesForRound(
        matchingCouncil: CouncilAnalysisSnapshot?,
        prediction: AiPredictionResult?,
        winner: VehicleType
    ): List<CouncilMemberRoundOutcome> {
        if (matchingCouncil != null) {
            val outcomes = mutableListOf<CouncilMemberRoundOutcome>()
            for (member in matchingCouncil.members) {
                if (member.status == CouncilMemberStatus.DISABLED ||
                    member.status == CouncilMemberStatus.UNCONFIGURED
                ) {
                    continue
                }
                if (member.status == CouncilMemberStatus.ACTIVE && member.topPick != null) {
                    val pct = member.probabilities[member.topPick] ?: 0.0
                    val status = if (member.topPick == winner) "HIT" else "MISS"
                    outcomes.add(
                        CouncilMemberRoundOutcome(
                            providerId = member.provider.id,
                            providerLabel = member.provider.shortLabel,
                            modelId = member.modelId,
                            pickedVehicle = member.topPick,
                            pickedPercent = pct,
                            statusLabel = "ACTIVE",
                            hitMissStatus = status
                        )
                    )
                } else {
                    outcomes.add(
                        CouncilMemberRoundOutcome(
                            providerId = member.provider.id,
                            providerLabel = member.provider.shortLabel,
                            modelId = member.modelId,
                            pickedVehicle = null,
                            pickedPercent = 0.0,
                            statusLabel = member.status.name,
                            hitMissStatus = "OFFLINE"
                        )
                    )
                }
            }
            if (outcomes.isNotEmpty()) return outcomes
        }

        val fallbackPick = prediction?.topPick ?: return emptyList()
        return listOf(
            CouncilMemberRoundOutcome(
                providerId = AiProvider.LOCAL_AI.id,
                providerLabel = AiProvider.LOCAL_AI.shortLabel,
                modelId = AiProvider.LOCAL_AI.defaultModel,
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
