package dev.mirutime.manga

import android.graphics.Bitmap
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import dev.mirutime.core.log.MiruLog
import li.joye.yakuyomi.engine.TextLine
import java.io.File
import java.nio.FloatBuffer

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
class PpOcrV6OcrBackend private constructor(
    dictionaryText: String,
    private val inputHeight: Int,
    /** Keep only Latin letters/digits/punctuation: the multilingual dict also emits CJK and emoji. */
    private val latinOnly: Boolean,
    private val minConfidence: Float,
    sessionFactory: (OrtEnvironment, OrtSession.SessionOptions) -> OrtSession,
) : OcrBackend {

    constructor(
        modelFile: File,
        dictionaryText: String,
        inputHeight: Int = OcrStrips.HEIGHT,
        latinOnly: Boolean = false,
        minConfidence: Float = 0.45f,
    ) : this(dictionaryText, inputHeight, latinOnly, minConfidence, { env, options ->
        require(modelFile.isFile && modelFile.length() > 0L) { "missing ORT OCR model: $modelFile" }
        env.createSession(modelFile.absolutePath, options)
    })

    constructor(
        modelBytes: ByteArray,
        dictionaryText: String,
        inputHeight: Int = OcrStrips.HEIGHT,
        latinOnly: Boolean = false,
        minConfidence: Float = 0.45f,
    ) : this(dictionaryText, inputHeight, latinOnly, minConfidence, { env, options ->
        env.createSession(modelBytes, options)
    })

    private val dictionary = PaddleCtc.parseDictionary(dictionaryText)

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    // Created in the constructor, which runs on IO while the pipeline is built: doing it lazily
    // put the graph load of the 19k-class CTC head on the first page instead.
    private val session: OrtSession = run {
        val options = OrtSession.SessionOptions()
        options.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
        options.setInterOpNumThreads(1)
        try {
            sessionFactory(env, options)
        } finally {
            runCatching { options.close() }
        }
    }
    private val inputName: String = session.inputNames.first()
    private val runner = OcrBatcher.Runner(
        tag = TAG,
        env = env,
        session = session,
        inputName = inputName,
        dictionary = dictionary,
        inputHeight = inputHeight,
        minConfidence = minConfidence.toDouble(),
        latinOnly = latinOnly,
        rotateVertical = true,
    )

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
        runner.recognize(page, lines)
    }

    override fun close() {
        runCatching { session.close() }
    }

    private companion object {
        const val TAG = "PpOcrV6"
        const val WARMUP_WIDTH = 320
    }
}
