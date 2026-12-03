package dev.mirutime.manga

/**
 * Pages to keep translated: the page the reader is on plus [ahead] following pages.
 *
 * Counted in pages, not screens: a translation costs the same whether the image fills one screen or
 * three, so screen height is the wrong unit here (it is the right unit for source-page prefetch).
 */
internal fun pageWindow(urls: List<String>, currentIndex: Int, ahead: Int): List<String> {
    if (urls.isEmpty()) return emptyList()
    val start = currentIndex.coerceIn(0, urls.lastIndex)
    val end = (start + ahead.coerceAtLeast(0)).coerceAtMost(urls.lastIndex)
    return (start..end).map { urls[it] }
}

/** What the single worker should process next; null means the current window is satisfied. */
internal fun nextPending(
    window: List<String>,
    ready: Set<String>,
    failed: Set<String>,
): String? = window.firstOrNull { it !in ready && it !in failed }

/**
 * Done/total for a window, or null when every page is settled and no worker is needed.
 * A fully cached window must not publish a counter: the worker parks without clearing it.
 */
internal fun windowProgress(
    window: List<String>,
    ready: Set<String>,
    failed: Set<String>,
): Pair<Int, Int>? {
    val settled = window.count { it in ready || it in failed }
    return if (settled == window.size) null else window.count { it in ready } to window.size
}
