package dev.mirutime.manga

import android.graphics.Bitmap
import android.graphics.RectF

/** One translated bubble: geometry in source-page pixels plus its text. */
data class MangaBubble(
    val id: String,
    val box: RectF,
    /** Area the source text was erased from; [box] may be the smaller inscribed lettering rect. */
    val eraseBox: RectF = box,
    val onArt: Boolean,
    val sourceText: String,
    val maxChars: Int,
    val translatedText: String = "",
    val angle: Float = 0f,
)

/** Result of the vision half of the pipeline: text erased, bubble list known. */
class MangaPageVision(
    val cleaned: Bitmap,
    val bubbles: List<MangaBubble>,
    /** Original page, kept until render so a bubble without a usable translation can be restored. */
    val source: Bitmap? = null,
)
