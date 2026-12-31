package dev.mirutime.app.features.dashboard.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Source wiring: UpdateRow's badge and next-chapter label must share the
// content-width pair layout, not equal weights capped at half the row.
class UpdatesRowLayoutContractTest {
    private fun source(relative: String): String = sequenceOf(
        File(relative),
        File("app/$relative"),
    ).firstOrNull { it.isFile }?.readText()
        ?: error("source not found: $relative")

    @Test
    fun `update row pairs the badge and next chapter by content width`() {
        val screen = source(
            "src/main/java/dev/mirutime/app/features/dashboard/ui/UpdatesScreen.kt",
        )
        // UpdateRow is the last function in the file.
        val row = screen.substringAfter("fun UpdateRow(", "")
        assertTrue("UpdateRow not found", row.isNotEmpty())
        assertTrue(row.contains("MiruContentPairRow("))
        assertFalse(row.contains("weight(1f, fill = false)"))
        assertTrue(row.contains("card_next_ch_fmt"))
    }
}
