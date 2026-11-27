package org.ian.easykeybind.core.model

data class RadialSlice(
    val binding: KeyBindingSnapshot,
    val index: Int,
    val startAngleRad: Double,
    val endAngleRad: Double
) {
    val midAngleRad: Double
        get() = (startAngleRad + endAngleRad) * 0.5
}

data class ContextMenuState(
    val slice: RadialSlice,
    val anchorX: Int,
    val anchorY: Int
)

enum class ContextMenuActionType {
    SET_EXCLUSIVE,
    QUICK_ASSIGN,
    OPEN_VIRTUAL_KEYBOARD,
    OPEN_IGNORED_TRIGGERS,
    RESTORE_DEFAULT,
    UNBIND,
    TOGGLE_IGNORE
}
