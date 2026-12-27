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

data class PrioritizedSpanMatch<T>(
    val value: T,
    val startIndex: Int,
    val endIndex: Int,
    val matchedText: String
)

object FuzzyMatcher {

    private val TRACK_STOP_WORDS = setOf(
        "SPOT", "SHOT", "PLOT", "SLOT", "STOP", "TOP", "HOT", "LOT", "NOT", "GOT",
        "LESS", "MESS", "BEST", "TEST", "REST", "WEST", "NEST", "FAST", "LAST",
        "LIGHT", "NIGHT", "RIGHT", "SIGHT", "FIGHT", "EIGHT", "HIGHLIGHT",
        "FIRST", "SHIRT", "SKIRT", "PART", "PORT", "SORT", "EXIT", "NEXT", "TEXT",
        "EXPORT", "EXPERT", "EXPRESSO"
    )

    private val VEHICLE_STOP_WORDS = setOf(
        "SPOT", "SORT", "PORT", "PART", "CART", "CARD", "CARE", "STAR", "FAR",
        "BAR", "WAR", "EAR", "JAR", "TAR", "MAR", "SUB", "SUN", "SUM", "OUT",
        "OUR", "OWN", "ONE", "TOP", "TIP", "TAP", "STOP", "SHOP", "SHOW",
        "PLAY", "CHAT", "GIFT", "COIN", "COINS", "GOLD", "LIVE", "ROOM", "HOST", "USER",
        "VOTE", "BET", "WIN", "WINS", "WON", "WINNER", "WINNING", "LOSE", "LOST",
        "VICTORY", "DEFEAT", "CONGRATULATIONS", "CONGRATS", "TRY", "AGAIN", "REWARD",
        "REWARDS", "CLAIM", "YOU", "GAME", "RACE", "TRACK", "ROUND", "TIME",
        "TRUCK", "RACING", "FAST", "DIAMOND", "DIAMONDS", "PLACE", "YOUWIN", "YOULOSE", "NEXT"
    )

    private val TRACK_ORDERED_CANDIDATES: List<Pair<String, TrackType>> = listOf(
        "BUMPY" to TrackType.BUMPY,
        "HIGH" to TrackType.HIGH,
        "DIRT" to TrackType.DIRT,
        "DESS" to TrackType.DESS,
        "EXP" to TrackType.EXP,
        "POT" to TrackType.POT
    )

    // Strictly longest / most-specific first; generic "CAR" is LAST
    private val VEHICLE_ORDERED_CANDIDATES: List<Pair<String, VehicleType>> = listOf(
        "MONSTERTRUCK" to VehicleType.MONSTER,
        "SPORTSCAR" to VehicleType.SPORT,
        "SPORTCAR" to VehicleType.SPORT,
        "STOCKCAR" to VehicleType.STOCK,
        "SUPERCAR" to VehicleType.SUPER,
        "MOTORCYCLE" to VehicleType.MOTOR,
        "MOTORBIKE" to VehicleType.MOTOR,
        "MONSTER" to VehicleType.MONSTER,
        "STOCK" to VehicleType.STOCK,
        "SPORT" to VehicleType.SPORT,
        "SUPER" to VehicleType.SUPER,
        "MOTOR" to VehicleType.MOTOR,
        "ATV" to VehicleType.ATV,
        "ORV" to VehicleType.ORV,
        "SUV" to VehicleType.SUV,
        "CAR" to VehicleType.CAR
    )

    private val TRACK_ALIASES: Map<String, TrackType> = linkedMapOf(
        "HIGHWAY" to TrackType.HIGH,
        "HIWAY" to TrackType.HIGH,
        "HIGH" to TrackType.HIGH,
        "EXPRESSWAY" to TrackType.EXP,
        "EXPRESS" to TrackType.EXP,
        "EXP" to TrackType.EXP,
        "DESSERT" to TrackType.DESS,
        "DESERT" to TrackType.DESS,
        "DESS" to TrackType.DESS,
        "BUMPY" to TrackType.BUMPY,
        "DIRT" to TrackType.DIRT,
        "POTHOLES" to TrackType.POT,
        "POTHOLE" to TrackType.POT,
        "POT" to TrackType.POT
    )

