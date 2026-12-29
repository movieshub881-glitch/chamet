package com.chamet.autologger.ai

import com.chamet.autologger.data.local.MiniJson
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.ocr.TrackBarAnalysisResult
import com.chamet.autologger.ocr.TrackBarSegmentType
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

data class HiddenTrackCandidate(
    val hiddenTrack: TrackType,
    val probability: Double
)

data class HiddenTrackPredictionResult(
    val visibleSegments: Map<TrackType, Double>,
    val unknownPercent: Double,
    val scenarios: List<TrackScenario>,
    val topHiddenCandidates: List<HiddenTrackCandidate>,
    val historyRoundCount: Int,
    val usedSparsePrior: Boolean,
    val dominantScenarioLabel: String
)

/**
 * Serializable Conditional Frequency + Order-1 Markov Transition table used by [HiddenTrackPredictor]
 * and updated online by [SelfTrainer].
 */
data class HiddenTrackTransitionTable(
    val totalRoundsObserved: Int = 0,
    val conditionalHiddenCounts: Map<String, Map<TrackType, Double>> = emptyMap(),
    val markovTransitionCounts: Map<TrackType, Map<TrackType, Double>> = emptyMap(),
    val globalTrackCounts: Map<TrackType, Double> = emptyMap(),
    val conditionalMixTemplates: Map<String, List<RecordedMixSample>> = emptyMap()
) {
    data class RecordedMixSample(
        val mix: Map<TrackType, Double>,
        val weight: Double = 1.0
    )

    fun toJson(): String {
        val condEncoded = linkedMapOf<String, Any?>()
        for ((key, inner) in conditionalHiddenCounts) {
            val innerMap = linkedMapOf<String, Any?>()
            for ((track, count) in inner) {
                innerMap[track.name] = count
            }
            condEncoded[key] = innerMap
        }

        val markovEncoded = linkedMapOf<String, Any?>()
        for ((prevTrack, inner) in markovTransitionCounts) {
            val innerMap = linkedMapOf<String, Any?>()
            for ((nextTrack, count) in inner) {
                innerMap[nextTrack.name] = count
            }
            markovEncoded[prevTrack.name] = innerMap
        }

        val globalEncoded = linkedMapOf<String, Any?>()
        for ((track, count) in globalTrackCounts) {
            globalEncoded[track.name] = count
        }

        val templatesEncoded = linkedMapOf<String, Any?>()
        for ((key, list) in conditionalMixTemplates) {
            templatesEncoded[key] = list.takeLast(MAX_TEMPLATES_PER_KEY).map { sample ->
                val mixMap = linkedMapOf<String, Any?>()
                for ((t, pct) in sample.mix) {
                    mixMap[t.name] = pct
                }
                linkedMapOf<String, Any?>(
                    "mix" to mixMap,
                    "weight" to sample.weight
                )
            }
        }

        return MiniJson.stringify(
            linkedMapOf<String, Any?>(
                "totalRoundsObserved" to totalRoundsObserved,
                "conditional" to condEncoded,
                "markov" to markovEncoded,
                "global" to globalEncoded,
                "templates" to templatesEncoded
            )
        )
    }

    companion object {
        private const val MAX_TEMPLATES_PER_KEY = 24

        fun fromJson(raw: String?): HiddenTrackTransitionTable {
            if (raw.isNullOrBlank()) return HiddenTrackTransitionTable()
            val obj = MiniJson.parseObjectOrNull(raw) ?: return HiddenTrackTransitionTable()

            val total = (obj["totalRoundsObserved"] as? Number)?.toInt()
                ?: obj["totalRoundsObserved"]?.toString()?.toIntOrNull()
                ?: 0

            val conditional = linkedMapOf<String, Map<TrackType, Double>>()
            val rawCond = obj["conditional"] as? Map<*, *>
            if (rawCond != null) {
                for ((k, v) in rawCond) {
                    val key = k?.toString() ?: continue
                    val inner = parseTrackDoubleMap(v as? Map<*, *>)
                    if (inner.isNotEmpty()) conditional[key] = inner
                }
            }

            val markov = linkedMapOf<TrackType, Map<TrackType, Double>>()
            val rawMarkov = obj["markov"] as? Map<*, *>
            if (rawMarkov != null) {
                for ((k, v) in rawMarkov) {
                    val prev = parseTrack(k?.toString()) ?: continue
                    val inner = parseTrackDoubleMap(v as? Map<*, *>)
                    if (inner.isNotEmpty()) markov[prev] = inner
                }
            }

            val global = parseTrackDoubleMap(obj["global"] as? Map<*, *>)

            val templates = linkedMapOf<String, List<RecordedMixSample>>()
            val rawTemplates = obj["templates"] as? Map<*, *>
            if (rawTemplates != null) {
                for ((k, v) in rawTemplates) {
                    val key = k?.toString() ?: continue
                    val entries = v as? List<*> ?: continue
                    val samples = entries.mapNotNull { entry ->
                        val m = entry as? Map<*, *> ?: return@mapNotNull null
                        val mix = parseTrackDoubleMap(m["mix"] as? Map<*, *>)
                        if (mix.isEmpty()) return@mapNotNull null
                        val weight = (m["weight"] as? Number)?.toDouble()
                            ?: m["weight"]?.toString()?.toDoubleOrNull()
                            ?: 1.0
                        RecordedMixSample(mix = mix, weight = weight.coerceAtLeast(0.1))
                    }
                    if (samples.isNotEmpty()) templates[key] = samples
                }
            }

            return HiddenTrackTransitionTable(
                totalRoundsObserved = total.coerceAtLeast(0),
                conditionalHiddenCounts = conditional,
                markovTransitionCounts = markov,
                globalTrackCounts = global,
                conditionalMixTemplates = templates
            )
        }

        private fun parseTrackDoubleMap(raw: Map<*, *>?): Map<TrackType, Double> {
            if (raw == null) return emptyMap()
            val out = linkedMapOf<TrackType, Double>()
            for ((k, v) in raw) {
                val track = parseTrack(k?.toString()) ?: continue
                val num = (v as? Number)?.toDouble() ?: v?.toString()?.toDoubleOrNull() ?: continue
                if (num > 0.0) out[track] = num
            }
            return out
        }

        private fun parseTrack(name: String?): TrackType? {
            if (name.isNullOrBlank()) return null
            return TrackType.entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
        }
    }
}

