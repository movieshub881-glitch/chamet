package com.chamet.autologger.ocr

import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import kotlin.math.abs

data class OcrElement(
    val text: String,
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val height: Int get() = (bottom - top).coerceAtLeast(1)
}

data class OcrLine(
    val text: String,
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
    val elements: List<OcrElement> = emptyList()
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val height: Int get() = (bottom - top).coerceAtLeast(1)
}

data class OcrBlock(
    val text: String,
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
    val lines: List<OcrLine> = emptyList()
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val height: Int get() = (bottom - top).coerceAtLeast(1)
}

data class OcrDocument(
    val blocks: List<OcrBlock>,
    val frameWidth: Int = 1080,
    val frameHeight: Int = 1920
)

data class ParsedOcrFrame(
    val trackType: TrackType?,
    val trackSlot: Int?,
    val vehicles: List<VehicleType>,
    val winner: VehicleType?,
    val rawText: String,
    val debugSummary: String = "",
    val hasOutcomeBanner: Boolean = false,
    val outcomeAnchorTopY: Int? = null,
    val oddsByVehicle: Map<VehicleType, Double> = emptyMap(),
    val trackBarUnknownSpans: List<NormalizedXSpan> = emptyList(),
    val ocrContainsUnknownQuestionMarks: Boolean = false
) {
    val isCompleteRaceResult: Boolean
        get() = trackType != null && trackSlot in 1..3 && vehicles.size == 3 && winner != null
}

class RaceOcrParser {

    private data class SpatialElement(
        val text: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val blockIndex: Int,
        val lineIndex: Int
    ) {
        val centerX: Int get() = (left + right) / 2
        val centerY: Int get() = (top + bottom) / 2
        val height: Int get() = (bottom - top).coerceAtLeast(1)
    }

    private data class IndexedLine(
        val lineIndex: Int,
        val blockIndex: Int,
        val line: OcrLine
    )

    private data class TrackCandidate(
        val trackType: TrackType,
        val element: SpatialElement,
        val inlineSlot: Int?,
        val distance: Int,
        val similarity: Double
    )

    private data class VehicleHit(
        val vehicle: VehicleType,
        val element: SpatialElement,
        val distance: Int,
        val similarity: Double,
        val isCompound: Boolean = false
    )

    private data class WinnerAnchor(
        val lineInfo: IndexedLine,
        val tier: Int, // 1 = explicit Winner/Victory/1st, 2 = Outcome banner (YOU WIN / YOU LOSE), 3 = single word WIN/1ST
        val matchRange: IntRange
    )

