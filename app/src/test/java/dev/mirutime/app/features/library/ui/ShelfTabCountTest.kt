package dev.mirutime.app.features.library.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// The tab number is the only place the library shows how many books a shelf
// holds, so "no hits" and "not loaded yet" must not look the same.
class ShelfTabCountTest {
    @Test
    fun `zero stays a number once the counts are loaded`() {
        val expected: Int? = 0
        assertEquals(expected, shelfTabCount(mapOf("reading" to 3), "completed", countsLoaded = true))
    }

    @Test
    fun `a loaded count is shown as is`() {
        val expected: Int? = 3
        assertEquals(expected, shelfTabCount(mapOf("reading" to 3), "reading", countsLoaded = true))
    }

    @Test
    fun `an unfinished load draws no number`() {
        assertNull(shelfTabCount(emptyMap(), "reading", countsLoaded = false))
    }

    @Test
    fun `a value already in the map survives a missing loaded flag`() {
        val expected: Int? = 5
        assertEquals(expected, shelfTabCount(mapOf("reading" to 5), "reading", countsLoaded = false))
    }
}
