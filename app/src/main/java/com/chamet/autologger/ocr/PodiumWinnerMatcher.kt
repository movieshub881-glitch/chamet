package com.chamet.autologger.ocr

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class VisualPodiumMatch(
    val cardIndex: Int,
    val confidence: Double,
    val marginOverSecond: Double,
    val scores: List<Double>
)

/**
 * Pure-memory visual fallback detector for Chamet Race end-of-round popups.
 *
 * When the player wins ("YOU WIN" + "Reward <amount>"), Chamet does not render the winning
 * vehicle's name in text anywhere on screen — only the winning vehicle sprite standing on the
 * center glowing podium directly above "YOU WIN", matching one of the 3 horizontal betting cards
 * [Card 0, Card 1, Card 2] right above it.
 *
 * This matcher isolates the 3 card thumbnails and the podium vehicle sprite purely in memory
 * (using the un-contrasted ARGB bitmap in the same coordinate space as ML Kit OCR) and returns
 * the best-matching card index (0, 1, or 2) when confidence and margin are clear.
 */
object PodiumWinnerMatcher {

    private const val HUE_BINS = 24
    private const val SPATIAL_GRID_W = 12
    private const val SPATIAL_GRID_H = 8
    private const val MIN_BEST_SCORE_ANCHORED = 0.38
    private const val MIN_SCORE_MARGIN_ANCHORED = 0.04
    private const val MIN_BEST_SCORE_STRICT = 0.55
    private const val MIN_SCORE_MARGIN_STRICT = 0.10

    interface PixelGrid {
        val width: Int
        val height: Int
        fun rgb(x: Int, y: Int): Int
    }

    class ArrayPixelGrid(
        override val width: Int,
        override val height: Int,
        private val pixels: IntArray
    ) : PixelGrid {
        override fun rgb(x: Int, y: Int): Int = pixels[y * width + x]
    }

    fun matchWinningCard(
        colorBitmap: Bitmap,
        outcomeAnchorTopY: Int?,
        strictVisualOnly: Boolean = false,
        maskedRect: BitmapPreprocessor.MaskBounds? = null
    ): VisualPodiumMatch? {
        if (colorBitmap.isRecycled) return null
        val w = colorBitmap.width
        val h = colorBitmap.height
        if (w < 120 || h < 120) return null

        val pixels = IntArray(w * h)
        colorBitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return matchWinningCardInGrid(
            grid = ArrayPixelGrid(w, h, pixels),
            outcomeAnchorTopY = outcomeAnchorTopY,
            strictVisualOnly = strictVisualOnly,
            maskedRect = maskedRect
        )
    }