    fun parse(
        document: OcrDocument,
        knownLineup: List<VehicleType> = emptyList()
    ): ParsedOcrFrame {
        if (document.blocks.isEmpty()) {
            return ParsedOcrFrame(null, null, emptyList(), null, "", "RAW: <empty>")
        }

        val sortedBlocks = document.blocks.sortedWith(
            compareBy<OcrBlock>({ it.top / ROW_BUCKET_PX }, { it.left })
        )

        val spatialElements = mutableListOf<SpatialElement>()
        val indexedLines = mutableListOf<IndexedLine>()
        var globalLineIdx = 0

        sortedBlocks.forEachIndexed { blockIdx, block ->
            val lines = block.lines.sortedWith(
                compareBy<OcrLine>({ it.top / ROW_BUCKET_PX }, { it.left })
            )
            lines.forEach { line ->
                val trimmed = line.text.trim()
                if (trimmed.isNotEmpty()) {
                    val cleanLine = line.copy(text = trimmed)
                    indexedLines.add(IndexedLine(globalLineIdx, blockIdx, cleanLine))
                    if (line.elements.isNotEmpty()) {
                        line.elements
                            .sortedWith(compareBy<OcrElement>({ it.top / 20 }, { it.left }))
                            .forEach { elem ->
                                val eText = elem.text.trim()
                                if (eText.isNotEmpty()) {
                                    spatialElements.add(
                                        SpatialElement(
                                            text = eText,
                                            left = elem.left,
                                            top = elem.top,
                                            right = elem.right,
                                            bottom = elem.bottom,
                                            blockIndex = blockIdx,
                                            lineIndex = globalLineIdx
                                        )
                                    )
                                }
                            }
                    } else {
                        val tokens = trimmed.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
                        val lineW = (line.right - line.left).coerceAtLeast(tokens.size * 20)
                        val stepW = (lineW / tokens.size.coerceAtLeast(1)).coerceAtLeast(1)
                        tokens.forEachIndexed { tokIdx, tok ->
                            val eLeft = line.left + tokIdx * stepW
                            spatialElements.add(
                                SpatialElement(
                                    text = tok,
                                    left = eLeft,
                                    top = line.top,
                                    right = eLeft + stepW,
                                    bottom = line.bottom,
                                    blockIndex = blockIdx,
                                    lineIndex = globalLineIdx
                                )
                            )
                        }
                    }
                    globalLineIdx++
                }
            }
        }

        val orderedElements = spatialElements.sortedWith(
            compareBy<SpatialElement>({ it.centerY / ROW_BUCKET_PX }, { it.centerX })
        )

        val rawText = indexedLines.joinToString("\n") { it.line.text }
        val mergedVehicleHits = buildCompoundAwareVehicleHits(orderedElements, indexedLines)

        val trackMatch = detectTrack(orderedElements, indexedLines)
        val slotMatch = detectSlot(
            trackMatch = trackMatch,
            elements = orderedElements,
            lines = indexedLines,
            frameWidth = document.frameWidth
        )

        // Prioritize the current frame's own 3-car lineup if all 3 vehicles are clearly visible on screen
        // so stale lineups from an earlier race never suppress the current race's winner.
        val allDistinctVehiclesInFrame = sortAndDedupeVehicles(mergedVehicleHits).map { it.vehicle }
        val activeLineupForValidation = when {
            allDistinctVehiclesInFrame.size == 3 -> allDistinctVehiclesInFrame.toSet()
            knownLineup.size == 3 -> knownLineup.toSet()
            else -> emptySet()
        }

        val winnerResult = detectWinner(
            vehicleHits = mergedVehicleHits,
            lines = indexedLines,
            allowedLineup = activeLineupForValidation,
            frameWidth = document.frameWidth,
            frameHeight = document.frameHeight
        )
        val winner = winnerResult.winner
        val winnerLineIndices = winnerResult.winnerLineIndices
        val winnerDiag = winnerResult.diagnostic

        val vehicleHits = selectTopVehicles(mergedVehicleHits, winnerLineIndices)
        val vehicles = vehicleHits.map { it.vehicle }
        val oddsByVehicle = extractOddsByVehicle(
            vehicleHits = vehicleHits,
            orderedVehicles = vehicles,
            elements = orderedElements,
            indexedLines = indexedLines,
            frameWidth = document.frameWidth,
            frameHeight = document.frameHeight
        )
        val (unknownSpans, hasQuestionMarks) = extractTrackBarUnknownSpans(
            elements = orderedElements,
            indexedLines = indexedLines,
            frameWidth = document.frameWidth,
            frameHeight = document.frameHeight
        )

        val debugSummary = buildString {
            append("Track=")
            append(trackMatch?.trackType?.name ?: "--")
            if (trackMatch != null) append("(d=${trackMatch.distance})")
            append(" Slot=")
            append(slotMatch ?: "--")
            append(" | Cars=")
            append(if (vehicles.isEmpty()) "--" else vehicles.joinToString(",") { it.name })
            if (oddsByVehicle.isNotEmpty()) {
                append(" | Odds=")
                append(vehicles.mapNotNull { car -> oddsByVehicle[car]?.let { "${car.name}:${it}x" } }.joinToString(","))
            }
            append(" | Win=")
            append(winner?.name ?: "--")
            if (winnerDiag.isNotBlank()) append(" [$winnerDiag]")
        }

        return ParsedOcrFrame(
            trackType = trackMatch?.trackType,
            trackSlot = slotMatch,
            vehicles = vehicles,
            winner = winner,
            rawText = rawText,
            debugSummary = debugSummary,
            hasOutcomeBanner = winnerResult.hasOutcomeBanner,
            outcomeAnchorTopY = winnerResult.outcomeAnchorTopY,
            oddsByVehicle = oddsByVehicle,
            trackBarUnknownSpans = unknownSpans,
            ocrContainsUnknownQuestionMarks = hasQuestionMarks
        )
    }

    fun parse(
        lines: List<OcrLine>,
        frameWidth: Int = 1080,
        frameHeight: Int = 1920,
        knownLineup: List<VehicleType> = emptyList()
    ): ParsedOcrFrame {
        if (lines.isEmpty()) {
            return ParsedOcrFrame(null, null, emptyList(), null, "", "RAW: <empty>")
        }
        val syntheticBlocks = lines.map { line ->
            OcrBlock(
                text = line.text,
                left = line.left,
                top = line.top,
                right = line.right,
                bottom = line.bottom,
                lines = listOf(line)
            )
        }
        return parse(
            document = OcrDocument(blocks = syntheticBlocks, frameWidth = frameWidth, frameHeight = frameHeight),
            knownLineup = knownLineup
        )
    }

    fun parseRawText(
        rawText: String,
        frameWidth: Int = 1080,
        frameHeight: Int = 1920,
        knownLineup: List<VehicleType> = emptyList()
    ): ParsedOcrFrame {
        val syntheticLines = rawText
            .lines()
            .mapIndexed { index, line ->
                OcrLine(
                    text = line,
                    left = 40,
                    top = index * 60,
                    right = 600,
                    bottom = index * 60 + 44
                )
            }
        return parse(
            lines = syntheticLines,
            frameWidth = frameWidth,
            frameHeight = frameHeight,
            knownLineup = knownLineup
        )
    }