/**
 * Predicts hidden race track segments during the betting phase (when 1+ slots/percentages are
 * visible and the remaining track bar shows `???`) using:
 *   (1) Conditional Frequency given `(visibleTrack, visiblePercentBucket)`
 *   (2) Order-1 Markov Transitions given `previousRoundTracks`
 *
 * When local history has `< 30` rounds, smoothly blends empirical frequencies with Dirichlet
 * Laplace priors across the remaining unobserved tracks.
 */
object HiddenTrackPredictor {

    const val SPARSE_HISTORY_THRESHOLD = 30
    private const val RECENCY_DECAY_PER_ROUND = 0.965

    // Domain priors reflecting mild track frequency priors across all 6 tracks (used under sparse history)
    private val SMOOTH_TRACK_PRIORS: Map<TrackType, Double> = mapOf(
        TrackType.HIGH to 1.05,
        TrackType.EXP to 1.05,
        TrackType.DIRT to 1.15,
        TrackType.DESS to 1.05,
        TrackType.BUMPY to 1.00,
        TrackType.POT to 0.95
    )

    fun percentBucket(percent: Double): String {
        val clamped = percent.coerceIn(0.0, 100.0)
        return when {
            clamped <= 20.0 -> "PCT_0_20"
            clamped <= 40.0 -> "PCT_21_40"
            clamped <= 65.0 -> "PCT_41_65"
            clamped <= 91.0 -> "PCT_66_91"
            else -> "PCT_FULL"
        }
    }

    fun makeConditionalKey(visibleTrack: TrackType, visiblePercent: Double): String =
        "${visibleTrack.name}|${percentBucket(visiblePercent)}"

