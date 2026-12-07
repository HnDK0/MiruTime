package li.joye.yakuyomi.engine

import android.graphics.Bitmap

/**
 * Result of the fast CPU pre-erase stage: [cleaned] already has flat/smooth-gradient bubbles
 * erased and [TextRegion.onArt] / [TextRegion.layoutBoxes] populated; [busy] holds art regions
 * still waiting for AOT-GAN reconstruction.
 */
class PreparedErase(
    val cleaned: Bitmap,
    val busy: List<TextRegion> = emptyList(),
)

/**
 * Erases the original text from a page and records where the translation may be lettered.
 *
 * [inpaint] (and [prepareFlatErase]) must, as side effects, fill [TextRegion.onArt] (the text sits
 * on artwork, not a clean bubble) and [TextRegion.layoutBoxes] (inscribed rectangles inside each
 * clean bubble); the pipeline picks the lettering box from them and falls back to the tight text
 * box when empty.
 *
 * The seam keeps [MangaPipeline] independent of the erase backend (NCNN AOT today, ONNX later).
 */
interface PageInpainter : AutoCloseable {

    suspend fun inpaint(page: Bitmap, regions: List<TextRegion>, textMask: Bitmap): Bitmap

    /**
     * Fast CPU pass: classifies art vs clean regions, erases clean bubbles, and populates
     * [TextRegion.onArt] and [TextRegion.layoutBoxes].
     */
    suspend fun prepareFlatErase(page: Bitmap, regions: List<TextRegion>, textMask: Bitmap): PreparedErase =
        PreparedErase(inpaint(page, regions, textMask))

    /** Runs neural AOT-GAN for [PreparedErase.busy] into [PreparedErase.cleaned] if non-empty. */
    suspend fun finishAotErase(page: Bitmap, prepared: PreparedErase, textMask: Bitmap) = Unit

    /** White-on-black erase mask for debug overlays and the page cache; same mask as [inpaint]. */
    fun buildMask(page: Bitmap, regions: List<TextRegion>, textMask: Bitmap): Bitmap
}
