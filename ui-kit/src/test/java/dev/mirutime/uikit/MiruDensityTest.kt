package dev.mirutime.uikit

import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Test

class MiruDensityTest {

    @Test
    fun `submenu density scales dp and keeps font scale`() {
        val base = Density(density = 2.5f, fontScale = 1.3f)

        val scaled = submenuDensity(base, 0.8f)

        assertEquals(2.0f, scaled.density, 0.0001f)
        assertEquals(1.3f, scaled.fontScale, 0.0001f)
    }

    @Test
    fun `unit scale is identity`() {
        val base = Density(density = 2.75f, fontScale = 1.15f)

        val same = submenuDensity(base, 1f)

        assertEquals(base.density, same.density, 0.0001f)
        assertEquals(base.fontScale, same.fontScale, 0.0001f)
    }

    @Test
    fun `larger scale multiplies density`() {
        val base = Density(density = 2f, fontScale = 1f)

        val scaled = submenuDensity(base, 1.3f)

        assertEquals(2.6f, scaled.density, 0.0001f)
        assertEquals(1f, scaled.fontScale, 0.0001f)
    }
}
