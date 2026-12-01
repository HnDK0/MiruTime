package dev.mirutime.manga

import kotlinx.coroutines.CancellationException

/** [runCatching] but rethrows [CancellationException] so coroutine cancel is not masked as failure. */
inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }
