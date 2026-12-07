package dev.mirutime.manga

import org.junit.Assert.assertEquals
import org.junit.Test

class MangaTextNormalizerTest {

    @Test
    fun allCapsEnglishBecomesSentenceCaseWithApostrophesAndPronounIFixed() {
        assertEquals(
            "I'm count frontera's eldest son, lloyd frontera...",
            MangaTextNormalizer.prepareForTranslation("I''M COUNT FRONTERA''S ELDEST SON, LLOYD FRONTERA...", "en"),
        )
    }

    @Test
    fun rpgAndUiAcronymsStayUppercase() {
        assertEquals(
            "Give me RP, then.",
            MangaTextNormalizer.prepareForTranslation("GIVE ME RP, THEN.", "en"),
        )
        assertEquals(
            "Intermediate design LV. 6",
            MangaTextNormalizer.prepareForTranslation("INTERMEDIATE DESIGN LV. 6", "en"),
        )
        assertEquals(
            "What? I'm not a dragon though?",
            MangaTextNormalizer.prepareForTranslation("WHAT? I''M NOT A DRAGON THOUGH?", "en"),
        )
    }

    @Test
    fun japaneseNormalizesFullwidthDigitsAndLeavesKanaKanjiUntouched() {
        assertEquals(
            "レベル500のフェンリルを",
            MangaTextNormalizer.prepareForTranslation("レベル５0０のフェンリルを", "ja"),
        )
    }

    @Test
    fun mixedCaseEnglishIsPreserved() {
        assertEquals(
            "Asura.gg/discord",
            MangaTextNormalizer.prepareForTranslation("Asura.gg/discord", "en"),
        )
        assertEquals(
            "To be continued",
            MangaTextNormalizer.prepareForTranslation("To be continued", "en"),
        )
    }

    @Test
    fun prepareForProviderFramesJapaneseForFreeMtOnly() {
        val apheresis = MangaTextNormalizer.prepareForProvider("ざけやがって", "ja", isLlmProvider = false)
        assertEquals("「ふざけやがって」", apheresis.text)
        assertEquals(true, apheresis.wrappedInQuotes)

        val bareU = MangaTextNormalizer.prepareForProvider("う", "ja", isLlmProvider = false)
        assertEquals("「うっ」", bareU.text)
        assertEquals(true, bareU.wrappedInQuotes)

        val bareE = MangaTextNormalizer.prepareForProvider("え", "ja", isLlmProvider = false)
        assertEquals("「えっ」", bareE.text)

        val bareAEl = MangaTextNormalizer.prepareForProvider("あ…", "ja", isLlmProvider = false)
        assertEquals("「あっ…」", bareAEl.text)

        val shout = MangaTextNormalizer.prepareForProvider("やれ!", "ja", isLlmProvider = false)
        assertEquals("「やれ!」", shout.text)
        assertEquals(true, shout.wrappedInQuotes)

        val llm = MangaTextNormalizer.prepareForProvider("ざけやがって", "ja", isLlmProvider = true)
        assertEquals("ざけやがって", llm.text)
        assertEquals(false, llm.wrappedInQuotes)

        val smallYo = MangaTextNormalizer.prepareForProvider("ょし", "ja", isLlmProvider = false)
        assertEquals("「よし」", smallYo.text)

        val smallU = MangaTextNormalizer.prepareForProvider("ぅん", "ja", isLlmProvider = false)
        assertEquals("「うん」", smallU.text)

        val waveHmm = MangaTextNormalizer.prepareForProvider("ぅ〰ん", "ja", isLlmProvider = false)
        assertEquals("「うーん」", waveHmm.text)

        val kanaDash = MangaTextNormalizer.prepareForProvider("う―ん", "ja", isLlmProvider = false)
        assertEquals("「うーん」", kanaDash.text)

        val ttarimee = MangaTextNormalizer.prepareForProvider("ったりめぇだろ", "ja", isLlmProvider = false)
        assertEquals("「あたりまえだろ」", ttarimee.text)

        val llmUntouched = MangaTextNormalizer.prepareForProvider("ょし", "ja", isLlmProvider = true)
        assertEquals("ょし", llmUntouched.text)
        assertEquals(false, llmUntouched.wrappedInQuotes)

        assertEquals("「はっ?」", MangaTextNormalizer.prepareForProvider("は?", "ja", isLlmProvider = false).text)
        assertEquals("「…あっ」", MangaTextNormalizer.prepareForProvider("…あ", "ja", isLlmProvider = false).text)
        assertEquals("「……えっ?」", MangaTextNormalizer.prepareForProvider("……え?", "ja", isLlmProvider = false).text)
        assertEquals("「はぁ？」", MangaTextNormalizer.prepareForProvider("あん？", "ja", isLlmProvider = false).text)
        assertEquals("「……はぁ?」", MangaTextNormalizer.prepareForProvider("……あん?", "ja", isLlmProvider = false).text)
        assertEquals("「待って」", MangaTextNormalizer.prepareForProvider("待て", "ja", isLlmProvider = false).text)
        assertEquals("「待って！」", MangaTextNormalizer.prepareForProvider("待て！", "ja", isLlmProvider = false).text)
        // Real nouns / non-bare forms stay untouched:
        assertEquals("「あんこ」", MangaTextNormalizer.prepareForProvider("あんこ", "ja", isLlmProvider = false).text)
        assertEquals("「待っている」", MangaTextNormalizer.prepareForProvider("待っている", "ja", isLlmProvider = false).text)
        assertEquals("あん？", MangaTextNormalizer.prepareForProvider("あん？", "ja", isLlmProvider = true).text)
    }

