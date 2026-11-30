package dev.mirutime.app.features.manga

import android.content.Context
import android.graphics.Typeface
import dev.mirutime.core.api.Outcome
import dev.mirutime.core.log.MiruLog
import dev.mirutime.manga.MangaEngine
import dev.mirutime.manga.MangaPageTranslator
import dev.mirutime.manga.MangaPipeline
import dev.mirutime.manga.MangaTranslatePort
import dev.mirutime.manga.MangaTranslationQueue
import dev.mirutime.manga.MangaTranslationStore
import dev.mirutime.manga.MangaUnit
import dev.mirutime.translator.BatchTranslationRequest
import dev.mirutime.translator.TranslationManager
import dev.mirutime.translator.TranslationRevision
import dev.mirutime.translator.TranslationUnit
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import li.joye.yakuyomi.engine.ModelProgress

/** Manga build: on-device detection/OCR/erasing plus the app's own translator. */
object MangaFeature {
    private var instance: MangaArtifactsImpl? = null

    /** Never called from a composable: the impl touches filesDir in its constructor. */
    @Synchronized
    fun createImpl(
        context: Context,
        sourcePage: suspend (url: String) -> File?,
        pageUrlsFor: suspend (bookUrl: String, chapterIndex: Int) -> List<String>,
        ensureDownloaded: suspend (bookUrl: String, chapterIndex: Int) -> Boolean,
        targetFor: (bookUrl: String) -> MangaTranslationTarget?,
        manager: () -> TranslationManager?,
    ): MangaArtifacts {
        val existing = instance
        if (existing != null) return existing
        return MangaArtifactsImpl(
            context.applicationContext,
            sourcePage,
            pageUrlsFor,
            ensureDownloaded,
            targetFor,
            manager,
        ).also { instance = it }
    }

    /** Chapter job entry for the book screen; null when the reader graph was never built. */
    fun translateChapter(context: Context, bookUrl: String, chapterIndex: Int, chapterUrl: String): Boolean {
        val impl = instance ?: return false
        impl.translateChapter(bookUrl, chapterIndex, chapterUrl)
        return true
    }

    /** Deletes one chapter's lettered pages; no-op when the reader graph was never built. */
    suspend fun clearChapter(context: Context, bookUrl: String, chapterIndex: Int, chapterUrl: String) {
        instance?.clearChapter(bookUrl, chapterIndex, chapterUrl)
    }

    fun progress(context: Context): kotlinx.coroutines.flow.StateFlow<Pair<Int, Int>?> =
        instance?.progress ?: kotlinx.coroutines.flow.MutableStateFlow(null)

    fun chapterStates(context: Context): kotlinx.coroutines.flow.StateFlow<Map<String, MangaChapterState>> =
        instance?.chapterStates ?: kotlinx.coroutines.flow.MutableStateFlow(emptyMap())

    /** Scripts the on-device OCR can read; the manga source picker offers only these. */
    fun supportedSources(context: Context): List<String> = dev.mirutime.manga.MangaLanguages.knownSources.filter { tag ->
        if (tag == dev.mirutime.manga.MangaLanguages.JAPANESE) {
            true
        } else {
            runCatching {
                context.assets.list("manga_ocr/$tag")?.toSet()?.containsAll(setOf("rec.onnx", "keys.txt")) == true
            }.getOrDefault(false)
        }
    }

    fun knownSources(): List<String> = dev.mirutime.manga.MangaLanguages.knownSources

    /** Explicit download entry: never called automatically, only from the settings section. */
    fun downloadModels(
        context: Context,
        onProgress: (Int) -> Unit,
        onDone: (Boolean) -> Unit,
    ) {
        val impl = instance ?: MangaArtifactsImpl(
            context.applicationContext, { null }, { _, _ -> emptyList() }, { _, _ -> false }, { null }, { null },
        )
        impl.downloadModels(onProgress, onDone)
    }

    /** Snapshot of disk-backed UI state; call from a coroutine on Dispatchers.IO, never from a composable. */
    data class UiState(
        val modelsPresent: Boolean,
        val artifactsBytes: Long,
        val sources: List<String>,
    )

    fun uiState(context: Context): UiState {
        val app = context.applicationContext
        val models = MangaEngine(File(app.filesDir, MODELS_DIR)) { emptyList() }.resolveModels() != null
        val bytes = MangaTranslationStore(File(app.filesDir, ARTIFACTS_DIR)).sizeBytes()
        val sources = supportedSources(app)
        return UiState(models, bytes, sources)
    }

