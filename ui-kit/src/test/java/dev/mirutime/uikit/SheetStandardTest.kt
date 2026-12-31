package dev.mirutime.uikit

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Source wiring checks for the shared sheet shell and its collapsible section.
class SheetStandardTest {
    private fun source(name: String): String = sequenceOf(
        File("src/main/java/dev/mirutime/uikit/$name.kt"),
        File("ui-kit/src/main/java/dev/mirutime/uikit/$name.kt"),
    ).first { it.isFile }.readText()

    @Test
    fun `sections start collapsed`() {
        val section = source("AppBottomSheet").substringAfter("fun SheetSection(")
        assertTrue(section.contains("initiallyExpanded: Boolean = false"))
    }

    @Test
    fun `expanding a section scrolls it into view`() {
        val section = source("AppBottomSheet").substringAfter("fun SheetSection(")
        assertTrue(section.contains("BringIntoViewRequester"))
        assertTrue(section.contains("bringIntoViewRequester(requester)"))
        assertTrue(section.contains("requester.bringIntoView()"))
        assertTrue(section.contains("AnimatedVisibility"))
    }

    @Test
    fun `sheet header uses a compact handle and a compact title`() {
        val sheet = source("AppBottomSheet")
        assertFalse(sheet.contains("BottomSheetDefaults.DragHandle()"))
        assertTrue(sheet.contains("MiruSize.SheetHandleBox"))
        assertFalse(sheet.contains("typography.titleLarge"))
    }

    @Test
    fun `sheet content scales with the submenu density and resets it for nested sheets`() {
        val sheet = source("AppBottomSheet")
        assertTrue(sheet.contains("LocalMiruSubmenuScale.current"))
        assertTrue(sheet.contains("submenuDensity(density, submenuScale)"))
        assertTrue(sheet.contains("LocalDensity provides sheetDensity"))
        assertTrue(sheet.contains("LocalMiruSubmenuScale provides 1f"))
        assertTrue(sheet.contains("with(LocalDensity.current) { dragHandleHeightPx.toDp() }"))
    }

    @Test
    fun `sheet footer uses the compact footer role`() {
        val sheet = source("AppBottomSheet")
        assertTrue(sheet.contains("padding(top = MiruPad.FooterV)"))
        assertTrue(sheet.contains("padding(bottom = MiruPad.FooterV)"))
    }

    @Test
    fun `reset is a header action shared by every sheet`() {
        val action = source("SheetHeaderAction")
        assertTrue(action.contains("fun SheetHeaderAction("))
        assertTrue(action.contains("minimumInteractiveComponentSize()"))
        assertTrue(action.contains("MiruSize.Control"))
    }
}
