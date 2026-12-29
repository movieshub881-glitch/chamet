package com.chamet.autologger.ocr

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Rect
import com.chamet.autologger.data.local.MiniJson
import com.chamet.autologger.domain.model.TrackType
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Segment classifications produced by [TrackBarAnalyzer] across the horizontal track progress bar.
 */
enum class TrackBarSegmentType(val displayName: String) {
    EXP("Expressway"),
    HIGH("Highway"),
    DIRT("Dirt"),
    DESS("Desert"),
    BUMPY("Bumpy"),
    POT("Potholes"),
    UNKNOWN("Unknown");

    fun toTrackTypeOrNull(): TrackType? = when (this) {
        EXP -> TrackType.EXP
        HIGH -> TrackType.HIGH
        DIRT -> TrackType.DIRT
        DESS -> TrackType.DESS
        BUMPY -> TrackType.BUMPY
        POT -> TrackType.POT
        UNKNOWN -> null
    }

    companion object {
        fun fromTrackType(trackType: TrackType): TrackBarSegmentType = when (trackType) {
            TrackType.EXP -> EXP
            TrackType.HIGH -> HIGH
            TrackType.DIRT -> DIRT
            TrackType.DESS -> DESS
            TrackType.BUMPY -> BUMPY
            TrackType.POT -> POT
        }
    }
}

/** Normalized horizontal span (`0f..1f`) typically produced by OCR bounding boxes containing `"???"`. */
data class NormalizedXSpan(
    val startFraction: Float,
    val endFraction: Float
) {
    fun contains(fraction: Float): Boolean =
        fraction >= min(startFraction, endFraction) && fraction <= max(startFraction, endFraction)
}

/** Saved RGB/HSV/texture signature sampled from a real screenshot (e.g., Samsung AMOLED calibration). */
data class TrackColorSignature(
    val trackType: TrackType,
    val r: Int,
    val g: Int,
    val b: Int,
    val hue: Float,
    val saturation: Float,
    val value: Float,
    val textureVariance: Double = 0.0,
    val edgeDensity: Double = 0.0
) {
    fun toDisplayString(): String = String.format(
        Locale.US,
        "%s: RGB(%d,%d,%d) HSV(%.0f°, %.0f%%, %.0f%%)",
        TrackBarSegmentType.fromTrackType(trackType).displayName,
        r,
        g,
        b,
        hue,
        saturation * 100f,
        value * 100f
    )
}

/** Persisted track-bar crop bounds and per-track custom color signatures. */
data class TrackBarCalibration(
    val topYFraction: Float = DEFAULT_TOP_Y_FRACTION,
    val bottomYFraction: Float = DEFAULT_BOTTOM_Y_FRACTION,
    val leftXFraction: Float = DEFAULT_LEFT_X_FRACTION,
    val rightXFraction: Float = DEFAULT_RIGHT_X_FRACTION,
    val signatures: Map<TrackType, TrackColorSignature> = emptyMap()
) {
    val sanitized: TrackBarCalibration
        get() {
            val safeTop = topYFraction.coerceIn(0f, 0.90f)
            val safeBottom = bottomYFraction.coerceIn(safeTop + 0.01f, 1f)
            val safeLeft = leftXFraction.coerceIn(0f, 0.90f)
            val safeRight = rightXFraction.coerceIn(safeLeft + 0.05f, 1f)
            return copy(
                topYFraction = safeTop,
                bottomYFraction = safeBottom,
                leftXFraction = safeLeft,
                rightXFraction = safeRight
            )
        }

    companion object {
        const val DEFAULT_TOP_Y_FRACTION = 0.08f
        const val DEFAULT_BOTTOM_Y_FRACTION = 0.14f
        const val DEFAULT_LEFT_X_FRACTION = 0.06f
        const val DEFAULT_RIGHT_X_FRACTION = 0.94f
    }
}

/** Contiguous run of the same track segment across the scanned progress bar. */
data class TrackBarSegmentRun(
    val type: TrackBarSegmentType,
    val startFraction: Double,
    val endFraction: Double,
    val percent: Double
)

/** Complete result from scanning a single horizontal track progress bar strip. */
data class TrackBarAnalysisResult(
    val percentages: Map<TrackBarSegmentType, Double>,
    val segments: List<TrackBarSegmentRun>,
    val isDiscarded: Boolean = false,
    val discardReason: String = "",
    val blurScore: Double = 0.0,
    val transitionChurnRatio: Double = 0.0
) {
    /** Normalized percentages (0..100) for recognized tracks only (excluding [TrackBarSegmentType.UNKNOWN]). */
    val knownTrackPercentages: Map<TrackType, Double>
        get() {
            val raw = linkedMapOf<TrackType, Double>()
            for ((seg, pct) in percentages) {
                val track = seg.toTrackTypeOrNull() ?: continue
                if (pct > 0.0) raw[track] = pct
            }
            return raw
        }

    /** Formats percentages rounded to whole numbers summing cleanly to 100%, e.g. `Desert: 12%, Unknown: 88%`. */
    fun toFormattedSummary(): String {
        if (isDiscarded) return "DISCARDED ($discardReason)"
        if (percentages.isEmpty()) return "Unknown: 100%"

        val sorted = percentages.entries
            .filter { it.value > 0.0 }
            .sortedByDescending { it.value }
        if (sorted.isEmpty()) return "Unknown: 100%"

        val floored = sorted.map { it.key to it.value.toInt() }.toMutableList()
        var remainder = 100 - floored.sumOf { it.second }
        if (remainder != 0) {
            val byFrac = sorted.indices.sortedByDescending { idx ->
                sorted[idx].value - floored[idx].second
            }
            var i = 0
            while (remainder > 0 && byFrac.isNotEmpty()) {
                val idx = byFrac[i % byFrac.size]
                floored[idx] = floored[idx].first to (floored[idx].second + 1)
                remainder--
                i++
            }
            while (remainder < 0 && byFrac.isNotEmpty()) {
                val idx = byFrac[byFrac.size - 1 - (i % byFrac.size)]
                if (floored[idx].second > 0) {
                    floored[idx] = floored[idx].first to (floored[idx].second - 1)
                    remainder++
                }
                i++
            }
        }

        return floored
            .filter { it.second > 0 }
            .joinToString(", ") { (type, pct) -> "${type.displayName}: $pct%" }
    }
}

