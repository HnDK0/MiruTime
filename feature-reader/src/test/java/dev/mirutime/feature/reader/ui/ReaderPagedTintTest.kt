package dev.mirutime.feature.reader.ui

import dev.mirutime.app.features.reader.document.BlockId
import dev.mirutime.app.features.reader.document.BlockKind
import dev.mirutime.feature.reader.paged.PageAlt
import dev.mirutime.feature.reader.paged.PageLine
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderPagedTintTest {

    private val blockId = BlockId("chapter", 0)

    private fun line(start: Int, end: Int, alt: PageAlt?) = PageLine(
        blockId = blockId,
        kind = BlockKind.Paragraph,
        start = start,
        end = end,
        heightPx = 10f,
        spacingBeforePx = 0f,
        alt = alt,
    )

    @Test
    fun `speaking the original ignores the translated offsets`() {
        val paired = line(0, 20, PageAlt(start = 100, end = 140, heightPx = 10f))

        assertEquals(0 until 20, pagedTintRange(paired, translated = false))
    }

    @Test
    fun `speaking the translation uses its own offsets`() {
        val paired = line(0, 20, PageAlt(start = 100, end = 140, heightPx = 10f))

        assertEquals(100 until 140, pagedTintRange(paired, translated = true))
    }

    @Test
    fun `an unpaired line keeps its original offsets`() {
        assertEquals(5 until 9, pagedTintRange(line(5, 9, alt = null), translated = true))
    }
}
