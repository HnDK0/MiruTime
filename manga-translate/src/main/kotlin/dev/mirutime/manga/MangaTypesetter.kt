package dev.mirutime.manga

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import dev.mirutime.core.log.MiruLog
import kotlin.math.max
import kotlin.math.min

/** Width of [text] rendered at [sizePx]; injectable so the layout maths is testable off-device. */
fun interface TextMeasure {
    fun width(text: String, sizePx: Int): Float
}

/**
 * Bubble lettering: horizontal word-wrapped text with a size floor and a character budget.
 *
 * Manga bubbles are sized for Japanese (vertical, compact); a Cyrillic/Latin translation is 1.5–3×
 * longer, so the type size is chosen from the box, a phrase that still does not fit is shortened on a
 * word boundary, and a bubble that cannot hold a phrase at all is left in the original language.
 */
object MangaTypo {

    const val MIN_SIZE_RATIO = 0.014f  // of page width — readability floor
    const val MAX_SIZE_RATIO = 0.05f   // of page width — big bubbles carry big lettering
    const val LINE_SPACING = 1.10f
    const val MIN_CAPACITY = 6          // characters below which a bubble is not translated at all
    /** Vertical slack allowed before shortening: bubbles are drawn inside an outline, not a crop. */
    const val OVERFLOW_HEIGHT = 1.25f
    private const val WIDTH_PER_CHAR = 0.55f
    private const val HANGING = ".,!?…:;)"

    data class Layout(val sizePx: Int, val lines: List<String>)

    fun floorSize(pageWidth: Int): Int = max(10, (pageWidth * MIN_SIZE_RATIO).toInt())

    /** Rough number of characters a bubble holds at the readability floor. */
    fun capacityChars(boxWidth: Float, boxHeight: Float, pageWidth: Int): Int {
        val floor = floorSize(pageWidth).toFloat()
        if (boxWidth <= 0f || boxHeight <= 0f) return 0
        val perLine = (boxWidth / (WIDTH_PER_CHAR * floor)).toInt()
        val lines = (boxHeight / (LINE_SPACING * floor)).toInt()
        return max(0, perLine * lines)
    }

    /** Whole words, with trailing punctuation glued on so a line never starts with "?" or ",". */
    /**
     * Scanlations are often set in full caps; machine translation keeps that casing, which is why
     * one bubble arrives SHOUTING and the next is normal. Long all-caps Latin/Cyrillic runs become
     * sentence case; short ones (SFX, "OK") are left alone.
     */
    fun normalizeCase(text: String): String {
        val letters = text.filter { it.isLetter() }
        if (letters.length < 4) return text
        if (text.any { it.code in 0x3040..0x30FF || it.code in 0x4E00..0x9FFF }) return text
        // Mixed "…я думал, что он НАЗАД К СТАРЫМ" happens when the provider keeps the caps of part
        // of the source; treat mostly-uppercase text as shouting, not only perfectly all-caps.
        val upper = letters.count { it.isUpperCase() }
        if (upper.toFloat() / letters.length < 0.6f) return text
        val lowered = text.lowercase()
        val first = lowered.indexOfFirst { it.isLetter() }
        if (first < 0) return text
        return lowered.substring(0, first) + lowered[first].uppercase() + lowered.substring(first + 1)
    }

    fun tokens(text: String): List<String> {
        val out = mutableListOf<String>()
        for (word in text.split(' ', '\n')) {
            if (word.isEmpty()) continue
            if (out.isNotEmpty() && word.all { it in HANGING }) {
                out[out.lastIndex] = out.last() + word
            } else {
                out += word
            }
        }
        return out
    }

    /**
     * Greedy wrap. Returns null when a single word is wider than [width] at [sizePx] — the caller
     * then retries at a smaller size; words are never cut.
     */
    fun wrap(tokens: List<String>, measure: TextMeasure, sizePx: Int, width: Float): List<String>? {
        val lines = mutableListOf<String>()
        val cur = StringBuilder()
        fun fits(s: String) = measure.width(s, sizePx) <= width
        for (token in tokens) {
            val candidate = if (cur.isEmpty()) token else "$cur $token"
            if (fits(candidate)) {
                cur.clear().append(candidate)
                continue
            }
            if (cur.isNotEmpty()) {
                lines += cur.toString()
                cur.clear()
            }
            if (!fits(token)) return null
            cur.append(token)
        }
        if (cur.isNotEmpty()) lines += cur.toString()
        return lines.ifEmpty { null }
    }

