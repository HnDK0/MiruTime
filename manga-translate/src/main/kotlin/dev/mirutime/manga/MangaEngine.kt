package dev.mirutime.manga

import android.graphics.Typeface
import dev.mirutime.core.log.MiruLog
import li.joye.yakuyomi.engine.Detector
import li.joye.yakuyomi.engine.Inpainter
import li.joye.yakuyomi.engine.InpainterConfig
import li.joye.yakuyomi.engine.ModelDownloader
import li.joye.yakuyomi.engine.ModelProgress
import li.joye.yakuyomi.engine.ModelSet
import li.joye.yakuyomi.engine.NcnnFlavor
import li.joye.yakuyomi.engine.Ocr
import java.io.File

/**
 * Owns the three on-device models (download + sha256 verification) and builds pipelines.
 *
 * Weights never ship in the APK; ~247 MB is fetched on first use. Pipeline creation is per call
 * because a pipeline owns native sessions and is not concurrency-safe.
 */
class MangaEngine(
    private val modelsDir: File,
    private val alphabet: () -> List<String>,
    /** PP-OCRv6 manga rec (20.8 MB FP32, ja/zh) shipped in the manga assets; null disables it. */
    private val ppocrv6Rec: () -> ByteArray? = { null },
    private val ppocrv6Dict: () -> String? = { null },
    /** PP-OCRv6 small multilingual rec (20.2 MB FP32) used for English lettering. */
    private val ppocrv6EnRec: () -> ByteArray? = { null },
    private val ppocrv6EnDict: () -> String? = { null },
) {

    /** Downloads what is missing. Returns true when all three roles are present and verified. */
    suspend fun ensureModels(onProgress: (ModelProgress) -> Unit = {}): Boolean {
        val manifest = runCatching {
            ModelDownloader.fetchManifest().filter { it.role in ROLES }
        }.onFailure {
            MiruLog.event(TAG, "models-manifest-failed", "error" to (it::class.simpleName ?: "unknown"))
        }.getOrNull() ?: return false
        if (manifest.size < ROLES.size) {
            MiruLog.event(TAG, "models-manifest-incomplete", "count" to manifest.size)
            return false
        }
        val done = runCatching { ModelDownloader.ensure(manifest, modelsDir, onProgress) }
            .onFailure { MiruLog.event(TAG, "models-download-failed", "error" to (it::class.simpleName ?: "unknown")) }
            .getOrNull() ?: return false
        MiruLog.event(TAG, "models-ready", "roles" to done.size)
        return done.size >= ROLES.size
    }

    /** Resolves already-downloaded models without touching the network. */
    fun resolveModels(): ModelSet? =
        ModelSet.resolve(modelsDir.listFiles().orEmpty().map { it.name to it.absolutePath })

    /** Native NCNN is arm64-only; on any other ABI the feature simply stays off. */
    fun isSupported(): Boolean = li.joye.yakuyomi.engine.NcnnBackend.available

    /** arm64 asimdhp: without it ncnn expands the fp16 weights to fp32, which doubles the detector. */
    fun cpuSupportsFp16(): Boolean = li.joye.yakuyomi.engine.NcnnBackend.cpuSupportsFp16

    fun createPipeline(
        typeface: Typeface,
        source: String? = null,
        paddleRec: ByteArray? = null,
        paddleKeys: String? = null,
        lowMemory: Boolean = false,
        balanced: Boolean = false,
    ): MangaPipeline? {
        val tag = source?.trim().orEmpty().ifBlank { "-" }
        if (!isSupported()) {
            MiruLog.event(TAG, "pipeline-create-fail", "reason" to "unsupported", "source" to tag)
            return null
        }
        val backend = ocrBackend(source, paddleRec, paddleKeys) ?: run {
            MiruLog.event(TAG, "pipeline-create-fail", "reason" to "ocr-backend", "source" to tag)
            return null
        }
        val models = resolveModels() ?: run {
            MiruLog.event(TAG, "pipeline-create-fail", "reason" to "models", "source" to tag)
            backend.close()
            return null
        }
        val detectorPath = models.detectorNcnn ?: run {
            MiruLog.event(TAG, "pipeline-create-fail", "reason" to "detector", "source" to tag)
            backend.close()
            return null
        }
        val inpainterPath = models.aotInpainterNcnn ?: run {
            MiruLog.event(TAG, "pipeline-create-fail", "reason" to "inpainter", "source" to tag)
            backend.close()
            return null
        }
        // Building the native sessions can throw on a bad/missing model. Close whatever was
        // already created: otherwise a failed pipeline leaks a detector, OCR net or inpaint net
        // for the life of the process (and the next attempt stacks another one on top).
        var detector: Detector? = null
        var inpainter: Inpainter? = null
        return try {
            detector = Detector(
                detectorPath,
                // Only a real 2-3 GB device needs the memory-first net: on 4 GB it made every
                // page ~13 s, and dropping just the SGEMM im2col buffer saved nothing measurable.
                // The detection canvas stays at 1024: 768 saved no memory either and lost text.
                flavor = if (lowMemory) {
                    NcnnFlavor.DEFAULT.copy(lowMemory = true)
                } else {
                    NcnnFlavor.DEFAULT
                },
            )
            // On a 2 GB device AOT-GAN's decoder is either too big (fast path: ~1.1 GB peak) or
            // too slow (memory-first path: ~80 s/page). Boxfill is instant and low-memory; clean
            // bubbles are indistinguishable, art text gets a flat patch (AOT also patched it).
            inpainter = Inpainter(
                inpainterPath,
                when {
                    lowMemory -> InpainterConfig(method = "boxfill")
                    balanced -> InpainterConfig(tileSize = 640)
                    else -> InpainterConfig()
                },
            )
            MangaPipeline(
                detector = detector,
                ocr = backend,
                inpainter = inpainter,
                typesetter = MangaTypesetter(typeface),
            )
        } catch (t: Throwable) {
            MiruLog.event(
                TAG, "pipeline-create-fail",
                "reason" to "throw", "source" to tag, "error" to (t::class.simpleName ?: "?"),
            )
            runCatching { detector?.close() }
            runCatching { inpainter?.close() }
            runCatching { backend.close() }
            null
        }
    }

    /**
     * Japanese uses the vendored 48px CTC; en/zh use PP-OCR recognition over the same detected lines.
     * A missing model means "this language is not available yet", not a silent fallback to Japanese.
     */
    private fun ocrBackend(source: String?, paddleRec: ByteArray?, paddleKeys: String?): OcrBackend? {
        val tag = source?.trim()?.lowercase()?.substringBefore('-').orEmpty()
        // PP-OCRv6 manga recognizes Japanese and Chinese with a 10.7 MB CTC model; the vendored
        // NCNN 48px CTC is the fallback when the asset is missing.
        if (tag == MangaLanguages.JAPANESE || tag == "zh") {
            val rec = ppocrv6Rec()
            val dict = ppocrv6Dict()
            if (rec != null && dict != null) {
                MiruLog.event(TAG, "ocr-ppocrv6", "source" to tag)
                return PpOcrV6OcrBackend(rec, dict)
            }
        }
        // English lettering is stylised (outlined caps, SFX brush): PP-OCRv6 small reads it better
        // than the document-trained en head. The dict is multilingual, so only Latin output is kept.
        if (tag == MangaLanguages.ENGLISH) {
            val rec = ppocrv6EnRec()
            val dict = ppocrv6EnDict()
            if (rec != null && dict != null) {
                MiruLog.event(TAG, "ocr-ppocrv6", "source" to tag, "model" to "small")
                return PpOcrV6OcrBackend(rec, dict, latinOnly = true, minConfidence = 0.55f)
            }
        }
        if (tag.isEmpty() || tag == MangaLanguages.JAPANESE) {
            val models = resolveModels() ?: return null
            return EngineOcrBackend(Ocr(models.ocr, alphabet()))
        }
        // PP-OCR net and dictionary ship inside the APK; a missing copy means the language is off.
        if (tag !in MangaLanguages.knownSources) return null
        if (paddleRec == null || paddleKeys == null) return null
        return PaddleOcrBackend(paddleRec, PaddleCtc.parseDictionary(paddleKeys))
    }

    private companion object {
        const val TAG = "MangaEngine"
        val ROLES = setOf("detector", "ocr", "inpainter")
    }
}
