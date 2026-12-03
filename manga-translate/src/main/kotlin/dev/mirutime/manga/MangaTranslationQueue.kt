package dev.mirutime.manga

import dev.mirutime.core.log.MiruLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/**
 * Per-page mode: translate the page the reader is on, then keep [ahead] pages warm.
 *
 * One worker: the vision stages are serialized by the native runtime anyway, and sequential work
 * keeps provider calls in order. The current page always goes first; when the reader moves, the
 * window is recomputed and pages that fell out of it are dropped from the queue.
 */
class MangaTranslationQueue(
    private val translator: MangaPageTranslator,
    private val scope: CoroutineScope,
    private val pageFile: suspend (url: String) -> File?,
    private val bookUrl: () -> String,
) {

    private var worker: Job? = null

    /** Pages the reader currently wants translated, replaced on every scroll. */
    @Volatile private var target: List<String> = emptyList()
    private val wakeup = kotlinx.coroutines.channels.Channel<Unit>(1)

    /** Pages that failed once; not retried for the same window to avoid a hot loop. */
    private val failed = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val _ready = MutableStateFlow<Set<String>>(emptySet())
    private val _progress = MutableStateFlow<Pair<Int, Int>?>(null)

    /** Pages done out of the current window, or null when nothing is running. */
    val progress: StateFlow<Pair<Int, Int>?> = _progress.asStateFlow()

    /** Page URLs whose translated artifact exists. The reader reloads a page when it enters. */
    val ready: StateFlow<Set<String>> = _ready.asStateFlow()

    /**
     * Bumped whenever a page artifact is written. A forced retranslate rewrites the same URL, so
     * `ready` is unchanged; the reader needs this revision to re-read and re-decode the page.
     */
    private val _revisions = MutableStateFlow<Map<String, Int>>(emptyMap())

    /** URL → number of times the artifact was written; a new value forces the reader to re-read. */
    val revisions: StateFlow<Map<String, Int>> = _revisions.asStateFlow()

    /** Call after a pass stored a page artifact, so the reader re-reads the file. */
    fun bumpRevision(url: String) = _revisions.update { it + (url to ((it[url] ?: 0) + 1)) }

    /** Marks a page lettered by a whole-chapter run, so the ready set and badge stay correct. */
    fun markReady(url: String) { _ready.update { it + url } }

    /** Whole-chapter runs report their own progress; the window worker keeps its own count. */
    fun reportProgress(done: Int, total: Int) { _progress.value = done to total }

    fun clearProgress() { _progress.value = null }

    /** Drops artifacts the caller deleted, so the reader re-reads them as originals. */
    fun forget(urls: Collection<String>) {
        val set = urls.toSet()
        if (set.isEmpty()) return
        _ready.update { it - set }
        failed.removeAll(set)
    }

    /**
     * @param urls page URLs of the current chapter, in reading order
     * @param currentIndex page the reader is showing
     * @param ahead how many pages after the current one to keep translated
     */
    fun request(urls: List<String>, currentIndex: Int, ahead: Int) {
        if (urls.isEmpty()) return
        target = pageWindow(urls, currentIndex, ahead)
        // A page that fell out of the window may be retried when it comes back.
        failed.retainAll(target.toSet())
        // A running worker keeps going: cancelling on every scroll would throw away the page it is
        // in the middle of and restart from the new current page, so pages ahead never got reached.
        // It re-reads [target] after each page, so a scroll only changes what comes next.
        wakeup.trySend(Unit)
        if (worker?.isActive == true) return
        publishProgress()
        worker = scope.launch { drain() }
    }

    /** Publishing a finished window would leave the reader's counter up: the worker then parks. */
    private fun publishProgress() {
        _progress.value = windowProgress(target, _ready.value, failed.toSet())
    }

    private suspend fun drain() {
        while (true) {
            val next = nextPending(target, _ready.value, failed)
            if (next == null) {
                // Park until the reader moves again instead of exiting: exiting here would race with
                // a request() that already saw this worker as active and skipped starting a new one.
                publishProgress()
                wakeup.receive()
                continue
            }
            val file = pageFile(next)
            if (file == null) {
                MiruLog.event(TAG, "page-source-missing", "url" to MiruLog.idHash(next))
                failed += next
                continue
            }
            val outcome = runCatchingCancellable { translator.process(next, file, bookUrl()) }
                .onFailure { MiruLog.event(TAG, "page-failed", "error" to (it::class.simpleName ?: "unknown")) }
                .getOrDefault(MangaPageOutcome.Failed)
            if (outcome == MangaPageOutcome.Failed) failed += next else {
                _ready.update { it + next }
                // A cached page already looks right: bumping would blank a page that is on screen.
                if (outcome == MangaPageOutcome.Written) bumpRevision(next)
            }
            val current = target
            publishProgress()
            if (current.all { it in _ready.value || it in failed }) {
                MiruLog.event(TAG, "window-done", "size" to current.size)
            }
        }
    }

    fun stop() {
        worker?.cancel()
        worker = null
        target = emptyList()
    }

    private companion object {
        const val TAG = "MangaQueue"
    }
}
