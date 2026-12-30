package com.chamet.autologger.ocr

import com.chamet.autologger.ai.Lucky28PredictionEngine
import com.chamet.autologger.domain.model.Lucky28BrainState
import com.chamet.autologger.domain.model.Lucky28CellSnapshot
import com.chamet.autologger.domain.model.Lucky28FrameAnalysis
import com.chamet.autologger.domain.model.Lucky28GridGeometry
import com.chamet.autologger.domain.model.Lucky28PredictionResult
import com.chamet.autologger.domain.model.Lucky28Round
import com.chamet.autologger.domain.model.Lucky28TickState
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

data class Lucky28SessionUpdate(
    val statusMessage: String,
    val frameAnalysis: Lucky28FrameAnalysis,
    val prediction: Lucky28PredictionResult?,
    val roundRedNumbers: List<Int>,
    val liveRedNumbers: List<Int>,
    val loggedRound: Lucky28Round?,
    val updatedBrainState: Lucky28BrainState?,
    val isRoundCompleted: Boolean,
    val capturedFramesInRound: Int
)

/**
 * Stateful tracker for Lucky 28 (0-27) auto-screenshot capture.
 *
 * Accumulates every number that displays a red underline across all captured frames of the
 * active round so transient early-round red spikes are permanently excluded for that round.
 */
