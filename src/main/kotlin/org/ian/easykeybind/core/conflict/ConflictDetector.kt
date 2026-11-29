package org.ian.easykeybind.core.conflict

import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyContextType
import org.ian.easykeybind.core.model.KeyModifierType

data class ConflictDetectionResult(
    val pressedKey: KeyCode,
    val activeModifier: KeyModifierType,
    val conflictingBindings: List<KeyBindingSnapshot>,
    val activeCustomModifier: KeyCode? = null
)

/**
 * Pure, deterministic conflict resolution logic decoupled from Minecraft/NeoForge APIs.
 *
 * A conflict ONLY occurs when >= 2 KeyMappings:
 * 1. Share the exact same KeyCode and effective active modifier (Standard, Right-Side, or Custom Key Chord).
 * 2. Are compatible with the current open-screen vs in-game state (hide GUI in-game; hide IN_GAME when screen is open).
 * 3. Neither is in the user's ignore list.
 */
object ConflictDetector {

    fun isExcludedFromRadial(pressedKey: KeyCode): Boolean {
        return pressedKey.isUnknown
    }

    fun detectRealConflict(
        pressedKey: KeyCode,
        activeModifiers: Set<KeyModifierType>,
        allBindings: List<KeyBindingSnapshot>,
        screenAllowsExecution: Boolean,
        isScreenOpen: Boolean = false,
        activeCustomModifiers: Set<KeyCode> = emptySet()
    ): ConflictDetectionResult? {
        if (!screenAllowsExecution || isExcludedFromRadial(pressedKey)) return null

        val compatibleBindings = allBindings.filter { binding ->
            binding.isActiveInCurrentState &&
                (isScreenOpen || binding.context != KeyContextType.GUI) &&
                (!isScreenOpen || binding.context != KeyContextType.IN_GAME || binding.allowWhenScreenOpen) &&
                !binding.key.isUnknown &&
                binding.key.type == pressedKey.type &&
                binding.key.value == pressedKey.value
        }

        if (activeCustomModifiers.isNotEmpty()) {
            // Check custom chord matches FIRST across ALL compatible bindings (including ignored triggers).
            // If any chord M + K exists on the pressed key, never fall back to base key K alone.
            val matchingCustomGroups = compatibleBindings
                .filter { binding ->
                    val cm = binding.customModifier
                    cm != null && !cm.isUnknown &&
                        activeCustomModifiers.any { it.type == cm.type && it.value == cm.value }
                }
                .groupBy { it.customModifier!!.type to it.customModifier.value }

            if (matchingCustomGroups.isNotEmpty()) {
                for (group in matchingCustomGroups.values) {
                    val nonIgnoredGroup = group.filter { !it.isIgnored }
                    val finalCandidates = filterMutuallyConflictingInContext(nonIgnoredGroup, isScreenOpen)
                    if (finalCandidates.size >= 2) {
                        return ConflictDetectionResult(
                            pressedKey = pressedKey,
                            activeModifier = KeyModifierType.NONE,
                            conflictingBindings = finalCandidates,
                            activeCustomModifier = finalCandidates.first().customModifier
                        )
                    }
                }
                return null
            }
        }

        val orderedHeldModifiers = KeyModifierType.orderedActive(activeModifiers)
        for (heldMod in orderedHeldModifiers) {
            val specificModifierBindings = compatibleBindings.filter { binding ->
                !binding.hasCustomModifier && binding.modifier == heldMod
            }
            if (specificModifierBindings.isNotEmpty()) {
                val activeSpecific = specificModifierBindings.filter { !it.isIgnored }
                val finalCandidates = filterMutuallyConflictingInContext(activeSpecific, isScreenOpen)
                return if (finalCandidates.size >= 2) {
                    ConflictDetectionResult(
                        pressedKey = pressedKey,
                        activeModifier = heldMod,
                        conflictingBindings = finalCandidates,
                        activeCustomModifier = null
                    )
                } else {
                    null
                }
            }
        }

        // Fallback to base key (KeyModifierType.NONE) when no held modifier has any binding on K
        val baseCandidates = compatibleBindings.filter { binding ->
            !binding.isIgnored &&
                !binding.hasCustomModifier &&
                binding.modifier == KeyModifierType.NONE
        }

        if (baseCandidates.size < 2) {
            return null
        }

        val finalCandidates = filterMutuallyConflictingInContext(baseCandidates, isScreenOpen)
        if (finalCandidates.size >= 2) {
            return ConflictDetectionResult(
                pressedKey = pressedKey,
                activeModifier = KeyModifierType.NONE,
                conflictingBindings = finalCandidates,
                activeCustomModifier = null
            )
        }

        return null
    }

