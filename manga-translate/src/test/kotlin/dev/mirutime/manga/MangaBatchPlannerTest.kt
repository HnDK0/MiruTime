package dev.mirutime.manga

import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Test

class MangaBatchPlannerTest {

    @Test
    fun `planPixelBatches groups up to maxPages within pixel budget and isolates oversized pages`() {
        val threeSmall = listOf(1_300_000L, 1_300_000L, 1_300_000L, 1_300_000L)
        assertEquals(listOf(listOf(0, 1, 2), listOf(3)), MangaPageTranslator.planPixelBatches(threeSmall, maxPages = 3))

        // Low-memory device caps to 2 pages per batch:
        assertEquals(listOf(listOf(0, 1), listOf(2, 3)), MangaPageTranslator.planPixelBatches(threeSmall, maxPages = 2))

        // Tall 10M px webtoon strip exceeds 8M budget on its own -> isolated safely:
        val mixed = listOf(2_000_000L, 10_000_000L, 2_000_000L, 2_000_000L)
        assertEquals(
            listOf(listOf(0), listOf(1), listOf(2, 3)),
            MangaPageTranslator.planPixelBatches(mixed, maxPages = 3),
        )
    }

    @Test
    fun `pack and unpack batch translations preserve page and bubble IDs without collisions`() {
        val b0 = MangaBubble("b0", RectF(), RectF(), onArt = false, sourceText = "おはよう", maxChars = 20)
        val b1 = MangaBubble("b1", RectF(), RectF(), onArt = false, sourceText = "待って", maxChars = 20)
        val p1b0 = MangaBubble("b0", RectF(), RectF(), onArt = true, sourceText = "はい", maxChars = 10)

        val packed = MangaPageTranslator.packBatchUnits(listOf(listOf(b0, b1), listOf(p1b0)))
        assertEquals(listOf("p0:b0", "p0:b1", "p1:b0"), packed.map { it.id })

        val unpacked = MangaPageTranslator.unpackBatchTranslations(
            pageCount = 2,
            raw = mapOf(
                "p0:b0" to "Доброе утро",
                "p0:b1" to "Подожди",
                "p1:b0" to "Да",
                "badkey" to "ignore",
                "p99:b0" to "out-of-range",
            ),
        )
        assertEquals(mapOf("b0" to "Доброе утро", "b1" to "Подожди"), unpacked[0])
        assertEquals(mapOf("b0" to "Да"), unpacked[1])
    }
}
