package com.chamet.autologger.ocr

import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class FuzzyMatchResult<T>(
    val value: T,
    val distance: Int,
    val similarity: Double,
    val matchedToken: String
)

object FuzzyMatcher {

    private val TRACK_STOP_WORDS = setOf(
        "SPOT", "SHOT", "PLOT", "SLOT", "STOP", "TOP", "HOT", "LOT", "NOT", "GOT",
        "LESS", "MESS", "BEST", "TEST", "REST", "WEST", "NEST", "FAST", "LAST",
        "LIGHT", "NIGHT", "RIGHT", "SIGHT", "FIGHT", "EIGHT", "HIGHLIGHT",
        "FIRST", "SHIRT", "SKIRT", "PART", "PORT", "SORT", "EXIT", "NEXT", "TEXT"
    )

    private val VEHICLE_STOP_WORDS = setOf(
        "SPOT", "SORT", "PORT", "PART", "CART", "CARD", "CARE", "STAR", "FAR",
        "BAR", "WAR", "EAR", "JAR", "TAR", "MAR", "SUB", "SUN", "SUM", "OUT",
        "OUR", "OWN", "ONE", "TOP", "TIP", "TAP", "STOP", "SHOP", "SHOW",
        "PLAY", "CHAT", "GIFT", "COIN", "GOLD", "LIVE", "ROOM", "HOST", "USER",
        "VOTE", "BET", "WIN", "LOSE", "GAME", "RACE", "TRACK", "ROUND", "TIME"
    )

    private val TRACK_ALIASES: Map<String, TrackType> = mapOf(
        "HIGH" to TrackType.HIGH,
        "HIGHWAY" to TrackType.HIGH,
        "HIWAY" to TrackType.HIGH,
        "EXP" to TrackType.EXP,
        "EXPRESS" to TrackType.EXP,
        "EXPRESSWAY" to TrackType.EXP,
        "DIRT" to TrackType.DIRT,
        "DESS" to TrackType.DESS,
        "DESERT" to TrackType.DESS,
        "DESSERT" to TrackType.DESS,
        "BUMPY" to TrackType.BUMPY,
        "POT" to TrackType.POT,
        "POTHOLE" to TrackType.POT,
        "POTHOLES" to TrackType.POT
    )

    private val VEHICLE_ALIASES: Map<String, VehicleType> = mapOf(
        "MOTOR" to VehicleType.MOTOR,
        "MOTORBIKE" to VehicleType.MOTOR,
        "MOTORCYCLE" to VehicleType.MOTOR,
        "CAR" to VehicleType.CAR,
        "SPORT" to VehicleType.SPORT,
        "SPORTS" to VehicleType.SPORT,
        "SPORTSCAR" to VehicleType.SPORT,
        "SPORTCAR" to VehicleType.SPORT,
        "ATV" to VehicleType.ATV,
        "ORV" to VehicleType.ORV,
        "SUV" to VehicleType.SUV,
        "STOCK" to VehicleType.STOCK,
        "STOCKCAR" to VehicleType.STOCK,
        "MONSTER" to VehicleType.MONSTER,
        "MONSTERTRUCK" to VehicleType.MONSTER,
        "SUPER" to VehicleType.SUPER,
        "SUPERCAR" to VehicleType.SUPER
    )

    private val OCR_CONFUSION_PAIRS: Set<Pair<Char, Char>> = setOf(
        '0' to 'O', 'O' to '0',
        '0' to 'D', 'D' to '0',
        'Q' to 'O', 'O' to 'Q',
        '1' to 'I', 'I' to '1',
        'L' to 'I', 'I' to 'L',
        'l' to 'I', 'I' to 'l',
        '|' to 'I', 'I' to '|',
        '!' to 'I', 'I' to '!',
        '5' to 'S', 'S' to '5',
        '$' to 'S', 'S' to '$',
        '8' to 'B', 'B' to '8',
        '4' to 'A', 'A' to '4',
        '@' to 'A', 'A' to '@',
        '3' to 'E', 'E' to '3',
        '6' to 'G', 'G' to '6',
        'C' to 'G', 'G' to 'C',
        '2' to 'Z', 'Z' to '2',
        'P' to 'R', 'R' to 'P',
        'U' to 'V', 'V' to 'U',
        'M' to 'N', 'N' to 'M'
    )

    fun matchTrack(rawToken: String): FuzzyMatchResult<TrackType>? {
        val cleaned = sanitizeAlphaNumeric(rawToken)
        if (cleaned.length < 3 || cleaned in TRACK_STOP_WORDS) return null

        // 1. Direct alias / exact match after OCR lookalike normalization
        val normalized = normalizeLookalikes(cleaned, targetIsTrack = true)
        TRACK_ALIASES[cleaned]?.let {
            return FuzzyMatchResult(it, 0, 1.0, rawToken)
        }
        TRACK_ALIASES[normalized]?.let {
            return FuzzyMatchResult(it, 0, 0.98, rawToken)
        }

        // 2. Fuzzy Levenshtein against canonical TrackType names (length-guarded)
        return findBestFuzzyMatch(
            cleaned = cleaned,
            normalized = normalized,
            candidates = TrackType.entries.map { it.name to it },
            stopWords = TRACK_STOP_WORDS
        )
    }