    /** Manga lettering is part of this build (the native engine is arm64-only, models are a download). */
    fun available(context: Context): Boolean = AVAILABLE

    @Volatile private var warmed = false

    /** Call once on Dispatchers.IO at startup: .so load and filesDir must not happen in a composable. */
    fun warmUp(context: Context) {
        if (warmed) return
        warmed = true
        AVAILABLE
        context.applicationContext.filesDir
    }

    // Loaded on demand outside the UI thread; warmUp makes that deterministic.
    private val AVAILABLE: Boolean by lazy {
        runCatching { MangaEngine(java.io.File(".")) { emptyList() }.isSupported() }.getOrDefault(false)
    }

    fun artifactsBytes(context: Context): Long =
        MangaTranslationStore(File(context.applicationContext.filesDir, ARTIFACTS_DIR)).sizeBytes()

    fun clearArtifacts(context: Context) {
        MangaTranslationStore(File(context.applicationContext.filesDir, ARTIFACTS_DIR)).clearAll()
    }

    /** Lettered page for a source page URL, or null; CBZ export uses this. */
    fun letteredPage(context: Context, pageUrl: String): File? =
        MangaTranslationStore(File(context.applicationContext.filesDir, ARTIFACTS_DIR))
            .pageImage(pageUrl)
            .takeIf { it.isFile }

    private const val MODELS_DIR = "manga_models"
    private const val ARTIFACTS_DIR = "manga_tx"
}

