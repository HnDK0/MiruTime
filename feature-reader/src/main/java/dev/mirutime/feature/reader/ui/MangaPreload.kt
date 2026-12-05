package dev.mirutime.feature.reader.ui

import dev.mirutime.feature.reader.MangaReaderLimits
import kotlin.math.roundToInt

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
