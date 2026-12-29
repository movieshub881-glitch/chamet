package com.chamet.autologger.data.importdata

import com.chamet.autologger.ai.AiScoringEngine
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import com.chamet.autologger.ocr.FuzzyMatcher
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DateTimeParseException
import java.util.Locale

data class ParsedTimestamp(
    val millis: Long,
    val hasSeconds: Boolean,
    val formatted: String
)

data class ParsedImportCandidate(
    val round: RaceRound,
    val hasExplicitTimestamp: Boolean,
    val timestampHasSeconds: Boolean
)

data class PreparedImportResult(
    val roundsToInsert: List<RaceRound>,
    val updatedBrain: AiBrainState,
    val duplicateCount: Int,
    val failedLineCount: Int,
    val trainedAi: Boolean,
    val totalParsedCount: Int,
    val jsonBackupBrainState: AiBrainState? = null
) {
    val importedCount: Int get() = roundsToInsert.size

    fun buildSummaryMessage(): String {
        val dupPart = if (duplicateCount > 0) {
            " ($duplicateCount duplicate${if (duplicateCount == 1) "" else "s"} skipped)"
        } else {
            ""
        }
        val failPart = if (failedLineCount > 0) {
            " ($failedLineCount unrecognized line${if (failedLineCount == 1) "" else "s"} ignored)"
        } else {
            ""
        }

        if (importedCount == 0) {
            return if (duplicateCount > 0) {
                "No new rounds imported$dupPart.$failPart".trim()
            } else {
                "No valid race records found in input.$failPart".trim()
            }
        }

        val accText = String.format(Locale.US, "%.1f%%", updatedBrain.accuracyPercent)
        return if (trainedAi) {
            "Imported $importedCount new round${if (importedCount == 1) "" else "s"}$dupPart. AI weights updated! New Accuracy: $accText$failPart"
        } else {
            "Imported $importedCount new round${if (importedCount == 1) "" else "s"}$dupPart.$failPart"
        }
    }
}

object RaceLogImporter {

    private const val UNTIMESTAMPTED_SUFFIX = " (Import)"

    private val MONTH_DATE_TIME_REGEX = Regex(
        """\b\d{1,2}\s+[A-Za-z]{3,9}\s+\d{4}(?:\s*,?\s+\d{1,2}:\d{2}(?::\d{2})?(?:\s*[APap][Mm])?)?""",
        RegexOption.IGNORE_CASE
    )
    private val MONTH_FIRST_DATE_TIME_REGEX = Regex(
        """\b[A-Za-z]{3,9}\s+\d{1,2},\s*\d{4}(?:\s*,?\s+\d{1,2}:\d{2}(?::\d{2})?(?:\s*[APap][Mm])?)?""",
        RegexOption.IGNORE_CASE
    )
    private val ISO_OR_SLASH_DATE_TIME_REGEX = Regex(
        """\b(?:\d{4}[-/]\d{1,2}[-/]\d{1,2}|\d{1,2}[-/]\d{1,2}[-/]\d{4})(?:[T,\s]+\d{1,2}:\d{2}(?::\d{2})?(?:\s*[APap][Mm])?)?(?:Z|[+-]\d{2}:?\d{2})?""",
        RegexOption.IGNORE_CASE
    )

    private val TRACK_SLOT_REGEX = Regex(
        """\b(?:TRACK\s*[:=]?\s*)?(HIGHWAY|HIWAY|HIGH|EXPRESSWAY|EXPRESS|EXP|DESSERT|DESERT|DESS|BUMPY|DIRT|POTHOLES|POTHOLE|POT)\s*(?:[-–:/|,]|\s)*(?:SLOT\s*[:=]?\s*|[#S])?\s*([123])\b""",
        RegexOption.IGNORE_CASE
    )

    private val SLOT_ONLY_REGEX = Regex(
        """\bSLOT\s*[:=]?\s*([123])\b""",
        RegexOption.IGNORE_CASE
    )

    private val NUMBER_PREFIX_REGEX = Regex(
        """(?:^|(?<=\s))(?:C[123]:|[123][.):])\s*""",
        RegexOption.IGNORE_CASE
    )

