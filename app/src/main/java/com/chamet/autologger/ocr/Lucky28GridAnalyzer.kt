package com.chamet.autologger.ocr

import android.graphics.Bitmap
import com.chamet.autologger.domain.model.Lucky28CellSnapshot
import com.chamet.autologger.domain.model.Lucky28GridGeometry
import com.chamet.autologger.domain.model.Lucky28TickState
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pixel-level scanner for the 28 number cells (0-27) of Chamet's Lucky 28 game.
 *
 * Detects each cell's horizontal progress bar state:
 * - RED (full crimson/rose bar: over-exposed / house-loss risk -> NEVER predict)
 * - YELLOW (white bar crossing the threshold tick into yellow overflow)
 * - WHITE (safe fill at or below threshold tick)
 * - NONE (no visible bar)
 */
class Lucky28GridAnalyzer {

    interface PixelGrid {
        val width: Int
        val height: Int
        fun getPixel(x: Int, y: Int): Int
    }

    class BitmapPixelGrid(private val bitmap: Bitmap) : PixelGrid {
        override val width: Int = bitmap.width
        override val height: Int = bitmap.height
        private val pixels: IntArray = IntArray(width * height).also { buf ->
            bitmap.getPixels(buf, 0, width, 0, 0, width, height)
        }

        override fun getPixel(x: Int, y: Int): Int = pixels[y * width + x]
    }

    data class GridScanResult(
        val cells: List<Lucky28CellSnapshot>,
        val liveRedNumbers: Set<Int>,
        val visibleBarCount: Int,
        val maskedCellCount: Int
    )

    fun analyzeBitmap(
        bitmap: Bitmap,
        geometry: Lucky28GridGeometry,
        maskedRect: BitmapPreprocessor.MaskBounds? = null
    ): GridScanResult {
        if (bitmap.isRecycled || bitmap.width < 20 || bitmap.height < 20) {
            return GridScanResult(emptyList(), emptySet(), 0, 0)
        }
        return analyzeGrid(BitmapPixelGrid(bitmap), geometry, maskedRect)
    }

