package dev.mirutime.manga

import org.junit.Assert.assertEquals
import org.junit.Test

class OcrScriptTest {

    @Test fun keepsLatinDigitsAndPunctuation() {
        assertEquals("IT'S 100% TRUE!", OcrScript.latinOnly("IT'S 100% TRUE!"))
    }

    @Test fun keepsAccentedLatin() {
        assertEquals("CAFÉ", OcrScript.latinOnly("CAFÉ"))
    }

    @Test fun dropsCjkKanaHangulAndEmoji() {
        assertEquals("KING", OcrScript.latinOnly("KING烤かな한😀"))
    }

    @Test fun dropsCyrillicAndGreek() {
        assertEquals("ABC", OcrScript.latinOnly("АБВABCΩ"))
    }

    @Test fun blankWhenNothingLatinRemains() {
        assertEquals("", OcrScript.latinOnly("烤かな한"))
    }
}
