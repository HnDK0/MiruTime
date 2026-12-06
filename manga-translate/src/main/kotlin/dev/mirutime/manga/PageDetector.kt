package dev.mirutime.manga

import android.graphics.Bitmap
import li.joye.yakuyomi.engine.Detection
import li.joye.yakuyomi.engine.Detector

/** Swappable text detector: NCNN DBNet for arm64, ORT PP-OCRv6 det for the universal build. */
interface PageDetector : AutoCloseable {
    val name: String
    fun detect(page: Bitmap): Detection
}

class NcnnPageDetector(
    private val delegate: Detector,
    override val name: String = "ncnn",
) : PageDetector {
    override fun detect(page: Bitmap): Detection = delegate.detect(page)
    override fun close() = delegate.close()
}
