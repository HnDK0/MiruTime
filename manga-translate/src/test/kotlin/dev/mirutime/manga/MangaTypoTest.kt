package dev.mirutime.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Layout maths only: measurement is injected, so this runs on the JVM. */
class MangaTypoTest {

    private val measure = TextMeasure { text, size -> text.length * size * 0.55f }

    @Test
    fun `punctuation never becomes its own token`() {
        assertEquals(listOf("привет,", "мир."), MangaTypo.tokens("привет , мир ."))
        assertEquals(listOf("что?"), MangaTypo.tokens("что ?"))
    }

    @Test
    fun `a word wider than the box is rejected, not cut`() {
        assertNull(MangaTypo.wrap(listOf("собираюсь"), measure, 20, width = 50f))
        assertNotNull(MangaTypo.wrap(listOf("собираюсь"), measure, 20, width = 200f))
    }

    @Test
    fun `wrap breaks between words`() {
        assertEquals(listOf("я не", "сдаюсь"), MangaTypo.wrap(listOf("я", "не", "сдаюсь"), measure, 20, width = 120f))
    }

    @Test
    fun `fitted size never drops below the readability floor`() {
        val layout = MangaTypo.fit(
            "Ты серьёзно думаешь, что сможешь меня остановить?",
            boxWidth = 60f,
            boxHeight = 60f,
            pageWidth = 1000,
            measure = measure,
        )
        assertNotNull(layout)
        assertTrue("size=${layout!!.sizePx}", layout.sizePx >= MangaTypo.floorSize(1000))
    }

    @Test
    fun `short text does not balloon past the page cap`() {
        val layout = MangaTypo.fit("Да", boxWidth = 4000f, boxHeight = 4000f, pageWidth = 1000, measure = measure)
        assertNotNull(layout)
        assertEquals((1000 * MangaTypo.MAX_SIZE_RATIO).toInt(), layout!!.sizePx)
    }

    @Test
    fun `overflowing phrase is shortened on a word boundary`() {
        val layout = MangaTypo.fit(
            "Я не собираюсь сдаваться и не собираюсь уходить",
            boxWidth = 60f,
            boxHeight = 40f,
            pageWidth = 1000,
            measure = measure,
        )
        assertNotNull(layout)
        assertTrue("lines=${layout!!.lines}", layout.lines.last().endsWith("…"))
    }

    @Test
    fun `capacity shrinks with the box`() {
        val big = MangaTypo.capacityChars(boxWidth = 300f, boxHeight = 300f, pageWidth = 1000)
        val small = MangaTypo.capacityChars(boxWidth = 30f, boxHeight = 30f, pageWidth = 1000)
        assertTrue("small=$small big=$big", small < big)
        assertEquals(0, MangaTypo.capacityChars(boxWidth = 0f, boxHeight = 10f, pageWidth = 1000))
    }
}
