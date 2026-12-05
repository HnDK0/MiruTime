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
 * PP-OCR recognition backend (en/zh), reusing the engine's language-agnostic DBNet lines.
 *
 * Model contract: `<modelsDir>/paddle/<language>/rec.onnx` plus `keys.txt` (one character per line,
 * blank slot first) and an optional `shape.txt` with `height width` (defaults 48 320). Files are
 * downloaded and verified by the app; this class only runs them.
 */
class PaddleOcrBackend(
    modelBytes: ByteArray,
    private val dictionary: List<String>,
    private val inputHeight: Int = OcrStrips.HEIGHT,
) : OcrBackend {

    private var logged = false
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    // Built eagerly: the constructor runs on IO during pipeline creation, and a lazy session put
    // its ~1-10 s graph load on the first page.
    private val session: OrtSession = run {
        val options = OrtSession.SessionOptions()
        try {
            env.createSession(modelBytes, options)
        } finally {
            runCatching { options.close() }
        }
    }
    private val inputName: String = session.inputNames.first()

    override suspend fun recognize(page: Bitmap, lines: List<TextLine>) {
        for (line in lines) {
            val crop = crop(page, line) ?: continue
            val text = runCatching { infer(crop) }.onFailure {
                MiruLog.event(TAG, "ocr-failed", "error" to (it::class.simpleName ?: "?"))
            }.getOrDefault(emptyList())
            if (crop !== page) crop.recycle()
            if (text.isEmpty()) continue
            val confidence = text.map { it.confidence }.average()
            // A wrong "КАКВЕ-ЮБ" is worse than the original: unreadable crops stay untranslated.
            if (confidence < MIN_CONFIDENCE) {
                MiruLog.event(TAG, "ocr-low-confidence", "conf" to (confidence * 100).toInt())
                continue
            }
            line.text = text.joinToString("") { it.value }
        }
    }

    /** Aspect-preserving strip; English/Korean lettering is horizontal, so no rotation. */
    private fun crop(page: Bitmap, line: TextLine): Bitmap? =
        OcrStrips.crop(page, line, rotateVertical = false)

    private fun infer(crop: Bitmap): List<PaddleCtc.Char> {
        // A sentence is wide; squashing it into 320 px is what made long English lines unreadable.
        val width = OcrStrips.widthFor(crop.width, crop.height, inputHeight)
        val resized = if (crop.width == width && crop.height == inputHeight) {
            crop
        } else {
            Bitmap.createScaledBitmap(crop, width, inputHeight, true)
        }
        return try {
            runInference(resized, width)
        } finally {
            if (resized !== crop) resized.recycle()
        }
    }

    private fun runInference(resized: Bitmap, width: Int): List<PaddleCtc.Char> {
        val input = FloatArray(3 * inputHeight * width)
        val pixels = IntArray(width * inputHeight)
        resized.getPixels(pixels, 0, width, 0, 0, width, inputHeight)
        // PP-OCR expects dark glyphs on a light background. Manga also has light/red text on
        // black art; inverting the dark crops recovers lines the model otherwise reads as empty.
        var lumSum = 0.0
        for (c in pixels) {
            lumSum += 0.299 * ((c shr 16) and 0xFF) + 0.587 * ((c shr 8) and 0xFF) + 0.114 * (c and 0xFF)
        }
        val dark = pixels.isNotEmpty() && lumSum / pixels.size < 110.0
        if (dark) MiruLog.event(TAG, "ocr-invert", "lum" to (lumSum / pixels.size).toInt())
        // NCHW, BGR, normalised to [-1, 1] as Paddle training does.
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
    }

    override fun close() {
        runCatching { session.close() }
    }

    private companion object {
        const val TAG = "PaddleOcr"
        const val MIN_CONFIDENCE = 0.55
    }
}
