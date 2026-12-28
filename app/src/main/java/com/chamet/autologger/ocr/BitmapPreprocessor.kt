package com.chamet.autologger.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect

object BitmapPreprocessor {

    data class MaskBounds(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int
    ) {
        fun contains(x: Int, y: Int): Boolean =
            x >= left && x < right && y >= top && y < bottom
    }

    data class PreparedFramePair(
        val ocrBitmap: Bitmap,
        val colorBitmap: Bitmap,
        val maskedOutputBounds: MaskBounds? = null
    )

    /**
     * Pure coordinate projection mapping a floating overlay window's screen-pixel Rect into the
     * cropped and scaled output bitmap coordinate space. Safe to unit-test on JVM.
     */
    fun computeOutputMaskBounds(
        sourceWidth: Int,
        sourceHeight: Int,
        topCropPx: Int,
        outputWidth: Int,
        outputHeight: Int,
        overlayLeft: Int,
        overlayTop: Int,
        overlayRight: Int,
        overlayBottom: Int,
        paddingPx: Int = 6
    ): MaskBounds? {
        if (sourceWidth <= 0 || sourceHeight <= 0 || outputWidth <= 0 || outputHeight <= 0) {
            return null
        }
        if (overlayRight <= overlayLeft || overlayBottom <= overlayTop) {
            return null
        }
        val cropH = (sourceHeight - topCropPx).coerceAtLeast(1)
        val scaleX = outputWidth.toFloat() / sourceWidth.toFloat()
        val scaleY = outputHeight.toFloat() / cropH.toFloat()

        val rawLeft = overlayLeft - paddingPx
        val rawTop = overlayTop - topCropPx - paddingPx
        val rawRight = overlayRight + paddingPx
        val rawBottom = overlayBottom - topCropPx + paddingPx

        val mLeft = (rawLeft * scaleX).toInt().coerceIn(0, outputWidth)
        val mTop = (rawTop * scaleY).toInt().coerceIn(0, outputHeight)
        val mRight = (rawRight * scaleX).toInt().coerceIn(mLeft, outputWidth)
        val mBottom = (rawBottom * scaleY).toInt().coerceIn(mTop, outputHeight)

        if (mRight - mLeft < 4 || mBottom - mTop < 4) {
            return null
        }
        return MaskBounds(mLeft, mTop, mRight, mBottom)
    }