/**
 * Lightweight offline scanner using **HSV color ranges + horizontal edge/texture density**
 * strictly over the thin horizontal track progress bar strip at the top of the screen.
 *
 * Designed for zero-dependency JVM unit testing via [analyzeGrid], and strict memory safety via
 * [analyzeBitmap] (which always calls `bitmap.recycle()` immediately after pixel extraction).
 */
class TrackBarAnalyzer(
    private val minSegmentPercent: Double = DEFAULT_MIN_SEGMENT_PERCENT,
    private val maxTransitionChurnRatio: Double = DEFAULT_MAX_TRANSITION_CHURN,
    private val maxBlurAmbiguityRatio: Double = DEFAULT_MAX_BLUR_AMBIGUITY,
    private val calibratedMatchMaxDistance: Double = DEFAULT_CALIBRATED_MAX_DISTANCE
) {

    /**
     * Pure-Kotlin ARGB pixel grid so [TrackBarAnalyzer] runs cleanly on JVM unit tests without
     * Android runtime mocks.
     */
    class PixelGrid(
        val width: Int,
        val height: Int,
        val pixels: IntArray
    ) {
        init {
            require(width > 0 && height > 0) { "PixelGrid dimensions must be positive" }
            require(pixels.size >= width * height) { "Pixel buffer smaller than width * height" }
        }

        fun getPixel(x: Int, y: Int): Int = pixels[y * width + x]
    }

    /**
     * Pure-Kotlin RGB (0..255) to HSV conversion: hue in `0..360`, saturation & value in `0..1`.
     */
    data class HsvColor(val h: Float, val s: Float, val v: Float)

    private data class ColumnFeatures(
        val x: Int,
        val r: Int,
        val g: Int,
        val b: Int,
        val hsv: HsvColor,
        val meanLuma: Double,
        val localVariance: Double,
        val horizontalEdgeDensity: Double,
        val waveSignChanges: Int,
        val darkSpotRatio: Double,
        val colorSpread: Double,
        val contrastSpan: Double,
        val validPixelRatio: Double
    )

    private data class ColumnMatch(
        val type: TrackBarSegmentType,
        val confidence: Double,
        val isHardUnknown: Boolean = false
    )

    /**
     * Extracts the calibrated horizontal track-bar strip from [bitmap], **immediately recycles
     * [bitmap]** in a `finally` block, and runs the HSV + horizontal edge/texture analyzer.
     *
     * Callers must NOT reuse [bitmap] after invoking this method.
     */
    fun analyzeBitmap(
        bitmap: Bitmap,
        calibration: TrackBarCalibration = TrackBarCalibration(),
        unknownOcrSpans: List<NormalizedXSpan> = emptyList(),
        ocrContainsUnknownText: Boolean = false,
        maskedRectInBitmap: Rect? = null
    ): TrackBarAnalysisResult {
        val grid: PixelGrid
        val maskInStrip: Rect?
        try {
            if (bitmap.isRecycled || bitmap.width < 16 || bitmap.height < 16) {
                return discarded("Invalid or tiny bitmap")
            }
            val cal = calibration.sanitized
            val left = (bitmap.width * cal.leftXFraction).toInt().coerceIn(0, bitmap.width - 1)
            val right = (bitmap.width * cal.rightXFraction).toInt().coerceIn(left + 1, bitmap.width)
            val top = (bitmap.height * cal.topYFraction).toInt().coerceIn(0, bitmap.height - 1)
            val bottom = (bitmap.height * cal.bottomYFraction).toInt().coerceIn(top + 1, bitmap.height)
            val stripW = (right - left).coerceAtLeast(1)
            val stripH = (bottom - top).coerceAtLeast(1)

            val pixels = IntArray(stripW * stripH)
            bitmap.getPixels(pixels, 0, stripW, left, top, stripW, stripH)
            grid = PixelGrid(stripW, stripH, pixels)

            maskInStrip = maskedRectInBitmap?.let { rect ->
                val ml = (rect.left - left).coerceIn(0, stripW)
                val mt = (rect.top - top).coerceIn(0, stripH)
                val mr = (rect.right - left).coerceIn(ml, stripW)
                val mb = (rect.bottom - top).coerceIn(mt, stripH)
                if (mr > ml && mb > mt) Rect(ml, mt, mr, mb) else null
            }
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }

        val maskedBounds = maskInStrip?.let {
            BitmapPreprocessor.MaskBounds(it.left, it.top, it.right, it.bottom)
        }
        return analyzeGrid(
            strip = grid,
            calibration = calibration,
            unknownOcrSpans = unknownOcrSpans,
            ocrContainsUnknownText = ocrContainsUnknownText,
            maskedBounds = maskedBounds
        )
    }

    /**
     * Analyzes a pre-cropped horizontal track progress bar [PixelGrid].
     *
     * @param strip Cropped track progress bar pixels (width × height).
     * @param calibration Optional custom Y/X bounds and Samsung-calibrated RGB/HSV signatures.
     * @param unknownOcrSpans Normalized X spans (`0f..1f` within [strip]) where OCR detected `"???"`.
     * @param ocrContainsUnknownText If true and no explicit spans were supplied, hints that the bar
     *        contains unknown `"???"` sections (uniform/blank regions remain excluded from color matching).
     * @param maskedBounds Optional in-memory overlay mask region inside [strip] coordinates.
     */
    fun analyzeGrid(
        strip: PixelGrid,
        calibration: TrackBarCalibration = TrackBarCalibration(),
        unknownOcrSpans: List<NormalizedXSpan> = emptyList(),
        ocrContainsUnknownText: Boolean = false,
        maskedBounds: BitmapPreprocessor.MaskBounds? = null
    ): TrackBarAnalysisResult {
        val w = strip.width
        val h = strip.height
        if (w < MIN_STRIP_WIDTH || h < MIN_STRIP_HEIGHT) {
            return discarded("Strip too small (${w}x${h})")
        }

        // Mark OCR "???" spans first so color/texture windows never bleed excluded pixels into valid segments.
        val excludedOcrCols = BooleanArray(w) { x ->
            val normX = (x + 0.5f) / w.toFloat()
            unknownOcrSpans.any { it.contains(normX) }
        }

        // Trim top/bottom 10% border rows when height allows so rounded track bar frames don't skew stats.
        val yStart = if (h >= 8) (h * 0.10f).toInt() else 0
        val yEnd = if (h >= 8) (h * 0.90f).toInt().coerceAtLeast(yStart + 2) else h
        val windowHalf = (w / 60).coerceIn(1, 3)

        val columnFeatures = ArrayList<ColumnFeatures>(w)
        var overallLumaSum = 0.0
        var extremeDarkCols = 0
        var extremeWhiteCols = 0
        var validColCount = 0

        for (x in 0 until w) {
            val feat = extractColumnFeatures(
                strip = strip,
                centerX = x,
                yStart = yStart,
                yEnd = yEnd,
                windowHalf = windowHalf,
                maskedBounds = maskedBounds,
                excludedOcrCols = excludedOcrCols
            )
            columnFeatures.add(feat)
            if (feat.validPixelRatio >= 0.4) {
                validColCount++
                overallLumaSum += feat.meanLuma
                if (feat.hsv.v < 0.07f) extremeDarkCols++
                if (feat.hsv.v > 0.94f && feat.hsv.s < 0.06f) extremeWhiteCols++
            }
        }

        if (validColCount < MIN_STRIP_WIDTH && excludedOcrCols.count { !it } >= MIN_STRIP_WIDTH) {
            return discarded("Too few unmasked pixels in strip")
        }

        // Transition / blank / fade screen safeguard.
        val darkRatio = if (validColCount > 0) extremeDarkCols.toDouble() / validColCount else 0.0
        val whiteRatio = if (validColCount > 0) extremeWhiteCols.toDouble() / validColCount else 0.0
        if (darkRatio > 0.85 || whiteRatio > 0.85) {
            return discarded("Blank or faded transition frame")
        }

        // Measure inter-column RGB churn on RAW single-column means (unsmoothed) so alternating
        // transition noise / scrolling frames aren't hidden by the horizontal texture window.
        val rawColRgb = Array(w) { x ->
            computeRawColumnMeanRgb(strip, x, yStart, yEnd, maskedBounds)
        }
        var churnTransitions = 0
        var comparedCols = 0
        for (x in 1 until w) {
            if (excludedOcrCols[x - 1] || excludedOcrCols[x]) continue
            val prev = rawColRgb[x - 1] ?: continue
            val curr = rawColRgb[x] ?: continue
            comparedCols++
            val dr = abs(curr[0] - prev[0])
            val dg = abs(curr[1] - prev[1])
            val db = abs(curr[2] - prev[2])
            if ((dr + dg + db) / 3.0 > 28.0) {
                churnTransitions++
            }
        }
        val transitionChurnRatio = if (comparedCols > 0) {
            churnTransitions.toDouble() / comparedCols
        } else {
            0.0
        }
        if (transitionChurnRatio > maxTransitionChurnRatio) {
            return TrackBarAnalysisResult(
                percentages = emptyMap(),
                segments = emptyList(),
                isDiscarded = true,
                discardReason = String.format(
                    Locale.US,
                    "Transition/noisy frame (churn %.1f%%)",
                    transitionChurnRatio * 100.0
                ),
                transitionChurnRatio = transitionChurnRatio
            )
        }

        // Detect wide soft gradient smear (classic motion/fade blur across the bar).
        val blurScore = computeGradientBlurScore(columnFeatures)
        val rawMatches = ArrayList<ColumnMatch>(w)
        var nonHardUnknownCols = 0
        var ambiguousCols = 0

        val signatures = calibration.signatures
        for (x in 0 until w) {
            val feat = columnFeatures[x]
            val normX = (x + 0.5f) / w.toFloat()

            // Step 1: OCR "???" spans or uniform blank/masked area ALWAYS take priority.
            if (unknownOcrSpans.any { it.contains(normX) }) {
                rawMatches.add(ColumnMatch(TrackBarSegmentType.UNKNOWN, 1.0, isHardUnknown = true))
                continue
            }
            if (feat.validPixelRatio < 0.4 || isUniformBlankOrMasked(feat, ocrContainsUnknownText)) {
                rawMatches.add(ColumnMatch(TrackBarSegmentType.UNKNOWN, 1.0, isHardUnknown = true))
                continue
            }

            // Step 2: Color + texture matching (custom Samsung calibrated signatures first).
            val match = classifyColumn(feat, signatures)
            rawMatches.add(match)
            nonHardUnknownCols++
            if (match.type == TrackBarSegmentType.UNKNOWN) {
                ambiguousCols++
            }
        }

        val ambiguityRatio = if (nonHardUnknownCols > 0) {
            ambiguousCols.toDouble() / nonHardUnknownCols
        } else {
            0.0
        }

        // Discard frame if it looks smeared/blurry OR if too many non-blank columns failed to match any profile.
        if (blurScore >= BLUR_SMEAR_THRESHOLD && ambiguityRatio >= 0.35) {
            return TrackBarAnalysisResult(
                percentages = emptyMap(),
                segments = emptyList(),
                isDiscarded = true,
                discardReason = String.format(
                    Locale.US,
                    "Blurry frame (blur %.2f, ambiguous %.0f%%)",
                    blurScore,
                    ambiguityRatio * 100.0
                ),
                blurScore = blurScore,
                transitionChurnRatio = transitionChurnRatio
            )
        }
        if (nonHardUnknownCols >= MIN_STRIP_WIDTH && ambiguityRatio > maxBlurAmbiguityRatio) {
            return TrackBarAnalysisResult(
                percentages = emptyMap(),
                segments = emptyList(),
                isDiscarded = true,
                discardReason = String.format(
                    Locale.US,
                    "Too many ambiguous columns (%.0f%%)",
                    ambiguityRatio * 100.0
                ),
                blurScore = blurScore,
                transitionChurnRatio = transitionChurnRatio
            )
        }

        // Step 3: Light median-style smoothing of 1-column spikes so crisp boundaries stay sharp.
        val smoothed = smoothSingleColumnSpikes(rawMatches.map { it.type })

        // Step 4: Count raw percentages & drop tiny noise blips (< minSegmentPercent, default 3%).
        val totalCols = smoothed.size.toDouble()
        val rawCounts = LinkedHashMap<TrackBarSegmentType, Int>()
        for (type in smoothed) {
            rawCounts[type] = (rawCounts[type] ?: 0) + 1
        }

        val keptCounts = rawCounts.filterValues { count ->
            (count / totalCols) * 100.0 >= minSegmentPercent
        }
        val finalCounts = if (keptCounts.isNotEmpty()) keptCounts else mapOf(TrackBarSegmentType.UNKNOWN to smoothed.size)
        val keptSum = finalCounts.values.sum().toDouble()

        val percentages = LinkedHashMap<TrackBarSegmentType, Double>()
        for ((type, count) in finalCounts.entries.sortedByDescending { it.value }) {
            percentages[type] = (count / keptSum) * 100.0
        }

        val runs = buildSegmentRuns(smoothed, keptCounts.keys)

        return TrackBarAnalysisResult(
            percentages = percentages,
            segments = runs,
            isDiscarded = false,
            blurScore = blurScore,
            transitionChurnRatio = transitionChurnRatio
        )
    }

    /**
     * Samples the average RGB/HSV/texture signature around normalized coordinates (`0f..1f`) on
     * a calibration preview strip bitmap. Does NOT recycle [stripBitmap] (preview stays visible).
     */
    fun sampleSignatureFromStripBitmap(
        stripBitmap: Bitmap,
        trackType: TrackType,
        normX: Float,
        normY: Float
    ): TrackColorSignature? {
        if (stripBitmap.isRecycled || stripBitmap.width < 4 || stripBitmap.height < 4) return null
        val w = stripBitmap.width
        val h = stripBitmap.height
        val pixels = IntArray(w * h)
        stripBitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return sampleSignatureFromGrid(PixelGrid(w, h, pixels), trackType, normX, normY)
    }

    /** Pure-Kotlin signature sampler for JVM tests and calibration taps. */
    fun sampleSignatureFromGrid(
        strip: PixelGrid,
        trackType: TrackType,
        normX: Float,
        normY: Float
    ): TrackColorSignature {
        val cx = (normX.coerceIn(0f, 1f) * (strip.width - 1)).roundToInt()
        val cy = (normY.coerceIn(0f, 1f) * (strip.height - 1)).roundToInt()
        val rx = (strip.width / 40).coerceIn(2, 6)
        val ry = (strip.height / 6).coerceIn(1, 4)

        val x1 = (cx - rx).coerceAtLeast(0)
        val x2 = (cx + rx).coerceAtMost(strip.width - 1)
        val y1 = (cy - ry).coerceAtLeast(0)
        val y2 = (cy + ry).coerceAtMost(strip.height - 1)

        var rSum = 0.0
        var gSum = 0.0
        var bSum = 0.0
        var lumaSum = 0.0
        var lumaSqSum = 0.0
        var edgeSum = 0.0
        var edgeCount = 0
        var count = 0

        for (y in y1..y2) {
            var prevLuma = -1.0
            for (x in x1..x2) {
                val argb = strip.getPixel(x, y)
                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF
                val luma = luminance(r, g, b)
                rSum += r
                gSum += g
                bSum += b
                lumaSum += luma
                lumaSqSum += luma * luma
                count++
                if (prevLuma >= 0.0) {
                    edgeSum += abs(luma - prevLuma)
                    edgeCount++
                }
                prevLuma = luma
            }
        }

        val n = count.coerceAtLeast(1)
        val avgR = (rSum / n).roundToInt().coerceIn(0, 255)
        val avgG = (gSum / n).roundToInt().coerceIn(0, 255)
        val avgB = (bSum / n).roundToInt().coerceIn(0, 255)
        val hsv = rgbToHsv(avgR, avgG, avgB)
        val meanLuma = lumaSum / n
        val variance = ((lumaSqSum / n) - meanLuma * meanLuma).coerceAtLeast(0.0)
        val edgeDensity = if (edgeCount > 0) edgeSum / edgeCount else 0.0

        return TrackColorSignature(
            trackType = trackType,
            r = avgR,
            g = avgG,
            b = avgB,
            hue = hsv.h,
            saturation = hsv.s,
            value = hsv.v,
            textureVariance = variance,
            edgeDensity = edgeDensity
        )
    }

    private fun computeRawColumnMeanRgb(
        strip: PixelGrid,
        x: Int,
        yStart: Int,
        yEnd: Int,
        maskedBounds: BitmapPreprocessor.MaskBounds?
    ): IntArray? {
        var rSum = 0
        var gSum = 0
        var bSum = 0
        var count = 0
        for (y in yStart until yEnd) {
            if (maskedBounds?.contains(x, y) == true) continue
            val argb = strip.getPixel(x, y)
            if (((argb ushr 24) and 0xFF) < 128) continue
            rSum += (argb ushr 16) and 0xFF
            gSum += (argb ushr 8) and 0xFF
            bSum += argb and 0xFF
            count++
        }
        return if (count > 0) intArrayOf(rSum / count, gSum / count, bSum / count) else null
    }

    private fun extractColumnFeatures(
        strip: PixelGrid,
        centerX: Int,
        yStart: Int,
        yEnd: Int,
        windowHalf: Int,
        maskedBounds: BitmapPreprocessor.MaskBounds?,
        excludedOcrCols: BooleanArray
    ): ColumnFeatures {
        val xStart = (centerX - windowHalf).coerceAtLeast(0)
        val xEnd = (centerX + windowHalf).coerceAtMost(strip.width - 1)
        var totalSlots = 0

        var rSum = 0.0
        var gSum = 0.0
        var bSum = 0.0
        var rSqSum = 0.0
        var gSqSum = 0.0
        var bSqSum = 0.0
        var lumaSum = 0.0
        var lumaSqSum = 0.0
        var minLuma = 1.0
        var maxLuma = 0.0
        var validCount = 0

        var edgeSum = 0.0
        var edgeCount = 0
        var waveSignChanges = 0

        // Pass 1: aggregate mean RGB, luminance stats, horizontal edges & wave sign reversals.
        for (y in yStart until yEnd) {
            var prevLuma = -1.0
            var prevSign = 0
            for (x in xStart..xEnd) {
                if (excludedOcrCols[x]) {
                    prevLuma = -1.0
                    prevSign = 0
                    continue
                }
                totalSlots++
                if (maskedBounds?.contains(x, y) == true) {
                    prevLuma = -1.0
                    prevSign = 0
                    continue
                }
                val argb = strip.getPixel(x, y)
                val a = (argb ushr 24) and 0xFF
                if (a < 128) {
                    prevLuma = -1.0
                    prevSign = 0
                    continue
                }
                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF
                val rn = r / 255.0
                val gn = g / 255.0
                val bn = b / 255.0
                val luma = 0.299 * rn + 0.587 * gn + 0.114 * bn

                rSum += r
                gSum += g
                bSum += b
                rSqSum += rn * rn
                gSqSum += gn * gn
                bSqSum += bn * bn
                lumaSum += luma
                lumaSqSum += luma * luma
                if (luma < minLuma) minLuma = luma
                if (luma > maxLuma) maxLuma = luma
                validCount++

                if (prevLuma >= 0.0) {
                    val diff = luma - prevLuma
                    edgeSum += abs(diff)
                    edgeCount++
                    val sign = when {
                        diff > 0.035 -> 1
                        diff < -0.035 -> -1
                        else -> 0
                    }
                    if (sign != 0 && prevSign != 0 && sign != prevSign) {
                        waveSignChanges++
                    }
                    if (sign != 0) prevSign = sign
                }
                prevLuma = luma
            }
        }

        if (validCount == 0) {
            return ColumnFeatures(
                x = centerX,
                r = 0,
                g = 0,
                b = 0,
                hsv = HsvColor(0f, 0f, 0f),
                meanLuma = 0.0,
                localVariance = 0.0,
                horizontalEdgeDensity = 0.0,
                waveSignChanges = 0,
                darkSpotRatio = 0.0,
                colorSpread = 0.0,
                contrastSpan = 0.0,
                validPixelRatio = 0.0
            )
        }

        val n = validCount.toDouble()
        val avgR = (rSum / n).roundToInt().coerceIn(0, 255)
        val avgG = (gSum / n).roundToInt().coerceIn(0, 255)
        val avgB = (bSum / n).roundToInt().coerceIn(0, 255)
        val meanLuma = lumaSum / n
        val localVariance = ((lumaSqSum / n) - meanLuma * meanLuma).coerceAtLeast(0.0)
        val meanRn = (rSum / n) / 255.0
        val meanGn = (gSum / n) / 255.0
        val meanBn = (bSum / n) / 255.0
        val colorSpread = (
            ((rSqSum / n) - meanRn * meanRn).coerceAtLeast(0.0) +
                ((gSqSum / n) - meanGn * meanGn).coerceAtLeast(0.0) +
                ((bSqSum / n) - meanBn * meanBn).coerceAtLeast(0.0)
            ) / 3.0

        // Pass 2: count sharply darker spot pixels (pothole pits).
        val darkThreshold = (meanLuma - 0.16).coerceAtLeast(0.04)
        var darkSpotCount = 0
        for (y in yStart until yEnd) {
            for (x in xStart..xEnd) {
                if (excludedOcrCols[x]) continue
                if (maskedBounds?.contains(x, y) == true) continue
                val argb = strip.getPixel(x, y)
                if (((argb ushr 24) and 0xFF) < 128) continue
                val luma = luminance(
                    (argb ushr 16) and 0xFF,
                    (argb ushr 8) and 0xFF,
                    argb and 0xFF
                )
                if (luma < darkThreshold) {
                    darkSpotCount++
                }
            }
        }

        val avgRowWave = waveSignChanges.toDouble() / (yEnd - yStart).coerceAtLeast(1)

        return ColumnFeatures(
            x = centerX,
            r = avgR,
            g = avgG,
            b = avgB,
            hsv = rgbToHsv(avgR, avgG, avgB),
            meanLuma = meanLuma,
            localVariance = localVariance,
            horizontalEdgeDensity = if (edgeCount > 0) edgeSum / edgeCount else 0.0,
            waveSignChanges = avgRowWave.roundToInt(),
            darkSpotRatio = darkSpotCount / n,
            colorSpread = colorSpread,
            contrastSpan = (maxLuma - minLuma).coerceAtLeast(0.0),
            validPixelRatio = validCount.toDouble() / totalSlots.coerceAtLeast(1)
        )
    }

    private fun isUniformBlankOrMasked(feat: ColumnFeatures, ocrContainsUnknownText: Boolean): Boolean {
        if (feat.hsv.v < 0.06f) return true
        if (feat.hsv.v > 0.94f && feat.hsv.s < 0.06f) return true

        // Literally uniform flat solid fill (no surface texture at all) -> blank / masked / "???" background.
        val completelyFlat = feat.colorSpread < 0.00005 && feat.horizontalEdgeDensity < 0.002
        if (completelyFlat) {
            return true
        }
        // When OCR flagged "???" somewhere in the bar, treat flat neutral grey panels aggressively as UNKNOWN.
        if (ocrContainsUnknownText && feat.hsv.s < 0.08f && feat.localVariance < 0.0003) {
            return true
        }
        return false
    }

    private fun classifyColumn(
        feat: ColumnFeatures,
        signatures: Map<TrackType, TrackColorSignature>
    ): ColumnMatch {
        // 1. Custom Samsung-calibrated signatures take priority when within tolerance.
        if (signatures.isNotEmpty()) {
            var bestTrack: TrackType? = null
            var bestDist = Double.MAX_VALUE
            for ((track, sig) in signatures) {
                val dist = signatureDistance(feat, sig)
                if (dist < bestDist) {
                    bestDist = dist
                    bestTrack = track
                }
            }
            if (bestTrack != null && bestDist <= calibratedMatchMaxDistance) {
                val confidence = (1.0 - (bestDist / calibratedMatchMaxDistance)).coerceIn(0.4, 1.0)
                return ColumnMatch(TrackBarSegmentType.fromTrackType(bestTrack), confidence)
            }
        }

        // 2. Built-in 6 exact visual profiles (HSV + horizontal edge/texture density).
        val scores = arrayOf(
            TrackBarSegmentType.POT to scorePotholes(feat),
            TrackBarSegmentType.BUMPY to scoreBumpy(feat),
            TrackBarSegmentType.DESS to scoreDesert(feat),
            TrackBarSegmentType.DIRT to scoreDirt(feat),
            TrackBarSegmentType.EXP to scoreExpressway(feat),
            TrackBarSegmentType.HIGH to scoreHighway(feat)
        )

        var bestType = TrackBarSegmentType.UNKNOWN
        var bestScore = 0.0
        for ((type, score) in scores) {
            if (score > bestScore) {
                bestScore = score
                bestType = type
            }
        }

        return if (bestScore >= MIN_PROFILE_SCORE) {
            ColumnMatch(bestType, bestScore)
        } else {
            ColumnMatch(TrackBarSegmentType.UNKNOWN, 0.0)
        }
    }

    private fun signatureDistance(feat: ColumnFeatures, sig: TrackColorSignature): Double {
        val hDist = circularHueDistance(feat.hsv.h, sig.hue) / 180.0
        val sDist = abs(feat.hsv.s - sig.saturation).toDouble()
        val vDist = abs(feat.hsv.v - sig.value).toDouble()
        val dr = abs(feat.r - sig.r) / 255.0
        val dg = abs(feat.g - sig.g) / 255.0
        val db = abs(feat.b - sig.b) / 255.0
        val rgbDist = (dr + dg + db) / 3.0
        // Ignore hue distance when both colors are nearly neutral grey.
        val effectiveHDist = if (feat.hsv.s < 0.12f && sig.saturation < 0.12f) 0.0 else hDist
        return 0.30 * effectiveHDist + 0.20 * sDist + 0.25 * vDist + 0.25 * rgbDist
    }

    /** Expressway: Cool blue-grey / slate asphalt, low-moderate saturation, very low texture variance. */
    private fun scoreExpressway(f: ColumnFeatures): Double {
        val h = f.hsv.h
        val s = f.hsv.s
        val v = f.hsv.v
        if (h !in 180f..252f) return 0.0
        if (s !in 0.05f..0.46f) return 0.0
        if (v !in 0.18f..0.78f) return 0.0
        if (f.darkSpotRatio >= 0.07 || f.localVariance > 0.015) return 0.0

        val hueScore = triangleScore(h.toDouble(), 215.0, 38.0)
        val satScore = triangleScore(s.toDouble(), 0.22, 0.24)
        val valScore = triangleScore(v.toDouble(), 0.48, 0.32)
        val smoothScore = (1.0 - (f.localVariance / 0.012)).coerceIn(0.0, 1.0)
        return 0.34 * hueScore + 0.22 * satScore + 0.18 * valScore + 0.26 * smoothScore
    }

    /** Highway: Dark charcoal / neutral grey-black asphalt, very low saturation, smooth horizontal texture. */
    private fun scoreHighway(f: ColumnFeatures): Double {
        val s = f.hsv.s
        val v = f.hsv.v
        if (s > 0.16f) return 0.0
        if (v !in 0.08f..0.52f) return 0.0
        if (f.darkSpotRatio >= 0.06 || f.localVariance > 0.012) return 0.0

        val satScore = (1.0 - (s / 0.16)).coerceIn(0.0, 1.0)
        val valScore = triangleScore(v.toDouble(), 0.26, 0.24)
        val smoothScore = (1.0 - (f.horizontalEdgeDensity / 0.055)).coerceIn(0.0, 1.0)
        val varScore = (1.0 - (f.localVariance / 0.010)).coerceIn(0.0, 1.0)
        return 0.34 * satScore + 0.28 * valScore + 0.20 * smoothScore + 0.18 * varScore
    }

    /** Dirt: Warm muddy brown / reddish-tan soil, moderate saturation, medium texture variance. */
    private fun scoreDirt(f: ColumnFeatures): Double {
        val h = f.hsv.h
        val s = f.hsv.s
        val v = f.hsv.v
        if (h !in 8f..43f) return 0.0
        if (s !in 0.20f..0.72f) return 0.0
        if (v !in 0.18f..0.72f) return 0.0
        if (f.darkSpotRatio >= 0.12) return 0.0

        val hueScore = triangleScore(h.toDouble(), 25.0, 19.0)
        val satScore = triangleScore(s.toDouble(), 0.45, 0.28)
        val valScore = triangleScore(v.toDouble(), 0.46, 0.26)
        val texScore = triangleScore(f.localVariance, 0.008, 0.012).coerceAtLeast(0.35)
        return 0.30 * hueScore + 0.24 * satScore + 0.24 * valScore + 0.22 * texScore
    }

    /** Desert: Bright golden yellow / light sandy beige, moderate-high value, low texture variance. */
    private fun scoreDesert(f: ColumnFeatures): Double {
        val h = f.hsv.h
        val s = f.hsv.s
        val v = f.hsv.v
        if (h !in 32f..64f) return 0.0
        if (s !in 0.14f..0.85f) return 0.0
        if (v < 0.54f || v > 0.98f) return 0.0
        if (f.localVariance > 0.014) return 0.0

        val hueScore = triangleScore(h.toDouble(), 47.0, 18.0)
        val satScore = triangleScore(s.toDouble(), 0.42, 0.42)
        val valScore = ((v - 0.50) / 0.45).coerceIn(0.0, 1.0)
        val smoothScore = (1.0 - (f.localVariance / 0.014)).coerceIn(0.0, 1.0)
        return 0.28 * hueScore + 0.18 * satScore + 0.30 * valScore + 0.24 * smoothScore
    }

    /** Bumpy: Grey-brown stony road with horizontal wave/bump contrast. */
    private fun scoreBumpy(f: ColumnFeatures): Double {
        val h = f.hsv.h
        val s = f.hsv.s
        val v = f.hsv.v
        val isNeutralOrEarthy = s <= 0.16f || (h in 12f..55f && s <= 0.36f)
        if (!isNeutralOrEarthy) return 0.0
        if (v !in 0.20f..0.78f) return 0.0
        // Must exhibit horizontal bump/wave edge texture without being dominated by deep dark potholes.
        if (f.horizontalEdgeDensity < 0.032 || f.darkSpotRatio >= 0.11) return 0.0

        val edgeScore = ((f.horizontalEdgeDensity - 0.025) / 0.07).coerceIn(0.0, 1.0)
        val waveScore = (f.waveSignChanges / 2.0).coerceIn(0.25, 1.0)
        val valScore = triangleScore(v.toDouble(), 0.48, 0.28)
        val colorScore = if (s <= 0.16f) 0.78 else triangleScore(h.toDouble(), 32.0, 24.0)
        return 0.34 * edgeScore + 0.28 * waveScore + 0.18 * valScore + 0.20 * colorScore
    }

    /** Potholes: Dark grey/earthy surface with sharp dark spots (high local pixel variance). */
    private fun scorePotholes(f: ColumnFeatures): Double {
        val s = f.hsv.s
        val v = f.hsv.v
        val h = f.hsv.h
        val isDarkGreyOrEarthy = s <= 0.18f || (h in 10f..50f && s <= 0.38f)
        if (!isDarkGreyOrEarthy) return 0.0
        if (v !in 0.08f..0.58f) return 0.0
        if (f.darkSpotRatio < 0.07 || f.localVariance < 0.008 || f.contrastSpan < 0.22) return 0.0

        val spotScore = ((f.darkSpotRatio - 0.05) / 0.18).coerceIn(0.0, 1.0)
        val varScore = ((f.localVariance - 0.006) / 0.030).coerceIn(0.0, 1.0)
        val spanScore = ((f.contrastSpan - 0.18) / 0.40).coerceIn(0.0, 1.0)
        val valScore = (1.0 - (v / 0.62)).coerceIn(0.15, 1.0)
        return 0.36 * spotScore + 0.30 * varScore + 0.20 * spanScore + 0.14 * valScore
    }

    /**
     * Estimates how "smeared" horizontal transitions are (high fraction of gentle-but-nonzero
     * slopes across columns suggests motion blur or fade transitions).
     */
    private fun computeGradientBlurScore(features: List<ColumnFeatures>): Double {
        if (features.size < 6) return 0.0
        var softSlopeCount = 0
        var activeCount = 0
        for (i in 1 until features.size) {
            val prev = features[i - 1]
            val curr = features[i]
            if (prev.validPixelRatio < 0.4 || curr.validPixelRatio < 0.4) continue
            activeCount++
            val deltaLuma = abs(curr.meanLuma - prev.meanLuma)
            if (deltaLuma in 0.015..0.09) {
                softSlopeCount++
            }
        }
        return if (activeCount > 0) softSlopeCount.toDouble() / activeCount else 0.0
    }

    private fun smoothSingleColumnSpikes(types: List<TrackBarSegmentType>): List<TrackBarSegmentType> {
        if (types.size < 3) return types
        val out = types.toMutableList()
        for (i in 1 until types.size - 1) {
            if (types[i - 1] == types[i + 1] && types[i] != types[i - 1]) {
                out[i] = types[i - 1]
            }
        }
        return out
    }

    private fun buildSegmentRuns(
        smoothed: List<TrackBarSegmentType>,
        keptTypes: Set<TrackBarSegmentType>
    ): List<TrackBarSegmentRun> {
        if (smoothed.isEmpty()) return emptyList()
        val total = smoothed.size.toDouble()
        val runs = mutableListOf<TrackBarSegmentRun>()
        var runStart = 0
        var current = smoothed[0]
        for (i in 1..smoothed.size) {
            val next = smoothed.getOrNull(i)
            if (next != current) {
                if (current in keptTypes) {
                    val pct = ((i - runStart) / total) * 100.0
                    runs.add(
                        TrackBarSegmentRun(
                            type = current,
                            startFraction = runStart / total,
                            endFraction = i / total,
                            percent = pct
                        )
                    )
                }
                if (next != null) {
                    current = next
                    runStart = i
                }
            }
        }
        return runs
    }

    private fun discarded(reason: String) = TrackBarAnalysisResult(
        percentages = emptyMap(),
        segments = emptyList(),
        isDiscarded = true,
        discardReason = reason
    )

    /** Lightweight SharedPreferences store for Track Bar calibration (keeps other preference files untouched). */
    class CalibrationStore(context: Context) {
        private val prefs: SharedPreferences =
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        fun isEnabled(): Boolean = prefs.getBoolean(KEY_CALIBRATION_ENABLED, false)

        fun setEnabled(enabled: Boolean) {
            prefs.edit().putBoolean(KEY_CALIBRATION_ENABLED, enabled).apply()
        }

        fun load(): TrackBarCalibration {
            val topY = prefs.getFloat(KEY_TOP_Y, TrackBarCalibration.DEFAULT_TOP_Y_FRACTION)
            val bottomY = prefs.getFloat(KEY_BOTTOM_Y, TrackBarCalibration.DEFAULT_BOTTOM_Y_FRACTION)
            val leftX = prefs.getFloat(KEY_LEFT_X, TrackBarCalibration.DEFAULT_LEFT_X_FRACTION)
            val rightX = prefs.getFloat(KEY_RIGHT_X, TrackBarCalibration.DEFAULT_RIGHT_X_FRACTION)
            val sigJson = prefs.getString(KEY_SIGNATURES_JSON, "").orEmpty()
            return TrackBarCalibration(
                topYFraction = topY,
                bottomYFraction = bottomY,
                leftXFraction = leftX,
                rightXFraction = rightX,
                signatures = decodeSignatures(sigJson)
            ).sanitized
        }

        fun saveBounds(topYFraction: Float, bottomYFraction: Float) {
            val current = load().copy(topYFraction = topYFraction, bottomYFraction = bottomYFraction).sanitized
            prefs.edit()
                .putFloat(KEY_TOP_Y, current.topYFraction)
                .putFloat(KEY_BOTTOM_Y, current.bottomYFraction)
                .apply()
        }

        fun saveSignature(signature: TrackColorSignature) {
            val current = load()
            val updated = current.signatures.toMutableMap()
            updated[signature.trackType] = signature
            prefs.edit()
                .putString(KEY_SIGNATURES_JSON, encodeSignatures(updated))
                .apply()
        }

        fun reset() {
            prefs.edit()
                .putFloat(KEY_TOP_Y, TrackBarCalibration.DEFAULT_TOP_Y_FRACTION)
                .putFloat(KEY_BOTTOM_Y, TrackBarCalibration.DEFAULT_BOTTOM_Y_FRACTION)
                .putFloat(KEY_LEFT_X, TrackBarCalibration.DEFAULT_LEFT_X_FRACTION)
                .putFloat(KEY_RIGHT_X, TrackBarCalibration.DEFAULT_RIGHT_X_FRACTION)
                .remove(KEY_SIGNATURES_JSON)
                .apply()
        }

        private fun encodeSignatures(signatures: Map<TrackType, TrackColorSignature>): String {
            if (signatures.isEmpty()) return ""
            val map = linkedMapOf<String, Any?>()
            for ((track, sig) in signatures) {
                map[track.name] = linkedMapOf(
                    "r" to sig.r,
                    "g" to sig.g,
                    "b" to sig.b,
                    "h" to sig.hue.toDouble(),
                    "s" to sig.saturation.toDouble(),
                    "v" to sig.value.toDouble(),
                    "var" to sig.textureVariance,
                    "edge" to sig.edgeDensity
                )
            }
            return MiniJson.stringify(map)
        }

        private fun decodeSignatures(raw: String): Map<TrackType, TrackColorSignature> {
            if (raw.isBlank()) return emptyMap()
            val obj = MiniJson.parseObjectOrNull(raw) ?: return emptyMap()
            val result = linkedMapOf<TrackType, TrackColorSignature>()
            for ((key, value) in obj) {
                val track = TrackType.entries.firstOrNull { it.name.equals(key, ignoreCase = true) }
                    ?: continue
                val inner = value as? Map<*, *> ?: continue
                val r = (inner["r"] as? Number)?.toInt() ?: continue
                val g = (inner["g"] as? Number)?.toInt() ?: continue
                val b = (inner["b"] as? Number)?.toInt() ?: continue
                val h = (inner["h"] as? Number)?.toFloat() ?: rgbToHsv(r, g, b).h
                val s = (inner["s"] as? Number)?.toFloat() ?: rgbToHsv(r, g, b).s
                val v = (inner["v"] as? Number)?.toFloat() ?: rgbToHsv(r, g, b).v
                val variance = (inner["var"] as? Number)?.toDouble() ?: 0.0
                val edge = (inner["edge"] as? Number)?.toDouble() ?: 0.0
                result[track] = TrackColorSignature(
                    trackType = track,
                    r = r.coerceIn(0, 255),
                    g = g.coerceIn(0, 255),
                    b = b.coerceIn(0, 255),
                    hue = h,
                    saturation = s,
                    value = v,
                    textureVariance = variance,
                    edgeDensity = edge
                )
            }
            return result
        }

        companion object {
            private const val PREFS_NAME = "chamet_track_bar_calibration"
            private const val KEY_CALIBRATION_ENABLED = "track_bar_calibration_enabled"
            private const val KEY_TOP_Y = "track_bar_top_y"
            private const val KEY_BOTTOM_Y = "track_bar_bottom_y"
            private const val KEY_LEFT_X = "track_bar_left_x"
            private const val KEY_RIGHT_X = "track_bar_right_x"
            private const val KEY_SIGNATURES_JSON = "track_bar_signatures_json"
        }
    }

    companion object {
        const val DEFAULT_MIN_SEGMENT_PERCENT = 3.0
        const val DEFAULT_MAX_TRANSITION_CHURN = 0.42
        const val DEFAULT_MAX_BLUR_AMBIGUITY = 0.65
        const val DEFAULT_CALIBRATED_MAX_DISTANCE = 0.16
        private const val MIN_PROFILE_SCORE = 0.46
        private const val BLUR_SMEAR_THRESHOLD = 0.55
        private const val MIN_STRIP_WIDTH = 8
        private const val MIN_STRIP_HEIGHT = 2

        /** Pure-Kotlin RGB (0..255) to HSV (`h: 0..360`, `s: 0..1`, `v: 0..1`). */
        fun rgbToHsv(r: Int, g: Int, b: Int): HsvColor {
            val rf = r.coerceIn(0, 255) / 255f
            val gf = g.coerceIn(0, 255) / 255f
            val bf = b.coerceIn(0, 255) / 255f
            val cMax = max(rf, max(gf, bf))
            val cMin = min(rf, min(gf, bf))
            val delta = cMax - cMin

            val h = when {
                delta < 1e-6f -> 0f
                cMax == rf -> (60f * (((gf - bf) / delta) % 6f)).let { if (it < 0f) it + 360f else it }
                cMax == gf -> 60f * (((bf - rf) / delta) + 2f)
                else -> 60f * (((rf - gf) / delta) + 4f)
            }
            val s = if (cMax < 1e-6f) 0f else delta / cMax
            return HsvColor(h, s, cMax)
        }

        private fun circularHueDistance(h1: Float, h2: Float): Double {
            val diff = abs(h1 - h2).toDouble()
            return min(diff, 360.0 - diff)
        }

        private fun triangleScore(value: Double, center: Double, halfWidth: Double): Double {
            if (halfWidth <= 0.0) return 0.0
            return (1.0 - (abs(value - center) / halfWidth)).coerceIn(0.0, 1.0)
        }

        private fun luminance(r: Int, g: Int, b: Int): Double =
            (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
    }
}
