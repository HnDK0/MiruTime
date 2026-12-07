package dev.mirutime.manga

/**
 * Normalizes OCR source text immediately before sending it to a translation provider.
 *
 * Keeps stored `source` untouched for cache/re-use, while preventing machine translators
 * (`GOOGLE_FREE`, `GOOGLE_PA`, etc.) from choking on OCR `''` artifacts, fullwidth ASCII
 * digits, or ALL-CAPS scanlation lettering that otherwise comes back SHOUTING or misparsed.
 */
object MangaTextNormalizer {

    private val ACRONYMS = setOf(
        "RP", "LV", "HP", "MP", "XP", "EXP", "SP", "AP", "OK", "AI", "UI",
        "NPC", "GM", "DPS", "SSR", "SR", "VIP", "CEO", "IQ", "DNA", "TV",
        "ID", "URL", "KO",
    )

    private val CONTRACTION_SUFFIXES = setOf("m", "d", "ll", "ve")
    private val BARE_INTERJECTIONS = setOf("う", "え", "あ", "ん", "は")
    private val SMALL_LEADING_KANA = mapOf(
        'ぁ' to 'あ',
        'ぃ' to 'い',
        'ぅ' to 'う',
        'ぇ' to 'え',
        'ぉ' to 'お',
        'ゃ' to 'や',
        'ゅ' to 'ゆ',
        'ょ' to 'よ',
    )
    private val APHERESIS_TTARIME_RE = Regex("^たりめ[ぇえ]|^ったりめ[ぇえ]")
    private val COLLOQUIAL_AN_QUESTION_RE = Regex("^([…・]*)あん([?？]+)$")
    private val IMPERATIVE_MATE_RE = Regex("^([…・]*)待て([!！…・]*)$")
    private val INTERJECTION_TRAIL_CHARS = setOf('…', '・', '〜', '!', '！', '?', '？')
    private val OUTER_PUNCT_CHARS = setOf('.', '!', '?', '…')
    private val ZERO_WIDTH_REGEX = Regex("[\u200B\uFEFF\u200C\u200D]")
    private val QUOTE_PAIRS = listOf(
        '«' to '»',
        '"' to '"',
        '“' to '”',
        '„' to '“',
        '「' to '」',
        '\'' to '\'',
    )
    private val ALL_OPEN_QUOTES = setOf('«', '“', '„', '"', '「', '\'')
    private val ALL_CLOSE_QUOTES = setOf('»', '”', '“', '"', '」', '\'')

    data class PreparedUnit(
        val text: String,
        val wrappedInQuotes: Boolean,
    )

    /**
     * Prepares OCR text for the selected translation provider.
     * For non-LLM free MT engines on Japanese manga, disambiguates bare 1-kana interjections and
     * colloquial apheresis (`ざけやがって`), and wraps lines in Japanese dialogue quotes (`「...」`)
     * so machine translation stays in spoken dialogue register.
     */
    fun prepareForProvider(
        text: String,
        sourceLang: String?,
        isLlmProvider: Boolean,
    ): PreparedUnit {
        val base = prepareForTranslation(text, sourceLang)
        if (base.isEmpty() || isLlmProvider) return PreparedUnit(base, wrappedInQuotes = false)
        val langTag = sourceLang?.trim()?.lowercase()?.substringBefore('-')
        if (langTag != MangaLanguages.JAPANESE) return PreparedUnit(base, wrappedInQuotes = false)

        val normalized = normalizeJapaneseOcrForMt(base)
        val disambiguated = disambiguateBareInterjection(normalized)
        return if (!disambiguated.startsWith("「") && !disambiguated.startsWith("『")) {
            PreparedUnit("「$disambiguated」", wrappedInQuotes = true)
        } else {
            PreparedUnit(disambiguated, wrappedInQuotes = false)
        }
    }

    private fun normalizeJapaneseOcrForMt(text: String): String {
        val sb = StringBuilder(text.length)
        for (i in text.indices) {
            val ch = text[i]
            val mapped = when (ch) {
                '\u3030' -> 'ー'
                '\u2015' -> {
                    val prevKana = i > 0 && isHiraganaOrKatakana(text[i - 1])
                    val nextKana = i + 1 < text.length && isHiraganaOrKatakana(text[i + 1])
                    if (prevKana || nextKana) 'ー' else ch
                }
                else -> ch
            }
            sb.append(mapped)
        }
        val quotePrefix = if (sb.isNotEmpty() && (sb[0] == '「' || sb[0] == '『')) 1 else 0
        var body = sb.substring(quotePrefix)
        if (body.isNotEmpty()) {
            val large = SMALL_LEADING_KANA[body[0]]
            if (large != null) {
                body = large + body.substring(1)
            }
        }
        body = when {
            body.startsWith("ざけやがって") -> "ふ$body"
            APHERESIS_TTARIME_RE.containsMatchIn(body) -> {
                val tail = body.replaceFirst(APHERESIS_TTARIME_RE, "")
                "あたりまえ$tail"
            }
            COLLOQUIAL_AN_QUESTION_RE.matches(body) -> {
                COLLOQUIAL_AN_QUESTION_RE.replace(body, "$1はぁ$2")
            }
            IMPERATIVE_MATE_RE.matches(body) -> {
                IMPERATIVE_MATE_RE.replace(body, "$1待って$2")
            }
            else -> body
        }
        return if (quotePrefix == 1) "${sb[0]}$body" else body
    }