    /**
     * Crops away only the top status bar (never the bottom edge, because Chamet's Play-mode
     * "YOU LOSE / <CAR> won, Next 3 s" line sits near the very bottom of the sheet), scales
     * oversized screenshots to a safe in-memory ceiling, masks out any visible floating overlay
     * region in memory so the overlay never needs to hide/blink, and produces aligned color and
     * contrast-enhanced OCR bitmaps in the exact same coordinate space.
     *
     * Caller owns recycling input and output bitmaps. Zero files touch disk.
     */
    fun prepareFrameBitmaps(
        source: Bitmap,
        cropSystemBars: Boolean = true,
        enhanceContrast: Boolean = true,
        overlayBoundsInScreen: Rect? = null
    ): PreparedFramePair {
        val srcW = source.width.coerceAtLeast(1)
        val srcH = source.height.coerceAtLeast(1)

        // Never crop bottom edge: Play-mode "YOU LOSE / SUV won, Next 3 s" sits at ~96% height.
        val topCrop = if (cropSystemBars && srcH >= 400) (srcH * 0.02f).toInt() else 0
        val cropHeight = (srcH - topCrop).coerceAtLeast(1)

        val cropped = if (topCrop > 0) {
            Bitmap.createBitmap(source, 0, topCrop, srcW, cropHeight)
        } else {
            source.copy(Bitmap.Config.ARGB_8888, true)
        }

        // Bound max width to 1280px to reduce memory pressure while preserving crisp game font strokes
        val maxDim = 1280
        var colorBitmap = if (cropped.width > maxDim) {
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

        val maskedOutputBounds = overlayBoundsInScreen?.let { rect ->
            computeOutputMaskBounds(
                sourceWidth = srcW,
                sourceHeight = srcH,
                topCropPx = topCrop,
                outputWidth = colorBitmap.width,
                outputHeight = colorBitmap.height,
                overlayLeft = rect.left,
                overlayTop = rect.top,
                overlayRight = rect.right,
                overlayBottom = rect.bottom
            )
        }

        if (maskedOutputBounds != null) {
            if (!colorBitmap.isMutable) {
                val mutableCopy = colorBitmap.copy(Bitmap.Config.ARGB_8888, true)
                colorBitmap.recycle()
                colorBitmap = mutableCopy
            }
            val maskPaint = Paint().apply {
                color = Color.rgb(10, 14, 24)
                style = Paint.Style.FILL
            }
            Canvas(colorBitmap).drawRect(
                maskedOutputBounds.left.toFloat(),
                maskedOutputBounds.top.toFloat(),
                maskedOutputBounds.right.toFloat(),
                maskedOutputBounds.bottom.toFloat(),
                maskPaint
            )
        }

        if (!enhanceContrast) {
            return PreparedFramePair(
                ocrBitmap = colorBitmap,
                colorBitmap = colorBitmap,
                maskedOutputBounds = maskedOutputBounds
            )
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

        return PreparedFramePair(
            ocrBitmap = enhanced,
            colorBitmap = colorBitmap,
            maskedOutputBounds = maskedOutputBounds
        )
    }

    /**
     * Computes scaled dimensions bounding max(width, height) <= [maxDimensionPx] without upscaling.
     * Safe for JVM unit testing.
     */
    fun computeScaledDimensions(
        width: Int,
        height: Int,
        maxDimensionPx: Int = DEFAULT_VISION_MAX_DIM_PX
    ): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 1 to 1
        val ceiling = maxDimensionPx.coerceAtLeast(64)
        val maxSide = maxOf(width, height)
        if (maxSide <= ceiling) return width to height
        val scale = ceiling.toFloat() / maxSide.toFloat()
        val targetW = (width * scale).toInt().coerceAtLeast(1)
        val targetH = (height * scale).toInt().coerceAtLeast(1)
        return targetW to targetH
    }

    /**
     * Compresses an already-masked color bitmap into a Base64-encoded JPEG scaled to ~720px max
     * side strictly in memory, immediately recycling any temporary scaled bitmap.
     */
    fun encodeMaskedJpegBase64(
        maskedColorBitmap: Bitmap,
        maxDimensionPx: Int = DEFAULT_VISION_MAX_DIM_PX,
        jpegQuality: Int = DEFAULT_VISION_JPEG_QUALITY
    ): String? {
        if (maskedColorBitmap.isRecycled) return null
        val (targetW, targetH) = computeScaledDimensions(
            width = maskedColorBitmap.width,
            height = maskedColorBitmap.height,
            maxDimensionPx = maxDimensionPx
        )
        var scaledTemp: Bitmap? = null
        return try {
            val encodeSource = if (targetW != maskedColorBitmap.width || targetH != maskedColorBitmap.height) {
                Bitmap.createScaledBitmap(maskedColorBitmap, targetW, targetH, true).also {
                    if (it !== maskedColorBitmap) scaledTemp = it
                }
            } else {
                maskedColorBitmap
            }
            val baos = java.io.ByteArrayOutputStream()
            encodeSource.compress(
                Bitmap.CompressFormat.JPEG,
                jpegQuality.coerceIn(40, 95),
                baos
            )
            android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)
        } catch (_: Throwable) {
            null
        } finally {
            scaledTemp?.let { tmp ->
                if (!tmp.isRecycled) tmp.recycle()
            }
        }
    }

    fun prepareForOcr(
        source: Bitmap,
        cropSystemBars: Boolean = true,
        enhanceContrast: Boolean = true,
        overlayBoundsInScreen: Rect? = null
    ): Bitmap {
        val pair = prepareFrameBitmaps(
            source = source,
            cropSystemBars = cropSystemBars,
            enhanceContrast = enhanceContrast,
            overlayBoundsInScreen = overlayBoundsInScreen
        )
        if (pair.ocrBitmap !== pair.colorBitmap && !pair.colorBitmap.isRecycled) {
            pair.colorBitmap.recycle()
        }
        return pair.ocrBitmap
    }

    const val DEFAULT_VISION_MAX_DIM_PX = 720
    const val DEFAULT_VISION_JPEG_QUALITY = 76
}
