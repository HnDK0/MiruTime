package dev.mirutime.manga

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import dev.mirutime.core.log.MiruLog
import li.joye.yakuyomi.engine.Detection
import li.joye.yakuyomi.engine.Grouping
import li.joye.yakuyomi.engine.PageInpainter
import li.joye.yakuyomi.engine.TextRegion
import li.joye.yakuyomi.engine.joinLines
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream

/**
 * One page through the vision stages: detect text lines, recognise them, group into bubbles,
 * erase the originals, and measure the box each translation will be lettered into.
 *
 * Erasing happens here (not at render time) because the mapped mask cannot survive a page being
 * dropped from memory. The output bitmap is [MangaPageVision.cleaned]; callers persist it and free it.
 */
class MangaPipeline(
    private val detector: PageDetector,
    private val ocr: OcrBackend,
    private val inpainter: PageInpainter,
    private val typesetter: MangaTypesetter,
    /** Debug A/B: when set, writes the page with the detected quads and the stroke mask here. */
    private val debugDumpDir: File? = null,
    /** Debug A/B: run this second detector on the same page and dump it too; output unchanged. */
    private val abDetector: PageDetector? = null,
) : Closeable {

    private var dumpIndex = 0

    suspend fun analyze(page: Bitmap): MangaPageVision {
        val tiles = tilesFor(page)
        if (tiles.size == 1) {
            val cleaned = page.copy(Bitmap.Config.ARGB_8888, true)
            val passes = pass(page, 0, cleaned)
            MiruLog.event(TAG, "page-analyzed", "tiles" to 1, "regions" to passes.size,
                "w" to page.width, "h" to page.height)
            if (passes.isEmpty()) return MangaPageVision(cleaned, emptyList(), page)
            return MangaPageVision(cleaned, letterBoxes(passes, page.width), page)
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
        if (deduped.isEmpty()) return MangaPageVision(cleaned, emptyList(), page)
        return MangaPageVision(cleaned, letterBoxes(deduped, page.width), page)
    }

    /** One detection/erase pass over [source]; boxes are lifted to page coordinates by [offsetY]. */
    private data class Pass(
        val box: RectF,
        val onArt: Boolean,
        val sourceText: String,
        /** Union of the erased line boxes in page coordinates, for restoring a failed bubble. */
        val erase: RectF,
    )

    private suspend fun pass(source: Bitmap, offsetY: Int, into: Bitmap): List<Pass> {
        var t = android.os.SystemClock.elapsedRealtime()
        val detection = detector.detect(source)
        MiruLog.event(TAG, "stage-time", "stage" to "detect", "ms" to (android.os.SystemClock.elapsedRealtime() - t))
        val dumpN = if (debugDumpDir != null) dumpIndex++ else -1
        if (dumpN >= 0) dumpDetection(source, detection, detector.name, dumpN)
        val ab = abDetector
        if (ab != null) {
            val abStart = android.os.SystemClock.elapsedRealtime()
            val alt = runCatching { ab.detect(source) }.onFailure {
                MiruLog.event(TAG, "detect-ab-failed", "error" to (it::class.simpleName ?: "?"))
            }.getOrNull()
            if (alt != null) {
                MiruLog.event(
                    TAG, "stage-time", "stage" to "detect-ab",
                    "ms" to (android.os.SystemClock.elapsedRealtime() - abStart),
                    "lines" to alt.lines.size,
                )
                if (dumpN >= 0) dumpDetection(source, alt, ab.name, dumpN)
                alt.textMask.recycle()
            }
        }
        if (detection.lines.isEmpty()) return emptyList()
        t = android.os.SystemClock.elapsedRealtime()
        ocr.recognize(source, detection.lines)
        MiruLog.event(
            TAG, "stage-time",
            "stage" to "ocr", "lines" to detection.lines.size,
            "ms" to (android.os.SystemClock.elapsedRealtime() - t),
        )
        // Only lines with recognized text may be erased. A detected but unread line (small, red
        // on dark art) must stay as the original text: erasing it and translating only the rest
        // silently deleted the bottom half of a monologue earlier. Punctuation-only reads ("…",
        // "!!") are detector noise on art, not text: erasing them punches holes in the page.
        val regions = Grouping.group(detection.lines).mapNotNull { region ->
            val recognized = region.lines.filter { it.text.isNotBlank() && hasTranslatableText(it.text) }
            if (recognized.isEmpty()) {
                null
            } else {
                TextRegion(
                    lines = recognized,
                    direction = region.direction,
                    angle = region.angle,
                    cx = region.cx,
                    cy = region.cy,
                    boxW = region.boxW,
                    boxH = region.boxH,
                )
            }
        }.filter { joinedText(it).isNotBlank() }
        if (regions.isEmpty()) return emptyList()
        val candidate = mergeBubbles(regions.associateWith { rawBox(it) })
            .mapValues { (_, box) -> expand(box, source.width, source.height) }
            .filterValues { MangaTypo.capacityChars(it.width(), it.height(), source.width) >= MangaTypo.MIN_CAPACITY }
        if (candidate.isEmpty()) return emptyList()
        t = android.os.SystemClock.elapsedRealtime()
        val cleanedTile = inpainter.inpaint(source, candidate.keys.flatMap { it.regions }, detection.textMask)
        MiruLog.event(TAG, "stage-time", "stage" to "erase", "ms" to (android.os.SystemClock.elapsedRealtime() - t))
        try {
            if (cleanedTile !== into) {
                Canvas(into).drawBitmap(cleanedTile, 0f, 0f, null)
            }
        } finally {
            if (cleanedTile !== into) cleanedTile.recycle()
        }
        return candidate.map { (region, box) ->
            val erase = RectF()
            for (r in region.regions) {
                if (erase.isEmpty) {
                    erase.set(r.x0, r.y0 + offsetY, r.x1, r.y1 + offsetY)
                } else {
                    erase.union(r.x0, r.y0 + offsetY, r.x1, r.y1 + offsetY)
                }
            }
            // A white caption often has a wide clean area around a narrow vertical column. When the
            // inpainter found no inscribed rect, the erased text area is the next best lettering
            // box: it is already background, and it is wider than the column.
            val tight = Edges(box.left, box.top + offsetY, box.right, box.bottom + offsetY)
            val fallback = if (!region.onArt && erase.width() > tight.width && !erase.isEmpty) {
                Edges(erase.left, erase.top, erase.right, erase.bottom)
            } else {
                tight
            }
            // The inpainter already inscribed rectangles inside each clean bubble while erasing;
            // they are bounded by the outline, not by colour, so they never cross it or a neighbour.
            val inscribed = region.regions.flatMap { r ->
                r.layoutBoxes.map { Edges(it[0], it[1] + offsetY, it[2], it[3] + offsetY) }
            }
            val chosen = chooseLetteringBox(inscribed, if (region.onArt) {
                onArtBox(
                    fallback,
                    pageLeft = 0f,
                    pageTop = offsetY.toFloat(),
                    pageRight = source.width.toFloat(),
                    pageBottom = (offsetY + source.height).toFloat(),
                )
            } else {
                fallback
            })
            Pass(
                box = RectF(chosen.left, chosen.top, chosen.right, chosen.bottom),
                onArt = region.onArt,
                sourceText = region.sourceText,
                erase = erase,
            )
        }
    }

    /**
     * Overlapping tiles see the same bubble twice. Centers are not enough: an OCR pass may
     * recognize only the top two lines and a later tile the whole block, leaving two overlapping
     * boxes whose centers are >40 px apart. Merge when the boxes overlap and one recognized text
     * contains the other, keeping the longer (full) text.
     */
    private fun dedupe(passes: List<Pass>): List<Pass> {
        val kept = mutableListOf<Pass>()
        for (pass in passes) {
            val index = kept.indexOfFirst { other ->
                val overlapW = minOf(other.box.right, pass.box.right) - maxOf(other.box.left, pass.box.left)
                val overlapH = minOf(other.box.bottom, pass.box.bottom) - maxOf(other.box.top, pass.box.top)
                val intersection = if (overlapW > 0f && overlapH > 0f) overlapW * overlapH else 0f
                val smaller = minOf(
                    other.box.width() * other.box.height(),
                    pass.box.width() * pass.box.height(),
                )
                val share = if (smaller > 0f) intersection / smaller else 0f
                val textRelated = other.sourceText.contains(pass.sourceText) ||
                    pass.sourceText.contains(other.sourceText)
                // Same box seen by two overlapping tiles, or the same block where one pass read
                // only part of it. Distinct neighbours must not merge: their pixels were already
                // erased in their own tile and the dropped pass would leave a hole with no text.
                share >= 0.7f || (share >= 0.4f && textRelated)
            }
            if (index < 0) {
                kept += pass
            } else if (pass.sourceText.length > kept[index].sourceText.length) {
                kept[index] = pass
            }
        }
        return kept
    }

    private fun letterBoxes(passes: List<Pass>, pageWidth: Int): List<MangaBubble> {
        val boxes = disjointBoxes(passes.map { Edges(it.box.left, it.box.top, it.box.right, it.box.bottom) })
        return passes.mapIndexed { index, pass ->
            val box = boxes[index]
            MangaBubble(
                id = "b$index",
                box = RectF(box.left, box.top, box.right, box.bottom),
                eraseBox = pass.erase,
                onArt = pass.onArt,
                sourceText = pass.sourceText,
                maxChars = MangaTypo.capacityChars(box.width, box.height, pageWidth),
            )
        }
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

    /**
     * Letters usable translations onto the cleaned page. A bubble with no usable translation is
     * restored from the original page (same box) instead of leaving an erased hole — a black-page
     * bubble with OCR garbage must show its original line, not disappear. Null means nothing on the
     * page could be translated, so the reader keeps the source page untouched.
     */
    fun render(vision: MangaPageVision, translations: Map<String, String>): Bitmap? {
        val source = vision.source
        var restored = 0
        val lettered = vision.bubbles.mapNotNull { bubble ->
            val text = translations[bubble.id]?.trim().orEmpty()
            if (isUsableTranslation(bubble.sourceText, text)) {
                bubble.copy(translatedText = text)
            } else {
                if (source != null) {
                    restore(vision.cleaned, source, bubble.eraseBox)
                    restored++
                }
                null
            }
        }
        if (restored > 0) MiruLog.event(TAG, "render-restore", "bubbles" to restored)
        if (lettered.isEmpty()) {
            MiruLog.event(TAG, "render-skip", "reason" to "no-usable-translation")
            return null
        }
        MiruLog.event(TAG, "render", "bubbles" to lettered.size, "of" to vision.bubbles.size)
        return typesetter.render(vision.cleaned, lettered)
    }

    /** Copies the original pixels of [box] back over the erased page. */
    private fun restore(dest: Bitmap, source: Bitmap, box: RectF) {
        val left = box.left.toInt().coerceIn(0, dest.width - 1)
        val top = box.top.toInt().coerceIn(0, dest.height - 1)
        val right = box.right.toInt().coerceIn(left + 1, dest.width)
        val bottom = box.bottom.toInt().coerceIn(top + 1, dest.height)
        val rect = android.graphics.Rect(left, top, right, bottom)
        Canvas(dest).drawBitmap(source, rect, rect, null)
    }

    /** Debug A/B dump: quads over the page, the stroke mask, and the quads as text. */
    private fun dumpDetection(source: Bitmap, detection: Detection, name: String, n: Int) {
        val dir = debugDumpDir ?: return
        runCatching {
            dir.mkdirs()
            val overlay = source.copy(Bitmap.Config.ARGB_8888, true)
            try {
                val canvas = Canvas(overlay)
                val paint = Paint().apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 3f
                    color = Color.RED
                }
                for (line in detection.lines) {
                    val q = line.quad
                    if (q.size < 3) continue
                    val path = Path().apply {
                        moveTo(q[0].x, q[0].y)
                        for (i in 1 until q.size) lineTo(q[i].x, q[i].y)
                        close()
                    }
                    canvas.drawPath(path, paint)
                }
                FileOutputStream(File(dir, "det-$name-$n.png")).use {
                    overlay.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            } finally {
                overlay.recycle()
            }
            FileOutputStream(File(dir, "mask-$name-$n.png")).use {
                detection.textMask.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            File(dir, "lines-$name-$n.txt").writeText(
                detection.lines.joinToString("\n") { line ->
                    line.quad.joinToString(" ") { "${it.x},${it.y}" } + " score=${line.score}"
                },
            )
        }.onFailure {
            MiruLog.event(TAG, "dump-failed", "error" to (it::class.simpleName ?: "?"))
        }
    }

    override fun close() {
        runCatching { detector.close() }
        runCatching { abDetector?.close() }
        runCatching { ocr.close() }
        runCatching { inpainter.close() }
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
            joinLines(
                regions.flatMap { it.lines }
                    .sortedBy { it.quad.minOf { p -> p.y } }
                    .map { it.text }
            )
        }
        val onArt: Boolean get() = regions.any { it.onArt }
    }

    /**
     * Lines of one region are separate detections; joining them needs the script's own rule.
     * Latin words are separated by a space, CJK runs are not — otherwise "TEARING INTO" arrives
     * as "TEARINGINTO" and the translator sees a non-word.
     */
    private fun joinedText(region: TextRegion): String = joinLines(region.lines.map { it.text })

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

    /** Rect-free box used by the testable lettering-box choice. */
    data class Edges(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val centerX: Float get() = (left + right) / 2f
        val centerY: Float get() = (top + bottom) / 2f
    }

    internal companion object {
        /** Punctuation-only reads ("…", "!!") are detector noise on art, not text to erase. */
        internal fun hasTranslatableText(text: String): Boolean = text.any { it.isLetterOrDigit() }

        /** Blank, bare numbers and unchanged source text are not worth lettering over. */
        internal fun isUsableTranslation(source: String, translated: String): Boolean {
            if (translated.isBlank()) return false
            if (translated.all { it.isDigit() }) return false
            return !translated.equals(source, ignoreCase = true)
        }

        const val TAG = "MangaPipe"
        const val TILE_MAX_H = 2000
        const val TILE_OVERLAP = 200
        const val ON_ART_GROW = 1.6f

        /**
         * Picks the lettering box from the rectangles the inpainter inscribed inside the bubble
         * (flood-fill bounded by the outline, so it never crosses the bubble or a neighbour).
         * Falls back to the expanded text box when the bubble had no clean background (on-art).
         */
        fun chooseLetteringBox(candidates: List<Edges>, fallback: Edges): Edges {
            val cx = (fallback.left + fallback.right) / 2f
            val cy = (fallback.top + fallback.bottom) / 2f
            fun holdsCenter(e: Edges) = e.left < cx && cx < e.right && e.top < cy && cy < e.bottom
            val fallbackArea = fallback.width * fallback.height
            // A candidate smaller than the fallback (the erased text block) would throw away room
            // the caption already has: the old code picked a 36 px column inside a 93 px strip.
            fun worth(e: Edges) = e.width * e.height >= fallbackArea * 0.7f
            candidates.filter { holdsCenter(it) && worth(it) }
                .maxByOrNull { it.width * it.height }?.let { return it }
            // No inscribed rect holds the text: the erased block is the safe, wide fallback.
            return fallback
        }

        /**
         * Text over art has no inscribed rect (no clean background to flood-fill), so it keeps the
         * expanded source box and letters small. Grow it around its centre instead; the page bounds
         * clamp it and [disjointBoxes] keeps it off a neighbour.
         */
        fun onArtBox(e: Edges, pageLeft: Float, pageTop: Float, pageRight: Float, pageBottom: Float): Edges {
            val halfW = e.width * ON_ART_GROW / 2f
            val halfH = e.height * ON_ART_GROW / 2f
            return Edges(
                (e.centerX - halfW).coerceAtLeast(pageLeft),
                (e.centerY - halfH).coerceAtLeast(pageTop),
                (e.centerX + halfW).coerceAtMost(pageRight),
                (e.centerY + halfH).coerceAtMost(pageBottom),
            )
        }

        /**
         * White bubbles that touch share one flood-filled background, so an inscribed rect can span
         * two of them. Split any overlapping pair at the midpoint of the smaller overlap axis, so two
         * translations can never be lettered on top of each other. Runs a few rounds because a split
         * can create a new pair overlap.
         */
        fun disjointBoxes(boxes: List<Edges>): List<Edges> {
            val out = boxes.toMutableList()
            repeat(4) {
                var changed = false
                for (i in out.indices) {
                    for (j in i + 1 until out.size) {
                        val a = out[i]
                        val b = out[j]
                        val ox = minOf(a.right, b.right) - maxOf(a.left, b.left)
                        val oy = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
                        if (ox <= 0.5f || oy <= 0.5f) continue
                        changed = true
                        if (ox <= oy) {
                            val mid = (maxOf(a.left, b.left) + minOf(a.right, b.right)) / 2f
                            if (a.centerX <= b.centerX) {
                                out[i] = a.copy(right = minOf(a.right, mid))
                                out[j] = b.copy(left = maxOf(b.left, mid))
                            } else {
                                out[i] = a.copy(left = maxOf(a.left, mid))
                                out[j] = b.copy(right = minOf(b.right, mid))
                            }
                        } else {
                            val mid = (maxOf(a.top, b.top) + minOf(a.bottom, b.bottom)) / 2f
                            if (a.centerY <= b.centerY) {
                                out[i] = a.copy(bottom = minOf(a.bottom, mid))
                                out[j] = b.copy(top = maxOf(b.top, mid))
                            } else {
                                out[i] = a.copy(top = maxOf(a.top, mid))
                                out[j] = b.copy(bottom = minOf(b.bottom, mid))
                            }
                        }
                    }
                }
                if (!changed) return out
            }
            return out
        }
    }

    }
