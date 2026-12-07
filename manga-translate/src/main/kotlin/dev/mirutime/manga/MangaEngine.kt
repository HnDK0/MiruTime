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
import java.io.File

/**
 * Owns the two on-device models (download + sha256 verification) and builds pipelines.
 *
 * Weights never ship in the APK; ~164 MB is fetched on first use. Pipeline creation is per call
 * because a pipeline owns native sessions and is not concurrency-safe.
 */
class MangaEngine(
    private val modelsDir: File,
    /** PP-OCRv6 manga rec (20.8 MB FP32, ja/zh) shipped in the manga assets; null disables it. */
    private val ppocrv6Rec: () -> ByteArray? = { null },
    private val ppocrv6Dict: () -> String? = { null },
    /** PP-OCRv6 small multilingual rec (20.2 MB FP32) used for English lettering. */
    private val ppocrv6EnRec: () -> ByteArray? = { null },
    private val ppocrv6EnDict: () -> String? = { null },
    /** PP-OCRv6 det (1.7 MB FP32) for the ORT detector experiment; null keeps NCNN only. */
    private val ppocrv6Det: () -> ByteArray? = { null },
    /** AOT-GAN inpainting ONNX (23 MB FP32, same manga weights as NCNN); null keeps NCNN only. */
    private val aotOnnx: () -> ByteArray? = { null },
    /** File-path providers preferred over byte arrays to keep 20+ MB model files off the Java heap. */
    private val ppocrv6RecFile: () -> File? = { null },
    private val ppocrv6EnRecFile: () -> File? = { null },
    private val ppocrv6DetFile: () -> File? = { null },
    private val aotOnnxFile: () -> File? = { null },
) {

    /** Downloads what is missing. Returns true when both roles are present and verified. */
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
        // Remove models from earlier releases that are no longer part of this ABI's set (old NCNN
        // DBNet detector / 48px OCR, ~230 MB), so an upgraded device does not keep them forever.
        val keep = manifest.mapTo(HashSet()) { it.name }
        modelsDir.listFiles()?.forEach { f ->
            val isModel = f.isFile &&
                (f.name.endsWith(".param") || f.name.endsWith(".bin") || f.name.endsWith(".onnx"))
            if (isModel && f.name !in keep && f.delete()) {
                MiruLog.event(TAG, "model-pruned", "name" to f.name)
            }
        }
        MiruLog.event(TAG, "models-ready", "roles" to done.size)
        return done.size >= ROLES.size
    }

    /** Resolves already-downloaded models without touching the network. */
    fun resolveModels(): ModelSet? =
        ModelSet.resolve(modelsDir.listFiles().orEmpty().map { it.name to it.absolutePath })

    /** ORT serves every ABI, so manga translation is available on all of them (NCNN only on arm64). */
    fun isSupported(): Boolean = true

    /** True when the arm64 NCNN inpaint backend can load; otherwise the bundled ONNX inpaint is used. */
    fun usesNcnnInpaint(): Boolean = li.joye.yakuyomi.engine.NcnnBackend.available

    /** arm64 asimdhp: without it ncnn expands the fp16 weights to fp32, which doubles the detector. */
    fun cpuSupportsFp16(): Boolean = li.joye.yakuyomi.engine.NcnnBackend.cpuSupportsFp16

    fun createPipeline(
        typeface: Typeface,
        source: String? = null,
        paddleRec: ByteArray? = null,
        paddleKeys: String? = null,
        lowMemory: Boolean = false,
        balanced: Boolean = false,
        /** "ort" (default) or "ncnn": PP-OCRv6 det is the default; NCNN is a debug/A-B fallback. */
        detectorBackend: String = "ort",
        /** "ncnn" (default) or "ort": AOT-GAN inpainting backend, debug-only until an A/B passes. */
        inpaintBackend: String = "ncnn",
        debugDumpDir: File? = null,
        /** Debug: run the ORT detector beside the main one on every page and dump both. */
        debugAbDetector: Boolean = false,
        paddleRecFile: File? = null,
    ): MangaPipeline? {
        val tag = source?.trim().orEmpty().ifBlank { "-" }
        if (!isSupported()) {
            MiruLog.event(TAG, "pipeline-create-fail", "reason" to "unsupported", "source" to tag)
            return null
        }
        val backend = ocrBackend(source, paddleRec, paddleKeys, paddleRecFile) ?: run {
            MiruLog.event(TAG, "pipeline-create-fail", "reason" to "ocr-backend", "source" to tag)
            return null
        }
        val models = resolveModels()
        // Detector: ORT (PP-OCRv6) works on every ABI and is ~6x faster than NCNN; the NCNN
        // detector is only a debug/A-B fallback and needs its downloaded model.
        val useNcnnDetector = detectorBackend == "ncnn"
        val detectorPath = if (useNcnnDetector) {
            models?.detectorNcnn ?: run {
                MiruLog.event(TAG, "pipeline-create-fail", "reason" to "detector", "source" to tag)
                backend.close()
                return null
            }
        } else {
            null
        }
        // Inpaint: NCNN AOT (fp16, ~2x faster) where the arm64 native lib is present; ONNX AOT
        // elsewhere (x86/32-bit) so manga translation still works there. Same manga weights.
        val ncnnInpaint = li.joye.yakuyomi.engine.NcnnBackend.available
        val requestedOrt = !ncnnInpaint || inpaintBackend == "ort"
        val ortAotFile = if (requestedOrt) aotOnnxFile()?.takeIf { it.isFile && it.length() > 0L } else null
        val ortAotBytes = if (requestedOrt && ortAotFile == null) aotOnnx() else null
        val hasOrtAot = ortAotFile != null || ortAotBytes != null
        // On non-arm64 ORT is the only option; on arm64 the debug toggle falls back to NCNN when
        // its ONNX model was not downloaded (arm64 does not fetch it), instead of failing.
        val useOrtInpaint = !ncnnInpaint || (requestedOrt && hasOrtAot)
        val inpainterPath = if (useOrtInpaint) {
            null
        } else {
            models?.aotInpainterNcnn ?: run {
                MiruLog.event(TAG, "pipeline-create-fail", "reason" to "inpainter", "source" to tag)
                backend.close()
                return null
            }
        }
        if (useOrtInpaint && !hasOrtAot) {
            MiruLog.event(TAG, "pipeline-create-fail", "reason" to "inpainter-asset", "source" to tag)
            backend.close()
            return null
        }
        MiruLog.event(
            TAG, "pipeline-backends",
            "detector" to detectorBackend, "inpaint" to (if (useOrtInpaint) "ort" else "ncnn"),
            "ortInpaint" to useOrtInpaint, "source" to tag,
        )
        val inpaintCfg = when {
            lowMemory -> InpainterConfig(method = "boxfill")
            balanced -> InpainterConfig(tileSize = 640)
            else -> InpainterConfig()
        }
        // Building the native sessions can throw on a bad/missing model. Close whatever was
        // already created: otherwise a failed pipeline leaks a detector, OCR net or inpaint net
        // for the life of the process (and the next attempt stacks another one on top).
        var detector: PageDetector? = null
        var abDetector: PageDetector? = null
        var inpainter: Inpainter? = null
        return try {
            detector = if (detectorBackend == "ort") {
                buildOrtDetector() ?: run {
                    MiruLog.event(TAG, "pipeline-create-fail", "reason" to "detector-asset", "source" to tag)
                    backend.close()
                    return null
                }
            } else {
                NcnnPageDetector(
                    Detector(
                        requireNotNull(detectorPath),
                        // Only a real 2-3 GB device needs the memory-first net: on 4 GB it made
                        // every page ~13 s, and dropping just the SGEMM im2col buffer saved
                        // nothing measurable. The detection canvas stays at 1024: 768 saved no
                        // memory either and lost text.
                        flavor = if (lowMemory) {
                            NcnnFlavor.DEFAULT.copy(lowMemory = true)
                        } else {
                            NcnnFlavor.DEFAULT
                        },
                    ),
                )
            }
            abDetector = if (debugAbDetector && detectorBackend != "ort") {
                runCatching { buildOrtDetector() }
                    .onFailure {
                        MiruLog.event(
                            TAG, "ab-detector-fail",
                            "error" to (it::class.simpleName ?: "?"),
                        )
                    }
                    .getOrNull()
            } else {
                null
            }
            // On a 2 GB device AOT-GAN's decoder is either too big (fast path: ~1.1 GB peak) or
            // too slow (memory-first path: ~80 s/page). Boxfill is instant and low-memory; clean
            // bubbles are indistinguishable, art text gets a flat patch (AOT also patched it).
            inpainter = when {
                ortAotFile != null -> Inpainter(cfg = inpaintCfg, erase = OnnxAotErase(ortAotFile))
                ortAotBytes != null -> Inpainter(cfg = inpaintCfg, erase = OnnxAotErase(ortAotBytes))
                else -> Inpainter(inpainterPath, inpaintCfg)
            }
            MangaPipeline(
                detector = detector,
                ocr = backend,
                inpainter = inpainter,
                typesetter = MangaTypesetter(typeface),
                sourceLang = source,
                debugDumpDir = debugDumpDir,
                abDetector = abDetector,
            )
        } catch (t: Throwable) {
            MiruLog.event(
                TAG, "pipeline-create-fail",
                "reason" to "throw", "source" to tag, "error" to (t::class.simpleName ?: "?"),
            )
            runCatching { detector?.close() }
            runCatching { abDetector?.close() }
            runCatching { inpainter?.close() }
            runCatching { backend.close() }
            null
        }
    }

    private fun buildOrtDetector(): PageDetector? {
        ppocrv6DetFile()?.takeIf { it.isFile && it.length() > 0L }?.let { return PpOcrV6Detector(it) }
        return ppocrv6Det()?.let { PpOcrV6Detector(it) }
    }

    /**
     * ja/zh use the bundled PP-OCRv6 manga net, en the small multilingual net, ko the model
     * downloaded from the manifest. A missing net means "this language is unavailable", not a
     * silent fallback: the vendored NCNN 48px CTC was unreachable with the bundled assets and
     * cost 83 MB of the first-run download.
     */
    private fun ocrBackend(
        source: String?,
        paddleRec: ByteArray?,
        paddleKeys: String?,
        paddleRecFile: File? = null,
    ): OcrBackend? {
        val tag = source?.trim()?.lowercase()?.substringBefore('-').orEmpty()
        if (tag == MangaLanguages.JAPANESE || tag == "zh") {
            val dict = ppocrv6Dict()
            if (dict != null) {
                val file = ppocrv6RecFile()?.takeIf { it.isFile && it.length() > 0L }
                if (file != null) {
                    MiruLog.event(TAG, "ocr-ppocrv6", "source" to tag)
                    return PpOcrV6OcrBackend(file, dict)
                }
                val rec = ppocrv6Rec()
                if (rec != null) {
                    MiruLog.event(TAG, "ocr-ppocrv6", "source" to tag)
                    return PpOcrV6OcrBackend(rec, dict)
                }
            }
        }
        // English lettering is stylised (outlined caps, SFX brush): PP-OCRv6 small reads it better
        // than the document-trained en head. The dict is multilingual, so only Latin output is kept.
        if (tag == MangaLanguages.ENGLISH) {
            val dict = ppocrv6EnDict()
            if (dict != null) {
                val file = ppocrv6EnRecFile()?.takeIf { it.isFile && it.length() > 0L }
                if (file != null) {
                    MiruLog.event(TAG, "ocr-ppocrv6", "source" to tag, "model" to "small")
                    return PpOcrV6OcrBackend(file, dict, latinOnly = true, minConfidence = 0.55f)
                }
                val rec = ppocrv6EnRec()
                if (rec != null) {
                    MiruLog.event(TAG, "ocr-ppocrv6", "source" to tag, "model" to "small")
                    return PpOcrV6OcrBackend(rec, dict, latinOnly = true, minConfidence = 0.55f)
                }
            }
        }
        // PP-OCR net and dictionary ship inside the APK; a missing copy means the language is off.
        if (tag !in MangaLanguages.knownSources) return null
        if (paddleKeys == null) return null
        val dict = PaddleCtc.parseDictionary(paddleKeys)
        if (paddleRecFile != null && paddleRecFile.isFile && paddleRecFile.length() > 0L) {
            return PaddleOcrBackend(paddleRecFile, dict)
        }
        if (paddleRec == null) return null
        return PaddleOcrBackend(paddleRec, dict)
    }

    private companion object {
        const val TAG = "MangaEngine"
        // What to download per ABI: ORT detector/OCR everywhere, plus the NCNN inpaint model on
        // arm64 (fast, fp16) or the ONNX inpaint on other ABIs. Files are read from modelsDir.
        val ROLES: Set<String>
            get() = if (li.joye.yakuyomi.engine.NcnnBackend.available) {
                setOf("detector", "ocr", "ocr-en", "ocr-ko", "inpainter")
            } else {
                setOf("detector", "ocr", "ocr-en", "ocr-ko", "inpaint-onnx")
            }
    }
}
