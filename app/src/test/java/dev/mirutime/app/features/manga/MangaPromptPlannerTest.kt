package dev.mirutime.app.features.manga

import dev.mirutime.app.features.settings.data.NovelPrompt
import dev.mirutime.translator.ProviderId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaPromptPlannerTest {

    @Test
    fun `non llm providers get null prompt`() {
        val novel = NovelPrompt("book", "Title", "Be concise", append = false)
        assertNull(MangaPromptPlanner.resolvePrompt(ProviderId.GOOGLE_PA, "Style", novel))
        assertNull(MangaPromptPlanner.resolvePrompt(ProviderId.DEEPL, "Style", novel))
        assertNull(MangaPromptPlanner.resolvePrompt(ProviderId.YANDEX_CLOUD, "Style", novel))
    }

    @Test
    fun `blank custom prompts use manga default prompt`() {
        val spec = MangaPromptPlanner.resolvePrompt(ProviderId.OPENAI, "   ", null)
        assertNotNull(spec)
        assertEquals(MangaPromptPlanner.MANGA_DEFAULT_PROMPT, spec!!.text)
        assertEquals("manga-default-1", spec.version)
    }

    @Test
    fun `custom manga prompt appends contract suffix and supports book override`() {
        val book = NovelPrompt("book", "Title", "Keep honorifics", append = true)
        val appended = MangaPromptPlanner.resolvePrompt(ProviderId.GEMINI, "Casual spoken Russian", book)!!
        assertTrue(appended.text.contains("Casual spoken Russian"))
        assertTrue(appended.text.contains("Keep honorifics"))
        assertTrue(appended.text.endsWith(MangaPromptPlanner.MANGA_CONTRACT_SUFFIX))
        assertEquals("manga-custom-1", appended.version)

        val replaced = MangaPromptPlanner.resolvePrompt(
            ProviderId.ANTHROPIC,
            "Global style",
            book.copy(append = false),
        )!!
        assertTrue(replaced.text.startsWith("Keep honorifics"))
        assertTrue(!replaced.text.contains("Global style"))
        assertTrue(replaced.text.endsWith(MangaPromptPlanner.MANGA_CONTRACT_SUFFIX))
    }
}
