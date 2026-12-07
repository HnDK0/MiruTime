package dev.mirutime.feature.reader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaScrubberStateTest {
    @Test
    fun `drag seeks live and stays marked until finished`() {
        val state = MangaScrubberState()
        val seeks = mutableListOf<Int>()
        state.bind { seeks += it }

        state.seek(3)
        state.seek(4)

        assertEquals(listOf(3, 4), seeks)
        assertTrue(state.dragging)

        state.finish()
        assertFalse(state.dragging)
        // Preview stays until the list/pager settles on the sought page.
        assertEquals(4, state.previewPage)

        state.onPageSettled(4)
        assertEquals(null, state.previewPage)
    }

    @Test
    fun `clearPreview drops preview only after drag ends`() {
        val state = MangaScrubberState()
        state.bind {}

        state.seek(7)
        state.clearPreview()
        assertEquals(7, state.previewPage)

        state.finish()
        state.clearPreview()
        assertEquals(null, state.previewPage)
    }

    @Test
    fun `reset clears dragging and previewPage`() {
        val state = MangaScrubberState()
        state.bind {}
        state.seek(5)

        state.reset()
        assertFalse(state.dragging)
        assertEquals(null, state.previewPage)
    }

    @Test
    fun `finish without a drag is harmless`() {
        val state = MangaScrubberState()
        state.finish()
        assertFalse(state.dragging)
        assertEquals(null, state.previewPage)
    }
}
