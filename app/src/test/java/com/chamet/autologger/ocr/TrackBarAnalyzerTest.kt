package com.chamet.autologger.ocr

import com.chamet.autologger.domain.model.TrackType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class TrackBarAnalyzerTest {

    private val analyzer = TrackBarAnalyzer()

    @Test
    fun rgbToHsv_matchesKnownReferenceColors() {
        val red = TrackBarAnalyzer.rgbToHsv(255, 0, 0)
        assertEquals(0f, red.h, 0.5f)
        assertEquals(1f, red.s, 0.01f)
        assertEquals(1f, red.v, 0.01f)

        val slate = TrackBarAnalyzer.rgbToHsv(95, 118, 138)
        assertTrue(slate.h in 195f..220f)
        assertTrue(slate.s in 0.20f..0.40f)

        val desert = TrackBarAnalyzer.rgbToHsv(232, 200, 120)
        assertTrue(desert.h in 38f..50f)
        assertTrue(desert.v > 0.85f)
    }

    @Test
    fun analyzeGrid_identifiesAllSixVisualProfiles() {
        // Build a 180x20 strip with 30 columns per track (each 16.7% > 3%).
        val w = 180
        val h = 20
        val pixels = IntArray(w * h)
        val seg = 30

        fillExpressway(pixels, w, 0, seg, h)
        fillHighway(pixels, w, seg, seg * 2, h)
        fillDirt(pixels, w, seg * 2, seg * 3, h)
        fillDesert(pixels, w, seg * 3, seg * 4, h)
        fillBumpy(pixels, w, seg * 4, seg * 5, h)
        fillPotholes(pixels, w, seg * 5, seg * 6, h)

        val result = analyzer.analyzeGrid(TrackBarAnalyzer.PixelGrid(w, h, pixels))
        assertFalse("Expected valid frame, got discard: ${result.discardReason}", result.isDiscarded)

        // All 6 tracks should be detected and percentages should sum to 100%.
        assertEquals(100.0, result.percentages.values.sum(), 1e-4)
        for (expected in listOf(
            TrackBarSegmentType.EXP,
            TrackBarSegmentType.HIGH,
            TrackBarSegmentType.DIRT,
            TrackBarSegmentType.DESS,
            TrackBarSegmentType.BUMPY,
            TrackBarSegmentType.POT
        )) {
            val pct = result.percentages[expected] ?: 0.0
            assertTrue(
                "Expected $expected around 16.7%, got $pct% (all=${result.percentages})",
                abs(pct - 16.67) < 6.0
            )
        }
    }

    @Test
    fun analyzeGrid_formatsDesert12AndUnknown88WithOcrUnknownSpan() {
        val w = 200
        val h = 20
        val pixels = IntArray(w * h)

        // First 12% (24 columns) = Desert golden sand, remaining 88% = OCR "???" area (even with color underneath)
        fillDesert(pixels, w, 0, 24, h)
        fillDirt(pixels, w, 24, w, h)

        val result = analyzer.analyzeGrid(
            strip = TrackBarAnalyzer.PixelGrid(w, h, pixels),
            unknownOcrSpans = listOf(NormalizedXSpan(0.12f, 1.0f))
        )

        assertFalse("Expected valid frame, got: ${result.discardReason}", result.isDiscarded)
        assertEquals(12.0, result.percentages[TrackBarSegmentType.DESS] ?: 0.0, 1.5)
        assertEquals(88.0, result.percentages[TrackBarSegmentType.UNKNOWN] ?: 0.0, 1.5)
        assertEquals(100.0, result.percentages.values.sum(), 1e-4)
        assertEquals("Unknown: 88%, Desert: 12%", result.toFormattedSummary())
    }

    @Test
    fun analyzeGrid_filtersTinyNoiseBlipsUnderThreePercent() {
        val w = 200
        val h = 20
        val pixels = IntArray(w * h)

        // 196 cols Expressway (98%) + 4 cols Desert noise blip (2% < 3%)
        fillExpressway(pixels, w, 0, 196, h)
        fillDesert(pixels, w, 196, 200, h)

        val result = analyzer.analyzeGrid(TrackBarAnalyzer.PixelGrid(w, h, pixels))
        assertFalse(result.isDiscarded)
        assertEquals(100.0, result.percentages[TrackBarSegmentType.EXP] ?: 0.0, 1e-4)
        assertFalse(result.percentages.containsKey(TrackBarSegmentType.DESS))
    }

    @Test
    fun analyzeGrid_discardsBlackedOutTransitionFrame() {
        val w = 120
        val h = 16
        val pixels = IntArray(w * h) { argb(5, 5, 6) }
        val result = analyzer.analyzeGrid(TrackBarAnalyzer.PixelGrid(w, h, pixels))
        assertTrue(result.isDiscarded)
    }

    @Test
    fun analyzeGrid_discardsHighChurnTransitionNoiseFrame() {
        val w = 120
        val h = 16
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                pixels[y * w + x] = if (x % 2 == 0) argb(235, 200, 100) else argb(40, 60, 180)
            }
        }
        val result = analyzer.analyzeGrid(TrackBarAnalyzer.PixelGrid(w, h, pixels))
        assertTrue(result.isDiscarded)
        assertTrue(result.transitionChurnRatio > 0.42)
    }

    @Test
    fun analyzeGrid_usesCustomSamsungCalibratedSignatureFirst() {
        val w = 100
        val h = 18
        val pixels = IntArray(w * h)
        // Suppose Samsung OLED shifts Highway to a slight teal-tinted dark color RGB(50, 72, 74) with light grain
        for (y in 0 until h) {
            for (x in 0 until w) {
                val delta = if ((x + y) % 2 == 0) 2 else -2
                pixels[y * w + x] = argb(50 + delta, 72 + delta, 74 + delta)
            }
        }
        val grid = TrackBarAnalyzer.PixelGrid(w, h, pixels)

        val sampled = analyzer.sampleSignatureFromGrid(grid, TrackType.HIGH, normX = 0.5f, normY = 0.5f)
        val calibrated = TrackBarCalibration(signatures = mapOf(TrackType.HIGH to sampled))

        val result = analyzer.analyzeGrid(grid, calibration = calibrated)
        assertFalse(result.isDiscarded)
        assertEquals(100.0, result.percentages[TrackBarSegmentType.HIGH] ?: 0.0, 1e-4)
    }

    @Test
    fun analyzeGrid_treatsUniformFlatPlaceholderAsUnknown() {
        val w = 100
        val h = 18
        val pixels = IntArray(w * h)
        fillDesert(pixels, w, 0, 40, h)
        // Completely uniform flat solid gray placeholder (0 variance, 0 edges)
        for (y in 0 until h) {
            for (x in 40 until w) {
                pixels[y * w + x] = argb(120, 120, 120)
            }
        }

        val result = analyzer.analyzeGrid(TrackBarAnalyzer.PixelGrid(w, h, pixels))
        assertFalse(result.isDiscarded)
        assertEquals(40.0, result.percentages[TrackBarSegmentType.DESS] ?: 0.0, 2.0)
        assertEquals(60.0, result.percentages[TrackBarSegmentType.UNKNOWN] ?: 0.0, 2.0)
    }

    // --- Synthetic strip helpers matching the 6 visual profiles ---

    private fun fillExpressway(pixels: IntArray, w: Int, x0: Int, x1: Int, h: Int) {
        for (y in 0 until h) {
            for (x in x0 until x1) {
                val grain = if ((x + y) % 2 == 0) 2 else -2
                pixels[y * w + x] = argb(98 + grain, 118 + grain, 142 + grain)
            }
        }
    }

    private fun fillHighway(pixels: IntArray, w: Int, x0: Int, x1: Int, h: Int) {
        for (y in 0 until h) {
            for (x in x0 until x1) {
                val grain = if ((x + y) % 2 == 0) 2 else -2
                pixels[y * w + x] = argb(62 + grain, 64 + grain, 66 + grain)
            }
        }
    }

    private fun fillDirt(pixels: IntArray, w: Int, x0: Int, x1: Int, h: Int) {
        for (y in 0 until h) {
            for (x in x0 until x1) {
                val tex = ((x * 3 + y * 5) % 3 - 1) * 12
                pixels[y * w + x] = argb(138 + tex, 94 + tex, 62 + tex)
            }
        }
    }

    private fun fillDesert(pixels: IntArray, w: Int, x0: Int, x1: Int, h: Int) {
        for (y in 0 until h) {
            for (x in x0 until x1) {
                val grain = if ((x + y) % 2 == 0) 3 else -3
                pixels[y * w + x] = argb(232 + grain, 202 + grain, 128 + grain)
            }
        }
    }

    private fun fillBumpy(pixels: IntArray, w: Int, x0: Int, x1: Int, h: Int) {
        // Grey-brown stony road with alternating horizontal bump/wave contrast.
        for (y in 0 until h) {
            for (x in x0 until x1) {
                val wave = if (x % 2 == 0) 16 else -16
                pixels[y * w + x] = argb(122 + wave, 110 + wave, 96 + wave)
            }
        }
    }

    private fun fillPotholes(pixels: IntArray, w: Int, x0: Int, x1: Int, h: Int) {
        // Dark grey/earthy surface punctuated by sharp dark spots (high local variance).
        for (y in 0 until h) {
            for (x in x0 until x1) {
                val isPit = (x % 4 == 1 || x % 4 == 2) && (y % 4 == 1 || y % 4 == 2)
                pixels[y * w + x] = if (isPit) {
                    argb(18, 16, 15)
                } else {
                    argb(104, 96, 88)
                }
            }
        }
    }

    private fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
}
