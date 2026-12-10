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

enum class ContextOverrideMode(
    val translationKey: String,
    val badgeLabel: String
) {
    DEFAULT("easykeybind.context_override.default", "Default"),
    UNIVERSAL("easykeybind.context_override.universal", "UNIVERSAL*"),
    IN_GAME("easykeybind.context_override.in_game", "IN_GAME*"),
    GUI("easykeybind.context_override.gui", "GUI*")
}

enum class IgnoreExecutionTiming(
    val translationKey: String,
    val badgeLabel: String
) {
    ALWAYS_ON_PRESS("easykeybind.ignore_timing.always_on_press", "ALWAYS"),
    BEFORE_OPEN("easykeybind.ignore_timing.before_open", "BEFORE"),
    ON_OPEN("easykeybind.ignore_timing.on_open", "ON OPEN"),
    ON_CLOSE("easykeybind.ignore_timing.on_close", "ON CLOSE")
}

enum class FirstRunPresetChoice {
    NONE,
    RECOMMENDED,
    DEFAULT
}

enum class RuleScope(
    val translationKey: String,
    val badgeLabel: String
) {
    ANY("easykeybind.smart_rule.scope.any", "ANY"),
    IN_GAME("easykeybind.smart_rule.scope.in_game", "IN_GAME"),
    GUI("easykeybind.smart_rule.scope.gui", "GUI")
}

enum class ConditionType(
    val translationKey: String,
    val descriptionKey: String
) {
    HOLDING_ITEM(
        "easykeybind.smart_rule.type.holding_item",
        "easykeybind.smart_rule.type.holding_item.desc"
    ),
    INVENTORY_CURIOS(
        "easykeybind.smart_rule.type.inventory_curios",
        "easykeybind.smart_rule.type.inventory_curios.desc"
    ),
    RIDING_ENTITY(
        "easykeybind.smart_rule.type.riding_entity",
        "easykeybind.smart_rule.type.riding_entity.desc"
    ),
    GUI_SCREEN(
        "easykeybind.smart_rule.type.gui_screen",
        "easykeybind.smart_rule.type.gui_screen.desc"
    ),
    EFFECTS(
        "easykeybind.smart_rule.type.effects",
        "easykeybind.smart_rule.type.effects.desc"
    ),
    ENTITY_TARGET_NEARBY(
        "easykeybind.smart_rule.type.entity_target_nearby",
        "easykeybind.smart_rule.type.entity_target_nearby.desc"
    ),
    BLOCK(
        "easykeybind.smart_rule.type.block",
        "easykeybind.smart_rule.type.block.desc"
    ),
    PLAYER_STATE(
        "easykeybind.smart_rule.type.player_state",
        "easykeybind.smart_rule.type.player_state.desc"
    )
}

enum class HandFilter(val translationKey: String) {
    EITHER_HAND("easykeybind.smart_rule.hand.either"),
    MAIN_HAND("easykeybind.smart_rule.hand.main"),
    OFF_HAND("easykeybind.smart_rule.hand.off")
}

enum class InventoryScope(val translationKey: String) {
    ANY_INVENTORY("easykeybind.smart_rule.inv.any"),
    CURIOS_EQUIPPED("easykeybind.smart_rule.inv.curios"),
    INVENTORY_AND_CURIOS("easykeybind.smart_rule.inv.both"),
    HOVERED_SLOT_GUI("easykeybind.smart_rule.inv.hovered")
}

enum class EntityCheckMode(val translationKey: String) {
    LOOKING_AT("easykeybind.smart_rule.entity.looking_at"),
    NEARBY("easykeybind.smart_rule.entity.nearby")
}

enum class BlockCheckMode(val translationKey: String) {
    LOOKING_AT("easykeybind.smart_rule.block.looking_at"),
    STANDING_ON("easykeybind.smart_rule.block.standing_on"),
    NEARBY("easykeybind.smart_rule.block.nearby")
}

data class VisibilityCondition(
    val type: ConditionType,
    val targets: List<String> = emptyList(),
    val inverted: Boolean = false,
    val handFilter: HandFilter = HandFilter.EITHER_HAND,
    val inventoryScope: InventoryScope = InventoryScope.INVENTORY_AND_CURIOS,
    val entityMode: EntityCheckMode = EntityCheckMode.LOOKING_AT,
    val blockMode: BlockCheckMode = BlockCheckMode.LOOKING_AT,
    val nearbyRadius: Double = 6.0
) {
    fun normalized(): VisibilityCondition? {
        val seen = LinkedHashSet<String>()
        val cleanTargets = mutableListOf<String>()
        for (raw in targets) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            val normalizedToken = if (type == ConditionType.GUI_SCREEN && !trimmed.startsWith("#")) {
                trimmed
            } else {
                trimmed.lowercase()
            }
            val dedupKey = normalizedToken.lowercase()
            if (seen.add(dedupKey)) {
                cleanTargets += normalizedToken
            }
        }
        if (cleanTargets.isEmpty()) return null
        val maxRadius = if (type == ConditionType.BLOCK) 16.0 else 32.0
        val clampedRadius = nearbyRadius.coerceIn(1.0, maxRadius)
        return copy(
            targets = cleanTargets,
            nearbyRadius = clampedRadius
        )
    }
}