    private val VEHICLE_ALIASES: Map<String, VehicleType> = linkedMapOf(
        "MONSTERTRUCK" to VehicleType.MONSTER,
        "MONSTER" to VehicleType.MONSTER,
        "SUPERCAR" to VehicleType.SUPER,
        "SUPER" to VehicleType.SUPER,
        "SPORTSCAR" to VehicleType.SPORT,
        "SPORTCAR" to VehicleType.SPORT,
        "SPORTS" to VehicleType.SPORT,
        "SPORT" to VehicleType.SPORT,
        "STOCKCAR" to VehicleType.STOCK,
        "STOCK" to VehicleType.STOCK,
        "MOTORCYCLE" to VehicleType.MOTOR,
        "MOTORBIKE" to VehicleType.MOTOR,
        "MOTOR" to VehicleType.MOTOR,
        "ATV" to VehicleType.ATV,
        "ORV" to VehicleType.ORV,
        "SUV" to VehicleType.SUV,
        "CAR" to VehicleType.CAR
    )

    // Strict word-boundary regexes evaluated in priority order (compounds first, generic CAR last)
    private val PRIORITY_VEHICLE_REGEXES: List<Pair<Regex, VehicleType>> = listOf(
        Regex("""\bMONSTER(?:\s+TRUCK)?\b""") to VehicleType.MONSTER,
        Regex("""\bSUPER(?:\s+CAR)?\b""") to VehicleType.SUPER,
        Regex("""\bSPORTS?(?:\s+CAR)?\b""") to VehicleType.SPORT,
        Regex("""\bSTOCK(?:\s+CAR)?\b""") to VehicleType.STOCK,
        Regex("""\bMOTOR(?:CYCLE|BIKE)?\b""") to VehicleType.MOTOR,
        Regex("""\bATV\b""") to VehicleType.ATV,
        Regex("""\bORV\b""") to VehicleType.ORV,
        Regex("""\bSUV\b""") to VehicleType.SUV,
        Regex("""\bCAR\b""") to VehicleType.CAR
    )

    private val PRIORITY_TRACK_REGEXES: List<Pair<Regex, TrackType>> = listOf(
        Regex("""\b(?:HIGHWAY|HIWAY|HIGH)\b""") to TrackType.HIGH,
        Regex("""\b(?:EXPRESSWAY|EXPRESS|EXP)\b""") to TrackType.EXP,
        Regex("""\b(?:DESSERT|DESERT|DESS)\b""") to TrackType.DESS,
        Regex("""\bBUMPY\b""") to TrackType.BUMPY,
        Regex("""\bDIRT\b""") to TrackType.DIRT,
        Regex("""\b(?:POTHOLES?|POT)\b""") to TrackType.POT
    )

