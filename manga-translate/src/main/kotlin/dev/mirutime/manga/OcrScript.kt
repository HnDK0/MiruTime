package dev.mirutime.manga

/**
 * Output filter for a recognizer whose dictionary is shared by several scripts.
 *
 * PP-OCRv6 small is multilingual: on noisy art it can emit Chinese, kana or emoji. An English line
 * may contain none of those, so the line is filtered down to Latin letters, digits, punctuation and
 * spaces; a line that becomes blank is skipped instead of being translated as garbage.
 */
internal object OcrScript {

    /**
     * Cleans common OCR artifacts (`''` in multilingual CTC dictionaries -> `'`, fullwidth
     * ASCII digits/letters -> ASCII) and optionally strips non-Latin script characters.
     */
    fun normalizeOcr(text: String, latinOnly: Boolean): String {
        val cleaned = normalizeCommon(text)
        val scripted = if (latinOnly) latinOnly(cleaned) else cleaned
        return collapseDoubleApostrophe(scripted).trim()
    }

    internal fun normalizeCommon(text: String): String {
        val singleQuote = collapseDoubleApostrophe(text)
        val out = StringBuilder(singleQuote.length)
        for (c in singleQuote) {
            out.append(
                when (c.code) {
                    in 0xFF10..0xFF19 -> ('0'.code + (c.code - 0xFF10)).toChar()
                    in 0xFF21..0xFF3A -> ('A'.code + (c.code - 0xFF21)).toChar()
                    in 0xFF41..0xFF5A -> ('a'.code + (c.code - 0xFF41)).toChar()
                    else -> c
                },
            )
        }
        return out.toString()
    }

    private fun collapseDoubleApostrophe(text: String): String =
        if ("''" in text) text.replace("''", "'") else text

    fun latinOnly(text: String): String = text.filter { c ->
        when (Character.getType(c)) {
            Character.UPPERCASE_LETTER.toInt(),
            Character.LOWERCASE_LETTER.toInt(),
            Character.TITLECASE_LETTER.toInt(),
            Character.MODIFIER_LETTER.toInt(),
            -> Character.UnicodeScript.of(c.code) == Character.UnicodeScript.LATIN
            Character.DECIMAL_DIGIT_NUMBER.toInt(),
            Character.DASH_PUNCTUATION.toInt(),
            Character.START_PUNCTUATION.toInt(),
            Character.END_PUNCTUATION.toInt(),
            Character.CONNECTOR_PUNCTUATION.toInt(),
            Character.OTHER_PUNCTUATION.toInt(),
            Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
            Character.FINAL_QUOTE_PUNCTUATION.toInt(),
            Character.SPACE_SEPARATOR.toInt(),
            -> true
            else -> false
        }
    }.trim()
}
