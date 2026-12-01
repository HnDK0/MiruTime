package li.joye.yakuyomi.engine

import org.junit.Assert.assertEquals
import org.junit.Test

/** Line joining: CJK joins directly, English/Korean get a space, a trailing hyphen rejoins a word. */
class JoinLinesTest {

    @Test fun japanese_lines_join_without_space() {
        assertEquals("その通りじゃ。", joinLines(listOf("その通", "りじゃ。")))
    }

    @Test fun english_lines_join_with_space() {
        assertEquals(
            "ANYWAY, TODAY IS NO DIFFERENT FROM THE MISERABLE PAST,",
            joinLines(listOf("ANYWAY, TODAY IS NO", "DIFFERENT FROM THE", "MISERABLE PAST,")),
        )
    }

    @Test fun hyphenated_word_is_rejoined() {
        assertEquals("NO DIFFERENT", joinLines(listOf("NO DIF-", "FERENT")))
        assertEquals("WAIT - NO", joinLines(listOf("WAIT -", "NO")))
    }

    @Test fun korean_lines_join_with_space() {
        assertEquals("오늘도 다르지 않다", joinLines(listOf("오늘도", "다르지 않다")))
    }

    @Test fun blank_lines_are_skipped() {
        assertEquals("HELLO THERE", joinLines(listOf(" HELLO ", "", "THERE")))
    }

    @Test fun fullwidth_and_extension_cjk_join_without_space() {
        // Fullwidth punctuation is CJK-adjacent in joinLines; extension B char should also join directly.
        assertEquals("ＡＢ", joinLines(listOf("Ａ", "Ｂ")))
        assertEquals("\u3400\u4E00", joinLines(listOf("\u3400", "\u4E00")))
    }

    @Test fun latin_hyphen_rejoin_keeps_normal_space() {
        assertEquals("DIFFERENT FROM", joinLines(listOf("DIF-", "FERENT", "FROM")))
    }
}
