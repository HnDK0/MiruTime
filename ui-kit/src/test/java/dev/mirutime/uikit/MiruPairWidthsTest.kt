package dev.mirutime.uikit

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MiruPairWidthsTest {
    @Test
    fun `fitting badges keep their natural widths`() {
        assertEquals(40 to 50, miruPairWidths(40, 50, 120, 10))
        // Exact fit where the right badge is wider than half the slot: the old
        // equal-weight row capped each badge at 55.
        assertEquals(40 to 70, miruPairWidths(40, 70, 120, 10))
    }

    @Test
    fun `one pixel over the slot shrinks only the long badge`() {
        assertEquals(40 to 70, miruPairWidths(40, 71, 120, 10))
    }

    @Test
    fun `short and long badges and their mirror keep the short one intact`() {
        assertEquals(20 to 70, miruPairWidths(20, 100, 100, 10))
        assertEquals(70 to 20, miruPairWidths(100, 20, 100, 10))
    }

    @Test
    fun `odd slot keeps a badge exactly at half and splits the rest proportionally`() {
        // slot = 211 - 10 = 201, half = 100
        assertEquals(100 to 101, miruPairWidths(100, 200, 211, 10))
        assertEquals(67 to 134, miruPairWidths(101, 200, 211, 10))
    }

    @Test
    fun `two long badges split proportionally and the remainder goes right`() {
        val (left, right) = miruPairWidths(60, 61, 100, 0)
        assertEquals(49, left)
        assertEquals(51, right)
        assertEquals(100, left + right)

        val (evenLeft, evenRight) = miruPairWidths(60, 60, 100, 0)
        assertEquals(50, evenLeft)
        assertEquals(50, evenRight)
    }

    @Test
    fun `protected right keeps its natural width and the left badge yields`() {
        assertEquals(32 to 36, miruPairWidths(50, 36, 72, 4, protectRight = true))
        // Slot smaller than the right pill: right takes the whole slot, left collapses.
        assertEquals(0 to 40, miruPairWidths(50, 100, 44, 4, protectRight = true))
        // Natural fit is unaffected.
        assertEquals(20 to 30, miruPairWidths(20, 30, 100, 4, protectRight = true))
    }

    @Test
    fun `collapsed slot returns zero widths`() {
        assertEquals(0 to 0, miruPairWidths(10, 10, 10, 10))
        assertEquals(0 to 0, miruPairWidths(10, 10, 8, 10))
        assertEquals(0 to 0, miruPairWidths(10, 10, 0, 10))
        assertEquals(0 to 0, miruPairWidths(10, 10, 0, 0))
    }

    @Test
    fun `zero gap and zero-width badges are handled`() {
        assertEquals(30 to 40, miruPairWidths(30, 40, 100, 0))
        assertEquals(30 to 70, miruPairWidths(30, 100, 100, 0))
        assertEquals(0 to 40, miruPairWidths(0, 100, 50, 10))
        assertEquals(40 to 0, miruPairWidths(100, 0, 50, 10))
        assertEquals(0 to 0, miruPairWidths(0, 0, 100, 10))
        assertEquals(0 to 20, miruPairWidths(0, 20, 100, 10))
    }

    @Test
    fun `large widths do not overflow Int multiplication`() {
        assertEquals(100_000 to 100_000, miruPairWidths(100_000, 100_000, 1_000_010, 10))
        assertEquals(75_000 to 75_000, miruPairWidths(100_000, 100_000, 150_000, 0))
        assertEquals(750_000 to 1_250_000, miruPairWidths(1_500_000, 2_500_000, 2_000_000, 0))
    }

    @Test
    fun `grid keeps width invariants and mirrors the split`() {
        val widths = listOf(0, 1, 10, 45, 50, 100, 101, 200, 500)
        val availables = listOf(0, 1, 9, 10, 11, 50, 100, 111, 211, 1000)
        val gaps = listOf(0, 1, 10)
        for (l in widths) {
            for (r in widths) {
                for (available in availables) {
                    for (gap in gaps) {
                        val (wL, wR) = miruPairWidths(l, r, available, gap)
                        val slot = available - gap
                        if (slot <= 0) {
                            assertEquals(0 to 0, wL to wR)
                            continue
                        }
                        val label = "l=$l r=$r available=$available gap=$gap slot=$slot -> ($wL,$wR)"
                        assertTrue(label, wL >= 0 && wR >= 0)
                        assertTrue(label, wL <= l && wR <= r)
                        assertTrue(label, wL + wR <= slot)
                        assertEquals(label, minOf(l + r, slot), wL + wR)
                        if (l + r <= slot) {
                            assertEquals(label, l to r, wL to wR)
                        }

                        val (mL, mR) = miruPairWidths(r, l, available, gap)
                        val proportional = l + r > slot && l > slot / 2 && r > slot / 2
                        if (!proportional || (slot.toLong() * l) % (l + r) == 0L) {
                            assertEquals(label, wL to wR, mR to mL)
                        } else {
                            // The rounding remainder goes to the right badge, so
                            // mirroring can shift each side by at most one pixel.
                            assertTrue(label, abs(mL - wR) <= 1 && abs(mR - wL) <= 1)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `progress keeps full width when its digits need the space`() {
        assertEquals(0.75f, sourceProgressMinFraction("0", "829"))
        assertEquals(0.75f, sourceProgressMinFraction("—", "—"))
        assertEquals(1f, sourceProgressMinFraction("999", "1000"))
        assertEquals(1f, sourceProgressMinFraction("1000", "1024"))
        assertEquals(1f, sourceProgressMinFraction("100000", "100000"))
    }

    @Test
    fun `source and progress fit at their desired widths`() {
        assertEquals(40 to 56, sourceProgressWidths(40, 56, 42, 110, 6))
    }

    @Test
    fun `long source keeps the minimum progress width and takes the rest`() {
        assertEquals(62 to 42, sourceProgressWidths(200, 56, 42, 110, 6))
    }

    @Test
    fun `short source leaves the progress at full width`() {
        assertEquals(10 to 56, sourceProgressWidths(10, 56, 42, 110, 6))
    }

    @Test
    fun `source and progress collapse when the slot is empty`() {
        assertEquals(0 to 0, sourceProgressWidths(40, 56, 42, 6, 6))
        assertEquals(0 to 0, sourceProgressWidths(40, 56, 42, 5, 6))
        assertEquals(0 to 0, sourceProgressWidths(0, 56, 42, 0, 0))
    }

    @Test
    fun `progress minimum above the full width clamps to the full width`() {
        assertEquals(40 to 30, sourceProgressWidths(40, 30, 50, 100, 6))
        assertEquals(64 to 30, sourceProgressWidths(200, 30, 50, 100, 6))
    }

    @Test
    fun `fixed progress minimum keeps the full progress width`() {
        assertEquals(40 to 56, sourceProgressWidths(40, 56, 56, 110, 6))
        assertEquals(48 to 56, sourceProgressWidths(200, 56, 56, 110, 6))
    }

    @Test
    fun `zero full progress leaves the source all of the slot`() {
        assertEquals(40 to 0, sourceProgressWidths(40, 0, 42, 100, 6))
        assertEquals(94 to 0, sourceProgressWidths(200, 0, 42, 100, 6))
    }

    @Test
    fun `zero desired source gives the progress all of the slot`() {
        assertEquals(0 to 56, sourceProgressWidths(0, 56, 42, 110, 6))
    }

    @Test
    fun `slot at the progress minimum gives it the slot without a source`() {
        assertEquals(0 to 42, sourceProgressWidths(10, 56, 42, 48, 6))
        assertEquals(1 to 42, sourceProgressWidths(10, 56, 42, 49, 6))
        assertEquals(0 to 43, sourceProgressWidths(0, 56, 42, 49, 6))
    }

    @Test
    fun `source progress invariants hold across widths`() {
        val sources = listOf(0, 1, 10, 40, 62, 100, 200)
        val fulls = listOf(0, 10, 30, 56)
        val mins = listOf(0, 15, 30, 50)
        val availables = listOf(0, 10, 48, 49, 60, 100, 110, 200)
        val gaps = listOf(0, 6)
        for (sourceDesired in sources) {
            for (progressFull in fulls) {
                for (progressMin in mins) {
                    for (available in availables) {
                        for (gap in gaps) {
                            val (source, progress) = sourceProgressWidths(
                                sourceDesired = sourceDesired,
                                progressFull = progressFull,
                                progressMin = progressMin,
                                available = available,
                                gap = gap,
                            )
                            val slot = available - gap
                            val maxP = progressFull.coerceAtLeast(0)
                            val minP = progressMin.coerceIn(0, maxP)
                            val label = "desired=$sourceDesired full=$progressFull min=$progressMin " +
                                "available=$available gap=$gap slot=$slot -> ($source,$progress)"
                            if (slot <= 0) {
                                assertEquals(label, 0 to 0, source to progress)
                                continue
                            }
                            if (slot <= minP) {
                                assertEquals(label, 0, source)
                                assertEquals(label, slot.coerceAtMost(maxP), progress)
                                continue
                            }
                            assertTrue(label, source in 0..sourceDesired)
                            assertTrue(label, source <= slot - minP)
                            assertTrue(label, progress in minP..maxP)
                            assertTrue(label, source + progress <= slot)
                            if (sourceDesired + progressFull <= slot) {
                                assertEquals(
                                    label,
                                    sourceDesired to progressFull,
                                    source to progress,
                                )
                            }
                            if (sourceDesired > slot - minP) {
                                assertEquals(label, (slot - minP) to minP, source to progress)
                            }
                            if (sourceDesired < slot - maxP) {
                                assertEquals(label, sourceDesired to maxP, source to progress)
                            }
                        }
                    }
                }
            }
        }
    }
}
