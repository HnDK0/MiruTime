package dev.mirutime.feature.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaReaderLimitsTest {
    @Test
    fun `a stored zero or an oversized value is clamped`() {
        assertEquals(MangaReaderLimits.AheadMin, MangaReaderLimits.ahead(0, lowRam = false))
        assertEquals(MangaReaderLimits.AheadMax, MangaReaderLimits.ahead(99, lowRam = false))
        assertEquals(7, MangaReaderLimits.ahead(7, lowRam = false))
    }

    @Test
    fun `a 4 GB device never looks further than five pages ahead`() {
        assertEquals(MangaReaderLimits.LowRamAheadMax, MangaReaderLimits.ahead(9, lowRam = true))
        assertEquals(9, MangaReaderLimits.ahead(9, lowRam = false))
        assertEquals(MangaReaderLimits.AheadMax, MangaReaderLimits.ahead(99, lowRam = false))
    }

    @Test
    fun `the low tier is physical RAM, not the free amount`() {
        assertTrue(MangaReaderLimits.isLowRam(2_000_000_000L))
        assertTrue(MangaReaderLimits.isLowRam(MangaReaderLimits.LowRamBytes - 1))
        assertFalse(MangaReaderLimits.isLowRam(MangaReaderLimits.LowRamBytes))
    }
}
