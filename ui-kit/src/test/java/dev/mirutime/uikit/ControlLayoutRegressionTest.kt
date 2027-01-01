package dev.mirutime.uikit

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Source wiring checks complement JVM geometry tests; neither is device evidence.
class ControlLayoutRegressionTest {
    private fun source(name: String): String = sequenceOf(
        File("src/main/java/dev/mirutime/uikit/$name.kt"),
        File("ui-kit/src/main/java/dev/mirutime/uikit/$name.kt"),
    ).first { it.isFile }.readText()

    @Test
    fun `chip reserves a minimum target independently of its intrinsic face`() {
        val chip = source("FilterChips").substringAfter("fun MiruFilterChip(")
            .substringBefore("fun MiruChipFlow(")
        assertFalse("The old 40dp outer chip clips the minimum target", chip.contains(".height(40.dp)"))
        assertTrue(chip.contains("minimumInteractiveComponentSize()"))
        assertTrue(chip.contains("touchTarget: Dp = compactTouchTarget(MiruSize.RowCompact)"))
        assertTrue(chip.contains("LocalMinimumInteractiveComponentSize provides touchTarget"))
        assertTrue(chip.contains("heightIn(min = MiruSize.RowCompact)"))
    }

    @Test
    fun `a long section summary cannot collapse its header title`() {
        // A preset's text filter can be hundreds of characters; measured
        // unweighted it took the whole row and left the title at zero width,
        // rendering it one character per line.
        val sheet = source("AppBottomSheet").substringAfter("private fun CollapsibleSheetSection(")
            .substringBefore("private fun Modifier.sheetScrollIndicator(")
        assertTrue(sheet.contains("contentAlignment = Alignment.CenterEnd"))
        assertTrue(sheet.contains(".weight(1f)"))
        assertTrue(source("MiruPickerRows").contains("overflow = TextOverflow.Ellipsis"))
    }

    @Test
    fun `sheet budgets the native handle and owns navigation insets inside the cap`() {
        val sheet = source("AppBottomSheet")
        assertFalse("A screen-height cap on only the inner column is not a whole-sheet cap", sheet.contains("LocalConfiguration.current.screenHeightDp"))
        assertTrue(sheet.contains("BoxWithConstraints"))
        assertTrue(sheet.contains("sheetContentMaxHeight("))
        assertTrue(sheet.contains("MiruSize.SheetHandleBox"))
        assertTrue(sheet.contains("onSizeChanged"))
        assertTrue(sheet.contains("contentWindowInsets = { WindowInsets(0) }"))
        assertTrue(sheet.contains("windowInsetsPadding(WindowInsets.navigationBars)"))
    }

    @Test
    fun `section header trailing action shares the half-width budget`() {
        // Unbounded trailing took the row at 200% font and left the title a few
        // characters wide, stacking it one character per line.
        val header = source("SectionHeader").substringAfter("private fun HeaderRow(")
        val capped = header.split("widthIn(max = maxActionWidth)").size - 1
        assertEquals("both the action label and trailing stay inside the budget", 2, capped)
    }

    @Test
    fun `settings page centers its bounded column without changing caller padding`() {
        val page = source("SettingsRows").substringAfter("fun SettingsPage(")
            .substringBefore("private fun RowTexts(")
        assertTrue(page.contains("Alignment.TopCenter"))
        assertTrue(page.contains("widthIn(max = MiruSize.ContentMaxWidth)"))
        assertTrue(page.contains("contentPadding.calculateTopPadding() + MiruSpace.Xs"))
        assertTrue(page.contains("contentPadding.calculateBottomPadding() + MiruSize.Touch"))
    }

    @Test
    fun `section action truncates instead of squeezing the title`() {
        // The dense strip is deliberately single-line; the half-width budget
        // keeps a long action from collapsing the title at 200% font, and the
        // ellipsis keeps the truncation readable instead of mid-glyph.
        val header = source("SectionHeader").substringAfter("private fun HeaderRow(")
        val action = header.substringAfter("if (actionLabel != null && onAction != null)")
            .substringBefore("trailing?.let")
        assertTrue(action.contains("maxLines = 1"))
        assertTrue(action.contains("overflow = TextOverflow.Ellipsis"))
    }

