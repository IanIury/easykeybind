package org.ian.easykeybind.core

import org.ian.easykeybind.core.conflict.ReflectiveTextInputInspector
import org.ian.easykeybind.core.keyboard.LegendFooterLayout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TextInputAndLegendLayoutTest {

    @AfterTest
    fun tearDown() {
        ReflectiveTextInputInspector.clearCharTypedFallback()
    }

    // --- FTB Library / FTB Quests reflection tests ---

    @Test
    fun `detects focused FTB TextBox inside nested Panel via getGui`() {
        val textBox = dev.ftb.mods.ftblibrary.ui.FakeFtbTextBox(focused = true, visible = true)
        val innerPanel = dev.ftb.mods.ftblibrary.ui.FakeFtbPanel(widgets = listOf(textBox))
        val baseScreen = dev.ftb.mods.ftblibrary.ui.FakeFtbBaseScreen(widgets = listOf(innerPanel))
        val wrapper = dev.ftb.mods.ftblibrary.ui.FakeFtbScreenWrapper(baseScreen)

        assertTrue(ReflectiveTextInputInspector.isTextInputFocusedObject(wrapper))

        textBox.focused = false
        assertFalse(ReflectiveTextInputInspector.isTextInputFocusedObject(wrapper))
    }

    @Test
    fun `detects anonymous subclass of FTB MultilineTextBox and NumberTextBox`() {
        val anonMulti = object : dev.ftb.mods.ftblibrary.ui.FakeFtbMultilineTextBox(focused = true) {}
        val baseScreen = dev.ftb.mods.ftblibrary.ui.FakeFtbBaseScreen(widgets = listOf(anonMulti))
        val wrapper = dev.ftb.mods.ftblibrary.ui.FakeFtbScreenWrapper(baseScreen)

        assertTrue(ReflectiveTextInputInspector.isTextInputFocusedObject(wrapper))

        val numberBox = dev.ftb.mods.ftblibrary.ui.FakeFtbNumberTextBox(focused = true)
        val screen2 = dev.ftb.mods.ftblibrary.ui.FakeFtbBaseScreen(focusedWidget = numberBox)
        val wrapper2 = dev.ftb.mods.ftblibrary.ui.FakeFtbScreenWrapper(screen2)

        assertTrue(ReflectiveTextInputInspector.isTextInputFocusedObject(wrapper2))
    }

    @Test
    fun `detects FTB EditStringConfigOverlay inside modalPanels`() {
        val modal = dev.ftb.mods.ftblibrary.ui.FakeEditStringConfigOverlay(
            textBox = dev.ftb.mods.ftblibrary.ui.FakeFtbTextBox(focused = false, visible = true)
        )
        val baseScreen = dev.ftb.mods.ftblibrary.ui.FakeFtbBaseScreen(modalPanels = listOf(modal))
        val wrapper = dev.ftb.mods.ftblibrary.ui.FakeFtbScreenWrapper(baseScreen)

        assertTrue(ReflectiveTextInputInspector.isTextInputFocusedObject(wrapper))
    }

    @Test
    fun `ignores invisible FTB TextBox even if focused flag is true`() {
        val hiddenBox = dev.ftb.mods.ftblibrary.ui.FakeFtbTextBox(focused = true, visible = false)
        val baseScreen = dev.ftb.mods.ftblibrary.ui.FakeFtbBaseScreen(widgets = listOf(hiddenBox))
        val wrapper = dev.ftb.mods.ftblibrary.ui.FakeFtbScreenWrapper(baseScreen)

        assertFalse(ReflectiveTextInputInspector.isTextInputFocusedObject(wrapper))
    }

    // --- Generic modded UI detection ---

    private class FakeModSearchBox(var focused: Boolean, var visible: Boolean = true) {
        fun canConsumeInput(): Boolean = focused && visible
    }

    private class FakeYaclStringControllerElement(var inputFieldFocused: Boolean)

    private class FakeCustomModScreen(
        val searchWidget: Any? = null,
        val activeElement: Any? = null
    )

    private class FakeWaystoneRenameScreen
    private class FakeCustomTextEditorScreen

    @Test
    fun `detects generic mod SearchBox and YACL StringControllerElement`() {
        val searchBox = FakeModSearchBox(focused = true)
        val screen = FakeCustomModScreen(searchWidget = searchBox)
        assertTrue(ReflectiveTextInputInspector.isTextInputFocusedObject(screen))

        searchBox.focused = false
        assertFalse(ReflectiveTextInputInspector.isTextInputFocusedObject(screen))

        val yaclElem = FakeYaclStringControllerElement(inputFieldFocused = true)
        val yaclScreen = FakeCustomModScreen(activeElement = yaclElem)
        assertTrue(ReflectiveTextInputInspector.isTextInputFocusedObject(yaclScreen))

        yaclElem.inputFieldFocused = false
        assertFalse(ReflectiveTextInputInspector.isTextInputFocusedObject(yaclScreen))
    }

    @Test
    fun `detects text-only dialog screen names automatically`() {
        assertTrue(ReflectiveTextInputInspector.isTextInputFocusedObject(FakeWaystoneRenameScreen()))
        assertTrue(ReflectiveTextInputInspector.isTextInputFocusedObject(FakeCustomTextEditorScreen()))
        assertFalse(ReflectiveTextInputInspector.isTextInputFocusedObject(FakeCustomModScreen()))
    }

    @Test
    fun `charTyped fallback tracks active typing when screen consumes char and clears on click or screen change`() {
        val unknownScreen = FakeCustomModScreen()
        val otherScreen = FakeCustomModScreen()

        // Pre followed by uncanceled Post -> screen did NOT consume char
        ReflectiveTextInputInspector.onCharTypedPre(unknownScreen, canceled = false)
        ReflectiveTextInputInspector.onCharTypedPost(unknownScreen, canceled = false)
        ReflectiveTextInputInspector.onCharTypedFinish(unknownScreen)
        assertFalse(ReflectiveTextInputInspector.isTextInputFocusedObject(unknownScreen))

        // Pre WITHOUT Post -> screen.charTyped returned true!
        ReflectiveTextInputInspector.onCharTypedPre(unknownScreen, canceled = false)
        ReflectiveTextInputInspector.onCharTypedFinish(unknownScreen)
        assertTrue(ReflectiveTextInputInspector.isTextInputFocusedObject(unknownScreen))
        assertFalse(ReflectiveTextInputInspector.isTextInputFocusedObject(otherScreen))

        // Mouse click clears fallback
        ReflectiveTextInputInspector.onMouseClick(unknownScreen)
        assertFalse(ReflectiveTextInputInspector.isTextInputFocusedObject(unknownScreen))

        // Screen change clears fallback
        ReflectiveTextInputInspector.recordCharTypedConsumed(unknownScreen)
        assertTrue(ReflectiveTextInputInspector.isTextInputFocusedObject(unknownScreen))
        ReflectiveTextInputInspector.onScreenChanged(otherScreen)
        assertFalse(ReflectiveTextInputInspector.isTextInputFocusedObject(unknownScreen))
    }

    // --- Legend footer geometry tests ---

    @Test
    fun `VisualKeybindManagerScreen legend footer layout has exact non-overlapping spacing`() {
        val layout = LegendFooterLayout.DEFAULT

        assertEquals(8, layout.paddingTop)
        assertEquals(8, layout.paddingBottom)
        assertEquals(12, layout.paddingHorizontal)
        assertEquals(10, layout.rowGap)
        assertTrue(layout.swatchSize in 8..9)
        assertTrue(layout.statusItemGap in 16..20)
        assertEquals(6, layout.pillToLabelGap)
        assertTrue(layout.hintPairGap in 18..22)

        val footerY = 300
        val row1Top = layout.row1Top(footerY)
        val row1Bottom = layout.row1Bottom(footerY)
        val row2Top = layout.row2Top(footerY)
        val row2Bottom = layout.row2Bottom(footerY)
        val footerBottom = footerY + layout.totalHeight

        // Exact paddings & gap, zero overlap
        assertEquals(8, row1Top - footerY)
        assertEquals(10, row2Top - row1Bottom)
        assertEquals(8, footerBottom - row2Bottom)
        assertTrue(row1Bottom < row2Top)
        assertEquals(14, row2Bottom - row2Top)
    }
}
