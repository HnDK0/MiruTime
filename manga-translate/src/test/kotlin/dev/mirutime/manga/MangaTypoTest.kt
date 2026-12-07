package dev.mirutime.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `a phrase that fits keeps at least the readability floor`() {
        val layout = MangaTypo.fit(
            "Да, я понял.",
            boxWidth = 200f,
            boxHeight = 120f,
            pageWidth = 1000,
            measure = measure,
        )
        assertNotNull(layout)
        assertTrue("size=${layout!!.sizePx}", layout.sizePx >= MangaTypo.floorSize(1000))
    }

    @Test
    fun `a long phrase in a small box shrinks to keep every word`() {
        val layout = MangaTypo.fit(
            "Ты серьёзно думаешь, что сможешь меня остановить?",
            boxWidth = 60f,
            boxHeight = 60f,
            pageWidth = 1000,
            measure = measure,
        )
        assertNotNull(layout)
        // Losing lines at the page edge is worse than a smaller size: the whole text stays and
        // the block still respects the breathing room the draw allows.
        assertTrue(layout!!.lines.joinToString("").replace(" ", "").contains("остановить"))
        val height = layout.lines.size * layout.sizePx * MangaTypo.LINE_SPACING
        assertTrue("height=$height size=${layout.sizePx}", height <= 60f * MangaTypo.OVERFLOW_HEIGHT + 1f)
    }

    @Test
    fun `an oversized rect that misses the text centre is not used`() {
        val fallback = MangaPipeline.Edges(200f, 100f, 293f, 340f)
        val leaked = MangaPipeline.Edges(280f, 330f, 500f, 600f)
        assertEquals(fallback, MangaPipeline.chooseLetteringBox(listOf(leaked), fallback))
    }

    @Test
    fun `short text does not balloon past the page cap`() {
        val layout = MangaTypo.fit("Да", boxWidth = 4000f, boxHeight = 4000f, pageWidth = 1000, measure = measure)
        assertNotNull(layout)
        assertEquals((1000 * MangaTypo.MAX_SIZE_RATIO).toInt(), layout!!.sizePx)
    }

    @Test
    fun `overflowing phrase is lettered in full, never truncated`() {
        val layout = MangaTypo.fit(
            "Я не собираюсь сдаваться и не собираюсь уходить",
            boxWidth = 60f,
            boxHeight = 40f,
            pageWidth = 1000,
            measure = measure,
        )
        assertNotNull(layout)
        val text = layout!!.lines.joinToString("").replace(" ", "")
        assertTrue("lines=${layout.lines}", text.contains("уходить"))
        assertFalse("lines=${layout.lines}", layout.lines.any { it.endsWith("…") })
    }

    @Test
    fun `capacity shrinks with the box`() {
        val big = MangaTypo.capacityChars(boxWidth = 300f, boxHeight = 300f, pageWidth = 1000)
        val small = MangaTypo.capacityChars(boxWidth = 30f, boxHeight = 30f, pageWidth = 1000)
        assertTrue("small=$small big=$big", small < big)
        assertEquals(0, MangaTypo.capacityChars(boxWidth = 0f, boxHeight = 10f, pageWidth = 1000))
    }

    @Test
    fun `a big bubble gets lettering above the old page cap`() {
        val layout = MangaTypo.fit(
            "Привет!",
            boxWidth = 320f,
            boxHeight = 260f,
            pageWidth = 960,
            measure = measure,
        )
        assertNotNull(layout)
        // The old cap was 0.026 * 960 = 24; the raised cap is 0.05 * 960 = 48.
        assertTrue("size=${layout!!.sizePx}", layout.sizePx > 24)
        assertEquals(48, layout.sizePx)
    }

    @Test
    fun `a long phrase in a wide box wraps several words per line`() {
        val layout = MangaTypo.fit(
            "По этой причине я не могу тебе сейчас ответить",
            boxWidth = 300f,
            boxHeight = 260f,
            pageWidth = 960,
            measure = measure,
        )
        assertNotNull(layout)
        val lines = layout!!.lines
        assertTrue("lines=$lines", lines.size >= 3)
        assertTrue("lines=$lines", lines.any { line -> line.contains(' ') })
    }

    @Test
    fun `lettering prefers the largest inscribed bubble rect around the text`() {
        val fallback = MangaPipeline.Edges(200f, 100f, 253f, 315f)
        val candidates = listOf(
            MangaPipeline.Edges(150f, 120f, 300f, 300f), // w150 h180 = 27000
            MangaPipeline.Edges(180f, 140f, 320f, 280f), // w140 h140 = 19600
        )
        val chosen = MangaPipeline.chooseLetteringBox(candidates, fallback)
        assertEquals(150f, chosen.left)
        assertEquals(300f, chosen.right)
    }

    @Test
    fun `a bubble too small for any word still letters something, not a hole`() {
        val layout = MangaTypo.fit(
            "собираюсь",
            boxWidth = 12f,
            boxHeight = 12f,
            pageWidth = 1000,
            measure = measure,
        )
        assertNotNull(layout)
        assertTrue("lines=${layout!!.lines}", layout.lines.isNotEmpty())
    }

    @Test
    fun `overlapping lettering boxes are split so they never collide`() {
        val a = MangaPipeline.Edges(100f, 100f, 300f, 300f)
        val b = MangaPipeline.Edges(200f, 150f, 400f, 350f)
        val out = MangaPipeline.disjointBoxes(listOf(a, b))
        val ox = minOf(out[0].right, out[1].right) - maxOf(out[0].left, out[1].left)
        val oy = minOf(out[0].bottom, out[1].bottom) - maxOf(out[0].top, out[1].top)
        assertTrue("ox=$ox oy=$oy", ox <= 1f || oy <= 1f)
    }

    @Test
    fun `separated lettering boxes are left untouched`() {
        val a = MangaPipeline.Edges(10f, 10f, 100f, 100f)
        val b = MangaPipeline.Edges(200f, 200f, 300f, 300f)
        assertEquals(listOf(a, b), MangaPipeline.disjointBoxes(listOf(a, b)))
    }

    @Test
    fun `lettering ignores an inscribed rect that does not hold the text centre`() {
        val fallback = MangaPipeline.Edges(200f, 100f, 253f, 315f)
        // A bigger rect leaked into a neighbour, far from the fallback centre (226.5, 207.5).
        val leaked = MangaPipeline.Edges(400f, 100f, 900f, 900f)
        val inside = MangaPipeline.Edges(160f, 120f, 300f, 300f)
        val chosen = MangaPipeline.chooseLetteringBox(listOf(leaked, inside), fallback)
        assertEquals(160f, chosen.left)
    }

    @Test
    fun `a narrow inscribed rect never replaces a wider fallback`() {
        val fallback = MangaPipeline.Edges(200f, 100f, 293f, 340f) // 93x240, the erased block
        val narrow = MangaPipeline.Edges(222f, 183f, 258f, 328f) // 36x145, the old source column
        val chosen = MangaPipeline.chooseLetteringBox(listOf(narrow), fallback)
        assertEquals(fallback, chosen)
    }

    @Test
    fun `lettering falls back to the expanded box when nothing is inscribed`() {
        val fallback = MangaPipeline.Edges(200f, 100f, 253f, 315f)
        assertEquals(fallback, MangaPipeline.chooseLetteringBox(emptyList(), fallback))
    }

    @Test
    fun `on-art text gets a larger box than its source box`() {
        val source = MangaPipeline.Edges(100f, 100f, 200f, 140f)
        val grown = MangaPipeline.onArtBox(source, 0f, 0f, 960f, 1365f)
        assertEquals(160f, grown.width, 0.01f)
        assertEquals(64f, grown.height, 0.01f)
        assertEquals(150f, grown.centerX, 0.01f)
    }

    @Test
    fun `on-art growth is clamped to the page`() {
        val source = MangaPipeline.Edges(900f, 1300f, 950f, 1360f)
        val grown = MangaPipeline.onArtBox(source, 0f, 0f, 960f, 1365f)
        assertTrue("right=${grown.right}", grown.right <= 960f)
        assertTrue("bottom=${grown.bottom}", grown.bottom <= 1365f)
    }

    @Test
    fun `narrow box prefers soft-floor whole-word wrap over mid-word character split`() {
        val shush = MangaTypo.fit(
            "Ты шутишь...",
            boxWidth = 64f,
            boxHeight = 140f,
            pageWidth = 960,
            measure = measure,
        )
        assertNotNull(shush)
        assertTrue("size=${shush!!.sizePx}", shush.sizePx in 9..12)
        assertEquals(listOf("Ты", "шутишь..."), shush.lines)

        val cantMove = MangaTypo.fit(
            "Я не могу двигаться",
            boxWidth = 64f,
            boxHeight = 140f,
            pageWidth = 960,
            measure = measure,
        )
        assertNotNull(cantMove)
        assertTrue("size=${cantMove!!.sizePx}", cantMove.sizePx in 9..12)
        assertEquals(listOf("Я не могу", "двигаться"), cantMove.lines)
    }

    @Test
    fun `anchor-aware disjointBoxes keeps neighbour erased interior when leaked rect overlaps`() {
        // Real 5577bfdd b7/b6 geometry: b7 leaked right edge to 370 around erase anchor [125..244],
        // while neighbour b6 erase box occupies [277..399] without any leak.
        val b7Leaked = MangaPipeline.Edges(105f, 666f, 370f, 803f)
        val b6Own = MangaPipeline.Edges(277f, 537f, 399f, 782f)
        val anchors = listOf(
            MangaPipeline.Edges(125f, 626f, 244f, 842f),
            MangaPipeline.Edges(277f, 537f, 399f, 782f),
        )
        val out = MangaPipeline.disjointBoxes(listOf(b7Leaked, b6Own), anchors)
        assertTrue("b7=${out[0]} b6=${out[1]}", out[0].right <= out[1].left + 0.5f)
        assertEquals(277f, out[1].left, 0.01f)
        assertEquals(399f, out[1].right, 0.01f)
    }
}