    /**
     * Converts a raw [TrackBarAnalysisResult] (from Step 2 [TrackBarAnalyzer]) into a clean visible
     * segment map (summing to known %) and unknown percentage.
     */
    fun extractVisibleSegmentsFromAnalysis(
        analysis: TrackBarAnalysisResult?,
        fallbackVisibleTrack: TrackType?
    ): Pair<Map<TrackType, Double>, Double> {
        if (analysis != null && !analysis.isDiscarded && analysis.percentages.isNotEmpty()) {
            val known = linkedMapOf<TrackType, Double>()
            var unknownPct = 0.0
            for ((segType, pct) in analysis.percentages) {
                if (pct <= 0.5) continue
                val track = segType.toTrackTypeOrNull()
                if (track != null) {
                    known[track] = (known[track] ?: 0.0) + pct
                } else if (segType == TrackBarSegmentType.UNKNOWN) {
                    unknownPct += pct
                }
            }
            if (known.isNotEmpty()) {
                val knownSum = known.values.sum()
                // Normalize slight rounding drift if unknownPct == 0
                if (unknownPct <= 0.5 && knownSum > 0.0 && abs(knownSum - 100.0) > 0.5) {
                    val scaled = linkedMapOf<TrackType, Double>()
                    for ((t, p) in known) {
                        scaled[t] = (p / knownSum) * 100.0
                    }
                    return scaled to 0.0
                }
                val inferredUnknown = unknownPct.coerceAtLeast((100.0 - knownSum).coerceAtLeast(0.0))
                return known to inferredUnknown.coerceIn(0.0, 100.0)
            }
        }

        // Fallback when color bar wasn't calibrated or only OCR primary track is visible
        return if (fallbackVisibleTrack != null) {
            mapOf(fallbackVisibleTrack to 100.0) to 0.0
        } else {
            emptyMap<TrackType, Double>() to 100.0
        }
    }

    /**
     * Convenience wrapper taking [TrackBarAnalysisResult] directly.
     */
    fun predictFromBarAnalysis(
        analysis: TrackBarAnalysisResult?,
        fallbackVisibleTrack: TrackType?,
        history: List<RaceRound>,
        persistedTable: HiddenTrackTransitionTable? = null,
        maxScenarios: Int = 4
    ): HiddenTrackPredictionResult {
        val (visibleMap, unknownPct) = extractVisibleSegmentsFromAnalysis(analysis, fallbackVisibleTrack)
        val sortedHistory = history.sortedWith(compareBy({ it.timestampMillis }, { it.id }))
        val previousTracks = sortedHistory.lastOrNull()?.let { prev ->
            if (prev.segmentPercentages.isNotEmpty()) {
                prev.segmentPercentages.entries
                    .sortedByDescending { it.value }
                    .map { it.key }
            } else {
                listOf(prev.trackType)
            }
        } ?: emptyList()

        return predict(
            visibleSegments = visibleMap,
            unknownPercent = unknownPct,
            previousRoundTracks = previousTracks,
            history = sortedHistory,
            persistedTable = persistedTable,
            maxScenarios = maxScenarios
        )
    }