    /**
     * Returns true when [openManagerBindingId] is in the active winning trigger group for [pressedKey]
     * and all other compatible triggers in that group are ignored (so native input should be cancelled
     * and VisualKeybindManagerScreen opened directly without ignored triggers swallowing the key).
     */
    fun shouldOpenManagerDirectly(
        pressedKey: KeyCode,
        activeModifiers: Set<KeyModifierType>,
        allBindings: List<KeyBindingSnapshot>,
        screenAllowsExecution: Boolean,
        isScreenOpen: Boolean = false,
        activeCustomModifiers: Set<KeyCode> = emptySet(),
        openManagerBindingId: String = "key.easykeybind.open_manager"
    ): Boolean {
        if (!screenAllowsExecution || isScreenOpen || isExcludedFromRadial(pressedKey)) return false

        val compatibleBindings = allBindings.filter { binding ->
            binding.isActiveInCurrentState &&
                binding.context != KeyContextType.GUI &&
                !binding.key.isUnknown &&
                binding.key.type == pressedKey.type &&
                binding.key.value == pressedKey.value
        }
        if (compatibleBindings.isEmpty()) return false

        val winningGroup: List<KeyBindingSnapshot> = run {
            if (activeCustomModifiers.isNotEmpty()) {
                val matchingCustomGroups = compatibleBindings
                    .filter { binding ->
                        val cm = binding.customModifier
                        cm != null && !cm.isUnknown &&
                            activeCustomModifiers.any { it.type == cm.type && it.value == cm.value }
                    }
                    .groupBy { it.customModifier!!.type to it.customModifier.value }
                if (matchingCustomGroups.isNotEmpty()) {
                    val managerGroup = matchingCustomGroups.values.firstOrNull { group ->
                        group.any { it.id == openManagerBindingId }
                    }
                    return@run managerGroup ?: emptyList()
                }
            }

            val orderedHeldModifiers = KeyModifierType.orderedActive(activeModifiers)
            for (heldMod in orderedHeldModifiers) {
                val specific = compatibleBindings.filter { !it.hasCustomModifier && it.modifier == heldMod }
                if (specific.isNotEmpty()) {
                    return@run specific
                }
            }

            compatibleBindings.filter { !it.hasCustomModifier && it.modifier == KeyModifierType.NONE }
        }

        val managerBinding = winningGroup.firstOrNull { it.id == openManagerBindingId && !it.isIgnored }
            ?: return false
        val otherSiblings = winningGroup.filter { it.id != managerBinding.id }
        return otherSiblings.isNotEmpty() && otherSiblings.all { it.isIgnored }
    }

    /**
     * Checks whether a candidate (key, modifier, customModifier) combination is free for a given target binding's context.
     */
    fun isCombinationFreeFor(
        targetBindingId: String,
        targetContext: KeyContextType,
        key: KeyCode,
        modifier: KeyModifierType,
        allBindings: List<KeyBindingSnapshot>,
        customModifier: KeyCode? = null
    ): Boolean {
        if (key.isUnknown) return true
        val cleanCustom = customModifier?.takeUnless { it.isUnknown }
        return allBindings.none { other ->
            val modMatches = if (cleanCustom != null) {
                other.customModifier != null &&
                    !other.customModifier.isUnknown &&
                    other.customModifier.type == cleanCustom.type &&
                    other.customModifier.value == cleanCustom.value
            } else {
                !other.hasCustomModifier && other.modifier == modifier
            }
            other.id != targetBindingId &&
                !other.key.isUnknown &&
                other.key.type == key.type &&
                other.key.value == key.value &&
                modMatches &&
                other.context.conflictsWith(targetContext)
        }
    }

    private fun filterMutuallyConflictingInContext(
        group: List<KeyBindingSnapshot>,
        isScreenOpen: Boolean
    ): List<KeyBindingSnapshot> {
        if (group.size < 2) return emptyList()
        return group.filter { candidate ->
            group.any { other ->
                other.id != candidate.id && contextsConflict(candidate, other, isScreenOpen)
            }
        }
    }

    private fun contextsConflict(
        a: KeyBindingSnapshot,
        b: KeyBindingSnapshot,
        isScreenOpen: Boolean
    ): Boolean {
        val ctxA = if (isScreenOpen && a.allowWhenScreenOpen && a.context == KeyContextType.IN_GAME) {
            KeyContextType.UNIVERSAL
        } else {
            a.context
        }
        val ctxB = if (isScreenOpen && b.allowWhenScreenOpen && b.context == KeyContextType.IN_GAME) {
            KeyContextType.UNIVERSAL
        } else {
            b.context
        }
        return ctxA.conflictsWith(ctxB)
    }
}
