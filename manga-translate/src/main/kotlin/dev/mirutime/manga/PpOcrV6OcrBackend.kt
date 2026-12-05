package dev.mirutime.manga

import android.graphics.Bitmap
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import dev.mirutime.core.log.MiruLog
import li.joye.yakuyomi.engine.TextLine
import java.nio.FloatBuffer
import kotlin.math.max

/**
 * PP-OCRv6 manga recognizer (Kellenok/PP-OCRv6_manga, Apache-2.0).
 *
 * 20.8 MB FP32 CTC model for Japanese and Chinese, replacing the 83 MB vendored NCNN 48px CTC
 * for those sources. Weights: Apache-2.0. Trained on Manga109-s, whose terms ask for the dataset
 * to be credited wherever the trained model is redistributed. The graph takes a 48 px tall strip of any width; the width follows the
 * crop's aspect ratio, because squashing a 1:20 vertical column into a fixed 320 px destroys most
 * glyphs. Vertical lines are rotated 90° CCW (the reference implementation's direction for a
 * left-to-right CTC), dark/red-on-black crops are inverted.
 */
class PpOcrV6OcrBackend(
    modelBytes: ByteArray,
    dictionaryText: String,
    private val inputHeight: Int = OcrStrips.HEIGHT,
    /** Keep only Latin letters/digits/punctuation: the multilingual dict also emits CJK and emoji. */
    private val latinOnly: Boolean = false,
    private val minConfidence: Float = 0.45f,
) : OcrBackend {

    private val dictionary = PaddleCtc.parseDictionary(dictionaryText)
    private var logged = false

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    // Created in the constructor, which runs on IO while the pipeline is built: doing it lazily
    // put the graph load of the 19k-class CTC head on the first page instead.
    private val session: OrtSession = run {
        val options = OrtSession.SessionOptions()
        try {
            env.createSession(modelBytes, options)
        } finally {
            runCatching { options.close() }
        }
    }
    private val inputName: String = session.inputNames.first()

    init {
        // The first run pays ORT kernel setup. Warm it once here so the first page costs a normal
        // inference, like every page after it.
        val started = android.os.SystemClock.elapsedRealtime()
        runCatching {
            val zeros = FloatArray(3 * inputHeight * WARMUP_WIDTH)
            OnnxTensor.createTensor(
                env, FloatBuffer.wrap(zeros),
                longArrayOf(1, 3, inputHeight.toLong(), WARMUP_WIDTH.toLong()),
            ).use { tensor -> session.run(mapOf(inputName to tensor)).use { } }
        }.onFailure {
            MiruLog.event(TAG, "warmup-failed", "error" to (it::class.simpleName ?: "?"))
        }
        MiruLog.event(TAG, "warmup", "ms" to (android.os.SystemClock.elapsedRealtime() - started))
    }

    override suspend fun recognize(page: Bitmap, lines: List<TextLine>) {
        for (line in lines) {
            val crop = OcrStrips.crop(page, line, rotateVertical = true) ?: continue
            val text = runCatching { infer(crop) }.onFailure {
                MiruLog.event(TAG, "ocr-failed", "error" to (it::class.simpleName ?: "?"))
            }.getOrDefault(emptyList())
            if (crop !== page) crop.recycle()
            if (text.isEmpty()) continue
            val confidence = text.map { it.confidence }.average()
            if (confidence < minConfidence) {
                MiruLog.event(TAG, "ocr-low-confidence", "conf" to (confidence * 100).toInt())
                continue
            }
            val joined = text.joinToString("") { it.value }
            val cleaned = if (latinOnly) OcrScript.latinOnly(joined) else joined
            if (cleaned.isBlank()) continue
            line.text = cleaned
        }
    }

    private fun infer(crop: Bitmap): List<PaddleCtc.Char> {
        val width = OcrStrips.widthFor(crop.width, crop.height, inputHeight)
        val resized = if (crop.width == width && crop.height == inputHeight) {
            crop
        } else {
            Bitmap.createScaledBitmap(crop, width, inputHeight, true)
        }
        try {
            val input = FloatArray(3 * inputHeight * width)
            val pixels = IntArray(width * inputHeight)
            resized.getPixels(pixels, 0, width, 0, 0, width, inputHeight)
            var lumSum = 0.0
            for (c in pixels) {
                lumSum += 0.299 * ((c shr 16) and 0xFF) + 0.587 * ((c shr 8) and 0xFF) + 0.114 * (c and 0xFF)
            }
            val dark = pixels.isNotEmpty() && lumSum / pixels.size < 110.0
            if (dark) MiruLog.event(TAG, "ocr-invert", "lum" to (lumSum / pixels.size).toInt())
            val plane = inputHeight * width
            for (i in pixels.indices) {
                val c = pixels[i]
                val r = (c shr 16 and 0xFF) / 255f
                val g = (c shr 8 and 0xFF) / 255f
                val b = (c and 0xFF) / 255f
                if (dark) {
                    val v = 1f - (0.299f * r + 0.587f * g + 0.114f * b)
                    val luminance = (v - 0.5f) / 0.5f
                    input[i] = luminance
                    input[plane + i] = luminance
                    input[2 * plane + i] = luminance
                } else {
                    input[i] = (b - 0.5f) / 0.5f
                    input[plane + i] = (g - 0.5f) / 0.5f
                    input[2 * plane + i] = (r - 0.5f) / 0.5f
                }
            }
            val tensor = OnnxTensor.createTensor(
                env, FloatBuffer.wrap(input),
                longArrayOf(1, 3, inputHeight.toLong(), width.toLong()),
            )
            tensor.use {
                session.run(mapOf(inputName to it)).use { result ->
                    val output = result[0].value as Array<Array<FloatArray>>
                    val frames = output[0].size
                    val classes = max(1, output[0].firstOrNull()?.size ?: 1)
                    if (!logged) {
                        logged = true
                        MiruLog.event(
                            TAG, "shape",
                            "frames" to frames, "classes" to classes,
                            "dict" to dictionary.size, "w" to width,
                        )
                    }
                    val logits = FloatArray(frames * classes)
                    for (f in 0 until frames) {
                        output[0][f].copyInto(logits, f * classes, 0, minOf(classes, output[0][f].size))
                    }
                    return PaddleCtc.decode(logits, frames, classes, dictionary)
                }
            }
        } finally {
            if (resized !== crop) resized.recycle()
        }
    }

    override fun close() {
        runCatching { session.close() }
    }

    private companion object {
        const val TAG = "PpOcrV6"
        const val WARMUP_WIDTH = 320
    }
}