    private fun isHiraganaOrKatakana(c: Char): Boolean {
        val o = c.code
        return o in 0x3040..0x30FF
    }

    /**
     * Cleans zero-width artifacts, unwraps synthetic outer dialogue quotes (when [wrappedInQuotes]
     * is true), and restores natural sentence-initial capitalization without touching internal quotes.
     */
    fun postProcessTranslation(
        translated: String,
        source: String,
        wrappedInQuotes: Boolean,
    ): String {
        var res = ZERO_WIDTH_REGEX.replace(translated, "").trim()
        if (res.isEmpty()) return ""
        if (wrappedInQuotes) {
            res = unwrapDialogueQuotes(res, source)
        }
        if (res.isNotEmpty() && !res.startsWith("...") && !res.startsWith("…")) {
            val first = res[0]
            if (first.isLetter() && first.isLowerCase()) {
                res = first.uppercaseChar() + res.substring(1)
            }
        }
        return res
    }

    private fun disambiguateBareInterjection(text: String): String {
        var coreStart = 0
        while (coreStart < text.length && (text[coreStart] in INTERJECTION_TRAIL_CHARS || text[coreStart] == '.' || text[coreStart] == '「' || text[coreStart] == '『')) {
            coreStart++
        }
        var coreEnd = text.length
        while (coreEnd > coreStart && (text[coreEnd - 1] in INTERJECTION_TRAIL_CHARS || text[coreEnd - 1] == '.')) {
            coreEnd--
        }
        if (coreEnd - coreStart != 1) return text
        val core = text.substring(coreStart, coreEnd)
        if (core !in BARE_INTERJECTIONS) return text
        return "${text.substring(0, coreEnd)}っ${text.substring(coreEnd)}"
    }

    private fun unwrapDialogueQuotes(text: String, source: String): String {
        var res = text.trim()
        val trimmedSource = source.trimEnd()
        val sourceHasStop = trimmedSource.endsWith('。') || trimmedSource.endsWith('.')

        // Strip matching outer quotes (with optional trailing punctuation/ellipsis placed outside by MT),
        // provided removing the pair leaves asymmetric quote counts intact for inner quotes.
        val outerPunct = trailingOuterPunct(res)
        val coreWithoutPunct = if (outerPunct.isEmpty()) res else res.substring(0, res.length - outerPunct.length)
        for ((openQ, closeQ) in QUOTE_PAIRS) {
            if (coreWithoutPunct.length >= 2 && coreWithoutPunct[0] == openQ && coreWithoutPunct.last() == closeQ) {
                val inner = coreWithoutPunct.substring(1, coreWithoutPunct.length - 1).trim()
                val innerBalanced = openQ == closeQ ||
                    inner.count { it == openQ } == inner.count { it == closeQ }
                if (innerBalanced) {
                    return appendOuterPunctIfNeeded(inner, outerPunct, sourceHasStop)
                }
            }
        }

        // Handle asymmetric quote drops from free MT (e.g. "Ну, тебе ... Фенрир»." or "«Ну, ... «Зверя»").
        if (coreWithoutPunct.isNotEmpty() &&
            coreWithoutPunct.last() in ALL_CLOSE_QUOTES &&
            isUnmatchedClosingQuote(coreWithoutPunct, coreWithoutPunct.last())
        ) {
            val inner = coreWithoutPunct.substring(0, coreWithoutPunct.length - 1).trim()
            res = appendOuterPunctIfNeeded(inner, outerPunct, sourceHasStop)
        }

        if (res.isNotEmpty() && res[0] in ALL_OPEN_QUOTES && isUnmatchedOpeningQuote(res, res[0])) {
            res = res.substring(1).trim()
        }
        return res
    }

    private fun trailingOuterPunct(s: String): String = when {
        s.endsWith("...") -> "..."
        s.isNotEmpty() && s.last() in OUTER_PUNCT_CHARS -> s.last().toString()
        else -> ""
    }

