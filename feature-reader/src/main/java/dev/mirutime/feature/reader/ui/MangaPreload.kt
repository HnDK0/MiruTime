package dev.mirutime.feature.reader.ui

import dev.mirutime.app.features.reader.document.ReadingAnchor
import dev.mirutime.feature.reader.MangaFeedPage
import dev.mirutime.feature.reader.MangaReaderLimits
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * One preload window for every manga path: the reader warms [MangaPreloadAhead] pages forward and
 * [MangaPreloadBehind] back, and the translator translates the same number ahead. At least
 * [MangaPreloadAheadMin] pages, five by default, at most [MangaPreloadAheadMax].
 */
internal const val MangaPreloadAhead = MangaReaderLimits.AheadDefault
internal const val MangaPreloadAheadMin = MangaReaderLimits.AheadMin
internal const val MangaPreloadAheadMax = MangaReaderLimits.AheadMax
internal const val MangaPreloadBehind = 2

/** Typical webtoon aspect for a page whose real ratio is not measured yet. */
internal const val MangaWebtoonFallbackRatio = 3f

/**
 * Pages to warm around [currentPage]; the current page is already displayed. [ahead] is clamped
 * so a stored preference outside the window cannot switch preloading off entirely.
 */
internal fun mangaPreloadIndices(
    currentPage: Int,
    pageCount: Int,
    ahead: Int = MangaPreloadAhead,
    behind: Int = MangaPreloadBehind,
): List<Int> {
    if (pageCount <= 0) return emptyList()
    val forward = ahead.coerceIn(MangaPreloadAheadMin, MangaPreloadAheadMax)
    val back = behind.coerceAtLeast(0)
    val next = ((currentPage + 1)..(currentPage + forward)).filter { it in 0 until pageCount }
    val previous = ((currentPage - back)..(currentPage - 1)).filter { it in 0 until pageCount }
    return next + previous
}

internal fun mangaScrubberPage(value: Float, pageCount: Int): Int =
    if (pageCount <= 0) 0 else value.roundToInt().coerceIn(0, pageCount - 1)

/**
 * Resolves the visible webtoon item by its stable key (`MangaFeedPage.id`) rather than positional
 * index, so prepending a previous chapter or pruning a far one never resolves the wrong page.
 */
internal fun resolveVisibleMangaPage(
    strip: List<MangaFeedPage>,
    visibleKey: Any?,
): MangaFeedPage? {
    val key = visibleKey as? String ?: return null
    return strip.firstOrNull { it.id == key }
}

/**
 * Target index in [strip] for restore or chapter entry. Falls back to the first page of
 * [activeChapterIndex] before falling back to 0, so a missing anchor never lands on a stitched
 * previous chapter.
 */
internal fun webtoonFallbackIndex(
    strip: List<MangaFeedPage>,
    activeChapterIndex: Int,
    anchor: ReadingAnchor?,
): Int {
    if (strip.isEmpty()) return 0
    if (anchor != null) {
        val exact = strip.indexOfFirst {
            it.chapterUrl == anchor.chapterUrl && it.page.id == anchor.blockId
        }
        if (exact >= 0) return exact
    }
    val activeStart = strip.indexOfFirst { it.chapterIndex == activeChapterIndex }
    return if (activeStart >= 0) activeStart else 0
}

/**
 * Clamps a saved webtoon scroll offset to the known page height. When [ratio] is not measured
 * yet, returns 0 so `scrollToItem` never overshoots a fallback-height placeholder into the next
 * page; the caller applies the clamped offset once the ratio lands.
 */
internal fun clampWebtoonOffsetPx(
    offsetPx: Int,
    pageWidthPx: Int,
    ratio: Float?,
): Int {
    if (offsetPx <= 0 || pageWidthPx <= 0 || ratio == null || ratio <= 0f) return 0
    val maxOffset = (ratio * pageWidthPx).roundToInt().coerceAtLeast(1) - 1
    return offsetPx.coerceIn(0, maxOffset.coerceAtLeast(0))
}

/**
 * Manages in-flight preload jobs for the current window. Pages still inside the window keep
 * running without restart; pages left behind (for example after a scrubber jump) are cancelled.
 */
internal class MangaPreloadScheduler(private val scope: CoroutineScope) {
    private val jobs = mutableMapOf<String, Job>()

    fun update(urls: List<String>, load: suspend (String) -> Unit) {
        val distinctUrls = urls.filter { it.isNotBlank() }.distinct()
        val targetSet = distinctUrls.toHashSet()
        val stale = jobs.keys.filter { it !in targetSet }
        stale.forEach { url ->
            jobs.remove(url)?.cancel()
        }
        distinctUrls.forEach { url ->
            val existing = jobs[url]
            if (existing == null || !existing.isActive) {
                val job = scope.launch {
                    val self = coroutineContext[Job]
                    try {
                        load(url)
                    } finally {
                        if (self != null && jobs[url] === self) {
                            jobs.remove(url)
                        }
                    }
                }
                if (job.isActive) {
                    jobs[url] = job
                }
            }
        }
    }

    fun cancelAll() {
        val all = jobs.values.toList()
        jobs.clear()
        all.forEach { it.cancel() }
    }
}
