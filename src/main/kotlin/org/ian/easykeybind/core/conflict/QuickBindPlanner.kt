package org.ian.easykeybind.core.conflict

import org.ian.easykeybind.core.keyboard.KeyboardBlock
import org.ian.easykeybind.core.keyboard.KeyboardLayout
import org.ian.easykeybind.core.keyboard.VirtualKeyDef
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.core.model.KeyModifierType
import org.ian.easykeybind.core.model.VirtualInputId

data class QuickAssignPlan(
    val key: KeyCode,
    val modifier: KeyModifierType
)

/**
 * Pure smart Quick-Assign planner:
 * 1. Priority 1: Single free alphanumeric/functional key without any modifier (unused by any KeyMapping).
 * 2. Priority 2: Only if NO single free key exists, try safe Shift / Ctrl / Right Alt combinations.
 * 3. Never suggests or assigns OS-reserved shortcuts (Alt+Tab, Alt+F4, Alt+Esc, Alt+Space, Alt+Enter,
 *    Ctrl+Alt+Del, Ctrl+Shift+Esc, Ctrl+Esc, PrintScreen, ScrollLock, Pause, Super/Win).
 */
object QuickBindPlanner {

    const val GLFW_KEY_PRINT_SCREEN = 283
    const val GLFW_KEY_LEFT_SUPER = 343
    const val GLFW_KEY_RIGHT_SUPER = 347

    fun isSystemSuperOrPrintScreenKey(glfwCode: Int): Boolean {
        return glfwCode == GLFW_KEY_PRINT_SCREEN ||
            glfwCode == GLFW_KEY_LEFT_SUPER ||
            glfwCode == GLFW_KEY_RIGHT_SUPER
    }

    fun isSystemSuperOrPrintScreenKey(key: KeyCode?): Boolean {
        if (key == null || key.isUnknown) return false
        return key.type == KeyInputType.KEYBOARD && isSystemSuperOrPrintScreenKey(key.value)
    }

    private val ALWAYS_BLOCKED_KEYS = setOf(
        256, // Escape
        280, // CapsLock
        281, // ScrollLock
        282, // NumLock
        GLFW_KEY_PRINT_SCREEN, // PrintScreen
        284, // Pause
        340, // Left Shift
        341, // Left Ctrl
        342, // Left Alt
        GLFW_KEY_LEFT_SUPER, // Left Super / Windows
        344, // Right Shift
        345, // Right Ctrl
        346, // Right Alt
        GLFW_KEY_RIGHT_SUPER, // Right Super / Windows
        348  // Menu
    )

    private val SINGLE_KEY_AVOID_UTILITY = setOf(
        257, // Enter
        258, // Tab
        259, // Backspace
        32,  // Space
        335  // Numpad Enter
    )

    // Ergonomic preferred order for single-key quick assignment
    private val PREFERRED_ALPHANUM_ORDER = listOf(
        // Comfortable unused letters first
        72, 74, 75, 89, 85, 73, 79, 80, 78, 77, 86, 66, 71, 90, 88, 67,
        82, 84, 70, 81, 69, 76,
        // Digits
        54, 55, 56, 57, 48, 49, 50, 51, 52, 53,
        // Function keys (avoid F4/F11 first, F6..F10/F12 preferred)
        295, 296, 297, 298, 299, 301, 294, 290, 291, 292,
        // Common punctuation
        45, 61, 91, 93, 92, 59, 39, 44, 46, 47, 96,
        // Remaining movement/letters if free
        87, 65, 83, 68, 293, 300
    )

    fun isOsReservedShortcut(glfwCode: Int, modifier: KeyModifierType): Boolean {
        if (glfwCode in ALWAYS_BLOCKED_KEYS) return true
        return when (modifier) {
            KeyModifierType.ALT, KeyModifierType.RIGHT_ALT -> glfwCode in setOf(
                258, // Alt + Tab
                293, // Alt + F4
                256, // Alt + Esc
                32,  // Alt + Space
                257, // Alt + Enter
                335, // Alt + KP Enter
                261  // Alt + Delete (Ctrl+Alt+Del proximity)
            )
            KeyModifierType.CONTROL, KeyModifierType.RIGHT_CONTROL -> glfwCode in setOf(
                256, // Ctrl + Esc / Ctrl+Shift+Esc
                261, // Ctrl + Del / Ctrl+Alt+Del proximity
                258, // Ctrl + Tab
                293  // Ctrl + F4
            )
            KeyModifierType.SHIFT, KeyModifierType.RIGHT_SHIFT ->
                glfwCode == 256 || glfwCode == 258 || glfwCode == 261
            KeyModifierType.NONE -> false
        }
    }

