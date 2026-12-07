package dev.mirutime.feature.reader.ui

import dev.mirutime.app.features.reader.document.BlockId
import dev.mirutime.app.features.reader.document.BlockKind
import dev.mirutime.app.features.reader.document.ReaderBlock
import dev.mirutime.app.features.reader.document.ReaderChapter
import dev.mirutime.app.features.reader.document.ReaderDocument
import dev.mirutime.app.features.reader.document.ReadingAnchor
import dev.mirutime.feature.reader.MangaFeedPlanner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MangaWebtoonSyncTest {
    private val chapters = (1..3).map { ReaderChapter("b#chapter=$it", it, "Chapter $it", false) }

    private fun doc(index: Int, pageCount: Int): ReaderDocument {
        val chapterUrl = "b#chapter=$index"
        return ReaderDocument(
            bookUrl = "b",
            chapterUrl = chapterUrl,
            chapterIndex = index,
            title = "Chapter $index",
            blocks = (0 until pageCount).map { page ->
                ReaderBlock(
                    id = BlockId(chapterUrl, page),
                    kind = BlockKind.Image,
                    original = "",
                    imageRef = "https://img/$index/$page.jpg",
                )
            },
        )
    }

    @Test
    fun `resolveVisibleMangaPage tracks stable key across prepend and prune`() {
        val ch2Strip = MangaFeedPlanner.plan(
            chapters = chapters,
            documents = mapOf(2 to doc(2, 3)),
            activeIndex = 2,
        )
        val visibleKey = ch2Strip[1].id // m:2:1

        // Prepending chapter 1 shifts indices by 4, but stable key still resolves ch2 page 1.
        val prepended = MangaFeedPlanner.plan(
            chapters = chapters,
            documents = mapOf(1 to doc(1, 4), 2 to doc(2, 3), 3 to doc(3, 2)),
            activeIndex = 2,
        )
        val resolved = resolveVisibleMangaPage(prepended, visibleKey)
        assertEquals(2, resolved?.chapterIndex)
        assertEquals(1, resolved?.pageIndex)

        assertNull(resolveVisibleMangaPage(prepended, null))
        assertNull(resolveVisibleMangaPage(prepended, "m:99:0"))
    }

    @Test
    fun `webtoonFallbackIndex prefers exact anchor then active chapter start`() {
        val strip = MangaFeedPlanner.plan(
            chapters = chapters,
            documents = mapOf(1 to doc(1, 3), 2 to doc(2, 3)),
            activeIndex = 2,
        )
        val exact = ReadingAnchor("b#chapter=2", BlockId("b#chapter=2", 2), 0)
        assertEquals(5, webtoonFallbackIndex(strip, activeChapterIndex = 2, anchor = exact))

        // Missing block inside active chapter falls back to ch2 page 0 (index 3), never ch1 (0).
        val stale = ReadingAnchor("b#chapter=2", BlockId("b#chapter=2", 99), 0)
        assertEquals(3, webtoonFallbackIndex(strip, activeChapterIndex = 2, anchor = stale))
        assertEquals(3, webtoonFallbackIndex(strip, activeChapterIndex = 2, anchor = null))
        assertEquals(0, webtoonFallbackIndex(emptyList(), activeChapterIndex = 2, anchor = null))
    }

    @Test
    fun `clampWebtoonOffsetPx guards missing ratios and clamps to measured height`() {
        assertEquals(0, clampWebtoonOffsetPx(offsetPx = 400, pageWidthPx = 1000, ratio = null))
        assertEquals(0, clampWebtoonOffsetPx(offsetPx = -20, pageWidthPx = 1000, ratio = 1.5f))
        assertEquals(0, clampWebtoonOffsetPx(offsetPx = 400, pageWidthPx = 0, ratio = 1.5f))
        assertEquals(400, clampWebtoonOffsetPx(offsetPx = 400, pageWidthPx = 1000, ratio = 1.5f))
        assertEquals(1499, clampWebtoonOffsetPx(offsetPx = 5000, pageWidthPx = 1000, ratio = 1.5f))
    }

    @Test
    fun `preload scheduler keeps overlapping downloads and cancels stale jumps`() = runTest {
        val scheduler = MangaPreloadScheduler(this)
        val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
        val cancelled = mutableSetOf<String>()
        val started = mutableListOf<String>()

        suspend fun load(url: String) {
            started += url
            val gate = gates.getOrPut(url) { CompletableDeferred() }
            try {
                gate.await()
            } catch (t: kotlinx.coroutines.CancellationException) {
                cancelled += url
                throw t
            }
        }

        scheduler.update(listOf("u1", "u2", "u3"), ::load)
        runCurrent()
        assertEquals(listOf("u1", "u2", "u3"), started)

        // Advance window by one page: u2 and u3 remain running without restart, u1 is cancelled.
        scheduler.update(listOf("u2", "u3", "u4"), ::load)
        runCurrent()
        assertEquals(setOf("u1"), cancelled)
        assertEquals(listOf("u1", "u2", "u3", "u4"), started)

        // Jump far via scrubber: u2, u3, u4 are cancelled immediately.
        scheduler.update(listOf("u20", "u21"), ::load)
        runCurrent()
        assertTrue(setOf("u1", "u2", "u3", "u4").all { it in cancelled })

        scheduler.cancelAll()
        advanceUntilIdle()
        assertTrue("u20" in cancelled)
        assertTrue("u21" in cancelled)
        assertFalse(gates["u20"]!!.isCompleted)
    }
}
