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

    /**
     * Character-level wrap for a box narrower than its longest word (a vertical Japanese column is
     * often 35-45 px; a Russian word does not fit at any size). Words are broken here on purpose:
     * a complete tiny line beats a legible fragment with its ends clipped off.
     */
    fun wrapCharacters(
        tokens: List<String>,
        measure: TextMeasure,
        sizePx: Int,
        width: Float,
    ): List<String>? {
        val text = tokens.joinToString(" ")
        if (text.isEmpty()) return null
        val lines = mutableListOf<String>()
        val cur = StringBuilder()
        for (ch in text) {
            val candidate = cur.toString() + ch
            if (measure.width(candidate, sizePx) <= width) {
                cur.append(ch)
            } else {
                if (cur.isEmpty()) return null
                // A break on a space must not leave one at the line end or the next line start.
                lines += cur.toString().trimEnd()
                cur.clear()
                if (ch != ' ') cur.append(ch)
            }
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
        // Never drop words: a narrow column gets the whole text broken by character at the floor.
        // It may spill a little outside the bubble, but not past the breathing room: a block that
        // tall would lose its first lines above the page edge, so it shrinks instead.
        wrapCharacters(tokens, measure, floor, boxWidth)?.let { lines ->
            if (lines.size * floor * LINE_SPACING <= roomy) return Layout(floor, lines)
        }
        var small = floor - 1
        val minSize = max(7, floor / 2)
        while (small >= minSize) {
            val lines = wrapCharacters(tokens, measure, small, boxWidth)
                ?: wrap(tokens, measure, small, Float.MAX_VALUE)
            if (lines != null && lines.size * small * LINE_SPACING <= roomy) {
                return Layout(small, lines)
            }
            small--
        }
        // A box too small for even that: keep the whole text at the floor; draw clamps it.
        return Layout(
            floor,
            wrapCharacters(tokens, measure, floor, boxWidth)
                ?: wrap(tokens, measure, floor, Float.MAX_VALUE)
                ?: listOf(text),
        )
    }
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
        // The block may be taller than the box; keep its first line inside the page.
        y = maxOf(y, 1f - fill.fontMetrics.ascent)
        // No clip: a translation that cannot fit is lettered in full, slightly outside the
        // bubble. Losing words reads worse than spilling over the edge.
        layout.lines.forEach { line ->
            val x = bubble.box.left + (bubble.box.width() - fill.measureText(line)) / 2f
            canvas.drawText(line, x, y, stroke)
            canvas.drawText(line, x, y, fill)
            y += lineHeight
        }
    }

    private companion object {
        const val TAG = "MangaType"
    }
}
