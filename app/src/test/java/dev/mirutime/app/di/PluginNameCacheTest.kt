package dev.mirutime.app.di

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginNameCacheTest {

    @Test
    fun `round trip keeps every id and name`() {
        val names = linkedMapOf(
            "novelfull" to "NovelFull",
            "jaomix" to "Jaomix",
            "ranobehub" to "RanobeHub — Новеллы",
            "odd" to "a=b\nc",
        )

        assertEquals(names, PluginNameCache.decode(PluginNameCache.encode(names)))
    }

    @Test
    fun `blank names are not stored`() {
        val encoded = PluginNameCache.encode(mapOf("novelfull" to "NovelFull", "empty" to " "))

        assertEquals(mapOf("novelfull" to "NovelFull"), PluginNameCache.decode(encoded))
    }

    @Test
    fun `missing or corrupt storage decodes to nothing`() {
        assertTrue(PluginNameCache.decode(null).isEmpty())
        assertTrue(PluginNameCache.decode("").isEmpty())
        assertTrue(PluginNameCache.decode("NovelFull").isEmpty())
        assertTrue(PluginNameCache.decode("broken=%zz").isEmpty())
    }
}