    fun matchWinningCardInGrid(
        grid: PixelGrid,
        outcomeAnchorTopY: Int?,
        strictVisualOnly: Boolean = false,
        maskedRect: BitmapPreprocessor.MaskBounds? = null
    ): VisualPodiumMatch? {
        val w = grid.width
        val h = grid.height
        if (w < 120 || h < 120) return null

        val anchorY = outcomeAnchorTopY?.coerceIn((h * 0.25f).toInt(), h - 4)
        val effectiveAnchorY = anchorY ?: (h * 0.86f).toInt()

        val cardBand = if (anchorY != null) {
            findThreeCardsBand(grid, anchorY = anchorY, broadFallback = false, maskedRect = maskedRect)
        } else {
            findThreeCardsBand(grid, anchorY = effectiveAnchorY, broadFallback = true, maskedRect = maskedRect)
        } ?: return null

        val (cy1, cy2, panelLeft, panelRight) = cardBand
        val panelW = (panelRight - panelLeft).coerceAtLeast(120)

        if (anchorY != null && anchorY < cy2 + (panelW * 0.18f).toInt()) {
            return null
        }

        val discTop = findGlowingPodiumDiscTop(
            grid = grid,
            cy2 = cy2,
            anchorY = effectiveAnchorY,
            panelLeft = panelLeft,
            panelW = panelW,
            maskedRect = maskedRect
        )

        val backdropOk = verifyDarkBluePodiumBackdrop(
            grid = grid,
            topY = cy2 + (panelW * 0.12f).toInt(),
            bottomY = (discTop ?: effectiveAnchorY) - 4,
            panelLeft = panelLeft,
            panelW = panelW,
            minRatio = if (strictVisualOnly) 0.58f else 0.45f,
            maskedRect = maskedRect
        )

        if (strictVisualOnly) {
            if (discTop == null || !backdropOk) return null
        } else if (discTop == null && !backdropOk) {
            return null
        }

        val resolvedDiscTop = discTop ?: (cy2 + ((effectiveAnchorY - cy2) * 0.68f).toInt())
        val py1 = max(cy2 + 6, resolvedDiscTop - (panelW * 0.21f).toInt())
        val py2 = max(py1 + 16, min(h - 2, resolvedDiscTop - 3))
        val px1 = (panelLeft + panelW * 0.32f).toInt().coerceIn(0, w - 2)
        val px2 = (panelLeft + panelW * 0.68f).toInt().coerceIn(px1 + 8, w)

        val podiumPoints = mutableListOf<FgPixel>()
        val step = if (panelW >= 700) 2 else 1
        var y = py1
        while (y < py2) {
            var x = px1
            while (x < px2) {
                if (maskedRect?.contains(x, y) != true) {
                    val pixel = grid.rgb(x, y)
                    val r = (pixel shr 16) and 0xFF
                    val g = (pixel shr 8) and 0xFF
                    val b = pixel and 0xFF
                    if (!isRoyalBluePodiumBackdrop(r, g, b)) {
                        podiumPoints.add(FgPixel(x, y, r, g, b))
                    }
                }
                x += step
            }
            y += step
        }

        if (podiumPoints.size < 30) {
            return null
        }

        val pTightBounds = computeDensityTrimmedBounds(podiumPoints, px1, py1, px2, py2)
        val podiumHsv = buildHueNeutralFeature(podiumPoints)
        val podiumSpatial = buildSpatialColorGrid(podiumPoints, pTightBounds)

        val cardScores = DoubleArray(3)
        val cardWidth = panelW.toFloat() / 3f

        for (ci in 0..2) {
            val cardLeft = (panelLeft + ci * cardWidth).toInt().coerceIn(0, w - 4)
            val cardRight = (panelLeft + (ci + 1) * cardWidth).toInt().coerceIn(cardLeft + 4, w)
            val cw = cardRight - cardLeft

            val bgRgb = estimateCardBackgroundRgb(grid, cardLeft + 4, cy1, cardRight - 4, cy2, maskedRect)
            if (bgRgb == null) {
                cardScores[ci] = 0.0
                continue
            }
            val (bgR, bgG, bgB) = bgRgb

            val ix1 = (cardLeft + cw * 0.02f).toInt().coerceIn(0, w - 2)
            val ix2 = (cardLeft + cw * 0.39f).toInt().coerceIn(ix1 + 4, w)
            val iy1 = (cy1 + 3).coerceIn(0, h - 2)
            val iy2 = (cy2 - 3).coerceIn(iy1 + 4, h)

            val cardPoints = mutableListOf<FgPixel>()
            for (cy in iy1 until iy2) {
                for (cx in ix1 until ix2) {
                    if (maskedRect?.contains(cx, cy) == true) continue
                    val pixel = grid.rgb(cx, cy)
                    val r = (pixel shr 16) and 0xFF
                    val g = (pixel shr 8) and 0xFF
                    val b = pixel and 0xFF
                    val diff = abs(r - bgR) + abs(g - bgG) + abs(b - bgB)
                    if (diff > 42) {
                        cardPoints.add(FgPixel(cx, cy, r, g, b))
                    }
                }
            }

            if (cardPoints.size < 20) {
                cardScores[ci] = 0.0
                continue
            }

            val cTightBounds = computeTightBounds(cardPoints, ix1, iy1, ix2, iy2)
            val cardHsv = buildHueNeutralFeature(cardPoints)
            val cardSpatial = buildSpatialColorGrid(cardPoints, cTightBounds)

            val hsvSim = dotProduct(podiumHsv, cardHsv)
            val spatialSim = max(0.0, dotProduct(podiumSpatial, cardSpatial))
            cardScores[ci] = 0.85 * hsvSim + 0.15 * spatialSim
        }

        val sortedIndices = (0..2).sortedByDescending { cardScores[it] }
        val bestIdx = sortedIndices[0]
        val secondIdx = sortedIndices[1]
        val bestScore = cardScores[bestIdx]
        val margin = bestScore - cardScores[secondIdx]

        val minScore = if (strictVisualOnly) MIN_BEST_SCORE_STRICT else MIN_BEST_SCORE_ANCHORED
        val minMargin = if (strictVisualOnly) MIN_SCORE_MARGIN_STRICT else MIN_SCORE_MARGIN_ANCHORED
        if (bestScore < minScore || margin < minMargin) {
            return null
        }

        return VisualPodiumMatch(
            cardIndex = bestIdx,
            confidence = bestScore,
            marginOverSecond = margin,
            scores = cardScores.toList()
        )
    }

