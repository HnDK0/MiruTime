package dev.mirutime.app.features.migration.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class MigrationBackActionTest {
    @Test
    fun `results step goes back to books`() {
        assertEquals(
            MigrationBackAction.ToBooks,
            migrationBackAction(MigrationStep.Results, running = false),
        )
    }

    @Test
    fun `books step goes back to the source picker`() {
        assertEquals(
            MigrationBackAction.ToSource,
            migrationBackAction(MigrationStep.Books, running = false),
        )
    }

    @Test
    fun `source step leaves the screen`() {
        assertEquals(
            MigrationBackAction.Exit,
            migrationBackAction(MigrationStep.Source, running = false),
        )
        assertEquals(MigrationBackAction.Exit, migrationBackAction(null, running = false))
    }

    @Test
    fun `a running migration blocks back on every step`() {
        assertEquals(
            MigrationBackAction.Blocked,
            migrationBackAction(null, running = true),
        )
        MigrationStep.entries.forEach { step ->
            assertEquals(
                "step=$step",
                MigrationBackAction.Blocked,
                migrationBackAction(step, running = true),
            )
        }
    }
}
