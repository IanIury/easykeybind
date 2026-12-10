package org.ian.easykeybind.core.model

data class ActionGroupDefinition(
    val id: String,
    val name: String = "",
    val actionIds: List<String> = emptyList()
)

data class RadialEntry(
    val entryId: String,
    val primaryBinding: KeyBindingSnapshot,
    val members: List<KeyBindingSnapshot>,
    val customName: String = "",
    val isAutoGroup: Boolean = false,
    val autoSignature: String? = null
) {
    val isGroup: Boolean
        get() = members.size > 1
}

data class RadialSlice(
    val binding: KeyBindingSnapshot,
    val index: Int,
    val startAngleRad: Double,
    val endAngleRad: Double,
    val entryId: String = binding.id,
    val members: List<KeyBindingSnapshot> = listOf(binding),
    val customGroupName: String = "",
    val isAutoGroup: Boolean = false,
    val autoSignature: String? = null
) {
    val midAngleRad: Double
        get() = (startAngleRad + endAngleRad) * 0.5

    val isGroup: Boolean
        get() = members.size > 1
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
    TOGGLE_IGNORE,
    SET_IGNORE_TIMING,
    SET_CONTEXT_OVERRIDE,
    SET_SMART_RULE,
    MANAGE_GROUP
}
