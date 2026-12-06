package li.joye.yakuyomi.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * The ORT detector feeds a probability map and separate x/y scales (a non-square resize rounds
 * width and height to different multiples of 32). The NCNN path passes the same ratio twice; this
 * covers the branch that actually differs.
 */
class DetectorProbPostprocessTest {

    @Test
    fun mapsGridToPageWithIndependentScales() {
        val w = 64
        val h = 64
        val prob = FloatArray(w * h)
        // 20x10 block at (20,20): after /0.5 and /0.25 it must land at x 40..80, y 80..120.
        for (y in 20 until 30) {
            for (x in 20 until 40) prob[y * w + x] = 0.9f
        }
        val cfg = DetectorConfig(minSide = 1f)
        val lines = Detector.linesFromProbMap(
            cfg, prob, w, h, scaleX = 0.5f, scaleY = 0.25f, origW = 128, origH = 256,
            binThresh = 0.5f, scoreThresh = 0.5f, unclip = 0f,
        )
        assertEquals(1, lines.size)
        val xs = lines[0].quad.map { it.x }
        val ys = lines[0].quad.map { it.y }
        assertEquals(40f, xs.min(), 8f)
        assertEquals(80f, xs.max(), 8f)
        assertEquals(80f, ys.min(), 8f)
        assertEquals(120f, ys.max(), 8f)
        assertTrue(lines[0].score > 0.8f)
    }

    @Test
    fun sameRatioWhenScalesMatch() {
        val prob = FloatArray(16 * 16) { 0f }
        for (y in 4 until 8) for (x in 4 until 12) prob[y * 16 + x] = 0.9f
        val cfg = DetectorConfig(minSide = 1f)
        val lines = Detector.linesFromProbMap(
            cfg, prob, 16, 16, 0.5f, 0.5f, 32, 32,
            binThresh = 0.5f, scoreThresh = 0.5f, unclip = 0f,
        )
        assertEquals(1, lines.size)
        val xs = lines[0].quad.map { it.x }
        val ys = lines[0].quad.map { it.y }
        assertTrue(abs(xs.min() - 8f) < 8f)
        assertTrue(abs(xs.max() - 24f) < 8f)
        assertTrue(abs(ys.min() - 8f) < 8f)
        assertTrue(abs(ys.max() - 16f) < 8f)
    }
}
