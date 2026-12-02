package dev.mirutime.app.features.library.data

import dev.mirutime.data.library.LibraryGenreFacet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

// The chips select genre keys; the SQL filter matches the raw stored spellings.
class LibraryGenreExpansionTest {

    private val facets = listOf(
        LibraryGenreFacet(
            key = "fantasy",
            label = "Fantasy",
            variants = listOf("FANTASY ", "Fantasy", "fantasy"),
        ),
        LibraryGenreFacet(key = "гарем", label = "Гарем", variants = listOf("Гарем", "ГАРЕМ")),
    )

    @Test
    fun `a key expands to every stored spelling of its facet`() {
        assertEquals(
            setOf("FANTASY ", "Fantasy", "fantasy", "Гарем", "ГАРЕМ"),
            expandGenreKeys(setOf("fantasy", "гарем"), facets),
        )
    }

    @Test
    fun `a key without a loaded facet is passed through`() {
        // Facets are fetched after the first frame, and a stored selection may
        // name a genre no book carries any more: neither may be dropped.
        assertEquals(setOf("scifi"), expandGenreKeys(setOf("scifi"), emptyList()))
        assertEquals(setOf("scifi"), expandGenreKeys(setOf("scifi"), facets))
        assertEquals(emptySet<String>(), expandGenreKeys(emptySet(), facets))
    }

    @Test
    fun `a selection that outlived its facets is dropped once they load`() {
        assertEquals(setOf("fantasy"), pruneMissing(setOf("fantasy", "попаданцы"), setOf("fantasy", "гарем")))
        // Nothing to drop: the same instance comes back, so the caller can skip
        // the state write entirely.
        val same = setOf("fantasy")
        assertSame(same, pruneMissing(same, setOf("fantasy", "гарем")))
        // An empty facet list means "not loaded": never prune on it.
        assertSame(same, pruneMissing(same, emptySet()))
    }
}
