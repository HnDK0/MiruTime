package dev.mirutime.manga

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import dev.mirutime.core.log.MiruLog
import java.io.File
import java.nio.FloatBuffer
import li.joye.yakuyomi.engine.NeuralErase

/**
 * AOT-GAN text removal on ONNX Runtime — the same m-i-t manga weights the NCNN net used, exported
 * by lemon-manga-translator (GPL-3.0, FP32, dynamic HxW that must be a multiple of 8). The model is
 * downloaded to modelsDir from MangaModels/models.json (sha256 e0d8f438ca95…).
 *
 * [run] takes the exact planar RGB [-1, 1] page and 0/1 mask the pipeline already builds for NCNN,
 * so both backends see identical input and the erase matches (INT8 destroys AOT, so FP32 only).
 */
class OnnxAotErase private constructor(
    sessionFactory: (OrtEnvironment, OrtSession.SessionOptions) -> OrtSession,
) : NeuralErase {

    constructor(modelFile: File) : this({ env, options ->
        require(modelFile.isFile && modelFile.length() > 0L) { "missing AOT ONNX model: $modelFile" }
        env.createSession(modelFile.absolutePath, options)
    })

    constructor(modelBytes: ByteArray) : this({ env, options -> env.createSession(modelBytes, options) })

    override val name: String = "ORT-CPU"

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession = run {
        val options = OrtSession.SessionOptions()
        // Match the NCNN 4-thread cap so the A/B on speed and RSS is comparable.
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        options.setIntraOpNumThreads(threads)
        options.setInterOpNumThreads(1)
        // ncnn does AOT in fp16+NEON Winograd, so the fp32 ORT CPU path is ~2x slower; NNAPI only
        // covers a fraction of this graph (50/450 nodes on MT8781) and XNNPACK does not close the
        // gap, so there is no quality-preserving speedup on CPU. Keep the standard CPU backend.
        runCatching { options.addXnnpack(mapOf("num_threads" to threads.toString())) }
            .onFailure { MiruLog.event(TAG, "xnnpack-unavailable", "error" to (it::class.simpleName ?: "?")) }
        try {
            sessionFactory(env, options)
        } finally {
            runCatching { options.close() }
        }
    }
    private val inputNames: List<String> = session.inputNames.toList()
    private val imageName: String =
        inputNames.firstOrNull { !it.contains("mask", ignoreCase = true) }
            ?: error("AOT ONNX has no image input (inputs=$inputNames)")
    private val maskName: String =
        inputNames.firstOrNull { it.contains("mask", ignoreCase = true) }
            ?: error("AOT ONNX has no mask input (inputs=$inputNames)")

    init {
        MiruLog.event(TAG, "session", "inputs" to inputNames, "outputs" to session.outputNames.toList())
    }

    override fun run(img: FloatArray, mask: FloatArray, size: Int, out: FloatArray): Int {
        // The generator downsamples/upsamples by 8, so the dynamic dims must be a multiple of 8.
        check(size % 8 == 0) { "AOT ONNX needs size % 8 == 0, got $size" }
        val imageShape = longArrayOf(1, 3, size.toLong(), size.toLong())
        val maskShape = longArrayOf(1, 1, size.toLong(), size.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(img), imageShape).use { imageTensor ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(mask), maskShape).use { maskTensor ->
                session.run(mapOf(imageName to imageTensor, maskName to maskTensor)).use { result ->
                    val buf = (result[0] as OnnxTensor).floatBuffer
                    if (buf.remaining() != out.size) return -2
                    buf.get(out)
                }
            }
        }
        return 0
    }

    override fun close() {
        runCatching { session.close() }
    }

    private companion object {
        const val TAG = "OnnxAot"
    }
}
