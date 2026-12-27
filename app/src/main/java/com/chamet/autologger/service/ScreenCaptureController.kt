package com.chamet.autologger.service

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

class ScreenCaptureController {

    private var handlerThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var projectionCallback: MediaProjection.Callback? = null

    @Volatile
    private var screenWidth: Int = 1080
    @Volatile
    private var screenHeight: Int = 1920
    @Volatile
    private var screenDensityDpi: Int = 320

    private val pendingCapture = AtomicReference<CompletableDeferred<Bitmap?>?>(null)

    @Volatile
    private var lastReusableBitmap: Bitmap? = null

    val isActive: Boolean
        get() = mediaProjection != null && virtualDisplay != null

    @SuppressLint("WrongConstant")
    fun start(
        projection: MediaProjection,
        width: Int,
        height: Int,
        densityDpi: Int,
        onProjectionStopped: () -> Unit
    ) {
        stop()

        screenWidth = width.coerceAtLeast(1)
        screenHeight = height.coerceAtLeast(1)
        screenDensityDpi = densityDpi.coerceAtLeast(1)

        val thread = HandlerThread("ChametScreenCaptureThread").apply { start() }
        val handler = Handler(thread.looper)
        handlerThread = thread
        captureHandler = handler
        mediaProjection = projection

        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                onProjectionStopped()
            }
        }
        projectionCallback = callback
        // Required on Android 14 (API 34) before creating VirtualDisplay
        projection.registerCallback(callback, handler)

        val reader = createImageReader(screenWidth, screenHeight, handler)
        imageReader = reader

        virtualDisplay = projection.createVirtualDisplay(
            "ChametAutoLoggerCapture",
            screenWidth,
            screenHeight,
            screenDensityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler
        )
    }

    fun updateDisplayMetrics(width: Int, height: Int, densityDpi: Int) {
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)
        val safeDpi = densityDpi.coerceAtLeast(1)
        if (safeW == screenWidth && safeH == screenHeight && safeDpi == screenDensityDpi) return

        screenWidth = safeW
        screenHeight = safeH
        screenDensityDpi = safeDpi

        val handler = captureHandler ?: return
        handler.post {
            val oldReader = imageReader
            val newReader = createImageReader(safeW, safeH, handler)
            imageReader = newReader
            virtualDisplay?.resize(safeW, safeH, safeDpi)
            virtualDisplay?.setSurface(newReader.surface)
            oldReader?.setOnImageAvailableListener(null, null)
            oldReader?.close()
        }
    }

    suspend fun captureBitmap(timeoutMs: Long = 900L): Bitmap? {
        if (!isActive) return null

        val deferred = CompletableDeferred<Bitmap?>()
        val previous = pendingCapture.getAndSet(deferred)
        previous?.cancel()

        // Nudge SurfaceFlinger so even static screens deliver a fresh frame
        captureHandler?.post {
            val currentReader = imageReader
            if (currentReader != null) {
                virtualDisplay?.setSurface(currentReader.surface)
            }
        }

        val captured = withTimeoutOrNull(timeoutMs) {
            deferred.await()
        }
        pendingCapture.compareAndSet(deferred, null)

        if (captured != null) {
            lastReusableBitmap = captured.copy(Bitmap.Config.ARGB_8888, false)
            return captured
        }

        // Fallback to most recent cached snapshot if screen stayed 100% static
        return lastReusableBitmap?.copy(Bitmap.Config.ARGB_8888, false)
    }

    @SuppressLint("WrongConstant")
    private fun createImageReader(width: Int, height: Int, handler: Handler): ImageReader {
        return ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ reader ->
                val image: Image? = try {
                    reader.acquireLatestImage()
                } catch (_: Throwable) {
                    null
                }
                if (image == null) return@setOnImageAvailableListener

                val pending = pendingCapture.getAndSet(null)
                if (pending != null && pending.isActive) {
                    val bitmap = try {
                        imageToBitmap(image, width, height)
                    } catch (_: Throwable) {
                        null
                    } finally {
                        image.close()
                    }
                    pending.complete(bitmap)
                } else {
                    image.close()
                }
            }, handler)
        }
    }

    private fun imageToBitmap(image: Image, targetWidth: Int, targetHeight: Int): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = (rowStride - pixelStride * targetWidth).coerceAtLeast(0)

        val paddedWidth = targetWidth + rowPadding / pixelStride
        val rawBitmap = Bitmap.createBitmap(paddedWidth, targetHeight, Bitmap.Config.ARGB_8888)
        rawBitmap.copyPixelsFromBuffer(buffer)

        return if (paddedWidth == targetWidth) {
            rawBitmap
        } else {
            val cropped = Bitmap.createBitmap(rawBitmap, 0, 0, targetWidth, targetHeight)
            rawBitmap.recycle()
            cropped
        }
    }

    fun stop() {
        pendingCapture.getAndSet(null)?.cancel()

        virtualDisplay?.release()
        virtualDisplay = null

        imageReader?.setOnImageAvailableListener(null, null)
        imageReader?.close()
        imageReader = null

        projectionCallback?.let { cb ->
            try {
                mediaProjection?.unregisterCallback(cb)
            } catch (_: Throwable) {
            }
        }
        projectionCallback = null

        try {
            mediaProjection?.stop()
        } catch (_: Throwable) {
        }
        mediaProjection = null

        handlerThread?.quitSafely()
        handlerThread = null
        captureHandler = null

        lastReusableBitmap?.recycle()
        lastReusableBitmap = null
    }
}
