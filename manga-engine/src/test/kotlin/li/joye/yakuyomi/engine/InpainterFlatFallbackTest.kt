package li.joye.yakuyomi.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InpainterFlatFallbackTest {

    @Test
    fun tightWhiteBubbleAcceptsFlatFallback() {
        assertTrue(
            Inpainter.shouldAcceptFlatFallback(
                modeFrac = 0.92f,
                ringFrac = 0.82f,
                lineHeight = 30f,
                pageMinSide = 960,
            ),
        )
    }

    @Test
    fun whiteOutlinedSfxOnBusyArtRejectsFlatFallback() {
        assertFalse(
            Inpainter.shouldAcceptFlatFallback(
                modeFrac = 0.92f,
                ringFrac = 0.78f,
                lineHeight = 50f,
                pageMinSide = 960,
            ),
        )
        assertFalse(
            Inpainter.shouldAcceptFlatFallback(
                modeFrac = 0.92f,
                ringFrac = 0.35f,
                lineHeight = 50f,
                pageMinSide = 960,
            ),
        )
    }

    @Test
    fun giantBrushStrokeSfxRejectsFlatFallback() {
        assertFalse(
            Inpainter.shouldAcceptFlatFallback(
                modeFrac = 0.95f,
                ringFrac = 0.90f,
                lineHeight = 140f,
                pageMinSide = 960,
            ),
        )
    }
}
