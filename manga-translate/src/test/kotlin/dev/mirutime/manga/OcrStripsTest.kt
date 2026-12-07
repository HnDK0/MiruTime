package dev.mirutime.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrStripsTest {

    @Test fun keepsAspectRatio() {
        // 200x40 at 48 px tall -> 240 px wide, already on the 8 px stride.
        assertEquals(240, OcrStrips.widthFor(200, 40))
    }

    @Test fun clampsTooNarrow() {
        assertEquals(OcrStrips.MIN_WIDTH, OcrStrips.widthFor(20, 48))
    }

    @Test fun clampsTooWide() {
        assertEquals(OcrStrips.MAX_WIDTH, OcrStrips.widthFor(4000, 48))
    }

    @Test fun roundsUpToStride() {
        // 48 * 100 / 90 = 53.3 -> 53 -> next multiple of 8.
        assertEquals(56, OcrStrips.widthFor(100, 90))
    }

    @Test fun invalidSizeFallsBackToMinimum() {
        assertEquals(OcrStrips.MIN_WIDTH, OcrStrips.widthFor(0, 48))
        assertEquals(OcrStrips.MIN_WIDTH, OcrStrips.widthFor(100, 0))
    }

    @Test fun widthBucketingGroupsCloseWidthsAndSplitsOutliers() {
        val widths = listOf(480, 96, 128, 120, 64, 512, 104, 112, 88, 136, 72)
        val buckets = OcrBatcher.groupByWidth(widths, { it }, maxBatch = 4)
        // Small widths bucketed cleanly <= maxBatch; huge 480/512 separated from 64..136:
        assertTrue(buckets.all { it.size in 1..4 })
        assertTrue(buckets.none { b -> b.any { it <= 136 } && b.any { it >= 480 } })
        assertEquals(listOf(480, 512), buckets.last())
        assertEquals(widths.sorted(), buckets.flatten())
    }
}
