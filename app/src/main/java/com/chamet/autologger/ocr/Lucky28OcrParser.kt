package com.chamet.autologger.ocr

import com.chamet.autologger.domain.model.Lucky28FrameAnalysis
import com.chamet.autologger.domain.model.Lucky28GridGeometry
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin parser for Chamet's Lucky 28 (0-27) screen layout.
 *
 * Extracts:
 * - Whether the frame depicts Lucky 28 (S/B/E/O, Senior/Junior, 0-27 grid, or a+b+c=sum banner)
 * - Exact 4x7 cell lattice geometry via unique number anchors (1..27), ignoring tiny diamond bet counters
 * - Header metadata (countdown seconds, player count, diamond pool)
 * - Result screen equation (d1 + d2 + d3 = sum + S/B/E/O + Winners count)
 */
class Lucky28OcrParser {

    data class ParsedOcrMetadata(
        val isLucky28Screen: Boolean,
        val isBettingGridVisible: Boolean,
        val isResultScreenVisible: Boolean,
        val countdownSeconds: Int? = null,
        val playerCount: Int? = null,
        val poolDiamonds: Long? = null,
        val roomTier: String? = null,
        val resultDigits: Triple<Int, Int, Int>? = null,
        val resultSum: Int? = null,
        val resultTags: String = "",
        val winnersCount: Int? = null,
        val gridGeometry: Lucky28GridGeometry? = null,
        val gridConfidencePercent: Int = 0,
        val rawText: String = "",
        val debugSummary: String = ""
    )

    private data class DigitToken(
        val number: Int,
        val centerX: Float,
        val centerY: Float,
        val height: Float
    )

