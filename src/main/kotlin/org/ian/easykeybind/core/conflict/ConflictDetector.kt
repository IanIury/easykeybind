package org.ian.easykeybind.core.conflict

import org.ian.easykeybind.core.model.IgnoreExecutionTiming
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyContextType
import org.ian.easykeybind.core.model.KeyModifierType

data class CustomChordPriorityMatch(
    val customModifier: KeyCode,
    val nonIgnoredBindings: List<KeyBindingSnapshot>,
    val ignoredBindings: List<KeyBindingSnapshot>
)

data class SecondaryRadialIgnoredDecision(
    val alwaysOnPressBindings: List<KeyBindingSnapshot>,
    val onCloseBindings: List<KeyBindingSnapshot>
)

data class ConflictDetectionResult(
    val pressedKey: KeyCode,
    val activeModifier: KeyModifierType,
    val conflictingBindings: List<KeyBindingSnapshot>,
    val activeCustomModifier: KeyCode? = null
)

data class SmartRuleFilterOutcome(
    val survivingBinding: KeyBindingSnapshot?,
    val activeModifier: KeyModifierType,
    val activeCustomModifier: KeyCode?,
    val allGroupBindingIds: List<String>,
    val hadSmartRuleExclusions: Boolean
)

/**
 * Pure, deterministic conflict resolution logic decoupled from Minecraft/NeoForge APIs.
 *
 * A conflict ONLY occurs when >= 2 KeyMappings:
 * 1. Share the exact same KeyCode and effective active modifier (Standard, Right-Side, or Custom Key Chord).
 * 2. Are compatible with the current open-screen vs in-game state (hide GUI in-game; hide IN_GAME when screen is open).
 * 3. Satisfy their active Smart Visibility Rules (`matchesSmartRuleInCurrentState`).
 * 4. Neither is in the user's ignore list.
 */
object ConflictDetector {

    fun isExcludedFromRadial(pressedKey: KeyCode): Boolean {
        return pressedKey.isUnknown
    }

    /**
     * Checks FIRST whether pressing [pressedKey] completes any Custom Key Chord `R + pressedKey`
     * while custom modifier(s) [activeCustomModifiers] are physically held.
     *
     * Prioritizes chords even when [pressedKey] also has ignored solo actions or only 1 chord binding.
     */
    fun findCustomChordPriorityMatch(
        pressedKey: KeyCode,
        allBindings: List<KeyBindingSnapshot>,
        screenAllowsExecution: Boolean,
        isScreenOpen: Boolean = false,
        activeCustomModifiers: Set<KeyCode> = emptySet()
    ): CustomChordPriorityMatch? {
        if (!screenAllowsExecution || isExcludedFromRadial(pressedKey) || activeCustomModifiers.isEmpty()) {
            return null
        }

        val compatibleBindings = allBindings.filter { binding ->
            isCompatibleInContext(binding, isScreenOpen) &&
                !binding.key.isUnknown &&
                binding.key.type == pressedKey.type &&
                binding.key.value == pressedKey.value
        }
        if (compatibleBindings.isEmpty()) return null

        val matchingCustomGroups = compatibleBindings
            .filter { binding ->
                val cm = binding.customModifier
                cm != null && !cm.isUnknown &&
                    activeCustomModifiers.any { it.type == cm.type && it.value == cm.value }
            }
            .groupBy { it.customModifier!!.type to it.customModifier.value }

        if (matchingCustomGroups.isEmpty()) return null

        val chosenGroup = matchingCustomGroups.values.firstOrNull { group ->
            group.any { !it.isIgnored }
        } ?: matchingCustomGroups.values.first()

        val modKey = chosenGroup.first().customModifier ?: return null
        val nonIgnoredRaw = chosenGroup.filter { !it.isIgnored }
        val nonIgnored = if (nonIgnoredRaw.size >= 2) {
            filterMutuallyConflictingInContext(nonIgnoredRaw, isScreenOpen).ifEmpty { listOf(nonIgnoredRaw.first()) }
        } else {
            nonIgnoredRaw
        }
        val ignored = chosenGroup.filter { it.isIgnored }
        return CustomChordPriorityMatch(
            customModifier = modKey,
            nonIgnoredBindings = nonIgnored,
            ignoredBindings = ignored
        )
    }