data class RuleGroup(
    val scope: RuleScope = RuleScope.ANY,
    val conditions: List<VisibilityCondition> = emptyList()
) {
    val isEmpty: Boolean
        get() = conditions.isEmpty()

    fun normalized(): RuleGroup? {
        val cleanConditions = conditions.mapNotNull { it.normalized() }
        if (cleanConditions.isEmpty()) return null
        return copy(conditions = cleanConditions)
    }
}

data class SmartRuleCondition(
    val groups: List<RuleGroup> = emptyList()
) {
    val isEmpty: Boolean
        get() = groups.isEmpty() || groups.all { it.isEmpty }

    val totalConditionCount: Int
        get() = groups.sumOf { it.conditions.size }

    fun normalized(): SmartRuleCondition? {
        val cleanGroups = groups.mapNotNull { it.normalized() }
        if (cleanGroups.isEmpty()) return null
        return SmartRuleCondition(groups = cleanGroups)
    }
}

data class ItemDescriptor(
    val itemId: String,
    val modId: String,
    val tags: Set<String> = emptySet()
)

data class EntityDescriptor(
    val entityId: String,
    val modId: String,
    val tags: Set<String> = emptySet(),
    val distance: Double = 0.0,
    val isInteractable: Boolean = false
)

data class BlockDescriptor(
    val blockId: String,
    val modId: String,
    val tags: Set<String> = emptySet(),
    val isAir: Boolean = false,
    val isInteractable: Boolean = false,
    val distance: Double = 0.0
)

data class EffectDescriptor(
    val effectId: String,
    val modId: String
)

data class ScreenDescriptor(
    val className: String,
    val simpleName: String,
    val modId: String
)

data class PlayerStateSnapshot(
    val onGround: Boolean = false,
    val isMoving: Boolean = false,
    val isSprinting: Boolean = false,
    val isCrouching: Boolean = false,
    val isSwimming: Boolean = false,
    val isInWater: Boolean = false,
    val isInLava: Boolean = false,
    val isFallFlying: Boolean = false,
    val onClimbable: Boolean = false,
    val isBlocking: Boolean = false,
    val isUsingItem: Boolean = false,
    val isPassenger: Boolean = false,
    val isCrawling: Boolean = false
) {
    val isStanding: Boolean
        get() = onGround && !isSprinting && !isCrouching && !isSwimming && !isFallFlying && !isCrawling

    val isWalking: Boolean
        get() = isStanding && isMoving

    val isAirborne: Boolean
        get() = !onGround
}

data class PlayerRuleContext(
    val isScreenOpen: Boolean = false,
    val mainHandItem: ItemDescriptor? = null,
    val offHandItem: ItemDescriptor? = null,
    val inventoryItems: List<ItemDescriptor> = emptyList(),
    val curiosItems: List<ItemDescriptor> = emptyList(),
    val hoveredSlotItem: ItemDescriptor? = null,
    val ridingEntity: EntityDescriptor? = null,
    val currentScreen: ScreenDescriptor? = null,
    val activeEffects: List<EffectDescriptor> = emptyList(),
    val lookedAtEntity: EntityDescriptor? = null,
    val nearbyEntities: List<EntityDescriptor> = emptyList(),
    val lookedAtBlock: BlockDescriptor? = null,
    val standingOnBlock: BlockDescriptor? = null,
    val nearbyBlocks: List<BlockDescriptor> = emptyList(),
    val playerState: PlayerStateSnapshot? = null
)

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
    val defaultModifier: KeyModifierType = KeyModifierType.NONE,
    val customModifier: KeyCode? = null,
    val contextOverride: ContextOverrideMode = ContextOverrideMode.DEFAULT,
    val ignoreTiming: IgnoreExecutionTiming = IgnoreExecutionTiming.BEFORE_OPEN,
    val smartRule: SmartRuleCondition? = null,
    val matchesSmartRuleInCurrentState: Boolean = true
) {
    val hasCustomModifier: Boolean
        get() = customModifier != null && !customModifier.isUnknown

    val hasSmartRule: Boolean
        get() = smartRule != null && !smartRule.isEmpty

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