class Lucky28SessionTracker(
    private val engine: Lucky28PredictionEngine = Lucky28PredictionEngine()
) {
    private val roundRedNumbers = linkedSetOf<Int>()
    private val redFramesByNum = IntArray(28)
    private val yellowFramesByNum = IntArray(28)
    private val recentYellowWindows: Array<ArrayDeque<Double>> = Array(28) { ArrayDeque() }
    private var latestCells: List<Lucky28CellSnapshot> = emptyList()
    private var capturedFrameCount: Int = 0

    private var cachedGridGeometry: Lucky28GridGeometry? = null
    private var cachedFrameDims: Pair<Int, Int>? = null

    private var lastCountdownSec: Int? = null
    private var lastPoolDiamonds: Long? = null
    private var lastPlayerCount: Int? = null
    private var lastPrediction: Lucky28PredictionResult? = null

    private var roundCompleted: Boolean = false
    private var nonResultFramesSinceComplete: Int = 0
    private var lastLoggedResultSignature: String? = null
    private var lastLoggedAtMillis: Long = 0L

    fun getCachedGeometryFor(frameWidth: Int, frameHeight: Int): Lucky28GridGeometry? {
        return if (cachedFrameDims == (frameWidth to frameHeight)) cachedGridGeometry else null
    }

    fun getRoundRedNumbers(): Set<Int> = roundRedNumbers.toSet()

    fun getCurrentPrediction(): Lucky28PredictionResult? = lastPrediction

    fun resetRound() {
        roundRedNumbers.clear()
        redFramesByNum.fill(0)
        yellowFramesByNum.fill(0)
        recentYellowWindows.forEach { it.clear() }
        latestCells = emptyList()
        capturedFrameCount = 0
        lastCountdownSec = null
        lastPoolDiamonds = null
        lastPlayerCount = null
        lastPrediction = null
        roundCompleted = false
        nonResultFramesSinceComplete = 0
    }

    fun resetAll() {
        resetRound()
        cachedGridGeometry = null
        cachedFrameDims = null
        lastLoggedResultSignature = null
        lastLoggedAtMillis = 0L
    }

    fun processFrame(
        frame: Lucky28FrameAnalysis,
        frameWidth: Int,
        frameHeight: Int,
        history: List<Lucky28Round>,
        brainState: Lucky28BrainState,
        nowMillis: Long = System.currentTimeMillis()
    ): Lucky28SessionUpdate {
        if (frame.gridGeometry != null && frame.gridGeometry.isCalibratedFromOcr) {
            cachedGridGeometry = frame.gridGeometry
            cachedFrameDims = frameWidth to frameHeight
        }

        // Detect transition from completed round -> new betting round
        if (frame.isBettingGridVisible && !frame.isResultScreenVisible) {
            val leftFinish = roundCompleted && nonResultFramesSinceComplete >= 1
            val countdownRestarted = lastCountdownSec != null &&
                frame.countdownSeconds != null &&
                lastCountdownSec!! <= 6 &&
                frame.countdownSeconds >= 20
            val poolReset = lastPoolDiamonds != null &&
                frame.poolDiamonds != null &&
                lastPoolDiamonds!! > 1_000_000L &&
                frame.poolDiamonds < (lastPoolDiamonds!! * 0.25)

            if (leftFinish || countdownRestarted || poolReset) {
                resetRound()
            }
            if (roundCompleted) {
                nonResultFramesSinceComplete++
            }
        }

        // Accumulate active betting grid signals
        if (frame.isBettingGridVisible && frame.cells.size == 28 && !roundCompleted) {
            capturedFrameCount++
            val mergedCells = ArrayList<Lucky28CellSnapshot>(28)
            val prevByNum = latestCells.associateBy { it.number }

            for (cell in frame.cells) {
                val effectiveCell = if (cell.isMaskedByOverlay) {
                    prevByNum[cell.number] ?: cell
                } else {
                    cell
                }
                mergedCells.add(effectiveCell)

                if (!effectiveCell.isMaskedByOverlay) {
                    if (effectiveCell.isRedNow) {
                        roundRedNumbers.add(effectiveCell.number)
                        redFramesByNum[effectiveCell.number]++
                    }
                    if (effectiveCell.tickState == Lucky28TickState.YELLOW) {
                        yellowFramesByNum[effectiveCell.number]++
                    }
                    val q = recentYellowWindows[effectiveCell.number]
                    if (q.size >= 10) q.removeFirst()
                    q.addLast(effectiveCell.yellowOverflowRatio)
                }
            }
            latestCells = mergedCells
            frame.countdownSeconds?.let { lastCountdownSec = it }
            frame.poolDiamonds?.let { lastPoolDiamonds = it }
            frame.playerCount?.let { lastPlayerCount = it }

            val avgYel = DoubleArray(28) { idx ->
                val q = recentYellowWindows[idx]
                if (q.isEmpty()) 0.0 else q.average()
            }
            val signals = Lucky28PredictionEngine.RoundAggregateSignals(
                roundRedNumbers = roundRedNumbers.toSet(),
                liveRedNumbers = frame.liveRedNumbers,
                redFramesByNumber = redFramesByNum.copyOf(),
                yellowFramesByNumber = yellowFramesByNum.copyOf(),
                recentAvgYellowByNumber = avgYel,
                latestCells = latestCells,
                capturedFrameCount = capturedFrameCount
            )
            lastPrediction = engine.predict(signals, history, brainState)
        }

        // Handle result screen -> log round + update self-learning brain
        val resultSum = frame.resultSum
        if (frame.isResultScreenVisible && resultSum != null && resultSum in 0..27) {
            nonResultFramesSinceComplete = 0
            val digits = frame.resultDigits
            val sig = if (digits != null) {
                "${digits.first}+${digits.second}+${digits.third}=$resultSum"
            } else {
                "SUM=$resultSum|${frame.poolDiamonds ?: 0L}"
            }
            val isDuplicate = roundCompleted ||
                (sig == lastLoggedResultSignature && (nowMillis - lastLoggedAtMillis) < 25_000L)

            if (!isDuplicate) {
                val pred = lastPrediction
                val top8 = pred?.predictedNumbers.orEmpty()
                val status = when {
                    top8.isEmpty() -> "LOGGED"
                    top8.firstOrNull() == resultSum -> "TOP1 HIT"
                    resultSum in top8 -> "TOP8 HIT"
                    else -> "MISS"
                }
                val round = Lucky28Round(
                    timestampMillis = nowMillis,
                    formattedTimestamp = formatTimestamp(nowMillis),
                    digit1 = digits?.first,
                    digit2 = digits?.second,
                    digit3 = digits?.third,
                    winnerSum = resultSum,
                    sideTag = if (resultSum <= 13) "S" else "B",
                    parityTag = if (resultSum % 2 == 0) "E" else "O",
                    poolDiamonds = frame.poolDiamonds ?: lastPoolDiamonds,
                    playerCount = frame.playerCount ?: lastPlayerCount,
                    redExcludedNumbers = roundRedNumbers.sorted(),
                    predictedTop8 = top8,
                    predictedDetails = pred?.summaryLine.orEmpty(),
                    hitMissStatus = status,
                    wasWinnerInRedList = resultSum in roundRedNumbers
                )
                val updatedBrain = engine.updateBrainOnResult(
                    currentBrain = brainState,
                    prediction = pred,
                    actualWinnerSum = resultSum,
                    roundRedNumbers = roundRedNumbers.toSet()
                )
                roundCompleted = true
                lastLoggedResultSignature = sig
                lastLoggedAtMillis = nowMillis

                val redWarn = if (resultSum in roundRedNumbers) " (was in Red!)" else ""
                return Lucky28SessionUpdate(
                    statusMessage = "L28 Logged: ${round.digitsEquation} [$status]$redWarn",
                    frameAnalysis = frame,
                    prediction = pred,
                    roundRedNumbers = roundRedNumbers.sorted(),
                    liveRedNumbers = frame.liveRedNumbers.sorted(),
                    loggedRound = round,
                    updatedBrainState = updatedBrain,
                    isRoundCompleted = true,
                    capturedFramesInRound = capturedFrameCount
                )
            }

            return Lucky28SessionUpdate(
                statusMessage = "L28 Result: $resultSum (already logged) • Next round ready",
                frameAnalysis = frame,
                prediction = lastPrediction,
                roundRedNumbers = roundRedNumbers.sorted(),
                liveRedNumbers = emptyList(),
                loggedRound = null,
                updatedBrainState = null,
                isRoundCompleted = true,
                capturedFramesInRound = capturedFrameCount
            )
        }

        val statusMsg = when {
            frame.isBettingGridVisible -> {
                val timerTag = frame.countdownSeconds?.let { "${it}s • " }.orEmpty()
                val topPick = lastPrediction?.topPick?.number?.let { " • ★ #$it" }.orEmpty()
                "L28 Live: ${timerTag}Red=${roundRedNumbers.size} • Top8 Ready$topPick"
            }
            frame.isLucky28Screen -> "L28 detected — scanning grid..."
            else -> "Waiting for Lucky 28 screen (0-27)..."
        }

        return Lucky28SessionUpdate(
            statusMessage = statusMsg,
            frameAnalysis = frame,
            prediction = lastPrediction,
            roundRedNumbers = roundRedNumbers.sorted(),
            liveRedNumbers = frame.liveRedNumbers.sorted(),
            loggedRound = null,
            updatedBrainState = null,
            isRoundCompleted = roundCompleted,
            capturedFramesInRound = capturedFrameCount
        )
    }

    fun logManualWinner(
        winnerSum: Int,
        history: List<Lucky28Round>,
        brainState: Lucky28BrainState,
        nowMillis: Long = System.currentTimeMillis()
    ): Lucky28SessionUpdate? {
        if (winnerSum !in 0..27) return null
        val pred = lastPrediction
        val top8 = pred?.predictedNumbers.orEmpty()
        val status = when {
            top8.isEmpty() -> "LOGGED"
            top8.firstOrNull() == winnerSum -> "TOP1 HIT"
            winnerSum in top8 -> "TOP8 HIT"
            else -> "MISS"
        }
        val round = Lucky28Round(
            timestampMillis = nowMillis,
            formattedTimestamp = formatTimestamp(nowMillis),
            winnerSum = winnerSum,
            sideTag = if (winnerSum <= 13) "S" else "B",
            parityTag = if (winnerSum % 2 == 0) "E" else "O",
            poolDiamonds = lastPoolDiamonds,
            playerCount = lastPlayerCount,
            redExcludedNumbers = roundRedNumbers.sorted(),
            predictedTop8 = top8,
            predictedDetails = pred?.summaryLine.orEmpty(),
            hitMissStatus = status,
            wasWinnerInRedList = winnerSum in roundRedNumbers
        )
        val updatedBrain = engine.updateBrainOnResult(
            currentBrain = brainState,
            prediction = pred,
            actualWinnerSum = winnerSum,
            roundRedNumbers = roundRedNumbers.toSet()
        )
        roundCompleted = true
        lastLoggedResultSignature = "MANUAL=$winnerSum"
        lastLoggedAtMillis = nowMillis
        return Lucky28SessionUpdate(
            statusMessage = "L28 Manual Logged: $winnerSum [$status]",
            frameAnalysis = Lucky28FrameAnalysis(isLucky28Screen = true, isResultScreenVisible = true, resultSum = winnerSum),
            prediction = pred,
            roundRedNumbers = roundRedNumbers.sorted(),
            liveRedNumbers = emptyList(),
            loggedRound = round,
            updatedBrainState = updatedBrain,
            isRoundCompleted = true,
            capturedFramesInRound = capturedFrameCount
        )
    }

    companion object {
        fun formatTimestamp(millis: Long): String =
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(millis))
    }
}
