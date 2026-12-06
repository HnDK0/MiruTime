package dev.mirutime.core.api

import kotlinx.coroutines.flow.StateFlow

/** Page progress of an in-flight chapter-list fetch (1-based page counters). */
data class ChapterListProgress(
    val bookUrl: String,
    val fetchedPages: Int,
    val totalPages: Int,
)

interface PluginSource {
    val metadata: PluginMetadata

    // Plugin-declared capability (metadata.supportsSearchFilters): its
    // catalogFiltered also consumes the reserved `_query` key.
    val supportsSearchFilters: Boolean get() = metadata.supportsSearchFilters

    // Ready-made Referer for hotlink-protected images (covers) of this
    // source. NoveLA precedent (SourceInterface.kt:38-43): the Lua `referer`
    // global at the script root, e.g. "https://site.com/". "" = undeclared,
    // the caller falls back to a Referer derived from the image URL.
    val referer: String get() = ""

    // Optional Origin header for this source's image requests. Some CDNs
    // (kagane's kstatic.to) authorize reads by the source Origin, not by
    // Referer. "" = undeclared; the image loader then sends no Origin.
    val imageOrigin: String get() = ""

    // Rewrites a chapter URL before fetching (NoveLA precedent:
    // SourceInterface.kt:47 `suspend fun transformChapterUrl(url: String):
    // String = url`). Lua plugins declare no such hook — identity is the
    // whole contract here; built-in sources override it.
    suspend fun transformChapterUrl(url: String): String = url

    suspend fun catalog(index: Int): Outcome<CatalogPage>

    suspend fun search(index: Int, query: String): Outcome<CatalogPage>

    suspend fun catalogFiltered(
        index: Int,
        filters: Map<String, List<String>>,
    ): Outcome<CatalogPage>

    suspend fun book(url: String): Outcome<BookMeta>

    suspend fun chapters(url: String): Outcome<List<Chapter>>

    /**
     * Page progress of the current chapter-list fetch, or null when the source
     * has no page counter. The UI uses it to show "pages N/M" and to tell a
     * resumed retry (early pages come from the plugin cache) from a restart.
     */
    val chaptersProgress: StateFlow<ChapterListProgress?>? get() = null

    // True when the source exposes parsePage and chapterPage(url, 1..n) works;
    // false means callers must use chapters() (which always drains).
    val supportsPages: Boolean get() = false

    // One page of the chapter list. Sources without pagination return Err —
    // callers gate on supportsPages.
    suspend fun chapterPage(url: String, page: Int): Outcome<ChapterPage> =
        Outcome.Err(PluginError.ScriptError("chapterPage is not supported by this source"))

    /**
     * Optional NoveLA getChapterListHash: a cheap chapter-list probe used by
     * library updates. Null means the source has no hash; callers fetch the
     * full chapter list instead.
     */
    suspend fun chapterListHash(url: String): Outcome<String?> = Outcome.Ok(null)

    suspend fun chapterContent(html: String, url: String): Outcome<ChapterContent>

    suspend fun filters(): Outcome<List<Map<String, String>>>

    suspend fun settingsSchema(): Outcome<List<Map<String, String>>>

    fun close() {}
}
