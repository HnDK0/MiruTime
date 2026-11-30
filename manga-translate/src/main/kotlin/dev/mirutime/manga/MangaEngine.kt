package dev.mirutime.manga

import android.graphics.Typeface
import dev.mirutime.core.log.MiruLog
import li.joye.yakuyomi.engine.Detector
import li.joye.yakuyomi.engine.Inpainter
import li.joye.yakuyomi.engine.InpainterConfig
import li.joye.yakuyomi.engine.ModelDownloader
import li.joye.yakuyomi.engine.ModelProgress
import li.joye.yakuyomi.engine.ModelSet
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

    /** Languages usable right now: Japanese always, en/zh once their PP-OCR files are on disk. */
    fun availableSources(): List<String> = MangaLanguages.availableSources(modelsDir.parentFile)

    fun createPipeline(
        typeface: Typeface,
        source: String? = null,
        paddleRec: ByteArray? = null,
        paddleKeys: String? = null,
    ): MangaPipeline? {
        if (!isSupported()) return null
        val backend = ocrBackend(source, paddleRec, paddleKeys) ?: return null
        val models = resolveModels() ?: return null
        val detector = models.detectorNcnn ?: return null
        val inpainter = models.aotInpainterNcnn ?: return null
        return MangaPipeline(
            detector = Detector(detector),
            ocr = backend,
            inpainter = Inpainter(inpainter, InpainterConfig(method = "aot", maskDilate = 12f, bboxPad = 8)),
            typesetter = MangaTypesetter(typeface),
        )
    }

    /**
     * Japanese uses the vendored 48px CTC; en/zh use PP-OCR recognition over the same detected lines.
     * A missing model means "this language is not available yet", not a silent fallback to Japanese.
     */
    private fun ocrBackend(source: String?, paddleRec: ByteArray?, paddleKeys: String?): OcrBackend? {
        val tag = source?.trim()?.lowercase()?.substringBefore('-').orEmpty()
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