    private fun appendOuterPunctIfNeeded(inner: String, outerPunct: String, sourceHasStop: Boolean): String {
        if (inner.isEmpty()) return ""
        if (outerPunct.isEmpty()) return inner
        val innerHasEndPunct = inner.last() in OUTER_PUNCT_CHARS
        if (innerHasEndPunct) return inner
        if (outerPunct == "." && !sourceHasStop) return inner
        return "$inner$outerPunct"
    }

    private fun isUnmatchedClosingQuote(s: String, closeQ: Char): Boolean {
        val matchingOpen = QUOTE_PAIRS.firstOrNull { it.second == closeQ }?.first
        return if (matchingOpen == closeQ) {
            s.count { it == closeQ } % 2 == 1
        } else if (matchingOpen != null) {
            s.count { it == closeQ } > s.count { it == matchingOpen }
        } else {
            false
        }
    }

    private fun isUnmatchedOpeningQuote(s: String, openQ: Char): Boolean {
        val matchingClose = QUOTE_PAIRS.firstOrNull { it.first == openQ }?.second
        return if (matchingClose == openQ) {
            s.count { it == openQ } % 2 == 1
        } else if (matchingClose != null) {
            s.count { it == openQ } > s.count { it == matchingClose }
        } else {
            false
        }
    }

    fun prepareForTranslation(text: String, sourceLang: String?): String {
        val cleaned = OcrScript.normalizeCommon(text).trim()
        if (cleaned.isEmpty()) return cleaned
        // CJK/Kana/Hangul lines do not have Latin casing; keep after apostrophe/fullwidth cleanup.
        if (cleaned.any { isCjkKanaOrHangul(it) }) return cleaned
        if (sourceLang != null && sourceLang.trim().lowercase().substringBefore('-') in CJK_LANGS) {
            return cleaned
        }
        val latinLetters = cleaned.count { isAsciiLatinLetter(it) }
        if (latinLetters < 3) return cleaned
        val upperCount = cleaned.count { it in 'A'..'Z' }
        if (upperCount.toFloat() / latinLetters < 0.70f) return cleaned
        return toSentenceCasePreservingTokens(cleaned)
    }

    private fun toSentenceCasePreservingTokens(text: String): String {
        val chars = text.lowercase().toCharArray()
        var capitalizeNext = true
        for (i in chars.indices) {
            val c = chars[i]
            if (c.isLetter()) {
                if (capitalizeNext) {
                    chars[i] = c.uppercaseChar()
                    capitalizeNext = false
                }
            } else if (c == '.' || c == '!' || c == '?' || c == '…') {
                capitalizeNext = true
            }
        }
        var i = 0
        while (i < chars.size) {
            if (!isAsciiLatinLetter(chars[i])) {
                i++
                continue
            }
            val start = i
            while (i < chars.size && isAsciiLatinLetter(chars[i])) i++
            val end = i
            val precededByApostrophe = start > 0 && (chars[start - 1] == '\'' || chars[start - 1] == '’')
            if (precededByApostrophe) continue
            val wordUpper = String(chars, start, end - start).uppercase()
            if (wordUpper in ACRONYMS) {
                for (k in 0 until wordUpper.length) {
                    chars[start + k] = wordUpper[k]
                }
            } else if (wordUpper == "I") {
                val isStandaloneOrContraction = end == chars.size ||
                    (chars[end] != '\'' && chars[end] != '’') ||
                    contractionMatches(chars, end + 1)
                if (isStandaloneOrContraction) {
                    chars[start] = 'I'
                }
            }
        }
        return String(chars)
    }

    private fun contractionMatches(chars: CharArray, start: Int): Boolean {
        if (start >= chars.size) return false
        var end = start
        while (end < chars.size && isAsciiLatinLetter(chars[end])) end++
        if (end == start) return false
        val suffix = String(chars, start, end - start).lowercase()
        return suffix in CONTRACTION_SUFFIXES
    }

    private fun isAsciiLatinLetter(c: Char): Boolean = c in 'A'..'Z' || c in 'a'..'z'

    private fun isCjkKanaOrHangul(c: Char): Boolean {
        val o = c.code
        return o in 0x3040..0x30FF ||
            o in 0x3400..0x4DBF ||
            o in 0x4E00..0x9FFF ||
            o in 0xAC00..0xD7AF ||
            o in 0x1100..0x11FF
    }

    private val CJK_LANGS = setOf(
        MangaLanguages.JAPANESE,
        MangaLanguages.CHINESE,
        MangaLanguages.KOREAN,
    )
}