    fun parse(
        document: OcrDocument,
        cachedGeometry: Lucky28GridGeometry? = null
    ): ParsedOcrMetadata {
        if (document.blocks.isEmpty()) {
            return ParsedOcrMetadata(
                isLucky28Screen = false,
                isBettingGridVisible = false,
                isResultScreenVisible = false,
                rawText = "",
                debugSummary = "L28: <empty>"
            )
        }

        val frameW = document.frameWidth.coerceAtLeast(1)
        val frameH = document.frameHeight.coerceAtLeast(1)

        val allLines = mutableListOf<OcrLine>()
        val allElements = mutableListOf<OcrElement>()
        for (block in document.blocks) {
            for (line in block.lines) {
                val trimmed = line.text.trim()
                if (trimmed.isEmpty()) continue
                allLines.add(line)
                if (line.elements.isNotEmpty()) {
                    for (el in line.elements) {
                        if (el.text.isNotBlank()) allElements.add(el)
                    }
                } else {
                    val toks = trimmed.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
                    val lineW = (line.right - line.left).coerceAtLeast(toks.size * 16)
                    val stepW = (lineW / toks.size.coerceAtLeast(1)).coerceAtLeast(1)
                    toks.forEachIndexed { idx, tok ->
                        val left = line.left + idx * stepW
                        allElements.add(OcrElement(tok, left, line.top, left + stepW, line.bottom))
                    }
                }
            }
        }

        val rawText = allLines.joinToString("\n") { it.text.trim() }
        val upperRaw = rawText.uppercase()

        val hasSbeoTabs = hasSbeoMarkers(allElements, upperRaw)
        val hasTierKeyword = upperRaw.contains("SENIOR") || upperRaw.contains("JUNIOR")
        val hasWinnersKeyword = upperRaw.contains("WINNERS") || upperRaw.contains("WINNER")
        val hasPlayFooter = upperRaw.contains("INSUFFICIENT") || upperRaw.contains("PLAY")

        // 1. Parse result equation first (e.g. "8+7+5= 20 B/E")
        val equationMatch = parseResultEquation(allLines, upperRaw)
        val fallbackResult = if (equationMatch == null && hasWinnersKeyword) {
            parseFallbackResult(allLines, allElements, frameH)
        } else {
            null
        }
        val finalDigits = equationMatch?.first
        val finalSum = equationMatch?.second ?: fallbackResult?.first
        val finalTags = equationMatch?.third ?: fallbackResult?.second.orEmpty()
        val isResultVisible = finalSum != null

        // 2. Collect candidate grid header tokens (0..27) inside main sheet area
        val rawDigitTokens = extractCandidateGridDigits(allElements, frameW, frameH)
        val uniqueNonZeroCount = rawDigitTokens.filter { it.number in 1..27 }.map { it.number }.distinct().size

        // 3. Triangulate 4x7 lattice geometry
        val ocrGeometry = triangulateGridGeometry(rawDigitTokens, frameW, frameH)
        val sbeoGeometry = if (ocrGeometry == null && hasSbeoTabs) {
            deriveGeometryFromSbeo(allElements, frameW, frameH)
        } else {
            null
        }
        val activeGeometry = ocrGeometry
            ?: sbeoGeometry
            ?: cachedGeometry?.takeIf { !isResultVisible && (hasSbeoTabs || hasTierKeyword || hasPlayFooter || uniqueNonZeroCount >= 3) }

        val isBettingGridVisible = !isResultVisible && (
            (ocrGeometry != null && ocrGeometry.inlierCount >= 5) ||
                (hasSbeoTabs && (hasTierKeyword || hasPlayFooter || uniqueNonZeroCount >= 3)) ||
                (uniqueNonZeroCount >= 8 && hasPlayFooter)
            )

        val isLucky28Screen = isResultVisible || isBettingGridVisible ||
            (hasSbeoTabs && (hasTierKeyword || hasPlayFooter))

        // 4. Parse header stats: countdown, pool, players, winners
        val countdown = extractCountdownSeconds(allElements, allLines, frameH, isResultVisible)
        val poolDiamonds = extractPoolDiamonds(allLines, frameW, frameH)
        val playerCount = extractPlayerCount(allLines, allElements, frameW, frameH)
        val winnersCount = if (isResultVisible) extractWinnersCount(allLines, upperRaw) else null
        val roomTier = when {
            upperRaw.contains("SENIOR") -> "Senior"
            upperRaw.contains("JUNIOR") -> "Junior"
            else -> null
        }

        val gridConfidence = when {
            ocrGeometry != null -> ((ocrGeometry.inlierCount / 20.0) * 100.0).toInt().coerceIn(45, 99)
            sbeoGeometry != null -> 65
            activeGeometry != null -> 55
            else -> 0
        }

        val debugSummary = buildString {
            append("L28=")
            append(if (isLucky28Screen) "YES" else "NO")
            if (isResultVisible) {
                append(" | RESULT=")
                if (finalDigits != null) {
                    append("${finalDigits.first}+${finalDigits.second}+${finalDigits.third}=$finalSum")
                } else {
                    append("$finalSum")
                }
                if (finalTags.isNotBlank()) append("($finalTags)")
            } else if (isBettingGridVisible) {
                append(" | GRID(inliers=${ocrGeometry?.inlierCount ?: 0},conf=$gridConfidence%)")
            }
            countdown?.let { append(" | ${it}s") }
            poolDiamonds?.let { append(" | Pool=$it") }
            playerCount?.let { append(" | Players=$it") }
        }

        return ParsedOcrMetadata(
            isLucky28Screen = isLucky28Screen,
            isBettingGridVisible = isBettingGridVisible,
            isResultScreenVisible = isResultVisible,
            countdownSeconds = countdown,
            playerCount = playerCount,
            poolDiamonds = poolDiamonds,
            roomTier = roomTier,
            resultDigits = finalDigits,
            resultSum = finalSum,
            resultTags = finalTags,
            winnersCount = winnersCount,
            gridGeometry = activeGeometry,
            gridConfidencePercent = gridConfidence,
            rawText = rawText,
            debugSummary = debugSummary
        )
    }

    private fun hasSbeoMarkers(elements: List<OcrElement>, upperRaw: String): Boolean {
        val singleLetters = elements.map { it.text.trim().uppercase() }.toSet()
        val letterHits = listOf("S", "B", "E", "O").count { it in singleLetters }
        if (letterHits >= 3) return true
        // Sometimes OCR merges tabs like "SBEO" or "S B E O"
        return upperRaw.contains("S B E O") || upperRaw.contains("SBEO")
    }