    fun matchVehicle(rawToken: String): FuzzyMatchResult<VehicleType>? {
        val cleaned = sanitizeAlphaNumeric(rawToken)
        if (cleaned.length < 3 || cleaned in VEHICLE_STOP_WORDS) return null

        val normalized = normalizeLookalikes(cleaned, targetIsTrack = false)
        VEHICLE_ALIASES[cleaned]?.let {
            return FuzzyMatchResult(it, 0, 1.0, rawToken)
        }
        VEHICLE_ALIASES[normalized]?.let {
            return FuzzyMatchResult(it, 0, 0.98, rawToken)
        }

        return findBestFuzzyMatch(
            cleaned = cleaned,
            normalized = normalized,
            candidates = VehicleType.entries.map { it.name to it },
            stopWords = VEHICLE_STOP_WORDS
        )
    }

    private fun <T> findBestFuzzyMatch(
        cleaned: String,
        normalized: String,
        candidates: List<Pair<String, T>>,
        stopWords: Set<String>
    ): FuzzyMatchResult<T>? {
        if (cleaned in stopWords || normalized in stopWords) return null

        var best: FuzzyMatchResult<T>? = null

        for ((targetName, enumValue) in candidates) {
            val maxAllowedDist = when {
                targetName.length <= 4 -> 1
                targetName.length <= 6 -> 1
                else -> 2
            }
            if (abs(cleaned.length - targetName.length) > maxAllowedDist) continue

            val distRaw = levenshtein(cleaned, targetName)
            val distNorm = levenshtein(normalized, targetName)
            val bestDist = min(distRaw, distNorm)
            val bestCandidateStr = if (distNorm <= distRaw) normalized else cleaned

            if (bestDist > maxAllowedDist) continue

            // Extra strict guard on short 3-4 letter words to avoid random English false positives:
            // require either distance 0 or OCR-plausible substitution when same length.
            if (targetName.length <= 4 && bestDist == 1) {
                val plausible = isSingleOcrTypoOrEdit(bestCandidateStr, targetName)
                if (!plausible) continue
            }

            val maxLen = max(bestCandidateStr.length, targetName.length).coerceAtLeast(1)
            val similarity = 1.0 - (bestDist.toDouble() / maxLen.toDouble())
            val minSimilarity = if (targetName.length <= 4) 0.66 else 0.71
            if (similarity < minSimilarity) continue

            if (best == null || bestDist < best.distance ||
                (bestDist == best.distance && similarity > best.similarity)
            ) {
                best = FuzzyMatchResult(enumValue, bestDist, similarity, cleaned)
            }
        }

        return best
    }

    /**
     * Checks whether two strings within Levenshtein distance 1 represent a plausible
     * game-font OCR misread (such as '0' for 'D'/'O', 'l'/'1' for 'I', '5' for 'S', or a missing char)
     * rather than an unrelated English word.
     */
    private fun isSingleOcrTypoOrEdit(candidate: String, target: String): Boolean {
        if (candidate.length == target.length) {
            val diffs = candidate.indices.filter { candidate[it] != target[it] }
            if (diffs.size != 1) return false
            val idx = diffs[0]
            val c1 = candidate[idx]
            val c2 = target[idx]
            return (c1 to c2) in OCR_CONFUSION_PAIRS
        }
        // Single dropped or extra char on 4+ letter track (e.g. "HIG" -> "HIGH", "DRT" -> "DIRT")
        return target.length >= 4
    }

    fun normalizeLookalikes(token: String, targetIsTrack: Boolean): String {
        val sb = StringBuilder(token.length)
        for (i in token.indices) {
            val ch = token[i]
            val mapped = when (ch) {
                '1', 'L', '|' -> 'I'
                '5', '$' -> 'S'
                '8' -> 'B'
                '4', '@' -> 'A'
                '3' -> 'E'
                '0' -> {
                    // '0' at index 0 of a 4-letter token followed by 'I' is 'D' ("0IRT" -> "DIRT")
                    if (targetIsTrack && i == 0 && token.length == 4 &&
                        (token[1] == 'I' || token[1] == 'L' || token[1] == '1')
                    ) {
                        'D'
                    } else {
                        'O'
                    }
                }
                else -> ch
            }
            sb.append(mapped)
        }
        return sb.toString()
    }

    fun sanitizeAlphaNumeric(raw: String): String {
        return raw.uppercase()
            .replace("L", "L") // keep uppercase first; lookalike mapper handles L->I
            .filter { it in 'A'..'Z' || it in '0'..'9' }
    }

    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length

        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)

        for (i in a.indices) {
            curr[0] = i + 1
            for (j in b.indices) {
                val cost = if (a[i] == b[j]) 0 else 1
                curr[j + 1] = min(
                    min(curr[j] + 1, prev[j + 1] + 1),
                    prev[j] + cost
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }
}
