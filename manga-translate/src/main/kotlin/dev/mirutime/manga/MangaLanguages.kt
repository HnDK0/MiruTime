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

    /** English is its own PP-OCR asset; Chinese is served by the bundled ja+zh PP-OCRv6 net. */
    const val ENGLISH = "en"
    const val CHINESE = "zh"

    /** Korean manhwa: PP-OCRv5 Korean recognition. */
    const val KOREAN = "ko"

    /** Every language the code can handle; a language is offered only when its model is on disk. */
    val knownSources: List<String> = listOf(JAPANESE, ENGLISH, CHINESE, KOREAN)

    fun isSupported(source: String?): Boolean {
        val tag = source?.trim()?.lowercase()?.substringBefore('-').orEmpty()
        return tag.isNotEmpty() && tag in knownSources
    }
}
