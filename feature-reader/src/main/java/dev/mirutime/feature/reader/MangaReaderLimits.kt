package dev.mirutime.feature.reader

/**
 * One place for the manga reader's memory tier and the preload/translation window. The reader,
 * the translator and the settings screen used to repeat 2/5/10 and the 3.5 GB line in five files;
 * one of them had already drifted (the UI showed 5 while the engine used 10).
 */
object MangaReaderLimits {
    /** Pages the translator keeps ahead of the visible one, at least. */
    const val AheadMin = 2

    /** Default window: five pages ahead. */
    const val AheadDefault = 5

    /** Upper bound on devices with room. */
    const val AheadMax = 10

    /** A 4 GB device keeps five ahead; more was the fast path to a memory peak. */
    const val LowRamAheadMax = 5

    /** Physical RAM below this is the low tier (engine flavor, tile size, ahead cap). */
    const val LowRamBytes = 3_500_000_000L

    fun isLowRam(totalMem: Long): Boolean = totalMem < LowRamBytes

    /** The configured lookahead, clamped for the device and never below [AheadMin]. */
    fun ahead(configured: Int, lowRam: Boolean): Int =
        configured.coerceIn(AheadMin, if (lowRam) LowRamAheadMax else AheadMax)
}