    fun analyzeGrid(
        grid: PixelGrid,
        geometry: Lucky28GridGeometry,
        maskedRect: BitmapPreprocessor.MaskBounds? = null
    ): GridScanResult {
        val w = grid.width
        val h = grid.height
        if (w < 20 || h < 20) return GridScanResult(emptyList(), emptySet(), 0, 0)

        val cells = ArrayList<Lucky28CellSnapshot>(28)
        val liveReds = linkedSetOf<Int>()
        var visibleBars = 0
        var maskedCells = 0

        val barHalfW = (geometry.dx * 0.305f).roundToInt().coerceAtLeast(6)
        val yOffsetFromNumCenter = geometry.dy * 0.448f
        val ySearchRadius = max(3, (geometry.dy * 0.045f).roundToInt())
        val tickVerticalOffset = max(2, (geometry.dy * 0.032f).roundToInt())

        for (num in 0..27) {
            val row = num / 7
            val col = num % 7
            val cx = geometry.centerXFor(col).roundToInt()
            val cy = geometry.centerYFor(row).roundToInt()

            val xStart = (cx - barHalfW).coerceIn(0, w - 1)
            val xEnd = (cx + barHalfW).coerceIn(xStart, w - 1)
            val barWidth = (xEnd - xStart + 1).coerceAtLeast(1)
            val nominalBarY = (cy + yOffsetFromNumCenter).roundToInt().coerceIn(0, h - 1)

            // Skip cell if floating overlay covers >= 40% of its bar width
            if (maskedRect != null) {
                var covered = 0
                val yCheckTop = (nominalBarY - tickVerticalOffset).coerceIn(0, h - 1)
                val yCheckBot = (nominalBarY + tickVerticalOffset).coerceIn(0, h - 1)
                val yOverlaps = !(yCheckBot < maskedRect.top || yCheckTop >= maskedRect.bottom)
                if (yOverlaps) {
                    for (x in xStart..xEnd) {
                        if (x >= maskedRect.left && x < maskedRect.right) covered++
                    }
                }
                if (covered.toFloat() / barWidth.toFloat() >= 0.40f) {
                    maskedCells++
                    cells.add(
                        Lucky28CellSnapshot(
                            number = num,
                            tickState = Lucky28TickState.NONE,
                            isRedNow = false,
                            isMaskedByOverlay = true
                        )
                    )
                    continue
                }
            }

            // Find the exact horizontal row inside [nominalBarY - ySearchRadius .. +ySearchRadius]
            // with maximum active bar signal (handles slight font/DPI differences)
            var bestY = nominalBarY
            var bestSignalScore = -1
            val yMin = (nominalBarY - ySearchRadius).coerceIn(0, h - 1)
            val yMax = (nominalBarY + ySearchRadius).coerceIn(0, h - 1)
            for (y in yMin..yMax) {
                var sig = 0
                for (x in xStart..xEnd) {
                    val px = grid.getPixel(x, y)
                    if (isRedBarPixel(px) || isYellowBarPixel(px) || isWhiteBarPixel(px)) {
                        sig++
                    }
                }
                if (sig > bestSignalScore) {
                    bestSignalScore = sig
                    bestY = y
                }
            }

            var redCols = 0
            var yellowCols = 0
            var whiteCols = 0

            val sampleYs = intArrayOf(
                bestY,
                (bestY + 1).coerceAtMost(h - 1),
                (bestY - 1).coerceAtLeast(0)
            )
            for (x in xStart..xEnd) {
                var colRed = false
                var colYellow = false
                var colWhite = false
                for (sy in sampleYs) {
                    val px = grid.getPixel(x, sy)
                    if (isRedBarPixel(px)) colRed = true
                    else if (isYellowBarPixel(px)) colYellow = true
                    else if (isWhiteBarPixel(px)) colWhite = true
                }
                when {
                    colRed -> redCols++
                    colYellow -> yellowCols++
                    colWhite -> whiteCols++
                }
            }

            // Inspect vertical tick mark above/below bar near midpoint (cx +/- 14% bar width)
            val tickXMin = (cx - (barHalfW * 0.25f).roundToInt()).coerceIn(xStart, xEnd)
            val tickXMax = (cx + (barHalfW * 0.25f).roundToInt()).coerceIn(tickXMin, xEnd)
            val tickAboveY = (bestY - tickVerticalOffset).coerceIn(0, h - 1)
            val tickBelowY = (bestY + tickVerticalOffset).coerceIn(0, h - 1)
            var tickRed = false
            var tickYellow = false
            var tickWhite = false
            for (x in tickXMin..tickXMax) {
                for (ty in intArrayOf(tickAboveY, tickBelowY)) {
                    val px = grid.getPixel(x, ty)
                    if (isRedBarPixel(px)) tickRed = true
                    else if (isYellowBarPixel(px)) tickYellow = true
                    else if (isWhiteBarPixel(px)) tickWhite = true
                }
            }

            val isRed = redCols >= max(6, (barWidth * 0.25f).roundToInt()) ||
                (redCols >= max(4, (barWidth * 0.14f).roundToInt()) && tickRed)

            val whiteRatio = (whiteCols.toDouble() / barWidth.toDouble()).coerceIn(0.0, 1.0)
            val yellowRatio = (yellowCols.toDouble() / barWidth.toDouble()).coerceIn(0.0, 1.0)

            val tickState = when {
                isRed -> Lucky28TickState.RED
                yellowCols >= 2 || (tickYellow && whiteCols >= 4) -> Lucky28TickState.YELLOW
                whiteCols >= max(3, (barWidth * 0.08f).roundToInt()) || tickWhite -> Lucky28TickState.WHITE
                else -> Lucky28TickState.NONE
            }

            val totalFill = if (isRed) 1.0 else (whiteRatio + yellowRatio).coerceIn(0.0, 1.0)
            if (tickState != Lucky28TickState.NONE) visibleBars++
            if (isRed) liveReds.add(num)

            cells.add(
                Lucky28CellSnapshot(
                    number = num,
                    tickState = tickState,
                    isRedNow = isRed,
                    whiteFillRatio = whiteRatio,
                    yellowOverflowRatio = yellowRatio,
                    totalFillRatio = totalFill,
                    isMaskedByOverlay = false
                )
            )
        }

        return GridScanResult(
            cells = cells,
            liveRedNumbers = liveReds,
            visibleBarCount = visibleBars,
            maskedCellCount = maskedCells
        )
    }

    companion object {
        fun isRedBarPixel(argb: Int): Boolean {
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            // Crimson/rose bar (~RGB 230,81,128) cleanly separated from purple grid (~RGB 100,57,136)
            return r >= 165 && g <= 135 && b <= 175 && (r - g) >= 55 && (r - b) >= 40
        }

        fun isYellowBarPixel(argb: Int): Boolean {
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            // Gold/yellow overflow (~RGB 250,200,66)
            return r >= 170 && g >= 135 && b <= 125 && (r - b) >= 55 && (g - b) >= 35
        }

        fun isWhiteBarPixel(argb: Int): Boolean {
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            return r >= 165 && g >= 165 && b >= 165 && abs(r - b) <= 55 && abs(r - g) <= 45
        }
    }
}