    /**
     * Main predictor mapping current visible segment % + previous round tracks + Room DB history
     * into weighted candidate [TrackScenario] objects ready for [WeightedSpeedEngine].
     */
    fun predict(
        visibleSegments: Map<TrackType, Double>,
        unknownPercent: Double = (100.0 - visibleSegments.values.sum()).coerceAtLeast(0.0),
        previousRoundTracks: List<TrackType> = emptyList(),
        history: List<RaceRound> = emptyList(),
        persistedTable: HiddenTrackTransitionTable? = null,
        maxScenarios: Int = 4
    ): HiddenTrackPredictionResult {
        val table = resolveEffectiveTable(history, persistedTable)
        val cleanedVisible = visibleSegments
            .filterValues { it > 0.5 }
            .toMutableMap()

        val clampedUnknown = unknownPercent.coerceIn(0.0, 100.0)
        val historyCount = maxOf(table.totalRoundsObserved, history.size)
        val usedSparsePrior = historyCount < SPARSE_HISTORY_THRESHOLD

        // Case 1: Essentially full track already known (< 6% unknown and at least 1 visible track)
        if (cleanedVisible.isNotEmpty() && clampedUnknown < 6.0) {
            val sumVisible = cleanedVisible.values.sum().coerceAtLeast(1.0)
            val fullMix = cleanedVisible.mapValues { (_, pct) -> pct / sumVisible }
            val label = formatMixScenarioName("Scenario A", fullMix)
            return HiddenTrackPredictionResult(
                visibleSegments = cleanedVisible,
                unknownPercent = clampedUnknown,
                scenarios = listOf(
                    TrackScenario(
                        name = label,
                        probability = 1.0,
                        trackMix = fullMix
                    )
                ),
                topHiddenCandidates = emptyList(),
                historyRoundCount = historyCount,
                usedSparsePrior = usedSparsePrior,
                dominantScenarioLabel = "$label (100%)"
            )
        }

        // Case 2: Nothing visible at all -> return previous-round Markov prior scenario
        if (cleanedVisible.isEmpty()) {
            val fallbackProbs = scoreCandidateTracks(
                excludedTracks = emptySet(),
                primaryVisibleTrack = null,
                primaryVisiblePct = 0.0,
                previousRoundTracks = previousRoundTracks,
                table = table,
                historyCount = historyCount
            )
            val topScenarios = fallbackProbs.take(maxScenarios).mapIndexed { idx, cand ->
                val tag = "Scenario ${'A' + idx}"
                val mix = mapOf(cand.hiddenTrack to 1.0)
                TrackScenario(
                    name = formatMixScenarioName(tag, mix),
                    probability = cand.probability,
                    trackMix = mix
                )
            }
            val normalizedScenarios = normalizeScenarioProbabilities(topScenarios)
            val topOne = normalizedScenarios.firstOrNull()
            return HiddenTrackPredictionResult(
                visibleSegments = emptyMap(),
                unknownPercent = 100.0,
                scenarios = normalizedScenarios,
                topHiddenCandidates = fallbackProbs,
                historyRoundCount = historyCount,
                usedSparsePrior = usedSparsePrior,
                dominantScenarioLabel = topOne?.let {
                    String.format(Locale.US, "%s (%d%%)", it.name, (it.probability * 100.0).roundToInt())
                } ?: "Prior Mix"
            )
        }

        // Case 3: Partial track revealed during betting + `clampedUnknown`% hidden behind `???`
        val primaryEntry = cleanedVisible.entries.maxByOrNull { it.value }!!
        val primaryVisibleTrack = primaryEntry.key
        val primaryVisiblePct = primaryEntry.value

        // Normalize visible portion to keep exact known shares when summing total mix to 1.0
        val rawVisibleSum = cleanedVisible.values.sum()
        val effectiveVisibleTotal = (100.0 - clampedUnknown).coerceIn(1.0, 99.0)
        val visibleFractionMap = cleanedVisible.mapValues { (_, pct) ->
            ((pct / rawVisibleSum.coerceAtLeast(1e-6)) * effectiveVisibleTotal) / 100.0
        }
        val unknownFraction = (clampedUnknown / 100.0).coerceIn(0.01, 0.99)

        val candidateTracks = scoreCandidateTracks(
            excludedTracks = cleanedVisible.keys,
            primaryVisibleTrack = primaryVisibleTrack,
            primaryVisiblePct = primaryVisiblePct,
            previousRoundTracks = previousRoundTracks,
            table = table,
            historyCount = historyCount
        )

        val rawScenarios = mutableListOf<TrackScenario>()

        // Check if historical full-mix templates exist for this (visibleTrack, percentBucket)
        val condKey = makeConditionalKey(primaryVisibleTrack, primaryVisiblePct)
        val templates = table.conditionalMixTemplates[condKey].orEmpty()
        if (historyCount >= 12 && templates.isNotEmpty()) {
            // Group templates into canonical 5%-rounded signatures preserving exact visible anchor
            val mergedTemplates = groupObservedTemplates(
                templates = templates,
                visibleFractions = visibleFractionMap,
                unknownFraction = unknownFraction
            )
            rawScenarios.addAll(mergedTemplates.take(maxScenarios - 1))
        }

        // Fill remaining scenario slots (or all when sparse) cleanly from ranked hidden tracks
        val scenarioLabels = mutableSetOf<String>()
        rawScenarios.forEach { scenarioLabels.add(mixSignature(it.trackMix)) }

        var rankCursor = 0
        for (cand in candidateTracks) {
            if (rawScenarios.size >= maxScenarios) break
            val mix = LinkedHashMap<TrackType, Double>(visibleFractionMap)
            mix[cand.hiddenTrack] = (mix[cand.hiddenTrack] ?: 0.0) + unknownFraction
            val sig = mixSignature(mix)
            if (scenarioLabels.add(sig)) {
                rawScenarios.add(
                    TrackScenario(
                        name = "",
                        probability = cand.probability,
                        trackMix = normalizeMix(mix)
                    )
                )
            }
            rankCursor++
        }

        // Also include 1 blended hidden split scenario (top-2 hidden tracks splitting the `???` zone 60/40)
        // when unknown% is large (>= 55%) and history has < 4 templates, mirroring multi-hidden Chamet rounds.
        if (rawScenarios.size < maxScenarios && clampedUnknown >= 55.0 && candidateTracks.size >= 2) {
            val h1 = candidateTracks[0]
            val h2 = candidateTracks[1]
            val splitMix = LinkedHashMap<TrackType, Double>(visibleFractionMap)
            splitMix[h1.hiddenTrack] = (splitMix[h1.hiddenTrack] ?: 0.0) + unknownFraction * 0.65
            splitMix[h2.hiddenTrack] = (splitMix[h2.hiddenTrack] ?: 0.0) + unknownFraction * 0.35
            val sig = mixSignature(splitMix)
            if (scenarioLabels.add(sig)) {
                val blendProb = ((h1.probability + h2.probability) * 0.35).coerceAtLeast(0.08)
                rawScenarios.add(
                    TrackScenario(
                        name = "",
                        probability = blendProb,
                        trackMix = normalizeMix(splitMix)
                    )
                )
            }
        }

        val sortedNormalized = normalizeScenarioProbabilities(
            rawScenarios.sortedByDescending { it.probability }.take(maxScenarios)
        ).mapIndexed { index, scenario ->
            val prefix = "Scenario ${'A' + index}"
            scenario.copy(name = formatMixScenarioName(prefix, scenario.trackMix))
        }

        val dominant = sortedNormalized.firstOrNull()
        val dominantLabel = if (dominant != null) {
            String.format(
                Locale.US,
                "%s (at %d%%)",
                dominant.name,
                (dominant.probability * 100.0).roundToInt()
            )
        } else {
            "No scenarios"
        }

        return HiddenTrackPredictionResult(
            visibleSegments = cleanedVisible,
            unknownPercent = clampedUnknown,
            scenarios = sortedNormalized,
            topHiddenCandidates = candidateTracks,
            historyRoundCount = historyCount,
            usedSparsePrior = usedSparsePrior,
            dominantScenarioLabel = dominantLabel
        )
    }

