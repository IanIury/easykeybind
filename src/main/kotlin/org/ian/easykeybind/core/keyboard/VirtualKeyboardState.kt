package org.ian.easykeybind.core.keyboard

import org.ian.easykeybind.core.conflict.ConflictDetector
import org.ian.easykeybind.core.conflict.QuickBindPlanner
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.core.model.KeyModifierType
import org.ian.easykeybind.core.model.ModifierFilter
import org.ian.easykeybind.core.model.VirtualInputId

enum class VirtualKeyStatus {
    FREE,
    IN_USE,
    CONFLICT
}

data class VirtualKeyCellState(
    val keyDef: VirtualKeyDef,
    val status: VirtualKeyStatus,
    val sameContextBindings: List<KeyBindingSnapshot>,
    val allBindingsForKeyAndModifier: List<KeyBindingSnapshot>,
    val isAssignedToTarget: Boolean,
    val isModifierInUse: Boolean = false,
    val modifierUsedInBindings: List<KeyBindingSnapshot> = emptyList(),
    val isActiveModifierFilter: Boolean = false
)

data class KeyAutoResolveMove(
    val bindingId: String,
    val newKeyCode: Int,
    val newModifier: KeyModifierType,
    val newCustomModifier: KeyCode? = null,
    val newInputType: KeyInputType = KeyInputType.KEYBOARD
)

data class ModifierBatchTransferMove(
    val bindingId: String,
    val key: KeyCode,
    val newModifier: KeyModifierType,
    val newCustomModifier: KeyCode? = null
)

