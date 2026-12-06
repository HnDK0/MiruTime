package li.joye.yakuyomi.engine

import android.graphics.Bitmap

/**
 * Erases the original text from a page and records where the translation may be lettered.
 *
 * [inpaint] must, as side effects, fill [TextRegion.onArt] (the text sits on artwork, not a clean
 * bubble) and [TextRegion.layoutBoxes] (inscribed rectangles inside each clean bubble); the
 * pipeline picks the lettering box from them and falls back to the tight text box when empty.
 *
 * The seam keeps [MangaPipeline] independent of the erase backend (NCNN AOT today, ONNX later).
 */
interface PageInpainter : AutoCloseable {

    suspend fun inpaint(page: Bitmap, regions: List<TextRegion>, textMask: Bitmap): Bitmap

    /** White-on-black erase mask for debug overlays and the page cache; same mask as [inpaint]. */
    fun buildMask(page: Bitmap, regions: List<TextRegion>, textMask: Bitmap): Bitmap
}