    /**
     * Builds a complete [HiddenTrackTransitionTable] chronologically from stored Room DB [RaceRound] logs.
     */
    fun buildTransitionTableFromHistory(historyOldestFirst: List<RaceRound>): HiddenTrackTransitionTable {
        if (historyOldestFirst.isEmpty()) return HiddenTrackTransitionTable()
        val sorted = historyOldestFirst.sortedWith(compareBy({ it.timestampMillis }, { it.id }))
        var table = HiddenTrackTransitionTable()
        var previousTracks: List<TrackType> = emptyList()

        val total = sorted.size
        for ((index, round) in sorted.withIndex()) {
            val age = (total - 1 - index).coerceAtLeast(0)
            val recencyWeight = Math.pow(RECENCY_DECAY_PER_ROUND, age.toDouble()).coerceAtLeast(0.15)
            val revealedMix = if (round.segmentPercentages.isNotEmpty()) {
                round.segmentPercentages
            } else {
                mapOf(round.trackType to 100.0)
            }
            // Synthesize visible betting clue if multiple segments existed so conditional tables populate during import/replay
            val visibleHint: Pair<TrackType, Double>? = if (revealedMix.size > 1) {
                val anchorEntry = revealedMix.entries.minByOrNull { it.value }!!
                anchorEntry.key to anchorEntry.value
            } else {
                null
            }
            table = recordObservation(
                table = table,
                revealedMixPercent = revealedMix,
                previousRoundTracks = previousTracks,
                visibleHint = visibleHint,
                observationWeight = recencyWeight
            )
            previousTracks = revealedMix.entries
                .sortedByDescending { it.value }
                .map { it.key }
        }
        return table
    }

