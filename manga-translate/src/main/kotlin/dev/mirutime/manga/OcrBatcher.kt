package dev.mirutime.manga

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.graphics.Bitmap
import dev.mirutime.core.log.MiruLog
import li.joye.yakuyomi.engine.TextLine
import java.nio.FloatBuffer
import kotlin.math.max

/**
 * Width-bucketed batching for ONNX CTC recognizers (`PpOcrV6OcrBackend` and `PaddleOcrBackend`).
 *
 * Groups text-line crops of compatible widths into mini-batches (`<= MAX_BATCH`) to amortize
 * ONNX Runtime dispatch overhead, falling back transparently to `batch = 1` if an imported
 * model uses static batch dimensions.
 */
internal object OcrBatcher {

    const val MAX_BATCH = 8
    const val MAX_WIDTH_RATIO = 1.35f
    const val MAX_WIDTH_DIFF = 64

    /**
     * Sorts [items] by width and groups adjacent items whose widths differ by at most
     * `max(minWidth * 0.35, 64)` px and at most [maxBatch] items per batch.
     */
    fun <T> groupByWidth(
        items: List<T>,
        widthOf: (T) -> Int,
        maxBatch: Int = MAX_BATCH,
    ): List<List<T>> {
        if (items.isEmpty()) return emptyList()
        val sorted = items.sortedBy(widthOf)
        val buckets = mutableListOf<MutableList<T>>()
        var current = mutableListOf<T>()
        var minW = 0
        for (item in sorted) {
            val w = widthOf(item)
            if (current.isEmpty()) {
                minW = w
                current += item
            } else {
                val limit = max((minW * MAX_WIDTH_RATIO).toInt(), minW + MAX_WIDTH_DIFF)
                if (current.size < maxBatch && w <= limit) {
                    current += item
                } else {
                    buckets += current
                    current = mutableListOf(item)
                    minW = w
                }
            }
        }
        if (current.isNotEmpty()) buckets += current
        return buckets
    }

    /** True when [session] exposes a dynamic (`<= 0`) batch axis on [inputName]. */
    fun supportsDynamicBatch(session: OrtSession, inputName: String): Boolean {
        val shape = (session.inputInfo[inputName]?.info as? TensorInfo)?.shape ?: return false
        return shape.isNotEmpty() && shape[0] <= 0L
    }