    private data class CardBand(
        val top: Int,
        val bottom: Int,
        val panelLeft: Int,
        val panelRight: Int
    )

    private data class FgPixel(
        val x: Int,
        val y: Int,
        val r: Int,
        val g: Int,
        val b: Int
    )

    private data class IntBox(val left: Int, val top: Int, val right: Int, val bottom: Int)

    private fun findThreeCardsBand(
        grid: PixelGrid,
        anchorY: Int,
        broadFallback: Boolean,
        maskedRect: BitmapPreprocessor.MaskBounds?
    ): CardBand? {
        val w = grid.width
        val h = grid.height
        val searchTop = if (broadFallback) {
            (h * 0.22f).toInt().coerceIn(0, h - 16)
        } else {
            max(0, anchorY - (0.68f * w).toInt())
        }
        val searchBottom = if (broadFallback) {
            (h * 0.72f).toInt().coerceIn(searchTop + 16, h - 1)
        } else {
            min(h - 1, max(searchTop + 16, anchorY - (0.18f * w).toInt()))
        }

        val brightRows = mutableListOf<Int>()
        val xStep = max(4, w / 160)

        for (y in searchTop until searchBottom) {
            val thirdHits = IntArray(3)
            val thirdSteps = IntArray(3)
            for (ci in 0..2) {
                val tx1 = (ci * w / 3f + w * 0.02f).toInt().coerceIn(0, w - 1)
                val tx2 = ((ci + 1) * w / 3f - w * 0.02f).toInt().coerceIn(tx1 + 1, w)
                var x = tx1
                while (x < tx2) {
                    if (maskedRect?.contains(x, y) != true) {
                        val p = grid.rgb(x, y)
                        val r = (p shr 16) and 0xFF
                        val g = (p shr 8) and 0xFF
                        val b = p and 0xFF
                        thirdSteps[ci]++
                        if (minOf(r, g, b) > 188 && maxOf(r, g, b) > 218) {
                            thirdHits[ci]++
                        }
                    }
                    x += xStep
                }
            }
            var brightThirds = 0
            var totalHits = 0
            var totalSteps = 0
            for (ci in 0..2) {
                totalHits += thirdHits[ci]
                totalSteps += thirdSteps[ci]
                if (thirdSteps[ci] > 0 && thirdHits[ci] >= thirdSteps[ci] * 0.35f) {
                    brightThirds++
                }
            }
            if (brightThirds >= 2 && totalSteps > 0 && totalHits.toFloat() / totalSteps.toFloat() >= 0.38f) {
                brightRows.add(y)
            }
        }

        if (brightRows.isEmpty()) return null

        val clusters = mutableListOf<MutableList<Int>>()
        for (y in brightRows) {
            val last = clusters.lastOrNull()
            if (last == null || y > last.last() + 10) {
                clusters.add(mutableListOf(y))
            } else {
                last.add(y)
            }
        }

        val targetCardH = 0.10f * w
        val validClusters = clusters.filter { cluster ->
            val span = cluster.last() - cluster.first()
            span >= max(20, (0.045f * w).toInt()) && span <= (0.24f * w).toInt()
        }
        val bestCluster = (validClusters.ifEmpty { clusters })
            .minByOrNull { abs((it.last() - it.first()) - targetCardH) }
            ?: return null

        val cy1 = bestCluster.first()
        val cy2 = bestCluster.last()
        if (cy2 - cy1 < 16) return null

        // Measure actual horizontal span of the white card row (handles centered tablet modals cleanly)
        val probeY = ((cy1 * 0.25f + cy2 * 0.75f).toInt()).coerceIn(cy1, cy2)
        var minX = w
        var maxX = 0
        var x = 0
        while (x < w) {
            if (maskedRect?.contains(x, probeY) != true) {
                val p = grid.rgb(x, probeY)
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                if (minOf(r, g, b) > 188 && maxOf(r, g, b) > 218) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                }
            }
            x += 2
        }