    private fun buildCompoundAwareVehicleHits(
        elements: List<SpatialElement>,
        indexedLines: List<IndexedLine>
    ): List<VehicleHit> {
        val hits = mutableListOf<VehicleHit>()
        val consumedElementIndices = mutableSetOf<Int>()

        // 1. Check horizontal element pairs on the same line (e.g. "STOCK" + "CAR", "ST0CK" + "CAR")
        indexedLines.forEach { (lineIdx, _, _) ->
            val lineElemIndices = elements.indices
                .filter { elements[it].lineIndex == lineIdx }
                .sortedBy { elements[it].centerX }

            var i = 0
            while (i < lineElemIndices.size) {
                val idxA = lineElemIndices[i]
                if (idxA in consumedElementIndices) {
                    i++
                    continue
                }
                if (i + 1 < lineElemIndices.size) {
                    val idxB = lineElemIndices[i + 1]
                    val tokA = elements[idxA].text
                    val tokB = elements[idxB].text
                    val normB = FuzzyMatcher.sanitizeAlphaNumeric(tokB)

                    val combined = tokA + tokB
                    val compoundFuzzy = FuzzyMatcher.matchVehicle(combined)
                    val isExplicitCompoundPair = compoundFuzzy != null &&
                        compoundFuzzy.value in COMPOUND_SPECIFIC_VEHICLES &&
                        (normB == "CAR" || normB == "C4R" || normB == "TRUCK" || normB == "BIKE" || normB == "CYCLE")

                    if (isExplicitCompoundPair && compoundFuzzy != null) {
                        val mergedSpan = elements[idxA].copy(
                            text = "$tokA $tokB",
                            right = maxOf(elements[idxA].right, elements[idxB].right),
                            bottom = maxOf(elements[idxA].bottom, elements[idxB].bottom)
                        )
                        hits.add(
                            VehicleHit(
                                vehicle = compoundFuzzy.value,
                                element = mergedSpan,
                                distance = compoundFuzzy.distance,
                                similarity = compoundFuzzy.similarity,
                                isCompound = true
                            )
                        )
                        consumedElementIndices.add(idxA)
                        consumedElementIndices.add(idxB)
                        i += 2
                        continue
                    }
                }
                i++
            }
        }

        // 2. Check vertically wrapped compound pairs inside the same OcrBlock (e.g., "STOCK\nCAR")
        val blockGroups = indexedLines.groupBy { it.blockIndex }
        blockGroups.values.forEach { blockLines ->
            val sortedBlockLines = blockLines.sortedBy { it.line.top }
            for (k in 0 until sortedBlockLines.size - 1) {
                val lineA = sortedBlockLines[k]
                val lineB = sortedBlockLines[k + 1]
                val gap = lineB.line.top - lineA.line.bottom
                if (gap > lineA.line.height * 2.5) continue

                val elemsA = elements.indices.filter {
                    elements[it].lineIndex == lineA.lineIndex && it !in consumedElementIndices
                }
                val elemsB = elements.indices.filter {
                    elements[it].lineIndex == lineB.lineIndex && it !in consumedElementIndices
                }
                if (elemsA.size == 1 && elemsB.size == 1) {
                    val idxA = elemsA.first()
                    val idxB = elemsB.first()
                    val normB = FuzzyMatcher.sanitizeAlphaNumeric(elements[idxB].text)
                    val compoundFuzzy = FuzzyMatcher.matchVehicle(elements[idxA].text + elements[idxB].text)
                    if (compoundFuzzy != null &&
                        compoundFuzzy.value in COMPOUND_SPECIFIC_VEHICLES &&
                        (normB == "CAR" || normB == "C4R" || normB == "TRUCK")
                    ) {
                        val mergedSpan = elements[idxA].copy(
                            text = "${elements[idxA].text} ${elements[idxB].text}",
                            right = maxOf(elements[idxA].right, elements[idxB].right),
                            bottom = maxOf(elements[idxA].bottom, elements[idxB].bottom)
                        )
                        hits.add(
                            VehicleHit(
                                vehicle = compoundFuzzy.value,
                                element = mergedSpan,
                                distance = compoundFuzzy.distance,
                                similarity = compoundFuzzy.similarity,
                                isCompound = true
                            )
                        )
                        consumedElementIndices.add(idxA)
                        consumedElementIndices.add(idxB)
                    }
                }
            }
        }

        // 3. Match remaining individual elements using sanitized/prioritized longest-first FuzzyMatcher
        elements.forEachIndexed { index, elem ->
            if (index in consumedElementIndices) return@forEachIndexed

            val cleanElemText = FuzzyMatcher.stripStatusBannersAndNumbers(elem.text)
            if (cleanElemText.isEmpty()) return@forEachIndexed

            val prioritizedSpans = FuzzyMatcher.extractPrioritizedVehicles(cleanElemText)
            if (prioritizedSpans.isNotEmpty()) {
                prioritizedSpans.forEach { span ->
                    hits.add(
                        VehicleHit(
                            vehicle = span.value,
                            element = elem,
                            distance = 0,
                            similarity = 1.0,
                            isCompound = span.value in COMPOUND_SPECIFIC_VEHICLES
                        )
                    )
                }
                return@forEachIndexed
            }

            val fuzzy = FuzzyMatcher.matchVehicle(cleanElemText) ?: return@forEachIndexed
            hits.add(
                VehicleHit(
                    vehicle = fuzzy.value,
                    element = elem,
                    distance = fuzzy.distance,
                    similarity = fuzzy.similarity,
                    isCompound = fuzzy.value in COMPOUND_SPECIFIC_VEHICLES
                )
            )
        }

        return hits
    }

