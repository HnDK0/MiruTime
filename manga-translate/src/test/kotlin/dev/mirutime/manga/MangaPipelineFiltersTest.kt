package dev.mirutime.manga

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaPipelineFiltersTest {

    @Test
    fun punctuationOnlyIsNotTranslatable() {
        assertFalse(MangaPipeline.hasTranslatableText("…"))
        assertFalse(MangaPipeline.hasTranslatableText("!!"))
        assertFalse(MangaPipeline.hasTranslatableText("!?…"))
        assertFalse(MangaPipeline.hasTranslatableText("   "))
        assertFalse(MangaPipeline.hasTranslatableText(""))
    }

    @Test
    fun sfxAndTextAreTranslatable() {
        assertTrue(MangaPipeline.hasTranslatableText("イッ"))
        assertTrue(MangaPipeline.hasTranslatableText("ごっ"))
        assertTrue(MangaPipeline.hasTranslatableText("ゴ"))
        assertTrue(MangaPipeline.hasTranslatableText("А?"))
        assertTrue(MangaPipeline.hasTranslatableText("7"))
    }

    @Test
    fun mixedLineKeepsRegion() {
        assertTrue(MangaPipeline.hasTranslatableText("…Да"))
    }
}
