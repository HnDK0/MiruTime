package dev.mirutime.manga

/**
 * Output filter for a recognizer whose dictionary is shared by several scripts.
 *
 * PP-OCRv6 small is multilingual: on noisy art it can emit Chinese, kana or emoji. An English line
 * may contain none of those, so the line is filtered down to Latin letters, digits, punctuation and
 * spaces; a line that becomes blank is skipped instead of being translated as garbage.
 */
internal object OcrScript {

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
