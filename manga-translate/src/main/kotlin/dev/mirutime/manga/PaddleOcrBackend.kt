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
    private val modelBytes: ByteArray,
    private val dictionary: List<String>,
    private val inputHeight: Int = 48,
    private val inputWidth: Int = 320,
) : OcrBackend {

    private var logged = false
    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private val session: OrtSession by lazy { env.createSession(modelBytes, OrtSession.SessionOptions()) }

    override suspend fun recognize(page: Bitmap, lines: List<TextLine>) {
        for (line in lines) {
            val crop = crop(page, line) ?: continue
            val text = runCatching { infer(crop) }.onFailure {
                MiruLog.event(TAG, "ocr-failed", "error" to (it::class.simpleName ?: "?"))
            }.getOrDefault(emptyList())
            crop.recycle()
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

    /** Axis-aligned crop of the detected quad with a small margin; rotation is handled by the detector. */
    private fun crop(page: Bitmap, line: TextLine): Bitmap? {
        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        for (p in line.quad) {
            if (p.x < left) left = p.x
            if (p.y < top) top = p.y
            if (p.x > right) right = p.x
            if (p.y > bottom) bottom = p.y
        }
        val pad = 2
        val l = (left - pad).toInt().coerceIn(0, page.width - 1)
        val t = (top - pad).toInt().coerceIn(0, page.height - 1)
        val r = (right + pad).toInt().coerceIn(l + 1, page.width)
        val b = (bottom + pad).toInt().coerceIn(t + 1, page.height)
        return runCatching { Bitmap.createBitmap(page, l, t, r - l, b - t) }.getOrNull()
    }

    private fun infer(crop: Bitmap): List<PaddleCtc.Char> {
        val resized = Bitmap.createScaledBitmap(crop, inputWidth, inputHeight, true)
        val input = FloatArray(3 * inputHeight * inputWidth)
        val pixels = IntArray(inputWidth * inputHeight)
        resized.getPixels(pixels, 0, inputWidth, 0, 0, inputWidth, inputHeight)
        resized.recycle()
        // NCHW, BGR, normalised to [-1, 1] as Paddle training does.
        val plane = inputHeight * inputWidth
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16 and 0xFF) / 255f
            val g = (c shr 8 and 0xFF) / 255f
            val b = (c and 0xFF) / 255f
            input[i] = (b - 0.5f) / 0.5f
            input[plane + i] = (g - 0.5f) / 0.5f
            input[2 * plane + i] = (r - 0.5f) / 0.5f
        }
        val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3, inputHeight.toLong(), inputWidth.toLong()))
        tensor.use {
            session.run(mapOf(session.inputNames.first() to it)).use { result ->
                val output = result[0].value as Array<Array<FloatArray>>
                val frames = output[0].size
                val classes = max(1, output[0].firstOrNull()?.size ?: 1)
                if (!logged) {
                    logged = true
                    MiruLog.event(TAG, "shape", "frames" to frames, "classes" to classes, "dict" to dictionary.size)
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
