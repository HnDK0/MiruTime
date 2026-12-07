package dev.mirutime.manga

import android.graphics.Bitmap
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import li.joye.yakuyomi.engine.TextLine
import java.io.File

/**
 * PP-OCR recognition backend (en/zh), reusing the engine's language-agnostic DBNet lines.
 *
 * Model contract: `<modelsDir>/paddle/<language>/rec.onnx` plus `keys.txt` (one character per line,
 * blank slot first) and an optional `shape.txt` with `height width` (defaults 48 320). Files are
 * downloaded and verified by the app; this class only runs them.
 */
class PaddleOcrBackend private constructor(
    private val dictionary: List<String>,
    private val inputHeight: Int,
    sessionFactory: (OrtEnvironment, OrtSession.SessionOptions) -> OrtSession,
) : OcrBackend {

    constructor(
        modelFile: File,
        dictionary: List<String>,
        inputHeight: Int = OcrStrips.HEIGHT,
    ) : this(dictionary, inputHeight, { env, options ->
        require(modelFile.isFile && modelFile.length() > 0L) { "missing Paddle OCR model: $modelFile" }
        env.createSession(modelFile.absolutePath, options)
    })

    constructor(
        modelBytes: ByteArray,
        dictionary: List<String>,
        inputHeight: Int = OcrStrips.HEIGHT,
    ) : this(dictionary, inputHeight, { env, options -> env.createSession(modelBytes, options) })

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    // Built eagerly: the constructor runs on IO during pipeline creation, and a lazy session put
    // its ~1-10 s graph load on the first page.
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
        minConfidence = MIN_CONFIDENCE,
        latinOnly = false,
        rotateVertical = false,
    )

    override suspend fun recognize(page: Bitmap, lines: List<TextLine>) {
        runner.recognize(page, lines)
    }

    override fun close() {
        runCatching { session.close() }
    }

    private companion object {
        const val TAG = "PaddleOcr"
        const val MIN_CONFIDENCE = 0.55
    }
}
