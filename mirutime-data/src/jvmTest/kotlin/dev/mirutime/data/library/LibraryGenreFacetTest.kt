package dev.mirutime.data.library

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

// Genre facets fold case/space variants on read: the DB keeps every spelling a
// plugin sent, the chip list must not show "Action", "action" and "ACTION " as
// three genres.
class LibraryGenreFacetTest {
    private lateinit var db: LibraryDatabase
    private lateinit var repository: LibraryRepository

    @BeforeTest
    fun setUp() = runTest {
        db = Room.inMemoryDatabaseBuilder<LibraryDatabase>(
            factory = LibraryDatabaseConstructor::initialize,
        )
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
        repository = LibraryRepository(db.libraryDao())
        repository.ensureDefaultShelves()
    }

    @AfterTest
    fun tearDown() {
        db.close()
    }

    @Test
    fun `the key folds case and space runs and keeps punctuation and script`() {
        assertEquals(genreKey("Action"), genreKey("action"))
        assertEquals(genreKey("Action"), genreKey("  ACTION "))
        assertEquals(genreKey("Гарем"), genreKey("ГАРЕМ"))
        assertEquals("science fiction", genreKey("  Science   Fiction "))
        assertNotEquals(genreKey("Sci-Fi"), genreKey("SciFi"))
        assertNotEquals(genreKey("Fantasy"), genreKey("Фэнтези"))
    }

    @Test
    fun `tag and json spellings of one genre become a single facet`() = runTest {
        // Two books, one stores the tag spelling, the other the genresJson one.
        seedBook("first", tags = listOf("Fantasy"), genres = listOf("fantasy"))
        seedBook("second", tags = emptyList(), genres = listOf("FANTASY "))
        seedBook("third", tags = listOf("Гарем"), genres = listOf("ГАРЕМ"))
        seedBook("fourth", tags = listOf("Sci-Fi"), genres = listOf("SciFi"))
        seedBook("fifth", tags = listOf("Фэнтези"), genres = emptyList())

        val facets = repository.libraryFacets().genres.associateBy { it.key }

        // One chip for every spelling of one key, labelled by the tag spelling.
        val fantasy = facets.getValue("fantasy")
        assertEquals("Fantasy", fantasy.label)
        assertEquals(listOf("FANTASY ", "Fantasy", "fantasy"), fantasy.variants)

        assertEquals("Гарем", facets.getValue("гарем").label)
        // Punctuation and script stay part of the key.
        assertEquals("Sci-Fi", facets.getValue("sci-fi").label)
        assertEquals("SciFi", facets.getValue("scifi").label)
        assertEquals("Фэнтези", facets.getValue("фэнтези").label)
        assertNotEquals(facets.getValue("fantasy").key, facets.getValue("фэнтези").key)

        // Folding must not lose or invent books: the group's hits are the sum of
        // the raw spellings' hits.
        val rawRows = db.libraryDao().libraryPageGenres(libraryGenresQuery().toRawQuery())
        assertEquals(
            3,
            rawRows.filter { genreKey(it.name) == "fantasy" }.sumOf { it.hits },
        )
        // A book carrying the same spelling as a tag and in genresJson is still
        // one book, or the "most books" label rule would double-count it.
        seedBook("sixth", tags = listOf("Action"), genres = listOf("Action"))
        val action = db.libraryDao()
            .libraryPageGenres(libraryGenresQuery().toRawQuery())
            .single { it.name == "Action" }
        assertEquals(1, action.hits)
        assertEquals(1, action.tagHits)
    }

    @Test
    fun `the label prefers tags then book count then mixed case`() {
        val facets = libraryGenreFacets(
            listOf(
                // Same hits, only the tag side decides: "thriller" is all lower,
                // "THRILLER" all caps, and the tag must win anyway.
                GenreFacetRow("THRILLER", tagHits = 0, hits = 1),
                GenreFacetRow("thriller", tagHits = 1, hits = 1),
                // Both from tags, the spelling on more books wins.
                GenreFacetRow("Poetry", tagHits = 1, hits = 1),
                GenreFacetRow("poetry", tagHits = 3, hits = 3),
                // Neither from tags and equal counts: mixed case beats all caps.
                GenreFacetRow("ANTHOLOGY", tagHits = 0, hits = 1),
                GenreFacetRow("Anthology", tagHits = 0, hits = 1),
                // Fully equal: the smaller string keeps the order deterministic.
                GenreFacetRow("detective", tagHits = 0, hits = 1),
                GenreFacetRow("Detective", tagHits = 0, hits = 1),
            ),
        ).associateBy { it.key }

        assertEquals("thriller", facets.getValue("thriller").label)
        assertEquals("poetry", facets.getValue("poetry").label)
        assertEquals("Anthology", facets.getValue("anthology").label)
        assertEquals("Detective", facets.getValue("detective").label)
        // Sorted by key so the chip list does not jump between loads.
        assertEquals(
            listOf("anthology", "detective", "poetry", "thriller"),
            facets.keys.toList(),
        )
    }

    private suspend fun seedBook(
        name: String,
        tags: List<String>,
        genres: List<String>,
    ): BookEntity {
        val dao = db.libraryDao()
        val bookId = dao.upsertBook(
            BookEntity(
                installId = "src-0",
                url = "https://site/$name",
                title = name,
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
                genresJson = genres.joinToString(",", "[", "]") { "\"$it\"" },
            ),
        )
        for (tag in tags) {
            val normalized = genreKey(tag)
            val tagId = dao.tagByNormalized(normalized)?.tagId
                ?: dao.upsertTag(
                    TagEntity(
                        name = tag,
                        normalizedName = normalized,
                        kind = "GENRE",
                        createdAt = 1L,
                    ),
                )
            dao.upsertBookTag(BookTagEntity(bookId = bookId, tagId = tagId))
        }
        return repository.book(bookId)!!
    }
}