    /**
     * Incrementally updates conditional frequency + Markov transitions with a ground-truth completed race.
     */
    fun recordObservation(
        table: HiddenTrackTransitionTable,
        revealedMixPercent: Map<TrackType, Double>,
        previousRoundTracks: List<TrackType>,
        visibleHint: Pair<TrackType, Double>? = null,
        observationWeight: Double = 1.0
    ): HiddenTrackTransitionTable {
        if (revealedMixPercent.isEmpty()) return table

        val cleanedMix = revealedMixPercent.filterValues { it > 0.5 }
        if (cleanedMix.isEmpty()) return table
        val totalSum = cleanedMix.values.sum().coerceAtLeast(1e-6)
        val normMix = cleanedMix.mapValues { (_, pct) -> (pct / totalSum) * 100.0 }

        val condMap = table.conditionalHiddenCounts.toMutableMap()
        val markovMap = table.markovTransitionCounts.toMutableMap()
        val globalMap = table.globalTrackCounts.toMutableMap()
        val templatesMap = table.conditionalMixTemplates.toMutableMap()

        // 1. Update global track counts weighted by segment fraction
        for ((track, pct) in normMix) {
            val fraction = (pct / 100.0).coerceIn(0.05, 1.0)
            globalMap[track] = (globalMap[track] ?: 0.0) + observationWeight * fraction
        }

        // 2. Update Order-1 Markov transition counts from previousRoundTracks -> revealed tracks
        if (previousRoundTracks.isNotEmpty()) {
            previousRoundTracks.take(2).forEachIndexed { idx, prevTrack ->
                val prevWeight = if (idx == 0) 1.0 else 0.45
                val targetCounts = (markovMap[prevTrack] ?: emptyMap()).toMutableMap()
                for ((nextTrack, pct) in normMix) {
                    val share = (pct / 100.0).coerceIn(0.05, 1.0)
                    targetCounts[nextTrack] = (targetCounts[nextTrack] ?: 0.0) +
                        observationWeight * prevWeight * share
                }
                markovMap[prevTrack] = targetCounts
            }
        }

        // 3. Update conditional counts:
        //    - If explicit visibleHint (visibleTrack, visiblePct) exists, update that exact key
        //    - Also update co-occurrence keys for each segment in multi-segment races so future reverse clues learn too!
        val anchorPairs = buildList {
            if (visibleHint != null) {
                add(visibleHint)
            }
            if (normMix.size > 1) {
                for ((t, pct) in normMix) {
                    if (visibleHint == null || visibleHint.first != t) {
                        add(t to pct)
                    }
                }
            }
        }

        for ((anchorTrack, anchorPct) in anchorPairs) {
            val condKey = makeConditionalKey(anchorTrack, anchorPct)
            val hiddenEntries = normMix.filterKeys { it != anchorTrack }
            if (hiddenEntries.isNotEmpty()) {
                val hiddenSum = hiddenEntries.values.sum().coerceAtLeast(1e-6)
                val targetHidden = (condMap[condKey] ?: emptyMap()).toMutableMap()
                for ((hiddenTrack, pct) in hiddenEntries) {
                    val hiddenShare = (pct / hiddenSum).coerceIn(0.05, 1.0)
                    targetHidden[hiddenTrack] = (targetHidden[hiddenTrack] ?: 0.0) +
                        observationWeight * hiddenShare
                }
                condMap[condKey] = targetHidden

                // Record full normalized mix template (as fractions 0..1)
                val fracMix = normMix.mapValues { (_, pct) -> (pct / 100.0) }
                val existingList = (templatesMap[condKey] ?: emptyList()).toMutableList()
                existingList.add(
                    HiddenTrackTransitionTable.RecordedMixSample(
                        mix = fracMix,
                        weight = observationWeight
                    )
                )
                templatesMap[condKey] = if (existingList.size > 24) {
                    existingList.takeLast(24)
                } else {
                    existingList
                }
            }
        }

        return HiddenTrackTransitionTable(
            totalRoundsObserved = table.totalRoundsObserved + 1,
            conditionalHiddenCounts = condMap,
            markovTransitionCounts = markovMap,
            globalTrackCounts = globalMap,
            conditionalMixTemplates = templatesMap
        )
    }

    private fun resolveEffectiveTable(
        history: List<RaceRound>,
        persistedTable: HiddenTrackTransitionTable?
    ): HiddenTrackTransitionTable {
        if (persistedTable != null && persistedTable.totalRoundsObserved >= history.size &&
            persistedTable.totalRoundsObserved > 0
        ) {
            return persistedTable
        }
        return if (history.isNotEmpty()) {
            buildTransitionTableFromHistory(history)
        } else {
            persistedTable ?: HiddenTrackTransitionTable()
        }
    }

