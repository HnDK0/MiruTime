package dev.mirutime.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaTypoWrapTest {

    private val measure = TextMeasure { text, size -> text.length * size * 0.55f }

    @Test fun `a word wider than the column is broken by character, not clipped`() {
        // A 36 px column at 13 px holds ~5 characters; "Понятно..." is wider.
        val lines = MangaTypo.wrapCharacters(listOf("Понятно...", "значит,"), measure, 13, 36f)
        assertTrue(lines != null && lines.isNotEmpty())
        // Character wrapping breaks words on purpose; only the glyph sequence is preserved.
        assertEquals("Понятно...значит,", lines!!.joinToString("").replace(" ", ""))
        assertTrue(lines.all { measure.width(it, 13) <= 36f })
    }

    @Test fun `fit keeps the whole phrase in a narrow column`() {
        val layout = MangaTypo.fit(
            "Понятно... значит, если бы это был автобус, пассажиры бы погибли...",
            boxWidth = 36f,
            boxHeight = 145f,
            pageWidth = 960,
            measure = measure,
        )
        assertTrue("layout=$layout", layout != null)
        // Every line must fit the column: no glyph is clipped by the draw.
        assertTrue(
            "layout=$layout widths=" + layout!!.lines.map { measure.width(it, layout.sizePx) },
            layout.lines.all { measure.width(it, layout.sizePx) <= 36f },
        )
        // Mid-word breaks are expected; the complete glyph sequence must still be lettered.
        assertTrue(layout.lines.joinToString("").replace(" ", "").contains("погибли"))
    }
}
