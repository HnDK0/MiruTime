package dev.mirutime.manga

import org.junit.Assert.assertEquals
import org.junit.Test

class MangaWindowTest {

    private val urls = (0 until 10).map { "p$it" }

    @Test
    fun `window starts at the current page and spans ahead pages`() {
        assertEquals(listOf("p3", "p4", "p5", "p6", "p7", "p8"), pageWindow(urls, 3, 5))
    }

    @Test
    fun `window clamps at the last page`() {
        assertEquals(listOf("p8", "p9"), pageWindow(urls, 8, 5))
    }

    @Test
    fun `zero ahead means only the current page`() {
        assertEquals(listOf("p4"), pageWindow(urls, 4, 0))
    }

    @Test
    fun `out of range current page is clamped`() {
        assertEquals(listOf("p9"), pageWindow(urls, 99, 0))
        assertEquals(listOf("p0", "p1"), pageWindow(urls, -5, 1))
    }

    @Test
    fun `empty chapter yields nothing`() {
        assertEquals(emptyList<String>(), pageWindow(emptyList(), 0, 5))
    }

    @Test
    fun `moving the window picks up pages that were ahead`() {
        val first = pageWindow(urls, 0, 2) // p0, p1, p2
        assertEquals("p1", nextPending(first, setOf("p0"), emptySet()))
        val moved = pageWindow(urls, 3, 2) // p3, p4, p5
        assertEquals("p3", nextPending(moved, setOf("p0"), emptySet()))
    }

    @Test
    fun `next skips ready and failed pages`() {
        val window = pageWindow(urls, 2, 4)
        assertEquals(
            "p5",
            nextPending(window, setOf("p2", "p3"), setOf("p4")),
        )
        assertEquals(null, nextPending(window, window.toSet(), emptySet()))
    }

    @Test
    fun `fully cached window reports no progress`() {
        val window = pageWindow(urls, 0, 3)
        assertEquals(null, windowProgress(window, window.toSet(), emptySet()))
    }

    @Test
    fun `window with failed pages alone reports no progress`() {
        val window = pageWindow(urls, 0, 1)
        assertEquals(null, windowProgress(window, emptySet(), window.toSet()))
    }

    @Test
    fun `running window reports done out of total`() {
        val window = pageWindow(urls, 0, 3) // p0..p3
        assertEquals(2 to 4, windowProgress(window, setOf("p0", "p1"), emptySet()))
        assertEquals(2 to 4, windowProgress(window, setOf("p0", "p1"), setOf("p2")))
        assertEquals(0 to 1, windowProgress(listOf("p9"), emptySet(), emptySet()))
    }
}
