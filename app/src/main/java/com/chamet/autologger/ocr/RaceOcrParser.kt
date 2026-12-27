package com.chamet.autologger.ocr

import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import kotlin.math.abs

data class OcrLine(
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

data class ParsedOcrFrame(
    val trackType: TrackType?,
    val trackSlot: Int?,
    val vehicles: List<VehicleType>,
    val winner: VehicleType?,
    val rawText: String
) {
    val isCompleteRaceResult: Boolean
        get() = trackType != null && trackSlot in 1..3 && vehicles.size == 3 && winner != null
}

class RaceOcrParser {

    fun parse(lines: List<OcrLine>): ParsedOcrFrame {
        if (lines.isEmpty()) {
            return ParsedOcrFrame(null, null, emptyList(), null, "")
        }

        val cleanedLines = lines
            .map { it.copy(text = it.text.trim()) }
            .filter { it.text.isNotEmpty() }

        val rawText = cleanedLines.joinToString("\n") { it.text }

        val (trackType, trackLineIndex, inlineSlot) = detectTrack(cleanedLines)
        val trackSlot = inlineSlot ?: detectSlot(cleanedLines, trackLineIndex)
        val (winner, winnerLineIndices) = detectWinner(cleanedLines)
        val vehicles = detectVehicles(cleanedLines, winnerLineIndices)

        return ParsedOcrFrame(
            trackType = trackType,
            trackSlot = trackSlot,
            vehicles = vehicles,
            winner = winner,
            rawText = rawText
        )
    }

    fun parseRawText(rawText: String): ParsedOcrFrame {
        val syntheticLines = rawText
            .lines()
            .mapIndexed { index, line ->
                OcrLine(
                    text = line,
                    left = 0,
                    top = index * 50,
                    right = 500,
                    bottom = index * 50 + 40
                )
            }
        return parse(syntheticLines)
    }

    private data class TrackDetection(
        val trackType: TrackType?,
        val lineIndex: Int?,
        val inlineSlot: Int?
    )

    private fun detectTrack(lines: List<OcrLine>): TrackDetection {
        for ((index, line) in lines.withIndex()) {
            val upper = line.text.uppercase()
            val normalizedForTrack = normalizeTrackTokens(upper)

            val combinedMatch = TRACK_WITH_OPTIONAL_SLOT_REGEX.find(normalizedForTrack)
            if (combinedMatch != null) {
                val track = mapTrackToken(combinedMatch.groupValues[1])
                val slot = combinedMatch.groupValues[2].toIntOrNull()?.takeIf { it in 1..3 }
                if (track != null) {
                    return TrackDetection(track, index, slot)
                }
            }
        }
        return TrackDetection(null, null, null)
    }

    private fun detectSlot(lines: List<OcrLine>, trackLineIndex: Int?): Int? {
        // 1. Explicit labeled slot anywhere in text (e.g., "SLOT 2", "TRACK: 1", "LANE #3", "NO.2")
        for (line in lines) {
            val upper = line.text.uppercase()
            val explicit = EXPLICIT_SLOT_REGEX.find(upper)
            if (explicit != null) {
                val slot = explicit.groupValues[1].toIntOrNull()
                if (slot in 1..3) return slot
            }
        }

        // 2. Spatially adjacent standalone 1/2/3 near the detected track line
        if (trackLineIndex != null) {
            val trackLine = lines[trackLineIndex]
            val maxDy = (trackLine.height * 3).coerceAtLeast(120)
            var bestCandidate: Pair<Int, Int>? = null // (distance, slot)

            for ((idx, line) in lines.withIndex()) {
                if (idx == trackLineIndex) {
                    // Check for another standalone 1/2/3 on the same line (e.g., "HIGH  #2")
                    val sameLine = STANDALONE_SLOT_TOKEN_REGEX.find(line.text.uppercase())
                    val slot = sameLine?.groupValues?.getOrNull(1)?.toIntOrNull()
                    if (slot != null && slot in 1..3) return slot
                    continue
                }
                val dy = abs(line.centerY - trackLine.centerY)
                if (dy <= maxDy) {
                    val trimmed = line.text.trim().uppercase()
                    val match = PURE_SLOT_LINE_REGEX.matchEntire(trimmed)
                    val slot = match?.groupValues?.getOrNull(1)?.toIntOrNull()
                    if (slot != null && slot in 1..3) {
                        val dist = dy + abs(line.centerX - trackLine.centerX) / 2
                        if (bestCandidate == null || dist < bestCandidate.first) {
                            bestCandidate = dist to slot
                        }
                    }
                }
            }
            if (bestCandidate != null) return bestCandidate.second
        }

        return null
    }

    private fun detectWinner(lines: List<OcrLine>): Pair<VehicleType?, Set<Int>> {
        val winnerIndices = mutableSetOf<Int>()

        // 1. Same-line winner match (e.g., "WINNER: SPORT", "MONSTER WINS", "1ST: ATV")
        for ((index, line) in lines.withIndex()) {
            val upper = normalizeVehicleTokens(line.text.uppercase())
            val winMatch = WINNER_KEYWORD_REGEX.find(upper) ?: continue
            winnerIndices.add(index)

            val vehicleMatches = VEHICLE_REGEX.findAll(upper).toList()
            if (vehicleMatches.isNotEmpty()) {
                // Pick the vehicle closest to the winner keyword on this line
                val keywordCenter = (winMatch.range.first + winMatch.range.last) / 2
                val closest = vehicleMatches.minByOrNull { m ->
                    val mCenter = (m.range.first + m.range.last) / 2
                    abs(mCenter - keywordCenter)
                }
                val winnerVehicle = closest?.let { mapVehicleToken(it.groupValues[1]) }
                if (winnerVehicle != null) {
                    return winnerVehicle to winnerIndices
                }
            }
        }

        // 2. Two-line winner banner (e.g., "WINNER" on one line, "MONSTER" right below/next to it)
        for ((index, line) in lines.withIndex()) {
            val upper = line.text.uppercase()
            if (!WINNER_KEYWORD_REGEX.containsMatchIn(upper)) continue
            winnerIndices.add(index)

            val maxVerticalGap = (line.height * 4).coerceAtLeast(180)
            var bestMatch: Pair<Int, Pair<Int, VehicleType>>? = null

            for ((otherIdx, otherLine) in lines.withIndex()) {
                if (otherIdx == index) continue
                val dy = otherLine.centerY - line.centerY
                val dx = abs(otherLine.centerX - line.centerX)
                if (dy in -40..maxVerticalGap && dx <= 360) {
                    val normOther = normalizeVehicleTokens(otherLine.text.uppercase())
                    val vMatch = VEHICLE_REGEX.find(normOther)
                    val vType = vMatch?.let { mapVehicleToken(it.groupValues[1]) }
                    if (vType != null) {
                        val scoreDist = abs(dy) + dx / 2
                        if (bestMatch == null || scoreDist < bestMatch.first) {
                            bestMatch = scoreDist to (otherIdx to vType)
                        }
                    }
                }
            }
            if (bestMatch != null) {
                winnerIndices.add(bestMatch.second.first)
                return bestMatch.second.second to winnerIndices
            }

            // Fallback: immediate next line in reading order
            if (index + 1 < lines.size) {
                val nextNorm = normalizeVehicleTokens(lines[index + 1].text.uppercase())
                val vMatch = VEHICLE_REGEX.find(nextNorm)
                val vType = vMatch?.let { mapVehicleToken(it.groupValues[1]) }
                if (vType != null) {
                    winnerIndices.add(index + 1)
                    return vType to winnerIndices
                }
            }
        }

        return null to winnerIndices
    }

    private data class VehicleOccurrence(
        val vehicle: VehicleType,
        val top: Int,
        val left: Int,
        val charOffset: Int
    )

    private fun detectVehicles(
        lines: List<OcrLine>,
        winnerLineIndices: Set<Int>
    ): List<VehicleType> {
        val primaryOccurrences = collectVehicleOccurrences(lines, excludedIndices = winnerLineIndices)
        val primaryDistinct = sortAndDedupeVehicles(primaryOccurrences)

        if (primaryDistinct.size >= 3) {
            return primaryDistinct.take(3)
        }

        // If winner lines were excluded and fewer than 3 vehicles were seen outside winner lines,
        // include all lines as fallback.
        val allOccurrences = collectVehicleOccurrences(lines, excludedIndices = emptySet())
        return sortAndDedupeVehicles(allOccurrences).take(3)
    }

    private fun collectVehicleOccurrences(
        lines: List<OcrLine>,
        excludedIndices: Set<Int>
    ): List<VehicleOccurrence> {
        val result = mutableListOf<VehicleOccurrence>()
        for ((idx, line) in lines.withIndex()) {
            if (idx in excludedIndices) continue
            val norm = normalizeVehicleTokens(line.text.uppercase())
            for (match in VEHICLE_REGEX.findAll(norm)) {
                val vehicle = mapVehicleToken(match.groupValues[1]) ?: continue
                result.add(
                    VehicleOccurrence(
                        vehicle = vehicle,
                        top = line.top,
                        left = line.left,
                        charOffset = match.range.first
                    )
                )
            }
        }
        return result
    }

    private fun sortAndDedupeVehicles(occurrences: List<VehicleOccurrence>): List<VehicleType> {
        // Bucket Y coordinate by 40px rows so horizontal cards sort cleanly left-to-right
        // and vertical lanes sort cleanly top-to-bottom.
        val sorted = occurrences.sortedWith(
            compareBy<VehicleOccurrence>(
                { it.top / 40 },
                { it.left },
                { it.charOffset }
            )
        )
        val distinct = LinkedHashSet<VehicleType>()
        for (occ in sorted) {
            distinct.add(occ.vehicle)
            if (distinct.size == 3) break
        }
        return distinct.toList()
    }

    private fun normalizeTrackTokens(text: String): String {
        return text
            .replace("H1GH", "HIGH")
            .replace("HIGII", "HIGH")
            .replace("HIGHWAY", "HIGH")
            .replace("EXPRESSWAY", "EXP")
            .replace("EXPRESS", "EXP")
            .replace("D1RT", "DIRT")
            .replace("DE55", "DESS")
            .replace("DESSERT", "DESS")
            .replace("DESERT", "DESS")
            .replace("8UMPY", "BUMPY")
            .replace("POTHOLE", "POT")
            .replace("P0T", "POT")
    }

    private fun normalizeVehicleTokens(text: String): String {
        return text
            .replace("M0NSTER", "MONSTER")
            .replace("MON5TER", "MONSTER")
            .replace("5UPER", "SUPER")
            .replace("SUP3R", "SUPER")
            .replace("5PORT", "SPORT")
            .replace("SP0RT", "SPORT")
            .replace("ST0CK", "STOCK")
            .replace("5TOCK", "STOCK")
            .replace("M0T0R", "MOTOR")
            .replace("MOT0R", "MOTOR")
            .replace("M0TOR", "MOTOR")
            .replace("0RV", "ORV")
            .replace("5UV", "SUV")
            .replace("C4R", "CAR")
    }

    private fun mapTrackToken(token: String): TrackType? {
        return when (token) {
            "HIGH" -> TrackType.HIGH
            "EXP" -> TrackType.EXP
            "DIRT" -> TrackType.DIRT
            "DESS" -> TrackType.DESS
            "BUMPY" -> TrackType.BUMPY
            "POT" -> TrackType.POT
            else -> null
        }
    }

    private fun mapVehicleToken(rawMatch: String): VehicleType? {
        val cleaned = rawMatch.trim()
        return when {
            cleaned.startsWith("MONSTER") -> VehicleType.MONSTER
            cleaned.startsWith("SUPER") -> VehicleType.SUPER
            cleaned.startsWith("SPORT") -> VehicleType.SPORT
            cleaned.startsWith("STOCK") -> VehicleType.STOCK
            cleaned.startsWith("MOTOR") -> VehicleType.MOTOR
            cleaned == "ATV" -> VehicleType.ATV
            cleaned == "ORV" -> VehicleType.ORV
            cleaned == "SUV" -> VehicleType.SUV
            cleaned == "CAR" -> VehicleType.CAR
            else -> null
        }
    }

    companion object {
        private val TRACK_WITH_OPTIONAL_SLOT_REGEX =
            Regex("""\b(HIGH|EXP|DIRT|DESS|BUMPY|POT)(?:\s*[-:#(\[]*\s*([123])\)?\]?)?\b""")

        private val EXPLICIT_SLOT_REGEX =
            Regex("""\b(?:SLOT|TRACK|LANE|MAP|STAGE|NO\.?)\s*[:#-]?\s*([123])\b""")

        private val STANDALONE_SLOT_TOKEN_REGEX =
            Regex("""(?:^|[\s:#(\[])([123])(?=$|[\s)\]])""")

        private val PURE_SLOT_LINE_REGEX =
            Regex("""^[#(\[]*([123])[)\].:]*$""")

        private val WINNER_KEYWORD_REGEX =
            Regex("""\b(WIN(?:NER|S|NING)?|WON|CHAMPION|VICTORY|1ST|NO\.?\s*1|FIRST)\b""")

        private val VEHICLE_REGEX =
            Regex("""\b(MONSTER(?:\s*TRUCK)?|SUPER(?:\s*CAR)?|SPORTS?(?:\s*CAR)?|STOCK(?:\s*CAR)?|MOTOR(?:CYCLE|BIKE)?|ATV|ORV|SUV|CAR)\b""")
    }
}