    /**
     * Returns all context-compatible ignored bindings matching the winning modifier / custom chord
     * for [pressedKey] so they can be dispatched at their configured [IgnoreExecutionTiming].
     */
    fun collectEligibleIgnoredBindings(
        pressedKey: KeyCode,
        activeModifier: KeyModifierType,
        allBindings: List<KeyBindingSnapshot>,
        isScreenOpen: Boolean = false,
        activeCustomModifier: KeyCode? = null
    ): List<KeyBindingSnapshot> {
        if (isExcludedFromRadial(pressedKey)) return emptyList()
        val cleanCustom = activeCustomModifier?.takeUnless { it.isUnknown }
        return allBindings.filter { binding ->
            binding.isIgnored &&
                isCompatibleInContext(binding, isScreenOpen) &&
                !binding.key.isUnknown &&
                binding.key.type == pressedKey.type &&
                binding.key.value == pressedKey.value &&
                if (cleanCustom != null) {
                    binding.customModifier != null &&
                        !binding.customModifier.isUnknown &&
                        binding.customModifier.type == cleanCustom.type &&
                        binding.customModifier.value == cleanCustom.value
                } else {
                    !binding.hasCustomModifier && binding.modifier == activeModifier
                }
        }
    }

    /**
     * Evaluates a secondary key/mouse press while [RadialKeybindScreen] is open against the 4
     * `Ignore in Radial` timing rules:
     * - Non-ignored bindings are ALWAYS excluded (blocked while radial is open).
     * - `ALWAYS_ON_PRESS` executes immediately on press.
     * - `ON_CLOSE` is queued to execute only when the radial closes.
     * - `BEFORE_OPEN` and `ON_OPEN` are excluded because the radial is already open.
     */
    fun evaluateRadialSecondaryIgnoredBindings(
        pressedKey: KeyCode,
        activeModifiers: Set<KeyModifierType>,
        allBindings: List<KeyBindingSnapshot>,
        isScreenOpen: Boolean = false,
        activeCustomModifiers: Set<KeyCode> = emptySet()
    ): SecondaryRadialIgnoredDecision {
        if (isExcludedFromRadial(pressedKey) || allBindings.isEmpty()) {
            return SecondaryRadialIgnoredDecision(emptyList(), emptyList())
        }

        val compatibleIgnored = allBindings.filter { binding ->
            binding.isIgnored &&
                isCompatibleInContext(binding, isScreenOpen) &&
                !binding.key.isUnknown &&
                binding.key.type == pressedKey.type &&
                binding.key.value == pressedKey.value
        }
        if (compatibleIgnored.isEmpty()) {
            return SecondaryRadialIgnoredDecision(emptyList(), emptyList())
        }

        val winningIgnoredGroup: List<KeyBindingSnapshot> = run {
            if (activeCustomModifiers.isNotEmpty()) {
                val matchingCustomGroups = compatibleIgnored
                    .filter { binding ->
                        val cm = binding.customModifier
                        cm != null && !cm.isUnknown &&
                            activeCustomModifiers.any { it.type == cm.type && it.value == cm.value }
                    }
                    .groupBy { it.customModifier!!.type to it.customModifier.value }
                if (matchingCustomGroups.isNotEmpty()) {
                    return@run matchingCustomGroups.values.first()
                }
            }

            val orderedHeldModifiers = KeyModifierType.orderedActive(activeModifiers)
            for (heldMod in orderedHeldModifiers) {
                val specific = compatibleIgnored.filter { !it.hasCustomModifier && it.modifier == heldMod }
                if (specific.isNotEmpty()) {
                    return@run specific
                }
            }

            compatibleIgnored.filter { !it.hasCustomModifier && it.modifier == KeyModifierType.NONE }
        }

        if (winningIgnoredGroup.isEmpty()) {
            return SecondaryRadialIgnoredDecision(emptyList(), emptyList())
        }

        val alwaysOnPress = ArrayList<KeyBindingSnapshot>()
        val onClose = ArrayList<KeyBindingSnapshot>()
        for (binding in winningIgnoredGroup) {
            when (binding.ignoreTiming) {
                IgnoreExecutionTiming.ALWAYS_ON_PRESS -> alwaysOnPress.add(binding)
                IgnoreExecutionTiming.ON_CLOSE -> onClose.add(binding)
                IgnoreExecutionTiming.BEFORE_OPEN,
                IgnoreExecutionTiming.ON_OPEN -> Unit
            }
        }
        return SecondaryRadialIgnoredDecision(
            alwaysOnPressBindings = alwaysOnPress,
            onCloseBindings = onClose
        )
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
            isCompatibleInContext(binding, isScreenOpen) &&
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
     * Called when [detectRealConflict] returns null to check if Smart Visibility Rules
     * excluded one or more conflicting non-ignored bindings in the winning group, leaving
     * either 1 direct survivor (execute in isolation without Radial) or 0 survivors (suppress).
     */
    fun findSmartRuleFilterOutcome(
        pressedKey: KeyCode,
        activeModifiers: Set<KeyModifierType>,
        allBindings: List<KeyBindingSnapshot>,
        screenAllowsExecution: Boolean,
        isScreenOpen: Boolean = false,
        activeCustomModifiers: Set<KeyCode> = emptySet()
    ): SmartRuleFilterOutcome? {
        if (!screenAllowsExecution || isExcludedFromRadial(pressedKey)) return null

        val contextBindingsIgnoringSmart = allBindings.filter { binding ->
            binding.isActiveInCurrentState &&
                isContextCompatibleIgnoringActiveFlag(binding, isScreenOpen) &&
                !binding.key.isUnknown &&
                binding.key.type == pressedKey.type &&
                binding.key.value == pressedKey.value
        }
        if (contextBindingsIgnoringSmart.isEmpty()) return null

        var winningMod = KeyModifierType.NONE
        var winningCustomMod: KeyCode? = null
        val winningGroup: List<KeyBindingSnapshot> = run {
            if (activeCustomModifiers.isNotEmpty()) {
                val matchingCustomGroups = contextBindingsIgnoringSmart
                    .filter { binding ->
                        val cm = binding.customModifier
                        cm != null && !cm.isUnknown &&
                            activeCustomModifiers.any { it.type == cm.type && it.value == cm.value }
                    }
                    .groupBy { it.customModifier!!.type to it.customModifier.value }
                if (matchingCustomGroups.isNotEmpty()) {
                    val chosen = matchingCustomGroups.values.first()
                    winningCustomMod = chosen.first().customModifier
                    return@run chosen
                }
            }

            val orderedHeldModifiers = KeyModifierType.orderedActive(activeModifiers)
            for (heldMod in orderedHeldModifiers) {
                val specific = contextBindingsIgnoringSmart.filter { !it.hasCustomModifier && it.modifier == heldMod }
                if (specific.isNotEmpty()) {
                    winningMod = heldMod
                    return@run specific
                }
            }

            winningMod = KeyModifierType.NONE
            contextBindingsIgnoringSmart.filter { !it.hasCustomModifier && it.modifier == KeyModifierType.NONE }
        }

        if (winningGroup.isEmpty()) return null
        val nonIgnoredAll = winningGroup.filter { !it.isIgnored }
        if (nonIgnoredAll.none { !it.matchesSmartRuleInCurrentState }) {
            return null
        }

        val surviving = nonIgnoredAll.filter { it.matchesSmartRuleInCurrentState }
        if (surviving.size >= 2) {
            return null
        }

        return SmartRuleFilterOutcome(
            survivingBinding = surviving.firstOrNull(),
            activeModifier = winningMod,
            activeCustomModifier = winningCustomMod,
            allGroupBindingIds = winningGroup.map { it.id },
            hadSmartRuleExclusions = true
        )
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
                binding.matchesSmartRuleInCurrentState &&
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

    /**
     * Checks whether pressing [pressedKey] has:
     * 1. No radial conflict (`detectRealConflict == null`) and is not completing another active custom chord (`X + pressedKey`),
     * 2. Exactly 1 active (non-ignored, context-compatible) solo action in its winning non-custom group, AND
     * 3. At least 1 active (non-ignored, context-compatible) custom key chord using [pressedKey] as its modifier (`pressedKey + K`).
     *
     * When non-null, the solo action should defer execution until key release (without timers/delays)
     * so pressing `pressedKey + K` executes immediately without falsely firing the solo action.
     */
    fun findDeferrableSoloModifierTarget(
        pressedKey: KeyCode,
        activeModifiers: Set<KeyModifierType>,
        allBindings: List<KeyBindingSnapshot>,
        screenAllowsExecution: Boolean,
        isScreenOpen: Boolean = false,
        activeCustomModifiers: Set<KeyCode> = emptySet(),
        hasActiveModifierBindings: Boolean = false
    ): KeyBindingSnapshot? {
        if (!screenAllowsExecution || isExcludedFromRadial(pressedKey)) return null

        val compatibleOnPressed = allBindings.filter { binding ->
            isCompatibleInContext(binding, isScreenOpen) &&
                !binding.key.isUnknown &&
                binding.key.type == pressedKey.type &&
                binding.key.value == pressedKey.value
        }
        if (compatibleOnPressed.isEmpty()) return null

        if (activeCustomModifiers.isNotEmpty()) {
            val completingAnotherChord = compatibleOnPressed.any { binding ->
                val cm = binding.customModifier
                cm != null && !cm.isUnknown &&
                    activeCustomModifiers.any { it.type == cm.type && it.value == cm.value }
            }
            if (completingAnotherChord) return null
        }

        val winningGroup: List<KeyBindingSnapshot> = run {
            val orderedHeldModifiers = KeyModifierType.orderedActive(activeModifiers)
            for (heldMod in orderedHeldModifiers) {
                val specific = compatibleOnPressed.filter { !it.hasCustomModifier && it.modifier == heldMod }
                if (specific.isNotEmpty()) {
                    return@run specific
                }
            }
            compatibleOnPressed.filter { !it.hasCustomModifier && it.modifier == KeyModifierType.NONE }
        }

        val activeSoloBindings = winningGroup.filter { !it.isIgnored }
        if (activeSoloBindings.size != 1) return null

        val hasActiveChordUsingPressedAsModifier = hasActiveModifierBindings || allBindings.any { binding ->
            val cm = binding.customModifier
            cm != null &&
                !cm.isUnknown &&
                cm.type == pressedKey.type &&
                cm.value == pressedKey.value &&
                !binding.key.isUnknown &&
                !binding.isIgnored &&
                isCompatibleInContext(binding, isScreenOpen)
        }
        if (!hasActiveChordUsingPressedAsModifier) return null

        return activeSoloBindings.first()
    }

    /**
     * Collects custom key chords whose custom modifier matches [modifierKey] for display in the
     * Radial Menu's right-side Modifier Chords Satellite.
     */
    fun collectModifierChords(
        modifierKey: KeyCode,
        allBindings: List<KeyBindingSnapshot>,
        isScreenOpen: Boolean,
        includeIgnored: Boolean = false
    ): List<KeyBindingSnapshot> {
        if (modifierKey.isUnknown) return emptyList()
        return allBindings.filter { binding ->
            val cm = binding.customModifier
            cm != null &&
                !cm.isUnknown &&
                cm.type == modifierKey.type &&
                cm.value == modifierKey.value &&
                !binding.key.isUnknown &&
                (includeIgnored || !binding.isIgnored) &&
                (includeIgnored || (binding.matchesSmartRuleInCurrentState && isContextCompatibleIgnoringActiveFlag(binding, isScreenOpen)))
        }
    }

    /**
     * Collects context- and smart-rule-compatible ignored custom chords whose custom modifier matches [modifierKey]
     * for quick execution from the Satellite Radial Center Hub.
     */
    fun collectEligibleIgnoredModifierChords(
        modifierKey: KeyCode,
        allBindings: List<KeyBindingSnapshot>,
        isScreenOpen: Boolean = false
    ): List<KeyBindingSnapshot> {
        if (modifierKey.isUnknown) return emptyList()
        return allBindings.filter { binding ->
            val cm = binding.customModifier
            binding.isIgnored &&
                cm != null &&
                !cm.isUnknown &&
                cm.type == modifierKey.type &&
                cm.value == modifierKey.value &&
                !binding.key.isUnknown &&
                isCompatibleInContext(binding, isScreenOpen)
        }
    }

    /**
     * Returns true when [modifierKey] has a unique non-ignored solo binding (no custom modifier) AND
     * at least one bound custom chord using [modifierKey] as modifier (used for manager UI warnings).
     */
    fun hasSoloActionWithBoundChord(
        modifierKey: KeyCode,
        allBindings: List<KeyBindingSnapshot>
    ): Boolean {
        if (modifierKey.isUnknown) return false
        val soloNonIgnoredCount = allBindings.count { binding ->
            !binding.hasCustomModifier &&
                binding.modifier == KeyModifierType.NONE &&
                !binding.isIgnored &&
                !binding.key.isUnknown &&
                binding.key.type == modifierKey.type &&
                binding.key.value == modifierKey.value
        }
        if (soloNonIgnoredCount != 1) return false
        return allBindings.any { binding ->
            val cm = binding.customModifier
            cm != null &&
                !cm.isUnknown &&
                cm.type == modifierKey.type &&
                cm.value == modifierKey.value &&
                !binding.key.isUnknown &&
                !binding.isIgnored
        }
    }

    fun isBindingCompatibleWithContext(binding: KeyBindingSnapshot, isScreenOpen: Boolean): Boolean {
        return isCompatibleInContext(binding, isScreenOpen)
    }

    fun isContextCompatibleWithScreenState(binding: KeyBindingSnapshot, isScreenOpen: Boolean): Boolean {
        return isContextCompatibleIgnoringActiveFlag(binding, isScreenOpen)
    }

    private fun isCompatibleInContext(binding: KeyBindingSnapshot, isScreenOpen: Boolean): Boolean {
        return binding.isActiveInCurrentState &&
            binding.matchesSmartRuleInCurrentState &&
            isContextCompatibleIgnoringActiveFlag(binding, isScreenOpen)
    }

    private fun isContextCompatibleIgnoringActiveFlag(binding: KeyBindingSnapshot, isScreenOpen: Boolean): Boolean {
        return (isScreenOpen || binding.context != KeyContextType.GUI) &&
            (!isScreenOpen || binding.context != KeyContextType.IN_GAME || binding.allowWhenScreenOpen)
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
