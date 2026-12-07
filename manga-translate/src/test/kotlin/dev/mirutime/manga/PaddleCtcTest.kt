package dev.mirutime.manga

import java.nio.FloatBuffer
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
        assertEquals(emptyList<PaddleCtc.Char>(), PaddleCtc.decode(FloatBuffer.allocate(0), 0, 4, dict))
    }

    @Test
    fun `float buffer decode matches float array for raw logits and probabilities`() {
        val raw = frames(1, 0, 2, 2, 3)
        val arrayRaw = PaddleCtc.decode(raw, frames = 5, classes = 4, dictionary = dict)
        val bufferRaw = PaddleCtc.decode(FloatBuffer.wrap(raw), frames = 5, classes = 4, dictionary = dict)
        assertEquals(arrayRaw, bufferRaw)

        val probs = floatArrayOf(
            0.05f, 0.85f, 0.05f, 0.05f,
            0.90f, 0.03f, 0.04f, 0.03f,
            0.02f, 0.03f, 0.91f, 0.04f,
        )
        val arrayProb = PaddleCtc.decode(probs, frames = 3, classes = 4, dictionary = dict)
        val bufferProb = PaddleCtc.decode(FloatBuffer.wrap(probs), frames = 3, classes = 4, dictionary = dict)
        assertEquals(arrayProb, bufferProb)
    }

    @Test
    fun `batch decode decodes multiple samples independently`() {
        val sample0 = frames(1, 0, 1) // "aa"
        val sample1 = frames(2, 2, 3) // "bc"
        val sample2 = frames(0, 3, 0) // "c"
        val combined = FloatArray(sample0.size + sample1.size + sample2.size)
        sample0.copyInto(combined, 0)
        sample1.copyInto(combined, sample0.size)
        sample2.copyInto(combined, sample0.size + sample1.size)

        val decoded = PaddleCtc.decodeBatch(
            FloatBuffer.wrap(combined),
            batchSize = 3,
            frames = 3,
            classes = 4,
            dictionary = dict,
        )
        assertEquals(
            listOf(listOf("a", "a"), listOf("b", "c"), listOf("c")),
            decoded.map { chars -> chars.map { it.value } },
        )
        assertTrue(decoded.flatten().all { it.confidence in 0f..1f })
    }
}
