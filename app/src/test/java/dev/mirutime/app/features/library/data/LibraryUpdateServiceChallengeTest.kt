package dev.mirutime.app.features.library.data

import dev.mirutime.core.api.PluginError
import dev.mirutime.data.library.BookEntity
import dev.mirutime.data.library.LibraryDao
import dev.mirutime.data.library.LibraryRepository
import dev.mirutime.data.library.ShelfEntity
import java.lang.reflect.Proxy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// A CF challenge is source-wide: burning the remaining books of the same host
// finds nothing and only delays the run the user has to finish manually.
class LibraryUpdateServiceChallengeTest {

    private val challenge = PluginError.CfChallengeRequired(
        host = "site.example",
        url = "https://site.example/book/1",
    )

    private fun book(id: Long) = BookEntity(
        bookId = id,
        installId = "freewebnovel",
        url = "https://site.example/book/$id",
        title = "Book $id",
        author = "Author",
        coverUrl = null,
        contentType = "Novel",
        rating = 0.0,
        shelfId = "reading",
        totalChapters = 1,
        inLibrary = true,
        addedAt = 1L,
        updatedAt = 1L,
        lastReadAt = null,
        lastChapterId = null,
        lastChapterIndex = null,
        chapterListHash = null,
        lastUpdateAt = null,
        genresJson = "[]",
    )

    private fun libraryDao(books: List<BookEntity>): LibraryDao =
        Proxy.newProxyInstance(
            LibraryDao::class.java.classLoader,
            arrayOf(LibraryDao::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "libraryBooks" -> books
                "shelves" -> listOf(ShelfEntity(id = "reading", label = "Reading", position = 0))
                "recordUpdateCheck", "stampLastUpdateCheck" -> Unit
                else -> throw AssertionError("Unexpected DAO call: ${method.name}")
            }
        } as LibraryDao

    private class FailingProvider(private val error: PluginError) : LibraryBookRefreshPort {
        val refreshed = mutableListOf<String>()

        override suspend fun refreshChapterCount(bookUrl: String): Int? = null

        override suspend fun refreshChapterCountResult(
            bookUrl: String,
            lastPage: Int?,
        ): RefreshResult {
            refreshed += bookUrl
            return RefreshResult(count = null, error = error)
        }
    }

    private class ScriptedProvider(
        private val errorFor: (String) -> PluginError,
    ) : LibraryBookRefreshPort {
        val refreshed = mutableListOf<String>()

        override suspend fun refreshChapterCount(bookUrl: String): Int? = null

        override suspend fun refreshChapterCountResult(
            bookUrl: String,
            lastPage: Int?,
        ): RefreshResult {
            refreshed += bookUrl
            return RefreshResult(count = null, error = errorFor(bookUrl))
        }
    }

    @Test
    fun `cf challenge stops the rest of the source group`() = runTest {
        val provider = FailingProvider(challenge)
        val service = LibraryUpdateService(
            provider = provider,
            library = LibraryRepository(libraryDao(listOf(book(1), book(2)))),
            now = { 1_000L },
        )

        val summary = service.checkAll()

        // The second book of the same host must not reach the provider.
        assertEquals(1, provider.refreshed.size)
        assertEquals(1, summary.failed)
        assertEquals(1, summary.skipped)
        assertEquals(0, summary.checked)
        assertEquals("https://site.example/book/1", summary.challengeUrl)
        assertEquals("site.example", summary.challengeHost)
        assertEquals("freewebnovel", summary.challengeSource)
        assertEquals(challenge, summary.firstError)
        assertEquals("freewebnovel", summary.firstErrorSource)
    }

    @Test
    fun `non-challenge failure keeps checking the source group`() = runTest {
        val provider = FailingProvider(
            PluginError.Network(cause = "network", host = "site.example"),
        )
        val service = LibraryUpdateService(
            provider = provider,
            library = LibraryRepository(libraryDao(listOf(book(1), book(2)))),
            now = { 1_000L },
        )

        val summary = service.checkAll()

        assertEquals(2, provider.refreshed.size)
        assertEquals(2, summary.failed)
        assertEquals(0, summary.skipped)
        assertNull(summary.challengeUrl)
        assertNull(summary.challengeSource)
    }

    @Test
    fun `the challenge is the summary error even when another book failed first`() = runTest {
        // Two books of one source: the first fails on the network, the second
        // hits the challenge. The Updates screen and the worker both treat the
        // challenge as the actionable failure, so it must win over the earlier
        // unrelated error.
        var calls = 0
        val provider = ScriptedProvider {
            calls++
            if (calls == 1) {
                PluginError.Network(cause = "network", host = "site.example")
            } else {
                challenge
            }
        }
        val service = LibraryUpdateService(
            provider = provider,
            library = LibraryRepository(libraryDao(listOf(book(1), book(2)))),
            now = { 1_000L },
        )

        val summary = service.checkAll()

        assertEquals(provider.refreshed.toString(), 2, provider.refreshed.size)
        assertEquals(2, summary.failed)
        assertEquals(challenge, summary.firstError)
        assertEquals("freewebnovel", summary.firstErrorSource)
        assertEquals("freewebnovel", summary.challengeSource)
        assertEquals(challenge.host, summary.challengeHost)
        assertEquals(challenge.url, summary.challengeUrl)
    }
}
