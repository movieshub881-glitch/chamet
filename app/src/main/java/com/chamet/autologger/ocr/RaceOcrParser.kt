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
        val similarity: Double
    )

    fun parse(document: OcrDocument): ParsedOcrFrame {
        if (document.blocks.isEmpty()) {
            return ParsedOcrFrame(null, null, emptyList(), null, "", "RAW: <empty>")
        }

        val sortedBlocks = document.blocks.sortedWith(
            compareBy<OcrBlock>({ it.top / ROW_BUCKET_PX }, { it.left })
        )

        val spatialElements = mutableListOf<SpatialElement>()
        val spatialLines = mutableListOf<OcrLine>()
        var globalLineIdx = 0

        sortedBlocks.forEachIndexed { blockIdx, block ->
            val lines = block.lines.sortedWith(
                compareBy<OcrLine>({ it.top / ROW_BUCKET_PX }, { it.left })
            )
            lines.forEach { line ->
                val trimmed = line.text.trim()
                if (trimmed.isNotEmpty()) {
                    spatialLines.add(line.copy(text = trimmed))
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
                        // Synthesize per-token spatial boxes when caller only supplied OcrLine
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

        // Global reading sort: Y top-to-bottom (row-clustered) then X left-to-right
        val orderedElements = spatialElements.sortedWith(
            compareBy<SpatialElement>({ it.centerY / ROW_BUCKET_PX }, { it.centerX })
        )

        val rawText = spatialLines.joinToString("\n") { it.text }

        val trackMatch = detectTrack(orderedElements, spatialLines)
        val slotMatch = detectSlot(
            trackMatch = trackMatch,
            elements = orderedElements,
            lines = spatialLines,
            frameWidth = document.frameWidth
        )
        val (winner, winnerLineIndices) = detectWinner(orderedElements, spatialLines)
        val vehicleHits = detectVehicles(
            elements = orderedElements,
            lines = spatialLines,
            excludedLineIndices = winnerLineIndices
        )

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

    private fun detectTrack(
        elements: List<SpatialElement>,
        lines: List<OcrLine>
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

        // 2. Fallback: look at full lines for patterns like "TRACK: HIGH 2" or "HIGH - 2"
        if (candidates.isEmpty()) {
            lines.forEachIndexed { lineIdx, line ->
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

        // Prefer exact match (distance 0), then explicit inline slot, then highest similarity, then top-most Y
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
        lines: List<OcrLine>,
        frameWidth: Int
    ): Int? {
        // 1. Directly attached digit on track token (e.g. "HIGH-2", "DIRT3")
        trackMatch?.inlineSlot?.let { return it }

        // 2. Explicit labeled slot on any line ("SLOT 2", "TRACK: 3", "LANE #1", "S2")
        for (line in lines) {
            val upper = line.text.uppercase()
            val explicit = EXPLICIT_SLOT_REGEX.find(upper)
            val slot = explicit?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (slot != null && slot in 1..3) return slot
        }

        // 3. Nearest standalone slot digit element ("1", "2", "3", "#2") in spatial proximity to track element
        if (trackMatch != null) {
            val anchor = trackMatch.element
            val maxDy = (anchor.height * 3.5).toInt().coerceAtLeast(140)
            val maxDx = (frameWidth * 0.42f).toInt().coerceAtLeast(280)

            var bestSlot: Pair<Int, Int>? = null // (spatial distance, slot)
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

            // 4. Spatial horizontal column inference when element bounding box clearly sits
            // in the left/center/right third of a multi-column layout (not centered header).
            if (frameWidth > 0 && anchor.left > 0 && anchor.right > anchor.left) {
                val ratio = anchor.centerX.toFloat() / frameWidth.toFloat()
                // Only infer left(1) / right(3) / center(2) when element width is compact (<45% of screen)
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
        elements: List<SpatialElement>,
        lines: List<OcrLine>
    ): Pair<VehicleType?, Set<Int>> {
        val winnerLineIndices = mutableSetOf<Int>()

        // 1. Same-line winner keyword + vehicle (using fuzzy matching on nearby tokens)
        lines.forEachIndexed { lineIdx, line ->
            val upper = line.text.uppercase()
            val winMatch = WINNER_KEYWORD_REGEX.find(upper) ?: return@forEachIndexed
            winnerLineIndices.add(lineIdx)

            val lineElems = elements.filter { it.lineIndex == lineIdx }
            val keywordOffset = (winMatch.range.first + winMatch.range.last) / 2
            val keywordCenterX = if (line.text.isNotEmpty()) {
                line.left + ((line.right - line.left) * keywordOffset) / line.text.length.coerceAtLeast(1)
            } else {
                line.centerX
            }

            // Try matching compound 2-word vehicle names first (e.g. "SPORTS CAR")
            val candidatesOnLine = mutableListOf<Pair<Int, FuzzyMatchResult<VehicleType>>>()
            lineElems.forEach { elem ->
                val fuzzy = FuzzyMatcher.matchVehicle(elem.text)
                if (fuzzy != null) {
                    candidatesOnLine.add(abs(elem.centerX - keywordCenterX) to fuzzy)
                }
            }

            if (candidatesOnLine.isNotEmpty()) {
                val best = candidatesOnLine.sortedWith(
                    compareBy<Pair<Int, FuzzyMatchResult<VehicleType>>>(
                        { it.second.distance },
                        { it.first }
                    )
                ).first()
                return best.second.value to winnerLineIndices
            }
        }

        // 2. Multi-line winner banner ("WINNER" block above or adjacent to vehicle label)
        lines.forEachIndexed { lineIdx, line ->
            val upper = line.text.uppercase()
            if (!WINNER_KEYWORD_REGEX.containsMatchIn(upper)) return@forEachIndexed
            winnerLineIndices.add(lineIdx)

            val maxVerticalGap = (line.height * 4.5).toInt().coerceAtLeast(200)
            var bestMatch: Triple<Int, Int, VehicleType>? = null // (fuzzyDist, spatialDist, vehicle)

            for (elem in elements) {
                if (elem.lineIndex == lineIdx) continue
                val dy = elem.centerY - line.centerY
                val dx = abs(elem.centerX - line.centerX)
                if (dy in -45..maxVerticalGap && dx <= 380) {
                    val fuzzy = FuzzyMatcher.matchVehicle(elem.text)
                    if (fuzzy != null) {
                        val spatialDist = abs(dy) + dx / 2
                        if (bestMatch == null ||
                            fuzzy.distance < bestMatch.first ||
                            (fuzzy.distance == bestMatch.first && spatialDist < bestMatch.second)
                        ) {
                            bestMatch = Triple(fuzzy.distance, spatialDist, fuzzy.value)
                            winnerLineIndices.add(elem.lineIndex)
                        }
                    }
                }
            }

            if (bestMatch != null) {
                return bestMatch.third to winnerLineIndices
            }
        }

        return null to winnerLineIndices
    }

    private fun detectVehicles(
        elements: List<SpatialElement>,
        lines: List<OcrLine>,
        excludedLineIndices: Set<Int>
    ): List<VehicleHit> {
        val primary = collectVehicleHits(elements, lines, excludedLineIndices)
        val sortedPrimary = sortAndDedupeVehicles(primary)
        if (sortedPrimary.size >= 3) {
            return sortedPrimary.take(3)
        }
        val fallback = collectVehicleHits(elements, lines, emptySet())
        return sortAndDedupeVehicles(fallback).take(3)
    }

    private fun collectVehicleHits(
        elements: List<SpatialElement>,
        lines: List<OcrLine>,
        excludedLineIndices: Set<Int>
    ): List<VehicleHit> {
        val hits = mutableListOf<VehicleHit>()
        val consumedElements = mutableSetOf<Int>() // index into elements

        // First scan adjacent pairs on the same line for compound vehicle names ("SPORTS CAR", "MONSTER TRUCK")
        lines.forEachIndexed { lineIdx, _ ->
            if (lineIdx in excludedLineIndices) return@forEachIndexed
            val lineElemIndices = elements.indices.filter { elements[it].lineIndex == lineIdx }
            var i = 0
            while (i < lineElemIndices.size) {
                val idxA = lineElemIndices[i]
                if (i + 1 < lineElemIndices.size) {
                    val idxB = lineElemIndices[i + 1]
                    val combined = elements[idxA].text + elements[idxB].text
                    val compoundFuzzy = FuzzyMatcher.matchVehicle(combined)
                    if (compoundFuzzy != null &&
                        compoundFuzzy.value in setOf(
                            VehicleType.SPORT, VehicleType.STOCK, VehicleType.SUPER,
                            VehicleType.MONSTER, VehicleType.MOTOR
                        )
                    ) {
                        hits.add(
                            VehicleHit(
                                vehicle = compoundFuzzy.value,
                                element = elements[idxA],
                                distance = compoundFuzzy.distance,
                                similarity = compoundFuzzy.similarity
                            )
                        )
                        consumedElements.add(idxA)
                        consumedElements.add(idxB)
                        i += 2
                        continue
                    }
                }
                i++
            }
        }

        // Then match remaining single elements spatially
        elements.forEachIndexed { index, elem ->
            if (index in consumedElements) return@forEachIndexed
            if (elem.lineIndex in excludedLineIndices) return@forEachIndexed

            val fuzzy = FuzzyMatcher.matchVehicle(elem.text) ?: return@forEachIndexed
            hits.add(
                VehicleHit(
                    vehicle = fuzzy.value,
                    element = elem,
                    distance = fuzzy.distance,
                    similarity = fuzzy.similarity
                )
            )
        }

        return hits
    }

    private fun sortAndDedupeVehicles(hits: List<VehicleHit>): List<VehicleHit> {
        // Group into horizontal rows (ROW_BUCKET_PX) then sort left-to-right so horizontal slots 1, 2, 3
        // map deterministically to index 0, 1, 2.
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
