package dev.mirutime.manga

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RunCatchingCancellableTest {

    @Test
    fun `normal exception becomes failure`() {
        val result = runCatchingCancellable<Int> { error("boom") }
        assertTrue(result.isFailure)
        assertEquals("boom", result.exceptionOrNull()?.message)
    }

    @Test
    fun `cancellation exception is rethrown`() {
        try {
            runCatchingCancellable<Unit> { throw CancellationException("cancelled") }
            fail("CancellationException must not be swallowed")
        } catch (e: CancellationException) {
            assertEquals("cancelled", e.message)
        }
    }

    @Test
    fun `success returns value`() {
        val result = runCatchingCancellable { 42 }
        assertEquals(42, result.getOrNull())
    }
}