    private fun detectTrack(
        elements: List<SpatialElement>,
        lines: List<IndexedLine>
    ): TrackCandidate? {
        val candidates = mutableListOf<TrackCandidate>()

        for (elem in elements) {
            val rawUpper = elem.text.uppercase()
            val combinedMatch = COMBINED_TOKEN_DIGIT_REGEX.matchEntire(rawUpper)
            if (combinedMatch != null) {
                val wordPart = combinedMatch.groupValues[1]
                val digitPart = combinedMatch.groupValues[2].toIntOrNull()?.takeIf { it in 1..3 }
                val fuzzy = FuzzyMatcher.matchTrack(wordPart)
                if (fuzzy != null) {
                    candidates.add(
                        TrackCandidate(
                            trackType = fuzzy.value,
                            element = elem,
                            inlineSlot = digitPart,
                            distance = fuzzy.distance,
                            similarity = fuzzy.similarity
                        )
                    )
                    continue
                }
            }

            val fuzzy = FuzzyMatcher.matchTrack(rawUpper)
            if (fuzzy != null) {
                candidates.add(
                    TrackCandidate(
                        trackType = fuzzy.value,
                        element = elem,
                        inlineSlot = null,
                        distance = fuzzy.distance,
                        similarity = fuzzy.similarity
                    )
                )
            }
        }

        if (candidates.isEmpty()) {
            lines.forEach { (lineIdx, _, line) ->
                val spanMatch = FuzzyMatcher.extractPrioritizedTrack(line.text)
                if (spanMatch != null) {
                    val afterSpan = line.text.substring(spanMatch.endIndex).trim()
                    val trailingDigit = Regex("""^[-:#(\s]*([123])\b""").find(afterSpan)
                        ?.groupValues?.getOrNull(1)?.toIntOrNull()
                    val synthElem = elements.firstOrNull { it.lineIndex == lineIdx }
                        ?: SpatialElement(spanMatch.matchedText, line.left, line.top, line.right, line.bottom, 0, lineIdx)
                    candidates.add(
                        TrackCandidate(
                            trackType = spanMatch.value,
                            element = synthElem,
                            inlineSlot = trailingDigit,
                            distance = 0,
                            similarity = 1.0
                        )
                    )
                    return@forEach
                }

                val tokens = line.text.uppercase().split(TOKEN_SPLIT_REGEX).filter { it.isNotEmpty() }
                tokens.forEachIndexed { tokIdx, tok ->
                    val fuzzy = FuzzyMatcher.matchTrack(tok)
                    if (fuzzy != null) {
                        val nextDigit = tokens.getOrNull(tokIdx + 1)?.toIntOrNull()?.takeIf { it in 1..3 }
                        val synthElem = elements.firstOrNull { it.lineIndex == lineIdx }
                            ?: SpatialElement(tok, line.left, line.top, line.right, line.bottom, 0, lineIdx)
                        candidates.add(
                            TrackCandidate(
                                trackType = fuzzy.value,
                                element = synthElem,
                                inlineSlot = nextDigit,
                                distance = fuzzy.distance,
                                similarity = fuzzy.similarity
                            )
                        )
                    }
                }
            }
        }

        if (candidates.isEmpty()) return null

        return candidates.sortedWith(
            compareBy<TrackCandidate>(
                { it.distance },
                { if (it.inlineSlot != null) 0 else 1 },
                { -it.similarity },
                { it.element.centerY }
            )
        ).first()
    }

    private fun detectSlot(
        trackMatch: TrackCandidate?,
        elements: List<SpatialElement>,
        lines: List<IndexedLine>,
        frameWidth: Int
    ): Int? {
        trackMatch?.inlineSlot?.let { return it }

        for ((_, _, line) in lines) {
            val upper = line.text.uppercase()
            val explicit = EXPLICIT_SLOT_REGEX.find(upper)
            val slot = explicit?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (slot != null && slot in 1..3) return slot
        }

        if (trackMatch != null) {
            val anchor = trackMatch.element
            val maxDy = (anchor.height * 3.5).toInt().coerceAtLeast(140)
            val maxDx = (frameWidth * 0.42f).toInt().coerceAtLeast(280)

            var bestSlot: Pair<Int, Int>? = null
            for (elem in elements) {
                if (elem === anchor) continue
                val cleanToken = elem.text.trim().uppercase()
                val digitMatch = PURE_SLOT_TOKEN_REGEX.matchEntire(cleanToken)
                val slot = digitMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (slot != null && slot in 1..3) {
                    val dy = abs(elem.centerY - anchor.centerY)
                    val dx = abs(elem.centerX - anchor.centerX)
                    if (dy <= maxDy && dx <= maxDx) {
                        val scoreDist = dy * 2 + dx
                        if (bestSlot == null || scoreDist < bestSlot.first) {
                            bestSlot = scoreDist to slot
                        }
                    }
                }
            }
            if (bestSlot != null) return bestSlot.second

            if (frameWidth > 0 && anchor.left > 0 && anchor.right > anchor.left) {
                val ratio = anchor.centerX.toFloat() / frameWidth.toFloat()
                val elemWidthRatio = (anchor.right - anchor.left).toFloat() / frameWidth.toFloat()
                if (elemWidthRatio < 0.40f) {
                    return when {
                        ratio < 0.35f -> 1
                        ratio > 0.65f -> 3
                        else -> 2
                    }
                }
            }
        }

        return null
    }

    private data class WinnerDetectionResult(
        val winner: VehicleType?,
        val winnerLineIndices: Set<Int>,
        val diagnostic: String,
        val hasOutcomeBanner: Boolean = false,
        val outcomeAnchorTopY: Int? = null
    )

