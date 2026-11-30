package dev.mirutime.manga

import android.graphics.Bitmap
import li.joye.yakuyomi.engine.Ocr
import li.joye.yakuyomi.engine.TextLine

/**
 * Recognition half of the pipeline. Detection is language-agnostic (DBNet gives text lines for any
 * script); only recognition depends on the source language, so a second backend can be swapped in
 * without touching grouping, erasing or lettering.
 */
interface OcrBackend : AutoCloseable {
    /** Fills [TextLine.text] for the detected lines. */
    suspend fun recognize(page: Bitmap, lines: List<TextLine>)

    override fun close() {}
}

/** The vendored Japanese 48px CTC model. */
class EngineOcrBackend(private val ocr: Ocr) : OcrBackend {
    override suspend fun recognize(page: Bitmap, lines: List<TextLine>) = ocr.recognize(page, lines)
    override fun close() = ocr.close()
}
