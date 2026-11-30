package dev.mirutime.translator

import dev.mirutime.translator.internal.DEFAULT_PROMPT
import dev.mirutime.translator.internal.jsonInput
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse

class TranslationBudgetTest {

    @Test
    fun `max is sent only when a budget is set`() {
        val bounded = jsonInput(listOf(TranslationUnit("p1-b1", "テスト", maxChars = 12)))
        assertContains(bounded, "\"max\":12")

        val unbounded = jsonInput(listOf(TranslationUnit("p1-b1", "テスト")))
        assertFalse(unbounded.contains("\"max\""), "no budget must mean no max field: $unbounded")
    }

    @Test
    fun `zero budget is not sent`() {
        val out = jsonInput(listOf(TranslationUnit("p1-b2", "テスト", maxChars = 0)))
        assertFalse(out.contains("\"max\""), out)
    }

    @Test
    fun `prompt explains the budget field`() {
        assertContains(DEFAULT_PROMPT.lowercase(), "max")
    }
}