class VirtualKeyboardState(
    var targetBindingId: String,
    initialModifier: KeyModifierType = KeyModifierType.NONE,
    initialCustomModifier: KeyCode? = null
) {
    var modifierFilter: ModifierFilter = ModifierFilter(
        standard = if (initialCustomModifier != null && !initialCustomModifier.isUnknown) KeyModifierType.NONE else initialModifier,
        customKey = initialCustomModifier?.takeUnless { it.isUnknown }
    )

    var selectedModifier: KeyModifierType
        get() = modifierFilter.standard
        set(value) {
            modifierFilter = ModifierFilter(standard = value, customKey = null)
        }

    var customModifierKey: KeyCode?
        get() = modifierFilter.customKey
        set(value) {
            val clean = value?.takeUnless { it.isUnknown || QuickBindPlanner.isSystemSuperOrPrintScreenKey(it) }
            if (clean == null) {
                modifierFilter = ModifierFilter(standard = modifierFilter.standard, customKey = null)
                return
            }
            val std = standardModifierForKey(clean)
            modifierFilter = if (std != null) {
                ModifierFilter(standard = std, customKey = null)
            } else {
                ModifierFilter(standard = KeyModifierType.NONE, customKey = clean)
            }
        }

    fun isModifierActiveForKey(key: KeyCode): Boolean {
        if (key.isUnknown) return false
        val std = standardModifierForKey(key)
        if (std != null) {
            return !modifierFilter.isCustom && modifierFilter.standard == std
        }
        return modifierFilter.matchesCustomKey(key)
    }

    fun toggleModifierForKey(key: KeyCode) {
        if (key.isUnknown || QuickBindPlanner.isSystemSuperOrPrintScreenKey(key)) return
        if (isModifierActiveForKey(key)) {
            selectedModifier = KeyModifierType.NONE
        } else {
            modifierFilter = modifierFilterForKey(key)
        }
    }

    private var cellStates: Map<VirtualInputId, VirtualKeyCellState> = emptyMap()

    fun refresh(allBindings: List<KeyBindingSnapshot>, extraMouseButtons: Set<Int> = emptySet()) {
        val targetBinding = allBindings.firstOrNull { it.id == targetBindingId }
        val targetContext = targetBinding?.context

        val detectedExtraButtons = HashSet(extraMouseButtons)
        val modifierBindingsByInput = HashMap<VirtualInputId, MutableList<KeyBindingSnapshot>>()

        for (binding in allBindings) {
            if (!binding.key.isUnknown && binding.key.type == KeyInputType.MOUSE && binding.key.value in 5..7) {
                detectedExtraButtons.add(binding.key.value)
            }
            if (!binding.defaultKey.isUnknown && binding.defaultKey.type == KeyInputType.MOUSE && binding.defaultKey.value in 5..7) {
                detectedExtraButtons.add(binding.defaultKey.value)
            }
            val cm = binding.customModifier
            if (cm != null && !cm.isUnknown && cm.type == KeyInputType.MOUSE && cm.value in 5..7) {
                detectedExtraButtons.add(cm.value)
            }

            if (!binding.key.isUnknown) {
                val modInputId = if (cm != null && !cm.isUnknown) {
                    VirtualInputId(cm.type, cm.value)
                } else {
                    standardModifierInputId(binding.modifier)
                }
                if (modInputId != null) {
                    modifierBindingsByInput.getOrPut(modInputId) { mutableListOf() }.add(binding)
                }
            }
        }

        val activeFilter = modifierFilter
        val activeFilterModInputId = activeFilter.customKey
            ?.takeUnless { it.isUnknown }
            ?.let { VirtualInputId(it.type, it.value) }
            ?: standardModifierInputId(activeFilter.standard)

        val allDefs = KeyboardLayout.allKeys + KeyboardLayout.mouseKeys(detectedExtraButtons)
        val map = HashMap<VirtualInputId, VirtualKeyCellState>(allDefs.size)

        for (keyDef in allDefs) {
            val matchingForCombo = allBindings.filter { binding ->
                !binding.key.isUnknown &&
                    binding.key.type == keyDef.inputType &&
                    binding.key.value == keyDef.glfwCode &&
                    binding.matchesFilter(activeFilter)
            }

            val sameContext = if (targetContext != null) {
                matchingForCombo.filter { it.context.conflictsWith(targetContext) }
            } else {
                matchingForCombo
            }

            val hasContextConflict = hasAnyConflictingPair(matchingForCombo) ||
                (targetContext != null && sameContext.size >= 2)

            val status = when {
                matchingForCombo.isEmpty() -> VirtualKeyStatus.FREE
                hasContextConflict -> VirtualKeyStatus.CONFLICT
                else -> VirtualKeyStatus.IN_USE
            }

            val isAssignedToTarget = targetBinding != null &&
                !targetBinding.key.isUnknown &&
                targetBinding.key.type == keyDef.inputType &&
                targetBinding.key.value == keyDef.glfwCode &&
                targetBinding.matchesFilter(activeFilter)

            val modUsedIn = modifierBindingsByInput[keyDef.inputId]?.toList() ?: emptyList()

            map[keyDef.inputId] = VirtualKeyCellState(
                keyDef = keyDef,
                status = status,
                sameContextBindings = sameContext,
                allBindingsForKeyAndModifier = matchingForCombo,
                isAssignedToTarget = isAssignedToTarget,
                isModifierInUse = modUsedIn.isNotEmpty(),
                modifierUsedInBindings = modUsedIn,
                isActiveModifierFilter = activeFilterModInputId == keyDef.inputId
            )
        }
        cellStates = map
    }

    fun getCellState(glfwCode: Int): VirtualKeyCellState? =
        cellStates[VirtualInputId(KeyInputType.KEYBOARD, glfwCode)]

    fun getCellState(inputType: KeyInputType, code: Int): VirtualKeyCellState? =
        cellStates[VirtualInputId(inputType, code)]

    fun getCellState(inputId: VirtualInputId): VirtualKeyCellState? = cellStates[inputId]

    fun getAllCellStates(): Map<VirtualInputId, VirtualKeyCellState> = cellStates

    companion object {
        fun hasAnyConflictingPair(bindings: List<KeyBindingSnapshot>): Boolean {
            for (i in bindings.indices) {
                for (j in i + 1 until bindings.size) {
                    if (bindings[i].context.conflictsWith(bindings[j].context)) {
                        return true
                    }
                }
            }
            return false
        }

        fun countConflictingKeys(
            filter: ModifierFilter,
            allBindings: List<KeyBindingSnapshot>,
            extraMouseButtons: Set<Int> = emptySet()
        ): Int {
            val detectedExtraButtons = HashSet(extraMouseButtons)
            val grouped = HashMap<VirtualInputId, MutableList<KeyBindingSnapshot>>()
            for (binding in allBindings) {
                if (binding.key.isUnknown) continue
                if (binding.key.type == KeyInputType.MOUSE && binding.key.value in 5..7) {
                    detectedExtraButtons.add(binding.key.value)
                }
                if (binding.matchesFilter(filter)) {
                    val id = VirtualInputId(binding.key.type, binding.key.value)
                    grouped.getOrPut(id) { mutableListOf() }.add(binding)
                }
            }
            if (grouped.isEmpty()) return 0

            val layoutIds = HashSet<VirtualInputId>(KeyboardLayout.allKeys.size + 8)
            for (def in KeyboardLayout.allKeys) {
                layoutIds.add(def.inputId)
            }
            for (def in KeyboardLayout.mouseKeys(detectedExtraButtons)) {
                layoutIds.add(def.inputId)
            }

            var conflicts = 0
            for ((id, list) in grouped) {
                if (id in layoutIds && list.size >= 2 && hasAnyConflictingPair(list)) {
                    conflicts++
                }
            }
            return conflicts
        }

        fun standardModifierInputId(modifier: KeyModifierType): VirtualInputId? = when (modifier) {
            KeyModifierType.NONE -> null
            KeyModifierType.SHIFT -> VirtualInputId(KeyInputType.KEYBOARD, 340)
            KeyModifierType.RIGHT_SHIFT -> VirtualInputId(KeyInputType.KEYBOARD, 344)
            KeyModifierType.CONTROL -> VirtualInputId(KeyInputType.KEYBOARD, 341)
            KeyModifierType.RIGHT_CONTROL -> VirtualInputId(KeyInputType.KEYBOARD, 345)
            KeyModifierType.ALT -> VirtualInputId(KeyInputType.KEYBOARD, 342)
            KeyModifierType.RIGHT_ALT -> VirtualInputId(KeyInputType.KEYBOARD, 346)
        }

        fun standardModifierForKey(key: KeyCode): KeyModifierType? {
            if (key.isUnknown || key.type != KeyInputType.KEYBOARD) return null
            return when (key.value) {
                340 -> KeyModifierType.SHIFT
                344 -> KeyModifierType.RIGHT_SHIFT
                341 -> KeyModifierType.CONTROL
                345 -> KeyModifierType.RIGHT_CONTROL
                342 -> KeyModifierType.ALT
                346 -> KeyModifierType.RIGHT_ALT
                else -> null
            }
        }

        fun modifierFilterForKey(key: KeyCode): ModifierFilter {
            val std = standardModifierForKey(key)
            return if (std != null) {
                ModifierFilter(standard = std, customKey = null)
            } else {
                val clean = key.takeUnless { it.isUnknown || QuickBindPlanner.isSystemSuperOrPrintScreenKey(it) }
                ModifierFilter(standard = KeyModifierType.NONE, customKey = clean)
            }
        }

        fun isKeyCompatibleWithModifier(key: KeyCode, targetModifier: ModifierFilter): Boolean {
            if (key.isUnknown || QuickBindPlanner.isSystemSuperOrPrintScreenKey(key)) return false
            val custom = targetModifier.customKey?.takeUnless { it.isUnknown }
            if (custom != null) {
                return !(key.type == custom.type && key.value == custom.value)
            }
            if (key.type != KeyInputType.KEYBOARD) return true
            return when (targetModifier.standard) {
                KeyModifierType.NONE -> true
                KeyModifierType.SHIFT, KeyModifierType.RIGHT_SHIFT -> key.value != 340 && key.value != 344
                KeyModifierType.CONTROL, KeyModifierType.RIGHT_CONTROL -> key.value != 341 && key.value != 345
                KeyModifierType.ALT, KeyModifierType.RIGHT_ALT -> key.value != 342 && key.value != 346
            }
        }

        fun planModifierBatchTransfer(
            sourceModifier: ModifierFilter,
            targetModifier: ModifierFilter,
            swap: Boolean,
            allBindings: List<KeyBindingSnapshot>
        ): List<ModifierBatchTransferMove> {
            val srcIsNone = !sourceModifier.isCustom && sourceModifier.standard == KeyModifierType.NONE
            val dstIsNone = !targetModifier.isCustom && targetModifier.standard == KeyModifierType.NONE
            if (srcIsNone || dstIsNone || sourceModifier.isSameModifier(targetModifier)) {
                return emptyList()
            }

            val dstCustom = targetModifier.customKey?.takeUnless { it.isUnknown }
            val dstStd = if (dstCustom != null) KeyModifierType.NONE else targetModifier.standard
            val srcCustom = sourceModifier.customKey?.takeUnless { it.isUnknown }
            val srcStd = if (srcCustom != null) KeyModifierType.NONE else sourceModifier.standard

            val moves = mutableListOf<ModifierBatchTransferMove>()
            for (binding in allBindings) {
                if (binding.key.isUnknown) continue
                if (binding.matchesFilter(sourceModifier) && isKeyCompatibleWithModifier(binding.key, targetModifier)) {
                    moves += ModifierBatchTransferMove(
                        bindingId = binding.id,
                        key = binding.key,
                        newModifier = dstStd,
                        newCustomModifier = dstCustom
                    )
                } else if (swap && binding.matchesFilter(targetModifier) && isKeyCompatibleWithModifier(binding.key, sourceModifier)) {
                    moves += ModifierBatchTransferMove(
                        bindingId = binding.id,
                        key = binding.key,
                        newModifier = srcStd,
                        newCustomModifier = srcCustom
                    )
                }
            }
            return moves
        }
        fun planConflictAutoResolution(
            glfwCode: Int,
            modifier: KeyModifierType,
            allBindings: List<KeyBindingSnapshot>,
            availableInputIds: Set<VirtualInputId>? = null
        ): List<KeyAutoResolveMove> {
            return planConflictAutoResolution(
                inputType = KeyInputType.KEYBOARD,
                code = glfwCode,
                filter = ModifierFilter(standard = modifier),
                allBindings = allBindings,
                availableInputIds = availableInputIds
            )
        }

        /**
         * Plans deterministic auto-resolution moves for conflicting bindings on (inputType, code, filter):
         * keeps the first binding (plus any non-conflicting context siblings) and moves conflicting
         * bindings to the nearest free keyboard keys (or Right Alt + key as fallback).
         */
        fun planConflictAutoResolution(
            inputType: KeyInputType,
            code: Int,
            filter: ModifierFilter,
            allBindings: List<KeyBindingSnapshot>,
            availableInputIds: Set<VirtualInputId>? = null
        ): List<KeyAutoResolveMove> {
            val onKey = allBindings.filter { binding ->
                !binding.key.isUnknown &&
                    binding.key.type == inputType &&
                    binding.key.value == code &&
                    binding.matchesFilter(filter)
            }
            if (onKey.size < 2) return emptyList()

            val kept = mutableListOf<KeyBindingSnapshot>()
            val toMove = mutableListOf<KeyBindingSnapshot>()
            for (binding in onKey) {
                val conflictsWithKept = kept.any { it.context.conflictsWith(binding.context) }
                if (kept.isEmpty() || !conflictsWithKept) {
                    kept += binding
                } else {
                    toMove += binding
                }
            }
            if (toMove.isEmpty()) return emptyList()

            val originDef = if (inputType == KeyInputType.MOUSE) {
                KeyboardLayout.allMouseKeys.firstOrNull { it.glfwCode == code }
            } else {
                KeyboardLayout.allKeys.firstOrNull { it.inputType == inputType && it.glfwCode == code }
            }
            val originX = originDef?.xUnits ?: 5.0f
            val originRow = originDef?.rowIndex?.toFloat() ?: 2.0f

            val customMod = filter.customKey
            val standardMod = if (filter.isCustom) KeyModifierType.NONE else filter.standard

            val candidateKeys = KeyboardLayout.allKeys
                .filter { def ->
                    (availableInputIds == null || def.inputId in availableInputIds) &&
                        !def.isModifierKey &&
                        !(def.inputType == KeyInputType.KEYBOARD && def.glfwCode == 256) &&
                        !(def.inputType == inputType && def.glfwCode == code) &&
                        !(customMod != null && customMod.type == def.inputType && def.glfwCode == customMod.value) &&
                        !(def.inputType == KeyInputType.KEYBOARD && QuickBindPlanner.isOsReservedShortcut(def.glfwCode, KeyModifierType.NONE))
                }
                .sortedWith(
                    compareBy<VirtualKeyDef> {
                        when (it.block) {
                            KeyboardBlock.MAIN -> 0
                            KeyboardBlock.NAVIGATION -> 1
                            KeyboardBlock.NUMPAD -> 2
                            KeyboardBlock.MOUSE -> 3
                        }
                    }.thenBy { def ->
                        val dx = def.xUnits - originX
                        val dy = (def.rowIndex - originRow) * 1.4f
                        dx * dx + dy * dy
                    }
                )

            val simulated = allBindings.toMutableList()
            val moves = mutableListOf<KeyAutoResolveMove>()

            for (binding in toMove) {
                var chosen: Triple<VirtualKeyDef, KeyModifierType, KeyCode?>? = null

                // 1. Prefer nearby free keyboard key with the same modifier / custom chord
                for (candidate in candidateKeys) {
                    if (!filter.isCustom &&
                        candidate.inputType == KeyInputType.KEYBOARD &&
                        QuickBindPlanner.isOsReservedShortcut(candidate.glfwCode, standardMod)
                    ) {
                        continue
                    }
                    val candidateNameKey = if (candidate.inputType == KeyInputType.SCANCODE) {
                        "scancode.${candidate.glfwCode}"
                    } else {
                        "key.keyboard.${candidate.glfwCode}"
                    }
                    val candidateCode = KeyCode(
                        type = candidate.inputType,
                        value = candidate.glfwCode,
                        nameKey = candidateNameKey,
                        displayLabel = candidate.displayTitle
                    )
                    if (ConflictDetector.isCombinationFreeFor(
                            targetBindingId = binding.id,
                            targetContext = binding.context,
                            key = candidateCode,
                            modifier = standardMod,
                            allBindings = simulated,
                            customModifier = customMod
                        )
                    ) {
                        chosen = Triple(candidate, standardMod, customMod)
                        break
                    }
                }

                // 2. Fallback: Right Alt + original keyboard/scancode key (if not already Right Alt / custom)
                if (chosen == null && inputType != KeyInputType.MOUSE && !filter.isCustom &&
                    standardMod != KeyModifierType.RIGHT_ALT &&
                    originDef != null &&
                    !(inputType == KeyInputType.KEYBOARD && QuickBindPlanner.isOsReservedShortcut(code, KeyModifierType.RIGHT_ALT))
                ) {
                    val sameNameKey = if (inputType == KeyInputType.SCANCODE) "scancode.$code" else "key.keyboard.$code"
                    val sameKeyCode = KeyCode(
                        type = inputType,
                        value = code,
                        nameKey = sameNameKey,
                        displayLabel = originDef.displayTitle
                    )
                    if (ConflictDetector.isCombinationFreeFor(
                            targetBindingId = binding.id,
                            targetContext = binding.context,
                            key = sameKeyCode,
                            modifier = KeyModifierType.RIGHT_ALT,
                            allBindings = simulated
                        )
                    ) {
                        chosen = Triple(originDef, KeyModifierType.RIGHT_ALT, null)
                    }
                }

                // 3. Fallback: nearby free keyboard key with Right Alt
                if (chosen == null && (filter.isCustom || standardMod != KeyModifierType.RIGHT_ALT)) {
                    for (candidate in candidateKeys) {
                        if (candidate.inputType == KeyInputType.KEYBOARD &&
                            QuickBindPlanner.isOsReservedShortcut(candidate.glfwCode, KeyModifierType.RIGHT_ALT)
                        ) {
                            continue
                        }
                        val candidateNameKey = if (candidate.inputType == KeyInputType.SCANCODE) {
                            "scancode.${candidate.glfwCode}"
                        } else {
                            "key.keyboard.${candidate.glfwCode}"
                        }
                        val candidateCode = KeyCode(
                            type = candidate.inputType,
                            value = candidate.glfwCode,
                            nameKey = candidateNameKey,
                            displayLabel = candidate.displayTitle
                        )
                        if (ConflictDetector.isCombinationFreeFor(
                                targetBindingId = binding.id,
                                targetContext = binding.context,
                                key = candidateCode,
                                modifier = KeyModifierType.RIGHT_ALT,
                                allBindings = simulated
                            )
                        ) {
                            chosen = Triple(candidate, KeyModifierType.RIGHT_ALT, null)
                            break
                        }
                    }
                }

                if (chosen != null) {
                    val (targetDef, newMod, newCustom) = chosen
                    moves += KeyAutoResolveMove(
                        bindingId = binding.id,
                        newKeyCode = targetDef.glfwCode,
                        newModifier = newMod,
                        newCustomModifier = newCustom,
                        newInputType = targetDef.inputType
                    )
                    val idx = simulated.indexOfFirst { it.id == binding.id }
                    if (idx >= 0) {
                        val movedNameKey = if (targetDef.inputType == KeyInputType.SCANCODE) {
                            "scancode.${targetDef.glfwCode}"
                        } else {
                            "key.keyboard.${targetDef.glfwCode}"
                        }
                        simulated[idx] = simulated[idx].copy(
                            key = KeyCode(
                                type = targetDef.inputType,
                                value = targetDef.glfwCode,
                                nameKey = movedNameKey,
                                displayLabel = targetDef.displayTitle
                            ),
                            modifier = newMod,
                            customModifier = newCustom
                        )
                    }
                }
            }

            return moves
        }
    }
}
