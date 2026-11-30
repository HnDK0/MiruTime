package dev.mirutime.manga

/**
 * Source languages the on-device pipeline can actually read.
 *
 * Detection is language-agnostic; recognition is a model per script, so this list is the single
 * source of truth for both the UI (which languages to offer) and the pipeline (which OCR backend to
 * build). Adding a backend means adding its tag here.
 */
object MangaLanguages {
    /** Japanese 48px CTC, vendored with the engine. */
    const val JAPANESE = "ja"

    /** English and Chinese recognition models are PP-OCR; usable once their files are present. */
    const val ENGLISH = "en"
    const val CHINESE = "zh"

    /** Korean manhwa: PP-OCRv5 Korean recognition. */
    const val KOREAN = "ko"

    /** Every language the code can handle; a language is offered only when its model is on disk. */
    val knownSources: List<String> = listOf(JAPANESE, ENGLISH, CHINESE, KOREAN)

    /** Directories under `filesDir/manga_ocr` holding `rec.onnx` + `keys.txt`. */
    fun modelDir(parent: java.io.File, tag: String): java.io.File = java.io.File(java.io.File(parent, "manga_ocr"), tag)

    fun isModelPresent(parent: java.io.File, tag: String): Boolean {
        if (tag == JAPANESE) return true // vendored with the engine
        val dir = modelDir(parent, tag)
        return java.io.File(dir, "rec.onnx").isFile && java.io.File(dir, "keys.txt").isFile
    }

    fun availableSources(parent: java.io.File): List<String> = knownSources.filter { isModelPresent(parent, it) }

    fun isSupported(source: String?): Boolean {
        val tag = source?.trim()?.lowercase()?.substringBefore('-').orEmpty()
        return tag.isNotEmpty() && tag in knownSources
    }
}