    // Multi-word and single-word game status banners + currency/numeric noise stripped before winner vehicle extraction.
    // Includes lookalikes ('0','1','L','5','3') and optional spaces (e.g. "YOUWIN", "YOULOSE", "Y0U WLN").
    private val STATUS_BANNER_PHRASE_REGEX = Regex(
        """\b(?:C[O0]NGRATULAT[I1L][O0]N[S5]?|C[O0]NGRAT[S5]?|TRY\s*AGA[I1L]N|(?:[YV][O0]?U|U)\s*W[I1L]N[S5]?|(?:[YV][O0]?U|U)\s*W[O0]N|(?:[YV][O0]?U|U)\s*L[O0][S5][E3]|MY\s+BET|T[O0]TAL\s+BET|Y[O0]UR\s+BET|W[I1L]NN[I1L]NG|W[I1L]NNER|V[I1L]CT[O0]RY|D[E3]F[E3]AT|CHAMP[I1L][O0]N|R[E3]WARD[S5]?|CLA[I1L]M|L[O0][S5][E3]|L[O0][S5]T|W[I1L]N[S5]?|W[O0]N|BET|D[I1L]AM[O0]ND[S5]?|C[O0][I1L]N[S5]?|N[O0]\.?\s*1|1ST|F[I1L]R[S5]T|PLAC[E3])\b""",
        RegexOption.IGNORE_CASE
    )
    private val CURRENCY_AND_NUMBERS_REGEX = Regex(
        """[+\-$€£¥💎🪙×*]?\s*\b\d[\d,.\s]*[KMBkmbxX%]*\b|\b[xX]\d[\d,.]*\b|[+\-$€£¥💎🪙]+"""
    )
    private val JOINED_VEHICLE_WON_REGEX = Regex(
        """\b(MONSTER|SPORTS?CAR|SUPERCAR|STOCKCAR|SUPER|SPORT|STOCK|MOTOR|ATV|ORV|SUV|CAR)(W[O0]N|W[I1L]N[S5]?)\b""",
        RegexOption.IGNORE_CASE
    )
    private val NON_ALNUM_PUNCT_REGEX = Regex("""[^A-Z0-9\s]""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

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

    /**
     * Strips game outcome banners ("YOU WIN", "YOU LOSE", "VICTORY", "DEFEAT", "CONGRATULATIONS",
     * "TRY AGAIN", "BET", "REWARD", "CLAIM", etc.) and numeric diamond/coin amounts BEFORE
     * matching vehicles so status overlays never break winner extraction.
     */
    fun stripStatusBannersAndNumbers(rawText: String): String {
        if (rawText.isBlank()) return ""
        val upper = rawText.uppercase()
        // Replace punctuation/symbols with spaces FIRST so attached noise like "SPORT+500" or "STOCK-WIN" splits cleanly
        val spacedPunct = NON_ALNUM_PUNCT_REGEX.replace(upper, " ")
        val splitJoinedWon = JOINED_VEHICLE_WON_REGEX.replace(spacedPunct) { m ->
            "${m.groupValues[1]} ${m.groupValues[2]}"
        }
        val withoutNumbers = CURRENCY_AND_NUMBERS_REGEX.replace(splitJoinedWon, " ")
        val withoutBanners = STATUS_BANNER_PHRASE_REGEX.replace(withoutNumbers, " ")
        return MULTI_SPACE_REGEX.replace(withoutBanners, " ").trim()
    }

    fun extractPrioritizedVehicles(rawText: String): List<PrioritizedSpanMatch<VehicleType>> {
        if (rawText.isBlank()) return emptyList()
        val normalizedLine = normalizeLinePreservingSpaces(rawText)
        val buffer = StringBuilder(normalizedLine)
        val matches = mutableListOf<PrioritizedSpanMatch<VehicleType>>()

        for ((regex, vehicleType) in PRIORITY_VEHICLE_REGEXES) {
            regex.findAll(buffer.toString()).forEach { match ->
                matches.add(
                    PrioritizedSpanMatch(
                        value = vehicleType,
                        startIndex = match.range.first,
                        endIndex = match.range.last + 1,
                        matchedText = match.value
                    )
                )
                for (idx in match.range) {
                    buffer.setCharAt(idx, ' ')
                }
            }
        }

        return matches.sortedBy { it.startIndex }
    }

    fun extractVehiclesFromWinnerZoneText(rawText: String): List<FuzzyMatchResult<VehicleType>> {
        val sanitized = stripStatusBannersAndNumbers(rawText)
        if (sanitized.isBlank()) return emptyList()

        val prioritized = extractPrioritizedVehicles(sanitized)
        if (prioritized.isNotEmpty()) {
            return prioritized.map { span ->
                FuzzyMatchResult(span.value, 0, 1.0, span.matchedText)
            }
        }

        val tokens = sanitized.split(MULTI_SPACE_REGEX).filter { it.isNotEmpty() }
        val results = mutableListOf<FuzzyMatchResult<VehicleType>>()
        var i = 0
        while (i < tokens.size) {
            if (i + 1 < tokens.size) {
                val combined = tokens[i] + tokens[i + 1]
                val tokB = sanitizeAlphaNumeric(tokens[i + 1])
                val compoundFuzzy = matchVehicle(combined)
                if (compoundFuzzy != null &&
                    compoundFuzzy.value in setOf(
                        VehicleType.STOCK, VehicleType.SPORT, VehicleType.SUPER,
                        VehicleType.MONSTER, VehicleType.MOTOR
                    ) &&
                    (tokB == "CAR" || tokB == "C4R" || tokB == "TRUCK" || tokB == "BIKE" || tokB == "CYCLE")
                ) {
                    results.add(compoundFuzzy)
                    i += 2
                    continue
                }
            }
            val single = matchVehicle(tokens[i])
            if (single != null) {
                results.add(single)
            }
            i++
        }
        return results
    }

    fun extractPrioritizedTrack(rawText: String): PrioritizedSpanMatch<TrackType>? {
        if (rawText.isBlank()) return null
        val normalizedLine = normalizeLinePreservingSpaces(rawText, targetIsTrack = true)
        for ((regex, trackType) in PRIORITY_TRACK_REGEXES) {
            val m = regex.find(normalizedLine)
            if (m != null) {
                return PrioritizedSpanMatch(
                    value = trackType,
                    startIndex = m.range.first,
                    endIndex = m.range.last + 1,
                    matchedText = m.value
                )
            }
        }
        return null
    }

    fun matchTrack(rawToken: String): FuzzyMatchResult<TrackType>? {
        val cleaned = sanitizeAlphaNumeric(rawToken)
        if (cleaned.length < 3 || cleaned in TRACK_STOP_WORDS) return null

        val normalized = normalizeLookalikes(cleaned, targetIsTrack = true)
        TRACK_ALIASES[cleaned]?.let {
            return FuzzyMatchResult(it, 0, 1.0, rawToken)
        }
        TRACK_ALIASES[normalized]?.let {
            return FuzzyMatchResult(it, 0, 0.98, rawToken)
        }

        return findBestFuzzyMatch(
            cleaned = cleaned,
            normalized = normalized,
            candidates = TRACK_ORDERED_CANDIDATES,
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

        val containsSpecificRoot = normalized.contains("STOCK") ||
            normalized.contains("SPORT") ||
            normalized.contains("SUPER") ||
            normalized.contains("MONSTER") ||
            normalized.contains("MOTOR")

        val filteredCandidates = if (containsSpecificRoot) {
            VEHICLE_ORDERED_CANDIDATES.filter { it.second != VehicleType.CAR }
        } else {
            VEHICLE_ORDERED_CANDIDATES
        }

        return findBestFuzzyMatch(
            cleaned = cleaned,
            normalized = normalized,
            candidates = filteredCandidates,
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
        var bestTargetLen = 0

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

            if (targetName.length <= 4 && bestDist == 1) {
                val plausible = isSingleOcrTypoOrEdit(bestCandidateStr, targetName)
                if (!plausible) continue
            }

            val maxLen = max(bestCandidateStr.length, targetName.length).coerceAtLeast(1)
            val similarity = 1.0 - (bestDist.toDouble() / maxLen.toDouble())
            val minSimilarity = if (targetName.length <= 4) 0.66 else 0.71
            if (similarity < minSimilarity) continue

            val isBetter = best == null ||
                bestDist < best.distance ||
                (bestDist == best.distance && targetName.length > bestTargetLen) ||
                (bestDist == best.distance && targetName.length == bestTargetLen && similarity > best.similarity)

            if (isBetter) {
                best = FuzzyMatchResult(enumValue, bestDist, similarity, cleaned)
                bestTargetLen = targetName.length
            }
        }

        return best
    }

    private fun isSingleOcrTypoOrEdit(candidate: String, target: String): Boolean {
        if (candidate.length == target.length) {
            val diffs = candidate.indices.filter { candidate[it] != target[it] }
            if (diffs.size != 1) return false
            val idx = diffs[0]
            val c1 = candidate[idx]
            val c2 = target[idx]
            return (c1 to c2) in OCR_CONFUSION_PAIRS
        }
        return target.length >= 4
    }

    private fun normalizeLinePreservingSpaces(raw: String, targetIsTrack: Boolean = false): String {
        val tokens = raw.uppercase().split(MULTI_SPACE_REGEX)
        return tokens.joinToString(" ") { tok ->
            val alphaNum = tok.filter { it in 'A'..'Z' || it in '0'..'9' }
            if (alphaNum.length >= 3) {
                val norm = normalizeLookalikes(alphaNum, targetIsTrack = targetIsTrack)
                tok.replace(alphaNum, norm)
            } else {
                tok
            }
        }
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
