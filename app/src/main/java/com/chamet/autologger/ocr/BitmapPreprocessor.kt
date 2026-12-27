package com.chamet.autologger.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint

object BitmapPreprocessor {

    data class PreparedFramePair(
        val ocrBitmap: Bitmap,
        val colorBitmap: Bitmap
    )

    /**
     * Crops away only the top status bar (never the bottom edge, because Chamet's Play-mode
     * "YOU LOSE / <CAR> won, Next 3 s" line sits near the very bottom of the sheet), scales
     * oversized screenshots to a safe in-memory ceiling, and produces aligned un-contrasted color
     * and contrast-enhanced OCR bitmaps in the exact same coordinate space.
     *
     * Caller owns recycling input and output bitmaps. Zero files touch disk.
     */
    fun prepareFrameBitmaps(
        source: Bitmap,
        cropSystemBars: Boolean = true,
        enhanceContrast: Boolean = true
    ): PreparedFramePair {
        val srcW = source.width.coerceAtLeast(1)
        val srcH = source.height.coerceAtLeast(1)

        // Never crop bottom edge: Play-mode "YOU LOSE / SUV won, Next 3 s" sits at ~96% height.
        val topCrop = if (cropSystemBars && srcH >= 400) (srcH * 0.02f).toInt() else 0
        val cropHeight = (srcH - topCrop).coerceAtLeast(1)

        val cropped = if (topCrop > 0) {
            Bitmap.createBitmap(source, 0, topCrop, srcW, cropHeight)
        } else {
            source.copy(Bitmap.Config.ARGB_8888, false)
        }

        // Bound max width to 1280px to reduce memory pressure while preserving crisp game font strokes
        val maxDim = 1280
        val colorBitmap = if (cropped.width > maxDim) {
            val ratio = maxDim.toFloat() / cropped.width.toFloat()
            val targetH = (cropped.height * ratio).toInt().coerceAtLeast(1)
            val resized = Bitmap.createScaledBitmap(cropped, maxDim, targetH, true)
            if (resized !== cropped) {
                cropped.recycle()
            }
            resized
        } else {
            cropped
        }

        if (!enhanceContrast) {
            return PreparedFramePair(ocrBitmap = colorBitmap, colorBitmap = colorBitmap)
        }

        val enhanced = Bitmap.createBitmap(
            colorBitmap.width,
            colorBitmap.height,
            Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(enhanced)
        val contrast = 1.14f
        val brightness = -8f
        val matrix = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, brightness,
                0f, contrast, 0f, 0f, brightness,
                0f, 0f, contrast, 0f, brightness,
                0f, 0f, 0f, 1f, 0f
            )
        )
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(matrix)
        }
        canvas.drawBitmap(colorBitmap, 0f, 0f, paint)

        return PreparedFramePair(ocrBitmap = enhanced, colorBitmap = colorBitmap)
    }

    fun prepareForOcr(
        source: Bitmap,
        cropSystemBars: Boolean = true,
        enhanceContrast: Boolean = true
    ): Bitmap {
        val pair = prepareFrameBitmaps(
            source = source,
            cropSystemBars = cropSystemBars,
            enhanceContrast = enhanceContrast
        )
        if (pair.ocrBitmap !== pair.colorBitmap && !pair.colorBitmap.isRecycled) {
            pair.colorBitmap.recycle()
        }
        return pair.ocrBitmap
    }
}
