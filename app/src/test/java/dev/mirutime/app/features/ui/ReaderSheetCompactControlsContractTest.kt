package dev.mirutime.app.features.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

// Source wiring for compact controls in reader panels: a missed flag silently
// restores the 48dp settings rows inside the sheet.
class ReaderSheetCompactControlsContractTest {
    private fun source(relative: String): String = sequenceOf(
        File(relative),
        File("app/$relative"),
        File("../$relative"),
    ).firstOrNull { it.isFile }?.readText()
        ?: error("source not found: $relative")

    private fun slice(text: String, start: String, end: String): String {
        val from = text.indexOf(start)
        assertFalse("missing start delimiter: $start", from < 0)
        val to = text.indexOf(end, from + start.length)
        assertFalse("missing end delimiter: $end", to <= from)
        return text.substring(from, to)
    }

    @Test
    fun `style controls pass compact only when hosted in a sheet`() {
        val controls = source(
            "feature-reader/src/main/java/dev/mirutime/feature/reader/ui/ReaderStyleControls.kt",
        )
        assertEquals(
            "8 sliders + 9 style switches + 4 reading switches",
            21,
            controls.split("compact = hostedInSheet").size - 1,
        )
        val autoScroll = slice(controls, "private fun AutoScrollSpeedRow(", "// One Style block")
        assertFalse(autoScroll.contains("compact"))
        val mangaSettings = slice(controls, "fun MangaReadingControls(", "private fun AutoScrollSpeedRow(")
        assertFalse(mangaSettings.contains("compact"))
    }

    @Test
    fun `reader sheets pass compact true to their rows`() {
        val panels = source(
            "feature-reader/src/main/java/dev/mirutime/feature/reader/ui/ReaderPanels.kt",
        )
        assertEquals(3, panels.split("compact = true").size - 1)
        // Style sheet and More sheet must keep handing hostedInSheet = true
        // to their controls, or every compact flag above silently goes unused.
        assertEquals(2, panels.split("hostedInSheet = true").size - 1)

        val manga = source(
            "feature-reader/src/main/java/dev/mirutime/feature/reader/ui/ReaderMangaSettings.kt",
        )
        assertEquals(4, manga.split("compact = true").size - 1)

        val tts = source(
            "feature-tts/src/main/java/dev/mirutime/feature/tts/ui/TtsSettingsPanel.kt",
        )
        assertEquals(6, tts.split("compact = true").size - 1)
        assertEquals(2, tts.split("scale = MiruSliderScale.Compact").size - 1)

        val autoscroll = source(
            "feature-reader/src/main/java/dev/mirutime/feature/reader/ui/ReaderAutoscroll.kt",
        )
        assertEquals(1, autoscroll.split("scale = MiruSliderScale.Plate").size - 1)

        val ttsPlayer = source(
            "feature-tts/src/main/java/dev/mirutime/feature/tts/ui/TtsPlayerContent.kt",
        )
        assertEquals(2, ttsPlayer.split("scale = MiruSliderScale.Plate").size - 1)
    }

    @Test
    fun `reader settings page keeps standard density`() {
        val screen = source(
            "app/src/main/java/dev/mirutime/app/features/settings/ui/ReaderSettingsScreen.kt",
        )
        assertFalse(screen.contains("compact"))
        assertFalse(screen.contains("hostedInSheet"))
    }
}
