package org.ian.easykeybind.platform

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import org.ian.easykeybind.client.TextInputFocusDetector
import net.minecraft.network.chat.Component
import net.neoforged.neoforge.client.settings.KeyConflictContext
import net.neoforged.neoforge.client.settings.KeyModifier
import org.ian.easykeybind.core.config.KeybindConfigStore
import org.ian.easykeybind.core.conflict.QuickBindPlanner
import org.ian.easykeybind.core.model.ContextOverrideMode
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyContextType
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.core.model.KeyModifierType
import org.lwjgl.glfw.GLFW

/**
 * Bridges persistent right-side modifier markers (R-Shift, R-Ctrl, R-Alt) and
 * custom key chords (Any Key + Any Key) with physical GLFW input state and
 * NeoForge's KeyMapping / KeyMappingLookup pipeline.
 */
object RightAltRegistry {
    private var store: KeybindConfigStore? = null

    @Volatile
    private var cachedRightSideById: Map<String, KeyModifierType> = emptyMap()

    @Volatile
    private var cachedCustomChordsById: Map<String, KeyCode> = emptyMap()

    @Volatile
    private var cachedModifierBindings: List<KeyMapping> = emptyList()

    @Volatile
    private var cachedModifierExternalEntries: List<ExternalBindEntry> = emptyList()

    fun attachStore(configStore: KeybindConfigStore) {
        store = configStore
        rebuildCaches()
    }

    @JvmStatic
    @Synchronized
    fun invalidateCaches() {
        rebuildCaches()
    }

    @JvmStatic
    @Synchronized
    fun rebuildCaches() {
        val currentStore = store
        if (currentStore == null) {
            cachedRightSideById = emptyMap()
            cachedCustomChordsById = emptyMap()
            cachedModifierBindings = emptyList()
            cachedModifierExternalEntries = emptyList()
            return
        }
        val indexPopulated = KeyBindingIndex.isPopulated()
        val extPopulated = ExternalBindRegistry.isPopulated()
        val rawRightSide = currentStore.getRightSideModifiersSnapshot()
        val cleanRightSide = HashMap<String, KeyModifierType>(rawRightSide.size)
        for ((id, stored) in rawRightSide) {
            val mapping = if (indexPopulated) KeyBindingIndex.getById(id) else null
            if (mapping != null) {
                val expectedNeo = when (stored) {
                    KeyModifierType.RIGHT_ALT -> KeyModifier.ALT
                    KeyModifierType.RIGHT_SHIFT -> KeyModifier.SHIFT
                    KeyModifierType.RIGHT_CONTROL -> KeyModifier.CONTROL
                    else -> null
                }
                if (mapping.isUnbound || expectedNeo == null || mapping.keyModifier != expectedNeo) {
                    currentStore.setRightSideModifier(id, null)
                    continue
                }
                cleanRightSide[id] = stored
                continue
            }
            val ext = if (extPopulated) ExternalBindRegistry.getById(id) else null
            if (ext != null) {
                val expectedStd = when (stored) {
                    KeyModifierType.RIGHT_ALT -> KeyModifierType.ALT
                    KeyModifierType.RIGHT_SHIFT -> KeyModifierType.SHIFT
                    KeyModifierType.RIGHT_CONTROL -> KeyModifierType.CONTROL
                    else -> null
                }
                if (ext.isUnbound || expectedStd == null || ext.standardModifier != expectedStd) {
                    currentStore.setRightSideModifier(id, null)
                    continue
                }
                cleanRightSide[id] = stored
                continue
            }
            // If indices are populated and ID does not belong to any active mod, omit from runtime cache
            // while keeping the saved configuration intact on disk.
            if (!indexPopulated && !extPopulated) {
                cleanRightSide[id] = stored
            }
        }

        val rawChords = currentStore.getAllCustomChordsSnapshot()
        val cleanChords = HashMap<String, KeyCode>(rawChords.size)
        for ((id, custom) in rawChords) {
            if (custom.isUnknown || QuickBindPlanner.isSystemSuperOrPrintScreenKey(custom)) {
                currentStore.setCustomModifier(id, null)
                continue
            }
            val mapping = if (indexPopulated) KeyBindingIndex.getById(id) else null
            if (mapping != null) {
                if (mapping.isUnbound) {
                    currentStore.setCustomModifier(id, null)
                    continue
                }
                val mainType = when (mapping.key.type) {
                    InputConstants.Type.KEYSYM -> KeyInputType.KEYBOARD
                    InputConstants.Type.SCANCODE -> KeyInputType.SCANCODE
                    InputConstants.Type.MOUSE -> KeyInputType.MOUSE
                }
                if (custom.type == mainType && custom.value == mapping.key.value) {
                    currentStore.setCustomModifier(id, null)
                    continue
                }
                cleanChords[id] = custom
                continue
            }
            val ext = if (extPopulated) ExternalBindRegistry.getById(id) else null
            if (ext != null) {
                if (ext.isUnbound) {
                    currentStore.setCustomModifier(id, null)
                    continue
                }
                val mainType = when (ext.key.type) {
                    InputConstants.Type.KEYSYM -> KeyInputType.KEYBOARD
                    InputConstants.Type.SCANCODE -> KeyInputType.SCANCODE
                    InputConstants.Type.MOUSE -> KeyInputType.MOUSE
                }
                if (custom.type == mainType && custom.value == ext.key.value) {
                    currentStore.setCustomModifier(id, null)
                    continue
                }
                cleanChords[id] = custom
                continue
            }
            if (!indexPopulated && !extPopulated) {
                cleanChords[id] = custom
            }
        }

        cachedRightSideById = cleanRightSide
        cachedCustomChordsById = cleanChords

        val allMappings: Sequence<KeyMapping> = if (indexPopulated) {
            KeyBindingIndex.getKeyIndexView().values.asSequence().flatten()
        } else {
            Minecraft.getInstance().options?.keyMappings?.asSequence() ?: emptySequence()
        }
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<KeyMapping, Boolean>())
        val modBindings = ArrayList<KeyMapping>()
        for (mapping in allMappings) {
            if (!seen.add(mapping)) continue
            if (mapping.isUnbound || mapping.key == InputConstants.UNKNOWN) continue
            if (mapping.keyModifier != KeyModifier.NONE ||
                cleanRightSide.containsKey(mapping.name) ||
                cleanChords.containsKey(mapping.name)
            ) {
                modBindings.add(mapping)
            }
        }
        cachedModifierBindings = modBindings

