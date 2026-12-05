package dev.mirutime.manga

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RectF
import dev.mirutime.core.log.MiruLog
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.io.File

/** One piece of text to translate, with the character budget its bubble can hold. */
data class MangaUnit(val id: String, val text: String, val maxChars: Int)

/** Translation port: implemented by the app on top of the existing translator module. */
fun interface MangaTranslatePort {
    /** Returns bubble id → translated text. Empty map means the provider gave nothing usable. */
    suspend fun translate(units: List<MangaUnit>, bookUrl: String): Map<String, String>
}

enum class MangaForce {
    NONE,

    /**
     * Re-detect, re-OCR, re-translate and re-letter. Cheaper per-stage retries would need the
     * erased page kept on disk as well; not worth the doubled storage for an explicit action.
     */
    FULL,
}

/**
 * Outcome of [MangaPageTranslator.process]. [Cached] means the stored artifact already matched the
 * source, so nothing was written: no reader needs to reload the page.
 */
enum class MangaPageOutcome { Failed, Cached, Written, WrittenPartial }

/**
 * Turns one source page into a lettered page artifact.
 *
 * Vision runs once per page; the bubble list is persisted next to the image so a retranslate does
 * not pay for detection and OCR again. Nothing is written when the provider returns nothing usable —
 * the reader keeps showing the original page.
 */
