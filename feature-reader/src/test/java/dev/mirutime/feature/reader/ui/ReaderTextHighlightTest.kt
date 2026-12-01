package dev.mirutime.feature.reader.ui

import dev.mirutime.app.features.reader.document.BlockId
import dev.mirutime.app.features.reader.document.BlockKind
import dev.mirutime.app.features.reader.document.ReaderBlock
import dev.mirutime.app.features.reader.document.ReaderDisplay
import dev.mirutime.app.features.reader.document.SentenceSplitter
import dev.mirutime.feature.tts.api.TtsHighlight
import dev.mirutime.feature.tts.ui.highlightedRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTextHighlightTest {

    private val block = ReaderBlock(
        id = BlockId("chapter", 0),
        kind = BlockKind.Paragraph,
        original = "abcdefghijklmnopqrst",
    )

    private fun highlight(
        start: Int,
        end: Int,
        translated: Boolean = false,
        rangeEnabled: Boolean = true,
        blockId: BlockId = block.id,
    ) = TtsHighlight(
        blockId = blockId,
        start = start,
        end = end,
        colorArgb = 0xFFFF0000,
        translated = translated,
        rangeEnabled = rangeEnabled,
    )

    @Test
    fun mapsBlockRangeOntoOneSentence() {
        val range = ttsHighlightRange("fghij".length, block.id, highlight(6, 9), isTranslated = false, baseOffset = 5)

        assertEquals(1 until 4, range)
    }

    @Test
    fun clipsRangeAtSentenceEdges() {
        val range = ttsHighlightRange("fghij".length, block.id, highlight(3, 20), isTranslated = false, baseOffset = 5)

        assertEquals(0 until 5, range)
    }

    @Test
    fun ignoresRangeThatBelongsToAnotherSentence() {
        val range = ttsHighlightRange("fghij".length, block.id, highlight(10, 15), isTranslated = false, baseOffset = 0)

        assertNull(range)
    }

    @Test
    fun ignoresTranslatedOrDisabledRange() {
        assertNull(ttsHighlightRange("fghij".length, block.id, highlight(6, 9, translated = true), isTranslated = false, baseOffset = 5))
        assertNull(ttsHighlightRange("fghij".length, block.id, highlight(6, 9, rangeEnabled = false), isTranslated = false, baseOffset = 5))
    }

    @Test
    fun ignoresRangeForAnotherBlock() {
        val range = ttsHighlightRange(
            "fghij".length,
            block.id,
            highlight(6, 9, blockId = BlockId("another", 0)),
            isTranslated = false,
            baseOffset = 5,
        )

        assertNull(range)
    }

    @Test
    fun overlapsParagraphSpansBoundaries() {
        val paragraph = 6 until 11

        assertTrue(overlapsParagraph(paragraph, 6, 11))
        assertTrue(overlapsParagraph(paragraph, 0, 8))
        assertTrue(overlapsParagraph(paragraph, 9, 40))
        assertTrue(overlapsParagraph(paragraph, 0, 40))
        assertFalse(overlapsParagraph(paragraph, 0, 6))
        assertFalse(overlapsParagraph(paragraph, 11, 20))
        assertFalse(overlapsParagraph(null, 6, 11))
    }

    @Test
    fun mapsRelativeRangeOntoDisplayedText() {
        val text = highlightedRange("Spoken words here", 7, 12, 0xFFFF0000)

        val style = text.spanStyles.single()
        assertEquals(7, style.start)
        assertEquals(12, style.end)
    }

    @Test
    fun clipsRelativeRangeToText() {
        val text = highlightedRange("abc", -5, 99, 0xFFFF0000)

        val style = text.spanStyles.single()
        assertEquals(0, style.start)
        assertEquals(3, style.end)
    }

    @Test
    fun emptyRelativeRangeAddsNoHighlight() {
        assertTrue(highlightedRange("abc", 2, 2, 0xFFFF0000).spanStyles.isEmpty())
        assertTrue(highlightedRange("abc", 10, 20, 0xFFFF0000).spanStyles.isEmpty())
    }

    @Test
    fun cursorParagraphRangeCoversOnlyTheSpokenParagraph() {
        val multi = ReaderBlock(
            id = BlockId("multi", 0),
            kind = BlockKind.Paragraph,
            original = "First paragraph.\n\nSecond paragraph here.\n\nThird paragraph.",
        )
        val cursor = multi.original.indexOf("Second")
        val range = cursorParagraphRange(
            highlight(cursor, cursor + 3, blockId = multi.id),
            multi.id,
            multi.original,
            isTranslated = false,
        )

        assertEquals(
            "Second paragraph here.",
            range?.let { multi.original.substring(it.first, it.last + 1) },
        )
        assertNull(
            cursorParagraphRange(
                highlight(cursor, cursor + 3, translated = true, blockId = multi.id),
                multi.id,
                multi.original,
                isTranslated = false,
            ),
        )
        assertNull(
            cursorParagraphRange(
                highlight(cursor, cursor + 3, blockId = BlockId("other", 0)),
                multi.id,
                multi.original,
                isTranslated = false,
            ),
        )
    }

    @Test
    fun cursorParagraphRangeIsWholeBlockWithoutBlankLines() {
        val range = cursorParagraphRange(highlight(3, 5), block.id, block.original, isTranslated = false)

        assertEquals(0 until block.original.length, range)
    }

    @Test
    fun activeGroupRangeTintsOnlyTheSpokenSplitGroup() {
        val text = "One. Two. Three."
        val groups = ReaderDisplay.groupsForText(text, SentenceSplitter.spans(text), splitEnabled = true)
        val second = text.indexOf("Two")

        assertEquals(3, groups.size)
        assertEquals(
            "Two.",
            activeGroupRange(groups, highlight(second, second + 3), block.id, isTranslated = false)
                ?.let { text.substring(it.first, it.last + 1) },
        )
        assertEquals(
            "One.",
            activeGroupRange(groups, highlight(0, 3), block.id, isTranslated = false)
                ?.let { text.substring(it.first, it.last + 1) },
        )
    }

    @Test
    fun activeGroupRangeIgnoresOtherCopyBlockOrMissingHighlight() {
        val text = "One. Two. Three."
        val groups = ReaderDisplay.groupsForText(text, SentenceSplitter.spans(text), splitEnabled = true)
        val cursor = text.indexOf("Two")

        assertNull(activeGroupRange(groups, highlight(cursor, cursor + 3, translated = true), block.id, isTranslated = false))
        assertNull(
            activeGroupRange(
                groups,
                highlight(cursor, cursor + 3, blockId = BlockId("other", 0)),
                block.id,
                isTranslated = false,
            ),
        )
        assertNull(activeGroupRange(groups, null, block.id, isTranslated = false))
    }
}