    class Runner(
        private val tag: String,
        private val env: OrtEnvironment,
        private val session: OrtSession,
        private val inputName: String,
        private val dictionary: List<String>,
        private val inputHeight: Int,
        private val minConfidence: Double,
        private val latinOnly: Boolean,
        private val rotateVertical: Boolean,
    ) {
        @Volatile private var batchSupported: Boolean = supportsDynamicBatch(session, inputName)
        @Volatile private var loggedShape: Boolean = false

        private class PreparedStrip(
            val line: TextLine,
            val bitmap: Bitmap,
            val width: Int,
        )

        fun recognize(page: Bitmap, lines: List<TextLine>) {
            val prepared = ArrayList<PreparedStrip>(lines.size)
            try {
                for (line in lines) {
                    val crop = OcrStrips.crop(page, line, rotateVertical) ?: continue
                    val width = OcrStrips.widthFor(crop.width, crop.height, inputHeight)
                    val resized = if (crop.width == width && crop.height == inputHeight) {
                        crop
                    } else {
                        try {
                            Bitmap.createScaledBitmap(crop, width, inputHeight, true)
                        } catch (t: Throwable) {
                            if (crop !== page) crop.recycle()
                            throw t
                        }
                    }
                    if (resized !== crop && crop !== page) crop.recycle()
                    prepared += PreparedStrip(line, resized, width)
                }
                if (prepared.isEmpty()) return

                val buckets = if (batchSupported && prepared.size > 1) {
                    groupByWidth(prepared, { it.width })
                } else {
                    prepared.map { listOf(it) }
                }
                if (prepared.size > 1) {
                    MiruLog.event(
                        tag, "ocr-batch",
                        "lines" to prepared.size,
                        "batches" to buckets.size,
                        "batched" to batchSupported,
                    )
                }
                for (bucket in buckets) {
                    if (bucket.size == 1) {
                        runSingleSafe(bucket[0])
                    } else {
                        val ok = runCatchingCancellable {
                            val decoded = runBatchInference(bucket)
                            for (i in bucket.indices) {
                                applyDecoded(bucket[i].line, decoded[i])
                            }
                        }.onFailure { err ->
                            batchSupported = false
                            MiruLog.event(tag, "ocr-batch-fallback", "error" to (err::class.simpleName ?: "?"))
                        }.isSuccess
                        if (!ok) {
                            for (strip in bucket) runSingleSafe(strip)
                        }
                    }
                }
            } finally {
                for (strip in prepared) {
                    if (strip.bitmap !== page) strip.bitmap.recycle()
                }
            }
        }

        private fun runSingleSafe(strip: PreparedStrip) {
            val decoded = runCatching { runBatchInference(listOf(strip)).firstOrNull().orEmpty() }
                .onFailure { MiruLog.event(tag, "ocr-failed", "error" to (it::class.simpleName ?: "?")) }
                .getOrDefault(emptyList())
            applyDecoded(strip.line, decoded)
        }

        private fun applyDecoded(line: TextLine, text: List<PaddleCtc.Char>) {
            if (text.isEmpty()) return
            val confidence = text.map { it.confidence }.average()
            // A wrong "КАКВЕ-ЮБ" is worse than the original: unreadable crops stay untranslated.
            if (confidence < minConfidence) {
                MiruLog.event(tag, "ocr-low-confidence", "conf" to (confidence * 100).toInt())
                return
            }
            val joined = text.joinToString("") { it.value }
            val cleaned = OcrScript.normalizeOcr(joined, latinOnly)
            if (cleaned.isNotBlank()) {
                line.text = cleaned
            }
        }

        private fun runBatchInference(bucket: List<PreparedStrip>): List<List<PaddleCtc.Char>> {
            val batchSize = bucket.size
            val batchWidth = bucket.maxOf { it.width }
            val input = packBatch(bucket.map { it.bitmap }, inputHeight, batchWidth) { lum ->
                MiruLog.event(tag, "ocr-invert", "lum" to lum)
            }
            val tensor = OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(input),
                longArrayOf(batchSize.toLong(), 3, inputHeight.toLong(), batchWidth.toLong()),
            )
            tensor.use { t ->
                session.run(mapOf(inputName to t)).use { result ->
                    val out = result[0] as OnnxTensor
                    val shape = out.info.shape
                    require(shape.size == 3 && shape[0].toInt() == batchSize) {
                        "unexpected OCR output shape: ${shape.contentToString()} (batch=$batchSize)"
                    }
                    val frames = shape[1].toInt()
                    val classes = shape[2].toInt().coerceAtLeast(1)
                    if (!loggedShape) {
                        loggedShape = true
                        MiruLog.event(
                            tag, "shape",
                            "frames" to frames, "classes" to classes,
                            "dict" to dictionary.size, "w" to batchWidth,
                        )
                    }
                    return PaddleCtc.decodeBatch(out.floatBuffer, batchSize, frames, classes, dictionary)
                }
            }
        }
    }

    /** Packs N resized `Bitmap`s (height=[inputHeight], width<=`batchWidth`) into `[N, 3, H, W]` NCHW BGR `[-1, 1]`. */
    fun packBatch(
        bitmaps: List<Bitmap>,
        inputHeight: Int,
        batchWidth: Int,
        onInvert: ((Int) -> Unit)? = null,
    ): FloatArray {
        val batchSize = bitmaps.size
        val sampleStride = 3 * inputHeight * batchWidth
        val planeStride = inputHeight * batchWidth
        val input = FloatArray(batchSize * sampleStride)
        var maxPixels = 0
        for (b in bitmaps) maxPixels = max(maxPixels, b.width * inputHeight)
        val pixels = IntArray(maxPixels)

        for ((batchIdx, bmp) in bitmaps.withIndex()) {
            val w = bmp.width
            val h = inputHeight
            val n = w * h
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            var lumSum = 0.0
            for (i in 0 until n) {
                val c = pixels[i]
                lumSum += 0.299 * ((c shr 16) and 0xFF) + 0.587 * ((c shr 8) and 0xFF) + 0.114 * (c and 0xFF)
            }
            val meanLum = if (n > 0) lumSum / n else 255.0
            val dark = n > 0 && meanLum < 110.0
            if (dark) onInvert?.invoke(meanLum.toInt())

            val base = batchIdx * sampleStride
            for (y in 0 until h) {
                val srcRow = y * w
                val dstRow = base + y * batchWidth
                for (x in 0 until w) {
                    val c = pixels[srcRow + x]
                    val r = ((c shr 16) and 0xFF) / 255f
                    val g = ((c shr 8) and 0xFF) / 255f
                    val b = (c and 0xFF) / 255f
                    val dst = dstRow + x
                    if (dark) {
                        val v = 1f - (0.299f * r + 0.587f * g + 0.114f * b)
                        val luminance = (v - 0.5f) / 0.5f
                        input[dst] = luminance
                        input[planeStride + dst] = luminance
                        input[2 * planeStride + dst] = luminance
                    } else {
                        input[dst] = (b - 0.5f) / 0.5f
                        input[planeStride + dst] = (g - 0.5f) / 0.5f
                        input[2 * planeStride + dst] = (r - 0.5f) / 0.5f
                    }
                }
            }
        }
        return input
    }
}
