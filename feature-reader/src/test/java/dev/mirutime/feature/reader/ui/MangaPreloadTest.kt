package dev.mirutime.feature.reader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaPreloadTest {
    @Test
    fun `the window keeps five pages ahead and two behind`() {
        assertEquals(
            listOf(6, 7, 8, 9, 10, 3, 4),
            mangaPreloadIndices(currentPage = 5, pageCount = 20),
        )
    }

    @Test
    fun `the window clamps at the chapter edges`() {
        assertEquals(listOf(1, 2, 3, 4, 5), mangaPreloadIndices(currentPage = 0, pageCount = 20))
        assertEquals(listOf(17, 18), mangaPreloadIndices(currentPage = 19, pageCount = 20))
        assertEquals(listOf(2, 0), mangaPreloadIndices(currentPage = 1, pageCount = 3))
        assertTrue(mangaPreloadIndices(currentPage = 0, pageCount = 0).isEmpty())
    }

    @Test
    fun `ahead is never below two nor above ten`() {
        assertEquals(2, mangaPreloadIndices(5, 20, ahead = 0).count { it > 5 })
        assertEquals(10, mangaPreloadIndices(5, 30, ahead = 99).count { it > 5 })
        assertEquals(5, mangaPreloadIndices(5, 30, ahead = 5).count { it > 5 })
    }

    @Test
    fun `behind can be turned off or widened`() {
        assertEquals(listOf(6, 7), mangaPreloadIndices(5, 20, ahead = 2, behind = 0))
        assertTrue(mangaPreloadIndices(5, 20, ahead = 2, behind = 3).filter { it < 5 } == listOf(2, 3, 4))
    }

    @Test
    fun `the current page is never returned`() {
        assertTrue(mangaPreloadIndices(currentPage = 5, pageCount = 20).none { it == 5 })
    }

    @Test
    fun `scrubber values map to zero-based pages inside the range`() {
        assertEquals(0, mangaScrubberPage(0f, pageCount = 10))
        assertEquals(1, mangaScrubberPage(1.4f, pageCount = 10))
        assertEquals(9, mangaScrubberPage(99f, pageCount = 10))
        assertEquals(0, mangaScrubberPage(5f, pageCount = 0))
    }
}
