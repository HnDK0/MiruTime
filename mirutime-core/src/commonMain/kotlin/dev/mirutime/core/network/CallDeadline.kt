package dev.mirutime.core.network

import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.util.AttributeKey
import kotlin.time.TimeSource

// Whole-call deadline, enforced by BOUNDARY CHECKS rather than a coroutine
// timer. NoveLA uses withTimeout(90_000) around its retry cycle (NetworkClient
// .kt:79/:180), but arming a real timer at t=0 makes runTest's virtual scheduler
// fast-forward straight to it before the engine starts (it did break 27 tests)
// — see PluginHttpClient.withCallBudget.
// Every hop, every backoff sleep and the CF solver consult this instead.
// clock is injectable with the same shape as CfGate.clock, so tests advance a
// counter by hand rather than waiting out a real 90s.
// An explicit timeoutMs is a TRANSPORT budget: time spent paused (the CF
// solver window) is excluded from it via pause()/resume().
internal class CallDeadline(
    private val clock: () -> Long,
    private val startedAtMs: Long,
    // null = no deadline: defaultDeadlineMs = null opts a caller out entirely.
    private val budgetMs: Long?,
) {
    private var pausedAtMs: Long? = null
    private var excludedMs: Long = 0L

    fun remainingMs(): Long {
        val budget = budgetMs ?: return Long.MAX_VALUE
        // While paused the clock is frozen at the pause instant, so solver time
        // never consumes the transport budget even if checked mid-solve.
        val now = pausedAtMs ?: clock()
        return budget - ((now - startedAtMs) - excludedMs)
    }

    // Excludes the CF solver window from the budget: nested/absent pairs are
    // harmless (pause is idempotent, resume without pause is a no-op).
    fun pause() {
        if (pausedAtMs == null) pausedAtMs = clock()
    }

    fun resume() {
        val pausedAt = pausedAtMs ?: return
        excludedMs += (clock() - pausedAt).coerceAtLeast(0L)
        pausedAtMs = null
    }

    // On expiry the caller sees the SAME type the transport budget paths
    // produce for an exhausted budget, so every timeout maps to one "Timeout".
    fun throwIfExpired(url: String) {
        if (remainingMs() <= 0L) throw HttpRequestTimeoutException(url, budgetMs, null)
    }
}

// Explicit timeoutMs is the transport budget (solver time is paused out of it);
// otherwise the manual boundary deadline applies, unless the caller opted out
// with defaultDeadlineMs = null.
internal fun newCallDeadline(
    clock: () -> Long,
    defaultDeadlineMs: Long?,
    timeoutMs: Long?,
): CallDeadline = CallDeadline(clock, clock(), timeoutMs ?: defaultDeadlineMs)

// Fallback for clients that install our retry plugins without PluginHttpClient
// (budgetMs = null short-circuits before the clock is read, so the placeholder
// clock below is never invoked).
internal val NO_DEADLINE = CallDeadline({ 0L }, 0L, null)

internal val CallDeadlineAttributeKey = AttributeKey<CallDeadline>("MiruTime.CallDeadline")

// Monotonic elapsed-ms clock: a deadline must not shift when the wall clock is
// adjusted (NTP/DST). Zero at construction; only deltas within one call are read.
internal fun monotonicClockMs(): () -> Long {
    val start = TimeSource.Monotonic.markNow()
    return { start.elapsedNow().inWholeMilliseconds }
}