        val panelLeft = if (minX < w * 0.20f) 0 else minX
        val panelRight = if (maxX > w * 0.80f) w else (maxX + 2).coerceAtMost(w)
        if (panelRight - panelLeft < (w * 0.50f).toInt()) {
            return CardBand(cy1, cy2, 0, w)
        }
        return CardBand(cy1, cy2, panelLeft, panelRight)
    }

    private fun findGlowingPodiumDiscTop(
        grid: PixelGrid,
        cy2: Int,
        anchorY: Int,
        panelLeft: Int,
        panelW: Int,
        maskedRect: BitmapPreprocessor.MaskBounds?
    ): Int? {
        val w = grid.width
        val h = grid.height
        val startY = min(h - 4, cy2 + (0.14f * panelW).toInt())
        val endY = min(h - 2, max(anchorY + (0.04f * panelW).toInt(), cy2 + (0.45f * panelW).toInt()))
        if (startY >= endY) return null

        val x1 = (panelLeft + panelW * 0.38f).toInt().coerceIn(0, w - 2)
        val x2 = (panelLeft + panelW * 0.62f).toInt().coerceIn(x1 + 4, w)
        val xStep = max(2, panelW / 300)

        for (y in startY until endY) {
            var cyanHits = 0
            var steps = 0
            var x = x1
            while (x < x2) {
                if (maskedRect?.contains(x, y) != true) {
                    val p = grid.rgb(x, y)
                    val r = (p shr 16) and 0xFF
                    val g = (p shr 8) and 0xFF
                    val b = p and 0xFF
                    steps++
                    if ((b >= 195 && g >= 145 && r <= 205) || (b >= 225 && g >= 200 && b >= r + 15)) {
                        cyanHits++
                    }
                }
                x += xStep
            }
            if (steps > 0 && cyanHits >= steps * 0.35f) {
                return y
            }
        }
        return null
    }

    private fun verifyDarkBluePodiumBackdrop(
        grid: PixelGrid,
        topY: Int,
        bottomY: Int,
        panelLeft: Int,
        panelW: Int,
        minRatio: Float = 0.45f,
        maskedRect: BitmapPreprocessor.MaskBounds?
    ): Boolean {
        val w = grid.width
        val h = grid.height
        val y1 = topY.coerceIn(0, h - 2)
        val y2 = bottomY.coerceIn(y1 + 2, h - 1)
        if (y2 <= y1 + 4) return false

        val yStep = max(4, (y2 - y1) / 12)
        var blueHits = 0
        var total = 0
        var y = y1
        while (y < y2) {
            for (frac in floatArrayOf(0.12f, 0.18f, 0.24f, 0.76f, 0.82f, 0.88f)) {
                val x = (panelLeft + panelW * frac).toInt().coerceIn(0, w - 1)
                if (maskedRect?.contains(x, y) == true) continue
                val p = grid.rgb(x, y)
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                total++
                if (isRoyalBluePodiumBackdrop(r, g, b)) {
                    blueHits++
                }
            }
            y += yStep
        }
        return total > 0 && blueHits.toFloat() / total.toFloat() >= minRatio
    }

    private fun estimateCardBackgroundRgb(
        grid: PixelGrid,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        maskedRect: BitmapPreprocessor.MaskBounds?
    ): Triple<Int, Int, Int>? {
        val safeX1 = x1.coerceIn(0, grid.width - 2)
        val safeX2 = x2.coerceIn(safeX1 + 2, grid.width - 1)
        val probeYs = intArrayOf(
            (y1 + 3).coerceIn(0, grid.height - 1),
            (y2 - 4).coerceIn(0, grid.height - 1)
        )
        var sumR = 0
        var sumG = 0
        var sumB = 0
        var count = 0

        for (py in probeYs) {
            var x = safeX1
            while (x < safeX2) {
                if (maskedRect?.contains(x, py) != true) {
                    val p = grid.rgb(x, py)
                    val r = (p shr 16) and 0xFF
                    val g = (p shr 8) and 0xFF
                    val b = p and 0xFF
                    if (minOf(r, g, b) > 188) {
                        sumR += r
                        sumG += g
                        sumB += b
                        count++
                    }
                }
                x += 5
            }
        }
        if (count < 5) return null
        return Triple(sumR / count, sumG / count, sumB / count)
    }

    private fun isRoyalBluePodiumBackdrop(r: Int, g: Int, b: Int): Boolean {
        if (g >= 75 || r >= 82 || b <= g + 48) return false
        val hue = rgbHueUnit(r, g, b)
        return hue in 0.56f..0.75f
    }

    private fun computeDensityTrimmedBounds(
        points: List<FgPixel>,
        fallbackLeft: Int,
        fallbackTop: Int,
        fallbackRight: Int,
        fallbackBottom: Int
    ): IntBox {
        val tight = computeTightBounds(points, fallbackLeft, fallbackTop, fallbackRight, fallbackBottom)
        if (points.size < 40) return tight
        val bw = (tight.right - tight.left).coerceAtLeast(1)
        val bh = (tight.bottom - tight.top).coerceAtLeast(1)
        val colBins = IntArray(24)
        val rowBins = IntArray(16)
        for (p in points) {
            colBins[((p.x - tight.left) * 24 / bw).coerceIn(0, 23)]++
            rowBins[((p.y - tight.top) * 16 / bh).coerceIn(0, 15)]++
        }
        val colThresh = max(2, (colBins.maxOrNull() ?: 0) / 10)
        val rowThresh = max(2, (rowBins.maxOrNull() ?: 0) / 10)
        val cMin = (0 until 24).firstOrNull { colBins[it] >= colThresh } ?: 0
        val cMax = (23 downTo 0).firstOrNull { colBins[it] >= colThresh } ?: 23
        val rMin = (0 until 16).firstOrNull { rowBins[it] >= rowThresh } ?: 0
        val rMax = (15 downTo 0).firstOrNull { rowBins[it] >= rowThresh } ?: 15
        val left = tight.left + (cMin * bw) / 24
        val right = (tight.left + ((cMax + 1) * bw) / 24).coerceAtLeast(left + 4)
        val top = tight.top + (rMin * bh) / 16
        val bottom = (tight.top + ((rMax + 1) * bh) / 16).coerceAtLeast(top + 4)
        return IntBox(left, top, right, bottom)
    }

    private fun computeTightBounds(
        points: List<FgPixel>,
        fallbackLeft: Int,
        fallbackTop: Int,
        fallbackRight: Int,
        fallbackBottom: Int
    ): IntBox {
        if (points.isEmpty()) {
            return IntBox(fallbackLeft, fallbackTop, fallbackRight, fallbackBottom)
        }
        var minX = Int.MAX_VALUE
        var minY = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        var maxY = Int.MIN_VALUE
        for (p in points) {
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
        }
        return IntBox(minX, minY, (maxX + 1).coerceAtLeast(minX + 1), (maxY + 1).coerceAtLeast(minY + 1))
    }

    private fun buildHueNeutralFeature(pixels: List<FgPixel>): DoubleArray {
        val vec = DoubleArray(HUE_BINS + 2)
        for (p in pixels) {
            val mx = maxOf(p.r, p.g, p.b)
            val mn = minOf(p.r, p.g, p.b)
            val sat = if (mx > 0) (mx - mn).toFloat() / mx.toFloat() else 0f
            val valNorm = mx / 255f
            if (sat < 0.22f) {
                if (valNorm < 0.30f) {
                    vec[HUE_BINS] += 0.30
                } else if (valNorm < 0.78f) {
                    vec[HUE_BINS + 1] += 0.18
                }
            } else {
                val hue = rgbHueUnit(p.r, p.g, p.b)
                val bin = (hue * HUE_BINS).toInt().coerceIn(0, HUE_BINS - 1)
                vec[bin] += 1.5 + sat * 4.5
            }
        }
        l2NormalizeInPlace(vec)
        return vec
    }

    private fun buildSpatialColorGrid(pixels: List<FgPixel>, bounds: IntBox): DoubleArray {
        val cellCount = SPATIAL_GRID_W * SPATIAL_GRID_H
        val vec = DoubleArray(cellCount * 3)
        val rSum = DoubleArray(cellCount)
        val gSum = DoubleArray(cellCount)
        val bSum = DoubleArray(cellCount)
        val counts = IntArray(cellCount)

        val bw = (bounds.right - bounds.left).coerceAtLeast(1)
        val bh = (bounds.bottom - bounds.top).coerceAtLeast(1)

        for (p in pixels) {
            val gx = ((p.x - bounds.left) * SPATIAL_GRID_W / bw).coerceIn(0, SPATIAL_GRID_W - 1)
            val gy = ((p.y - bounds.top) * SPATIAL_GRID_H / bh).coerceIn(0, SPATIAL_GRID_H - 1)
            val idx = gy * SPATIAL_GRID_W + gx
            rSum[idx] += p.r / 255.0
            gSum[idx] += p.g / 255.0
            bSum[idx] += p.b / 255.0
            counts[idx]++
        }

        for (i in 0 until cellCount) {
            val c = counts[i]
            if (c > 0) {
                vec[i * 3] = rSum[i] / c
                vec[i * 3 + 1] = gSum[i] / c
                vec[i * 3 + 2] = bSum[i] / c
            }
        }

        val mean = vec.average()
        for (i in vec.indices) {
            vec[i] -= mean
        }
        l2NormalizeInPlace(vec)
        return vec
    }

    private fun rgbHueUnit(r: Int, g: Int, b: Int): Float {
        val rf = r / 255f
        val gf = g / 255f
        val bf = b / 255f
        val mx = maxOf(rf, gf, bf)
        val mn = minOf(rf, gf, bf)
        val delta = mx - mn
        if (delta <= 1e-5f) return 0f
        val hRaw = when (mx) {
            rf -> ((gf - bf) / delta) % 6f
            gf -> ((bf - rf) / delta) + 2f
            else -> ((rf - gf) / delta) + 4f
        }
        var h = hRaw / 6f
        if (h < 0f) h += 1f
        return h
    }

    private fun l2NormalizeInPlace(vec: DoubleArray) {
        var sumSq = 0.0
        for (v in vec) sumSq += v * v
        if (sumSq > 0.0) {
            val norm = sqrt(sumSq)
            for (i in vec.indices) {
                vec[i] /= norm
            }
        }
    }

    private fun dotProduct(a: DoubleArray, b: DoubleArray): Double {
        var sum = 0.0
        val len = min(a.size, b.size)
        for (i in 0 until len) {
            sum += a[i] * b[i]
        }
        return sum
    }
}