    @Test
    fun `slider geometry comes from its scale`() {
        val slider = source("MiruSlider")
        assertTrue(
            slider.contains(
                "enum class MiruSliderScale(val lane: Dp, val track: Dp, val thumbRadius: Dp)",
            ),
        )
        assertTrue(slider.contains("scale.thumbRadius.toPx()"))
        assertTrue(slider.contains("scale.track.toPx()"))
        assertTrue(slider.contains("val laneHeight = scale.lane"))
        assertTrue(slider.contains("if (scale == MiruSliderScale.Plate)"))
        assertTrue(slider.contains("CompactSliderContrastAlpha"))
        assertFalse("compact is a scale now", slider.contains("compact: Boolean"))
    }

    @Test
    fun `compact switch row tightens the row without a touch-size provider`() {
        val rows = source("SettingsRows")
        val switch = rows.substringAfter("fun SettingsSwitchRow(")
            .substringBefore("fun SettingsValueRow(")
        assertTrue(
            switch.contains(
                "defaultMinSize(minHeight = if (compact) MiruSize.RowCompact else MiruSize.Row)",
            ),
        )
        assertTrue(switch.contains("vertical = if (compact) MiruSpace.Xs else MiruPad.RowV"))
        assertFalse(switch.contains("CompositionLocalProvider"))
    }

    @Test
    fun `compact slider row delegates to the shared compact row`() {
        val rows = source("SettingsRows")
        val slider = rows.substringAfter("fun SettingsSliderRow(")
            .substringBefore("fun MiruLabeledSliderRow(")
        assertTrue(slider.contains("MiruLabeledSliderRow("))
        assertTrue(slider.contains("scale = MiruSliderScale.Compact"))
        val labeled = rows.substringAfter("fun MiruLabeledSliderRow(")
            .substringBefore("fun SettingsTextField(")
        assertTrue(labeled.contains("isLargeText()"))
        assertTrue(labeled.contains("Modifier.weight(1.75f)"))
    }

    @Test
    fun `cover badge labels use content widths instead of equal weights`() {
        val coverBox = source("BookCard").substringAfter("private fun CoverBox(")
            .substringBefore("private fun SourceProgressRow(")
        assertFalse(
            "Equal weights cap each badge at half the row",
            coverBox.contains("weight(1f, fill = false)"),
        )
        assertTrue(coverBox.contains("MiruContentPairRow("))
    }

    @Test
    fun `top-end badge and rating share one row with the rating protected`() {
        val coverBox = source("BookCard").substringAfter("private fun CoverBox(")
            .substringBefore("private fun SourceProgressRow(")
        val branch = coverBox
            .substringAfter("if (badges.topRightRating != null && badges.topRight != null)")
            .substringBefore("} else if (badges.topRightRating != null)")
        assertTrue(branch.contains("MiruContentPairRow("))
        assertTrue(branch.contains("protectRight = true"))
        assertTrue(branch.contains("first = { MiruBadgeLabel(text = badges.topRight) }"))
        assertTrue(branch.contains("second = { MiruRatingLabel(text = badges.topRightRating) }"))
    }

    @Test
    fun `source rows share one content-width layout`() {
        val bookCard = source("BookCard")
        val listCard = bookCard.substringAfter("private fun ListCard(")
            .substringBefore("internal data class CoverBadges")
        assertTrue(listCard.contains("SourceProgressRow("))
        assertFalse(listCard.contains("weight(1f, fill = false)"))

        val statusRow = bookCard.substringAfter("private fun StatusRow(")
            .substringBefore("private fun BoxScope.OnCoverTitle(")
        assertTrue(statusRow.contains("SourceProgressRow("))
        assertFalse(statusRow.contains("weight(1f, fill = false)"))
    }

    @Test
    fun `settings values can wrap instead of clipping at 200 percent`() {
        val rows = source("SettingsRows").substringAfter("fun SettingsValueRow(")
            .substringBefore("// Slider with")
        assertFalse(rows.contains("maxLines = 1"))
    }
}
