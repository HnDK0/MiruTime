package dev.mirutime.manga

import android.graphics.Bitmap
import android.graphics.RectF

/** One translated bubble: geometry in source-page pixels plus its text. */
data class MangaBubble(
    val id: String,
    val box: RectF,
    val onArt: Boolean,
    val sourceText: String,
    val maxChars: Int,
    val translatedText: String = "",
)

/** Result of the vision half of the pipeline: text erased, bubble list known. */
class MangaPageVision(
    val cleaned: Bitmap,
    val bubbles: List<MangaBubble>,
)
