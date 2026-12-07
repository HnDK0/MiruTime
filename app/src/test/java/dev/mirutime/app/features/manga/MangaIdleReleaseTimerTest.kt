package dev.mirutime.app.features.manga

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MangaIdleReleaseTimerTest {

    @Test
    fun `5-minute idle timer releases once when idle`() = runTest {
        var busy = false
        var releases = 0
        val timer = MangaIdleReleaseTimer(
            scope = this,
            isBusy = { busy },
            onRelease = { releases++ },
            idleTimeoutMs = 300_000L,
        )

        timer.scheduleIdle()
        advanceTimeBy(299_999L)
        runCurrent()
        assertEquals(0, releases)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(1, releases)
    }

    @Test
    fun `new work cancels pending idle release`() = runTest {
        var busy = false
        var releases = 0
        val timer = MangaIdleReleaseTimer(
            scope = this,
            isBusy = { busy },
            onRelease = { releases++ },
            idleTimeoutMs = 300_000L,
        )

        timer.scheduleIdle()
        advanceTimeBy(200_000L)
        timer.cancelPending()
        advanceTimeBy(200_000L)
        runCurrent()
        assertEquals(0, releases)
    }

    @Test
    fun `reader close grace fires when idle and skips when busy`() = runTest {
        var busy = true
        var releases = 0
        val timer = MangaIdleReleaseTimer(
            scope = this,
            isBusy = { busy },
            onRelease = { releases++ },
            idleTimeoutMs = 300_000L,
        )

        timer.releaseWhenIdle(30_000L)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(0, releases)

        busy = false
        timer.releaseWhenIdle(30_000L)
        advanceTimeBy(29_999L)
        runCurrent()
        assertEquals(0, releases)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(1, releases)
    }
}
