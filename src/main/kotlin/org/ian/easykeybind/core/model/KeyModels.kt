package org.ian.easykeybind.core.model

enum class KeyInputType {
    KEYBOARD,
    SCANCODE,
    MOUSE
}

data class KeyCode(
    val type: KeyInputType,
    val value: Int,
    val nameKey: String,
    val displayLabel: String
) {
    val isUnknown: Boolean
        get() = value < 0

    companion object {
        val UNKNOWN = KeyCode(
            type = KeyInputType.KEYBOARD,
            value = -1,
            nameKey = "key.keyboard.unknown",
            displayLabel = "None"
        )
    }
}

enum class KeyModifierType(
    val translationKey: String,
    val shortLabel: String
) {
    NONE("easykeybind.modifier.none", "No Modifier"),
    SHIFT("easykeybind.modifier.shift", "Shift"),
    RIGHT_SHIFT("easykeybind.modifier.right_shift.short", "R-Shift"),
    CONTROL("easykeybind.modifier.ctrl", "Ctrl"),
    RIGHT_CONTROL("easykeybind.modifier.right_ctrl.short", "R-Ctrl"),
    ALT("easykeybind.modifier.alt", "Alt"),
    RIGHT_ALT("easykeybind.modifier.right_alt.short", "R-Alt");

    fun formatWithKey(keyDisplay: String): String = when (this) {
        NONE -> keyDisplay
        SHIFT -> "Shift + $keyDisplay"
        RIGHT_SHIFT -> "R-Shift + $keyDisplay"
        CONTROL -> "Ctrl + $keyDisplay"
        RIGHT_CONTROL -> "R-Ctrl + $keyDisplay"
        ALT -> "Alt + $keyDisplay"
        RIGHT_ALT -> "R-Alt + $keyDisplay"
    }

    companion object {
        private val PRIORITY = listOf(
            RIGHT_ALT,
            RIGHT_CONTROL,
            RIGHT_SHIFT,
            CONTROL,
            SHIFT,
            ALT
        )

        fun resolveActive(activeModifiers: Set<KeyModifierType>): KeyModifierType {
            return PRIORITY.firstOrNull { it in activeModifiers } ?: NONE
        }

        fun orderedActive(activeModifiers: Set<KeyModifierType>): List<KeyModifierType> {
            if (activeModifiers.isEmpty()) return emptyList()
            return PRIORITY.filter { it in activeModifiers }
        }
    }
}

data class VirtualInputId(
    val type: KeyInputType,
    val code: Int
)

data class ModifierFilter(
    val standard: KeyModifierType = KeyModifierType.NONE,
    val customKey: KeyCode? = null
) {
    val isCustom: Boolean
        get() = customKey != null && !customKey.isUnknown

    fun formatWithKey(keyDisplay: String): String {
        val custom = customKey
        return if (custom != null && !custom.isUnknown) {
            "${custom.displayLabel} + $keyDisplay"
        } else {
            standard.formatWithKey(keyDisplay)
        }
    }

    fun matchesCustomKey(key: KeyCode?): Boolean {
        val custom = customKey ?: return false
        if (custom.isUnknown || key == null || key.isUnknown) return false
        return custom.type == key.type && custom.value == key.value
    }

    fun isSameModifier(other: ModifierFilter): Boolean {
        val thisCustom = customKey?.takeUnless { it.isUnknown }
        val otherCustom = other.customKey?.takeUnless { it.isUnknown }
        return if (thisCustom != null || otherCustom != null) {
            thisCustom != null &&
                otherCustom != null &&
                thisCustom.type == otherCustom.type &&
                thisCustom.value == otherCustom.value
        } else {
            standard == other.standard
        }
    }
}

enum class KeyContextType {
    IN_GAME,
    GUI,
    UNIVERSAL,
    OTHER;

    fun conflictsWith(other: KeyContextType): Boolean {
        if (this == UNIVERSAL || other == UNIVERSAL || this == OTHER || other == OTHER) return true
        return this == other
    }
}

data class KeyBindingSnapshot(
    val id: String,
    val categoryId: String,
    val modId: String,
    val modDisplayName: String,
    val key: KeyCode,
    val modifier: KeyModifierType,
    val context: KeyContextType,
    val contextLabel: String = context.name,
    val isActiveInCurrentState: Boolean,
    val isIgnored: Boolean,
    val isDefault: Boolean,
    val allowWhenScreenOpen: Boolean = false,
    val defaultKey: KeyCode = key,
    val customModifier: KeyCode? = null
) {
    val hasCustomModifier: Boolean
        get() = customModifier != null && !customModifier.isUnknown

    fun matchesFilter(filter: ModifierFilter): Boolean {
        val custom = filter.customKey
        return if (custom != null && !custom.isUnknown) {
            customModifier != null &&
                !customModifier.isUnknown &&
                customModifier.type == custom.type &&
                customModifier.value == custom.value
        } else {
            !hasCustomModifier && modifier == filter.standard
        }
    }

    fun formatCombo(keyDisplay: String = key.displayLabel): String {
        val custom = customModifier
        return if (custom != null && !custom.isUnknown) {
            "${custom.displayLabel} + $keyDisplay"
        } else {
            modifier.formatWithKey(keyDisplay)
        }
    }

    fun matchesInput(inputKey: KeyCode, activeModifiers: Set<KeyModifierType>): Boolean {
        if (key.isUnknown || inputKey.isUnknown) return false
        if (key.type != inputKey.type || key.value != inputKey.value) return false
        if (hasCustomModifier) return false
        return modifier == KeyModifierType.resolveActive(activeModifiers)
    }
}
