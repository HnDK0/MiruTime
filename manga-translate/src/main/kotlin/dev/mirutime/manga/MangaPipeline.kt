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
import li.joye.yakuyomi.engine.PreparedErase
import li.joye.yakuyomi.engine.TextLine
import li.joye.yakuyomi.engine.TextRegion
import li.joye.yakuyomi.engine.joinLines
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.text.Normalizer
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Intermediate result after detect + OCR + fast CPU bubble erase: geometry and [MangaBubble.maxChars]
 * are final, while [aotTasks] hold optional AOT-GAN work on art regions that can run concurrently
 * with network translation.
 */
class MangaPreparedPage internal constructor(
    val page: Bitmap,
    val cleaned: Bitmap,
    val bubbles: List<MangaBubble>,
    internal val aotTasks: List<MangaPipeline.TileAotTask> = emptyList(),
) : Closeable {
    val hasAot: Boolean get() = aotTasks.isNotEmpty()
    private var closed = false

    override fun close() {
        if (closed) return
        closed = true
        for (task in aotTasks) task.recycleOwned()
    }
}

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
    /** Source language tag (e.g. "ja", "zh", "ko", "en"), used for RTL/LTR reading order. */
    private val sourceLang: String? = null,
    /** Debug A/B: when set, writes the page with the detected quads and the stroke mask here. */
    private val debugDumpDir: File? = null,
    /** Debug A/B: run this second detector on the same page and dump it too; output unchanged. */
    private val abDetector: PageDetector? = null,
) : Closeable {

    internal class TileAotTask(
        val crop: Bitmap,
        val prepared: PreparedErase,
        val textMask: Bitmap,
        val offsetY: Int,
        val ownsCropAndCleaned: Boolean,
    ) {
        private var recycled = false
        fun recycleOwned() {
            if (recycled) return
            recycled = true
            textMask.recycle()
            if (ownsCropAndCleaned) {
                if (prepared.cleaned !== crop) prepared.cleaned.recycle()
                crop.recycle()
            }
        }
    }

    private var dumpIndex = 0

    suspend fun analyze(page: Bitmap): MangaPageVision {
        val prepared = prepare(page)
        return try {
            finishAot(prepared)
        } finally {
            prepared.close()
        }
    }

    /**
     * Runs detect + OCR + fast CPU bubble erase so [MangaPreparedPage.bubbles] (and [MangaBubble.maxChars])
     * are ready before translation starts. AOT-GAN for art regions is deferred to [finishAot].
     */
    suspend fun prepare(page: Bitmap): MangaPreparedPage {
        val tiles = tilesFor(page)
        if (tiles.size == 1) {
            val result = passPrepare(page, 0, ownsCrop = false, tileIndex = 0)
            MiruLog.event(
                TAG, "page-analyzed", "tiles" to 1, "regions" to result.passes.size,
                "w" to page.width, "h" to page.height, "aot" to (result.aotTask != null),
            )
            if (result.passes.isEmpty()) {
                result.aotTask?.recycleOwned()
                if (result.cleaned !== page) result.cleaned.recycle()
                return MangaPreparedPage(page, page, emptyList(), emptyList())
            }
            val bubbles = orderedLetterBoxes(result.passes, page.width, page.height)
            val tasks = listOfNotNull(result.aotTask)
            return MangaPreparedPage(page, result.cleaned, bubbles, tasks)
        }

        // Webtoon strips: a 800×10 000 page downscaled to the detector's 1024-long-side input would
        // be 82 px wide, unreadable. Cut it into tiles (preferably along empty panel gutters), translate
        // each, and paste the erased result back into one page bitmap; bubble boxes are lifted to page coordinates.
        val gutterCuts = (0 until tiles.size - 1).count { i -> tiles[i].second == tiles[i + 1].first }
        MiruLog.event(TAG, "tiles-planned", "tiles" to tiles.size, "gutterCuts" to gutterCuts)
        val cleaned = page.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(cleaned)
        val passes = mutableListOf<Pass>()
        val aotTasks = mutableListOf<TileAotTask>()
        tiles.forEachIndexed { tileIndex, tile ->
            val crop = Bitmap.createBitmap(page, 0, tile.first, page.width, tile.second - tile.first)
            var keepCropForAot = false
            try {
                val res = passPrepare(crop, tile.first, ownsCrop = true, tileIndex = tileIndex)
                passes += res.passes
                if (res.passes.isNotEmpty() || res.cleaned !== crop) {
                    canvas.drawBitmap(res.cleaned, 0f, tile.first.toFloat(), null)
                }
                if (res.aotTask != null) {
                    aotTasks += res.aotTask
                    keepCropForAot = true
                } else {
                    if (res.cleaned !== crop) res.cleaned.recycle()
                }
            } finally {
                if (!keepCropForAot) crop.recycle()
            }
        }
        val deduped = dedupe(passes)
        MiruLog.event(
            TAG, "page-analyzed", "tiles" to tiles.size, "regions" to deduped.size,
            "w" to page.width, "h" to page.height, "aotTiles" to aotTasks.size,
        )
        if (deduped.isEmpty()) {
            aotTasks.forEach { it.recycleOwned() }
            return MangaPreparedPage(page, cleaned, emptyList(), emptyList())
        }
        val bubbles = orderedLetterBoxes(deduped, page.width, page.height)
        return MangaPreparedPage(page, cleaned, bubbles, aotTasks)
    }

    /** Executes deferred AOT-GAN tasks on [prepared], compositing results into [MangaPreparedPage.cleaned]. */
    suspend fun finishAot(prepared: MangaPreparedPage): MangaPageVision {
        if (prepared.aotTasks.isEmpty()) {
            return MangaPageVision(prepared.cleaned, prepared.bubbles, prepared.page)
        }
        val canvas = if (prepared.aotTasks.any { it.ownsCropAndCleaned }) Canvas(prepared.cleaned) else null
        try {
            val t = android.os.SystemClock.elapsedRealtime()
            val srcRect = android.graphics.Rect()
            val dstRect = android.graphics.RectF()
            for (task in prepared.aotTasks) {
                inpainter.finishAotErase(task.crop, task.prepared, task.textMask)
                if (task.ownsCropAndCleaned && canvas != null) {
                    // Composite only each busy art region (+28px pad covering bboxPad + dilate radius)
                    // so an adjacent tile's overlap band never overwrites already-erased clean bubbles.
                    val pad = AOT_COMPOSITE_PAD
                    for (r in task.prepared.busy) {
                        val b = regionEraseBox(r)
                        val sx0 = (b.left - pad).toInt().coerceIn(0, task.prepared.cleaned.width)
                        val sy0 = (b.top - pad).toInt().coerceIn(0, task.prepared.cleaned.height)
                        val sx1 = (b.right + pad).roundToInt().coerceIn(sx0, task.prepared.cleaned.width)
                        val sy1 = (b.bottom + pad).roundToInt().coerceIn(sy0, task.prepared.cleaned.height)
                        if (sx1 <= sx0 || sy1 <= sy0) continue
                        srcRect.set(sx0, sy0, sx1, sy1)
                        dstRect.set(
                            sx0.toFloat(),
                            sy0.toFloat() + task.offsetY,
                            sx1.toFloat(),
                            sy1.toFloat() + task.offsetY,
                        )
                        canvas.drawBitmap(task.prepared.cleaned, srcRect, dstRect, null)
                    }
                }
            }
            MiruLog.event(
                TAG, "stage-time", "stage" to "erase-aot",
                "tiles" to prepared.aotTasks.size,
                "ms" to (android.os.SystemClock.elapsedRealtime() - t),
            )
            return MangaPageVision(prepared.cleaned, prepared.bubbles, prepared.page)
        } finally {
            prepared.close()
        }
    }

    /** One detection/erase pass over [source]; boxes are lifted to page coordinates by [offsetY]. */
    private data class Pass(
        val box: RectF,
        val onArt: Boolean,
        val sourceText: String,
        /** Union of the erased line boxes in page coordinates, for restoring a failed bubble. */
        val erase: RectF,
        val vertical: Boolean,
        val angle: Float = 0f,
        val tileIndex: Int = 0,
    )

    private class PassResult(
        val passes: List<Pass>,
        val cleaned: Bitmap,
        val aotTask: TileAotTask?,
    )

    private suspend fun passPrepare(
        source: Bitmap,
        offsetY: Int,
        ownsCrop: Boolean,
        tileIndex: Int,
    ): PassResult {
        var t = android.os.SystemClock.elapsedRealtime()
        val detection = detector.detect(source)
        MiruLog.event(TAG, "stage-time", "stage" to "detect", "ms" to (android.os.SystemClock.elapsedRealtime() - t))
        var maskOwnedByTask = false
        try {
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
            if (detection.lines.isEmpty()) return PassResult(emptyList(), source, null)
            t = android.os.SystemClock.elapsedRealtime()
            ocr.recognize(source, detection.lines)
            MiruLog.event(
                TAG, "stage-time",
                "stage" to "ocr", "lines" to detection.lines.size,
                "ms" to (android.os.SystemClock.elapsedRealtime() - t),
            )
            // Only lines with recognized text may be erased. A detected but unread line (small, red
            // on dark art) must stay as the original text: erasing it and translating only the rest
            // silently deleted the bottom half of a monologue earlier. Punctuation/number-only reads
            // ("…", "!!", "7") are detector noise or page numbers, not text to erase.
            val recognizedLines = detection.lines.filter { it.text.isNotBlank() && hasTranslatableText(it.text) }
            if (recognizedLines.isEmpty()) return PassResult(emptyList(), source, null)

            val w = source.width
            val h = source.height
            val pagePx = IntArray(w * h)
            source.getPixels(pagePx, 0, w, 0, 0, w, h)
            val lumAt: (Int, Int) -> Int = { x, y ->
                val p = pagePx[y * w + x]
                (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
            }

            val furigana = partitionFuriganaLines(recognizedLines, w, sourceLang) { a, b ->
                hasDarkBarrier(a, b, w, h, lumAt)
            }
            val furiganaSet = Collections.newSetFromMap(IdentityHashMap<TextLine, Boolean>()).apply {
                addAll(furigana.excludedLines)
            }
            val groupingInput = detection.lines.filter { it !in furiganaSet }
            val regions = Grouping.group(groupingInput) { a, b ->
                !hasDarkBarrier(lineBounds(a), lineBounds(b), w, h, lumAt)
            }.mapNotNull { region ->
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
                    ).apply {
                        rubyLines = recognized.flatMap { furigana.hostAttachments[it].orEmpty() }
                    }
                }
            }.filter { joinedText(it).isNotBlank() }
            if (regions.isEmpty()) {
                if (furigana.excludedLines.isNotEmpty()) {
                    MiruLog.event(TAG, "filter-drop", "furigana" to furigana.excludedLines.size, "giantSfx" to 0, "openSfx" to 0)
                }
                return PassResult(emptyList(), source, null)
            }

            val (giantRegions, nonGiantRegions) = regions.partition {
                val effectiveShortSide = maxOf(it.lineHeight, minOf(it.x1 - it.x0, it.y1 - it.y0))
                val text = joinedText(it)
                isGiantSparseSfx(text, effectiveShortSide, w) ||
                    isWatermarkNoise(text) ||
                    isForeignScriptSfx(text, sourceLang)
            }
            val stage1Dropped = giantRegions.size
            if (nonGiantRegions.isEmpty()) {
                MiruLog.event(
                    TAG, "filter-drop",
                    "furigana" to furigana.excludedLines.size,
                    "giantSfx" to stage1Dropped,
                    "openSfx" to 0,
                )
                return PassResult(emptyList(), source, null)
            }

            val candidate = mergeBubbles(
                nonGiantRegions.associateWith { rawBox(it) },
                pageW = w,
                pageH = h,
                lumAt = lumAt,
            )
                .mapValues { (_, box) -> expand(box, w, h) }
                .filterValues { MangaTypo.capacityChars(it.width(), it.height(), w) >= MangaTypo.MIN_CAPACITY }
            if (candidate.isEmpty()) {
                if (furigana.excludedLines.isNotEmpty() || stage1Dropped > 0) {
                    MiruLog.event(
                        TAG, "filter-drop",
                        "furigana" to furigana.excludedLines.size,
                        "giantSfx" to stage1Dropped,
                        "openSfx" to 0,
                    )
                }
                return PassResult(emptyList(), source, null)
            }

            t = android.os.SystemClock.elapsedRealtime()
            val prepared = inpainter.prepareFlatErase(source, candidate.keys.flatMap { it.regions }, detection.textMask)
            MiruLog.event(
                TAG, "stage-time", "stage" to "erase-flat",
                "busy" to prepared.busy.size,
                "ms" to (android.os.SystemClock.elapsedRealtime() - t),
            )

            val keptCandidate = LinkedHashMap<MergedRegion, RectF>()
            val droppedOpenSfx = mutableListOf<MergedRegion>()
            for ((mr, rect) in candidate) {
                val shortSidePx = mr.regions.maxOfOrNull {
                    maxOf(it.lineHeight, minOf(it.x1 - it.x0, it.y1 - it.y0))
                } ?: 0f
                if (isOpenArtSfxNoise(mr.sourceText, mr.onArt, mr.inClosedBubble, sourceLang, shortSidePx, w)) {
                    droppedOpenSfx += mr
                } else {
                    keptCandidate[mr] = rect
                }
            }
            if (furigana.excludedLines.isNotEmpty() || stage1Dropped > 0 || droppedOpenSfx.isNotEmpty()) {
                MiruLog.event(
                    TAG, "filter-drop",
                    "furigana" to furigana.excludedLines.size,
                    "giantSfx" to stage1Dropped,
                    "openSfx" to droppedOpenSfx.size,
                )
            }
            if (keptCandidate.isEmpty()) {
                if (prepared.cleaned !== source) prepared.cleaned.recycle()
                return PassResult(emptyList(), source, null)
            }

            val remainingBusy = if (droppedOpenSfx.isEmpty()) {
                prepared.busy
            } else {
                val keptRegions = keptCandidate.keys.flatMap { it.regions }
                val keptSet = Collections.newSetFromMap(IdentityHashMap<TextRegion, Boolean>()).apply {
                    addAll(keptRegions)
                }
                for (mr in droppedOpenSfx) {
                    for (r in mr.regions) {
                        if (!r.onArt) {
                            restoreRegionPatch(prepared.cleaned, source, r, keptRegions)
                        }
                    }
                }
                prepared.busy.filter { it in keptSet }
            }
            val effectivePrepared = if (remainingBusy === prepared.busy) {
                prepared
            } else {
                PreparedErase(prepared.cleaned, remainingBusy)
            }

            val passes = keptCandidate.map { (region, box) ->
                val erase = RectF()
                for (r in region.regions) {
                    val rb = regionEraseBox(r)
                    if (erase.isEmpty) {
                        erase.set(rb.left, rb.top + offsetY, rb.right, rb.bottom + offsetY)
                    } else {
                        erase.union(rb.left, rb.top + offsetY, rb.right, rb.bottom + offsetY)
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
                    vertical = region.verticalLines,
                    angle = region.angle,
                    tileIndex = tileIndex,
                )
            }
            val aotTask = if (effectivePrepared.busy.isNotEmpty()) {
                maskOwnedByTask = true
                TileAotTask(source, effectivePrepared, detection.textMask, offsetY, ownsCropAndCleaned = ownsCrop)
            } else {
                null
            }
            return PassResult(passes, effectivePrepared.cleaned, aotTask)
        } finally {
            if (!maskOwnedByTask) detection.textMask.recycle()
        }
    }

    /**
     * Overlapping tiles see the same bubble twice. Only merge passes across DIFFERENT tiles:
     * two distinct neighbouring bubbles in the same tile were already flat-erased and must never
     * drop one another into a blank white hole.
     */
    private fun dedupe(passes: List<Pass>): List<Pass> {
        if (passes.size <= 1) return passes
        val keptIndices = dedupeTilePasses(
            passes.map { pass ->
                TilePass(
                    Edges(pass.box.left, pass.box.top, pass.box.right, pass.box.bottom),
                    pass.sourceText,
                    pass.tileIndex,
                )
            },
        )
        return keptIndices.map { passes[it] }
    }

    private fun orderedLetterBoxes(passes: List<Pass>, pageWidth: Int, pageHeight: Int): List<MangaBubble> {
        val majorityVertical = passes.count { it.vertical } * 2 >= passes.size
        val order = sortReadingOrderIndices(
            boxes = passes.map { Edges(it.box.left, it.box.top, it.box.right, it.box.bottom) },
            pageWidth = pageWidth,
            pageHeight = pageHeight,
            sourceLang = sourceLang,
            majorityVertical = majorityVertical,
        )
        val orderedPasses = order.map { passes[it] }
        return letterBoxes(orderedPasses, pageWidth)
    }

    private fun letterBoxes(passes: List<Pass>, pageWidth: Int): List<MangaBubble> {
        val boxes = disjointBoxes(
            boxes = passes.map { Edges(it.box.left, it.box.top, it.box.right, it.box.bottom) },
            anchors = passes.map { Edges(it.erase.left, it.erase.top, it.erase.right, it.erase.bottom) },
        )
        return passes.mapIndexed { index, pass ->
            val box = boxes[index]
            MangaBubble(
                id = "b$index",
                box = RectF(box.left, box.top, box.right, box.bottom),
                eraseBox = pass.erase,
                onArt = pass.onArt,
                sourceText = pass.sourceText,
                maxChars = MangaTypo.capacityChars(box.width, box.height, pageWidth),
                angle = pass.angle,
            )
        }
    }

    /** Half-open [start, end) ranges covering the page; prefers panel gutters and keeps full manga pages whole. */
    private fun tilesFor(page: Bitmap): List<Pair<Int, Int>> {
        val maxSingleH = maxOf(TILE_MAX_H, (page.width * 2.2f).toInt())
        if (page.height <= maxSingleH) return listOf(0 to page.height)
        val row = IntArray(page.width)
        val step = maxOf(1, page.width / 64)
        return gutterTileRanges(page.width, page.height) { y ->
            page.getPixels(row, 0, page.width, 0, y, page.width, 1)
            var minR = 255
            var maxR = 0
            var minG = 255
            var maxG = 0
            var minB = 255
            var maxB = 0
            var x = 0
            while (x < row.size) {
                val px = row[x]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                if (r < minR) minR = r; if (r > maxR) maxR = r
                if (g < minG) minG = g; if (g > maxG) maxG = g
                if (b < minB) minB = b; if (b > maxB) maxB = b
                x += step
            }
            maxOf(maxR - minR, maxG - minG, maxB - minB) <= 18
        }
    }

    /**
     * Letters usable translations onto the cleaned page. A bubble with no usable translation is
     * restored from the original page (with padding to clear any AOT-GAN blur halo while protecting
     * neighbouring kept bubbles) instead of leaving an erased hole. Null means nothing on the page
     * could be translated, so the reader keeps the source page untouched.
     */
    fun render(vision: MangaPageVision, translations: Map<String, String>): Bitmap? {
        val source = vision.source
        val lettered = mutableListOf<MangaBubble>()
        val failed = mutableListOf<MangaBubble>()
        for (bubble in vision.bubbles) {
            val text = translations[bubble.id]?.trim().orEmpty()
            if (isUsableTranslation(bubble.sourceText, text)) {
                lettered += bubble.copy(translatedText = text)
            } else {
                failed += bubble
            }
        }
        if (lettered.isEmpty()) {
            MiruLog.event(TAG, "render-skip", "reason" to "no-usable-translation")
            return null
        }
        var restored = 0
        if (source != null && failed.isNotEmpty()) {
            val w = vision.cleaned.width
            val h = vision.cleaned.height
            for (bubble in failed) {
                val pad = if (bubble.onArt) AOT_COMPOSITE_PAD.roundToInt() + 4 else 12
                val rx0 = (bubble.eraseBox.left.toInt() - pad).coerceIn(0, w)
                val ry0 = (bubble.eraseBox.top.toInt() - pad).coerceIn(0, h)
                val rx1 = (bubble.eraseBox.right.roundToInt() + pad).coerceIn(rx0, w)
                val ry1 = (bubble.eraseBox.bottom.roundToInt() + pad).coerceIn(ry0, h)
                val kExt = 6
                val protectedBounds = lettered.mapNotNull { kb ->
                    val kx0 = (kb.eraseBox.left.toInt() - kExt).coerceIn(rx0, rx1)
                    val ky0 = (kb.eraseBox.top.toInt() - kExt).coerceIn(ry0, ry1)
                    val kx1 = (kb.eraseBox.right.roundToInt() + kExt).coerceIn(kx0, rx1)
                    val ky1 = (kb.eraseBox.bottom.roundToInt() + kExt).coerceIn(ky0, ry1)
                    if (kx1 > kx0 && ky1 > ky0) intArrayOf(kx0, ky0, kx1, ky1) else null
                }
                restorePatchExcluding(vision.cleaned, source, rx0, ry0, rx1, ry1, protectedBounds)
                restored++
            }
        }
        if (restored > 0) MiruLog.event(TAG, "render-restore", "bubbles" to restored)
        MiruLog.event(TAG, "render", "bubbles" to lettered.size, "of" to vision.bubbles.size)
        return typesetter.render(vision.cleaned, lettered)
    }

    /** Copies original pixels back for a Stage-2-dropped flat region without touching flat kept regions. */
    private fun restoreRegionPatch(
        dest: Bitmap,
        source: Bitmap,
        region: TextRegion,
        keptRegions: List<TextRegion>,
    ) {
        val w = dest.width
        val h = dest.height
        val rb = regionEraseBox(region)
        val ext = (region.lineHeight.coerceAtLeast(8f) * 0.9f + 6f).roundToInt().coerceAtLeast(20)
        val rx0 = (rb.left.toInt() - ext).coerceIn(0, w)
        val ry0 = (rb.top.toInt() - ext).coerceIn(0, h)
        val rx1 = (rb.right.roundToInt() + ext).coerceIn(rx0, w)
        val ry1 = (rb.bottom.roundToInt() + ext).coerceIn(ry0, h)
        if (rx1 <= rx0 || ry1 <= ry0) return

        // Only protect kept flat regions whose painted interiors sit in prepared.cleaned;
        // on-art kept regions have not been AOT-inpainted yet and would otherwise keep flat smears.
        val protectedBounds = keptRegions.mapNotNull { kr ->
            if (kr.onArt) return@mapNotNull null
            val kb = regionEraseBox(kr)
            val kExt = (kr.lineHeight.coerceAtLeast(8f) * 0.15f + 4f).roundToInt().coerceAtLeast(6)
            val kx0 = (kb.left.toInt() - kExt).coerceIn(rx0, rx1)
            val ky0 = (kb.top.toInt() - kExt).coerceIn(ry0, ry1)
            val kx1 = (kb.right.roundToInt() + kExt).coerceIn(kx0, rx1)
            val ky1 = (kb.bottom.roundToInt() + kExt).coerceIn(ky0, ry1)
            if (kx1 > kx0 && ky1 > ky0) intArrayOf(kx0, ky0, kx1, ky1) else null
        }
        restorePatchExcluding(dest, source, rx0, ry0, rx1, ry1, protectedBounds)
    }

    private fun restorePatchExcluding(
        dest: Bitmap,
        source: Bitmap,
        rx0: Int,
        ry0: Int,
        rx1: Int,
        ry1: Int,
        protectedBounds: List<IntArray>,
    ) {
        val pw = rx1 - rx0
        val ph = ry1 - ry0
        if (pw <= 0 || ph <= 0) return
        if (protectedBounds.isEmpty()) {
            val rect = android.graphics.Rect(rx0, ry0, rx1, ry1)
            Canvas(dest).drawBitmap(source, rect, rect, null)
            return
        }
        val srcPx = IntArray(pw * ph)
        val dstPx = IntArray(pw * ph)
        source.getPixels(srcPx, 0, pw, rx0, ry0, pw, ph)
        dest.getPixels(dstPx, 0, pw, rx0, ry0, pw, ph)
        for (py in 0 until ph) {
            val gy = ry0 + py
            val row = py * pw
            for (px in 0 until pw) {
                val gx = rx0 + px
                var keepProtected = false
                for (kb in protectedBounds) {
                    if (gx in kb[0] until kb[2] && gy in kb[1] until kb[3]) {
                        keepProtected = true
                        break
                    }
                }
                if (!keepProtected) {
                    dstPx[row + px] = srcPx[row + px]
                }
            }
        }
        dest.setPixels(dstPx, 0, pw, rx0, ry0, pw, ph)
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
     * merged first when geometry matches and no dark border separates them.
     */
    private fun mergeBubbles(
        boxes: Map<TextRegion, RectF>,
        pageW: Int,
        pageH: Int,
        lumAt: (Int, Int) -> Int,
    ): Map<MergedRegion, RectF> {
        data class Group(val regions: MutableList<TextRegion> = mutableListOf(), val box: RectF)

        val groups = mutableListOf<Group>()
        for ((region, box) in boxes.entries.sortedBy { it.value.top }) {
            val boxEdges = Edges(box.left, box.top, box.right, box.bottom)
            val regionVertical = region.direction == "v"
            val regionLh = region.lineHeight
            val target = groups.firstOrNull { g ->
                var compatible = false
                var blocked = false
                for (mr in g.regions) {
                    val mb = rawBox(mr)
                    val mEdges = Edges(mb.left, mb.top, mb.right, mb.bottom)
                    if (hasDarkBarrier(mEdges, boxEdges, pageW, pageH, lumAt)) {
                        blocked = true
                        break
                    }
                    if (shouldMergeRegions(mEdges, mr.lineHeight, mr.direction == "v", boxEdges, regionLh, regionVertical)) {
                        compatible = true
                    }
                }
                !blocked && compatible
            }
            if (target == null) {
                groups += Group(mutableListOf(region), RectF(box))
            } else {
                target.regions += region
                target.box.union(box)
            }
        }
        return groups.associate { g -> MergedRegion(g.regions) to g.box }
    }

    /** Regions merged into one printed block; preserves the reading order already computed per region. */
    class MergedRegion(val regions: List<TextRegion>) {
        val verticalLines: Boolean
            get() = regions.isNotEmpty() && regions.count { it.direction == "v" } * 2 >= regions.size

        val sourceText: String by lazy {
            if (regions.size == 1) {
                joinLines(regions[0].lines.map { it.text })
            } else {
                joinLines(orderedRegions().flatMap { it.lines }.map { it.text })
            }
        }
        val onArt: Boolean get() = regions.any { it.onArt }
        val inClosedBubble: Boolean get() = regions.isNotEmpty() && regions.any { it.inClosedBubble } && !onArt
        val angle: Float get() = resolveRegionAngle(regions.map { it.angle })

        internal fun orderedRegions(): List<TextRegion> {
            if (regions.size <= 1) return regions
            if (!verticalLines) return regions.sortedBy { it.y0 }
            // Transitive column clustering: sort right-to-left by centerX, merge consecutive
            // regions into the same vertical column if overlapX >= 50% of min width, then sort
            // regions within each column strictly top-to-bottom.
            val byRight = regions.sortedByDescending { (it.x0 + it.x1) / 2f }
            val columns = mutableListOf<MutableList<TextRegion>>()
            var colLeft = byRight[0].x0
            var colRight = byRight[0].x1
            var current = mutableListOf(byRight[0])
            for (k in 1 until byRight.size) {
                val r = byRight[k]
                val overlapX = minOf(colRight, r.x1) - maxOf(colLeft, r.x0)
                val minW = minOf(colRight - colLeft, r.x1 - r.x0)
                if (minW > 0f && overlapX >= minW * 0.5f) {
                    current += r
                    colLeft = minOf(colLeft, r.x0)
                    colRight = maxOf(colRight, r.x1)
                } else {
                    columns += current
                    current = mutableListOf(r)
                    colLeft = r.x0
                    colRight = r.x1
                }
            }
            columns += current
            return columns.flatMap { col -> col.sortedBy { it.y0 } }
        }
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

    /** Result of partitioning furigana lines out of the main dialogue lines. */
    internal class FuriganaPartition(
        val mainLines: List<TextLine>,
        val excludedLines: List<TextLine>,
        val hostAttachments: Map<TextLine, List<TextLine>>,
        val droppedStandaloneCount: Int,
    )

    internal data class TilePass(
        val box: Edges,
        val sourceText: String,
        val tileIndex: Int,
    )

    internal companion object {
        /** Punctuation or bare digits ("…", "!!", "7") are detector noise or page numbers, not text to erase. */
        internal fun hasTranslatableText(text: String): Boolean = text.any { it.isLetter() }

        internal fun isPureKana(text: String): Boolean {
            val t = text.trim()
            if (t.isEmpty()) return false
            var hasKana = false
            for (c in t) {
                val code = c.code
                val isHira = code in 0x3040..0x309F
                val isKata = code in 0x30A0..0x30FF
                if (isHira || isKata) {
                    hasKana = true
                } else if (c != '\u30FC' && c != '・' && !c.isWhitespace()) {
                    return false
                }
            }
            return hasKana
        }

        internal fun isPureKatakana(text: String): Boolean {
            val t = text.trim()
            if (t.isEmpty()) return false
            var hasKata = false
            for (c in t) {
                val code = c.code
                val isKata = code in 0x30A0..0x30FF && c != '\u30FC' && c != '・'
                if (isKata) {
                    hasKata = true
                } else if (c != '\u30FC' && c != '・' && c != '…' && c != '.' && c != '〜' && !c.isWhitespace()) {
                    return false
                }
            }
            return hasKata
        }

        internal fun contentLetters(text: String): Int =
            text.count { it.isLetter() && it != '\u30FC' }

        internal fun lineBounds(line: TextLine): Edges {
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
            return if (left > right) Edges(0f, 0f, 0f, 0f) else Edges(left, top, right, bottom)
        }

        internal fun lineShortSide(line: TextLine): Float {
            val q = line.quad
            if (q.size < 4) return 0f
            return min(
                hypot((q[1].x - q[0].x).toDouble(), (q[1].y - q[0].y).toDouble()).toFloat(),
                hypot((q[2].x - q[1].x).toDouble(), (q[2].y - q[1].y).toDouble()).toFloat(),
            )
        }

        internal fun regionEraseBox(region: TextRegion): Edges {
            var left = region.x0
            var top = region.y0
            var right = region.x1
            var bottom = region.y1
            for (ruby in region.rubyLines) {
                for (pt in ruby.quad) {
                    if (pt.x < left) left = pt.x
                    if (pt.y < top) top = pt.y
                    if (pt.x > right) right = pt.x
                    if (pt.y > bottom) bottom = pt.y
                }
            }
            return Edges(left, top, right, bottom)
        }

        /**
         * Separates Japanese furigana/ruby strips from main dialogue lines before grouping.
         * Matched ruby lines attach to their host via [FuriganaPartition.hostAttachments] so the
         * inpainter erases them while keeping `sourceText` clean; thin standalone ruby strips are
         * excluded cleanly.
         */
        internal fun partitionFuriganaLines(
            recognizedLines: List<TextLine>,
            pageWidth: Int,
            sourceLang: String?,
            hasBarrier: (Edges, Edges) -> Boolean = { _, _ -> false },
        ): FuriganaPartition {
            if (recognizedLines.isEmpty() || pageWidth <= 0) {
                return FuriganaPartition(recognizedLines, emptyList(), emptyMap(), 0)
            }
            val langTag = sourceLang?.trim()?.lowercase()?.substringBefore('-')
            if (langTag != null && langTag != MangaLanguages.JAPANESE) {
                return FuriganaPartition(recognizedLines, emptyList(), emptyMap(), 0)
            }

            val bounds = recognizedLines.map { lineBounds(it) }
            val shortSides = FloatArray(recognizedLines.size) { lineShortSide(recognizedLines[it]) }
            val isKana = BooleanArray(recognizedLines.size) { isPureKana(recognizedLines[it].text) }
            val isRuby = BooleanArray(recognizedLines.size)
            val standalone = BooleanArray(recognizedLines.size)
            val maxAdjacentSw = pageWidth * 0.024f
            val maxLargeHostSw = pageWidth * 0.035f
            val maxStandaloneSw = pageWidth * 0.016f
            val hostOf = IntArray(recognizedLines.size) { -1 }

            // Exclude obvious ultra-thin kana candidates from acting as hosts first.
            val potentialThin = BooleanArray(recognizedLines.size) { idx ->
                val sw = shortSides[idx]
                val b = bounds[idx]
                val lw = max(b.width, b.height)
                isKana[idx] && sw > 0f && sw <= maxStandaloneSw && lw >= sw * 2.2f
            }

            for (i in recognizedLines.indices) {
                if (!isKana[i]) continue
                val sw = shortSides[i]
                if (sw <= 0f || sw > maxLargeHostSw) continue
                val b = bounds[i]
                val minRatio = if (sw > maxAdjacentSw) 1.8f else 1.45f
                var bestHostIdx = -1
                var bestGap = Float.MAX_VALUE
                for (j in recognizedLines.indices) {
                    if (i == j || potentialThin[j] || isRuby[j]) continue
                    val hostSw = shortSides[j]
                    if (hostSw < sw * minRatio) continue
                    val hb = bounds[j]
                    val bothVertical = b.height >= b.width && hb.height >= hb.width
                    val bothHorizontal = b.width > b.height && hb.width > hb.height
                    if (bothVertical) {
                        val overlapY = min(b.bottom, hb.bottom) - max(b.top, hb.top)
                        val minH = min(b.height, hb.height)
                        val gapX = max(b.left - hb.right, hb.left - b.right)
                        if (minH > 0f && overlapY >= minH * 0.40f && gapX <= hostSw * 1.15f && !hasBarrier(b, hb)) {
                            val d = max(0f, gapX)
                            if (d < bestGap) {
                                bestGap = d
                                bestHostIdx = j
                            }
                        }
                    } else if (bothHorizontal) {
                        val overlapX = min(b.right, hb.right) - max(b.left, hb.left)
                        val minW = min(b.width, hb.width)
                        val gapY = max(b.top - hb.bottom, hb.top - b.bottom)
                        if (minW > 0f && overlapX >= minW * 0.40f && gapY <= hostSw * 1.15f && !hasBarrier(b, hb)) {
                            val d = max(0f, gapY)
                            if (d < bestGap) {
                                bestGap = d
                                bestHostIdx = j
                            }
                        }
                    }
                }
                if (bestHostIdx >= 0) {
                    isRuby[i] = true
                    hostOf[i] = bestHostIdx
                } else {
                    val lw = max(b.width, b.height)
                    if (sw <= maxStandaloneSw && lw >= sw * 2.2f) {
                        isRuby[i] = true
                        standalone[i] = true
                    }
                }
            }

            val hostAttachments = IdentityHashMap<TextLine, MutableList<TextLine>>()
            for (i in recognizedLines.indices) {
                var root = hostOf[i]
                if (root < 0) continue
                var steps = 0
                while (root >= 0 && isRuby[root] && steps < recognizedLines.size) {
                    root = hostOf[root]
                    steps++
                }
                if (root >= 0 && !isRuby[root]) {
                    hostAttachments.getOrPut(recognizedLines[root]) { mutableListOf() }.add(recognizedLines[i])
                } else if (!standalone[i]) {
                    standalone[i] = true
                }
            }

            val main = ArrayList<TextLine>(recognizedLines.size)
            val excluded = ArrayList<TextLine>()
            var standaloneCount = 0
            for (i in recognizedLines.indices) {
                if (isRuby[i]) {
                    excluded += recognizedLines[i]
                    if (standalone[i]) standaloneCount++
                } else {
                    main += recognizedLines[i]
                }
            }
            return FuriganaPartition(main, excluded, hostAttachments, standaloneCount)
        }

        /**
         * Detects a solid dark panel border or speech-bubble outline separating two light-background
         * regions so adjacent panels/bubbles are never merged together. Bails out on dark panels.
         */
        internal fun hasDarkBarrier(
            a: Edges,
            b: Edges,
            pageW: Int,
            pageH: Int,
            lumAt: (x: Int, y: Int) -> Int,
        ): Boolean {
            if (pageW <= 0 || pageH <= 0) return false
            val gapX = maxOf(b.left - a.right, a.left - b.right)
            val ovTop = maxOf(a.top, b.top)
            val ovBottom = minOf(a.bottom, b.bottom)
            val ovY = ovBottom - ovTop

            val gapY = maxOf(b.top - a.bottom, a.top - b.bottom)
            val ovLeft = maxOf(a.left, b.left)
            val ovRight = minOf(a.right, b.right)
            val ovX = ovRight - ovLeft

            val checkHoriz = gapX >= 2f && ovY >= 12f
            val checkVert = !checkHoriz && gapY >= 2f && ovX >= 12f
            if (!checkHoriz && !checkVert) return false

            val bgA = borderBackgroundLuminance(a, pageW, pageH, lumAt)
            val bgB = borderBackgroundLuminance(b, pageW, pageH, lumAt)
            // When both sides sit on a dark bubble/panel fill, only a bright border splits them;
            // otherwise (light or mixed/screentone surrounds) scan the gap for a dark outline.
            val isBarrier: (Int) -> Boolean = if (bgA <= 95 && bgB <= 95) {
                { lum -> lum > 170 }
            } else {
                { lum -> lum < 85 }
            }

            return if (checkHoriz) {
                val gx0 = (minOf(a.right, b.right).toInt() + 1).coerceIn(0, pageW - 1)
                val gx1 = (maxOf(a.left, b.left).roundToInt() - 1).coerceIn(0, pageW - 1)
                val y0 = ovTop.toInt().coerceIn(0, pageH - 1)
                val y1 = ovBottom.roundToInt().coerceIn(y0, pageH - 1)
                val needPx = maxOf(24f, ovY * 0.55f)
                gx0 <= gx1 && (gx0..gx1).any { x -> spanHasBarrierRun(y0, y1, needPx, { y -> lumAt(x, y) }, isBarrier) }
            } else {
                val gy0 = (minOf(a.bottom, b.bottom).toInt() + 1).coerceIn(0, pageH - 1)
                val gy1 = (maxOf(a.top, b.top).roundToInt() - 1).coerceIn(0, pageH - 1)
                val x0 = ovLeft.toInt().coerceIn(0, pageW - 1)
                val x1 = ovRight.roundToInt().coerceIn(x0, pageW - 1)
                val needPx = maxOf(24f, ovX * 0.55f)
                gy0 <= gy1 && (gy0..gy1).any { y -> spanHasBarrierRun(x0, x1, needPx, { x -> lumAt(x, y) }, isBarrier) }
            }
        }

        /**
         * Median background luminance sampled just outside the 4 sides of [e] so bold white text
         * inside a black speech bubble still reads as dark background instead of light interior.
         */
        private fun borderBackgroundLuminance(e: Edges, pageW: Int, pageH: Int, lumAt: (Int, Int) -> Int): Int {
            val samples = IntArray(24)
            var count = 0
            val w = e.width.coerceAtLeast(1f)
            val h = e.height.coerceAtLeast(1f)
            val topY = kotlin.math.floor(e.top).toInt() - 3
            val botY = kotlin.math.ceil(e.bottom).toInt() + 3
            val leftX = kotlin.math.floor(e.left).toInt() - 3
            val rightX = kotlin.math.ceil(e.right).toInt() + 3

            fun sampleHorizontal(y: Int) {
                for (i in 0 until 8) {
                    val x = (e.left + (i + 0.5f) * w / 8f).toInt().coerceIn(0, pageW - 1)
                    samples[count++] = lumAt(x, y)
                }
            }

            fun sampleVertical(x: Int) {
                for (i in 0 until 4) {
                    val y = (e.top + (i + 0.5f) * h / 4f).toInt().coerceIn(0, pageH - 1)
                    samples[count++] = lumAt(x, y)
                }
            }

            if (topY in 0 until pageH) sampleHorizontal(topY)
            if (botY in 0 until pageH) sampleHorizontal(botY)
            if (leftX in 0 until pageW) sampleVertical(leftX)
            if (rightX in 0 until pageW) sampleVertical(rightX)
            if (count == 0) {
                sampleHorizontal(e.top.toInt().coerceIn(0, pageH - 1))
                sampleHorizontal(e.bottom.toInt().coerceIn(0, pageH - 1))
                sampleVertical(e.left.toInt().coerceIn(0, pageW - 1))
                sampleVertical(e.right.toInt().coerceIn(0, pageW - 1))
            }
            samples.sort(0, count)
            return samples[count / 2]
        }

        private fun spanHasBarrierRun(
            start: Int,
            end: Int,
            needPx: Float,
            sample: (Int) -> Int,
            isBarrier: (Int) -> Boolean,
        ): Boolean {
            var total = 0
            var hits = 0
            var runLen = 0
            var maxRun = 0
            var missStreak = 0
            var pos = start
            while (pos <= end) {
                total++
                if (isBarrier(sample(pos))) {
                    hits++
                    runLen += 2
                    missStreak = 0
                    if (runLen > maxRun) maxRun = runLen
                } else {
                    missStreak++
                    if (missStreak > 1) runLen = 0
                }
                pos += 2
            }
            return total > 0 && (hits.toFloat() / total >= 0.75f || maxRun >= needPx)
        }

        /** Geometric eligibility for merging two adjacent [TextRegion]s into one bubble. */
        internal fun shouldMergeRegions(
            aBox: Edges,
            aLineHeight: Float,
            aVertical: Boolean,
            bBox: Edges,
            bLineHeight: Float,
            bVertical: Boolean,
        ): Boolean {
            val lhA = aLineHeight.coerceAtLeast(8f)
            val lhB = bLineHeight.coerceAtLeast(8f)
            val charSize = minOf(lhA, lhB)
            if (maxOf(lhA, lhB) / charSize > 1.6f) return false
            if (aVertical != bVertical) {
                val aElongated = maxOf(aBox.width, aBox.height) / minOf(aBox.width, aBox.height).coerceAtLeast(1f) > 1.5f
                val bElongated = maxOf(bBox.width, bBox.height) / minOf(bBox.width, bBox.height).coerceAtLeast(1f) > 1.5f
                if (aElongated && bElongated) return false
            }
            val overlapX = minOf(aBox.right, bBox.right) - maxOf(aBox.left, bBox.left)
            val minW = minOf(aBox.width, bBox.width)
            val gap = maxOf(0f, maxOf(bBox.top - aBox.bottom, aBox.top - bBox.bottom))
            return if (aVertical && bVertical) {
                overlapX >= minW * 0.60f && gap <= charSize * 0.85f
            } else {
                overlapX >= minW * 0.50f && gap <= charSize * 1.25f
            }
        }

        /** Stage 1 (pre-erase): drops scanlator domains/watermarks before painting or AOT-GAN. */
        internal fun isWatermarkNoise(text: String): Boolean {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return false
            val folded = DIACRITICS_RE.replace(
                Normalizer.normalize(trimmed, Normalizer.Form.NFD),
                "",
            )
            if (WATERMARK_SPACED_SCANLATOR_RE.matches(folded)) return true
            if (folded.any { it.isWhitespace() }) return false
            return WATERMARK_DOMAIN_RE.matches(folded) ||
                WATERMARK_ASURA_RE.matches(folded) ||
                WATERMARK_DISCORD_RE.matches(folded) ||
                WATERMARK_HANDLE_RE.matches(folded)
        }

        private val DIACRITICS_RE = Regex("\\p{Mn}+")
        private val WATERMARK_DOMAIN_RE =
            Regex("^(?:[a-z0-9][a-z0-9_-]*\\.)+(?:com|gg|net|org|io|xyz|me|to|cc|co|tv|site|top)$", RegexOption.IGNORE_CASE)
        private val WATERMARK_ASURA_RE =
            Regex("^asur[a4](?:scans[a-z0-9._/-]*|[._/-][a-z0-9._/-]+)$", RegexOption.IGNORE_CASE)
        private val WATERMARK_DISCORD_RE =
            Regex("^[a-z0-9][a-z0-9._-]{1,24}/discord$", RegexOption.IGNORE_CASE)
        private val WATERMARK_SPACED_SCANLATOR_RE =
            Regex("^asur[a4](?:\\s*[._/-]?\\s*(?:gg|scans|comics?|discord|to|net|com))+$", RegexOption.IGNORE_CASE)
        private val WATERMARK_HANDLE_RE =
            Regex("^[a-z][a-z0-9]*_[a-z0-9]*\\d[a-z0-9_]*$", RegexOption.IGNORE_CASE)

        /** Stage 1 (pre-erase): drops giant handwritten/brush SFX before painting or AOT-GAN. */
        internal fun isGiantSparseSfx(text: String, lineHeight: Float, pageWidth: Int): Boolean {
            if (pageWidth <= 0) return false
            val letters = contentLetters(text)
            val hasSentencePunct = text.any { it in "!！?？" }
            if (hasSentencePunct) return false
            val ratio = lineHeight / pageWidth.toFloat()
            if (ratio >= 0.12f && letters <= 3) return true
            if (ratio >= 0.10f && letters <= 2 && isPureKana(text)) return true
            if (ratio >= 0.14f && letters <= 6 && isPureKatakana(text)) return true
            if (ratio >= 0.165f && letters <= 6 && isPureKana(text)) return true
            if (ratio >= 0.18f && letters <= 5 && !text.any { it in ".。!！?？" }) return true
            return false
        }

        /**
         * Stage 2 (post-flat-erase): drops 1–2 char open-art SFX/noise, Japanese brush katakana SFX
         * over art, and stray Latin artefacts in CJK manga while keeping real short dialogue inside
         * clean/connected speech bubbles (`ほら`), small RPG UI labels (`パーウルトラレア`), and shouts.
         */
        internal fun isOpenArtSfxNoise(
            text: String,
            onArt: Boolean,
            inClosedBubble: Boolean,
            sourceLang: String? = null,
            shortSidePx: Float = 0f,
            pageWidth: Int = 0,
        ): Boolean {
            val letters = contentLetters(text)
            val hasSentencePunct = text.any { it in "!！?？" }
            if (hasSentencePunct) return false
            val langTag = sourceLang?.trim()?.lowercase()?.substringBefore('-')
            val cjkSource = langTag in CJK_SOURCE_LANGS
            if (cjkSource && letters <= 2 && isAsciiLettersAndPunctOnly(text)) return true
            if (onArt) {
                if (letters <= 1 || (letters <= 2 && isPureKana(text))) return true
                if (langTag == MangaLanguages.JAPANESE &&
                    isPureKatakana(text) &&
                    pageWidth > 0 &&
                    shortSidePx >= pageWidth * 0.045f
                ) {
                    return true
                }
                return false
            }
            if (inClosedBubble) return false
            return letters <= 1
        }

        private fun isAsciiLettersAndPunctOnly(text: String): Boolean {
            var hasAsciiLetter = false
            for (c in text) {
                if (c.isDigit()) return false
                if (c.isLetter()) {
                    if (c !in 'A'..'Z' && c !in 'a'..'z') return false
                    hasAsciiLetter = true
                }
            }
            return hasAsciiLetter
        }

        private val FOREIGN_KANA_STRIP_CHARS = setOf('!', '！', '?', '？', '…', '・', '.', '〜', '~')

        /**
         * Drops untranslated Japanese kana SFX embedded in Chinese/Korean scans (e.g. "むきっ!",
         * "ぎゃはははは", "だっはっはっおっはっ") before erasing or calling MT.
         */
        internal fun isForeignScriptSfx(text: String, sourceLang: String?): Boolean {
            val langTag = sourceLang?.trim()?.lowercase()?.substringBefore('-') ?: return false
            if (langTag != MangaLanguages.CHINESE && langTag != MangaLanguages.KOREAN) return false
            val stripped = text.filter { !it.isWhitespace() && it !in FOREIGN_KANA_STRIP_CHARS }
            return stripped.isNotEmpty() && isPureKana(stripped)
        }

        private val CJK_SOURCE_LANGS = setOf(
            MangaLanguages.JAPANESE,
            MangaLanguages.CHINESE,
            MangaLanguages.KOREAN,
        )

        /**
         * Orders bubbles across horizontal row bands in comic reading order: right-to-left for
         * traditional Japanese/vertical Chinese pages, left-to-right for webtoons/Korean/English.
         */
        internal fun sortReadingOrderIndices(
            boxes: List<Edges>,
            pageWidth: Int,
            pageHeight: Int,
            sourceLang: String?,
            majorityVertical: Boolean,
        ): List<Int> {
            if (boxes.size <= 1) return boxes.indices.toList()
            val tag = sourceLang?.trim()?.lowercase()?.substringBefore('-')
            val webtoon = pageWidth > 0 && pageHeight >= pageWidth * 1.8f
            val rtl = !webtoon && (
                tag == MangaLanguages.JAPANESE ||
                    (tag == MangaLanguages.CHINESE && majorityVertical)
                )
            val byTop = boxes.indices.sortedBy { boxes[it].top }
            val bands = mutableListOf<MutableList<Int>>()
            var bandTop = boxes[byTop[0]].top
            var bandBottom = boxes[byTop[0]].bottom
            var current = mutableListOf(byTop[0])
            for (k in 1 until byTop.size) {
                val idx = byTop[k]
                val b = boxes[idx]
                val overlapY = minOf(bandBottom, b.bottom) - maxOf(bandTop, b.top)
                val minH = minOf(bandBottom - bandTop, b.height).coerceAtLeast(1f)
                if (overlapY >= minH * 0.25f) {
                    current += idx
                    bandTop = minOf(bandTop, b.top)
                    bandBottom = maxOf(bandBottom, b.bottom)
                } else {
                    bands += current
                    current = mutableListOf(idx)
                    bandTop = b.top
                    bandBottom = b.bottom
                }
            }
            bands += current
            return bands.flatMap { band -> orderBand(band, boxes, rtl) }
        }

        private fun orderBand(band: List<Int>, boxes: List<Edges>, rtl: Boolean): List<Int> {
            if (band.size <= 1) return band
            val ordered = if (rtl) band.sortedByDescending { boxes[it].right } else band.sortedBy { boxes[it].left }
            val cols = mutableListOf<MutableList<Int>>()
            var colLeft = boxes[ordered[0]].left
            var colRight = boxes[ordered[0]].right
            var current = mutableListOf(ordered[0])
            for (k in 1 until ordered.size) {
                val idx = ordered[k]
                val b = boxes[idx]
                val overlapX = minOf(colRight, b.right) - maxOf(colLeft, b.left)
                val minW = minOf(colRight - colLeft, b.width).coerceAtLeast(1f)
                if (overlapX >= minW * 0.5f) {
                    current += idx
                    colLeft = minOf(colLeft, b.left)
                    colRight = maxOf(colRight, b.right)
                } else {
                    cols += current
                    current = mutableListOf(idx)
                    colLeft = b.left
                    colRight = b.right
                }
            }
            cols += current
            return cols.flatMap { col -> col.sortedBy { boxes[it].top } }
        }

        /** Blank, bare numbers and unchanged source text are not worth lettering over. */
        internal fun isUsableTranslation(source: String, translated: String): Boolean {
            if (translated.isBlank()) return false
            if (translated.all { it.isDigit() }) return false
            return !translated.equals(source, ignoreCase = true)
        }

        const val TAG = "MangaPipe"
        const val TILE_MAX_H = 2000
        const val TILE_OVERLAP = 200
        const val GUTTER_SEARCH_HALF = 350
        const val GUTTER_MIN_RUN = 16
        const val ON_ART_GROW = 1.6f
        private const val AOT_COMPOSITE_PAD = 29f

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

        /** Half-open [start, end) vertical tiles for a page; keeps full manga pages whole. */
        internal fun tileRanges(pageWidth: Int, pageHeight: Int): List<Pair<Int, Int>> =
            gutterTileRanges(pageWidth, pageHeight) { false }

        /**
         * Plans vertical tiles for tall strips, cutting along uniform horizontal panel gutters near
         * [TILE_MAX_H] (zero overlap across clean gutters) and falling back to proportional overlap
         * when art spans continuously across the boundary.
         */
        internal fun gutterTileRanges(
            pageWidth: Int,
            pageHeight: Int,
            rowUniform: (y: Int) -> Boolean,
        ): List<Pair<Int, Int>> {
            val maxSingleH = maxOf(TILE_MAX_H, (pageWidth * 2.2f).toInt())
            if (pageHeight <= maxSingleH) return listOf(0 to pageHeight)
            val overlap = maxOf(TILE_OVERLAP, (pageWidth * 0.35f).toInt()).coerceAtMost(TILE_MAX_H / 2)
            val out = mutableListOf<Pair<Int, Int>>()
            var start = 0
            while (start < pageHeight) {
                if (pageHeight - start <= maxSingleH) {
                    out += start to pageHeight
                    break
                }
                val targetEnd = start + TILE_MAX_H
                val searchFrom = maxOf(start + TILE_MAX_H / 2, targetEnd - GUTTER_SEARCH_HALF)
                val searchTo = minOf(pageHeight - 1, targetEnd + GUTTER_SEARCH_HALF)
                var bestCutY = -1
                var bestDist = Int.MAX_VALUE
                var bestLen = 0
                var runStart = -1
                for (y in searchFrom..searchTo + 1) {
                    val uniform = y <= searchTo && rowUniform(y)
                    if (uniform) {
                        if (runStart < 0) runStart = y
                    } else if (runStart >= 0) {
                        val runEnd = y - 1
                        val len = runEnd - runStart + 1
                        if (len >= GUTTER_MIN_RUN) {
                            val center = (runStart + runEnd) / 2
                            val dist = kotlin.math.abs(center - targetEnd)
                            if (dist < bestDist || (dist == bestDist && len > bestLen)) {
                                bestDist = dist
                                bestLen = len
                                bestCutY = center
                            }
                        }
                        runStart = -1
                    }
                }
                if (bestCutY > start + 200) {
                    out += start to bestCutY
                    start = bestCutY
                } else {
                    val end = targetEnd.coerceAtMost(pageHeight)
                    out += start to end
                    if (end == pageHeight) break
                    start = end - overlap
                }
            }
            return out
        }

        /**
         * Deduplicates overlapping detections seen across different tiles while preserving every
         * pass from the same tile so distinct neighbouring bubbles are never turned into blank holes.
         */
        internal fun dedupeTilePasses(passes: List<TilePass>): List<Int> {
            val kept = mutableListOf<Int>()
            for (i in passes.indices) {
                val pass = passes[i]
                val existingIdx = kept.indexOfFirst { k ->
                    val other = passes[k]
                    if (other.tileIndex == pass.tileIndex) return@indexOfFirst false
                    val overlapW = minOf(other.box.right, pass.box.right) - maxOf(other.box.left, pass.box.left)
                    val overlapH = minOf(other.box.bottom, pass.box.bottom) - maxOf(other.box.top, pass.box.top)
                    val intersection = if (overlapW > 0f && overlapH > 0f) overlapW * overlapH else 0f
                    val smaller = minOf(
                        other.box.width * other.box.height,
                        pass.box.width * pass.box.height,
                    )
                    val share = if (smaller > 0f) intersection / smaller else 0f
                    val textRelated = other.sourceText.contains(pass.sourceText) ||
                        pass.sourceText.contains(other.sourceText)
                    share >= 0.7f || (share >= 0.4f && textRelated)
                }
                if (existingIdx < 0) {
                    kept += i
                } else if (pass.sourceText.length > passes[kept[existingIdx]].sourceText.length) {
                    kept[existingIdx] = i
                }
            }
            return kept
        }

        /**
         * White bubbles that touch share one flood-filled background, so an inscribed rect can span
         * two of them. Split any overlapping pair at the midpoint of the smaller overlap axis, or
         * between their erased-text [anchors] so a wide leaked rect never chops a tight neighbour.
         */
        fun disjointBoxes(boxes: List<Edges>, anchors: List<Edges>? = null): List<Edges> {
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
                        val aRef = anchors?.getOrNull(i) ?: a
                        val bRef = anchors?.getOrNull(j) ?: b
                        if (ox <= oy) {
                            val overlapLo = maxOf(a.left, b.left)
                            val overlapHi = minOf(a.right, b.right)
                            val aIsLeft = aRef.centerX <= bRef.centerX
                            val mid = if (anchors != null) {
                                val leftRef = if (aIsLeft) aRef else bRef
                                val rightRef = if (aIsLeft) bRef else aRef
                                val ideal = if (leftRef.right <= rightRef.left) {
                                    (leftRef.right + rightRef.left) / 2f
                                } else {
                                    (leftRef.centerX + rightRef.centerX) / 2f
                                }
                                ideal.coerceIn(overlapLo, overlapHi)
                            } else {
                                (overlapLo + overlapHi) / 2f
                            }
                            if (aIsLeft) {
                                out[i] = a.copy(right = minOf(a.right, mid))
                                out[j] = b.copy(left = maxOf(b.left, mid))
                            } else {
                                out[i] = a.copy(left = maxOf(a.left, mid))
                                out[j] = b.copy(right = minOf(b.right, mid))
                            }
                        } else {
                            val overlapLo = maxOf(a.top, b.top)
                            val overlapHi = minOf(a.bottom, b.bottom)
                            val aIsTop = aRef.centerY <= bRef.centerY
                            val mid = if (anchors != null) {
                                val topRef = if (aIsTop) aRef else bRef
                                val botRef = if (aIsTop) bRef else aRef
                                val ideal = if (topRef.bottom <= botRef.top) {
                                    (topRef.bottom + botRef.top) / 2f
                                } else {
                                    (topRef.centerY + botRef.centerY) / 2f
                                }
                                ideal.coerceIn(overlapLo, overlapHi)
                            } else {
                                (overlapLo + overlapHi) / 2f
                            }
                            if (aIsTop) {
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

        /** Preserves a clean shared tilt across merged regions while clamping jitter and outliers to 0. */
        internal fun resolveRegionAngle(angles: List<Float>): Float {
            val finite = angles.filter { it.isFinite() }.sorted()
            if (finite.isEmpty()) return 0f
            val median = finite[finite.size / 2]
            if (kotlin.math.abs(median) !in 10f..45f) return 0f
            if (finite.any { kotlin.math.abs(it - median) > 12f }) return 0f
            val avg = finite.average().toFloat()
            return if (kotlin.math.abs(avg) in 10f..45f) avg else 0f
        }
    }
}
