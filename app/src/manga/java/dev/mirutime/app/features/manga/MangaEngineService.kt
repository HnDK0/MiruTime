package dev.mirutime.app.features.manga

import android.app.Service
import android.content.Intent
import android.graphics.Typeface
import android.os.IBinder
import android.os.Process
import dev.mirutime.core.log.MiruLog
import dev.mirutime.manga.MangaEngine
import dev.mirutime.manga.MangaForce
import dev.mirutime.manga.MangaPageOutcome
import dev.mirutime.manga.MangaPageTranslator
import dev.mirutime.manga.MangaPipeline
import dev.mirutime.manga.MangaTranslationStore
import dev.mirutime.manga.MangaUnit
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import li.joye.yakuyomi.engine.EngineTrace

/**
 * Isolated engine process (`android:process=":manga_engine"`). It owns the pipeline, the store
 * and the lettering; the app owns the provider keys and answers translation callbacks. A native
 * crash therefore kills only this process and the reader shows the last trace stage.
 */
class MangaEngineService : Service() {

    private val serviceScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, t ->
            MiruLog.e(TAG, "event=scope-crash error=${t::class.simpleName ?: "?"}", t)
        },
    )

    // Service context is attached after the constructor; filesDir is null in property initializers.
    private lateinit var engine: MangaEngine
    private lateinit var store: MangaTranslationStore
    private val pageMutex = Mutex()
    private val pipelineMutex = Mutex()

    @Volatile private var pipeline: MangaPipeline? = null
    @Volatile private var pipelineSource: String? = null

    private val pageLock = Any()
    private var pageJob: Job? = null
    @Volatile private var currentPageUrl: String? = null
    @Volatile private var releaseRequested = false

    private val pending = ConcurrentHashMap<String, CompletableDeferred<Map<String, String>>>()

    private val binder = object : IMangaEngine.Stub() {
        override fun ping(): String = Process.myPid().toString()

        override fun translatePage(request: MangaPageRequest?, callback: IMangaEngineCallback?) {
            val req = request ?: return
            val cb = callback ?: return
            val job = serviceScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val result = try {
                        pageMutex.withLock {
                            ensurePipeline(req.source, req.lowMemory, req.balanced)
                            val translator = MangaPageTranslator(
                                pipelineProvider = { pipeline ?: error("manga models are not ready") },
                                store = store,
                                translate = { units, bookUrl -> translateViaApp(cb, units, bookUrl) },
                                pipelineVersion = { req.pipelineVersion },
                            )
                            translator.process(
                                req.pageUrl,
                                File(req.pagePath),
                                req.bookUrl,
                                force = if (req.force) MangaForce.FULL else MangaForce.NONE,
                            )
                        }
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        MiruLog.event(TAG, "page-failed", "error" to (t::class.simpleName ?: "?"))
                        MangaPageOutcome.Failed
                    }
                    runCatching { cb.onPageDone(MangaPageResult(result.ordinal, null)) }
                } finally {
                    // Native stages ignore cancellation, so the page is only really over here.
                    // Only now may a trim-triggered release close the sessions it was using.
                    synchronized(pageLock) {
                        if (currentPageUrl == req.pageUrl) currentPageUrl = null
                        if (pageJob === coroutineContext[Job]) pageJob = null
                    }
                    if (releaseRequested) {
                        serviceScope.launch {
                            pageMutex.withLock {
                                if (currentPageUrl == null) {
                                    releaseRequested = false
                                    releasePipeline()
                                }
                            }
                        }
                    }
                }
            }
            // The app serialises page work, but a second binder call must still supersede cleanly.
            val previous = synchronized(pageLock) {
                val old = pageJob
                currentPageUrl = req.pageUrl
                pageJob = job
                job.start()
                old
            }
            previous?.cancel()
        }

        override fun provideTranslations(
            requestId: String?,
            ids: MutableList<String>?,
            texts: MutableList<String>?,
        ) {
            val id = requestId ?: return
            val map = ids.orEmpty().zip(texts.orEmpty()).toMap()
            pending[id]?.complete(map)
        }

        override fun cancel(pageUrl: String?) {
            // Do not clear currentPageUrl here: the cancelled job may still be inside a native
            // stage for seconds, and the trim path treats a null URL as "safe to close".
            val target = synchronized(pageLock) {
                if (pageUrl == null || pageUrl == currentPageUrl) pageJob else null
            }
            target?.cancel()
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        engine = MangaEngine(
            File(filesDir, MODELS_DIR),
            ppocrv6Rec = { modelBytes("manga_rec.onnx") },
            ppocrv6Dict = { modelText("ppocrv6_dict.txt") },
            ppocrv6EnRec = { modelBytes("en_rec.onnx") },
            ppocrv6EnDict = { modelText("en_dict.txt") },
            ppocrv6Det = { modelBytes("manga_det.onnx") },
            aotOnnx = { modelBytes("aot_folded.onnx") },
        )
        store = MangaTranslationStore(File(filesDir, ARTIFACTS_DIR))
        MiruLog.event(TAG, "service-create", "pid" to Process.myPid())
        EngineTrace.log("service.create")
    }

    override fun onDestroy() {
        MiruLog.event(TAG, "service-destroy", "pid" to Process.myPid())
        val inFlight = currentPageUrl != null
        pageJob?.cancel()
        serviceScope.cancel()
        // Closing native sessions under a stage that ignores cancellation is a use-after-free;
        // the dying process reclaims the memory anyway.
        if (!inFlight) runCatching { pipeline?.close() }
        pipeline = null
        super.onDestroy()
    }

    /** Frees the ~250-300 MB pipeline; the next page lazily rebuilds it. */
    private fun releasePipeline() {
        val old = pipeline ?: return
        pipeline = null
        pipelineSource = null
        runCatching { old.close() }
        MiruLog.event(TAG, "pipeline-released", "pid" to Process.myPid())
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            releaseRequested = true
            if (currentPageUrl == null) {
                releaseRequested = false
                releasePipeline()
            }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        releaseRequested = true
        if (currentPageUrl == null) {
            releaseRequested = false
            releasePipeline()
        }
    }

    /** Debug-only detector A/B switch: `adb shell settings put global mirutime.manga.detector ort`. */
    /** Debug-only detector A/B switch (default ORT): `adb shell settings put global mirutime.manga.detector ncnn`. */
    private fun detectorBackend(): String =
        if (dev.mirutime.app.BuildConfig.DEBUG) {
            android.provider.Settings.Global.getString(
                contentResolver, "mirutime.manga.detector",
            ) ?: "ort"
        } else {
            "ort"
        }

    /** Debug-only inpaint A/B switch: `adb shell settings put global mirutime.manga.inpaint ort`. */
    private fun inpaintBackend(): String =
        if (dev.mirutime.app.BuildConfig.DEBUG) {
            android.provider.Settings.Global.getString(
                contentResolver, "mirutime.manga.inpaint",
            ) ?: "ncnn"
        } else {
            "ncnn"
        }

    /** Debug-only detection dump: `adb shell settings put global mirutime.manga.dump 1`. */
    private fun detectorDumpDir(): File? =
        if (dev.mirutime.app.BuildConfig.DEBUG &&
            android.provider.Settings.Global.getInt(contentResolver, "mirutime.manga.dump", 0) == 1
        ) {
            File(cacheDir, "det-ab")
        } else {
            null
        }

    /** Debug-only same-page A/B: `adb shell settings put global mirutime.manga.abdet 1`. */
    private fun detectorAb(): Boolean =
        dev.mirutime.app.BuildConfig.DEBUG &&
            android.provider.Settings.Global.getInt(contentResolver, "mirutime.manga.abdet", 0) == 1

    /** OCR model depends on the source script, so a language change rebuilds the pipeline. */
    private suspend fun ensurePipeline(source: String?, lowMemory: Boolean, balanced: Boolean) {
        if (source == null || source == pipelineSource) return
        pipelineMutex.withLock {
            if (source == pipelineSource) return
            val (rec, keys) = withContext(Dispatchers.IO) {
                if (source in setOf("ko")) readOcrAssets(source) else null to null
            }
            val built = withContext(Dispatchers.IO) {
                engine.createPipeline(
                    Typeface.create("sans-serif", Typeface.NORMAL),
                    source, rec, keys,
                    lowMemory = lowMemory,
                    balanced = balanced,
                    detectorBackend = detectorBackend(),
                    inpaintBackend = inpaintBackend(),
                    debugDumpDir = detectorDumpDir(),
                    debugAbDetector = detectorAb(),
                )
            }
            if (built == null) {
                MiruLog.event(TAG, "pipeline-unavailable", "source" to source)
                // Do not keep the previous language's pipeline: its artefact would be stored
                // under the new source's key and served as a correct page forever.
                pipeline?.close()
                pipeline = null
                pipelineSource = null
                return
            }
            val previous = pipeline
            pipeline = built
            pipelineSource = source
            previous?.close()
        }
    }

    private fun readOcrAssets(tag: String): Pair<ByteArray?, String?> {
        val rec = modelBytes("${tag}_rec.onnx")
        val keys = modelText("${tag}_keys.txt")
        if (rec == null || keys == null) MiruLog.event(TAG, "ocr-models-missing", "lang" to tag)
        return rec to keys
    }

    /** Model files live in modelsDir (downloaded from MangaModels/models.json), not in the APK. */
    private fun modelBytes(name: String): ByteArray? =
        runCatching { File(filesDir, MODELS_DIR).resolve(name).takeIf { it.exists() }?.readBytes() }.getOrNull()

    private fun modelText(name: String): String? =
        runCatching { File(filesDir, MODELS_DIR).resolve(name).takeIf { it.exists() }?.readText() }.getOrNull()

    /** Round trip: units go to the app, the app's provider answer comes back via provideTranslations. */
    private suspend fun translateViaApp(
        callback: IMangaEngineCallback,
        units: List<MangaUnit>,
        bookUrl: String,
    ): Map<String, String> {
        val id = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<Map<String, String>>()
        pending[id] = deferred
        return try {
            callback.onTranslate(id, units.map { MangaUnitParcel(it.id, it.text, it.maxChars) }, bookUrl)
            withTimeoutOrNull(TRANSLATE_TIMEOUT_MS) { deferred.await() } ?: emptyMap()
        } finally {
            pending.remove(id)
        }
    }

    private companion object {
        const val TAG = "MangaEngineService"
        const val MODELS_DIR = "manga_models"
        const val ARTIFACTS_DIR = "manga_tx"
        /** Longer than the provider's own 180 s timeout; the engine then fails the page. */
        const val TRANSLATE_TIMEOUT_MS = 300_000L
    }
}
