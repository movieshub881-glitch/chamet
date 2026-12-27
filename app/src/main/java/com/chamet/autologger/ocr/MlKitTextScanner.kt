package com.chamet.autologger.ocr

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class MlKitTextScanner {

    private val recognizer: TextRecognizer =
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    @Volatile
    private var isClosed = false

    suspend fun recognizeDocument(bitmap: Bitmap): OcrDocument =
        suspendCancellableCoroutine { continuation ->
            if (isClosed || bitmap.isRecycled) {
                if (continuation.isActive) {
                    continuation.resume(OcrDocument(emptyList(), 0, 0))
                }
                return@suspendCancellableCoroutine
            }

            try {
                val frameWidth = bitmap.width
                val frameHeight = bitmap.height
                val inputImage = InputImage.fromBitmap(bitmap, 0)

                recognizer.process(inputImage)
                    .addOnSuccessListener { visionText ->
                        if (!continuation.isActive) return@addOnSuccessListener
                        val blocks = visionText.textBlocks.map { block ->
                            val blockBox = block.boundingBox
                            val lines = block.lines.map { line ->
                                val lineBox = line.boundingBox
                                val elements = line.elements.map { elem ->
                                    val elemBox = elem.boundingBox
                                    OcrElement(
                                        text = elem.text,
                                        left = elemBox?.left ?: 0,
                                        top = elemBox?.top ?: 0,
                                        right = elemBox?.right ?: 0,
                                        bottom = elemBox?.bottom ?: 0
                                    )
                                }
                                OcrLine(
                                    text = line.text,
                                    left = lineBox?.left ?: 0,
                                    top = lineBox?.top ?: 0,
                                    right = lineBox?.right ?: 0,
                                    bottom = lineBox?.bottom ?: 0,
                                    elements = elements
                                )
                            }
                            OcrBlock(
                                text = block.text,
                                left = blockBox?.left ?: 0,
                                top = blockBox?.top ?: 0,
                                right = blockBox?.right ?: 0,
                                bottom = blockBox?.bottom ?: 0,
                                lines = lines
                            )
                        }

                        continuation.resume(
                            OcrDocument(
                                blocks = blocks,
                                frameWidth = frameWidth,
                                frameHeight = frameHeight
                            )
                        )
                    }
                    .addOnFailureListener { e ->
                        if (continuation.isActive) {
                            continuation.resumeWithException(e)
                        }
                    }
            } catch (t: Throwable) {
                if (continuation.isActive) {
                    continuation.resumeWithException(t)
                }
            }
        }

    fun close() {
        isClosed = true
        try {
            recognizer.close()
        } catch (_: Throwable) {
        }
    }
}