    private fun detectWinner(
        vehicleHits: List<VehicleHit>,
        lines: List<IndexedLine>,
        allowedLineup: Set<VehicleType>,
        frameWidth: Int,
        frameHeight: Int
    ): WinnerDetectionResult {
        val winnerLineIndices = mutableSetOf<Int>()
        val anchors = mutableListOf<WinnerAnchor>()

        lines.forEach { info ->
            val upper = JOINED_CAR_WON_ANCHOR_REGEX.replace(info.line.text.uppercase()) { m ->
                "${m.groupValues[1]} ${m.groupValues[2]}"
            }
            if (WIN_RATE_NOISE_REGEX.containsMatchIn(upper)) {
                return@forEach
            }

            val isPlayerBetSummaryLine = PLAYER_BET_SUMMARY_REGEX.containsMatchIn(upper)
            val tier1Match = TIER1_WINNER_REGEX.find(upper)
            if (tier1Match != null) {
                winnerLineIndices.add(info.lineIndex)
                anchors.add(WinnerAnchor(info, tier = 1, matchRange = tier1Match.range))
                return@forEach
            }

            if (isPlayerBetSummaryLine) {
                return@forEach
            }

            val tier2Match = TIER2_OUTCOME_REGEX.find(upper)
            if (tier2Match != null) {
                winnerLineIndices.add(info.lineIndex)
                anchors.add(WinnerAnchor(info, tier = 2, matchRange = tier2Match.range))
                return@forEach
            }

            val tier3Match = TIER3_FALLBACK_REGEX.find(upper)
            if (tier3Match != null) {
                winnerLineIndices.add(info.lineIndex)
                anchors.add(WinnerAnchor(info, tier = 3, matchRange = tier3Match.range))
            }
        }

        if (anchors.isEmpty()) {
            return WinnerDetectionResult(null, winnerLineIndices, "NoAnchor", hasOutcomeBanner = false, outcomeAnchorTopY = null)
        }

        val sortedAnchors = anchors.sortedWith(
            compareBy<WinnerAnchor>({ it.tier }, { it.lineInfo.line.top })
        )
        val preferredOutcomeTopY = (
            sortedAnchors.firstOrNull { it.tier == 2 }
                ?: sortedAnchors.maxByOrNull { it.lineInfo.line.top }
                ?: sortedAnchors.first()
            ).lineInfo.line.top

        // First try restricting strictly to active lineup; if zero matches are found (e.g. stale
        // lineup from a previous race), retry across all vehicle hits so valid popup winners aren't dropped.
        val lineupPasses = if (allowedLineup.isNotEmpty()) {
            listOf(allowedLineup, emptySet())
        } else {
            listOf(emptySet())
        }

        for ((passIdx, passAllowed) in lineupPasses.withIndex()) {
            val candidateHits = if (passAllowed.isNotEmpty()) {
                vehicleHits.filter { it.vehicle in passAllowed }
            } else {
                vehicleHits
            }

            // Pass A: Same-line extraction after stripping status banners and numbers
            for (anchor in sortedAnchors) {
                val info = anchor.lineInfo
                val keywordOffset = (anchor.matchRange.first + anchor.matchRange.last) / 2
                val keywordCenterX = if (info.line.text.isNotEmpty()) {
                    info.line.left + ((info.line.right - info.line.left) * keywordOffset) /
                        info.line.text.length.coerceAtLeast(1)
                } else {
                    info.line.centerX
                }

                val strippedResults = FuzzyMatcher.extractVehiclesFromWinnerZoneText(info.line.text)
                    .filter { passAllowed.isEmpty() || it.value in passAllowed }
                if (strippedResults.isNotEmpty()) {
                    val bestStripped = strippedResults.sortedWith(
                        compareBy<FuzzyMatchResult<VehicleType>>(
                            { it.distance },
                            { if (it.value == VehicleType.CAR) 1 else 0 }
                        )
                    ).first()
                    return WinnerDetectionResult(
                        winner = bestStripped.value,
                        winnerLineIndices = winnerLineIndices,
                        diagnostic = "T${anchor.tier}-Line(p$passIdx)",
                        hasOutcomeBanner = true,
                        outcomeAnchorTopY = preferredOutcomeTopY
                    )
                }

                val hitsOnLine = candidateHits
                    .filter { it.element.lineIndex == info.lineIndex }
                    .sortedWith(
                        compareBy<VehicleHit>(
                            { it.distance },
                            { if (it.vehicle == VehicleType.CAR) 1 else 0 },
                            { abs(it.element.centerX - keywordCenterX) }
                        )
                    )
                if (hitsOnLine.isNotEmpty()) {
                    return WinnerDetectionResult(
                        winner = hitsOnLine.first().vehicle,
                        winnerLineIndices = winnerLineIndices,
                        diagnostic = "T${anchor.tier}-Elem(p$passIdx)",
                        hasOutcomeBanner = true,
                        outcomeAnchorTopY = preferredOutcomeTopY
                    )
                }
            }

            // Pass B: Generous bidirectional 2D bounding-zone search (above, below, and beside anchor)
            val maxVerticalRadius = (frameHeight * 0.30f).toInt().coerceIn(280, 650)
            val maxHorizontalRadius = (frameWidth * 0.58f).toInt().coerceIn(380, 720)

            for (anchor in sortedAnchors) {
                val anchorLine = anchor.lineInfo.line
                val anchorBlock = anchor.lineInfo.blockIndex
                val verticalRadius = maxOf(anchorLine.height * 8, maxVerticalRadius)

                val zoneHits = candidateHits.mapNotNull { hit ->
                    if (hit.element.lineIndex == anchor.lineInfo.lineIndex) return@mapNotNull null
                    val hitLineText = lines.firstOrNull { it.lineIndex == hit.element.lineIndex }?.line?.text?.uppercase()
                    if (hitLineText != null && PLAYER_BET_SUMMARY_REGEX.containsMatchIn(hitLineText)) {
                        return@mapNotNull null
                    }

                    val dy = abs(hit.element.centerY - anchorLine.centerY)
                    val dx = abs(hit.element.centerX - anchorLine.centerX)
                    val sameBlock = hit.element.blockIndex == anchorBlock

                    if ((sameBlock && dy <= verticalRadius * 1.4) ||
                        (dy <= verticalRadius && dx <= maxHorizontalRadius)
                    ) {
                        val blockBonus = if (sameBlock) 0 else 1
                        val spatialDist = dy + dx / 2
                        ZoneMatchCandidate(hit, blockBonus, spatialDist)
                    } else {
                        null
                    }
                }

                if (zoneHits.isNotEmpty()) {
                    val best = zoneHits.sortedWith(
                        compareBy<ZoneMatchCandidate>(
                            { it.blockBonus },
                            { it.hit.distance },
                            { if (it.hit.isCompound) 0 else 1 },
                            { it.spatialDist }
                        )
                    ).first()
                    winnerLineIndices.add(best.hit.element.lineIndex)
                    return WinnerDetectionResult(
                        winner = best.hit.vehicle,
                        winnerLineIndices = winnerLineIndices,
                        diagnostic = "T${anchor.tier}-Zone(p$passIdx)",
                        hasOutcomeBanner = true,
                        outcomeAnchorTopY = preferredOutcomeTopY
                    )
                }

                val sanitizedLineMatches = lines
                    .filter { candidateInfo ->
                        if (candidateInfo.lineIndex == anchor.lineInfo.lineIndex) return@filter false
                        val upper = candidateInfo.line.text.uppercase()
                        if (PLAYER_BET_SUMMARY_REGEX.containsMatchIn(upper)) return@filter false
                        val dy = abs(candidateInfo.line.centerY - anchorLine.centerY)
                        val dx = abs(candidateInfo.line.centerX - anchorLine.centerX)
                        dy <= verticalRadius && dx <= maxHorizontalRadius
                    }
                    .flatMap { candidateInfo ->
                        val dy = abs(candidateInfo.line.centerY - anchorLine.centerY)
                        val dx = abs(candidateInfo.line.centerX - anchorLine.centerX)
                        val sameBlockBonus = if (candidateInfo.blockIndex == anchorBlock) 0 else 1
                        FuzzyMatcher.extractVehiclesFromWinnerZoneText(candidateInfo.line.text)
                            .filter { passAllowed.isEmpty() || it.value in passAllowed }
                            .map { match ->
                                Triple(sameBlockBonus, match.distance, (dy + dx / 2) to (candidateInfo.lineIndex to match.value))
                            }
                    }

                if (sanitizedLineMatches.isNotEmpty()) {
                    val best = sanitizedLineMatches.sortedWith(
                        compareBy<Triple<Int, Int, Pair<Int, Pair<Int, VehicleType>>>>(
                            { it.first },
                            { it.second },
                            { it.third.first }
                        )
                    ).first()
                    winnerLineIndices.add(best.third.second.first)
                    return WinnerDetectionResult(
                        winner = best.third.second.second,
                        winnerLineIndices = winnerLineIndices,
                        diagnostic = "T${anchor.tier}-San(p$passIdx)",
                        hasOutcomeBanner = true,
                        outcomeAnchorTopY = preferredOutcomeTopY
                    )
                }
            }
        }

        val diagMsg = "Anchors=${anchors.size},Allowed=${allowedLineup.size},Hits=${vehicleHits.size}"
        return WinnerDetectionResult(
            winner = null,
            winnerLineIndices = winnerLineIndices,
            diagnostic = diagMsg,
            hasOutcomeBanner = true,
            outcomeAnchorTopY = preferredOutcomeTopY
        )
    }

