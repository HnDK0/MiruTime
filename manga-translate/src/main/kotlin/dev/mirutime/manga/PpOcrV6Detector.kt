package dev.mirutime.manga

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import dev.mirutime.core.log.MiruLog
import li.joye.yakuyomi.engine.Detection
import li.joye.yakuyomi.engine.Detector
import li.joye.yakuyomi.engine.DetectorConfig
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * PP-OCRv6 manga detector (Kellenok/PP-OCRv6_manga, Apache-2.0) on ONNX Runtime.
 *
 * 1.7 MB FP32 DB detector against the 153 MB NCNN ResNet34. Pre/post-processing follow the
 * model's reference `examples/onnx_openvino.py`: long side 960, sides rounded to 32, BGR
 * channels normalised with ImageNet mean/std, DB thresholds 0.15 / 0.25, unclip 2.3 (the NCNN
 * pipeline's value; 1.4 made boxes too tight). The output is a
 * single DB probability map, so the shared [Detector.postprocessProb] does boxes and the stroke
 * mask. The existing inpainter dilates that mask by radius 12, which covers the DB kernel shrink.
 */
class PpOcrV6Detector private constructor(
    private val cfg: DetectorConfig,
    private val longSide: Int,
    sessionFactory: (OrtEnvironment, OrtSession.SessionOptions) -> OrtSession,
) : PageDetector {

    constructor(
        modelFile: File,
        cfg: DetectorConfig = ORT_CONFIG,
        longSide: Int = 960,
    ) : this(cfg, longSide, { env, options ->
        require(modelFile.isFile && modelFile.length() > 0L) { "missing ORT detector model: $modelFile" }
        env.createSession(modelFile.absolutePath, options)
    })

    constructor(
        modelBytes: ByteArray,
        cfg: DetectorConfig = ORT_CONFIG,
        longSide: Int = 960,
    ) : this(cfg, longSide, { env, options -> env.createSession(modelBytes, options) })

    override val name: String = "ort"

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession = run {
        val options = OrtSession.SessionOptions()
        // Match the NCNN 4-thread cap: an uncapped ORT session takes every core and makes the
        // A/B on speed and RSS incomparable.
        options.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
        options.setInterOpNumThreads(1)
        try {
            sessionFactory(env, options)
        } finally {
            runCatching { options.close() }
        }
    }
    private val inputName: String = session.inputNames.first()
    private var loggedShape = false

    init {
        val started = android.os.SystemClock.elapsedRealtime()
        runCatching {
            val zeros = FloatArray(3 * WARMUP_SIZE * WARMUP_SIZE)
            OnnxTensor.createTensor(
                env, FloatBuffer.wrap(zeros),
                longArrayOf(1, 3, WARMUP_SIZE.toLong(), WARMUP_SIZE.toLong()),
            ).use { tensor -> session.run(mapOf(inputName to tensor)).use { } }
        }.onFailure {
            MiruLog.event(TAG, "warmup-failed", "error" to (it::class.simpleName ?: "?"))
        }
        MiruLog.event(TAG, "warmup", "ms" to (android.os.SystemClock.elapsedRealtime() - started))
    }

    override fun detect(page: Bitmap): Detection {
        val started = android.os.SystemClock.elapsedRealtime()
        val (rw, rh) = inputSize(page.width, page.height)
        val scaled = if (page.width == rw && page.height == rh) {
            page
        } else {
            Bitmap.createScaledBitmap(page, rw, rh, true)
        }
        try {
            val input = chw(scaled, rw, rh)
            val tensor = OnnxTensor.createTensor(
                env, FloatBuffer.wrap(input),
                longArrayOf(1, 3, rh.toLong(), rw.toLong()),
            )
            tensor.use {
                session.run(mapOf(inputName to it)).use { result ->
                    val out = result[0] as OnnxTensor
                    val buf = out.floatBuffer
                    val prob = FloatArray(buf.remaining())
                    buf.get(prob)
                    if (!loggedShape) {
                        loggedShape = true
                        MiruLog.event(
                            TAG, "shape",
                            "in" to "${rw}x$rh", "out" to out.info.shape.contentToString(),
                        )
                    }
                    val detection = Detector.postprocessProb(
                        prob, rw, rh,
                        rw.toFloat() / page.width, rh.toFloat() / page.height,
                        page.width, page.height, cfg,
                    )
                    MiruLog.event(
                        TAG, "detect",
                        "in" to "${rw}x$rh", "lines" to detection.lines.size,
                        "ms" to (android.os.SystemClock.elapsedRealtime() - started),
                    )
                    return refineStrokes(page, detection)
                }
            }
        } finally {
            if (scaled !== page) scaled.recycle()
        }
    }

    /**
     * DB gives text regions; inside each line box the Otsu minority class adds the glyph strokes.
     * The erase then covers what the NCNN seg model covered, and the lettering box stops shrinking
     * to the leftover text pixels.
     */
    private fun refineStrokes(page: Bitmap, detection: Detection): Detection {
        if (detection.lines.isEmpty()) return detection
        val w = page.width
        val h = page.height
        val started = android.os.SystemClock.elapsedRealtime()
        val targetMask = if (detection.textMask.isMutable) {
            detection.textMask
        } else {
            val copy = detection.textMask.copy(Bitmap.Config.ARGB_8888, true)
            detection.textMask.recycle()
            copy
        }
        var added = 0
        for (line in detection.lines) {
            var x0 = w
            var y0 = h
            var x1 = -1
            var y1 = -1
            for (p in line.quad) {
                x0 = min(x0, p.x.toInt())
                x1 = max(x1, p.x.toInt())
                y0 = min(y0, p.y.toInt())
                y1 = max(y1, p.y.toInt())
            }
            // The DB box is tight; glyph edges sit a few px outside it. Padding the box removes
            // the faint remnants on the right of each vertical column.
            val pad = 12
            x0 = (x0 - pad).coerceIn(0, w - 1)
            x1 = (x1 + pad).coerceIn(0, w - 1)
            y0 = (y0 - pad).coerceIn(0, h - 1)
            y1 = (y1 + pad).coerceIn(0, h - 1)
            val bw = x1 - x0 + 1
            val bh = y1 - y0 + 1
            if (bw < 2 || bh < 2) continue
            val area = bw * bh
            val patchPx = IntArray(area)
            page.getPixels(patchPx, 0, bw, x0, y0, bw, bh)
            val lum = IntArray(area)
            for (k in 0 until area) {
                val c = patchPx[k]
                lum[k] = (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
            }
            val strokes = StrokeMask.minorityClass(lum) ?: continue
            val maskPatch = IntArray(area)
            targetMask.getPixels(maskPatch, 0, bw, x0, y0, bw, bh)
            var changed = false
            for (k in 0 until area) {
                if (strokes[k] && (maskPatch[k] and 0xFF) <= 127) {
                    maskPatch[k] = -1
                    added++
                    changed = true
                }
            }
            if (changed) {
                targetMask.setPixels(maskPatch, 0, bw, x0, y0, bw, bh)
            }
        }
        MiruLog.event(
            TAG, "strokes",
            "added" to added, "lines" to detection.lines.size,
            "ms" to (android.os.SystemClock.elapsedRealtime() - started),
        )
        return if (targetMask === detection.textMask) detection else Detection(detection.lines, targetMask)
    }

    /** Reference resize: 960 long side; a >2:1 strip gets the pixel budget of a 3:4 page instead. */
    private fun inputSize(w: Int, h: Int): Pair<Int, Int> {
        val ratio = if (max(w, h).toFloat() / min(w, h) > 2f) {
            min(1.0, sqrt(0.75 * longSide * longSide / (w.toDouble() * h)))
        } else {
            longSide.toDouble() / max(w, h)
        }
        val rw = max((w * ratio / 32).roundToInt() * 32, 32)
        val rh = max((h * ratio / 32).roundToInt() * 32, 32)
        return rw to rh
    }

    /** BGR planes, `(x/255 - mean) / std`, matching the OpenCV reference input order. */
    private fun chw(bmp: Bitmap, w: Int, h: Int): FloatArray {
        val area = w * h
        val px = IntArray(area)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val chw = FloatArray(3 * area)
        for (i in 0 until area) {
            val p = px[i]
            chw[i] = ((p and 0xFF) / 255f - 0.485f) / 0.229f
            chw[area + i] = (((p shr 8) and 0xFF) / 255f - 0.456f) / 0.224f
            chw[2 * area + i] = (((p shr 16) and 0xFF) / 255f - 0.406f) / 0.225f
        }
        return chw
    }

    override fun close() {
        runCatching { session.close() }
    }

    private companion object {
        const val TAG = "PpOcrV6Det"
        const val WARMUP_SIZE = 64
        val ORT_CONFIG = DetectorConfig(
            minSide = 3f,
            segThreshold = 0.12f,
            dbnetInputSize = 960,
            dbBinThreshold = 0.15f,
            dbBoxThreshold = 0.25f,
            // 2.3 matches the NCNN pipeline's unclip: at 1.4 the boxes are too tight, the
            // lettering fallback shrinks (mid-word breaks) and the stroke mask misses the right
            // edge of each vertical column (gray glyph remnants).
            dbUnclipRatio = 2.3f,
        )
    }
}
