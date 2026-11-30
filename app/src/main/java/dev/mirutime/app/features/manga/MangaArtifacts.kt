package dev.mirutime.app.features.manga

import dev.mirutime.translator.LanguageCode
import dev.mirutime.translator.PromptSpec
import dev.mirutime.translator.ProviderId
import java.io.File
import kotlinx.coroutines.flow.StateFlow

/** Where a book's manga translation should go, resolved from the user's translation settings. */
data class MangaTranslationTarget(
    val provider: ProviderId,
    val source: LanguageCode?,
    val target: LanguageCode,
    val prompt: PromptSpec?,
)

/** Progress of a whole-chapter manga translation, shown on the book page and in the chapter list. */
enum class MangaChapterStatus { Queued, Running, Ready, Failed }

data class MangaChapterState(
    val status: MangaChapterStatus,
    val done: Int = 0,
    val total: Int = 0,
)

/**
 * Manga lettering, when this build supports it. The plain build returns null everywhere and the
 * reader behaves exactly as before.
 */
interface MangaArtifacts {
    /** Page URLs whose lettered artifact is ready; a page reloads when it enters this set. */
    val translatedPages: StateFlow<Set<String>>

    /** The lettered page file, or null when this page is not translated (show the source). */
    suspend fun pageFile(url: String): File?

    /** Warms the translation window around the visible page. */
    fun onPageVisible(bookUrl: String, chapterUrl: String, pageUrls: List<String>, index: Int)

    /** Re-translates one page from scratch (explicit user action). */
    fun refresh(url: String)

    /** Pages done out of the pages being prepared, or null when idle. */
    val progress: StateFlow<Pair<Int, Int>?>

    /** Per-chapter job progress, keyed by chapter URL. */
    val chapterStates: StateFlow<Map<String, MangaChapterState>>

    /** Translates every page of a chapter, downloading the sources as needed. */
    fun translateChapter(bookUrl: String, chapterIndex: Int, chapterUrl: String)

    /** Deletes one chapter's lettered pages and clears its badge ("delete translations"). */
    suspend fun clearChapter(bookUrl: String, chapterIndex: Int, chapterUrl: String)
}