    private val TIMESTAMP_PATTERNS: List<Pair<DateTimeFormatter, Boolean>> = listOf(
        formatter("yyyy-MM-dd HH:mm:ss") to true,
        formatter("yyyy-MM-dd HH:mm") to false,
        formatter("yyyy-MM-dd'T'HH:mm:ss") to true,
        formatter("yyyy-MM-dd'T'HH:mm") to false,
        formatter("yyyy/MM/dd HH:mm:ss") to true,
        formatter("yyyy/MM/dd HH:mm") to false,
        formatter("d MMM yyyy, h:mm:ss a") to true,
        formatter("d MMM yyyy h:mm:ss a") to true,
        formatter("d MMM yyyy, h:mm a") to false,
        formatter("d MMM yyyy h:mm a") to false,
        formatter("d MMM yyyy, HH:mm:ss") to true,
        formatter("d MMM yyyy, HH:mm") to false,
        formatter("d MMM yyyy HH:mm:ss") to true,
        formatter("d MMM yyyy HH:mm") to false,
        formatter("MMM d, yyyy h:mm:ss a") to true,
        formatter("MMM d, yyyy h:mm a") to false,
        formatter("MMM d, yyyy, h:mm a") to false,
        formatter("dd/MM/yyyy HH:mm:ss") to true,
        formatter("dd/MM/yyyy HH:mm") to false,
        formatter("dd/MM/yyyy h:mm a") to false,
        formatter("dd-MM-yyyy HH:mm:ss") to true,
        formatter("dd-MM-yyyy HH:mm") to false,
        formatter("M/d/yyyy h:mm:ss a") to true,
        formatter("M/d/yyyy h:mm a") to false,
        formatter("M/d/yyyy H:mm:ss") to true,
        formatter("M/d/yyyy H:mm") to false
    )

    private fun formatter(pattern: String): DateTimeFormatter =
        DateTimeFormatterBuilder()
            .parseCaseInsensitive()
            .appendPattern(pattern)
            .toFormatter(Locale.US)

    fun prepareAndTrainImport(
        rawText: String,
        existingRounds: List<RaceRound>,
        currentBrain: AiBrainState,
        trainAi: Boolean,
        aiEngine: AiScoringEngine = AiScoringEngine(),
        fallbackAnchorMillis: Long = System.currentTimeMillis(),
        speedMatrix: com.chamet.autologger.domain.model.SpeedMatrix = com.chamet.autologger.domain.model.SpeedMatrix.DEFAULT
    ): PreparedImportResult {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) {
            return PreparedImportResult(
                roundsToInsert = emptyList(),
                updatedBrain = currentBrain,
                duplicateCount = 0,
                failedLineCount = 0,
                trainedAi = trainAi,
                totalParsedCount = 0
            )
        }