    @Test
    fun postProcessTranslationUnwrapsOuterQuotesAndPreservesInnerQuotes() {
        assertEquals(
            "Я мог бы легко убить такого монстра",
            MangaTextNormalizer.postProcessTranslation(
                translated = "\u200B«Я мог бы легко убить такого монстра».",
                source = "僕なら余裕であの程度の魔獣瞬殺出来たけどね",
                wrappedInQuotes = true,
            ),
        )
        assertEquals(
            "Сделай это!",
            MangaTextNormalizer.postProcessTranslation(
                translated = "\"Сделай это!\"",
                source = "やれ!",
                wrappedInQuotes = true,
            ),
        )
        assertEquals(
            "Ну, вам вовсе не обязательно призывать «Божественного Зверя»",
            MangaTextNormalizer.postProcessTranslation(
                translated = "«Ну, вам вовсе не обязательно призывать «Божественного Зверя»».",
                source = "まあ別に『神獣』を",
                wrappedInQuotes = true,
            ),
        )
        // Unmatched trailing closing quote when free MT dropped the opening quote:
        assertEquals(
            "Ну, тебе не обязательно вызывать Божественного Зверя, Основатель Фенрир",
            MangaTextNormalizer.postProcessTranslation(
                translated = "Ну, тебе не обязательно вызывать Божественного Зверя, Основатель Фенрир».",
                source = "まあ別に『神獣・始祖フェンリル』を召喚しなくても",
                wrappedInQuotes = true,
            ),
        )
        assertEquals(
            "Это здорово",
            MangaTextNormalizer.postProcessTranslation(
                translated = "это здорово",
                source = "偉いぞ",
                wrappedInQuotes = true,
            ),
        )
        // Outer closing quote dropped while inner quote pair survives: must strip ONLY outer opening quote.
        assertEquals(
            "Ну, не обязательно призывать «Божественного Зверя»",
            MangaTextNormalizer.postProcessTranslation(
                translated = "«Ну, не обязательно призывать «Божественного Зверя»",
                source = "まあ別に『神獣』",
                wrappedInQuotes = true,
            ),
        )
        // Ellipsis outside closing quote and unmatched German/Russian closing quote “:
        assertEquals(
            "Ах...",
            MangaTextNormalizer.postProcessTranslation(
                translated = "«Ах»...",
                source = "あっ…",
                wrappedInQuotes = true,
            ),
        )
        assertEquals(
            "Привет",
            MangaTextNormalizer.postProcessTranslation(
                translated = "Привет“",
                source = "やあ",
                wrappedInQuotes = true,
            ),
        )
    }
}