    private fun scoreCandidateTracks(
        excludedTracks: Set<TrackType>,
        primaryVisibleTrack: TrackType?,
        primaryVisiblePct: Double,
        previousRoundTracks: List<TrackType>,
        table: HiddenTrackTransitionTable,
        historyCount: Int
    ): List<HiddenTrackCandidate> {
        val candidates = TrackType.entries.filter { it !in excludedTracks }
        if (candidates.isEmpty()) return emptyList()

        // Smooth history scaling factor: 0.0 at 0 rounds -> 1.0 at >= 30 rounds
        val historyConfidence = (historyCount.toDouble() / SPARSE_HISTORY_THRESHOLD.toDouble())
            .coerceIn(0.0, 1.0)

        // Prior distribution across remaining candidates (strictly > 0)
        val rawPrior = candidates.associateWith { t -> SMOOTH_TRACK_PRIORS[t] ?: 1.0 }
        val priorSum = rawPrior.values.sum().coerceAtLeast(1e-6)
        val priorDist = rawPrior.mapValues { (_, v) -> v / priorSum }

        // Conditional frequency distribution P(hidden | visibleTrack, visiblePercentBucket)
        val condDist = if (primaryVisibleTrack != null) {
            val exactKey = makeConditionalKey(primaryVisibleTrack, primaryVisiblePct)
            val exactCounts = table.conditionalHiddenCounts[exactKey].orEmpty()
            // Also pool across all buckets for the same visibleTrack as soft backoff
            val pooledVisibleCounts = mutableMapOf<TrackType, Double>()
            val prefix = "${primaryVisibleTrack.name}|"
            for ((key, map) in table.conditionalHiddenCounts) {
                if (key.startsWith(prefix)) {
                    for ((t, c) in map) {
                        pooledVisibleCounts[t] = (pooledVisibleCounts[t] ?: 0.0) + c
                    }
                }
            }
            val combinedCond = mutableMapOf<TrackType, Double>()
            for (t in candidates) {
                val cExact = exactCounts[t] ?: 0.0
                val cPool = pooledVisibleCounts[t] ?: 0.0
                combinedCond[t] = (cExact * 1.4) + (cPool * 0.45)
            }
            smoothNormalize(combinedCond, priorDist, laplaceAlpha = 2.0)
        } else {
            priorDist
        }

        // Order-1 Markov distribution P(nextTrack | previousRoundTracks)
        val markovRaw = mutableMapOf<TrackType, Double>()
        if (previousRoundTracks.isNotEmpty()) {
            previousRoundTracks.take(2).forEachIndexed { idx, prev ->
                val weight = if (idx == 0) 1.0 else 0.4
                val counts = table.markovTransitionCounts[prev].orEmpty()
                for (t in candidates) {
                    markovRaw[t] = (markovRaw[t] ?: 0.0) + (counts[t] ?: 0.0) * weight
                }
            }
        }
        val markovDist = if (markovRaw.values.sum() > 0.0) {
            smoothNormalize(markovRaw, priorDist, laplaceAlpha = 2.0)
        } else {
            priorDist
        }

        // Global observed prevalence distribution
        val globalRaw = candidates.associateWith { t -> table.globalTrackCounts[t] ?: 0.0 }
        val globalDist = if (globalRaw.values.sum() > 0.0) {
            smoothNormalize(globalRaw, priorDist, laplaceAlpha = 2.0)
        } else {
            priorDist
        }

        // Blend weights: under sparse history (<30 rounds), prior carries heavy smoothing weight;
        // once mature, conditional (55%) + Markov (30%) + global (15%) dominate.
        val condTotalSignal = if (primaryVisibleTrack != null) {
            val prefix = "${primaryVisibleTrack.name}|"
            table.conditionalHiddenCounts
                .filterKeys { it.startsWith(prefix) }
                .values
                .sumOf { it.values.sum() }
        } else {
            0.0
        }
        val condStrength = (condTotalSignal / 8.0).coerceIn(0.0, 1.0)
        val markovSignal = markovRaw.values.sum()
        val markovStrength = (markovSignal / 10.0).coerceIn(0.0, 1.0)

        val empiricalScores = candidates.associateWith { t ->
            val empiricalMix = (condDist.getValue(t) * (0.35 + 0.30 * condStrength)) +
                (markovDist.getValue(t) * (0.25 + 0.15 * markovStrength)) +
                (globalDist.getValue(t) * 0.20)
            // When history < 30 rounds, interpolate smoothly toward uniform-ish smooth prior
            val priorWeight = if (usedSparseBlendNeeded(historyCount)) {
                1.0 - (historyConfidence * 0.75)
            } else {
                0.08
            }
            ((1.0 - priorWeight) * empiricalMix) + (priorWeight * priorDist.getValue(t))
        }

        val scoreSum = empiricalScores.values.sum().coerceAtLeast(1e-9)
        return empiricalScores.entries
            .map { (track, score) ->
                HiddenTrackCandidate(
                    hiddenTrack = track,
                    probability = (score / scoreSum).coerceIn(0.0, 1.0)
                )
            }
            .sortedByDescending { it.probability }
    }

