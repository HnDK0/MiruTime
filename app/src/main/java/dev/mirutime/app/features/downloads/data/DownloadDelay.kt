package dev.mirutime.app.features.downloads.data

import kotlin.random.Random

// Additive jitter keeps the configured delay a floor while breaking a fixed request cadence.
internal fun jitteredDelayMs(baseMs: Long, random: Random = Random.Default): Long {
    if (baseMs <= 0L) return 0L
    return baseMs + random.nextLong(baseMs / 4 + 1)
}
