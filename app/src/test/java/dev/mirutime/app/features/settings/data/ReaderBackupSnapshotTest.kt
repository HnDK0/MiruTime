package dev.mirutime.app.features.settings.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderBackupSnapshotTest {

    @Test
    fun `legacy tts values become strings without losing the value`() {
        assertEquals("1.25", backupPrefText(1.25f))
        assertEquals("true", backupPrefText(true))
        assertEquals("0", backupPrefText(0))
        assertEquals("plain", backupPrefText("plain"))
        assertNull(backupPrefText(null))
    }

    @Test
    fun `snapshot keeps only requested keys and drops unsupported types`() {
        val all = mapOf<String, Any?>(
            "settings_speed" to 1.5f,
            "settings_auto_next" to false,
            "session" to "v=1&book=book",
            "settings_saved_voices" to setOf("a", "b"),
            "unrelated" to "skip",
        )

        val snapshot = backupPrefsValues(
            all,
            setOf(
                "settings_speed",
                "settings_auto_next",
                "session",
                "settings_saved_voices",
            ),
        )

        assertEquals(
            mapOf(
                "settings_speed" to "1.5",
                "settings_auto_next" to "false",
                "session" to "v=1&book=book",
            ),
            snapshot,
        )
    }

    @Test
    fun `restore ignores keys the store does not own`() {
        val restored = restorablePrefs(
            mapOf("mode" to "Paged", "foreign_key" to "x"),
            setOf("mode", "style", "manga_style"),
        )

        assertEquals(mapOf("mode" to "Paged"), restored)
    }
}