private class MangaArtifactsImpl(
    private val context: Context,
    private val sourcePage: suspend (String) -> File?,
    private val pageUrlsFor: suspend (String, Int) -> List<String>,
    private val ensureDownloaded: suspend (String, Int) -> Boolean,
    private val targetFor: (String) -> MangaTranslationTarget?,
    private val manager: () -> TranslationManager?,
) : MangaArtifacts {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val engine = MangaEngine(File(context.filesDir, MODELS_DIR)) {
        context.assets.open(ALPHABET).bufferedReader().use { it.readLines() }
    }
    private val store = MangaTranslationStore(File(context.filesDir, ARTIFACTS_DIR))
    private val modelsLock = Mutex()

    // Latched once checked; a successful download flips both, so a first run without weights
    // becomes usable afterwards instead of staying dead until the process restarts.
    @Volatile private var modelsChecked = false
    @Volatile private var modelsAvailable = false
    @Volatile private var pipeline: MangaPipeline? = null
    @Volatile private var pipelineSource: String? = null
    private var chapterDone: String = ""
    @Volatile private var activeSource: dev.mirutime.translator.LanguageCode? = null
    @Volatile private var activeBookUrl: String? = null

    /** Book URL is supplied per call: page and chapter jobs can run concurrently. */
    private val port = MangaTranslatePort { units, bookUrl -> translate(units, bookUrl) }

    private val translator = MangaPageTranslator(
        pipelineProvider = { pipeline ?: error("manga models are not ready") },
        store = store,
        translate = port,
        pipelineVersion = { "$PIPELINE_VERSION-${activeSource?.value ?: "none"}" },
    )

    private val queue = MangaTranslationQueue(translator, scope, sourcePage) { activeBookUrl ?: "" }
    // Declared before the init block below: its collector writes this flow and may
    // run before later properties are initialized.
    private val _progress = MutableStateFlow<Pair<Int, Int>?>(null)
    init {
        scope.launch { queue.progress.collect { _progress.value = it } }
    }

    override val translatedPages: StateFlow<Set<String>> = queue.ready
    override val progress: StateFlow<Pair<Int, Int>?> = _progress.asStateFlow()

    private val _chapterStates = kotlinx.coroutines.flow.MutableStateFlow<Map<String, MangaChapterState>>(emptyMap())
    override val chapterStates: StateFlow<Map<String, MangaChapterState>> = _chapterStates

    override fun translateChapter(bookUrl: String, chapterIndex: Int, chapterUrl: String) {
        if (!engine.isSupported()) {
            MiruLog.event(TAG, "page-visible-skip", "reason" to "unsupported")
            return
        }
        if (targetFor(bookUrl) == null) {
            MiruLog.event(TAG, "page-visible-skip", "reason" to "no-target")
            return
        }
        val current = _chapterStates.value[chapterUrl]
        if (current?.status == MangaChapterStatus.Queued || current?.status == MangaChapterStatus.Running) return
        updateChapter(chapterUrl, MangaChapterState(MangaChapterStatus.Queued))
        scope.launch {
            if (!modelsUsable()) {
                updateChapter(chapterUrl, MangaChapterState(MangaChapterStatus.Failed))
                return@launch
            }
            // The chapter must be a real download before translating: the pages
            // then live in chapter_pages (badge + "delete downloads" work) and the
            // pipeline reads them from disk instead of the evictable read cache.
            if (!ensureDownloaded(bookUrl, chapterIndex)) {
                MiruLog.event(TAG, "chapter-download-failed", "index" to chapterIndex)
                updateChapter(chapterUrl, MangaChapterState(MangaChapterStatus.Failed, 0, 0))
                return@launch
            }
            val urls = runCatching { pageUrlsFor(bookUrl, chapterIndex) }
                .onFailure { MiruLog.event(TAG, "chapter-pages-failed", "error" to (it::class.simpleName ?: "?")) }
                .getOrDefault(emptyList())
            MiruLog.event(TAG, "chapter-pages", "count" to urls.size)
            if (urls.isEmpty()) {
                updateChapter(chapterUrl, MangaChapterState(MangaChapterStatus.Failed, 0, 0))
                return@launch
            }
            val chapterTarget = targetFor(bookUrl)
            activeSource = chapterTarget?.source
            activeBookUrl = bookUrl
            ensurePipeline(chapterTarget?.source?.value)
            var done = 0
            var failed = false
            updateChapter(chapterUrl, MangaChapterState(MangaChapterStatus.Running, 0, urls.size))
            for (url in urls) {
                val file = sourcePage(url)
                if (file == null) {
                    failed = true
                    MiruLog.event(TAG, "chapter-page-source-missing", "index" to done)
                    continue
                }
                val ok = runCatching { translator.process(url, file, bookUrl) }.getOrDefault(false)
                if (!ok) failed = true else done++
                updateChapter(chapterUrl, MangaChapterState(MangaChapterStatus.Running, done, urls.size))
            }
            updateChapter(
                chapterUrl,
                MangaChapterState(
                    if (failed && done == 0) MangaChapterStatus.Failed else MangaChapterStatus.Ready,
                    done,
                    urls.size,
                ),
            )
            MiruLog.event(TAG, "chapter-done", "done" to done, "total" to urls.size)
        }
    }

    private fun updateChapter(chapterUrl: String, state: MangaChapterState) {
        _chapterStates.update { it + (chapterUrl to state) }
    }

    override suspend fun clearChapter(bookUrl: String, chapterIndex: Int, chapterUrl: String) {
        val urls = runCatching { pageUrlsFor(bookUrl, chapterIndex) }.getOrDefault(emptyList())
        store.clearPages(urls)
        queue.forget(urls)
        _chapterStates.update { it - chapterUrl }
        MiruLog.event(TAG, "chapter-cleared", "pages" to urls.size)
    }

    override suspend fun pageFile(url: String): File? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        // A page is only substituted while translation is actually on for this book; otherwise the
        // reader must fall back to the original immediately (switching the switch off mid-chapter).
        val currentBook = activeBookUrl ?: return@withContext null
        if (targetFor(currentBook) == null) return@withContext null
        store.pageImage(url).takeIf { it.isFile }
    }

    override fun onPageVisible(bookUrl: String, chapterUrl: String, pageUrls: List<String>, index: Int) {
        if (!engine.isSupported()) return
        // Translation has to be switched on for this book (book/plugin/global level), and the
        // source script has to be one the OCR backend can read.
        val target = targetFor(bookUrl) ?: run {
            // Translation was switched off: drop the window so the worker stops making provider
            // calls for pages the reader no longer wants lettered.
            queue.stop()
            return
        }
        if (!dev.mirutime.manga.MangaLanguages.isSupported(target.source?.value)) return
        activeSource = target.source
        activeBookUrl = bookUrl
        val chapterMode = dev.mirutime.app.features.settings.data.AppSettings.mangaTranslationMode == "chapter"
        // Chapter mode runs once per chapter: restarting it on every page turn would
        // throw away work that is still useful.
        if (chapterMode && chapterUrl == chapterDone) return
        if (chapterMode) chapterDone = chapterUrl
        val ahead = if (chapterMode) {
            pageUrls.size
        } else {
            dev.mirutime.app.features.settings.data.AppSettings.mangaTranslationAhead
        }
        scope.launch {
            if (!modelsUsable()) return@launch
            ensurePipeline(targetFor(bookUrl)?.source?.value)
            queue.request(pageUrls, index, ahead)
        }
    }

    override fun refresh(url: String) {
        if (!engine.isSupported()) return
        scope.launch {
            if (!modelsUsable()) return@launch
            queue.refresh(url)
        }
    }

    /** OCR model depends on the source script, so a language change rebuilds the pipeline. */
    private suspend fun ensurePipeline(source: String?) {
        if (source == null || source == pipelineSource) return
        // Build before taking the lock: model creation is slow and must not stall a page.
        val (rec, keys) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            if (source in setOf("en", "zh", "ko")) readOcrAssets(source) else null to null
        }
        val built = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            engine.createPipeline(Typeface.create("sans-serif", Typeface.NORMAL), source, rec, keys)
        }
        if (built == null) {
            MiruLog.event(TAG, "pipeline-unavailable", "source" to source)
            return
        }
        // A pipeline owns ~247 MB of native weights, so the old one must be closed; but never while
        // a page is being processed, hence the swap under the translator's lock.
        translator.exclusive {
            if (source == pipelineSource) {
                built.close()
                return@exclusive
            }
            val previous = pipeline
            pipeline = built
            pipelineSource = source
            previous?.close()
        }
    }

    /** Bundled PP-OCR net (shared) plus the language dictionary. */
    private fun readOcrAssets(tag: String): Pair<ByteArray?, String?> = runCatching {
        val rec = context.assets.open("manga_ocr/$tag/rec.onnx").use { it.readBytes() }
        val keys = context.assets.open("manga_ocr/$tag/keys.txt").bufferedReader().use { it.readText() }
        rec to keys
    }.onFailure { MiruLog.event(TAG, "ocr-assets-missing", "lang" to tag) }.getOrDefault(null to null)

    /**
     * Models are never fetched behind the user's back: only what is already on disk is resolved.
     * Downloading is an explicit action ([downloadModels]) from the manga settings section.
     */
    private suspend fun modelsUsable(): Boolean {
        if (modelsChecked) return modelsAvailable
        modelsLock.withLock {
            if (!modelsChecked) {
                val ready = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    engine.resolveModels() != null
                }
                if (!ready) MiruLog.event(TAG, "models-absent")
                modelsAvailable = ready
                modelsChecked = true
            }
        }
        return modelsAvailable
    }

    /** Explicit user action: fetch and verify the vision weights, reporting progress. */
    fun downloadModels(onProgress: (Int) -> Unit, onDone: (Boolean) -> Unit) {
        scope.launch {
            var ok = false
            try {
                var lastPercent = -1
                ok = engine.ensureModels { progress ->
                    if (progress is ModelProgress.Downloading && progress.total > 0) {
                        val percent = (progress.bytes * 100 / progress.total).toInt()
                        if (percent != lastPercent) {
                            lastPercent = percent
                            onProgress(percent)
                        }
                    }
                }
                if (ok) ensurePipeline(activeSource?.value)
            } catch (t: Throwable) {
                MiruLog.event(TAG, "models-failed", "error" to (t::class.simpleName ?: "unknown"))
            } finally {
                if (ok) {
                    modelsAvailable = true
                    modelsChecked = true
                }
                onDone(ok)
            }
        }
    }

    private suspend fun translate(units: List<MangaUnit>, bookUrl: String): Map<String, String> {
        val target = targetFor(bookUrl) ?: run {
            MiruLog.event(TAG, "translate-skip", "reason" to "no-target")
            return emptyMap()
        }
        val translations = manager() ?: run {
            MiruLog.event(TAG, "translate-skip", "reason" to "no-manager")
            return emptyMap()
        }
        val request = BatchTranslationRequest(
            bookId = bookUrl.hashCode().toLong(),
            chapterKey = "",
            units = units.map { TranslationUnit(id = it.id, text = it.text, maxChars = it.maxChars) },
            source = target.source,
            target = target.target,
            provider = target.provider,
            prompt = target.prompt,
            revision = TranslationRevision(pipelineVersion = "$PIPELINE_VERSION-${target.source?.value ?: "none"}"),
        )
        return when (val result = translations.translateBatch(request)) {
            is Outcome.Ok -> result.value.translations
            is Outcome.Err -> {
                MiruLog.event(TAG, "translate-failed", "error" to result.error::class.simpleName)
                emptyMap()
            }
        }
    }

    private companion object {
        const val TAG = "MangaArtifacts"
        const val MODELS_DIR = "manga_models"
        const val ARTIFACTS_DIR = "manga_tx"
        const val ALPHABET = "models/alphabet-all-v5.txt"
        const val PIPELINE_VERSION = "manga-3"
    }
}
