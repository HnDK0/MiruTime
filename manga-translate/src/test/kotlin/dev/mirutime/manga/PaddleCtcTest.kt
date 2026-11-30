package dev.mirutime.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaddleCtcTest {

    private val dict = listOf("", "a", "b", "c")

    /** Frames of 4 classes: index of the wanted class gets the high score. */
    private fun frames(vararg best: Int): FloatArray {
        val classes = 4
        val out = FloatArray(best.size * classes) { -10f }
        best.forEachIndexed { frame, index -> out[frame * classes + index] = 10f }
        return out
    }

    @Test
    fun `repeated frames collapse into one character`() {
        val text = PaddleCtc.decode(frames(1, 1, 1), frames = 3, classes = 4, dictionary = dict)
        assertEquals(listOf("a"), text.map { it.value })
    }

    @Test
    fun `blank separates repeated characters`() {
        val text = PaddleCtc.decode(frames(1, 0, 1), frames = 3, classes = 4, dictionary = dict)
        assertEquals(listOf("a", "a"), text.map { it.value })
    }

    @Test
    fun `different characters produce different text`() {
        val text = PaddleCtc.decode(frames(1, 2, 3), frames = 3, classes = 4, dictionary = dict)
        assertEquals(listOf("a", "b", "c"), text.map { it.value })
    }

    @Test
    fun `confidence is a probability`() {
        val text = PaddleCtc.decode(frames(1), frames = 1, classes = 4, dictionary = dict)
        assertTrue("conf=${text.single().confidence}", text.single().confidence in 0f..1f)
    }

    @Test
    fun `dictionary keeps a blank at index zero and gains a space class`() {
        val parsed = PaddleCtc.parseDictionary("a\r\nb\n\nc\n")
        assertEquals(listOf("", "a", "b", "c", " "), parsed)
    }

    @Test
    fun `empty input yields nothing`() {
        assertEquals(emptyList<PaddleCtc.Char>(), PaddleCtc.decode(FloatArray(0), 0, 4, dict))
    }
}