    fun isValidSingleQuickKey(glfwCode: Int): Boolean {
        return !isOsReservedShortcut(glfwCode, KeyModifierType.NONE) &&
            glfwCode !in SINGLE_KEY_AVOID_UTILITY
    }

    fun findQuickAssignment(
        target: KeyBindingSnapshot,
        allBindings: List<KeyBindingSnapshot>,
        availableInputIds: Set<VirtualInputId>? = null
    ): QuickAssignPlan? {
        val candidates = orderedSingleCandidates(target, availableInputIds)

        // Priority 1A: Single key with ZERO bindings anywhere (no modifier at all)
        for (def in candidates) {
            if (!isValidSingleQuickKey(def.glfwCode)) continue
            val completelyUnused = allBindings.none { other ->
                other.id != target.id &&
                    !other.key.isUnknown &&
                    other.key.type == def.inputType &&
                    other.key.value == def.glfwCode
            }
            if (completelyUnused) {
                return QuickAssignPlan(toKeyCode(def), KeyModifierType.NONE)
            }
        }

        // Priority 1B: Single key free in target context with NONE modifier
        for (def in candidates) {
            if (!isValidSingleQuickKey(def.glfwCode)) continue
            val keyCode = toKeyCode(def)
            if (ConflictDetector.isCombinationFreeFor(
                    targetBindingId = target.id,
                    targetContext = target.context,
                    key = keyCode,
                    modifier = KeyModifierType.NONE,
                    allBindings = allBindings
                )
            ) {
                return QuickAssignPlan(keyCode, KeyModifierType.NONE)
            }
        }

        // Priority 2: Safe modifier combinations ONLY when no single free key exists
        val safeModifiers = listOf(
            KeyModifierType.SHIFT,
            KeyModifierType.CONTROL,
            KeyModifierType.RIGHT_ALT
        )
        for (mod in safeModifiers) {
            for (def in candidates) {
                if (isOsReservedShortcut(def.glfwCode, mod) || def.glfwCode in SINGLE_KEY_AVOID_UTILITY) continue
                val keyCode = toKeyCode(def)
                if (ConflictDetector.isCombinationFreeFor(
                        targetBindingId = target.id,
                        targetContext = target.context,
                        key = keyCode,
                        modifier = mod,
                        allBindings = allBindings
                    )
                ) {
                    return QuickAssignPlan(keyCode, mod)
                }
            }
        }

        return null
    }

    private fun orderedSingleCandidates(
        target: KeyBindingSnapshot,
        availableInputIds: Set<VirtualInputId>?
    ): List<VirtualKeyDef> {
        val byKeyboardCode = KeyboardLayout.allKeys
            .filter { it.inputType == KeyInputType.KEYBOARD }
            .associateBy { it.glfwCode }
        val result = mutableListOf<VirtualKeyDef>()
        val seen = HashSet<Pair<KeyInputType, Int>>()

        for (code in PREFERRED_ALPHANUM_ORDER) {
            val def = byKeyboardCode[code] ?: continue
            if (seen.add(def.inputType to def.glfwCode)) result += def
        }

        val rest = KeyboardLayout.allKeys
            .filter { (it.inputType to it.glfwCode) !in seen }
            .sortedBy {
                when (it.block) {
                    KeyboardBlock.MAIN -> 0
                    KeyboardBlock.NUMPAD -> 1
                    KeyboardBlock.NAVIGATION -> 2
                    KeyboardBlock.MOUSE -> 3
                }
            }
        for (def in rest) {
            if (seen.add(def.inputType to def.glfwCode)) result += def
        }

        return result.filter { def ->
            val isSameUnmodifiedTarget = def.inputType == target.key.type &&
                def.glfwCode == target.key.value &&
                target.modifier == KeyModifierType.NONE
            val isAvailableOnLayout = availableInputIds == null || def.inputId in availableInputIds
            !isSameUnmodifiedTarget && isAvailableOnLayout
        }
    }

    private fun toKeyCode(def: VirtualKeyDef): KeyCode {
        val nameKey = when (def.inputType) {
            KeyInputType.KEYBOARD -> "key.keyboard.${def.glfwCode}"
            KeyInputType.SCANCODE -> "scancode.${def.glfwCode}"
            KeyInputType.MOUSE -> "key.mouse.${def.glfwCode}"
        }
        return KeyCode(
            type = def.inputType,
            value = def.glfwCode,
            nameKey = nameKey,
            displayLabel = def.displayTitle
        )
    }
}