    /** Largest size whose wrapped text fits [box], honouring the floor and the page-relative cap. */
    fun fit(
        text: String,
        boxWidth: Float,
        boxHeight: Float,
        pageWidth: Int,
        measure: TextMeasure,
    ): Layout? {
        val floor = floorSize(pageWidth)
        val cap = max(floor, min((pageWidth * MAX_SIZE_RATIO).toInt(), (boxHeight * 0.70f).toInt()))
        val tokens = tokens(text)
        if (tokens.isEmpty()) return null
        // Largest size at which the longest word still fits the width.
        var size = cap
        while (size > floor && tokens.maxOf { measure.width(it, size) } > boxWidth) size--
        while (size >= floor) {
            val lines = wrap(tokens, measure, size, boxWidth)
            if (lines != null && lines.size * size * LINE_SPACING <= boxHeight) {
                return Layout(size, lines)
            }
            size--
        }
        // Floor reached: the bubble usually has breathing room, so use it before cutting words.
        val roomy = boxHeight * OVERFLOW_HEIGHT
        val maxLines = (roomy / (floor * LINE_SPACING)).toInt()
        val tightLines = wrap(tokens, measure, floor, boxWidth)
        if (tightLines != null && tightLines.size <= maxLines) return Layout(floor, tightLines)

        // Still does not fit: shorten the phrase rather than shrink below readability.
        var count = tokens.size - 1
        while (count >= 1) {
            val candidate = tokens.take(count).toMutableList()
            candidate[candidate.lastIndex] = candidate.last() + "…"
            val lines = wrap(candidate, measure, floor, boxWidth)
            if (lines != null && lines.size * floor * LINE_SPACING <= boxHeight) {
                return Layout(floor, lines)
            }
            count--
        }
        // Even one word is too long for the box: letter it at the floor anyway. The erasure already
        // removed the source, so returning null here would leave a blank hole; the draw clips to the
        // box, which keeps the overflow inside the bubble.
        return Layout(floor, listOf(if (tokens.size > 1) tokens.first() + "..." else tokens.first()))
    }

    /** Ellipsis shortening of already-translated text that overflows its bubble. */
    fun shortenToCapacity(
        text: String,
        boxWidth: Float,
        boxHeight: Float,
        pageWidth: Int,
        measure: TextMeasure,
    ): String? = fit(text, boxWidth, boxHeight, pageWidth, measure)?.lines?.joinToString(" ")
}

/** Draws [MangaBubble]s onto an erased page. */
class MangaTypesetter(private val typeface: Typeface) {

    private val measure = TextMeasure { text, size ->
        Paint().apply { textSize = size.toFloat(); this.typeface = this@MangaTypesetter.typeface }
            .measureText(text)
    }

    fun render(page: Bitmap, bubbles: List<MangaBubble>): Bitmap {
        val out = page.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        for (bubble in bubbles) {
            val text = MangaTypo.normalizeCase(bubble.translatedText.trim())
            if (text.isEmpty()) continue
            val layout = MangaTypo.fit(text, bubble.box.width(), bubble.box.height(), page.width, measure)
            if (layout == null) {
                MiruLog.event(TAG, "letter-skip", "id" to bubble.id, "reason" to "no-fit")
                continue
            }
            draw(canvas, bubble, layout, isDarkBackground(page, bubble.box))
        }
        return out
    }

    /**
     * Background luminance under the bubble after erasing/inpainting. Black text on a black art
     * panel is invisible; the old code always used black, which hid three of seven lines on a
     * dark page. Sample a coarse grid so the check stays cheap.
     */
    private fun isDarkBackground(page: Bitmap, box: RectF): Boolean {
        val left = box.left.toInt().coerceIn(0, page.width - 1)
        val top = box.top.toInt().coerceIn(0, page.height - 1)
        val right = box.right.toInt().coerceIn(left + 1, page.width)
        val bottom = box.bottom.toInt().coerceIn(top + 1, page.height)
        val stepX = ((right - left) / 8).coerceAtLeast(1)
        val stepY = ((bottom - top) / 8).coerceAtLeast(1)
        var sum = 0.0
        var count = 0
        var y = top
        while (y < bottom) {
            var x = left
            while (x < right) {
                val p = page.getPixel(x, y)
                sum += 0.299 * ((p shr 16) and 0xFF) + 0.587 * ((p shr 8) and 0xFF) + 0.114 * (p and 0xFF)
                count++
                x += stepX
            }
            y += stepY
        }
        return count > 0 && sum / count < 120.0
    }

    private fun draw(canvas: Canvas, bubble: MangaBubble, layout: MangaTypo.Layout, darkBackground: Boolean) {
        val fill = Paint().apply {
            isAntiAlias = true
            typeface = this@MangaTypesetter.typeface
            textSize = layout.sizePx.toFloat()
            color = if (darkBackground) Color.WHITE else Color.BLACK
        }
        // Always draw a contrasting outline: white text gets a black edge on art, black text a
        // white edge on a busy light background.
        val stroke = Paint(fill).apply {
            style = Paint.Style.STROKE
            strokeWidth = layout.sizePx * (if (bubble.onArt) 0.18f else 0.10f)
            color = if (darkBackground) Color.BLACK else Color.WHITE
        }
        val lineHeight = layout.sizePx * MangaTypo.LINE_SPACING
        val total = layout.lines.size * lineHeight
        var y = bubble.box.top + (bubble.box.height() - total) / 2f - fill.fontMetrics.ascent
        canvas.save()
        canvas.clipRect(
            bubble.box.left,
            bubble.box.top - bubble.box.height() * (MangaTypo.OVERFLOW_HEIGHT - 1f) / 2f,
            bubble.box.right,
            bubble.box.bottom + bubble.box.height() * (MangaTypo.OVERFLOW_HEIGHT - 1f) / 2f,
        )
        layout.lines.forEach { line ->
            val x = bubble.box.left + (bubble.box.width() - fill.measureText(line)) / 2f
            canvas.drawText(line, x, y, stroke)
            canvas.drawText(line, x, y, fill)
            y += lineHeight
        }
        canvas.restore()
    }

    private companion object {
        const val TAG = "MangaType"
    }
}