        // JSON support (backup payload or JSON race array)
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return prepareFromJson(
                rawJson = trimmed,
                existingRounds = existingRounds,
                currentBrain = currentBrain,
                trainAi = trainAi,
                aiEngine = aiEngine,
                speedMatrix = speedMatrix
            )
        }

        val logicalRecords = collapseLogicalRecords(trimmed.lines())
        val candidates = mutableListOf<ParsedImportCandidate>()
        var failedCount = 0

        logicalRecords.forEachIndexed { idx, recordText ->
            val fallbackTs = fallbackAnchorMillis + idx * 1000L
            val parsed = parseLogicalRecord(recordText, fallbackTimestampMillis = fallbackTs)
            if (parsed != null) {
                candidates.add(parsed)
            } else {
                failedCount++
            }
        }

        return deduplicateAndOptionallyTrain(
            candidates = candidates,
            failedCount = failedCount,
            existingRounds = existingRounds,
            currentBrain = currentBrain,
            trainAi = trainAi,
            aiEngine = aiEngine,
            jsonBackupBrain = null,
            speedMatrix = speedMatrix
        )
    }

    private fun prepareFromJson(
        rawJson: String,
        existingRounds: List<RaceRound>,
        currentBrain: AiBrainState,
        trainAi: Boolean,
        aiEngine: AiScoringEngine,
        speedMatrix: com.chamet.autologger.domain.model.SpeedMatrix
    ): PreparedImportResult {
        return when (val parsed = BackupJsonCodec.parseBackup(rawJson)) {
            is BackupParseResult.Failure -> PreparedImportResult(
                roundsToInsert = emptyList(),
                updatedBrain = currentBrain,
                duplicateCount = 0,
                failedLineCount = 1,
                trainedAi = trainAi,
                totalParsedCount = 0
            )
            is BackupParseResult.Success -> {
                val candidates = parsed.payload.rounds.map { round ->
                    ParsedImportCandidate(
                        round = round,
                        hasExplicitTimestamp = round.timestampMillis > 0L,
                        timestampHasSeconds = true
                    )
                }
                deduplicateAndOptionallyTrain(
                    candidates = candidates,
                    failedCount = 0,
                    existingRounds = existingRounds,
                    currentBrain = currentBrain,
                    trainAi = trainAi,
                    aiEngine = aiEngine,
                    jsonBackupBrain = parsed.payload.brainState,
                    speedMatrix = speedMatrix
                )
            }
        }
    }

    private fun deduplicateAndOptionallyTrain(
        candidates: List<ParsedImportCandidate>,
        failedCount: Int,
        existingRounds: List<RaceRound>,
        currentBrain: AiBrainState,
        trainAi: Boolean,
        aiEngine: AiScoringEngine,
        jsonBackupBrain: AiBrainState?,
        speedMatrix: com.chamet.autologger.domain.model.SpeedMatrix
    ): PreparedImportResult {
        val existingSecondKeys = HashSet<ExactTimestampDedupKey>(existingRounds.size * 2)
        val existingMinuteKeys = HashSet<ExactTimestampDedupKey>(existingRounds.size * 2)
        val existingUntimestampedCounts = HashMap<SignatureKey, Int>()

        for (existing in existingRounds) {
            val sig = existing.toSignatureKey()
            if (existing.formattedTimestamp.endsWith(UNTIMESTAMPTED_SUFFIX)) {
                existingUntimestampedCounts[sig] = (existingUntimestampedCounts[sig] ?: 0) + 1
            } else {
                existingSecondKeys.add(ExactTimestampDedupKey(sig, existing.timestampMillis / 1000L))
                existingMinuteKeys.add(ExactTimestampDedupKey(sig, existing.timestampMillis / 60_000L))
            }
        }

        val seenBatchSecondKeys = HashSet<ExactTimestampDedupKey>()
        val seenBatchMinuteKeys = HashSet<ExactTimestampDedupKey>()
        val remainingUntimestampedSkip = existingUntimestampedCounts.toMutableMap()

        val uniqueRounds = mutableListOf<RaceRound>()
        var duplicates = 0

        for (candidate in candidates) {
            val round = candidate.round
            val sig = round.toSignatureKey()

            if (!candidate.hasExplicitTimestamp) {
                val skipBudget = remainingUntimestampedSkip[sig] ?: 0
                if (skipBudget > 0) {
                    remainingUntimestampedSkip[sig] = skipBudget - 1
                    duplicates++
                    continue
                }
                uniqueRounds.add(round)
            } else {
                val secKey = ExactTimestampDedupKey(sig, round.timestampMillis / 1000L)
                val minKey = ExactTimestampDedupKey(sig, round.timestampMillis / 60_000L)

                val isDup = if (candidate.timestampHasSeconds) {
                    secKey in existingSecondKeys || secKey in seenBatchSecondKeys
                } else {
                    minKey in existingMinuteKeys || minKey in seenBatchMinuteKeys
                }

                if (isDup) {
                    duplicates++
                    continue
                }
                seenBatchSecondKeys.add(secKey)
                seenBatchMinuteKeys.add(minKey)
                existingSecondKeys.add(secKey)
                existingMinuteKeys.add(minKey)
                uniqueRounds.add(round)
            }
        }

        if (!trainAi || uniqueRounds.isEmpty()) {
            return PreparedImportResult(
                roundsToInsert = uniqueRounds,
                updatedBrain = currentBrain,
                duplicateCount = duplicates,
                failedLineCount = failedCount,
                trainedAi = trainAi,
                totalParsedCount = candidates.size,
                jsonBackupBrainState = jsonBackupBrain
            )
        }

        // Replay new rounds in chronological order so Council + HiddenTrackPredictor + SelfTrainer learn together
        val chronologicalNew = uniqueRounds.sortedBy { it.timestampMillis }
        val rollingHistory = existingRounds.sortedWith(compareBy({ it.timestampMillis }, { it.id })).toMutableList()
        var brain = currentBrain
        val selfTrainer = com.chamet.autologger.ai.SelfTrainer()
        val trainedRounds = ArrayList<RaceRound>(chronologicalNew.size)

        var previousTracks: List<TrackType> = rollingHistory.lastOrNull()?.let { prev ->
            if (prev.segmentPercentages.isNotEmpty()) {
                prev.segmentPercentages.entries.sortedByDescending { it.value }.map { it.key }
            } else {
                listOf(prev.trackType)
            }
        } ?: emptyList()

        for (round in chronologicalNew) {
            val accuracyMap = com.chamet.autologger.ai.council.CouncilConsensusEngine
                .computePerModelAccuracy(rollingHistory, brain)
            val snapshot = com.chamet.autologger.ai.council.CouncilConsensusEngine.evaluateCouncil(
                trackType = round.trackType,
                trackSlot = round.trackSlot,
                vehicles = round.lineup,
                history = rollingHistory,
                brainState = brain,
                aiScoringEngine = aiEngine,
                accuracyMap = accuracyMap
            )
            val consensus = snapshot.consensus
            val topPick = consensus.finalPick
            val topProb = consensus.blendedProbabilities[topPick] ?: 33.3
            val hitMiss = if (topPick == round.winner) "HIT" else "MISS"
            val details = consensus.orderedVehicles.joinToString(" | ") { car ->
                val p = consensus.blendedProbabilities[car] ?: 0.0
                String.format(Locale.US, "%s %.1f%%", car.name, p)
            }

            brain = com.chamet.autologger.ai.council.CouncilConsensusEngine.updateCouncilAndModelBrain(
                currentBrain = brain,
                snapshot = snapshot,
                actualWinner = round.winner,
                aiScoringEngine = aiEngine
            )

            // Back-train HiddenTrackPredictor + SelfTrainer chronologically
            val revealedMix = round.segmentPercentages.ifEmpty { mapOf(round.trackType to 100.0) }
            val visibleHint: Map<TrackType, Double> = if (revealedMix.size > 1) {
                val anchor = revealedMix.entries.minByOrNull { it.value }!!
                mapOf(anchor.key to anchor.value)
            } else {
                mapOf(round.trackType to 100.0)
            }
            val unknownPct = (100.0 - visibleHint.values.sum()).coerceAtLeast(0.0)
            val currentTable = com.chamet.autologger.ai.HiddenTrackTransitionTable.fromJson(
                brain.step3Calibration.transitionStateJson
            )
            val hiddenPred = com.chamet.autologger.ai.HiddenTrackPredictor.predict(
                visibleSegments = visibleHint,
                unknownPercent = unknownPct,
                previousRoundTracks = previousTracks,
                history = rollingHistory,
                persistedTable = currentTable
            )
            val calibratedPred = selfTrainer.evaluateLiveRace(
                candidates = round.lineup,
                scenarios = hiddenPred.scenarios,
                visibleTrackHint = round.trackType,
                visibleSegments = visibleHint,
                oddsByVehicle = round.oddsMap,
                history = rollingHistory,
                speedMatrix = speedMatrix,
                calibration = brain.step3Calibration,
                hiddenPrediction = hiddenPred
            )
            val trainerOutcome = selfTrainer.trainOnCompletedRound(
                calibration = brain.step3Calibration,
                actualWinner = round.winner,
                actualSegments = revealedMix,
                visibleHintSegments = if (revealedMix.size > 1) visibleHint else emptyMap(),
                previousRoundTracks = previousTracks,
                prediction = calibratedPred
            )
            brain = brain.copy(step3Calibration = trainerOutcome.updatedCalibration)

            val enrichedRound = round.copy(
                predictedWinner = round.predictedWinner ?: topPick,
                predictedWinPercent = round.predictedWinPercent ?: topProb,
                predictionDetails = round.predictionDetails.ifBlank { details },
                hitMissStatus = if (round.hitMissStatus in setOf("HIT", "MISS")) {
                    round.hitMissStatus
                } else {
                    hitMiss
                },
                councilAgreement = round.councilAgreement.ifBlank { consensus.agreementRatioLabel },
                councilSummary = round.councilSummary.ifBlank { consensus.summaryLine },
                memberOutcomes = if (round.memberOutcomes.isNotEmpty()) {
                    round.memberOutcomes
                } else {
                    com.chamet.autologger.ai.council.CouncilConsensusEngine.buildMemberOutcomes(
                        snapshot = snapshot,
                        actualWinner = round.winner
                    )
                },
                segmentPercentages = revealedMix,
                predictedHiddenTracks = round.predictedHiddenTracks.ifEmpty { calibratedPred.predictedHiddenTracks },
                hiddenTrackHit = round.hiddenTrackHit ?: trainerOutcome.hiddenTrackHit,
                speedSignal = round.speedSignal.ifBlank { trainerOutcome.speedSignal.name },
                effectiveSpeedDetails = round.effectiveSpeedDetails.ifBlank { trainerOutcome.effectiveSpeedDetails }
            )
            trainedRounds.add(enrichedRound)
            rollingHistory.add(enrichedRound)
            previousTracks = revealedMix.entries.sortedByDescending { it.value }.map { it.key }
        }

        return PreparedImportResult(
            roundsToInsert = trainedRounds,
            updatedBrain = brain,
            duplicateCount = duplicates,
            failedLineCount = failedCount,
            trainedAi = true,
            totalParsedCount = candidates.size,
            jsonBackupBrainState = jsonBackupBrain
        )
    }

    /**
     * Groups multi-line app export blocks (`Round #N ... \n Lineup: ... \n Track Mix: ...`)
     * into single logical strings while ignoring header/divider banners.
     */
    internal fun collapseLogicalRecords(lines: List<String>): List<String> {
        val records = mutableListOf<String>()
        var currentMultiLine: StringBuilder? = null

        fun flushCurrent() {
            currentMultiLine?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let {
                records.add(it)
            }
            currentMultiLine = null
        }

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) {
                flushCurrent()
                continue
            }
            if (isIgnorableHeaderOrBannerLine(line)) {
                continue
            }

            val lower = line.lowercase(Locale.US)
            val isRoundHeader = lower.startsWith("round #")
            val isContinuation = currentMultiLine != null && (
                lower.startsWith("lineup:") ||
                    lower.startsWith("actual winner:") ||
                    lower.startsWith("track mix:") ||
                    lower.startsWith("odds:") ||
                    lower.startsWith("speed engine") ||
                    lower.startsWith("ai pick:") ||
                    lower.startsWith("final consensus:") ||
                    lower.startsWith("verdict:") ||
                    lower.startsWith("ai picks:") ||
                    lower.startsWith("probabilities:")
                )

            if (isRoundHeader) {
                flushCurrent()
                currentMultiLine = StringBuilder(line)
            } else if (isContinuation) {
                if (!lower.startsWith("ai pick:") &&
                    !lower.startsWith("final consensus:") &&
                    !lower.startsWith("verdict:") &&
                    !lower.startsWith("ai picks:") &&
                    !lower.startsWith("probabilities:") &&
                    !lower.startsWith("speed engine")
                ) {
                    currentMultiLine?.append(" | ")?.append(line)
                }
            } else {
                flushCurrent()
                records.add(line)
            }
        }
        flushCurrent()
        return records
    }

    private fun isIgnorableHeaderOrBannerLine(trimmedLine: String): Boolean {
        if (trimmedLine.startsWith("===") || trimmedLine.startsWith("---")) return true
        val lower = trimmedLine.lowercase(Locale.US)
        if (lower.startsWith("total rounds:") ||
            lower.startsWith("learned weights:") ||
            lower.startsWith("council accuracy:") ||
            lower.startsWith("11-ai accuracy:") ||
            lower.startsWith("11-model accuracy:") ||
            lower.startsWith("6-ai accuracy:") ||
            lower.startsWith("6-ai model accuracy:") ||
            lower.startsWith("stacking judge:") ||
            lower.startsWith("speed calibration:") ||
            lower.startsWith("chamet auto logger") ||
            lower.startsWith("ai pick:") ||
            lower.startsWith("final consensus:") ||
            lower.startsWith("verdict:") ||
            lower.startsWith("ai picks:") ||
            lower.startsWith("probabilities:") ||
            lower.startsWith("speed engine")
        ) {
            return true
        }
        // Ignore pure CSV header lines
        if (lower.contains("track") && lower.contains("lineup") && lower.contains("winner") &&
            extractTrackAndSlot(trimmedLine) == null
        ) {
            return true
        }
        return false
    }

    internal fun parseLogicalRecord(
        rawLine: String,
        fallbackTimestampMillis: Long = System.currentTimeMillis()
    ): ParsedImportCandidate? {
        var remaining = rawLine.trim()
        if (remaining.isEmpty()) return null

        // 1. Extract timestamp first (so internal commas in "28 Dec 2026, 10:15 PM" don't break CSV splitting)
        val tsExtraction = extractTimestampFromLine(remaining)
        val parsedTs = tsExtraction.first
        remaining = tsExtraction.second

        val hasExplicitTimestamp = parsedTs != null
        val timestampMillis = parsedTs?.millis ?: fallbackTimestampMillis
        val formattedTimestamp = parsedTs?.formatted ?: (
            BackupJsonCodec.formatTimestamp(timestampMillis).substringBeforeLast(":") + UNTIMESTAMPTED_SUFFIX
            )

        // 2. Strip Status field like "Status: HIT" / "Status: MISS"
        var statusValue = "N/A"
        val statusMatch = Regex("""\bSTATUS\s*[:=]\s*(HIT|MISS|N/A)\b""", RegexOption.IGNORE_CASE)
            .find(remaining)
        if (statusMatch != null) {
            statusValue = statusMatch.groupValues[1].uppercase(Locale.US)
            remaining = remaining.removeRange(statusMatch.range).trim()
        }

        // 2b. Extract optional Track Mix (%) field if present (e.g. "Track Mix: EXP 20%, DIRT 80% (Hidden Match: HIT)")
        var parsedSegments = emptyMap<TrackType, Double>()
        var parsedHiddenHit: Boolean? = null
        val trackMixRegex = Regex(
            """\bTRACK\s+MIX\s*[:=]\s*([^|\n]+)""",
            RegexOption.IGNORE_CASE
        )
        trackMixRegex.find(remaining)?.let { m ->
            val payload = m.groupValues[1]
            parsedSegments = parseSegmentPercentagesText(payload)
            if (payload.contains("HIT", ignoreCase = true)) {
                parsedHiddenHit = true
            } else if (payload.contains("MISS", ignoreCase = true)) {
                parsedHiddenHit = false
            }
            remaining = remaining.removeRange(m.range).trim()
        }

        // 2c. Extract optional Odds field if present (e.g. "Odds: STOCK 1.85x | CAR 2.40x")
        var parsedOdds = emptyMap<VehicleType, Double>()
        val oddsLineRegex = Regex(
            """\bODDS\s*[:=]\s*([^\n]+?)(?=\s*(?:\|\s*(?:WINNER|ACTUAL\s+WINNER|LINEUP|STATUS)\b|$))""",
            RegexOption.IGNORE_CASE
        )
        oddsLineRegex.find(remaining)?.let { m ->
            parsedOdds = parseOddsSummaryText(m.groupValues[1])
            remaining = remaining.removeRange(m.range).trim()
        }

        // 3. Extract explicit "Winner: ..." or "Actual Winner: ..." if present
        var explicitWinner: VehicleType? = null
        val winnerLabelRegex = Regex(
            """\b(?:ACTUAL\s+)?WINNER\s*[:=]\s*([^|;\n]+?)(?=\s*(?:\||$|\bSTATUS\b|\bAI\s+PICK\b|\bTRACK\s+MIX\b|\bODDS\b))""",
            RegexOption.IGNORE_CASE
        )
        val winnerMatch = winnerLabelRegex.find(remaining)
        if (winnerMatch != null) {
            val winnerPayload = winnerMatch.groupValues[1].trim()
            explicitWinner = extractSingleWinnerVehicle(winnerPayload)
            remaining = remaining.removeRange(winnerMatch.range).trim()
        }

        // 4. Extract Track + Slot
        val trackSlot = extractTrackAndSlot(remaining) ?: return null
        remaining = removeMatchedTrackAndSlot(remaining, trackSlot.matchedSpan)

        // 5. Extract explicit "Lineup: ..." payload if present
        val lineupLabelRegex = Regex("""\bLINEUP\s*[:=]\s*([^|;\n]+)""", RegexOption.IGNORE_CASE)
        val lineupMatch = lineupLabelRegex.find(remaining)
        val lineupVehicles: List<VehicleType>
        val residualAfterLineup: String

        if (lineupMatch != null) {
            val lineupText = lineupMatch.groupValues[1].trim()
            lineupVehicles = parseLineupText(lineupText)
            residualAfterLineup = remaining.removeRange(lineupMatch.range).trim()
        } else {
            // Strip leading index tokens like "#12" or "Round #12"
            val cleanedSegmentsText = remaining
                .replace(Regex("""\bROUND\s*#?\d+\b""", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("""(?:^|\|)\s*#?\d{1,5}\s*(?=\||$)"""), " ")
                .trim()

            // Split cleanly by pipe / tab / semicolon / comma to analyze residual columns
            val cols = cleanedSegmentsText
                .split(Regex("""[|;\t]+"""))
                .map { it.trim().trim(',') }
                .filter { it.isNotEmpty() }

            if (explicitWinner != null) {
                lineupVehicles = parseLineupText(cols.joinToString(" | "))
                residualAfterLineup = ""
            } else {
                // No explicit "Winner:" keyword: expect last vehicle token (or last column) to be winner!
                val parsedNoLabel = extractLineupAndWinnerFromUnlabeledSegments(
                    rawRemainder = cleanedSegmentsText,
                    pipeSegments = cols
                ) ?: return null
                lineupVehicles = parsedNoLabel.first
                explicitWinner = parsedNoLabel.second
                residualAfterLineup = ""
            }
        }

        if (lineupVehicles.size != 3) return null

        // If winner still wasn't parsed (e.g., odd formatting after lineup label), check residual
        val finalWinner = explicitWinner
            ?: extractSingleWinnerVehicle(residualAfterLineup)
            ?: return null

        if (finalWinner !in lineupVehicles) {
            // Allow only if winner matches one of the 3 cars; invalid winner inconsistent with lineup rejects corrupt rows
            return null
        }

        val round = RaceRound(
            id = 0L,
            timestampMillis = timestampMillis,
            formattedTimestamp = formattedTimestamp,
            trackType = trackSlot.track,
            trackSlot = trackSlot.slot,
            vehicle1 = lineupVehicles[0],
            vehicle2 = lineupVehicles[1],
            vehicle3 = lineupVehicles[2],
            winner = finalWinner,
            hitMissStatus = statusValue,
            segmentPercentages = parsedSegments,
            hiddenTrackHit = parsedHiddenHit,
            oddsMap = parsedOdds
        )

        return ParsedImportCandidate(
            round = round,
            hasExplicitTimestamp = hasExplicitTimestamp,
            timestampHasSeconds = parsedTs?.hasSeconds ?: false
        )
    }

    private fun parseSegmentPercentagesText(payload: String): Map<TrackType, Double> {
        val out = linkedMapOf<TrackType, Double>()
        val regex = Regex(
            """\b(HIGHWAY|HIWAY|HIGH|EXPRESSWAY|EXPRESS|EXP|DESSERT|DESERT|DESS|BUMPY|DIRT|POTHOLES|POTHOLE|POT)\s+(\d+(?:\.\d+)?)\s*%""",
            RegexOption.IGNORE_CASE
        )
        regex.findAll(payload).forEach { m ->
            val track = resolveTrackToken(m.groupValues[1]) ?: return@forEach
            val pct = m.groupValues[2].toDoubleOrNull() ?: return@forEach
            if (pct > 0.0) out[track] = pct
        }
        return out
    }

    private fun parseOddsSummaryText(payload: String): Map<VehicleType, Double> {
        val out = linkedMapOf<VehicleType, Double>()
        val regex = Regex(
            """\b(MONSTER(?:\s+TRUCK)?|SUPER(?:\s+CAR)?|SPORTS?(?:\s+CAR)?|STOCK(?:\s+CAR)?|MOTOR(?:CYCLE|BIKE)?|ATV|ORV|SUV|CAR)\s+(\d+(?:\.\d+)?)[xX]?""",
            RegexOption.IGNORE_CASE
        )
        regex.findAll(payload).forEach { m ->
            val car = extractSingleWinnerVehicle(m.groupValues[1]) ?: return@forEach
            val odd = m.groupValues[2].toDoubleOrNull() ?: return@forEach
            if (odd in 1.05..25.0) out[car] = odd
        }
        return out
    }

    private fun extractLineupAndWinnerFromUnlabeledSegments(
        rawRemainder: String,
        pipeSegments: List<String>
    ): Pair<List<VehicleType>, VehicleType>? {
        if (pipeSegments.size >= 2) {
            val lastSeg = pipeSegments.last()
            val candidateWinner = extractSingleWinnerVehicle(lastSeg)
            // Case 1: e.g. ["STOCK CAR, CAR, SUV", "STOCK CAR"] or ["MOTOR", "CAR", "SUV", "CAR"]
            if (candidateWinner != null) {
                val prefixJoined = pipeSegments.dropLast(1).joinToString(" | ")
                val lineupFromPrefix = parseLineupText(prefixJoined)
                if (lineupFromPrefix.size == 3 && candidateWinner in lineupFromPrefix) {
                    return lineupFromPrefix to candidateWinner
                }
            }
        }

        // Case 2: Comma-separated line e.g. "MOTOR, CAR, SUV, CAR" -> 4 vehicles, last is winner
        val commaParts = rawRemainder
            .split(Regex("""[,;|/&\t]+"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (commaParts.size >= 4) {
            val mapped = commaParts.mapNotNull { extractSingleWinnerVehicle(it) }
            if (mapped.size >= 4) {
                val lineup = mapped.take(3).distinct()
                val winner = mapped[3]
                if (lineup.size == 3 && winner in lineup) {
                    return lineup to winner
                }
            }
        }

        return null
    }

    internal fun parseLineupText(rawLineup: String): List<VehicleType> {
        val stripped = rawLineup
            .replace(NUMBER_PREFIX_REGEX, " ")
            .trim()
        if (stripped.isEmpty()) return emptyList()

        // 1. Delimiter-separated tokens preserve multi-word names like "STOCK CAR, CAR, SUV"
        val delimitedParts = stripped
            .split(Regex("""[,;|&/\t]+"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        if (delimitedParts.size >= 3) {
            val matchedFromParts = delimitedParts
                .mapNotNull { part -> extractSingleWinnerVehicle(part) }
                .distinct()
            if (matchedFromParts.size >= 3) {
                return matchedFromParts.take(3)
            }
        }

        // 2. Prioritized span extraction (e.g. "SPORTS CAR, STOCK CAR, MOTOR" or "MOTOR SPORT SUPER")
        val prioritized = FuzzyMatcher.extractPrioritizedVehicles(stripped)
            .map { it.value }
            .distinct()
        if (prioritized.size >= 3) {
            return prioritized.take(3)
        }

        // 3. Space-separated edge case such as "STOCK CAR SUV" where "STOCK CAR" is 2 distinct cars + "SUV"
        val spaceTokens = stripped
            .split(Regex("""[\s,|;|&/\t]+"""))
            .map { it.trim() }
            .filter { it.length >= 3 }
        if (spaceTokens.size >= 3) {
            val singleTokenMatches = spaceTokens
                .mapNotNull { tok -> matchSingleExactOrAliasVehicle(tok) }
                .distinct()
            if (singleTokenMatches.size == 3) {
                return singleTokenMatches
            }
        }

        return prioritized
    }

    internal fun extractSingleWinnerVehicle(rawText: String): VehicleType? {
        val clean = rawText
            .replace(NUMBER_PREFIX_REGEX, " ")
            .trim()
        if (clean.isEmpty()) return null
        val prioritized = FuzzyMatcher.extractPrioritizedVehicles(clean)
        if (prioritized.isNotEmpty()) {
            // Longest / most-specific pattern always runs first inside FuzzyMatcher
            return prioritized.first().value
        }
        return FuzzyMatcher.matchVehicle(clean)?.value
    }

    private fun matchSingleExactOrAliasVehicle(token: String): VehicleType? {
        val upper = token.uppercase(Locale.US).replace(Regex("[^A-Z0-9]"), "")
        return when (upper) {
            "MOTOR" -> VehicleType.MOTOR
            "CAR" -> VehicleType.CAR
            "SPORT", "SPORTS" -> VehicleType.SPORT
            "ATV" -> VehicleType.ATV
            "ORV" -> VehicleType.ORV
            "SUV" -> VehicleType.SUV
            "STOCK" -> VehicleType.STOCK
            "MONSTER" -> VehicleType.MONSTER
            "SUPER" -> VehicleType.SUPER
            else -> FuzzyMatcher.matchVehicle(token)?.value
        }
    }

    data class TrackSlotExtraction(
        val track: TrackType,
        val slot: Int,
        val matchedSpan: IntRange?
    )

    internal fun extractSlotFromText(text: String): Int? {
        SLOT_ONLY_REGEX.find(text)?.let {
            return it.groupValues[1].toIntOrNull()?.coerceIn(1, 3)
        }
        return null
    }

    internal fun extractTrackAndSlot(text: String): TrackSlotExtraction? {
        TRACK_SLOT_REGEX.find(text)?.let { m ->
            val trackToken = m.groupValues[1]
            val slotNum = m.groupValues[2].toIntOrNull()?.coerceIn(1, 3)
            val track = resolveTrackToken(trackToken)
            if (track != null && slotNum != null) {
                return TrackSlotExtraction(track, slotNum, m.range)
            }
        }

        // Fallback: track and slot separated by delimiters (e.g. "DIRT | 2" or "Track: HIGH ... Slot: 1")
        val trackMatch = FuzzyMatcher.extractPrioritizedTrack(text) ?: return null
        val slotMatch = SLOT_ONLY_REGEX.find(text)
            ?: Regex("""(?:^|\|)\s*([123])\s*(?=\||$)""").find(text)
        val slot = slotMatch?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 3) ?: 1
        return TrackSlotExtraction(
            track = trackMatch.value,
            slot = slot,
            matchedSpan = trackMatch.startIndex until trackMatch.endIndex
        )
    }

    private fun removeMatchedTrackAndSlot(text: String, span: IntRange?): String {
        if (span == null || span.first < 0 || span.last >= text.length) return text
        return text.removeRange(span)
            .replace(Regex("""\bTRACK\s*[:=]?\s*""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""\bSLOT\s*[:=]?\s*[123]\b""", RegexOption.IGNORE_CASE), " ")
            .trim()
    }

    private fun resolveTrackToken(token: String): TrackType? {
        val clean = token.trim().uppercase(Locale.US)
        TrackType.entries.firstOrNull { it.name == clean }?.let { return it }
        return FuzzyMatcher.extractPrioritizedTrack(token)?.value ?: FuzzyMatcher.matchTrack(token)?.value
    }

    internal fun extractTimestampFromLine(line: String): Pair<ParsedTimestamp?, String> {
        val regexCandidates = listOf(
            MONTH_DATE_TIME_REGEX,
            MONTH_FIRST_DATE_TIME_REGEX,
            ISO_OR_SLASH_DATE_TIME_REGEX
        )
        for (regex in regexCandidates) {
            val match = regex.find(line)
            if (match != null) {
                val parsed = parseTimestampToMillis(match.value)
                if (parsed != null) {
                    val cleaned = line.removeRange(match.range).trim()
                    return parsed to cleaned
                }
            }
        }
        return null to line
    }

    fun parseTimestampToMillis(rawTimestamp: String): ParsedTimestamp? {
        val cleaned = rawTimestamp.trim()
            .replace(Regex("""\s+"""), " ")
            .replace(Regex("""[Zz]$"""), "")
            .trim()
        if (cleaned.isEmpty()) return null

        // Try ISO Instant / OffsetDateTime first
        try {
            val instant = Instant.parse(rawTimestamp.trim())
            val millis = instant.toEpochMilli()
            return ParsedTimestamp(
                millis = millis,
                hasSeconds = true,
                formatted = BackupJsonCodec.formatTimestamp(millis)
            )
        } catch (_: DateTimeParseException) {
        }

        val zone = ZoneId.systemDefault()
        for ((formatter, hasSeconds) in TIMESTAMP_PATTERNS) {
            try {
                val ldt = LocalDateTime.parse(cleaned, formatter)
                val millis = ldt.atZone(zone).toInstant().toEpochMilli()
                return ParsedTimestamp(
                    millis = millis,
                    hasSeconds = hasSeconds,
                    formatted = BackupJsonCodec.formatTimestamp(millis)
                )
            } catch (_: DateTimeParseException) {
            }
        }

        // Date-only fallback (e.g. "28 Dec 2026" or "2026-12-28")
        val dateOnlyPatterns = listOf("d MMM yyyy", "MMM d, yyyy", "yyyy-MM-dd", "dd/MM/yyyy")
        for (pat in dateOnlyPatterns) {
            try {
                val ld = java.time.LocalDate.parse(cleaned, formatter(pat))
                val millis = ld.atStartOfDay(zone).toInstant().toEpochMilli()
                return ParsedTimestamp(
                    millis = millis,
                    hasSeconds = false,
                    formatted = BackupJsonCodec.formatTimestamp(millis)
                )
            } catch (_: DateTimeParseException) {
            }
        }

        return null
    }

    private data class SignatureKey(
        val trackType: TrackType,
        val trackSlot: Int,
        val vehicle1: VehicleType,
        val vehicle2: VehicleType,
        val vehicle3: VehicleType,
        val winner: VehicleType
    )

    private data class ExactTimestampDedupKey(
        val signature: SignatureKey,
        val bucket: Long
    )

    private fun RaceRound.toSignatureKey(): SignatureKey = SignatureKey(
        trackType = trackType,
        trackSlot = trackSlot,
        vehicle1 = vehicle1,
        vehicle2 = vehicle2,
        vehicle3 = vehicle3,
        winner = winner
    )
}
