package com.finclave.app.share

import android.content.Context
import android.net.Uri
import com.finclave.parsers.text.OcrLayout
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Reads the text off a shared receipt screenshot, entirely on the phone (ML Kit's bundled model).
 * Lines are re-ordered into visual rows by [OcrLayout] so "label ... value" pairs stay together.
 */
object OcrReader {

    suspend fun read(context: Context, uri: Uri): String {
        val image = InputImage.fromFilePath(context, uri)
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        return try {
            suspendCancellableCoroutine { continuation ->
                recognizer.process(image)
                    .addOnSuccessListener { result ->
                        val fragments = result.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                            val box = line.boundingBox ?: return@mapNotNull null
                            OcrLayout.Fragment(line.text, box.left, box.top, box.right, box.bottom)
                        }
                        continuation.resume(OcrLayout.toText(fragments))
                    }
                    .addOnFailureListener { continuation.resumeWithException(it) }
            }
        } finally {
            recognizer.close()
        }
    }
}