    private data class ZoneMatchCandidate(
        val hit: VehicleHit,
        val blockBonus: Int,
        val spatialDist: Int
    )

    private fun selectTopVehicles(
        allHits: List<VehicleHit>,
        excludedLineIndices: Set<Int>
    ): List<VehicleHit> {
        val primary = allHits.filter { it.element.lineIndex !in excludedLineIndices }
        val sortedPrimary = sortAndDedupeVehicles(primary)
        if (sortedPrimary.size >= 3) {
            return sortedPrimary.take(3)
        }
        return sortAndDedupeVehicles(allHits).take(3)
    }

    private fun sortAndDedupeVehicles(hits: List<VehicleHit>): List<VehicleHit> {
        if (hits.isEmpty()) return emptyList()
        val ySorted = hits.sortedBy { it.element.centerY }
        val rowClusters = mutableListOf<MutableList<VehicleHit>>()
        for (hit in ySorted) {
            val currentRow = rowClusters.lastOrNull()
            if (currentRow == null) {
                rowClusters.add(mutableListOf(hit))
            } else {
                val anchorY = currentRow.first().element.centerY
                val rowTol = maxOf(
                    ROW_BUCKET_PX,
                    currentRow.first().element.height * 2,
                    hit.element.height * 2
                )
                if (abs(hit.element.centerY - anchorY) <= rowTol) {
                    currentRow.add(hit)
                } else {
                    rowClusters.add(mutableListOf(hit))
                }
            }
        }

        val sorted = rowClusters.flatMap { cluster ->
            cluster.sortedWith(
                compareBy<VehicleHit>(
                    { it.element.centerX },
                    { it.distance }
                )
            )
        }
        val seen = LinkedHashSet<VehicleType>()
        val result = mutableListOf<VehicleHit>()
        for (hit in sorted) {
            if (seen.add(hit.vehicle)) {
                result.add(hit)
                if (result.size == 3) break
            }
        }
        return result
    }

