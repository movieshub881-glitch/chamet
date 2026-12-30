package com.chamet.autologger.ai

import com.chamet.autologger.domain.model.Lucky28BrainState
import com.chamet.autologger.domain.model.Lucky28CellSnapshot
import com.chamet.autologger.domain.model.Lucky28NumberPrediction
import com.chamet.autologger.domain.model.Lucky28PredictionResult
import com.chamet.autologger.domain.model.Lucky28Round
import com.chamet.autologger.domain.model.Lucky28TickState
import java.util.Locale
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Multi-factor Lucky 28 (0-27) Prediction Engine & Online Self-Learner.
 *
 * HARD INVARIANT:
 * Any number present in [roundRedNumbers] or [liveRedNumbers] (i.e. any number that displayed
 * a red underline indicator during the current round) is strictly blacklisted and NEVER predicted.
 */
class Lucky28PredictionEngine(
    private val softmaxTemperature: Double = 0.14
) {

    data class RoundAggregateSignals(
        val roundRedNumbers: Set<Int> = emptySet(),
        val liveRedNumbers: Set<Int> = emptySet(),
        val redFramesByNumber: IntArray = IntArray(28),
        val yellowFramesByNumber: IntArray = IntArray(28),
        val recentAvgYellowByNumber: DoubleArray = DoubleArray(28),
        val latestCells: List<Lucky28CellSnapshot> = emptyList(),
        val capturedFrameCount: Int = 0
    )

    fun predict(
        signals: RoundAggregateSignals,
        history: List<Lucky28Round> = emptyList(),
        brainState: Lucky28BrainState = Lucky28BrainState()
    ): Lucky28PredictionResult {
        val blacklisted = (signals.roundRedNumbers + signals.liveRedNumbers)
            .filter { it in 0..27 }
            .toSet()

        val safeNumbers = (0..27).filter { it !in blacklisted }
        val latestByNum = signals.latestCells.associateBy { it.number }

        val smallRedFrames = (0..13).sumOf { signals.redFramesByNumber.getOrElse(it) { 0 } } +
            (0..13).count { it in blacklisted } * 2
        val bigRedFrames = (14..27).sumOf { signals.redFramesByNumber.getOrElse(it) { 0 } } +
            (14..27).count { it in blacklisted } * 2
        val evenRedFrames = (0..27 step 2).sumOf { signals.redFramesByNumber.getOrElse(it) { 0 } } +
            (0..27 step 2).count { it in blacklisted } * 2
        val oddRedFrames = (1..27 step 2).sumOf { signals.redFramesByNumber.getOrElse(it) { 0 } } +
            (1..27 step 2).count { it in blacklisted } * 2

        val evenYellowFrames = (0..27 step 2).sumOf { signals.yellowFramesByNumber.getOrElse(it) { 0 } }
        val oddYellowFrames = (1..27 step 2).sumOf { signals.yellowFramesByNumber.getOrElse(it) { 0 } }

        val sbEdge = (smallRedFrames - bigRedFrames).toDouble() /
            max(1, smallRedFrames + bigRedFrames).toDouble()

        val eoRedDiff = (oddRedFrames - evenRedFrames).toDouble() /
            max(1, oddRedFrames + evenRedFrames).toDouble()
        val eoYelDiff = (oddYellowFrames - evenYellowFrames).toDouble() /
            max(1, oddYellowFrames + evenYellowFrames).toDouble()
        val eoEdge = 0.70 * eoRedDiff + 0.30 * eoYelDiff

        // Recent historical frequency & overdue balance (lightly damped so early rounds rely on live board)
        val orderedHistory = history.sortedWith(
            compareByDescending<Lucky28Round> { it.timestampMillis }.thenByDescending { it.id }
        )
        val recentWindow = orderedHistory.take(25)
        val recentFreq = IntArray(28)
        for (round in recentWindow) {
            if (round.winnerSum in 0..27) recentFreq[round.winnerSum]++
        }
        val lastSeenGap = IntArray(28) { recentWindow.size + 1 }
        recentWindow.forEachIndexed { idx, round ->
            if (round.winnerSum in 0..27 && lastSeenGap[round.winnerSum] > idx) {
                lastSeenGap[round.winnerSum] = idx
            }
        }

        val wDice = brainState.dicePriorWeight / 100.0
        val wBar = brainState.barSweetSpotWeight / 100.0
        val wSide = brainState.sideEdgeWeight / 100.0
        val wParity = brainState.parityEdgeWeight / 100.0
        val wLowYel = brainState.lowYellowWeight / 100.0
        val wHistNeigh = brainState.historyNeighborWeight / 100.0
        val wSum = (wDice + wBar + wSide + wParity + wLowYel + wHistNeigh).coerceAtLeast(1e-6)

        val candidates = safeNumbers.map { num ->
            val cell = latestByNum[num]
            val diceScore = WAYS_3_DIGITS[num] / 75.0
            val barScore = computeBarSweetSpotScore(cell)
            val recentAvgYel = signals.recentAvgYellowByNumber.getOrElse(num) {
                cell?.yellowOverflowRatio ?: 0.0
            }
            val lowYellowScore = (1.0 - max(0.0, recentAvgYel - 0.035) / 0.18).coerceIn(0.0, 1.0)

            val sideScore = (0.5 + if (num >= 14) 0.5 * sbEdge else -0.5 * sbEdge)
                .coerceIn(0.0, 1.0)
            val parityScore = (0.5 + if (num % 2 == 0) 0.5 * eoEdge else -0.5 * eoEdge)
                .coerceIn(0.0, 1.0)

            val neighReds = listOf(num - 1, num + 1).count { it in 0..27 && it in blacklisted }
            val neighborSafety = (1.0 - 0.35 * neighReds).coerceIn(0.0, 1.0)
            val historyScore = if (recentWindow.isEmpty()) {
                0.55
            } else {
                val expectedRate = WAYS_3_DIGITS[num] / 1000.0
                val obsRate = recentFreq[num].toDouble() / recentWindow.size.toDouble()
                val hotMomentum = ((obsRate + 0.04) / (expectedRate + 0.04)).coerceIn(0.4, 1.6) / 1.6
                val gapBonus = (lastSeenGap[num].toDouble() / (recentWindow.size + 1).toDouble())
                    .coerceIn(0.0, 1.0)
                (0.60 * hotMomentum + 0.40 * gapBonus).coerceIn(0.0, 1.0)
            }
            val histNeighScore = (0.70 * neighborSafety + 0.30 * historyScore).coerceIn(0.0, 1.0)

            val composite = (
                wDice * diceScore +
                    wBar * barScore +
                    wLowYel * lowYellowScore +
                    wSide * sideScore +
                    wParity * parityScore +
                    wHistNeigh * histNeighScore
                ) / wSum

            val reasonParts = buildList {
                if (cell != null) {
                    when (cell.tickState) {
                        Lucky28TickState.WHITE -> if (cell.whiteFillRatio in 0.38..0.60) {
                            add("SafeBar")
                        } else if (cell.whiteFillRatio > 0.72) {
                            add("Spike")
                        } else {
                            add("LowBar")
                        }
                        Lucky28TickState.YELLOW -> add(
                            String.format(Locale.US, "Yel%.0f%%", cell.yellowOverflowRatio * 100.0)
                        )
                        Lucky28TickState.NONE -> add("NoBar")
                        Lucky28TickState.RED -> add("Red")
                    }
                }
                if (num >= 14 && sbEdge > 0.10) add("BigEdge")
                else if (num <= 13 && sbEdge < -0.10) add("SmallEdge")
                if (num % 2 == 0 && eoEdge > 0.06) add("EvenEdge")
                else if (num % 2 == 1 && eoEdge < -0.06) add("OddEdge")
                add(String.format(Locale.US, "%.1f%%p", WAYS_3_DIGITS[num] / 10.0))
            }

            RawScoredNumber(
                number = num,
                compositeScore = composite,
                waysCount = WAYS_3_DIGITS[num],
                diceScore = diceScore,
                barScore = barScore,
                lowYellowScore = lowYellowScore,
                sideScore = sideScore,
                parityScore = parityScore,
                histNeighScore = histNeighScore,
                reasonTag = reasonParts.joinToString(" • ")
            )
        }.sortedByDescending { it.compositeScore }

        val maxComposite = candidates.maxOfOrNull { it.compositeScore } ?: 0.0
        val expWeights = candidates.map {
            exp((it.compositeScore - maxComposite) / softmaxTemperature.coerceAtLeast(0.05))
        }
        val expTotal = expWeights.sum().coerceAtLeast(1e-9)

        val ranked = candidates.mapIndexed { idx, item ->
            Lucky28NumberPrediction(
                number = item.number,
                winProbabilityPercent = (expWeights[idx] / expTotal) * 100.0,
                compositeScore = item.compositeScore,
                reasonTag = item.reasonTag,
                waysCount = item.waysCount,
                dicePriorScore = item.diceScore,
                barSweetSpotScore = item.barScore,
                lowYellowScore = item.lowYellowScore,
                sideEdgeScore = item.sideScore,
                parityEdgeScore = item.parityScore,
                historyNeighborScore = item.histNeighScore
            )
        }

        // Strict guarantee: NEVER include any red-marked number in top8Predictions
        val top8 = ranked
            .filter { it.number !in blacklisted }
            .take(8)

        val confidenceLabel = when {
            signals.capturedFrameCount >= 3 && blacklisted.size >= 8 -> "HIGH"
            signals.capturedFrameCount >= 1 && blacklisted.isNotEmpty() -> "MEDIUM"
            else -> "LOW"
        }

        val favoredSide = when {
            sbEdge > 0.12 -> "B favored (S heavily red)"
            sbEdge < -0.12 -> "S favored (B heavily red)"
            else -> "Balanced S/B"
        }
        val favoredPar = when {
            eoEdge > 0.08 -> "Even edge"
            eoEdge < -0.08 -> "Odd edge"
            else -> "Neutral E/O"
        }
        val summaryLine = "$favoredSide • $favoredPar • Excluded ${blacklisted.size} red"

        return Lucky28PredictionResult(
            top8Predictions = top8,
            allSafeRanked = ranked,
            roundRedExcluded = blacklisted.sorted(),
            liveRedNumbers = signals.liveRedNumbers.filter { it in 0..27 }.sorted(),
            safePoolNumbers = safeNumbers,
            smallRedPressure = smallRedFrames,
            bigRedPressure = bigRedFrames,
            evenRedPressure = evenRedFrames,
            oddRedPressure = oddRedFrames,
            confidenceLabel = confidenceLabel,
            summaryLine = summaryLine,
            brainSnapshot = brainState
        )
    }

    fun updateBrainOnResult(
        currentBrain: Lucky28BrainState,
        prediction: Lucky28PredictionResult?,
        actualWinnerSum: Int,
        roundRedNumbers: Set<Int>
    ): Lucky28BrainState {
        if (actualWinnerSum !in 0..27) return currentBrain
        val top8Nums = prediction?.predictedNumbers.orEmpty()
        val top1Num = top8Nums.firstOrNull()
        val isTop8Hit = actualWinnerSum in top8Nums
        val isTop1Hit = top1Num == actualWinnerSum
        val winnerAvoidedRed = actualWinnerSum !in roundRedNumbers

        val newEval = currentBrain.evaluatedCount + 1
        val newTop8Hits = currentBrain.top8HitCount + if (isTop8Hit) 1 else 0
        val newTop1Hits = currentBrain.top1HitCount + if (isTop1Hit) 1 else 0
        val newStreak = if (isTop8Hit) currentBrain.currentStreak + 1 else 0
        val newBestStreak = max(currentBrain.bestStreak, newStreak)
        val newRedSaved = currentBrain.redAvoidedSuccessCount + if (winnerAvoidedRed) 1 else 0

        val allRanked = prediction?.allSafeRanked.orEmpty()
        val winnerPred = allRanked.firstOrNull { it.number == actualWinnerSum }
        if (winnerPred == null || allRanked.size < 2) {
            return currentBrain.copy(
                evaluatedCount = newEval,
                top8HitCount = newTop8Hits,
                top1HitCount = newTop1Hits,
                currentStreak = newStreak,
                bestStreak = newBestStreak,
                redAvoidedSuccessCount = newRedSaved
            )
        }

        val others = allRanked.filter { it.number != actualWinnerSum }
        val avgDice = others.map { it.dicePriorScore }.average()
        val avgBar = others.map { it.barSweetSpotScore }.average()
        val avgSide = others.map { it.sideEdgeScore }.average()
        val avgPar = others.map { it.parityEdgeScore }.average()
        val avgLowYel = others.map { it.lowYellowScore }.average()
        val avgHist = others.map { it.historyNeighborScore }.average()

        val lr = 1.0
        val minW = 2.0
        var wDice = max(minW, currentBrain.dicePriorWeight + lr * (winnerPred.dicePriorScore - avgDice))
        var wBar = max(minW, currentBrain.barSweetSpotWeight + lr * (winnerPred.barSweetSpotScore - avgBar))
        var wSide = max(minW, currentBrain.sideEdgeWeight + lr * (winnerPred.sideEdgeScore - avgSide))
        var wPar = max(minW, currentBrain.parityEdgeWeight + lr * (winnerPred.parityEdgeScore - avgPar))
        var wYel = max(minW, currentBrain.lowYellowWeight + lr * (winnerPred.lowYellowScore - avgLowYel))
        var wHist = max(minW, currentBrain.historyNeighborWeight + lr * (winnerPred.historyNeighborScore - avgHist))

        val sum = (wDice + wBar + wSide + wPar + wYel + wHist).coerceAtLeast(1e-6)
        wDice = (wDice / sum) * 100.0
        wBar = (wBar / sum) * 100.0
        wSide = (wSide / sum) * 100.0
        wPar = (wPar / sum) * 100.0
        wYel = (wYel / sum) * 100.0
        wHist = (100.0 - (wDice + wBar + wSide + wPar + wYel)).coerceAtLeast(minW)

        return currentBrain.copy(
            dicePriorWeight = wDice,
            barSweetSpotWeight = wBar,
            sideEdgeWeight = wSide,
            parityEdgeWeight = wPar,
            lowYellowWeight = wYel,
            historyNeighborWeight = wHist,
            evaluatedCount = newEval,
            top8HitCount = newTop8Hits,
            top1HitCount = newTop1Hits,
            currentStreak = newStreak,
            bestStreak = newBestStreak,
            redAvoidedSuccessCount = newRedSaved
        )
    }

    private fun computeBarSweetSpotScore(cell: Lucky28CellSnapshot?): Double {
        if (cell == null) return 0.50
        return when (cell.tickState) {
            Lucky28TickState.RED -> 0.0
            Lucky28TickState.WHITE -> {
                val w = cell.whiteFillRatio
                when {
                    w > 0.72 -> 0.20 // sudden 100% spike anomaly
                    w >= 0.42 -> {
                        // Ideal sweet-spot just below/at the midpoint tick (~0.52)
                        val dist = kotlin.math.abs(w - 0.52)
                        (0.88 + 0.12 * (1.0 - min(1.0, dist / 0.15))).coerceIn(0.85, 1.0)
                    }
                    else -> (0.20 + 0.65 * (w / 0.42)).coerceIn(0.20, 0.85)
                }
            }
            Lucky28TickState.YELLOW -> {
                val y = cell.yellowOverflowRatio
                // Mild yellow (<= 0.06) is normal under group S/B bets; heavy yellow penalized
                max(0.05, 0.78 - max(0.0, y - 0.05) * 3.8)
            }
            Lucky28TickState.NONE -> 0.05
        }
    }

    private data class RawScoredNumber(
        val number: Int,
        val compositeScore: Double,
        val waysCount: Int,
        val diceScore: Double,
        val barScore: Double,
        val lowYellowScore: Double,
        val sideScore: Double,
        val parityScore: Double,
        val histNeighScore: Double,
        val reasonTag: String
    )

    companion object {
        /** Number of 3-digit (0..9) combinations summing to 0..27 (sum = 1000). */
        val WAYS_3_DIGITS: IntArray = IntArray(28).apply {
            for (a in 0..9) {
                for (b in 0..9) {
                    for (c in 0..9) {
                        this[a + b + c]++
                    }
                }
            }
        }
    }
}
