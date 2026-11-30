package dev.mirutime.manga

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import dev.mirutime.core.log.MiruLog
import li.joye.yakuyomi.engine.Detector
import li.joye.yakuyomi.engine.Grouping
import li.joye.yakuyomi.engine.Inpainter
import li.joye.yakuyomi.engine.TextRegion
import java.io.Closeable

/**
 * One page through the vision stages: detect text lines, recognise them, group into bubbles,
 * erase the originals, and measure the box each translation will be lettered into.
 *
 * Erasing happens here (not at render time) because the mapped mask cannot survive a page being
 * dropped from memory. The output bitmap is [MangaPageVision.cleaned]; callers persist it and free it.
 */
class MangaPipeline(
    private val detector: Detector,
    private val ocr: OcrBackend,
    private val inpainter: Inpainter,
    private val typesetter: MangaTypesetter,
) : Closeable {

    suspend fun analyze(page: Bitmap): MangaPageVision {
        val tiles = tilesFor(page)
        if (tiles.size == 1) {
            val cleaned = page.copy(Bitmap.Config.ARGB_8888, true)
            val passes = pass(page, 0, cleaned)
            MiruLog.event(TAG, "page-analyzed", "tiles" to 1, "regions" to passes.size,
                "w" to page.width, "h" to page.height)
            if (passes.isEmpty()) return MangaPageVision(cleaned, emptyList())
            return MangaPageVision(cleaned, letterBoxes(cleaned, passes, page.width))
        }

        // Webtoon strips: a 800×10 000 page downscaled to the detector's 1024-long-side input would
        // be 82 px wide, unreadable. Cut it into overlapping tiles, translate each, and paste the
        // erased result back into one page bitmap; bubble boxes are lifted to page coordinates.
        val cleaned = page.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(cleaned)
        val passes = mutableListOf<Pass>()
        for (tile in tiles) {
            val crop = Bitmap.createBitmap(page, 0, tile.first, page.width, tile.second - tile.first)
            try {
                val tileCleaned = crop.copy(Bitmap.Config.ARGB_8888, true)
                passes += pass(crop, tile.first, tileCleaned)
                canvas.drawBitmap(tileCleaned, 0f, tile.first.toFloat(), null)
                tileCleaned.recycle()
            } finally {
                crop.recycle()
            }
        }
        val deduped = dedupe(passes)
        MiruLog.event(TAG, "page-analyzed", "tiles" to tiles.size, "regions" to deduped.size,
            "w" to page.width, "h" to page.height)
        if (deduped.isEmpty()) return MangaPageVision(cleaned, emptyList())
        return MangaPageVision(cleaned, letterBoxes(cleaned, deduped, page.width))
    }

    /** One detection/erase pass over [source]; boxes are lifted to page coordinates by [offsetY]. */
    private data class Pass(val box: RectF, val onArt: Boolean, val sourceText: String)

    private suspend fun pass(source: Bitmap, offsetY: Int, into: Bitmap): List<Pass> {
        val detection = detector.detect(source)
        if (detection.lines.isEmpty()) return emptyList()
        ocr.recognize(source, detection.lines)
        val regions = Grouping.group(detection.lines).filter { joinedText(it).isNotBlank() }
        if (regions.isEmpty()) return emptyList()
        val candidate = mergeBubbles(regions.associateWith { rawBox(it) })
            .mapValues { (_, box) -> expand(box, source.width, source.height) }
            .filterValues { MangaTypo.capacityChars(it.width(), it.height(), source.width) >= MangaTypo.MIN_CAPACITY }
        if (candidate.isEmpty()) return emptyList()
        val cleanedTile = inpainter.inpaint(source, candidate.keys.flatMap { it.regions }, detection.textMask)
        try {
            if (cleanedTile !== into) {
                Canvas(into).drawBitmap(cleanedTile, 0f, 0f, null)
            }
        } finally {
            if (cleanedTile !== into) cleanedTile.recycle()
        }
        return candidate.map { (region, box) ->
            Pass(
                box = RectF(box.left, box.top + offsetY, box.right, box.bottom + offsetY),
                onArt = region.onArt,
                sourceText = region.sourceText,
            )
        }
    }

    /** Overlapping tiles see the same bubble twice; keep one per area. */
    private fun dedupe(passes: List<Pass>): List<Pass> {
        val kept = mutableListOf<Pass>()
        for (pass in passes) {
            val center = pass.box.centerX() to pass.box.centerY()
            val duplicate = kept.any { other ->
                val dx = other.box.centerX() - center.first
                val dy = other.box.centerY() - center.second
                dx * dx + dy * dy < DEDUPE_PX * DEDUPE_PX
            }
            if (!duplicate) kept += pass
        }
        return kept
    }

    private fun letterBoxes(cleaned: Bitmap, passes: List<Pass>, pageWidth: Int): List<MangaBubble> =
        passes.mapIndexed { index, pass ->
            val textBox = growToBackground(cleaned, pass.box, passes.map { it.box }.filter { it !== pass.box })
            MangaBubble(
                id = "b$index",
                box = textBox,
                onArt = pass.onArt,
                sourceText = pass.sourceText,
                maxChars = MangaTypo.capacityChars(textBox.width(), textBox.height(), pageWidth),
            )
        }

    /** Half-open [start, end) ranges covering the page; adjacent tiles overlap by [TILE_OVERLAP]. */
    private fun tilesFor(page: Bitmap): List<Pair<Int, Int>> {
        if (page.height <= TILE_MAX_H) return listOf(0 to page.height)
        val out = mutableListOf<Pair<Int, Int>>()
        var start = 0
        while (start < page.height) {
            val end = (start + TILE_MAX_H).coerceAtMost(page.height)
            out += start to end
            if (end == page.height) break
            start = end - TILE_OVERLAP
        }
        return out
    }

    /** Letters [translations] (bubble id → text) onto the cleaned page. Null means nothing to show. */
    fun render(vision: MangaPageVision, translations: Map<String, String>): Bitmap? {
        // Every bubble here is already erased, so an empty one would leave a hole in the page:
        // when the provider gives nothing usable, put the source text back instead.
        val lettered = vision.bubbles.map { bubble ->
            val text = translations[bubble.id]?.trim().orEmpty()
            bubble.copy(translatedText = if (isUsable(bubble.sourceText, text)) text else bubble.sourceText)
        }
        if (lettered.isEmpty()) {
            MiruLog.event(TAG, "render-skip", "reason" to "no-usable-translation")
            return null
        }
        MiruLog.event(TAG, "render", "bubbles" to lettered.size, "of" to vision.bubbles.size)
        return typesetter.render(vision.cleaned, lettered)
    }

    override fun close() {
        runCatching { detector.close() }
        runCatching { ocr.close() }
        runCatching { inpainter.close() }
    }

    /** Blank, bare numbers and unchanged source text are not worth lettering over. */
    private fun isUsable(source: String, translated: String): Boolean {
        if (translated.isBlank()) return false
        if (translated.all { it.isDigit() }) return false
        return !translated.equals(source, ignoreCase = true)
    }

    /**
     * The detector returns text *lines*; one bubble often becomes several regions (a Latin sentence
     * with wide word gaps, two columns, a line with a big leading). Translating each piece alone
     * yields fragments ("И Я А", "Думаешь?") and broken grammar, so regions of the same bubble are
     * merged first: horizontal overlap plus a small vertical gap is the same printed block.
     */
    private fun mergeBubbles(boxes: Map<TextRegion, RectF>): Map<MergedRegion, RectF> {
        data class Group(val regions: MutableList<TextRegion> = mutableListOf(), val box: RectF)

        val groups = mutableListOf<Group>()
        for ((region, box) in boxes.entries.sortedBy { it.value.top }) {
            val target = groups.firstOrNull { g -> sameBubble(g.box, box) }
            if (target == null) {
                groups += Group(mutableListOf(region), RectF(box))
            } else {
                target.regions += region
                target.box.union(box)
            }
        }
        return groups.associate { g -> MergedRegion(g.regions) to g.box }
    }

    /** Same printed block: the boxes overlap horizontally and the vertical gap is under one line. */
    private fun sameBubble(a: RectF?, b: RectF): Boolean {
        if (a == null) return false
        val overlapX = minOf(a.right, b.right) - maxOf(a.left, b.left)
        val minWidth = minOf(a.width(), b.width())
        if (overlapX < minWidth * 0.5f) return false
        val gap = maxOf(0f, maxOf(b.top - a.bottom, a.top - b.bottom))
        val lineHeight = (minOf(a.height(), b.height()) / 3f).coerceAtLeast(8f)
        return gap <= lineHeight
    }

    /** Regions merged into one printed block; the text is re-joined with the script's rule. */
    class MergedRegion(val regions: List<TextRegion>) {
        val sourceText: String by lazy {
            val parts = regions.flatMap { it.lines }.sortedBy { it.quad.minOf { p -> p.y } }
                .map { it.text.trim() }.filter { it.isNotEmpty() }
            val cjk = parts.any { p -> p.any { it.code in 0x3040..0x30FF || it.code in 0x4E00..0x9FFF } }
            parts.joinToString(if (cjk) "" else " ")
        }
        val onArt: Boolean get() = regions.any { it.onArt }
    }

    /**
     * Lines of one region are separate detections; joining them needs the script's own rule.
     * Latin words are separated by a space, CJK runs are not — otherwise "TEARING INTO" arrives
     * as "TEARINGINTO" and the translator sees a non-word.
     */
    private fun joinedText(region: TextRegion): String {
        val parts = region.lines.map { it.text.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return ""
        val cjk = parts.any { part -> part.any { it.code in 0x3040..0x30FF || it.code in 0x4E00..0x9FFF } }
        return parts.joinToString(if (cjk) "" else " ")
    }

    private fun rawBox(region: TextRegion): RectF {
        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        for (line in region.lines) {
            for (point in line.quad) {
                if (point.x < left) left = point.x
                if (point.y < top) top = point.y
                if (point.x > right) right = point.x
                if (point.y > bottom) bottom = point.y
            }
        }
        return RectF(left, top, right, bottom)
    }

    /**
     * The detected box covers the Japanese columns, which is narrower than the bubble. Widen it
     * before measuring capacity, then inset so text never touches the outline.
     */
    private fun expand(src: RectF, pageWidth: Int, pageHeight: Int): RectF {
        val cx = src.centerX()
        val cy = src.centerY()
        val w = src.width() * 1.18f
        val h = src.height() * 1.10f
        val box = RectF(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
        box.inset(box.width() * 0.08f, box.height() * 0.08f)
        box.left = box.left.coerceAtLeast(0f)
        box.top = box.top.coerceAtLeast(0f)
        box.right = box.right.coerceAtMost(pageWidth.toFloat())
        box.bottom = box.bottom.coerceAtMost(pageHeight.toFloat())
        return box
    }

    /**
     * After erasing, the bubble interior is near-uniform: grow the box outwards while the boundary
     * stays background-coloured, stopping at the outline or at a capped growth.
     */
    private fun growToBackground(page: Bitmap, box: RectF, siblings: List<RectF>): RectF {
        val background = sampleRing(page, box)
        val capX = box.width() * 0.45f
        val capY = box.height() * 0.30f
        var left = box.left
        var top = box.top
        var right = box.right
        var bottom = box.bottom
        val step = 2f

        fun near(color: Int): Boolean {
            val dr = (color shr 16 and 0xFF) - (background shr 16 and 0xFF)
            val dg = (color shr 8 and 0xFF) - (background shr 8 and 0xFF)
            val db = (color and 0xFF) - (background and 0xFF)
            return dr * dr + dg * dg + db * db < 28 * 28
        }

        fun free(left: Float, top: Float, right: Float, bottom: Float): Boolean {
            val probe = RectF(left, top, right, bottom)
            return siblings.none { RectF.intersects(it, probe) }
        }

        fun columnBackground(x: Int, from: Float, to: Float): Boolean =
            (0..4).all { i ->
                val y = (from + (to - from) * i / 4f).toInt().coerceIn(0, page.height - 1)
                near(page.getPixel(x.coerceIn(0, page.width - 1), y))
            }

        fun rowBackground(y: Int, from: Float, to: Float): Boolean =
            (0..4).all { i ->
                val x = (from + (to - from) * i / 4f).toInt().coerceIn(0, page.width - 1)
                near(page.getPixel(x, y.coerceIn(0, page.height - 1)))
            }

        while (left - step > 0 && box.left - left < capX &&
            free(left - step, top, left, bottom) && columnBackground((left - step).toInt(), top, bottom)
        ) left -= step
        while (right + step < page.width && right - box.right < capX &&
            free(right, top, right + step, bottom) && columnBackground((right + step).toInt(), top, bottom)
        ) right += step
        while (top - step > 0 && box.top - top < capY &&
            free(left, top - step, right, top) && rowBackground((top - step).toInt(), left, right)
        ) top -= step
        while (bottom + step < page.height && bottom - box.bottom < capY &&
            free(left, bottom, right, bottom + step) && rowBackground((bottom + step).toInt(), left, right)
        ) bottom += step
        return RectF(left + 2f, top + 2f, right - 2f, bottom - 2f)
    }

    /** Median colour of the box border ring — the bubble interior after erasing. */
    private fun sampleRing(page: Bitmap, box: RectF): Int {
        val samples = mutableListOf<Int>()
        val xs = (0..8).map { (box.left + box.width() * it / 8f).toInt().coerceIn(0, page.width - 1) }
        val ys = (0..8).map { (box.top + box.height() * it / 8f).toInt().coerceIn(0, page.height - 1) }
        for (y in listOf(ys.first(), ys.last())) {
            samples += page.getPixel(xs.first(), y)
            samples += page.getPixel(xs.last(), y)
        }
        for (x in listOf(xs.first(), xs.last())) {
            samples += page.getPixel(x, ys.first())
            samples += page.getPixel(x, ys.last())
        }
        fun channel(shift: Int): Int = samples.map { it shr shift and 0xFF }.sorted()[samples.size / 2]
        return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    private companion object {
        const val TAG = "MangaPipe"
        const val TILE_MAX_H = 2000
        const val TILE_OVERLAP = 200
        const val DEDUPE_PX = 40
    }
}