    private fun parseResultEquation(
        lines: List<OcrLine>,
        upperRaw: String
    ): Triple<Triple<Int, Int, Int>, Int, String>? {
        for (line in lines) {
            val cleaned = line.text.uppercase()
                .replace('O', '0')
                .replace('I', '1')
            val match = EQUATION_REGEX.find(cleaned) ?: continue
            val d1 = match.groupValues[1].toIntOrNull() ?: continue
            val d2 = match.groupValues[2].toIntOrNull() ?: continue
            val d3 = match.groupValues[3].toIntOrNull() ?: continue
            val sum = match.groupValues[4].toIntOrNull() ?: continue
            if (d1 in 0..9 && d2 in 0..9 && d3 in 0..9 && sum in 0..27 && d1 + d2 + d3 == sum) {
                val tagMatch = TAG_REGEX.find(line.text.uppercase())
                val tags = if (tagMatch != null) {
                    "${tagMatch.groupValues[1]}/${tagMatch.groupValues[2]}"
                } else {
                    "${if (sum <= 13) "S" else "B"}/${if (sum % 2 == 0) "E" else "O"}"
                }
                return Triple(Triple(d1, d2, d3), sum, tags)
            }
        }
        // Try across full text in case equation split across elements
        val match = EQUATION_REGEX.find(upperRaw) ?: return null
        val d1 = match.groupValues[1].toIntOrNull() ?: return null
        val d2 = match.groupValues[2].toIntOrNull() ?: return null
        val d3 = match.groupValues[3].toIntOrNull() ?: return null
        val sum = match.groupValues[4].toIntOrNull() ?: return null
        if (d1 in 0..9 && d2 in 0..9 && d3 in 0..9 && sum in 0..27 && d1 + d2 + d3 == sum) {
            val tags = "${if (sum <= 13) "S" else "B"}/${if (sum % 2 == 0) "E" else "O"}"
            return Triple(Triple(d1, d2, d3), sum, tags)
        }
        return null
    }

    private fun parseFallbackResult(
        lines: List<OcrLine>,
        elements: List<OcrElement>,
        frameH: Int
    ): Pair<Int, String>? {
        val tagLine = lines.firstOrNull { TAG_REGEX.containsMatchIn(it.text.uppercase()) }
        val tagMatch = tagLine?.let { TAG_REGEX.find(it.text.uppercase()) }
        val expectedSide = tagMatch?.groupValues?.getOrNull(1)
        val expectedParity = tagMatch?.groupValues?.getOrNull(2)

        // Centered big badge sits in lower half of sheet (around 0.58H..0.82H)
        val candidates = elements.mapNotNull { el ->
            val num = el.text.trim().toIntOrNull() ?: return@mapNotNull null
            if (num !in 0..27) return@mapNotNull null
            if (el.centerY < frameH * 0.45f || el.centerY > frameH * 0.86f) return@mapNotNull null
            val sideOk = expectedSide == null || (if (num <= 13) "S" else "B") == expectedSide
            val parityOk = expectedParity == null || (if (num % 2 == 0) "E" else "O") == expectedParity
            if (sideOk && parityOk) num to el.height else null
        }
        val best = candidates.maxByOrNull { it.second } ?: return null
        val sum = best.first
        val tags = "${if (sum <= 13) "S" else "B"}/${if (sum % 2 == 0) "E" else "O"}"
        return sum to tags
    }

    private fun extractCandidateGridDigits(
        elements: List<OcrElement>,
        frameW: Int,
        frameH: Int
    ): List<DigitToken> {
        val raw = elements.mapNotNull { el ->
            val txt = el.text.trim()
            if (!PLAIN_INT_REGEX.matches(txt)) return@mapNotNull null
            val num = txt.toIntOrNull() ?: return@mapNotNull null
            if (num !in 0..27) return@mapNotNull null
            // Grid lives below S/B/E/O header and above Senior/Play bar
            if (el.centerY < frameH * 0.48f || el.centerY > frameH * 0.88f) return@mapNotNull null
            if (el.centerX < frameW * 0.02f || el.centerX > frameW * 0.98f) return@mapNotNull null
            DigitToken(
                number = num,
                centerX = el.centerX.toFloat(),
                centerY = el.centerY.toFloat(),
                height = el.height.toFloat()
            )
        }
        if (raw.isEmpty()) return emptyList()

        // Filter out smaller "◆ 0" diamond counter tokens using non-zero header height reference
        val nonZeroHeights = raw.filter { it.number in 1..27 }.map { it.height }.sorted()
        val refHeight = nonZeroHeights.getOrNull(nonZeroHeights.size / 2) ?: return raw
        val minHeaderHeight = refHeight * 0.65f
        return raw.filter { it.height >= minHeaderHeight }
    }