class MangaPageTranslator(
    /** Built once the models are downloaded; a pipeline owns native sessions. */
    private val pipelineProvider: () -> MangaPipeline,
    private val store: MangaTranslationStore,
    private val translate: MangaTranslatePort,
    /** Version *and* source/target/provider: a language or provider switch must invalidate the cache. */
    private val pipelineVersion: (bookUrl: String) -> String,
) {
    /** A pipeline owns native sessions and is not concurrency-safe; the reader window and a
     *  chapter job can both ask for a page, so every run is serialized. */
    private val lock = Mutex()

    /** @return the outcome; [MangaPageOutcome.Cached] wrote nothing, so readers must not reload. */
    suspend fun process(
        pageUrl: String,
        pageFile: File,
        bookUrl: String,
        force: MangaForce = MangaForce.NONE,
        index: Int = 0,
    ): MangaPageOutcome = lock.withLock {
        runPage(pageUrl, pageFile, bookUrl, force, index)
    }

    /**
     * Runs [block] with no page in flight. Swapping the pipeline needs it: closing native sessions
     * while [runPage] is decoding or detecting would crash the process.
     */
    suspend fun exclusive(block: suspend () -> Unit) = lock.withLock { block() }

    private suspend fun runPage(
        pageUrl: String,
        pageFile: File,
        bookUrl: String,
        force: MangaForce,
        index: Int,
    ): MangaPageOutcome {
        val key = store.keyFor(pageFile, pipelineVersion(bookUrl))
        // isReady checks both the JSON key and that the image is non-empty; the old
        // isFile-only test served a truncated WebP forever after a disk-full write.
        if (force == MangaForce.NONE && store.isReady(pageUrl, key)) return MangaPageOutcome.Cached
        // Resolve the pipeline first: it throws when the models are not ready, and a page
        // decoded before that would leak (~40 MB ARGB) on every drain attempt.
        val pipeline = pipelineProvider()
        val page = decode(pageFile) ?: run {
            MiruLog.event(TAG, "page-skip", "reason" to "decode", "index" to index)
            return MangaPageOutcome.Failed
        }
        var vision: MangaPageVision? = null
        var lettered: Bitmap? = null
        try {
            val analyzed = pipeline.analyze(page)
            vision = analyzed
            if (analyzed.bubbles.isEmpty()) {
                store.write(
                    pageUrl,
                    page = StoredPage(analyzed.cleaned.width, analyzed.cleaned.height, key, emptyList()),
                    imageBytes = encode(analyzed.cleaned),
                )
                MiruLog.event(TAG, "page-empty", "index" to index)
                return MangaPageOutcome.Written
            }

            val translations = translateUnits(analyzed.bubbles, bookUrl)
            if (translations.isEmpty()) {
                MiruLog.event(TAG, "page-skip", "reason" to "no-translation", "index" to index)
                return MangaPageOutcome.Failed
            }
            // Bubbles without a usable translation keep their original pixels; the page is
            // still useful, but the chapter must not claim a full success.
            val partial = analyzed.bubbles.any {
                !MangaPipeline.isUsableTranslation(it.sourceText, translations[it.id].orEmpty())
            }
            val rendered = pipeline.render(analyzed, translations)
            lettered = rendered
            if (rendered == null) {
                MiruLog.event(TAG, "page-skip", "reason" to "no-lettering", "index" to index)
                return MangaPageOutcome.Failed
            }
            write(pageUrl, key, analyzed, rendered, translations)
            MiruLog.event(
                TAG, "page-done", "index" to index, "bubbles" to analyzed.bubbles.size, "partial" to partial,
            )
            return if (partial) MangaPageOutcome.WrittenPartial else MangaPageOutcome.Written
        } finally {
            // The original page is the restore source until render; the cleaned and lettered
            // bitmaps are freed on every exit, including cancellation and store failures.
            page.recycle()
            vision?.cleaned?.recycle()
            lettered?.recycle()
        }
    }

    private suspend fun translateUnits(bubbles: List<MangaBubble>, bookUrl: String): Map<String, String> {
        val started = android.os.SystemClock.elapsedRealtime()
        val map = runCatchingCancellable {
            translate.translate(bubbles.map { MangaUnit(it.id, it.sourceText, it.maxChars) }, bookUrl)
        }.onFailure {
            MiruLog.event(TAG, "translate-failed", "error" to (it::class.simpleName ?: "unknown"))
        }.getOrDefault(emptyMap())
        MiruLog.event(
            TAG, "stage-time", "stage" to "translate",
            "bubbles" to bubbles.size, "ms" to (android.os.SystemClock.elapsedRealtime() - started),
        )
        return map
    }

    private fun write(
        pageUrl: String,
        key: String,
        vision: MangaPageVision,
        lettered: Bitmap,
        translations: Map<String, String>,
    ) {
        val stored = StoredPage(
            width = lettered.width,
            height = lettered.height,
            key = key,
            bubbles = vision.bubbles.map {
                StoredBubble(
                    id = it.id,
                    left = it.box.left, top = it.box.top, right = it.box.right, bottom = it.box.bottom,
                    onArt = it.onArt,
                    source = it.sourceText,
                    maxChars = it.maxChars,
                    translated = translations[it.id]
                        ?.takeIf { text -> MangaPipeline.isUsableTranslation(it.sourceText, text) }
                        .orEmpty(),
                    erase = listOf(it.eraseBox.left, it.eraseBox.top, it.eraseBox.right, it.eraseBox.bottom),
                )
            },
        )
        store.write(pageUrl, stored, encode(lettered))
    }

    private fun decode(file: File): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val pixels = bounds.outWidth.toLong() * bounds.outHeight
        if (pixels <= 0 || pixels > MAX_PAGE_PIXELS) {
            MiruLog.event(TAG, "decode-reject", "pixels" to pixels)
            return null
        }
        // A tall webtoon page is ~40 MB per bitmap. Keep only the ARGB copy the pipeline needs:
        // dropping the decode result unrecycled leaks that much native memory per page.
        val decoded = BitmapFactory.decodeFile(file.absolutePath) ?: return null
        try {
            decoded.copy(Bitmap.Config.ARGB_8888, false)
        } finally {
            decoded.recycle()
        }
    }.getOrNull()

    private fun encode(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.WEBP, WEBP_QUALITY, out)
        return out.toByteArray()
    }

    private fun StoredBubble.toBubble(): MangaBubble = MangaBubble(
        id = id,
        box = RectF(left, top, right, bottom),
        eraseBox = erase?.takeIf { e -> e.size == 4 }
            ?.let { e -> RectF(e[0], e[1], e[2], e[3]) }
            ?: RectF(left, top, right, bottom),
        onArt = onArt,
        sourceText = source,
        maxChars = maxChars,
        translatedText = translated,
    )

    private companion object {
        const val TAG = "MangaPage"
        const val WEBP_QUALITY = 92

        /** Region decoding is not used yet; a page bigger than this would need tiling. */
        const val MAX_PAGE_PIXELS = 32_000_000L
    }
}
