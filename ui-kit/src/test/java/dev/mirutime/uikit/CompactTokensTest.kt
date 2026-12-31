package dev.mirutime.uikit

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompactTokensTest {

    // Local WCAG ratio: ColorUtils.calculateContrast hits the Android stub
    // (android.graphics.Color) in plain JVM unit tests, like PlateContrastTest.
    private fun luminance(color: Color): Double {
        fun channel(value: Float): Double {
            val v = value.toDouble()
            return if (v <= 0.03928) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(color.red) +
            0.7152 * channel(color.green) +
            0.0722 * channel(color.blue)
    }

    private fun ratio(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    @Test
    fun `compact scale is smaller than the comfortable ladder`() {
        assertEquals(32.dp, MiruSize.RowCompact)
        assertEquals(28.dp, MiruSize.ControlCompact)
        assertEquals(32.dp, MiruSize.ControlCompactLarge)
        assertEquals(24.dp, MiruSize.ChipCompact)

        assertTrue(MiruSize.RowCompact < MiruSize.Row)
        assertTrue(MiruSize.RowCompact < MiruSize.RowDense)
        assertTrue(MiruSize.ControlCompact < MiruSize.Control)
        assertTrue(MiruSize.ControlCompactLarge < MiruSize.Button)
        assertTrue(MiruSize.TileCompact < MiruSize.Tile)
    }

    @Test
    fun `compact slider scale uses the compact ladder`() {
        val compact = MiruSliderScale.Compact
        assertEquals(MiruSize.RowCompact, compact.lane)
        assertEquals(32.dp, compact.lane)
        assertEquals(4.dp, compact.track)
        assertEquals(16.dp, compact.thumbRadius * 2)
        assertEquals(MiruSize.RowCompact, compactTouchTarget(MiruSize.SliderThumbCompact))
        assertTrue(compact.lane < MiruSize.Touch)
    }

    @Test
    fun `standard and plate slider scales are locked`() {
        val standard = MiruSliderScale.Standard
        assertEquals(MiruSize.Touch, standard.lane)
        assertEquals(48.dp, standard.lane)
        assertEquals(8.dp, standard.track)
        assertEquals(13.dp, standard.thumbRadius)

        val plate = MiruSliderScale.Plate
        assertEquals(MiruSize.Chip, plate.lane)
        assertEquals(24.dp, plate.lane)
        assertEquals(MiruSpace.Xxs, plate.track)
        assertEquals(2.dp, plate.track)
        assertEquals(MiruSpace.Xs, plate.thumbRadius)
        assertEquals(4.dp, plate.thumbRadius)
    }

    @Test
    fun `compact slider groove and ring hold contrast on every theme surface`() {
        val themes = listOf(
            "Paper" to (Color(0xFFFBFAF6) to Color(0xFF242622)),
            "Sepia" to (Color(0xFFF6F0E4) to Color(0xFF302D27)),
            "Night" to (Color(0xFF20231F) to Color(0xFFE9E9E1)),
        )
        themes.forEach { (name, pair) ->
            val (surface, onSurface) = pair
            val groove = onSurface.copy(alpha = CompactSliderContrastAlpha).compositedOver(surface)
            assertTrue(
                "$name groove contrast ${ratio(groove, surface)}",
                ratio(groove, surface) >= 3.0,
            )
            if (name == "Paper") {
                val ringOverKnob = onSurface
                    .copy(alpha = CompactSliderContrastAlpha)
                    .compositedOver(Color.White)
                assertTrue(
                    "Paper ring over white knob ${ratio(ringOverKnob, Color.White)}",
                    ratio(ringOverKnob, Color.White) >= 3.0,
                )
            }
        }
        // Photo sheet: Night plate at PlateAlpha over a bright photo pixel.
        val sheet = Color(0xFF20231F).copy(alpha = PlateAlpha).compositedOver(Color(0xFFB8B8B8))
        val edge = Color(0xFFE9E9E1).copy(alpha = CompactSliderContrastAlpha).compositedOver(sheet)
        assertTrue(
            "photo sheet edge contrast ${ratio(edge, sheet)}",
            ratio(edge, sheet) >= 3.0,
        )
    }

    @Test
    fun `compact touch target adds eight dp with floor and cap`() {
        assertEquals(32.dp, compactTouchTarget(0.dp))
        assertEquals(32.dp, compactTouchTarget(20.dp))
        assertEquals(32.dp, compactTouchTarget(24.dp))
        assertEquals(36.dp, compactTouchTarget(28.dp))
        assertEquals(40.dp, compactTouchTarget(32.dp))
        assertEquals(48.dp, compactTouchTarget(40.dp))
        assertEquals(48.dp, compactTouchTarget(44.dp))
        assertEquals(48.dp, compactTouchTarget(48.dp))
        assertEquals(56.dp, compactTouchTarget(56.dp))
    }

    @Test
    fun `touch target is monotonic and keeps large surfaces intact`() {
        var previous = compactTouchTarget(0.dp)
        for (size in 0..80) {
            val current = compactTouchTarget(size.dp)
            assertTrue(
                "touch target must not shrink as the surface grows",
                current >= previous,
            )
            previous = current
        }
        listOf(48, 56, 80).forEach { size ->
            assertEquals(size.dp, compactTouchTarget(size.dp))
        }
    }
}