    private fun triangulateGridGeometry(
        tokens: List<DigitToken>,
        frameW: Int,
        frameH: Int
    ): Lucky28GridGeometry? {
        // Use unique non-zero cells (1..27) as primary anchors so repeated "0" diamond counters never pollute
        val anchors = tokens.filter { it.number in 1..27 }
        if (anchors.size < 4) return null

        val minDx = frameW * 0.08f
        val maxDx = frameW * 0.19f
        val minDy = frameH * 0.032f
        val maxDy = frameH * 0.12f

        var bestInliers: List<Pair<DigitToken, Pair<Int, Int>>> = emptyList()
        var bestDx = 0f
        var bestDy = 0f
        var bestX0 = 0f
        var bestY0 = 0f

        val cap = anchors.take(40)
        for (i in cap.indices) {
            val a = cap[i]
            val colA = a.number % 7
            val rowA = a.number / 7
            for (j in (i + 1) until cap.size) {
                val b = cap[j]
                val colB = b.number % 7
                val rowB = b.number / 7
                if (colA == colB || rowA == rowB) continue

                val dx = (b.centerX - a.centerX) / (colB - colA).toFloat()
                val dy = (b.centerY - a.centerY) / (rowB - rowA).toFloat()
                if (dx !in minDx..maxDx || dy !in minDy..maxDy) continue
                val aspect = dx / dy
                if (aspect < 0.70f || aspect > 1.45f) continue

                val x0 = a.centerX - colA * dx
                val y0 = a.centerY - rowA * dy
                if (x0 < 0f || x0 > frameW * 0.30f) continue
                if (y0 < frameH * 0.35f || y0 > frameH * 0.80f) continue

                val tolX = dx * 0.24f
                val tolY = dy * 0.24f
                val inliers = mutableListOf<Pair<DigitToken, Pair<Int, Int>>>()
                val seenNums = HashSet<Int>()
                for (tok in tokens) {
                    if (tok.number in seenNums) continue
                    val r = tok.number / 7
                    val c = tok.number % 7
                    val predX = x0 + c * dx
                    val predY = y0 + r * dy
                    if (abs(tok.centerX - predX) <= tolX && abs(tok.centerY - predY) <= tolY) {
                        inliers.add(tok to (r to c))
                        seenNums.add(tok.number)
                    }
                }
                if (inliers.size > bestInliers.size) {
                    bestInliers = inliers
                    bestX0 = x0
                    bestDx = dx
                    bestY0 = y0
                    bestDy = dy
                }
            }
        }

        if (bestInliers.size < 4) return null

        // Refine linear fit x = x0 + c*dx, y = y0 + r*dy over all unique inliers
        val refX = fitLinearAxis(bestInliers.map { it.second.second.toFloat() to it.first.centerX })
        val refY = fitLinearAxis(bestInliers.map { it.second.first.toFloat() to it.first.centerY })
        val finalX0 = refX?.first ?: bestX0
        val finalDx = refX?.second?.takeIf { it in minDx..maxDx } ?: bestDx
        val finalY0 = refY?.first ?: bestY0
        val finalDy = refY?.second?.takeIf { it in minDy..maxDy } ?: bestDy

        return Lucky28GridGeometry(
            x0 = finalX0,
            dx = finalDx,
            y0 = finalY0,
            dy = finalDy,
            inlierCount = bestInliers.size,
            isCalibratedFromOcr = true
        )
    }

    private fun fitLinearAxis(points: List<Pair<Float, Float>>): Pair<Float, Float>? {
        if (points.size < 2) return null
        val n = points.size.toDouble()
        val sumX = points.sumOf { it.first.toDouble() }
        val sumY = points.sumOf { it.second.toDouble() }
        val meanX = sumX / n
        val meanY = sumY / n
        var num = 0.0
        var den = 0.0
        for ((x, y) in points) {
            val dx = x - meanX
            num += dx * (y - meanY)
            den += dx * dx
        }
        if (den < 1e-6) return null
        val slope = (num / den).toFloat()
        val intercept = (meanY - slope * meanX).toFloat()
        return intercept to slope
    }

    private fun deriveGeometryFromSbeo(
        elements: List<OcrElement>,
        frameW: Int,
        frameH: Int
    ): Lucky28GridGeometry? {
        val tabYs = elements.filter {
            it.text.trim().uppercase() in setOf("S", "B", "E", "O") &&
                it.centerY.toFloat() in (frameH * 0.40f)..(frameH * 0.65f)
        }.map { it.centerY }
        if (tabYs.isEmpty()) return null
        val tabCenterY = tabYs.average().toFloat()
        // In standard Lucky 28 layout, Row 0 number center sits ~0.043 * frameH below S/B/E/O center
        val estDx = frameW * 0.1364f
        val estDy = frameW * 0.1333f // nearly square grid spacing across aspect ratios
        val estX0 = frameW * 0.090f
        val estY0 = tabCenterY + estDy * 0.65f
        return Lucky28GridGeometry(
            x0 = estX0,
            dx = estDx,
            y0 = estY0,
            dy = estDy,
            inlierCount = 0,
            isCalibratedFromOcr = false
        )
    }

