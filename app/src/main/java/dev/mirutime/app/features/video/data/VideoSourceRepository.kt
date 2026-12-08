package dev.mirutime.app.features.video.data

import dev.mirutime.app.features.book.data.BookDataProvider
import dev.mirutime.core.log.MiruLog
import dev.mirutime.app.features.video.domain.VideoChapterSource
import dev.mirutime.app.features.video.domain.VideoEpisode
import dev.mirutime.app.features.video.domain.VideoLoadResult
import dev.mirutime.app.features.video.domain.videoRequestHeaders
import dev.mirutime.app.features.video.domain.videoResumePositionMs
import dev.mirutime.core.api.MiruError
import dev.mirutime.core.api.Outcome
import dev.mirutime.core.api.PluginError
import dev.mirutime.core.api.VideoStream
import dev.mirutime.data.library.ChapterSeed
import dev.mirutime.data.library.LibraryRepository
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Video data lane. Streams come only from [BookDataProvider.videoStreams] —
 * the plugin resolves its own episode page, so the host never fetches chapter
 * HTML here (unlike the text reader).
 *
 * Progress is the existing `video_progress` table: milliseconds, one row per
 * book+chapter, 95% marks the chapter read. No offline manifest yet.
 */
class VideoSourceRepository(
    private val provider: BookDataProvider,
    private val library: LibraryRepository?,
    private val pluginHeaders: suspend (String) -> Map<String, String> = { emptyMap() },
    private val now: () -> Long = System::currentTimeMillis,
    // A completed media3 download is already on disk; do not re-resolve it
    // through the plugin, or offline playback fails before the cache is read.
    private val offlineStream: suspend (bookUrl: String, chapterIndex: Int) -> VideoStream? =
        { _, _ -> null },
    // Hoster registry: a plugin that cannot decrypt an embed page returns
    // `mime="embed"`; the host captures it in the WebView.
    private val resolveEmbed: suspend (String, String, Map<String, String>) -> List<VideoStream> =
        { _, _, _ -> emptyList() },
) {
    suspend fun load(bookUrl: String, chapterIndex: Int): VideoLoadResult {
        val startedAt = System.currentTimeMillis()
        val book = provider.book(bookUrl)
        val libraryBook = library?.book(bookUrl)
        // Opening a video is a history open, same as opening the text reader:
        // the row must exist before progress can reference bookId/chapterId.
        // Only the first episode pays for it; later episodes reuse the row.
        if (library == null || libraryBook == null) {
            try {
                provider.ensureHistoryBook(bookUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MiruLog.w("video", "event=ensure-history-failed error=${e::class.simpleName}")
                // playback can continue without a history row; progress then
                // stays unsaved rather than failing the open
            }
        }

        val chapters = provider.chapters(bookUrl)
        val offline = offlineStream(bookUrl, chapterIndex)
        val pluginStreams = offline?.let(::listOf)
            ?: when (val result = provider.videoStreams(bookUrl, chapterIndex)) {
                is Outcome.Ok -> result.value
                is Outcome.Err -> return VideoLoadResult.Error(result.error.videoMessage())
            }
        val streams = resolveEmbeds(bookUrl, pluginStreams)
        if (streams.isEmpty()) {
            MiruLog.event(
                "video", "streams-empty",
                "book" to MiruLog.idHash(bookUrl),
                "chapter" to chapterIndex,
                "ms" to (System.currentTimeMillis() - startedAt),
            )
            return VideoLoadResult.Empty
        }
        MiruLog.event(
            "video", "streams-ready",
            "book" to MiruLog.idHash(bookUrl),
            "chapter" to chapterIndex,
            "count" to streams.size,
            "mega" to streams.count { it.url.startsWith("mega://", ignoreCase = true) },
            "hls" to streams.count { it.mime.equals("hls", ignoreCase = true) },
            "embed" to streams.count { it.mime.equals("embed", ignoreCase = true) },
            "ms" to (System.currentTimeMillis() - startedAt),
        )

        try {
            persistChapters(bookUrl, chapterIndex, chapters)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            MiruLog.w("video", "event=persist-chapters-failed error=${e::class.simpleName}")
            // same: missing rows only mean progress cannot attach yet
        }
        val episodes = chapters.map { chapter ->
            VideoEpisode(
                index = chapter.index,
                title = chapter.title,
                isRead = chapter.isRead,
            )
        }
        return VideoLoadResult.Ready(
            VideoChapterSource(
                bookUrl = bookUrl,
                chapterIndex = chapterIndex,
                bookTitle = book?.title ?: libraryBook?.title
                    ?: bookUrl.substringAfterLast('/').ifBlank { bookUrl },
                chapterTitle = episodes.firstOrNull { it.index == chapterIndex }?.title.orEmpty(),
                streams = streams,
                episodes = episodes,
                startPositionMs = savedPosition(bookUrl, chapterIndex),
                offline = offline != null,
            ),
        )
    }

    /** Plugin host defaults first, then the stream's own per-source headers. */
    suspend fun headersFor(stream: VideoStream): Map<String, String> =
        videoRequestHeaders(pluginHeaders(stream.url), stream.headers)

    /**
     * A plugin that cannot decrypt an embed page returns `mime="embed"`; the
     * host captures up to two embed pages and swaps them for native streams.
     * A failed capture keeps the original embed entry (the player then offers
     * the in-app browser).
     *
     * All captures share one budget so a dead host cannot hold the source list
     * for two full timeouts before the user sees anything.
     */
    private suspend fun resolveEmbeds(
        bookUrl: String,
        streams: List<VideoStream>,
    ): List<VideoStream> {
        val embeds = streams.filter { it.mime?.equals("embed", ignoreCase = true) == true }
        if (embeds.isEmpty()) return streams
        val resolved = ArrayList<VideoStream>()
        // Only the embeds that actually produced native streams leave the list:
        // a failed second host stays as a WebView fallback.
        val replaced = HashSet<String>()
        val deadline = now() + EMBED_CAPTURE_BUDGET_MS
        for (embed in embeds.take(MAX_EMBED_CAPTURES)) {
            val remaining = deadline - now()
            if (remaining <= 0) break
            val capture = try {
                withTimeoutOrNull(remaining) {
                    resolveEmbed(bookUrl, embed.url, embed.headers)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // keep the embed candidate; the player can open it in WebView
                null
            } ?: continue
            if (capture.isEmpty()) continue
            resolved += capture
            replaced += embed.url
        }
        if (resolved.isEmpty()) return streams
        val kept = streams.filterNot {
            it.mime?.equals("embed", ignoreCase = true) == true && it.url in replaced
        }
        return (kept + resolved).distinctBy { it.url }
    }

    suspend fun saveProgress(
        bookUrl: String,
        chapterIndex: Int,
        positionMs: Long,
        durationMs: Long,
    ) {
        val repo = library ?: return
        val book = repo.book(bookUrl) ?: return
        val chapter = repo.chapterByIndex(book.bookId, chapterIndex) ?: return
        val position = positionMs.coerceAtLeast(0)
        val duration = durationMs.coerceAtLeast(0)
        if (position == 0L && duration == 0L) return
        // Progress persistence is best-effort on the playback path: a closed
        // DB must not crash the player. Cancellation still propagates.
        try {
            repo.saveVideoProgress(
                bookId = book.bookId,
                chapterId = chapter.chapterId,
                positionMs = position,
                durationMs = duration,
                at = now(),
            )
            // History/Continue is book-level; a watched episode must move it.
            repo.touchHistory(book.bookId, chapter.chapterId, chapterIndex, now())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            MiruLog.w("video", "event=save-progress-failed error=${e::class.simpleName}")
            // keep playing
        }
    }

    private suspend fun savedPosition(bookUrl: String, chapterIndex: Int): Long {
        val repo = library ?: return 0
        return try {
            val book = repo.book(bookUrl) ?: return 0
            val chapter = repo.chapterByIndex(book.bookId, chapterIndex) ?: return 0
            val saved = repo.videoProgress(book.bookId, chapter.chapterId) ?: return 0
            videoResumePositionMs(saved.positionMs, saved.durationMs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            MiruLog.w("video", "event=saved-position-failed error=${e::class.simpleName}")
            0
        }
    }

    /**
     * History-only books may have no chapter rows yet; progress keys need the
     * surrogate ids, so persist the fetched list once (same shape the book
     * provider uses for its cached list).
     */
    private suspend fun persistChapters(
        bookUrl: String,
        chapterIndex: Int,
        chapters: List<dev.mirutime.app.features.book.domain.BookChapter>,
    ) {
        val repo = library ?: return
        if (chapters.isEmpty()) return
        val book = repo.book(bookUrl) ?: return
        // O(1) existence check for the current episode: only the first open
        // writes the whole chapter list.
        if (repo.chapterByIndex(book.bookId, chapterIndex) != null) return
        repo.replaceChapters(
            bookId = book.bookId,
            seeds = chapters.map { chapter ->
                ChapterSeed(
                    index = chapter.index,
                    url = chapter.url ?: "$bookUrl#chapter=${chapter.index}",
                    title = chapter.title,
                )
            },
            at = now(),
        )
    }

    private companion object {
        const val MAX_EMBED_CAPTURES = 2
        const val EMBED_CAPTURE_BUDGET_MS = 15_000L
    }
}

/** Plugin-owned text only; infrastructure failures get the localized generic. */
private fun MiruError.videoMessage(): String? = when (this) {
    is PluginError.UserMessage -> message.ifBlank { null }
    is PluginError.ScriptError -> detail.ifBlank { null }
    else -> null
}
