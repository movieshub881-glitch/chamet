package com.chamet.autologger.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint

object BitmapPreprocessor {

    /**
     * Crops away system status bar (top) and navigation bar (bottom) regions, scales very large
     * screenshots to a safe in-memory ceiling, and applies optional subtle contrast enhancement
     * without blowing out colored/glowing game outcome banners ("YOU WIN" / "YOU LOSE").
     *
     * Note: The caller owns recycling both input and output bitmaps. Zero files touch disk.
     */
    fun prepareForOcr(
        source: Bitmap,
        cropSystemBars: Boolean = true,
        enhanceContrast: Boolean = true
    ): Bitmap {
        val srcW = source.width.coerceAtLeast(1)
        val srcH = source.height.coerceAtLeast(1)

        val topCrop = if (cropSystemBars && srcH >= 400) (srcH * 0.03f).toInt() else 0
        val bottomCrop = if (cropSystemBars && srcH >= 400) (srcH * 0.05f).toInt() else 0
        val cropHeight = (srcH - topCrop - bottomCrop).coerceAtLeast(1)

        val cropped = if (topCrop > 0 || bottomCrop > 0) {
            Bitmap.createBitmap(source, 0, topCrop, srcW, cropHeight)
        } else {
            source.copy(Bitmap.Config.ARGB_8888, false)
        }

        // Bound max width to 1280px to reduce memory pressure while preserving crisp game font strokes
        val maxDim = 1280
        val scaled = if (cropped.width > maxDim) {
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
            return scaled
        }

        val enhanced = Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888)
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
        canvas.drawBitmap(scaled, 0f, 0f, paint)
        scaled.recycle()

        return enhanced
    }
}