    private data class OddsTokenCandidate(
        val value: Double,
        val centerX: Int,
        val centerY: Int,
        val lineIndex: Int,
        val isExplicitMultiplier: Boolean
    )

    private fun extractOddsByVehicle(
        vehicleHits: List<VehicleHit>,
        orderedVehicles: List<VehicleType>,
        elements: List<SpatialElement>,
        indexedLines: List<IndexedLine>,
        frameWidth: Int,
        frameHeight: Int
    ): Map<VehicleType, Double> {
        if (orderedVehicles.isEmpty() || indexedLines.isEmpty()) return emptyMap()

        val excludedLineIndices = indexedLines.mapNotNull { info ->
            val u = info.line.text.uppercase()
            val excluded = WIN_RATE_NOISE_REGEX.containsMatchIn(u) ||
                PLAYER_BET_SUMMARY_REGEX.containsMatchIn(u) ||
                TIER1_WINNER_REGEX.containsMatchIn(u) ||
                TIER2_OUTCOME_REGEX.containsMatchIn(u) ||
                u.contains('%') ||
                COUNTDOWN_NOISE_REGEX.containsMatchIn(u)
            if (excluded) info.lineIndex else null
        }.toSet()

        val headerCutoffY = if (frameHeight >= 400) (frameHeight * 0.14f).toInt() else -1
        val candidates = mutableListOf<OddsTokenCandidate>()

        for (elem in elements) {
            if (elem.lineIndex in excludedLineIndices) continue
            if (headerCutoffY >= 0 && elem.top < headerCutoffY) continue
            val token = elem.text.trim()
            if (token.isEmpty() || token.contains('%') || token.contains(':')) continue

            val explicitMatch = EXPLICIT_ODDS_REGEX.find(token)
            val decimalMatch = if (explicitMatch == null) DECIMAL_ODDS_REGEX.find(token) else null
            val rawNumStr = explicitMatch?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
                ?: decimalMatch?.groupValues?.getOrNull(1)
                ?: continue
            val parsed = rawNumStr.toDoubleOrNull() ?: continue
            if (parsed < 1.05 || parsed > 25.0) continue

            candidates.add(
                OddsTokenCandidate(
                    value = parsed,
                    centerX = elem.centerX,
                    centerY = elem.centerY,
                    lineIndex = elem.lineIndex,
                    isExplicitMultiplier = explicitMatch != null
                )
            )
        }

        if (candidates.isEmpty()) return emptyMap()

        val out = linkedMapOf<VehicleType, Double>()
        val usedCandIndices = mutableSetOf<Int>()

        // Strategy 1: Spatial X/Y proximity when vehicle cards occupy distinct horizontal columns
        val hasDistinctColumns = vehicleHits.size >= 2 &&
            (vehicleHits.maxOf { it.element.centerX } - vehicleHits.minOf { it.element.centerX }) >= 40
        if (hasDistinctColumns) {
            val maxHorizDist = maxOf(130, frameWidth / 3)
            val minTopOffset = (frameHeight * 0.12f).toInt().coerceAtLeast(80)
            val maxBottomOffset = (frameHeight * 0.42f).toInt().coerceAtLeast(220)

            for (hit in vehicleHits) {
                var bestIdx = -1
                var bestScore = Double.MAX_VALUE
                candidates.forEachIndexed { idx, cand ->
                    if (idx in usedCandIndices) return@forEachIndexed
                    val dx = abs(cand.centerX - hit.element.centerX)
                    val dy = cand.centerY - hit.element.centerY
                    if (dx <= maxHorizDist && dy >= -minTopOffset && dy <= maxBottomOffset) {
                        val explicitBonus = if (cand.isExplicitMultiplier) 0.0 else 45.0
                        val score = dx.toDouble() + abs(dy) * 0.25 + explicitBonus
                        if (score < bestScore) {
                            bestScore = score
                            bestIdx = idx
                        }
                    }
                }
                if (bestIdx >= 0) {
                    usedCandIndices.add(bestIdx)
                    out[hit.vehicle] = candidates[bestIdx].value
                }
            }
        }

        // Strategy 2: Positional left-to-right assignment when synthetic / stacked OCR lines provide 3 ordered odds
        if (out.size < orderedVehicles.size && orderedVehicles.size == 3) {
            val preferredPool = candidates.filter { it.isExplicitMultiplier }
                .ifEmpty { candidates }
            // Check for a row cluster of size 3, else ordered distinct candidates
            val groupedByRow = preferredPool.groupBy { it.centerY / ROW_BUCKET_PX }
                .values
                .firstOrNull { it.size == 3 }
                ?.sortedBy { it.centerX }
                ?: preferredPool.sortedWith(compareBy({ it.lineIndex }, { it.centerX })).takeIf { it.size == 3 }

            if (groupedByRow != null && groupedByRow.size == 3) {
                orderedVehicles.forEachIndexed { idx, vehicle ->
                    out.putIfAbsent(vehicle, groupedByRow[idx].value)
                }
            }
        }

        return out
    }

