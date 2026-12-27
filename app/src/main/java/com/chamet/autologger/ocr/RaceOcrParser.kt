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
    val debugSummary: String = ""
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

    fun parse(document: OcrDocument): ParsedOcrFrame {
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

        // Pre-merge compound vehicles (e.g., "STOCK" + "CAR", "SPORTS" + "CAR", "SUPER" + "CAR",
        // "MONSTER" + "TRUCK") across same-line elements AND wrapped lines inside the same block
        // so "CAR" inside "STOCK CAR" is consumed once and never triggers a false "CAR" match.
        val mergedVehicleHits = buildCompoundAwareVehicleHits(orderedElements, indexedLines)

        val trackMatch = detectTrack(orderedElements, indexedLines)
        val slotMatch = detectSlot(
            trackMatch = trackMatch,
            elements = orderedElements,
            lines = indexedLines,
            frameWidth = document.frameWidth
        )
        val (winner, winnerLineIndices) = detectWinner(mergedVehicleHits, indexedLines)
        val vehicleHits = selectTopVehicles(mergedVehicleHits, winnerLineIndices)

        val vehicles = vehicleHits.map { it.vehicle }

        val debugSummary = buildString {
            append("Track=")
            append(trackMatch?.trackType?.name ?: "--")
            if (trackMatch != null) append("(d=${trackMatch.distance})")
            append(" Slot=")
            append(slotMatch ?: "--")
            append(" | Cars=")
            append(if (vehicles.isEmpty()) "--" else vehicles.joinToString(",") { it.name })
            if (winner != null) append(" | Win=${winner.name}")
        }

        return ParsedOcrFrame(
            trackType = trackMatch?.trackType,
            trackSlot = slotMatch,
            vehicles = vehicles,
            winner = winner,
            rawText = rawText,
            debugSummary = debugSummary
        )
    }

    fun parse(lines: List<OcrLine>, frameWidth: Int = 1080, frameHeight: Int = 1920): ParsedOcrFrame {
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
        return parse(OcrDocument(blocks = syntheticBlocks, frameWidth = frameWidth, frameHeight = frameHeight))
    }

    fun parseRawText(rawText: String, frameWidth: Int = 1080, frameHeight: Int = 1920): ParsedOcrFrame {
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
        return parse(syntheticLines, frameWidth = frameWidth, frameHeight = frameHeight)
    }

    /**
     * Builds compound-aware VehicleHit entries across all elements while ensuring that
     * secondary qualifier tokens ("CAR", "TRUCK", "BIKE", "CYCLE") inside "STOCK CAR",
     * "SPORTS CAR", "SUPER CAR", or "MONSTER TRUCK" are consumed and never double-matched as CAR.
     */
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
                            text = "${tokA} ${tokB}",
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

        // 3. Match remaining individual elements using longest-first FuzzyMatcher
        elements.forEachIndexed { index, elem ->
            if (index in consumedElementIndices) return@forEachIndexed

            // If element text itself contains multiple words (e.g. unsplit "STOCK CAR"),
            // run priority span extraction first so "CAR" never leaks out.
            val prioritizedSpans = FuzzyMatcher.extractPrioritizedVehicles(elem.text)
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

            val fuzzy = FuzzyMatcher.matchVehicle(elem.text) ?: return@forEachIndexed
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

        // 1. Inspect individual spatial elements (handles merged "HIGH-2", "0IRT3", "HlGH", etc.)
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

        // 2. Fallback: look at full lines using strict word-boundary track priority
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

    private fun detectWinner(
        vehicleHits: List<VehicleHit>,
        lines: List<IndexedLine>
    ): Pair<VehicleType?, Set<Int>> {
        val winnerLineIndices = mutableSetOf<Int>()

        // 1. Same-line winner keyword + prioritized/compound-merged vehicle
        lines.forEach { (lineIdx, _, line) ->
            val upper = line.text.uppercase()
            val winMatch = WINNER_KEYWORD_REGEX.find(upper) ?: return@forEach
            winnerLineIndices.add(lineIdx)

            val keywordOffset = (winMatch.range.first + winMatch.range.last) / 2
            val keywordCenterX = if (line.text.isNotEmpty()) {
                line.left + ((line.right - line.left) * keywordOffset) / line.text.length.coerceAtLeast(1)
            } else {
                line.centerX
            }

            // Priority check 1: Strict prioritized spans on the raw line ("STOCK CAR WINS!", "WINNER: STOCK CAR")
            val spanMatches = FuzzyMatcher.extractPrioritizedVehicles(line.text)
            if (spanMatches.isNotEmpty()) {
                val closestSpan = spanMatches.minByOrNull { abs((it.startIndex + it.endIndex) / 2 - keywordOffset) }
                if (closestSpan != null) {
                    return closestSpan.value to winnerLineIndices
                }
            }

            // Priority check 2: Compound-merged hits on this line (handles noisy tokens like "ST0CK CAR")
            val hitsOnLine = vehicleHits.filter { it.element.lineIndex == lineIdx }
            if (hitsOnLine.isNotEmpty()) {
                val best = hitsOnLine.sortedWith(
                    compareBy<VehicleHit>(
                        { it.distance },
                        { if (it.vehicle == VehicleType.CAR) 1 else 0 },
                        { abs(it.element.centerX - keywordCenterX) }
                    )
                ).first()
                return best.vehicle to winnerLineIndices
            }
        }

        // 2. Multi-line winner banner ("WINNER" above "STOCK CAR" / "ORV")
        lines.forEach { (lineIdx, _, line) ->
            val upper = line.text.uppercase()
            if (!WINNER_KEYWORD_REGEX.containsMatchIn(upper)) return@forEach
            winnerLineIndices.add(lineIdx)

            val maxVerticalGap = (line.height * 4.5).toInt().coerceAtLeast(220)
            var bestHit: Triple<Int, Int, VehicleHit>? = null // (distance, spatialDist, hit)

            for (hit in vehicleHits) {
                if (hit.element.lineIndex == lineIdx) continue
                val dy = hit.element.centerY - line.centerY
                val dx = abs(hit.element.centerX - line.centerX)
                if (dy in -45..maxVerticalGap && dx <= 380) {
                    val spatialDist = abs(dy) + dx / 2
                    val current = bestHit
                    val isBetter = current == null ||
                        hit.distance < current.first ||
                        (hit.distance == current.first && hit.isCompound && !current.third.isCompound) ||
                        (hit.distance == current.first && spatialDist < current.second)
                    if (isBetter) {
                        bestHit = Triple(hit.distance, spatialDist, hit)
                    }
                }
            }

            if (bestHit != null) {
                winnerLineIndices.add(bestHit.third.element.lineIndex)
                return bestHit.third.vehicle to winnerLineIndices
            }
        }

        return null to winnerLineIndices
    }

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
        val sorted = hits.sortedWith(
            compareBy<VehicleHit>(
                { it.element.centerY / ROW_BUCKET_PX },
                { it.element.centerX },
                { it.distance }
            )
        )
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

        private val WINNER_KEYWORD_REGEX =
            Regex("""\b(WIN(?:NER|S|NING)?|WON|CHAMPION|VICTORY|1ST|NO\.?\s*1|FIRST)\b""")
    }
}