        val modExternal = ArrayList<ExternalBindEntry>()
        for (ext in ExternalBindRegistry.getAll()) {
            if (ext.isUnbound) continue
            if (ext.standardModifier != KeyModifierType.NONE ||
                cleanRightSide.containsKey(ext.id) ||
                cleanChords.containsKey(ext.id)
            ) {
                modExternal.add(ext)
            }
        }
        cachedModifierExternalEntries = modExternal
    }

    @JvmStatic
    fun hasActiveCustomChordsForModifier(modifierKey: KeyCode): Boolean {
        if (modifierKey.isUnknown || QuickBindPlanner.isSystemSuperOrPrintScreenKey(modifierKey)) return false
        val current = cachedCustomChordsById
        if (current.isEmpty()) return false
        return current.values.any { !it.isUnknown && it.type == modifierKey.type && it.value == modifierKey.value }
    }

    @JvmStatic
    fun getActiveBindingIdsUsingCustomModifier(modifierKey: KeyCode): List<String> {
        if (modifierKey.isUnknown || QuickBindPlanner.isSystemSuperOrPrintScreenKey(modifierKey)) return emptyList()
        val current = cachedCustomChordsById
        if (current.isEmpty()) return emptyList()
        return current.entries
            .filter { (_, modKey) -> !modKey.isUnknown && modKey.type == modifierKey.type && modKey.value == modifierKey.value }
            .map { it.key }
    }

    @JvmStatic
    fun isRightAltRequired(keyMapping: KeyMapping): Boolean {
        return getRequiredRightSideModifier(keyMapping) == KeyModifierType.RIGHT_ALT
    }

    @JvmStatic
    fun getRequiredRightSideModifier(keyMapping: KeyMapping): KeyModifierType? {
        val currentStore = store ?: return null
        val stored = cachedRightSideById[keyMapping.name]
            ?: currentStore.getRightSideModifier(keyMapping.name)
            ?: return null
        val expectedNeo = when (stored) {
            KeyModifierType.RIGHT_ALT -> KeyModifier.ALT
            KeyModifierType.RIGHT_SHIFT -> KeyModifier.SHIFT
            KeyModifierType.RIGHT_CONTROL -> KeyModifier.CONTROL
            else -> null
        }
        // Auto-heal if unbound or changed externally in vanilla Controls screen
        if (keyMapping.isUnbound || expectedNeo == null || keyMapping.keyModifier != expectedNeo) {
            currentStore.setRightSideModifier(keyMapping.name, null)
            rebuildCaches()
            return null
        }
        return stored
    }

    fun getRequiredRightSideModifier(entry: ExternalBindEntry): KeyModifierType? {
        val currentStore = store ?: return null
        val stored = cachedRightSideById[entry.id]
            ?: currentStore.getRightSideModifier(entry.id)
            ?: return null
        val expectedStd = when (stored) {
            KeyModifierType.RIGHT_ALT -> KeyModifierType.ALT
            KeyModifierType.RIGHT_SHIFT -> KeyModifierType.SHIFT
            KeyModifierType.RIGHT_CONTROL -> KeyModifierType.CONTROL
            else -> null
        }
        if (entry.isUnbound || expectedStd == null || entry.standardModifier != expectedStd) {
            currentStore.setRightSideModifier(entry.id, null)
            rebuildCaches()
            return null
        }
        return stored
    }

    @JvmStatic
    fun getCustomModifier(keyMapping: KeyMapping): KeyCode? {
        val currentStore = store ?: return null
        val custom = cachedCustomChordsById[keyMapping.name]
            ?: currentStore.getCustomModifier(keyMapping.name)
            ?: return null
        if (custom.isUnknown || QuickBindPlanner.isSystemSuperOrPrintScreenKey(custom) || keyMapping.isUnbound) {
            currentStore.setCustomModifier(keyMapping.name, null)
            rebuildCaches()
            return null
        }
        val mainType = when (keyMapping.key.type) {
            InputConstants.Type.KEYSYM -> KeyInputType.KEYBOARD
            InputConstants.Type.SCANCODE -> KeyInputType.SCANCODE
            InputConstants.Type.MOUSE -> KeyInputType.MOUSE
        }
        if (custom.type == mainType && custom.value == keyMapping.key.value) {
            currentStore.setCustomModifier(keyMapping.name, null)
            rebuildCaches()
            return null
        }
        return custom
    }

    fun getCustomModifier(entry: ExternalBindEntry): KeyCode? {
        val currentStore = store ?: return null
        val custom = cachedCustomChordsById[entry.id]
            ?: currentStore.getCustomModifier(entry.id)
            ?: return null
        if (custom.isUnknown || QuickBindPlanner.isSystemSuperOrPrintScreenKey(custom) || entry.isUnbound) {
            currentStore.setCustomModifier(entry.id, null)
            rebuildCaches()
            return null
        }
        val mainType = when (entry.key.type) {
            InputConstants.Type.KEYSYM -> KeyInputType.KEYBOARD
            InputConstants.Type.SCANCODE -> KeyInputType.SCANCODE
            InputConstants.Type.MOUSE -> KeyInputType.MOUSE
        }
        if (custom.type == mainType && custom.value == entry.key.value) {
            currentStore.setCustomModifier(entry.id, null)
            rebuildCaches()
            return null
        }
        return custom
    }

    fun setRightAlt(keyId: String, enabled: Boolean) {
        store?.setRightAlt(keyId, enabled)
        rebuildCaches()
    }

    fun setRightSideModifier(keyId: String, modifier: KeyModifierType?) {
        store?.setRightSideModifier(keyId, modifier)
        rebuildCaches()
    }

    fun setCustomModifier(keyId: String, modifierKey: KeyCode?) {
        val clean = modifierKey?.takeUnless { QuickBindPlanner.isSystemSuperOrPrintScreenKey(it) }
        store?.setCustomModifier(keyId, clean)
        rebuildCaches()
    }

    @JvmStatic
    fun isRightAltDown(): Boolean = isGlfwKeyDown(GLFW.GLFW_KEY_RIGHT_ALT)

    @JvmStatic
    fun isLeftAltDown(): Boolean = isGlfwKeyDown(GLFW.GLFW_KEY_LEFT_ALT)

    @JvmStatic
    fun isRightShiftDown(): Boolean = isGlfwKeyDown(GLFW.GLFW_KEY_RIGHT_SHIFT)

    @JvmStatic
    fun isLeftShiftDown(): Boolean = isGlfwKeyDown(GLFW.GLFW_KEY_LEFT_SHIFT)

    @JvmStatic
    fun isRightCtrlDown(): Boolean = isGlfwKeyDown(GLFW.GLFW_KEY_RIGHT_CONTROL)

    @JvmStatic
    fun isLeftCtrlDown(): Boolean = isGlfwKeyDown(GLFW.GLFW_KEY_LEFT_CONTROL) &&
        !KeyConflictResolver.isSyntheticLeftCtrlActive()

    @JvmStatic
    fun isGlfwKeyDown(glfwKey: Int): Boolean {
        val mc = Minecraft.getInstance()
        if (!KeyConflictResolver.isWindowActiveAndFocused(mc)) return false
        val window = mc.window?.window ?: return false
        if (window == 0L) return false
        return InputConstants.isKeyDown(window, glfwKey)
    }

    @JvmStatic
    fun isKeyCodeDown(keyCode: KeyCode): Boolean {
        if (keyCode.isUnknown || QuickBindPlanner.isSystemSuperOrPrintScreenKey(keyCode)) return false
        val mc = Minecraft.getInstance()
        if (!KeyConflictResolver.isWindowActiveAndFocused(mc)) return false
        val window = mc.window?.window ?: return false
        if (window == 0L) return false
        return when (keyCode.type) {
            KeyInputType.KEYBOARD -> {
                if (keyCode.value == GLFW.GLFW_KEY_LEFT_CONTROL && KeyConflictResolver.isSyntheticLeftCtrlActive()) {
                    false
                } else {
                    InputConstants.isKeyDown(window, keyCode.value)
                }
            }
            KeyInputType.MOUSE -> GLFW.glfwGetMouseButton(window, keyCode.value) == GLFW.GLFW_PRESS
            KeyInputType.SCANCODE -> KeyConflictResolver.isScancodePhysicallyDown(window, keyCode.value)
        }
    }

    fun getActiveCustomModifiersForKey(inputKey: InputConstants.Key): Set<KeyCode> {
        if (inputKey == InputConstants.UNKNOWN || KeyConflictResolver.isSystemSuperOrPrintScreenInputKey(inputKey)) {
            return emptySet()
        }
        if (!KeyConflictResolver.isWindowActiveAndFocused()) return emptySet()
        val mappings = KeyBindingIndex.getByKey(inputKey)
        val externalEntries = ExternalBindRegistry.getByKey(inputKey)
        if (mappings.isEmpty() && externalEntries.isEmpty()) return emptySet()
        val active = HashSet<KeyCode>()
        for (mapping in mappings) {
            val cm = getCustomModifier(mapping) ?: continue
            if (isKeyCodeDown(cm) && isCompatibleWithCurrentScreen(mapping)) {
                active.add(cm)
            }
        }
        for (entry in externalEntries) {
            val cm = getCustomModifier(entry) ?: continue
            if (isKeyCodeDown(cm) && isCompatibleWithCurrentScreen(entry)) {
                active.add(cm)
            }
        }
        return active
    }

    @JvmStatic
    fun isModifierAndChordSatisfied(keyMapping: KeyMapping): Boolean {
        val custom = getCustomModifier(keyMapping)
        if (custom != null) {
            return isKeyCodeDown(custom)
        }
        val reqRight = getRequiredRightSideModifier(keyMapping)
        if (reqRight != null) {
            return when (reqRight) {
                KeyModifierType.RIGHT_ALT -> isRightAltDown()
                KeyModifierType.RIGHT_SHIFT -> isRightShiftDown()
                KeyModifierType.RIGHT_CONTROL -> isRightCtrlDown()
                else -> true
            }
        }
        return when (keyMapping.keyModifier) {
            KeyModifier.ALT -> isLeftAltDown()
            KeyModifier.CONTROL -> isLeftCtrlDown() || isRightCtrlDown()
            else -> true
        }
    }

    fun isModifierAndChordSatisfied(entry: ExternalBindEntry): Boolean {
        val custom = getCustomModifier(entry)
        if (custom != null) {
            return isKeyCodeDown(custom)
        }
        val reqRight = getRequiredRightSideModifier(entry)
        if (reqRight != null) {
            return when (reqRight) {
                KeyModifierType.RIGHT_ALT -> isRightAltDown()
                KeyModifierType.RIGHT_SHIFT -> isRightShiftDown()
                KeyModifierType.RIGHT_CONTROL -> isRightCtrlDown()
                else -> true
            }
        }
        return when (entry.standardModifier) {
            KeyModifierType.ALT -> isLeftAltDown()
            KeyModifierType.CONTROL -> isLeftCtrlDown() || isRightCtrlDown()
            KeyModifierType.SHIFT -> isLeftShiftDown() || isRightShiftDown()
            else -> true
        }
    }

    /**
     * Suppresses non-chord or generic-modifier sibling bindings on the same key when a more specific
     * custom chord (e.g. I + U) or right-side modifier (e.g. R-Shift + R) is currently held.
     */
    @JvmStatic
    fun isSuppressedByActiveChordOrRightSide(keyMapping: KeyMapping): Boolean {
        if (keyMapping.isUnbound) return false
        if (store == null) return false
        if (cachedCustomChordsById.isEmpty() && cachedRightSideById.isEmpty()) {
            return false
        }

        val siblings = KeyBindingIndex.getByKey(keyMapping.key)
        if (siblings.size <= 1) return false

        val myCustom = getCustomModifier(keyMapping)
        if (myCustom == null) {
            for (sibling in siblings) {
                if (sibling === keyMapping || sibling.isUnbound) continue
                val siblingCustom = getCustomModifier(sibling) ?: continue
                if (isKeyCodeDown(siblingCustom) && isCompatibleWithCurrentScreen(sibling)) {
                    return true
                }
            }
        }

        val myRightSide = getRequiredRightSideModifier(keyMapping)
        if (myCustom == null && myRightSide == null) {
            val checkRightAlt = isRightAltDown() && !isLeftAltDown() &&
                (keyMapping.keyModifier == KeyModifier.ALT || keyMapping.keyModifier == KeyModifier.NONE)
            val checkRightShift = isRightShiftDown() && !isLeftShiftDown() &&
                (keyMapping.keyModifier == KeyModifier.SHIFT || keyMapping.keyModifier == KeyModifier.NONE)
            val checkRightCtrl = isRightCtrlDown() && !isLeftCtrlDown() &&
                (keyMapping.keyModifier == KeyModifier.CONTROL || keyMapping.keyModifier == KeyModifier.NONE)
            if (checkRightAlt && siblings.any {
                    it !== keyMapping && !it.isUnbound &&
                        getRequiredRightSideModifier(it) == KeyModifierType.RIGHT_ALT &&
                        isCompatibleWithCurrentScreen(it)
                }
            ) {
                return true
            }
            if (checkRightShift && siblings.any {
                    it !== keyMapping && !it.isUnbound &&
                        getRequiredRightSideModifier(it) == KeyModifierType.RIGHT_SHIFT &&
                        isCompatibleWithCurrentScreen(it)
                }
            ) {
                return true
            }
            if (checkRightCtrl && siblings.any {
                    it !== keyMapping && !it.isUnbound &&
                        getRequiredRightSideModifier(it) == KeyModifierType.RIGHT_CONTROL &&
                        isCompatibleWithCurrentScreen(it)
                }
            ) {
                return true
            }
        }

        return false
    }

    @JvmStatic
    fun formatTranslatedMessage(keyMapping: KeyMapping): Component? {
        val keyDisplay = org.ian.easykeybind.client.ui.KeyboardKeyInfoResolver
            .safeGetInputKeyDisplayComponent(keyMapping.key)
        val custom = getCustomModifier(keyMapping)
        if (custom != null) {
            return Component.translatable(
                "easykeybind.modifier.custom_combo",
                custom.displayLabel,
                keyDisplay
            )
        }
        return when (getRequiredRightSideModifier(keyMapping)) {
            KeyModifierType.RIGHT_ALT ->
                Component.translatable("easykeybind.modifier.right_alt", keyDisplay)
            KeyModifierType.RIGHT_SHIFT ->
                Component.translatable("easykeybind.modifier.right_shift", keyDisplay)
            KeyModifierType.RIGHT_CONTROL ->
                Component.translatable("easykeybind.modifier.right_ctrl", keyDisplay)
            else -> if (keyMapping.key.type == InputConstants.Type.SCANCODE) {
                keyMapping.keyModifier.getCombinedName(keyMapping.key) { keyDisplay }
            } else {
                null
            }
        }
    }

    /**
     * Filters KeyMappingLookup.getAll(...) results so:
     * 1. Custom chords (e.g. I + U) only activate when their modifier key is physically held,
     *    and suppress plain bindings on U while I is held.
     * 2. Right-side modifier bindings (R-Shift, R-Ctrl, R-Alt) never activate on their Left counterpart.
     * 3. When only a Right-side modifier is held and a matching right-side binding exists on the key,
     *    generic Shift/Ctrl/Alt or NONE siblings on the same key do not falsely co-fire.
     */
    @JvmStatic
    fun filterLookupMatches(
        keyCode: InputConstants.Key,
        releasing: Boolean,
        matches: List<KeyMapping>
    ): List<KeyMapping> {
        if (ExclusiveDispatchContext.isAnyActive()) {
            if (matches.isEmpty()) return matches
            return matches.filter { ExclusiveDispatchContext.isExplicitlyTargetedMapping(it) }
        }
        if (releasing || matches.isEmpty()) return matches

        val rightAltHeld = isRightAltDown()
        val leftAltHeld = isLeftAltDown()
        val rightShiftHeld = isRightShiftDown()
        val leftShiftHeld = isLeftShiftDown()
        val rightCtrlHeld = isRightCtrlDown()
        val leftCtrlHeld = isLeftCtrlDown()

        val activeCustomChordPresent = matches.any { mapping ->
            !mapping.isUnbound &&
                mapping.key == keyCode &&
                getCustomModifier(mapping)?.let { isKeyCodeDown(it) } == true &&
                isCompatibleWithCurrentScreen(mapping)
        }

        val validRightAltPresent = rightAltHeld && matches.any {
            getRequiredRightSideModifier(it) == KeyModifierType.RIGHT_ALT &&
                it.key == keyCode &&
                isCompatibleWithCurrentScreen(it)
        }
        val validRightShiftPresent = rightShiftHeld && matches.any {
            getRequiredRightSideModifier(it) == KeyModifierType.RIGHT_SHIFT &&
                it.key == keyCode &&
                isCompatibleWithCurrentScreen(it)
        }
        val validRightCtrlPresent = rightCtrlHeld && matches.any {
            getRequiredRightSideModifier(it) == KeyModifierType.RIGHT_CONTROL &&
                it.key == keyCode &&
                isCompatibleWithCurrentScreen(it)
        }

        var changed = false
        val filtered = ArrayList<KeyMapping>(matches.size)
        for (mapping in matches) {
            val custom = getCustomModifier(mapping)
            if (custom != null) {
                if (!isKeyCodeDown(custom)) {
                    changed = true
                    continue
                }
                filtered.add(mapping)
                continue
            }

            if (activeCustomChordPresent) {
                changed = true
                continue
            }

            val reqRight = getRequiredRightSideModifier(mapping)
            when (reqRight) {
                KeyModifierType.RIGHT_ALT -> if (!rightAltHeld) {
                    changed = true
                    continue
                }
                KeyModifierType.RIGHT_SHIFT -> if (!rightShiftHeld) {
                    changed = true
                    continue
                }
                KeyModifierType.RIGHT_CONTROL -> if (!rightCtrlHeld) {
                    changed = true
                    continue
                }
                null -> {
                    if (mapping.keyModifier == KeyModifier.ALT && !leftAltHeld) {
                        changed = true
                        continue
                    }
                    if (mapping.keyModifier == KeyModifier.CONTROL && !leftCtrlHeld && !rightCtrlHeld) {
                        changed = true
                        continue
                    }
                    if (validRightAltPresent && !leftAltHeld &&
                        (mapping.keyModifier == KeyModifier.ALT || mapping.keyModifier == KeyModifier.NONE)
                    ) {
                        changed = true
                        continue
                    }
                    if (validRightShiftPresent && !leftShiftHeld &&
                        (mapping.keyModifier == KeyModifier.SHIFT || mapping.keyModifier == KeyModifier.NONE)
                    ) {
                        changed = true
                        continue
                    }
                    if (validRightCtrlPresent && !leftCtrlHeld &&
                        (mapping.keyModifier == KeyModifier.CONTROL || mapping.keyModifier == KeyModifier.NONE)
                    ) {
                        changed = true
                        continue
                    }
                }
                else -> {}
            }
            filtered.add(mapping)
        }
        return if (changed) filtered else matches
    }

    @JvmStatic
    fun mappingMatchesPhysicalModifier(mapping: KeyMapping, physicalModKey: InputConstants.Key): Boolean {
        if (mapping.isUnbound || mapping.key == InputConstants.UNKNOWN || mapping.key == physicalModKey) {
            return false
        }
        val custom = getCustomModifier(mapping)
        if (custom != null) {
            return when (physicalModKey.type) {
                InputConstants.Type.KEYSYM -> custom.type == KeyInputType.KEYBOARD && custom.value == physicalModKey.value
                InputConstants.Type.MOUSE -> custom.type == KeyInputType.MOUSE && custom.value == physicalModKey.value
                InputConstants.Type.SCANCODE -> custom.type == KeyInputType.SCANCODE && custom.value == physicalModKey.value
            }
        }
        if (physicalModKey.type != InputConstants.Type.KEYSYM) return false
        val reqRight = getRequiredRightSideModifier(mapping)
        return when (physicalModKey.value) {
            GLFW.GLFW_KEY_LEFT_ALT -> reqRight == null && mapping.keyModifier == KeyModifier.ALT
            GLFW.GLFW_KEY_RIGHT_ALT -> reqRight == KeyModifierType.RIGHT_ALT
            GLFW.GLFW_KEY_LEFT_SHIFT -> reqRight == null && mapping.keyModifier == KeyModifier.SHIFT
            GLFW.GLFW_KEY_RIGHT_SHIFT -> reqRight == KeyModifierType.RIGHT_SHIFT ||
                (reqRight == null && mapping.keyModifier == KeyModifier.SHIFT)
            GLFW.GLFW_KEY_LEFT_CONTROL -> reqRight == null && mapping.keyModifier == KeyModifier.CONTROL
            GLFW.GLFW_KEY_RIGHT_CONTROL -> reqRight == KeyModifierType.RIGHT_CONTROL ||
                (reqRight == null && mapping.keyModifier == KeyModifier.CONTROL)
            else -> false
        }
    }

    fun externalEntryMatchesPhysicalModifier(entry: ExternalBindEntry, physicalModKey: InputConstants.Key): Boolean {
        if (entry.isUnbound || entry.key == InputConstants.UNKNOWN || entry.key == physicalModKey) {
            return false
        }
        val custom = getCustomModifier(entry)
        if (custom != null) {
            return when (physicalModKey.type) {
                InputConstants.Type.KEYSYM -> custom.type == KeyInputType.KEYBOARD && custom.value == physicalModKey.value
                InputConstants.Type.MOUSE -> custom.type == KeyInputType.MOUSE && custom.value == physicalModKey.value
                InputConstants.Type.SCANCODE -> custom.type == KeyInputType.SCANCODE && custom.value == physicalModKey.value
            }
        }
        if (physicalModKey.type != InputConstants.Type.KEYSYM) return false
        val reqRight = getRequiredRightSideModifier(entry)
        return when (physicalModKey.value) {
            GLFW.GLFW_KEY_LEFT_ALT -> reqRight == null && entry.standardModifier == KeyModifierType.ALT
            GLFW.GLFW_KEY_RIGHT_ALT -> reqRight == KeyModifierType.RIGHT_ALT
            GLFW.GLFW_KEY_LEFT_SHIFT -> reqRight == null && entry.standardModifier == KeyModifierType.SHIFT
            GLFW.GLFW_KEY_RIGHT_SHIFT -> reqRight == KeyModifierType.RIGHT_SHIFT ||
                (reqRight == null && entry.standardModifier == KeyModifierType.SHIFT)
            GLFW.GLFW_KEY_LEFT_CONTROL -> reqRight == null && entry.standardModifier == KeyModifierType.CONTROL
            GLFW.GLFW_KEY_RIGHT_CONTROL -> reqRight == KeyModifierType.RIGHT_CONTROL ||
                (reqRight == null && entry.standardModifier == KeyModifierType.CONTROL)
            else -> false
        }
    }

    @JvmStatic
    fun hasActiveBindingsUsingPhysicalModifier(physicalModKey: InputConstants.Key, screen: Screen?): Boolean {
        if (physicalModKey == InputConstants.UNKNOWN) return false
        val currentStore = store ?: return false
        for (mapping in cachedModifierBindings) {
            if (currentStore.isIgnored(mapping.name)) continue
            if (!mappingMatchesPhysicalModifier(mapping, physicalModKey)) continue
            if (isCompatibleWithScreen(mapping, screen)) return true
        }
        for (entry in cachedModifierExternalEntries) {
            if (currentStore.isIgnored(entry.id)) continue
            if (!externalEntryMatchesPhysicalModifier(entry, physicalModKey)) continue
            if (isCompatibleWithScreen(entry, screen)) return true
        }
        return false
    }

    fun isCompatibleWithCurrentScreen(mapping: KeyMapping): Boolean {
        return isCompatibleWithScreen(mapping, Minecraft.getInstance().screen)
    }

    fun isCompatibleWithCurrentScreen(entry: ExternalBindEntry): Boolean {
        return isCompatibleWithScreen(entry, Minecraft.getInstance().screen)
    }

    fun isCompatibleWithScreen(mapping: KeyMapping, screen: Screen?): Boolean {
        val mc = Minecraft.getInstance()
        return if (screen == null) {
            mapping.keyConflictContext != KeyConflictContext.GUI
        } else {
            val isExplicitInGameOverride = store?.getContextOverride(mapping.name) == ContextOverrideMode.IN_GAME
            val isContainerCloseException = !isExplicitInGameOverride &&
                screen is AbstractContainerScreen<*> &&
                !TextInputFocusDetector.isTextInputFocused(screen) &&
                mapping === mc.options.keyInventory
            isContainerCloseException ||
                mapping.keyConflictContext != KeyConflictContext.IN_GAME ||
                mapping.keyConflictContext.isActive
        }
    }

    fun isCompatibleWithScreen(entry: ExternalBindEntry, screen: Screen?): Boolean {
        val override = store?.getContextOverride(entry.id) ?: ContextOverrideMode.DEFAULT
        val effectiveCtx = when (override) {
            ContextOverrideMode.DEFAULT -> entry.defaultContext
            ContextOverrideMode.UNIVERSAL -> KeyContextType.UNIVERSAL
            ContextOverrideMode.IN_GAME -> KeyContextType.IN_GAME
            ContextOverrideMode.GUI -> KeyContextType.GUI
        }
        return if (screen == null) {
            effectiveCtx != KeyContextType.GUI
        } else {
            effectiveCtx != KeyContextType.IN_GAME
        }
    }
}
