package dev.mirutime.feature.reader.ui

import dev.mirutime.app.features.reader.document.BlockId
import dev.mirutime.app.features.reader.document.BlockKind
import dev.mirutime.app.features.reader.document.ReaderBlock
import dev.mirutime.feature.reader.paged.PageLine
import dev.mirutime.feature.reader.paged.ReaderPage
import dev.mirutime.feature.tts.api.TtsHighlight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// With sentence split on, every sentence group is painted as its own paragraph
// in paged mode, so the paragraph tint may cover only the group being spoken
// (FR-027) - never the three groups of the source paragraph.
class ReaderPagedParagraphScopeTest {

    private val chapterUrl = "local://book#chapter=1"
    private val blockId = BlockId(chapterUrl, 0)
    private val text = "One. Two. Three."
    private val block = ReaderBlock(id = blockId, kind = BlockKind.Paragraph, original = text)

    private fun page() = ReaderPage(
        listOf(
            PageLine(blockId, BlockKind.Paragraph, start = 0, end = 4, heightPx = 10f, spacingBeforePx = 0f),
            PageLine(blockId, BlockKind.Paragraph, start = 5, end = 9, heightPx = 10f, spacingBeforePx = 16f),
            PageLine(blockId, BlockKind.Paragraph, start = 10, end = 16, heightPx = 10f, spacingBeforePx = 16f),
        ),
    )

    private fun highlight(start: Int, translated: Boolean = false) = TtsHighlight(
        blockId = blockId,
        start = start,
        end = start + 1,
        colorArgb = 0L,
        translated = translated,
    )

    private fun range(cursor: Int, split: Boolean = true, translated: Boolean = false) =
        pagedActiveParagraph(
            page = page(),
            blocks = mapOf(blockId to block),
            translations = emptyMap(),
            highlight = highlight(cursor, translated),
            splitSentences = split,
        )

    @Test
    fun `split page tints only the spoken sentence group`() {
        assertEquals(0 until 4, range(cursor = 0))
        assertEquals(5 until 9, range(cursor = 5))
        assertEquals(10 until 16, range(cursor = 12))
    }

    @Test
    fun `without split the whole paragraph is tinted`() {
        assertEquals(0 until 16, range(cursor = 5, split = false))
    }

    @Test
    fun `translated cursor without a translation tints nothing`() {
        assertNull(range(cursor = 5, translated = true))
    }

    @Test
    fun `a block missing from the page document tints nothing`() {
        assertNull(
            pagedActiveParagraph(
                page = page(),
                blocks = mapOf(BlockId(chapterUrl, 7) to block),
                translations = emptyMap(),
                highlight = highlight(5),
                splitSentences = true,
            ),
        )
        assertNull(
            pagedActiveParagraph(page(), mapOf(blockId to block), emptyMap(), null, splitSentences = true),
        )
    }

    @Test
    fun `a spoken block that is not on this page tints nothing`() {
        val other = BlockId(chapterUrl, 3)

        assertNull(
            pagedActiveParagraph(
                page = page(),
                blocks = mapOf(other to ReaderBlock(id = other, kind = BlockKind.Paragraph, original = text)),
                translations = emptyMap(),
                highlight = TtsHighlight(other, start = 0, end = 1, colorArgb = 0L),
                splitSentences = true,
            ),
        )
    }
}