    private fun extractCountdownSeconds(
        elements: List<OcrElement>,
        lines: List<OcrLine>,
        frameH: Int,
        isResultVisible: Boolean
    ): Int? {
        val minY = if (isResultVisible) frameH * 0.40f else frameH * 0.42f
        val maxY = if (isResultVisible) frameH * 0.68f else frameH * 0.56f
        for (el in elements) {
            if (el.centerY < minY || el.centerY > maxY) continue
            val m = TIMER_REGEX.matchEntire(el.text.trim()) ?: continue
            val sec = m.groupValues[1].toIntOrNull()
            if (sec != null && sec in 0..60) return sec
        }
        for (line in lines) {
            if (line.centerY < minY || line.centerY > maxY) continue
            val m = TIMER_SEARCH_REGEX.find(line.text.trim()) ?: continue
            val sec = m.groupValues[1].toIntOrNull()
            if (sec != null && sec in 0..60) return sec
        }
        return null
    }

    private fun extractPoolDiamonds(lines: List<OcrLine>, frameW: Int, frameH: Int): Long? {
        var best: Long? = null
        for (line in lines) {
            if (line.centerY < frameH * 0.38f || line.centerY > frameH * 0.56f) continue
            if (line.centerX > frameW * 0.45f) continue
            val matches = POOL_NUMBER_REGEX.findAll(line.text)
            for (m in matches) {
                val rawDigits = m.value.replace(",", "")
                val value = rawDigits.toLongOrNull() ?: continue
                if (value >= 100L && (best == null || value > best)) {
                    best = value
                }
            }
        }
        return best
    }

    private fun extractPlayerCount(
        lines: List<OcrLine>,
        elements: List<OcrElement>,
        frameW: Int,
        frameH: Int
    ): Int? {
        val topLeftElements = elements.filter {
            it.centerY.toFloat() in (frameH * 0.38f)..(frameH * 0.52f) && it.centerX < frameW * 0.35f
        }.sortedBy { it.centerY }
        for (el in topLeftElements) {
            val txt = el.text.trim()
            if (PLAIN_INT_REGEX.matches(txt)) {
                val v = txt.toIntOrNull()
                if (v != null && v in 1..10000) return v
            }
        }
        for (line in lines) {
            if (line.centerY < frameH * 0.38f || line.centerY > frameH * 0.52f) continue
            if (line.centerX > frameW * 0.35f) continue
            val m = PLAIN_INT_REGEX.find(line.text.trim()) ?: continue
            val v = m.value.toIntOrNull()
            if (v != null && v in 1..10000) return v
        }
        return null
    }

    private fun extractWinnersCount(lines: List<OcrLine>, upperRaw: String): Int? {
        for (line in lines) {
            val u = line.text.uppercase()
            if (!u.contains("WINNER")) continue
            val m = WINNER_COUNT_REGEX.find(u)
            if (m != null) return m.groupValues[1].toIntOrNull()
        }
        val m = WINNER_COUNT_REGEX.find(upperRaw)
        return m?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    companion object {
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val PLAIN_INT_REGEX = Regex("^\\d{1,4}$")
        private val TIMER_REGEX = Regex("^(\\d{1,2})s$", RegexOption.IGNORE_CASE)
        private val TIMER_SEARCH_REGEX = Regex("\\b(\\d{1,2})s\\b", RegexOption.IGNORE_CASE)
        private val EQUATION_REGEX = Regex("(\\d)\\s*\\+\\s*(\\d)\\s*\\+\\s*(\\d)\\s*=?\\s*(\\d{1,2})")
        private val TAG_REGEX = Regex("\\b([SB])\\s*/\\s*([EO])\\b")
        private val POOL_NUMBER_REGEX = Regex("\\b\\d{1,3}(?:,\\d{3})+\\b|\\b\\d{4,10}\\b")
        private val WINNER_COUNT_REGEX = Regex("WINNERS?\\D{0,10}(\\d{1,5})")
    }
}
