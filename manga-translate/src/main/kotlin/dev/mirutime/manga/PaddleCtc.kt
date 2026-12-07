package dev.mirutime.manga

import java.nio.FloatBuffer

/**
 * Greedy CTC decoding for PaddleOCR recognition heads.
 *
 * Kept free of ONNX/Android types so it can be tested on the JVM: the backend feeds decoded
 * per-frame probabilities and this turns them into text with per-character confidence.
 */
object PaddleCtc {

    /** One decoded character with the probability of the frame that produced it. */
    data class Char(val value: String, val confidence: Float)

    /**
     * @param logits frame-major scores, `frames * classes` values, classes in dictionary order
     * @param dictionary class 0 is the CTC blank; entries are characters (or multi-byte strings)
     */
    fun decode(logits: FloatArray, frames: Int, classes: Int, dictionary: List<String>): List<Char> {
        if (frames <= 0 || classes <= 0) return emptyList()
        require(logits.size >= frames * classes) { "logits smaller than frames*classes" }
        val chars = resolvedDictionary(dictionary, classes)
        val out = mutableListOf<Char>()
        var previous = -1
        for (frame in 0 until frames) {
            previous = decodeFrame(logits, frame * classes, classes, chars, previous, out)
        }
        return out
    }

    /**
     * Streaming variant reading one frame at a time into a single reusable [FloatArray] so large
     * dictionaries (~19k classes) do not allocate `frames * classes` floats per text line.
     */
    fun decode(logits: FloatBuffer, frames: Int, classes: Int, dictionary: List<String>): List<Char> {
        if (frames <= 0 || classes <= 0) return emptyList()
        val needed = frames * classes
        require(logits.remaining() >= needed) {
            "logits buffer remaining (${logits.remaining()}) smaller than frames*classes ($needed)"
        }
        val chars = resolvedDictionary(dictionary, classes)
        val row = FloatArray(classes)
        val out = mutableListOf<Char>()
        var previous = -1
        val view = logits.duplicate()
        for (frame in 0 until frames) {
            view.get(row)
            previous = decodeFrame(row, 0, classes, chars, previous, out)
        }
        return out
    }

    /** Decodes a contiguous batch of `[batchSize, frames, classes]` logits with one reusable row buffer. */
    fun decodeBatch(
        logits: FloatBuffer,
        batchSize: Int,
        frames: Int,
        classes: Int,
        dictionary: List<String>,
    ): List<List<Char>> {
        if (batchSize <= 0) return emptyList()
        if (frames <= 0 || classes <= 0) return List(batchSize) { emptyList() }
        val needed = batchSize * frames * classes
        require(logits.remaining() >= needed) {
            "logits buffer remaining (${logits.remaining()}) smaller than batch*frames*classes ($needed)"
        }
        val chars = resolvedDictionary(dictionary, classes)
        val row = FloatArray(classes)
        val view = logits.duplicate()
        return List(batchSize) {
            val out = mutableListOf<Char>()
            var previous = -1
            for (frame in 0 until frames) {
                view.get(row)
                previous = decodeFrame(row, 0, classes, chars, previous, out)
            }
            out
        }
    }

    private fun resolvedDictionary(dictionary: List<String>, classes: Int): List<String> =
        // Paddle appends the space class after the dictionary; a shorter dictionary would map that
        // class to null and silently drop every space ("MYEARLIESTMEMORY").
        if (dictionary.size >= classes) dictionary else dictionary + List(classes - dictionary.size) { " " }

    private fun decodeFrame(
        logits: FloatArray,
        offset: Int,
        classes: Int,
        chars: List<String>,
        previous: Int,
        out: MutableList<Char>,
    ): Int {
        var best = 0
        var bestScore = Float.NEGATIVE_INFINITY
        for (c in 0 until classes) {
            val v = logits[offset + c]
            if (v > bestScore) {
                bestScore = v
                best = c
            }
        }
        // Blank is class 0; repeating the same class across frames is one character.
        if (best != 0 && best != previous) {
            val value = chars.getOrNull(best) ?: ""
            if (value.isNotEmpty()) out += Char(value, probability(logits, offset, classes, best))
        }
        return best
    }

    /**
     * Probability of [index] in one frame. Paddle rec models already end with a softmax, so values in
     * 0..1 are used as-is; only raw logits get a softmax (applying it twice turns 0.9 into 0.01).
     */
    private fun probability(logits: FloatArray, base: Int, classes: Int, index: Int): Float {
        var looksLikeProbability = true
        for (c in 0 until classes) {
            val v = logits[base + c]
            if (v < 0f || v > 1.001f) {
                looksLikeProbability = false
                break
            }
        }
        if (looksLikeProbability) return logits[base + index].coerceIn(0f, 1f)
        var max = Float.NEGATIVE_INFINITY
        for (c in 0 until classes) max = maxOf(max, logits[base + c])
        var sum = 0.0
        for (c in 0 until classes) sum += kotlin.math.exp((logits[base + c] - max).toDouble())
        val denom = sum.takeIf { it > 0.0 } ?: return 0f
        return (kotlin.math.exp((logits[base + index] - max).toDouble()) / denom).toFloat()
    }

    /**
     * PaddleOCR dictionaries are one entry per line with the blank at index 0. Whitespace cannot be a
     * line, so Paddle appends it as the last class; without it every space is dropped
     * ("MYEARLIESTMEMORY" instead of "MY EARLIEST MEMORY").
     */
    fun parseDictionary(text: String): List<String> {
        val chars = text.lineSequence().map { it.trimEnd('\r') }.filter { it.isNotEmpty() }.toList()
        val withSpace = if (chars.contains(" ")) chars else chars + " "
        return listOf("") + withSpace
    }
}
