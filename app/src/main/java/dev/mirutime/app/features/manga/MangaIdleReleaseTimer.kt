package dev.mirutime.app.features.manga

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Schedules delayed pipeline release for idle periods and reader exit.
 *
 * All transitions synchronize on an internal lock; [onRelease] is invoked only when [isBusy] is
 * false after the delay elapses.
 */
internal class MangaIdleReleaseTimer(
    private val scope: CoroutineScope,
    private val isBusy: () -> Boolean,
    private val onRelease: suspend () -> Unit,
    private val idleTimeoutMs: Long = DEFAULT_IDLE_MS,
) {
    private val lock = Any()
    private var job: Job? = null

    fun cancelPending() {
        synchronized(lock) {
            job?.cancel()
            job = null
        }
    }

    fun scheduleIdle() {
        scheduleAfter(idleTimeoutMs)
    }

    fun releaseWhenIdle(graceMs: Long) {
        if (isBusy()) return
        scheduleAfter(graceMs.coerceIn(0L, idleTimeoutMs))
    }

    private fun scheduleAfter(delayMs: Long) {
        synchronized(lock) {
            job?.cancel()
            if (isBusy()) {
                job = null
                return
            }
            val pending = scope.launch(start = CoroutineStart.LAZY) {
                delay(delayMs)
                if (!isBusy()) onRelease()
            }
            job = pending
            pending.start()
        }
    }

    companion object {
        const val DEFAULT_IDLE_MS = 5 * 60_000L
        const val READER_CLOSE_GRACE_MS = 30_000L
    }
}
