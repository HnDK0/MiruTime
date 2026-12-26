package dev.mirutime.app.features.downloads.data

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadDelayTest {
    @Test
    fun `zero and negative bases have no delay`() {
        val random = Random(42)
        assertEquals(0L, jitteredDelayMs(0L, random))
        assertEquals(0L, jitteredDelayMs(-2_000L, random))
    }

    @Test
    fun `jitter stays between base and base plus a quarter`() {
        val random = Random(1234)
        val base = 2_000L
        repeat(200) {
            val delay = jitteredDelayMs(base, random)
            assertTrue(delay in base..(base + base / 4))
        }
    }

    @Test
    fun `small bases stay within bounds and do not throw`() {
        val random = Random(7)
        for (base in 1L..10L) {
            repeat(50) {
                val delay = jitteredDelayMs(base, random)
                assertTrue(delay in base..(base + base / 4))
            }
        }
    }

    @Test
    fun `jitter values vary across draws`() {
        val random = Random(99)
        val base = 10_000L
        val samples = (1..50).map { jitteredDelayMs(base, random) }.toSet()
        assertTrue(samples.size > 1)
        assertTrue(samples.all { it in base..(base + base / 4) })
    }
}