    private fun usedSparseBlendNeeded(historyCount: Int): Boolean =
        historyCount < SPARSE_HISTORY_THRESHOLD

    private fun smoothNormalize(
        counts: Map<TrackType, Double>,
        prior: Map<TrackType, Double>,
        laplaceAlpha: Double
    ): Map<TrackType, Double> {
        val raw = mutableMapOf<TrackType, Double>()
        for ((track, p) in prior) {
            raw[track] = (counts[track] ?: 0.0) + laplaceAlpha * p
        }
        val sum = raw.values.sum().coerceAtLeast(1e-9)
        return raw.mapValues { (_, v) -> v / sum }
    }

    private fun groupObservedTemplates(
        templates: List<HiddenTrackTransitionTable.RecordedMixSample>,
        visibleFractions: Map<TrackType, Double>,
        unknownFraction: Double
    ): List<TrackScenario> {
        val bucketed = linkedMapOf<String, Pair<Map<TrackType, Double>, Double>>()
        for (sample in templates) {
            // Re-anchor template hidden ratios onto current known visibleFractions + unknownFraction
            val hiddenPart = sample.mix.filterKeys { it !in visibleFractions }
            if (hiddenPart.isEmpty()) continue
            val hiddenSum = hiddenPart.values.sum().coerceAtLeast(1e-6)
            val adaptedMix = LinkedHashMap<TrackType, Double>(visibleFractions)
            for ((t, frac) in hiddenPart) {
                val share = (frac / hiddenSum) * unknownFraction
                if (share > 0.03) {
                    adaptedMix[t] = (adaptedMix[t] ?: 0.0) + share
                }
            }
            val norm = normalizeMix(adaptedMix)
            val sig = mixSignature(norm)
            val existing = bucketed[sig]
            if (existing == null) {
                bucketed[sig] = norm to sample.weight
            } else {
                bucketed[sig] = existing.first to (existing.second + sample.weight)
            }
        }
        val totalWeight = bucketed.values.sumOf { it.second }.coerceAtLeast(1e-6)
        return bucketed.values
            .sortedByDescending { it.second }
            .map { (mix, w) ->
                TrackScenario(
                    name = "",
                    probability = (w / totalWeight).coerceIn(0.01, 0.99),
                    trackMix = mix
                )
            }
    }

    private fun normalizeMix(mix: Map<TrackType, Double>): Map<TrackType, Double> {
        val positive = mix.filterValues { it > 0.0 }
        val sum = positive.values.sum().coerceAtLeast(1e-9)
        return positive.mapValues { (_, v) -> v / sum }
    }

    private fun normalizeScenarioProbabilities(scenarios: List<TrackScenario>): List<TrackScenario> {
        if (scenarios.isEmpty()) return emptyList()
        val sum = scenarios.sumOf { it.probability.coerceAtLeast(0.0) }.coerceAtLeast(1e-9)
        return scenarios.map { it.copy(probability = (it.probability.coerceAtLeast(0.0) / sum)) }
    }

    private fun mixSignature(mix: Map<TrackType, Double>): String {
        val norm = normalizeMix(mix)
        return norm.entries
            .filter { it.value >= 0.04 }
            .sortedBy { it.key.ordinal }
            .joinToString("|") { (t, frac) ->
                val bucketPct = ((frac * 20.0).roundToInt() * 5).coerceIn(5, 100)
                "${t.name}:$bucketPct"
            }
    }

    fun formatMixScenarioName(prefix: String, mix: Map<TrackType, Double>): String {
        val parts = normalizeMix(mix).entries
            .filter { it.value >= 0.03 }
            .sortedBy { it.key.ordinal }
            .map { (track, frac) ->
                val pct = (frac * 100.0).roundToInt().coerceIn(1, 100)
                val friendly = when (track) {
                    TrackType.DESS -> "Desert"
                    TrackType.DIRT -> "Dirt"
                    TrackType.HIGH -> "High"
                    TrackType.EXP -> "Exp"
                    TrackType.BUMPY -> "Bumpy"
                    TrackType.POT -> "Pot"
                }
                "$pct% $friendly"
            }
        val body = if (parts.isEmpty()) "Mixed" else parts.joinToString(" + ")
        return if (prefix.isBlank()) body else "$prefix: $body"
    }
}
