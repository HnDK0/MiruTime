package dev.mirutime.manga

import android.graphics.Bitmap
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
