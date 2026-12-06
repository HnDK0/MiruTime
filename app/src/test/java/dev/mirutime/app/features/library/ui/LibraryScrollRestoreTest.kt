package dev.mirutime.app.features.library.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryScrollRestoreTest {

    @Test
    fun `no saved position loads one page`() {
        assertEquals(1, restorePageCount(firstVisibleIndex = null, columns = 3))
        assertEquals(1, restorePageCount(firstVisibleIndex = 0, columns = 3))
    }

    @Test
    fun `rows above a page size stay on the first page`() {
        assertEquals(1, restorePageCount(firstVisibleIndex = 59, columns = 1))
        assertEquals(1, restorePageCount(firstVisibleIndex = 13, columns = 3))
    }

    @Test
    fun `grid rows map to the books under them`() {
        // 60 rows of one book each: exactly one page.
        assertEquals(1, restorePageCount(firstVisibleIndex = 60, columns = 1))
        // 21 grid rows at three columns are 63 books: the second page is needed.
        assertEquals(2, restorePageCount(firstVisibleIndex = 21, columns = 3))
    }

    @Test
    fun `a deep position is capped like a post-mutation refresh`() {
        assertEquals(5, restorePageCount(firstVisibleIndex = 100, columns = 3))
        assertEquals(5, restorePageCount(firstVisibleIndex = 10_000, columns = 6))
    }

    @Test
    fun `a broken column count never divides by zero`() {
        assertEquals(1, restorePageCount(firstVisibleIndex = 5, columns = 0))
    }

    @Test
    fun `a restore waits for the rows and the pages under them`() {
        // Skeleton frame: nothing to scroll.
        assertFalse(
            scrollRestoreReady(savedIndex = 40, rows = 0, pagesLoaded = 3, hasMore = true, columns = 3),
        )
        // Rows are back but the pages under row 40 are still loading.
        assertFalse(
            scrollRestoreReady(savedIndex = 40, rows = 60, pagesLoaded = 1, hasMore = true, columns = 3),
        )
        assertTrue(
            scrollRestoreReady(savedIndex = 40, rows = 60, pagesLoaded = 3, hasMore = true, columns = 3),
        )
        // A library that shrank restores as close as its last row.
        assertTrue(
            scrollRestoreReady(savedIndex = 40, rows = 12, pagesLoaded = 1, hasMore = false, columns = 3),
        )
    }
}
