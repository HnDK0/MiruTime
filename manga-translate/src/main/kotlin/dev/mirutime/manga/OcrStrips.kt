package dev.mirutime.manga

import android.graphics.Bitmap
import android.graphics.Matrix
import li.joye.yakuyomi.engine.TextLine
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Crop preparation shared by the ONNX recognizers (PP-OCRv6 for ja/zh, PP-OCR for en/ko).
 *
 * Two things matter and both were wrong before: the box must include a small margin, and the
 * strip must keep its aspect ratio. Squashing every line to 48x320 destroys a long vertical
 * column (1:20 becomes 6.7:1) while the CTC graph accepts any width; the same recipe is what the
 * engine's own 48px CTC path uses (stripPad 4, CCW for vertical, lossless rotation).
 */
internal object OcrStrips {

    /** Expand the detected box before cropping; 4 is the A/B-proven value in the CTC path. */
    const val PAD = 4
    const val HEIGHT = 48
    const val MIN_WIDTH = 32
    const val MAX_WIDTH = 1024

    /** Axis-aligned crop of the detected quad, rotated 90° CCW when the line is vertical. */
    fun crop(page: Bitmap, line: TextLine, rotateVertical: Boolean): Bitmap? {
        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        for (p in line.quad) {
            if (p.x < left) left = p.x
            if (p.y < top) top = p.y
            if (p.x > right) right = p.x
            if (p.y > bottom) bottom = p.y
        }
        val l = (left - PAD).toInt().coerceIn(0, page.width - 1)
        val t = (top - PAD).toInt().coerceIn(0, page.height - 1)
        val r = (right + PAD).toInt().coerceIn(l + 1, page.width)
        val b = (bottom + PAD).toInt().coerceIn(t + 1, page.height)
        val raw = runCatching { Bitmap.createBitmap(page, l, t, r - l, b - t) }.getOrNull() ?: return null
        if (!rotateVertical || raw.height <= raw.width * 1.3f) return raw
        // filter=false: a 90° rotation needs no interpolation; filtering blurs small kana.
        val rotated = runCatching {
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(-90f) }, false)
        }.getOrNull()
        if (rotated == null) {
            // OOM while rotating: the caller gets null, so the crop copy must not leak.
            if (raw !== page) raw.recycle()
            return null
        }
        if (rotated !== raw && raw !== page) raw.recycle()
        return rotated
    }

    /** Width for a strip of [w]x[h] at [height], rounded up to the CNN's 8 px stride. */
    fun widthFor(w: Int, h: Int, height: Int = HEIGHT): Int {
        if (w <= 0 || h <= 0) return MIN_WIDTH
        val scaled = (height.toFloat() * w / h).roundToInt()
        val capped = max(MIN_WIDTH, min(MAX_WIDTH, scaled))
        return (capped + 7) / 8 * 8
    }
}
