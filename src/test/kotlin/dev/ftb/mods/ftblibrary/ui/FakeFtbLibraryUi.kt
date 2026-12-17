package dev.ftb.mods.ftblibrary.ui

import java.util.Optional

open class FakeFtbWidget(var visible: Boolean = true) {
    open fun isEnabled(): Boolean = visible
}

open class FakeFtbTextBox(
    var focused: Boolean = false,
    visible: Boolean = true
) : FakeFtbWidget(visible) {
    fun isFocused(): Boolean = focused
}

open class FakeFtbMultilineTextBox(
    var focused: Boolean = false,
    visible: Boolean = true
) : FakeFtbWidget(visible) {
    fun isFocused(): Boolean = focused
}

class FakeFtbNumberTextBox(
    focused: Boolean = false,
    visible: Boolean = true
) : FakeFtbTextBox(focused, visible)

open class FakeFtbPanel(
    val widgets: List<FakeFtbWidget> = emptyList()
) : FakeFtbWidget(true)

class FakeEditStringConfigOverlay(
    val textBox: FakeFtbTextBox
) : FakeFtbPanel(listOf(textBox))

class FakeFtbBaseScreen(
    widgets: List<FakeFtbWidget> = emptyList(),
    val focusedWidget: FakeFtbWidget? = null,
    val modalPanels: List<FakeFtbPanel> = emptyList(),
    val contextMenu: Optional<FakeFtbPanel> = Optional.empty()
) : FakeFtbPanel(widgets)

class FakeFtbScreenWrapper(
    private val wrappedGui: FakeFtbBaseScreen
) {
    fun getGui(): FakeFtbBaseScreen = wrappedGui
}
