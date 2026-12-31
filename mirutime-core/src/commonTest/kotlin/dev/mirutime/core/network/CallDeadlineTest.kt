package dev.mirutime.core.network

import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CallDeadlineTest {

    @Test
    fun countsDownOnInjectedClockAndFiresAtBoundary() {
        var now = 0L
        val deadline = CallDeadline({ now }, startedAtMs = 0L, budgetMs = 100L)

        assertEquals(100L, deadline.remainingMs())
        now = 99L
        assertEquals(1L, deadline.remainingMs())
        deadline.throwIfExpired("https://example.com/")

        // Exactly on the boundary is expired (remaining == 0).
        now = 100L
        assertEquals(0L, deadline.remainingMs())
        assertFailsWith<HttpRequestTimeoutException> {
            deadline.throwIfExpired("https://example.com/")
        }
    }

    @Test
    fun zeroOrNegativeBudgetIsExpiredImmediately() {
        assertFailsWith<HttpRequestTimeoutException> {
            CallDeadline({ 0L }, 0L, 0L).throwIfExpired("https://example.com/")
        }
        assertFailsWith<HttpRequestTimeoutException> {
            CallDeadline({ 0L }, 0L, -1L).throwIfExpired("https://example.com/")
        }
    }

    @Test
    fun pauseExcludesElapsedTimeFromTheBudget() {
        var now = 0L
        val deadline = CallDeadline({ now }, 0L, 100L)

        now = 60L
        assertEquals(40L, deadline.remainingMs())

        // Solver window: 400ms pass while paused.
        deadline.pause()
        now = 460L
        // While paused the remaining budget is frozen.
        assertEquals(40L, deadline.remainingMs())
        deadline.throwIfExpired("https://example.com/")

        deadline.resume()
        // Solver time is excluded: still 40ms of transport budget left.
        assertEquals(40L, deadline.remainingMs())
        deadline.throwIfExpired("https://example.com/")

        now = 499L
        assertEquals(1L, deadline.remainingMs())
        deadline.throwIfExpired("https://example.com/")

        now = 500L
        assertEquals(0L, deadline.remainingMs())
        assertFailsWith<HttpRequestTimeoutException> {
            deadline.throwIfExpired("https://example.com/")
        }
    }

    @Test
    fun pauseDoesNotReviveAnAlreadyExpiredBudget() {
        var now = 0L
        val deadline = CallDeadline({ now }, 0L, 100L)

        now = 150L
        deadline.pause()
        now = 400L
        deadline.resume()
        now = 400L

        assertEquals(-50L, deadline.remainingMs())
        assertFailsWith<HttpRequestTimeoutException> {
            deadline.throwIfExpired("https://example.com/")
        }
    }

    @Test
    fun pauseIsIdempotentAndResumeWithoutPauseIsNoOp() {
        var now = 0L
        val deadline = CallDeadline({ now }, 0L, 100L)

        deadline.resume()
        now = 10L
        assertEquals(90L, deadline.remainingMs())

        deadline.pause()
        now = 40L
        deadline.pause()
        now = 140L
        deadline.resume()
        // Only 10ms of transport time was spent before the pause; the second
        // pause at t=40 did not reset the frozen window.
        assertEquals(90L, deadline.remainingMs())
    }

    @Test
    fun nullBudgetNeverExpires() {
        var now = 0L
        val deadline = CallDeadline({ now }, 0L, budgetMs = null)

        now = 1_000_000L
        assertEquals(Long.MAX_VALUE, deadline.remainingMs())
        deadline.throwIfExpired("https://example.com/")
    }

    @Test
    fun newCallDeadlineUsesTimeoutMsOverDefaultAndFallsBackToDefault() {
        var now = 0L
        val explicit = newCallDeadline({ now }, defaultDeadlineMs = 90_000L, timeoutMs = 15_000L)
        assertEquals(15_000L, explicit.remainingMs())

        val fallback = newCallDeadline({ now }, defaultDeadlineMs = 90_000L, timeoutMs = null)
        assertEquals(90_000L, fallback.remainingMs())

        val none = newCallDeadline({ now }, defaultDeadlineMs = null, timeoutMs = null)
        assertEquals(Long.MAX_VALUE, none.remainingMs())
    }
}