    private fun extractTrackBarUnknownSpans(
        elements: List<SpatialElement>,
        indexedLines: List<IndexedLine>,
        frameWidth: Int,
        frameHeight: Int
    ): Pair<List<NormalizedXSpan>, Boolean> {
        val safeW = frameWidth.coerceAtLeast(1).toFloat()
        val topBandLimit = if (frameHeight >= 400) (frameHeight * 0.45f).toInt() else Int.MAX_VALUE
        val spans = mutableListOf<NormalizedXSpan>()
        var hasQuestionMarks = false

        for (elem in elements) {
            if (UNKNOWN_QMARK_REGEX.containsMatchIn(elem.text) ||
                (elem.text.contains('?') && elem.top <= topBandLimit && elem.text.count { it == '?' } >= 1)
            ) {
                if (elem.text.count { it == '?' } >= 2) {
                    hasQuestionMarks = true
                    val startX = (elem.left.toFloat() / safeW).coerceIn(0f, 1f)
                    val endX = (elem.right.toFloat() / safeW).coerceIn(0f, 1f)
                    if (endX - startX > 0.01f) {
                        spans.add(NormalizedXSpan(startFraction = startX, endFraction = endX))
                    }
                }
            }
        }

        if (!hasQuestionMarks) {
            for (info in indexedLines) {
                if (info.line.top <= topBandLimit && UNKNOWN_QMARK_REGEX.containsMatchIn(info.line.text)) {
                    hasQuestionMarks = true
                    val startX = (info.line.left.toFloat() / safeW).coerceIn(0f, 1f)
                    val endX = (info.line.right.toFloat() / safeW).coerceIn(0f, 1f)
                    if (endX - startX > 0.01f) {
                        spans.add(NormalizedXSpan(startFraction = startX, endFraction = endX))
                    }
                }
            }
        }

        return spans to hasQuestionMarks
    }

    companion object {
        private const val ROW_BUCKET_PX = 48
        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val TOKEN_SPLIT_REGEX = Regex("""[\s:,\-|/]+""")

        private val COMPOUND_SPECIFIC_VEHICLES = setOf(
            VehicleType.STOCK,
            VehicleType.SPORT,
            VehicleType.SUPER,
            VehicleType.MONSTER,
            VehicleType.MOTOR
        )

        private val COMBINED_TOKEN_DIGIT_REGEX =
            Regex("""^([A-Z0-9$!|@]{3,12})[-:#(\[]*([123])[)\]]*$""")

        private val EXPLICIT_SLOT_REGEX =
            Regex("""\b(?:SLOT|TRACK|LANE|MAP|STAGE|NO\.?|S)\s*[:#-]?\s*([123])\b""")

        private val PURE_SLOT_TOKEN_REGEX =
            Regex("""^[#(\[]*([123])[)\].:]*$""")

        private val JOINED_CAR_WON_ANCHOR_REGEX =
            Regex("""\b(MONSTER|SPORTS?CAR|SUPERCAR|STOCKCAR|SUPER|SPORT|STOCK|MOTOR|ATV|ORV|SUV|CAR)(W[O0]N|W[I1L]N[S5]?)\b""")

        // Tier 1: Explicit race winner banners
        private val TIER1_WINNER_REGEX =
            Regex("""\b(W[I1L]NNER|CHAMP[I1L][O0]N|V[I1L]CT[O0]RY|1ST\s+PLAC[E3]|N[O0]\.?\s*1|F[I1L]R[S5]T|W[I1L]N[S5])\b""")

        // Tier 2: Player win/loss outcome banners ("YOU WIN", "YOU LOSE", "CONGRATULATIONS", etc.)
        private val TIER2_OUTCOME_REGEX =
            Regex("""\b((?:[YV][O0Q]?U|U)\s*W[I1L][NM][S5]?|(?:[YV][O0Q]?U|U)\s*W[O0]N|(?:[YV][O0Q]?U|U)\s*L[O0][S5][E3]|C[O0]NGRATULAT[I1L][O0]N[S5]?|C[O0]NGRAT[S5]?|D[E3]F[E3]AT|TRY\s*AGA[I1L]N)\b""")

        // Tier 3: Standalone single-word & countdown fallbacks (e.g. "SUV won, Next 3 s", "Reward")
        private val TIER3_FALLBACK_REGEX =
            Regex("""\b(1ST|W[O0]N|L[O0][S5][E3]|L[O0][S5]T|W[I1L]N|CLA[I1L]M|R[E3][WV]ARD[S5]?|N[E3]XT\s*\d+\s*S)\b""")

        // Only exclude explicit player-bet summary lines from being treated as winner indicators;
        // do NOT discard lines containing bare "BET" if they also carry a winner/outcome banner.
        private val PLAYER_BET_SUMMARY_REGEX =
            Regex("""\b(MY\s+BET|YOUR\s+BET|TOTAL\s+BET|BET\s+AMOUNT|PLACED\s+BET|BET\s+ON)\b""")

        private val WIN_RATE_NOISE_REGEX =
            Regex("""\bWIN\s*(?:RATE|%|PROB)\b""")

        private val COUNTDOWN_NOISE_REGEX =
            Regex("""\b(?:NEXT\s*\d+\s*S|\d+\s*SEC(?:S)?|TIMER)\b""")

        private val EXPLICIT_ODDS_REGEX =
            Regex("""^(?:[xX×*]\s*(\d+(?:\.\d{1,2})?)|(\d+(?:\.\d{1,2})?)\s*[xX×])$""")

        private val DECIMAL_ODDS_REGEX =
            Regex("""^(\d{1,2}\.\d{1,2})$""")

        private val UNKNOWN_QMARK_REGEX =
            Regex("""\?\s*\?(?:\s*\?)*""")
    }
}
