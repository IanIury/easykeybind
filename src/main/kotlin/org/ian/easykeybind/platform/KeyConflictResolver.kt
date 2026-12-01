package org.ian.easykeybind.platform

import com.mojang.blaze3d.platform.InputConstants
import com.mojang.blaze3d.vertex.BufferUploader
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.neoforged.neoforge.client.settings.KeyConflictContext
import org.ian.easykeybind.EasyKeybind
import org.ian.easykeybind.client.ui.KeyboardKeyInfoResolver
import org.ian.easykeybind.client.ui.RadialKeybindScreen
import org.ian.easykeybind.client.ui.VisualKeybindManagerScreen
import org.ian.easykeybind.core.config.KeybindConfigStore
import org.ian.easykeybind.core.conflict.ConflictDetectionResult
import org.ian.easykeybind.core.conflict.ConflictDetector
import org.ian.easykeybind.core.conflict.QuickBindPlanner
import org.ian.easykeybind.core.conflict.RememberChoiceTracker
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyModifierType
import org.ian.easykeybind.mixin.KeyMappingAccessor
import org.ian.easykeybind.mixin.MinecraftAccessor
import org.ian.easykeybind.mixin.MouseHandlerAccessor
import org.lwjgl.glfw.GLFW
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates key/mouse HEAD interception, context-aware conflict detection,
 * configurable mod shortcut (default `/`) manager & forced inspection,
 * ABNT2 synthetic Left-Control filtering, and Radial Menu opening while keeping pure detection logic in core/.
 */
object KeyConflictResolver {

    lateinit var configStore: KeybindConfigStore
        private set

    lateinit var bridge: NeoForgeKeyMappingBridge
        private set

    private var initialized = false

    @Volatile
    private var suppressingInterception = false

    @Volatile
    private var modShortcutHeld = false

    @Volatile
    private var modShortcutTapPending = false

    @Volatile
    private var lastLeftCtrlPressTimeMs = 0L

    @Volatile
    private var syntheticLeftCtrlFromAltGr = false

    private data class PendingSoloReleaseState(
        val modifierKey: InputConstants.Key,
        val modifierKeyCode: KeyCode,
        val soloMappingId: String?,
        val soloMapping: KeyMapping?,
        val siblingIds: List<String>,
        val scanCode: Int,
        val modifiers: Int,
        val isScreenOpen: Boolean,
        val targetScreen: Screen?,
        @Volatile var chordTriggeredWhileHeld: Boolean = false
    )

    @Volatile
    private var pendingPostCloseMovementResync = false

    @Volatile
    private var pendingSoloRelease: PendingSoloReleaseState? = null

    private const val REENTRY_COOLDOWN_MS = 150L

    private val discoveredExtraMouseButtons = ConcurrentHashMap.newKeySet<Int>()
    private val heldInputKeys = ConcurrentHashMap.newKeySet<InputConstants.Key>()
    private val suppressedRepeatsUntilRelease = ConcurrentHashMap.newKeySet<InputConstants.Key>()
    private val reentryCooldownUntilMs = ConcurrentHashMap<InputConstants.Key, Long>()
    val lastSelectedIndexByKey: MutableMap<InputConstants.Key, Int> = ConcurrentHashMap()

    @Volatile
    private var activeFreshScreenKeyCode: Int = GLFW.GLFW_KEY_UNKNOWN

    @Volatile
    private var activeFreshScreenScanCode: Int = -1

    @Volatile
    private var activeFreshScreenKeyTimestampNs: Long = 0L

    @Volatile
    private var openingRadialScreen: RadialKeybindScreen? = null

    @Volatile
    private var maskedRadialScreen: RadialKeybindScreen? = null

    private val postClosePreHeldMouseButtons = ConcurrentHashMap.newKeySet<Int>()

    @Volatile
    private var closeTransitionSuppressedKeys: Set<InputConstants.Key> = emptySet()

    fun runWithCloseTransitionSuppression(keys: Collection<KeyCode>, block: () -> Unit) {
        if (keys.isEmpty()) {
            block()
            return
        }
        val previous = closeTransitionSuppressedKeys
        val next = HashSet(previous)
        for (key in keys) {
            if (!key.isUnknown) {
                val inputKey = bridge.toInputKey(key)
                if (inputKey != InputConstants.UNKNOWN) {
                    next.add(inputKey)
                }
            }
        }
        closeTransitionSuppressedKeys = next
        try {
            block()
        } finally {
            closeTransitionSuppressedKeys = previous
        }
    }

    fun isKeySuppressedDuringCloseTransition(inputKey: InputConstants.Key): Boolean {
        if (inputKey == InputConstants.UNKNOWN) return false
        return inputKey in closeTransitionSuppressedKeys
    }

    fun setMaskedRadialScreen(radial: RadialKeybindScreen?) {
        maskedRadialScreen = radial
    }

    fun getMaskedRadialScreenOrNull(): RadialKeybindScreen? = maskedRadialScreen

    fun isScreenMaskedForRadial(): Boolean = maskedRadialScreen != null

    fun getActiveOrOpeningRadialScreen(): RadialKeybindScreen? {
        return (Minecraft.getInstance().screen as? RadialKeybindScreen)
            ?: openingRadialScreen
            ?: maskedRadialScreen
    }

    fun init(configDir: Path) {
        if (initialized) return
        configStore = KeybindConfigStore(configDir).apply { load() }
        RightAltRegistry.attachStore(configStore)
        bridge = NeoForgeKeyMappingBridge(configStore)
        val mc = Minecraft.getInstance()
        if (!KeyBindingIndex.isPopulated()) {
            KeyBindingIndex.rebuild(mc.options.keyMappings.toList())
        }
        RightAltRegistry.invalidateCaches()
        configStore.applyAutoIgnoreRules(bridge.snapshotAllBindings())
        initialized = true
    }

    fun runWithoutInterception(block: () -> Unit) {
        suppressingInterception = true
        try {
            block()
        } finally {
            suppressingInterception = false
        }
    }

    fun recordMouseButton(button: Int) {
        if (button in 5..7) {
            discoveredExtraMouseButtons.add(button)
        }
    }

    fun getDiscoveredMouseButtons(): Set<Int> {
        return discoveredExtraMouseButtons.toSet()
    }

    fun resolveKeyboardInputKey(glfwKey: Int, scanCode: Int): InputConstants.Key {
        if (glfwKey == GLFW.GLFW_KEY_UNKNOWN && scanCode <= 0) {
            return InputConstants.UNKNOWN
        }
        return InputConstants.getKey(glfwKey, scanCode)
    }

    fun markFreshScreenKeyPress(glfwKey: Int, scanCode: Int) {
        activeFreshScreenKeyCode = glfwKey
        activeFreshScreenScanCode = scanCode
        activeFreshScreenKeyTimestampNs = System.nanoTime()
    }

    fun clearFreshScreenKeyPress() {
        activeFreshScreenKeyCode = GLFW.GLFW_KEY_UNKNOWN
        activeFreshScreenScanCode = -1
        activeFreshScreenKeyTimestampNs = 0L
    }

    fun consumeFreshScreenKeyPress(glfwKey: Int, scanCode: Int): Boolean {
        val matches = activeFreshScreenKeyCode == glfwKey &&
            activeFreshScreenScanCode == scanCode &&
            (System.nanoTime() - activeFreshScreenKeyTimestampNs) <= 50_000_000L
        clearFreshScreenKeyPress()
        return matches
    }

    fun onPhysicalKeyPress(window: Long, glfwKey: Int, scanCode: Int) {
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window == mcWindow && mcWindow != 0L) {
            val inputKey = resolveKeyboardInputKey(glfwKey, scanCode)
            if (inputKey != InputConstants.UNKNOWN) {
                heldInputKeys.add(inputKey)
            }
        }
    }

    fun onPhysicalKeyRelease(window: Long, glfwKey: Int, scanCode: Int) {
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window == mcWindow && mcWindow != 0L) {
            val inputKey = resolveKeyboardInputKey(glfwKey, scanCode)
            if (inputKey != InputConstants.UNKNOWN) {
                heldInputKeys.remove(inputKey)
                suppressedRepeatsUntilRelease.remove(inputKey)
            }
            if (scanCode > 0) {
                val scancodeKey = InputConstants.Type.SCANCODE.getOrCreate(scanCode)
                heldInputKeys.remove(scancodeKey)
                suppressedRepeatsUntilRelease.remove(scancodeKey)
            }
        }
    }

    fun onPhysicalMouseRelease(window: Long, button: Int) {
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window == mcWindow && mcWindow != 0L && button >= 0) {
            suppressedRepeatsUntilRelease.remove(InputConstants.Type.MOUSE.getOrCreate(button))
            postClosePreHeldMouseButtons.remove(button)
        }
    }

    fun isScancodePhysicallyDown(window: Long, scanCode: Int): Boolean {
        if (scanCode <= 0 || window == 0L) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || !mc.isWindowActive) return false
        return InputConstants.Type.SCANCODE.getOrCreate(scanCode) in heldInputKeys
    }

    fun isInputKeyPhysicallyDown(window: Long, inputKey: InputConstants.Key): Boolean {
        if (window == 0L || inputKey == InputConstants.UNKNOWN) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || !mc.isWindowActive) return false
        return when (inputKey.type) {
            InputConstants.Type.KEYSYM -> {
                if (inputKey.value == GLFW.GLFW_KEY_LEFT_CONTROL && isSyntheticLeftCtrlActive()) {
                    false
                } else {
                    InputConstants.isKeyDown(window, inputKey.value)
                }
            }
            InputConstants.Type.MOUSE -> GLFW.glfwGetMouseButton(window, inputKey.value) == GLFW.GLFW_PRESS
            InputConstants.Type.SCANCODE -> isScancodePhysicallyDown(window, inputKey.value)
        }
    }

    fun markKeyTriggeredCooldownAndSuppressRepeat(
        keyCode: KeyCode,
        suppressRepeat: Boolean = true,
        applyCooldown: Boolean = true
    ) {
        if (!initialized || keyCode.isUnknown) return
        val inputKey = bridge.toInputKey(keyCode)
        val window = Minecraft.getInstance().window?.window ?: 0L
        markInputKeyCooldownAndSuppressRepeat(
            inputKey = inputKey,
            suppressRepeat = suppressRepeat,
            applyCooldown = applyCooldown,
            window = window
        )
    }

    fun markInputKeyCooldownAndSuppressRepeat(
        inputKey: InputConstants.Key,
        suppressRepeat: Boolean = true,
        applyCooldown: Boolean = true,
        window: Long = Minecraft.getInstance().window?.window ?: 0L
    ) {
        if (inputKey == InputConstants.UNKNOWN) return
        if (applyCooldown) {
            reentryCooldownUntilMs[inputKey] = System.currentTimeMillis() + REENTRY_COOLDOWN_MS
        }
        if (suppressRepeat && window != 0L && isInputKeyPhysicallyDown(window, inputKey)) {
            suppressedRepeatsUntilRelease.add(inputKey)
        }
    }

    fun shouldSuppressRepeatOnKey(window: Long, glfwKey: Int, scanCode: Int): Boolean {
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        val inputKey = resolveKeyboardInputKey(glfwKey, scanCode)
        if (inputKey == InputConstants.UNKNOWN) return false
        return inputKey in suppressedRepeatsUntilRelease
    }

    fun isInputKeyInReentryCooldown(inputKey: InputConstants.Key): Boolean {
        if (inputKey == InputConstants.UNKNOWN) return false
        val until = reentryCooldownUntilMs[inputKey] ?: return false
        if (System.currentTimeMillis() < until) {
            return true
        }
        reentryCooldownUntilMs.remove(inputKey, until)
        return false
    }

    fun getModShortcutDisplayLabel(): String {
        if (!initialized) {
            return KeyboardKeyInfoResolver.safeGetInputKeyDisplayName(EasyKeybind.OPEN_MANAGER_KEY.key)
        }
        val mapping = EasyKeybind.OPEN_MANAGER_KEY
        if (mapping.isUnbound) {
            return KeyboardKeyInfoResolver.safeGetInputKeyDisplayName(InputConstants.UNKNOWN)
        }
        val customFormatted = RightAltRegistry.formatTranslatedMessage(mapping)?.string?.trim()
        if (!customFormatted.isNullOrEmpty()) {
            return customFormatted
        }
        return mapping.translatedKeyMessage.string.ifBlank {
            KeyboardKeyInfoResolver.safeGetInputKeyDisplayName(mapping.key)
        }
    }

    fun onLeftControlPressed(window: Long) {
        val now = System.currentTimeMillis()
        lastLeftCtrlPressTimeMs = now
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window == mcWindow && mcWindow != 0L &&
            GLFW.glfwGetKey(window, GLFW.GLFW_KEY_RIGHT_ALT) == GLFW.GLFW_PRESS
        ) {
            syntheticLeftCtrlFromAltGr = true
        }
    }

    fun onLeftControlReleased(window: Long) {
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return
        if (GLFW.glfwGetKey(window, GLFW.GLFW_KEY_RIGHT_ALT) != GLFW.GLFW_PRESS) {
            syntheticLeftCtrlFromAltGr = false
        }
    }

    fun onRightAltPressedForAbnt2(window: Long) {
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return
        val now = System.currentTimeMillis()
        val leftCtrlDown = InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_CONTROL)
        val isAbnt2SyntheticCtrl = leftCtrlDown && (now - lastLeftCtrlPressTimeMs) <= 35L
        if (isAbnt2SyntheticCtrl) {
            syntheticLeftCtrlFromAltGr = true
            val leftCtrlInputKey = InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_LEFT_CONTROL)
            for (mapping in KeyBindingIndex.getByKey(leftCtrlInputKey)) {
                val accessor = mapping as KeyMappingAccessor
                accessor.`easykeybind$setIsDown`(false)
                accessor.`easykeybind$setClickCount`(0)
            }
        } else if (leftCtrlDown) {
            syntheticLeftCtrlFromAltGr = false
        }
    }

    fun onRightAltReleasedForAbnt2(window: Long) {
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return
        syntheticLeftCtrlFromAltGr = false
    }

    fun isSyntheticLeftCtrlActive(): Boolean {
        if (syntheticLeftCtrlFromAltGr) return true
        val window = Minecraft.getInstance().window?.window ?: return false
        return window != 0L &&
            GLFW.glfwGetKey(window, GLFW.GLFW_KEY_RIGHT_ALT) == GLFW.GLFW_PRESS &&
            (System.currentTimeMillis() - lastLeftCtrlPressTimeMs) <= 35L
    }

    fun shouldSuppressLeftControlKeyEvent(window: Long): Boolean {
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        return syntheticLeftCtrlFromAltGr ||
            GLFW.glfwGetKey(window, GLFW.GLFW_KEY_RIGHT_ALT) == GLFW.GLFW_PRESS
    }

    fun cancelModShortcutTap() {
        modShortcutTapPending = false
    }

    fun resetModShortcutState(clearPhysicalKeys: Boolean = false) {
        modShortcutHeld = false
        modShortcutTapPending = false
        pendingSoloRelease = null
        clearFreshScreenKeyPress()
        if (clearPhysicalKeys) {
            heldInputKeys.clear()
            suppressedRepeatsUntilRelease.clear()
            reentryCooldownUntilMs.clear()
            postClosePreHeldMouseButtons.clear()
        }
    }

    fun isModShortcutHeld(): Boolean {
        if (!modShortcutHeld || !initialized || suppressingInterception) return false
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (mcWindow == 0L || !isModShortcutPhysicallyDown(mcWindow)) {
            modShortcutHeld = false
            modShortcutTapPending = false
            return false
        }
        return true
    }

    private fun isForceInspectComboHeld(window: Long): Boolean {
        if (!initialized || suppressingInterception || window == 0L) return false
        if (!RightAltRegistry.isRightAltDown()) return false
        val shortcut = EasyKeybind.OPEN_MANAGER_KEY
        if (shortcut.isUnbound) return false
        return isModShortcutHeld() || isModShortcutPhysicallyDown(window)
    }

    fun trackModShortcutKeyPressIfMatched(window: Long, glfwKey: Int, scanCode: Int) {
        if (!initialized || suppressingInterception) return
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return
        if (!bridge.screenAllowsExecution(mc.screen) || mc.overlay != null) return

        val shortcut = EasyKeybind.OPEN_MANAGER_KEY
        if (!matchesShortcutKeyboard(shortcut, glfwKey, scanCode)) return

        val rightAltDown = RightAltRegistry.isRightAltDown()
        val normalModSatisfied = isShortcutModifierSatisfied(shortcut)
        val rightAltChordPrefix = rightAltDown && isShortcutCompatibleWithRightAltForcePrefix(shortcut)
        if (!normalModSatisfied && !rightAltChordPrefix) return

        modShortcutHeld = true
        modShortcutTapPending = normalModSatisfied && mc.screen == null && !rightAltDown
        if (!modShortcutTapPending) {
            forceClearBindingsForKey(shortcut.key)
        }
    }

    fun shouldSuppressModShortcutRepeat(window: Long, glfwKey: Int, scanCode: Int): Boolean {
        if (!isModShortcutHeld()) return false
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        return matchesShortcutKeyboard(EasyKeybind.OPEN_MANAGER_KEY, glfwKey, scanCode)
    }

    fun onModShortcutKeyReleased(window: Long, glfwKey: Int, scanCode: Int) {
        if (!initialized) return
        val shortcut = EasyKeybind.OPEN_MANAGER_KEY
        if (!matchesShortcutKeyboard(shortcut, glfwKey, scanCode)) return

        val wasTapPending = modShortcutTapPending
        modShortcutHeld = false
        modShortcutTapPending = false

        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return
        if (!wasTapPending) {
            forceClearBindingsForKey(shortcut.key)
        }
    }

    fun trackModShortcutMousePressIfMatched(window: Long, button: Int) {
        if (!initialized || suppressingInterception) return
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return
        if (!bridge.screenAllowsExecution(mc.screen) || mc.overlay != null) return

        val shortcut = EasyKeybind.OPEN_MANAGER_KEY
        if (!matchesShortcutMouse(shortcut, button)) return

        val rightAltDown = RightAltRegistry.isRightAltDown()
        val normalModSatisfied = isShortcutModifierSatisfied(shortcut)
        val rightAltChordPrefix = rightAltDown && isShortcutCompatibleWithRightAltForcePrefix(shortcut)
        if (!normalModSatisfied && !rightAltChordPrefix) return

        modShortcutHeld = true
        modShortcutTapPending = normalModSatisfied && mc.screen == null && !rightAltDown
        if (!modShortcutTapPending) {
            forceClearBindingsForKey(shortcut.key)
        }
    }

    fun onModShortcutMouseReleased(window: Long, button: Int) {
        if (!initialized) return
        val shortcut = EasyKeybind.OPEN_MANAGER_KEY
        if (!matchesShortcutMouse(shortcut, button)) return

        val wasTapPending = modShortcutTapPending
        modShortcutHeld = false
        modShortcutTapPending = false

        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return
        if (!wasTapPending) {
            forceClearBindingsForKey(shortcut.key)
        }
    }

    fun consumeOpenManagerShortcutClicks() {
        if (!initialized || suppressingInterception) return
        if (isModShortcutHeld()) return
        val mc = Minecraft.getInstance()
        if (!mc.isWindowActive || mc.screen != null || mc.overlay != null) return

        var opened = false
        while (EasyKeybind.OPEN_MANAGER_KEY.consumeClick()) {
            if (!opened) {
                opened = true
                SimulatedKeyDispatcher.clearAll()
                mc.setScreen(VisualKeybindManagerScreen(bridge))
            }
        }
    }

    private fun matchesShortcutKeyboard(shortcut: KeyMapping, glfwKey: Int, scanCode: Int): Boolean {
        if (shortcut.isUnbound) return false
        val inputKey = resolveKeyboardInputKey(glfwKey, scanCode)
        if (inputKey == InputConstants.UNKNOWN) return false
        return shortcut.key == inputKey
    }

    private fun matchesShortcutMouse(shortcut: KeyMapping, button: Int): Boolean {
        if (shortcut.isUnbound) return false
        return shortcut.key.type == InputConstants.Type.MOUSE && shortcut.key.value == button
    }

    private fun isShortcutModifierSatisfied(shortcut: KeyMapping): Boolean {
        if (!RightAltRegistry.isModifierAndChordSatisfied(shortcut)) return false
        return shortcut.keyModifier.isActive(KeyConflictContext.UNIVERSAL)
    }

    private fun isShortcutCompatibleWithRightAltForcePrefix(shortcut: KeyMapping): Boolean {
        val custom = RightAltRegistry.getCustomModifier(shortcut)
        if (custom != null) {
            return RightAltRegistry.isKeyCodeDown(custom)
        }
        return when (RightAltRegistry.getRequiredRightSideModifier(shortcut)) {
            KeyModifierType.RIGHT_SHIFT -> RightAltRegistry.isRightShiftDown()
            KeyModifierType.RIGHT_CONTROL -> RightAltRegistry.isRightCtrlDown()
            KeyModifierType.RIGHT_ALT, null -> when (shortcut.keyModifier) {
                net.neoforged.neoforge.client.settings.KeyModifier.SHIFT ->
                    RightAltRegistry.isLeftShiftDown() || RightAltRegistry.isRightShiftDown()
                net.neoforged.neoforge.client.settings.KeyModifier.CONTROL ->
                    RightAltRegistry.isLeftCtrlDown() || RightAltRegistry.isRightCtrlDown()
                else -> true
            }
            else -> true
        }
    }

    private fun isModShortcutPhysicallyDown(window: Long): Boolean {
        val shortcut = EasyKeybind.OPEN_MANAGER_KEY
        if (shortcut.isUnbound) return false
        return when (shortcut.key.type) {
            InputConstants.Type.KEYSYM -> InputConstants.isKeyDown(window, shortcut.key.value)
            InputConstants.Type.MOUSE -> GLFW.glfwGetMouseButton(window, shortcut.key.value) == GLFW.GLFW_PRESS
            InputConstants.Type.SCANCODE -> isScancodePhysicallyDown(window, shortcut.key.value)
        }
    }

    fun isMovementKey(keyCode: Int, scanCode: Int): Boolean {
        val options = Minecraft.getInstance().options
        return options.keyUp.matches(keyCode, scanCode) ||
            options.keyDown.matches(keyCode, scanCode) ||
            options.keyLeft.matches(keyCode, scanCode) ||
            options.keyRight.matches(keyCode, scanCode) ||
            options.keyJump.matches(keyCode, scanCode) ||
            options.keyShift.matches(keyCode, scanCode) ||
            options.keySprint.matches(keyCode, scanCode)
    }

    fun isAllowedMovementInputKey(inputKey: InputConstants.Key): Boolean {
        if (inputKey == InputConstants.UNKNOWN) return false
        val options = Minecraft.getInstance().options
        return options.keyUp.key == inputKey ||
            options.keyDown.key == inputKey ||
            options.keyLeft.key == inputKey ||
            options.keyRight.key == inputKey ||
            options.keyJump.key == inputKey ||
            options.keyShift.key == inputKey ||
            options.keySprint.key == inputKey
    }

    fun schedulePostCloseMovementResync() {
        pendingPostCloseMovementResync = true
    }

    fun schedulePostCloseHeldMouseResync(buttons: Collection<Int>) {
        postClosePreHeldMouseButtons.clear()
        if (buttons.isNotEmpty()) {
            postClosePreHeldMouseButtons.addAll(buttons)
        }
    }

    fun clearPostCloseHeldMouseResync() {
        postClosePreHeldMouseButtons.clear()
    }

    fun restorePostCloseHeldMouseButtonsIfAny() {
        if (postClosePreHeldMouseButtons.isEmpty()) return
        restoreHeldMouseButtons(postClosePreHeldMouseButtons, allowWhenScreenOpen = true)
    }

    fun shouldPreservePostCloseHeldMouseMapping(mapping: KeyMapping): Boolean {
        if (postClosePreHeldMouseButtons.isEmpty() || mapping.isUnbound) return false
        val key = mapping.key
        if (key.type != InputConstants.Type.MOUSE) return false
        val button = key.value
        if (button !in postClosePreHeldMouseButtons) return false
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window == 0L || !mc.isWindowActive ||
            GLFW.glfwGetMouseButton(window, button) != GLFW.GLFW_PRESS
        ) {
            postClosePreHeldMouseButtons.remove(button)
            return false
        }
        if (SimulatedKeyDispatcher.isManagedSessionInputKey(key)) return false
        if (SimulatedKeyDispatcher.isSuppressedConflicting(mapping)) return false
        if (!RightAltRegistry.isModifierAndChordSatisfied(mapping)) return false
        if (RightAltRegistry.isSuppressedByActiveChordOrRightSide(mapping)) return false
        if (mapping.keyModifier != net.neoforged.neoforge.client.settings.KeyModifier.NONE &&
            !mapping.keyModifier.isActive(KeyConflictContext.UNIVERSAL)
        ) {
            return false
        }
        val activeRadial = getActiveOrOpeningRadialScreen()
        val effectiveScreen = if (activeRadial != null) {
            activeRadial.getParentScreenOrNull()
        } else {
            mc.screen
        }
        return RightAltRegistry.isCompatibleWithScreen(mapping, effectiveScreen)
    }

    fun getGameplayMouseButtons(): Set<Int> {
        val mc = Minecraft.getInstance()
        val result = LinkedHashSet<Int>(2)
        val attackKey = mc.options.keyAttack.key
        if (attackKey.type == InputConstants.Type.MOUSE && attackKey.value >= 0) {
            result.add(attackKey.value)
        }
        val useKey = mc.options.keyUse.key
        if (useKey.type == InputConstants.Type.MOUSE && useKey.value >= 0) {
            result.add(useKey.value)
        }
        return result
    }

    fun getAllRegisteredMappingsForKey(inputKey: InputConstants.Key): List<KeyMapping> {
        if (inputKey == InputConstants.UNKNOWN) return emptyList()
        val mc = Minecraft.getInstance()
        val indexed = KeyBindingIndex.getByKey(inputKey)
        val result = ArrayList<KeyMapping>(indexed.size + 2)
        val seen = HashSet<KeyMapping>(indexed.size + 4)
        for (mapping in indexed) {
            if (mapping.key == inputKey && seen.add(mapping)) {
                result.add(mapping)
            }
        }
        for (mapping in mc.options.keyMappings) {
            if (mapping.key == inputKey && seen.add(mapping)) {
                result.add(mapping)
            }
        }
        return result
    }

    private fun isMappingEligibleForMouseHold(
        mapping: KeyMapping,
        effectiveScreen: Screen?,
        activeRadial: RadialKeybindScreen?
    ): Boolean {
        if (mapping.isUnbound) return false
        if (activeRadial?.isTriggeredByMapping(mapping) == true) return false
        if (SimulatedKeyDispatcher.isSuppressedConflicting(mapping)) return false
        if (!RightAltRegistry.isModifierAndChordSatisfied(mapping)) return false
        if (RightAltRegistry.isSuppressedByActiveChordOrRightSide(mapping)) return false
        if (mapping.keyModifier != net.neoforged.neoforge.client.settings.KeyModifier.NONE &&
            !mapping.keyModifier.isActive(KeyConflictContext.UNIVERSAL)
        ) {
            return false
        }
        return RightAltRegistry.isCompatibleWithScreen(mapping, effectiveScreen)
    }

    fun applyCombatGameplayMouseState(
        inputKey: InputConstants.Key,
        pressed: Boolean,
        incrementClick: Boolean
    ) {
        if (inputKey == InputConstants.UNKNOWN || inputKey.type != InputConstants.Type.MOUSE) return
        val activeRadial = getActiveOrOpeningRadialScreen()
        val effectiveScreen = if (activeRadial != null) {
            activeRadial.getParentScreenOrNull()
        } else {
            Minecraft.getInstance().screen
        }
        val mappings = getAllRegisteredMappingsForKey(inputKey)
        for (mapping in mappings) {
            val accessor = mapping as KeyMappingAccessor
            if (!pressed) {
                if (activeRadial?.isTriggeredByMapping(mapping) != true) {
                    accessor.`easykeybind$setIsDown`(false)
                }
                continue
            }
            if (!isMappingEligibleForMouseHold(mapping, effectiveScreen, activeRadial)) {
                continue
            }
            accessor.`easykeybind$setIsDown`(true)
            if (incrementClick) {
                accessor.`easykeybind$setClickCount`(accessor.`easykeybind$getClickCount`() + 1)
            }
        }
    }

    fun restoreHeldMouseButtons(
        buttons: Collection<Int>,
        allowWhenScreenOpen: Boolean = false
    ) {
        if (buttons.isEmpty()) return
        val mc = Minecraft.getInstance()
        if (!mc.isWindowActive) return
        if (!allowWhenScreenOpen && mc.screen != null) return
        val window = mc.window?.window ?: 0L
        if (window == 0L) return

        val activeRadial = getActiveOrOpeningRadialScreen()
        val effectiveScreen = if (activeRadial != null) {
            activeRadial.getParentScreenOrNull()
        } else {
            mc.screen
        }

        for (button in buttons) {
            if (button < 0 || GLFW.glfwGetMouseButton(window, button) != GLFW.GLFW_PRESS) {
                postClosePreHeldMouseButtons.remove(button)
                continue
            }
            val inputKey = InputConstants.Type.MOUSE.getOrCreate(button)
            if (activeRadial?.isTriggeredByInputKey(inputKey) == true) continue
            if (activeRadial?.isUiConsumedMouseButton(button) == true) continue
            if (SimulatedKeyDispatcher.isManagedSessionInputKey(inputKey)) continue
            if (activeRadial == null && effectiveScreen == null) {
                val mhAccessor = mc.mouseHandler as? MouseHandlerAccessor
                if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                    mhAccessor?.`easykeybind$setLeftPressed`(true)
                } else if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                    mhAccessor?.`easykeybind$setRightPressed`(true)
                }
            }
            val mappings = getAllRegisteredMappingsForKey(inputKey)
            for (mapping in mappings) {
                if (!isMappingEligibleForMouseHold(mapping, effectiveScreen, activeRadial)) continue
                (mapping as KeyMappingAccessor).`easykeybind$setIsDown`(true)
            }
        }
    }

    fun onClientTickPre() {
        val mc = Minecraft.getInstance()
        if (!mc.isWindowActive) {
            heldInputKeys.clear()
            suppressedRepeatsUntilRelease.clear()
            reentryCooldownUntilMs.clear()
            postClosePreHeldMouseButtons.clear()
            val pending = pendingSoloRelease
            pendingSoloRelease = null
            if (pending != null) {
                clearKeyMappingDownState(pending.modifierKey)
            }
            clearFreshScreenKeyPress()
        }
        if (!pendingPostCloseMovementResync) return
        if (mc.screen != null) return
        pendingPostCloseMovementResync = false
        resyncMovementKeys()
        if (postClosePreHeldMouseButtons.isNotEmpty()) {
            restoreHeldMouseButtons(postClosePreHeldMouseButtons)
            postClosePreHeldMouseButtons.clear()
        }
    }

    fun resyncMovementKeys() {
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: return
        if (window == 0L || !mc.isWindowActive) return

        val options = mc.options
        val movementMappings = arrayOf(
            options.keyUp,
            options.keyDown,
            options.keyLeft,
            options.keyRight,
            options.keyJump,
            options.keyShift,
            options.keySprint
        )

        for (mapping in movementMappings) {
            if (mapping.isUnbound) continue
            if (SimulatedKeyDispatcher.isSuppressedConflicting(mapping)) continue
            if (!RightAltRegistry.isModifierAndChordSatisfied(mapping)) continue

            val key = mapping.key
            val physicallyDown = when (key.type) {
                InputConstants.Type.KEYSYM -> {
                    if (key.value == GLFW.GLFW_KEY_LEFT_CONTROL && isSyntheticLeftCtrlActive()) {
                        false
                    } else {
                        InputConstants.isKeyDown(window, key.value)
                    }
                }
                InputConstants.Type.MOUSE -> GLFW.glfwGetMouseButton(window, key.value) == GLFW.GLFW_PRESS
                InputConstants.Type.SCANCODE -> isScancodePhysicallyDown(window, key.value)
            }

            if (physicallyDown) {
                (mapping as KeyMappingAccessor).`easykeybind$setIsDown`(true)
            }
        }
    }

    fun clearKeyMappingDownState(inputKey: InputConstants.Key) {
        if (inputKey == InputConstants.UNKNOWN) return
        val mappings = getAllRegisteredMappingsForKey(inputKey)
        if (mappings.isEmpty()) return
        for (mapping in mappings) {
            if (!SimulatedKeyDispatcher.isForcedDown(mapping)) {
                SimulatedKeyDispatcher.resetMappingDownState(mapping)
            } else {
                val accessor = mapping as KeyMappingAccessor
                accessor.`easykeybind$setIsDown`(false)
                accessor.`easykeybind$setClickCount`(0)
            }
        }
    }

    fun clearNonTargetMappingsForKey(inputKey: InputConstants.Key, targetMapping: KeyMapping) {
        if (inputKey == InputConstants.UNKNOWN) return
        val mappings = getAllRegisteredMappingsForKey(inputKey)
        if (mappings.isEmpty()) return
        for (mapping in mappings) {
            if (mapping === targetMapping) continue
            if (!SimulatedKeyDispatcher.isForcedDown(mapping)) {
                SimulatedKeyDispatcher.resetMappingDownState(mapping)
            } else {
                val accessor = mapping as KeyMappingAccessor
                accessor.`easykeybind$setIsDown`(false)
                accessor.`easykeybind$setClickCount`(0)
            }
        }
    }

    fun forceClearBindingsForKey(inputKey: InputConstants.Key) {
        SimulatedKeyDispatcher.clearAll()
        clearKeyMappingDownState(inputKey)
    }

    fun isPendingSoloReleaseKey(inputKey: InputConstants.Key): Boolean {
        val pending = pendingSoloRelease ?: return false
        return inputKey != InputConstants.UNKNOWN && pending.modifierKey == inputKey
    }

    fun isPendingSoloHoldMapping(mapping: KeyMapping): Boolean {
        val pending = pendingSoloRelease ?: return false
        if (pending.chordTriggeredWhileHeld) return false
        val solo = pending.soloMapping ?: return false
        if (solo !== mapping) return false
        if (mapping === EasyKeybind.OPEN_MANAGER_KEY || mapping.isUnbound) return false
        if (!initialized || suppressingInterception) return false

        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window == 0L || !mc.isWindowActive || mc.overlay != null) {
            pendingSoloRelease = null
            clearKeyMappingDownState(pending.modifierKey)
            return false
        }
        if (!isInputKeyPhysicallyDown(window, pending.modifierKey)) {
            pendingSoloRelease = null
            clearKeyMappingDownState(pending.modifierKey)
            return false
        }
        if (getActiveOrOpeningRadialScreen() != null) return false
        val screenMatches = if (pending.isScreenOpen) {
            mc.screen === pending.targetScreen
        } else {
            mc.screen == null
        }
        if (!screenMatches) return false
        if (SimulatedKeyDispatcher.isSuppressedConflicting(mapping)) return false
        if (!RightAltRegistry.isModifierAndChordSatisfied(mapping)) return false
        if (RightAltRegistry.isSuppressedByActiveChordOrRightSide(mapping)) return false
        if (mapping.keyModifier != net.neoforged.neoforge.client.settings.KeyModifier.NONE &&
            !mapping.keyModifier.isActive(KeyConflictContext.UNIVERSAL)
        ) {
            return false
        }
        return RightAltRegistry.isCompatibleWithScreen(mapping, pending.targetScreen)
    }

    fun restorePendingSoloHoldIfAny() {
        val pending = pendingSoloRelease ?: return
        val solo = pending.soloMapping ?: return
        if (isPendingSoloHoldMapping(solo)) {
            (solo as KeyMappingAccessor).`easykeybind$setIsDown`(true)
        }
    }

    fun shouldSuppressPendingSoloRepeat(window: Long, glfwKey: Int, scanCode: Int): Boolean {
        val pending = pendingSoloRelease ?: return false
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        if (pending.modifierKey.type == InputConstants.Type.MOUSE) return false
        val repeated = resolveKeyboardInputKey(glfwKey, scanCode)
        return repeated != InputConstants.UNKNOWN && repeated == pending.modifierKey
    }

    fun tryHandlePendingSoloRelease(window: Long, glfwKey: Int, scanCode: Int, modifiers: Int): Boolean {
        val pending = pendingSoloRelease ?: return false
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        if (pending.modifierKey.type == InputConstants.Type.MOUSE) return false
        val released = resolveKeyboardInputKey(glfwKey, scanCode)
        if (released == InputConstants.UNKNOWN || released != pending.modifierKey) return false

        pendingSoloRelease = null
        clearKeyMappingDownState(released)
        if (pending.chordTriggeredWhileHeld) {
            return true
        }
        executeDeferredSoloRelease(pending, modifiers)
        return true
    }

    fun tryHandlePendingSoloMouseRelease(window: Long, button: Int, modifiers: Int): Boolean {
        val pending = pendingSoloRelease ?: return false
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        if (pending.modifierKey.type != InputConstants.Type.MOUSE || pending.modifierKey.value != button) {
            return false
        }

        pendingSoloRelease = null
        clearKeyMappingDownState(pending.modifierKey)
        if (pending.chordTriggeredWhileHeld) {
            return true
        }
        executeDeferredSoloRelease(pending, modifiers)
        return true
    }

    private fun executeDeferredSoloRelease(pending: PendingSoloReleaseState, releaseModifiers: Int) {
        if (!initialized || suppressingInterception) return
        val soloMappingId = pending.soloMappingId ?: return
        val mc = Minecraft.getInstance()
        if (!mc.isWindowActive || mc.overlay != null) return

        if (pending.isScreenOpen) {
            val targetScreen = pending.targetScreen ?: return
            if (mc.screen !== targetScreen) return
            bridge.triggerScreenBinding(
                keyId = soloMappingId,
                conflictingKeyIds = pending.siblingIds,
                parentScreen = targetScreen,
                physicalKey = pending.modifierKeyCode,
                scanCode = pending.scanCode,
                modifiers = releaseModifiers
            )
        } else {
            if (mc.screen != null) return
            if (soloMappingId == KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID) {
                SimulatedKeyDispatcher.clearAll()
                mc.setScreen(VisualKeybindManagerScreen(bridge))
                return
            }
            bridge.triggerSingleBinding(
                keyId = soloMappingId,
                conflictingKeyIds = pending.siblingIds,
                physicalKey = pending.modifierKeyCode,
                activeModifier = KeyModifierType.NONE,
                activeCustomModifier = null,
                scanCode = pending.scanCode,
                modifiers = releaseModifiers,
                recordGrace = false
            )
        }
    }

    /**
     * Force-Inspect Any Key is triggered exclusively by holding BOTH:
     * R-Alt (GLFW_KEY_RIGHT_ALT) + [OPEN_MANAGER_KEY] + pressing target key K.
     */
    fun tryHandleModShortcutForceOpen(window: Long, glfwKey: Int, scanCode: Int, modifiers: Int): Boolean {
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        if (!isForceInspectComboHeld(mcWindow)) return false
        if (mc.overlay != null) return false
        if ((glfwKey == GLFW.GLFW_KEY_UNKNOWN && scanCode <= 0) ||
            glfwKey == GLFW.GLFW_KEY_ESCAPE ||
            glfwKey == GLFW.GLFW_KEY_RIGHT_ALT ||
            (glfwKey != GLFW.GLFW_KEY_UNKNOWN && QuickBindPlanner.isOsReservedShortcut(glfwKey, KeyModifierType.NONE))
        ) {
            return false
        }
        if (matchesShortcutKeyboard(EasyKeybind.OPEN_MANAGER_KEY, glfwKey, scanCode)) {
            return false
        }

        val currentScreen = mc.screen
        if (!bridge.screenAllowsExecution(currentScreen)) return false

        val inputKey = resolveKeyboardInputKey(glfwKey, scanCode)
        if (inputKey == InputConstants.UNKNOWN) return false
        val keyCode = bridge.toKeyCode(inputKey)
        if (keyCode.isUnknown) return false

        pendingSoloRelease?.let { pending ->
            if (pending.modifierKey == EasyKeybind.OPEN_MANAGER_KEY.key ||
                pending.modifierKey.value == GLFW.GLFW_KEY_RIGHT_ALT
            ) {
                pending.chordTriggeredWhileHeld = true
            }
        }
        modShortcutTapPending = false
        val allMatching = bridge.snapshotBindingsForKey(inputKey, currentScreen)
        val parentScreen = currentScreen?.takeUnless { it is RadialKeybindScreen }

        forceClearBindingsForKey(inputKey)
        forceClearBindingsForKey(EasyKeybind.OPEN_MANAGER_KEY.key)
        openRadialScreen(
            mc = mc,
            radialScreen = RadialKeybindScreen(
                conflictResult = ConflictDetectionResult(
                    pressedKey = keyCode,
                    activeModifier = KeyModifierType.NONE,
                    conflictingBindings = allMatching
                ),
                bridge = bridge,
                parentScreen = parentScreen,
                pressedScanCode = scanCode,
                pressedModifiers = modifiers,
                isDefaultLookupMode = false,
                isForcedInspectMode = true
            ),
            parentScreen = parentScreen
        )
        return true
    }

    fun tryHandleModShortcutMouseForceOpen(window: Long, button: Int, modifiers: Int): Boolean {
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        if (!isForceInspectComboHeld(mcWindow)) return false
        if (mc.screen != null || mc.overlay != null) return false
        if (button < 0) return false
        if (matchesShortcutMouse(EasyKeybind.OPEN_MANAGER_KEY, button)) {
            return false
        }

        val inputKey = InputConstants.Type.MOUSE.getOrCreate(button)
        val keyCode = bridge.toKeyCode(inputKey)
        if (keyCode.isUnknown) return false

        pendingSoloRelease?.let { pending ->
            if (pending.modifierKey == EasyKeybind.OPEN_MANAGER_KEY.key ||
                pending.modifierKey.value == GLFW.GLFW_KEY_RIGHT_ALT
            ) {
                pending.chordTriggeredWhileHeld = true
            }
        }
        modShortcutTapPending = false
        val allMatching = bridge.snapshotBindingsForKey(inputKey, null)

        forceClearBindingsForKey(inputKey)
        forceClearBindingsForKey(EasyKeybind.OPEN_MANAGER_KEY.key)
        openRadialScreen(
            mc = mc,
            radialScreen = RadialKeybindScreen(
                conflictResult = ConflictDetectionResult(
                    pressedKey = keyCode,
                    activeModifier = KeyModifierType.NONE,
                    conflictingBindings = allMatching
                ),
                bridge = bridge,
                parentScreen = null,
                pressedScanCode = 0,
                pressedModifiers = modifiers,
                isDefaultLookupMode = false,
                isForcedInspectMode = true
            ),
            parentScreen = null
        )
        return true
    }

    /**
     * Called at KeyboardHandler.keyPress @At("HEAD") before hardcoded checks
     * like keyScreenshot, keyFullscreen, debug keys, screen.keyPressed, or KeyMapping.click.
     */
    fun tryHandleKeyPressHead(window: Long, glfwKey: Int, scanCode: Int, modifiers: Int): Boolean {
        if (!initialized || suppressingInterception) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        if (mc.overlay != null) return false
        if (glfwKey == GLFW.GLFW_KEY_ESCAPE || (glfwKey == GLFW.GLFW_KEY_UNKNOWN && scanCode <= 0)) return false
        if (glfwKey != GLFW.GLFW_KEY_F3 && InputConstants.isKeyDown(mcWindow, GLFW.GLFW_KEY_F3)) {
            return false
        }

        val currentScreen = mc.screen
        if (!bridge.screenAllowsExecution(currentScreen)) return false

        val inputKey = resolveKeyboardInputKey(glfwKey, scanCode)
        if (inputKey == InputConstants.UNKNOWN) return false
        return detectAndOpenRadial(
            inputKey = inputKey,
            previousScreen = currentScreen,
            pressedScanCode = scanCode,
            pressedModifiers = modifiers,
            window = window,
            glfwKey = glfwKey
        )
    }

    fun tryHandleMouseButtonHead(window: Long, button: Int, modifiers: Int): Boolean {
        if (!initialized || suppressingInterception) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        if (mc.screen != null || mc.overlay != null) return false

        val inputKey = InputConstants.Type.MOUSE.getOrCreate(button)
        return detectAndOpenRadial(
            inputKey = inputKey,
            previousScreen = null,
            pressedScanCode = 0,
            pressedModifiers = modifiers,
            window = window,
            glfwKey = GLFW.GLFW_KEY_UNKNOWN,
            mouseButton = button
        )
    }

    fun tryHandleScreenKeyPressedPre(screen: Screen, glfwKey: Int, scanCode: Int, modifiers: Int = 0): Boolean {
        if (!initialized || suppressingInterception) return false
        if (glfwKey == GLFW.GLFW_KEY_ESCAPE || (glfwKey == GLFW.GLFW_KEY_UNKNOWN && scanCode <= 0)) return false
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (mcWindow != 0L && glfwKey != GLFW.GLFW_KEY_F3 && InputConstants.isKeyDown(mcWindow, GLFW.GLFW_KEY_F3)) {
            return false
        }
        if (!bridge.screenAllowsExecution(screen)) return false

        val inputKey = resolveKeyboardInputKey(glfwKey, scanCode)
        if (inputKey == InputConstants.UNKNOWN) return false
        return detectAndOpenRadial(
            inputKey = inputKey,
            previousScreen = screen,
            pressedScanCode = scanCode,
            pressedModifiers = modifiers,
            window = mcWindow,
            glfwKey = glfwKey
        )
    }

    fun getRememberedSliceIndex(inputKey: InputConstants.Key, sliceCount: Int): Int? {
        if (inputKey == InputConstants.UNKNOWN || sliceCount <= 0) return null
        val saved = lastSelectedIndexByKey[inputKey] ?: return null
        return saved.takeIf { it in 0 until sliceCount }
    }

    fun recordLastSelectedIndex(inputKey: InputConstants.Key, sliceIndex: Int) {
        if (inputKey == InputConstants.UNKNOWN || sliceIndex < 0) return
        lastSelectedIndexByKey[inputKey] = sliceIndex
    }

    fun clearRememberedChoices() {
        lastSelectedIndexByKey.clear()
    }

    fun onMappingsReset() {
        DoubleTapGraceTracker.clear()
        lastSelectedIndexByKey.clear()
        reentryCooldownUntilMs.clear()
        suppressedRepeatsUntilRelease.clear()
        postClosePreHeldMouseButtons.clear()
        val pending = pendingSoloRelease
        pendingSoloRelease = null
        if (pending != null) {
            clearKeyMappingDownState(pending.modifierKey)
        }
        if (getActiveOrOpeningRadialScreen() == null) {
            SimulatedKeyDispatcher.clearAll()
        }
    }

    fun invalidateBindingCaches(rebuildIndexAndMapping: Boolean = false) {
        onMappingsReset()
        RightAltRegistry.invalidateCaches()
        if (rebuildIndexAndMapping) {
            KeyMapping.resetMapping()
            KeyMapping.releaseAll()
        }
    }

    fun tryHandleRadialOpenManagerKeyContextMenu(
        window: Long,
        radialScreen: RadialKeybindScreen,
        glfwKey: Int,
        scanCode: Int
    ): Boolean {
        if (!initialized || suppressingInterception) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L || mc.overlay != null) return false
        val shortcut = EasyKeybind.OPEN_MANAGER_KEY
        if (!matchesShortcutKeyboard(shortcut, glfwKey, scanCode)) return false
        if (!isShortcutModifierSatisfied(shortcut)) return false

        if (radialScreen.isCombatMouseGrabActive()) {
            forceClearBindingsForKey(shortcut.key)
            clearFreshScreenKeyPress()
            cancelModShortcutTap()
            radialScreen.openContextMenuForActiveCombatSlice()
            return true
        }
        if (radialScreen.isContextMenuOpenInCombatMode()) {
            forceClearBindingsForKey(shortcut.key)
            clearFreshScreenKeyPress()
            cancelModShortcutTap()
            radialScreen.closeContextMenuFromShortcut()
            return true
        }
        return false
    }

    fun tryHandleRadialOpenManagerMouseContextMenu(
        window: Long,
        radialScreen: RadialKeybindScreen,
        button: Int
    ): Boolean {
        if (!initialized || suppressingInterception || button < 3) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L || mc.overlay != null) return false
        val shortcut = EasyKeybind.OPEN_MANAGER_KEY
        if (!matchesShortcutMouse(shortcut, button)) return false
        if (!isShortcutModifierSatisfied(shortcut)) return false

        if (radialScreen.isCombatMouseGrabActive()) {
            forceClearBindingsForKey(shortcut.key)
            clearFreshScreenKeyPress()
            cancelModShortcutTap()
            radialScreen.openContextMenuForActiveCombatSlice()
            return true
        }
        if (radialScreen.isContextMenuOpenInCombatMode()) {
            forceClearBindingsForKey(shortcut.key)
            clearFreshScreenKeyPress()
            cancelModShortcutTap()
            radialScreen.closeContextMenuFromShortcut()
            return true
        }
        return false
    }

    fun tryHandleHeldRadialChordPress(
        window: Long,
        radialScreen: RadialKeybindScreen,
        glfwKey: Int,
        scanCode: Int,
        modifiers: Int
    ): Boolean {
        if (!initialized || suppressingInterception) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L || mc.overlay != null) return false
        if (glfwKey == GLFW.GLFW_KEY_ESCAPE || (glfwKey == GLFW.GLFW_KEY_UNKNOWN && scanCode <= 0)) return false
        if (glfwKey != GLFW.GLFW_KEY_F3 && InputConstants.isKeyDown(mcWindow, GLFW.GLFW_KEY_F3)) return false
        val pressedInputKey = resolveKeyboardInputKey(glfwKey, scanCode)
        if (pressedInputKey == InputConstants.UNKNOWN) return false
        return tryExecuteHeldRadialChord(
            window = window,
            radialScreen = radialScreen,
            pressedInputKey = pressedInputKey,
            scanCode = scanCode,
            modifiers = modifiers
        )
    }

    fun tryHandleHeldRadialChordMousePress(
        window: Long,
        radialScreen: RadialKeybindScreen,
        button: Int,
        modifiers: Int
    ): Boolean {
        if (!initialized || suppressingInterception) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L || mc.overlay != null) return false
        if (button < 3) return false
        val pressedInputKey = InputConstants.Type.MOUSE.getOrCreate(button)
        return tryExecuteHeldRadialChord(
            window = window,
            radialScreen = radialScreen,
            pressedInputKey = pressedInputKey,
            scanCode = 0,
            modifiers = modifiers
        )
    }

    private fun tryExecuteHeldRadialChord(
        window: Long,
        radialScreen: RadialKeybindScreen,
        pressedInputKey: InputConstants.Key,
        scanCode: Int,
        modifiers: Int
    ): Boolean {
        if (!radialScreen.canHandleHeldChord()) return false
        if (!radialScreen.isTriggerKeyPhysicallyHeld(window)) return false

        val triggerKeyCode = radialScreen.getTriggerKeyCode()
        if (triggerKeyCode.isUnknown) return false
        val triggerInputKey = bridge.toInputKey(triggerKeyCode)
        if (pressedInputKey == triggerInputKey) return false

        val candidates = KeyBindingIndex.getByKey(pressedInputKey)
        if (candidates.isEmpty()) return false

        val parentScreen = radialScreen.getParentScreenOrNull()
        val isScreenOpen = parentScreen != null
        val customChords = ArrayList<KeyBindingSnapshot>()
        val nativeModifierMatches = ArrayList<KeyBindingSnapshot>()
        for (mapping in candidates) {
            if (configStore.isIgnored(mapping.name)) continue
            val customMod = RightAltRegistry.getCustomModifier(mapping)
            if (customMod != null) {
                if (customMod.type == triggerKeyCode.type && customMod.value == triggerKeyCode.value) {
                    val snapshot = bridge.toSnapshot(mapping, parentScreen)
                    if (ConflictDetector.isBindingCompatibleWithContext(snapshot, isScreenOpen)) {
                        customChords.add(snapshot)
                    }
                }
            } else if (RightAltRegistry.mappingMatchesPhysicalModifier(mapping, triggerInputKey)) {
                val snapshot = bridge.toSnapshot(mapping, parentScreen)
                if (ConflictDetector.isBindingCompatibleWithContext(snapshot, isScreenOpen)) {
                    nativeModifierMatches.add(snapshot)
                }
            }
        }
        val matchingChords = customChords.ifEmpty { nativeModifierMatches }
        if (matchingChords.isEmpty()) return false

        if (isInputKeyInReentryCooldown(pressedInputKey)) {
            markInputKeyCooldownAndSuppressRepeat(pressedInputKey, suppressRepeat = true, applyCooldown = false, window = window)
            clearKeyMappingDownState(pressedInputKey)
            return true
        }

        val mc = Minecraft.getInstance()
        val pressedKeyCode = bridge.toKeyCode(pressedInputKey)

        if (matchingChords.size >= 2) {
            val firstMatch = matchingChords.first()
            markInputKeyCooldownAndSuppressRepeat(pressedInputKey, suppressRepeat = true, applyCooldown = false, window = window)
            clearKeyMappingDownState(pressedInputKey)
            clearKeyMappingDownState(triggerInputKey)
            runWithCloseTransitionSuppression(listOf(triggerKeyCode, pressedKeyCode)) {
                radialScreen.closeForExternalDispatch()
            }
            openRadialScreen(
                mc = mc,
                radialScreen = RadialKeybindScreen(
                    conflictResult = ConflictDetectionResult(
                        pressedKey = pressedKeyCode,
                        activeModifier = firstMatch.modifier,
                        conflictingBindings = matchingChords,
                        activeCustomModifier = firstMatch.customModifier
                    ),
                    bridge = bridge,
                    parentScreen = parentScreen,
                    pressedScanCode = scanCode,
                    pressedModifiers = modifiers
                ),
                parentScreen = parentScreen
            )
            return true
        }

        val target = matchingChords.first()
        markInputKeyCooldownAndSuppressRepeat(pressedInputKey, suppressRepeat = true, applyCooldown = true, window = window)
        markInputKeyCooldownAndSuppressRepeat(triggerInputKey, suppressRepeat = true, applyCooldown = true, window = window)
        clearKeyMappingDownState(pressedInputKey)
        clearKeyMappingDownState(triggerInputKey)

        val conflictingIds = bridge.snapshotBindingsForKey(pressedInputKey, parentScreen)
            .map { it.id }
            .let { ids -> if (target.id in ids) ids else listOf(target.id) + ids }

        runWithCloseTransitionSuppression(listOf(triggerKeyCode, pressedKeyCode)) {
            radialScreen.closeForExternalDispatch()
        }
        if (parentScreen != null) {
            bridge.triggerScreenBinding(
                keyId = target.id,
                conflictingKeyIds = conflictingIds,
                parentScreen = parentScreen,
                physicalKey = pressedKeyCode,
                scanCode = scanCode,
                modifiers = modifiers
            )
        } else {
            if (target.id == KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID) {
                SimulatedKeyDispatcher.clearAll()
                mc.setScreen(VisualKeybindManagerScreen(bridge))
                return true
            }
            bridge.triggerSingleBinding(
                keyId = target.id,
                conflictingKeyIds = conflictingIds,
                physicalKey = pressedKeyCode,
                activeModifier = target.modifier,
                activeCustomModifier = target.customModifier,
                scanCode = scanCode,
                modifiers = modifiers,
                recordGrace = false,
                forceSinglePulse = false
            )
            resyncMovementKeys()
        }
        return true
    }

    private fun openRadialScreen(
        mc: Minecraft,
        radialScreen: RadialKeybindScreen,
        parentScreen: Screen?
    ) {
        val triggerKeyCode = radialScreen.getTriggerKeyCode()
        if (!triggerKeyCode.isUnknown) {
            markKeyTriggeredCooldownAndSuppressRepeat(
                keyCode = triggerKeyCode,
                suppressRepeat = true,
                applyCooldown = false
            )
        }
        openingRadialScreen = radialScreen
        try {
            if (parentScreen == null) {
                mc.setScreen(radialScreen)
            } else {
                // Preserve parentScreen intact without triggering Screen.removed() or Menu.removed()
                BufferUploader.reset()
                mc.mouseHandler.releaseMouse()
                KeyMapping.releaseAll()
                (mc as MinecraftAccessor).`easykeybind$setScreenField`(radialScreen)
                radialScreen.added()
                val win = mc.window
                radialScreen.init(mc, win.guiScaledWidth, win.guiScaledHeight)
            }
            radialScreen.restorePreHeldMouseMappings()
            if (radialScreen.shouldMaskScreenForGameplayTick()) {
                radialScreen.syncMaskedGameplayMouseMappings()
            }
        } finally {
            openingRadialScreen = null
        }
    }

    private fun detectAndOpenRadial(
        inputKey: InputConstants.Key,
        previousScreen: Screen?,
        pressedScanCode: Int,
        pressedModifiers: Int,
        window: Long = 0L,
        glfwKey: Int = GLFW.GLFW_KEY_UNKNOWN,
        mouseButton: Int = -1
    ): Boolean {
        val mc = Minecraft.getInstance()
        if (!bridge.screenAllowsExecution(previousScreen)) return false

        if (isInputKeyInReentryCooldown(inputKey)) {
            markInputKeyCooldownAndSuppressRepeat(
                inputKey = inputKey,
                suppressRepeat = true,
                applyCooldown = false,
                window = window
            )
            clearKeyMappingDownState(inputKey)
            return true
        }

        val openManagerShortcut = EasyKeybind.OPEN_MANAGER_KEY
        val isOpenManagerKey = !openManagerShortcut.isUnbound && openManagerShortcut.key == inputKey

        // Holding R-Alt + pressing OPEN_MANAGER_KEY arms Force-Inspect prefix (R-Alt + [OPEN_MANAGER_KEY] + K)
        // before conflict resolution on OPEN_MANAGER_KEY itself (unless OPEN_MANAGER_KEY itself requires Alt/R-Alt/chord).
        if (isOpenManagerKey && RightAltRegistry.isRightAltDown()) {
            val openReqRight = RightAltRegistry.getRequiredRightSideModifier(openManagerShortcut)
            val openCustomMod = RightAltRegistry.getCustomModifier(openManagerShortcut)
            if (openReqRight != KeyModifierType.RIGHT_ALT &&
                openManagerShortcut.keyModifier != net.neoforged.neoforge.client.settings.KeyModifier.ALT &&
                openCustomMod == null &&
                isShortcutCompatibleWithRightAltForcePrefix(openManagerShortcut)
            ) {
                forceClearBindingsForKey(inputKey)
                if (window != 0L) {
                    if (inputKey.type == InputConstants.Type.MOUSE && mouseButton >= 0) {
                        trackModShortcutMousePressIfMatched(window, mouseButton)
                    } else {
                        trackModShortcutKeyPressIfMatched(window, glfwKey, pressedScanCode)
                    }
                }
                return true
            }
        }

        // O(1) index lookup: avoid scanning all game KeyMappings on every key press
        val keyCandidates = KeyBindingIndex.getByKey(inputKey)
        val activeCustomMods = if (keyCandidates.isNotEmpty()) {
            RightAltRegistry.getActiveCustomModifiersForKey(inputKey)
        } else {
            emptySet()
        }
        markPendingSoloChordTriggeredIfMatched(keyCandidates, activeCustomMods)

        if (!isOpenManagerKey && keyCandidates.size < 2) {
            return tryArmPendingSoloModifierRelease(
                inputKey = inputKey,
                previousScreen = previousScreen,
                pressedScanCode = pressedScanCode,
                pressedModifiers = pressedModifiers,
                activeCustomMods = activeCustomMods,
                existingCandidates = keyCandidates
            )
        }

        // O(1) HashSet ignore check before allocating snapshots or querying modifiers
        if (!isOpenManagerKey) {
            var nonIgnoredCount = 0
            for (mapping in keyCandidates) {
                if (!configStore.isIgnored(mapping.name)) {
                    nonIgnoredCount++
                    if (nonIgnoredCount >= 2) break
                }
            }
            if (nonIgnoredCount < 2) {
                if (activeCustomMods.isNotEmpty()) {
                    clearNonChordMappings(keyCandidates, activeCustomMods)
                    return false
                }
                return tryArmPendingSoloModifierRelease(
                    inputKey = inputKey,
                    previousScreen = previousScreen,
                    pressedScanCode = pressedScanCode,
                    pressedModifiers = pressedModifiers,
                    activeCustomMods = activeCustomMods,
                    existingCandidates = keyCandidates
                )
            }
        }

        val parentScreen = previousScreen?.takeUnless { it is RadialKeybindScreen }
        val isScreenOpen = parentScreen != null

        val keyCode = bridge.toKeyCode(inputKey)
        val activeModifiers = bridge.getActiveModifiersForKey(inputKey)
        val snapshots = bridge.snapshotBindingsForKey(inputKey, previousScreen)

        val result = ConflictDetector.detectRealConflict(
            pressedKey = keyCode,
            activeModifiers = activeModifiers,
            allBindings = snapshots,
            screenAllowsExecution = true,
            isScreenOpen = isScreenOpen,
            activeCustomModifiers = activeCustomMods
        )
        if (result == null) {
            // Holding R-Alt + pressing OPEN_MANAGER_KEY arms Force-Inspect prefix (R-Alt + [OPEN_MANAGER_KEY] + K)
            // without letting ignored triggers (e.g. key.command) consume the key or prematurely opening Manager.
            if (isOpenManagerKey &&
                RightAltRegistry.isRightAltDown() &&
                isShortcutCompatibleWithRightAltForcePrefix(openManagerShortcut)
            ) {
                forceClearBindingsForKey(inputKey)
                if (window != 0L) {
                    if (inputKey.type == InputConstants.Type.MOUSE && mouseButton >= 0) {
                        trackModShortcutMousePressIfMatched(window, mouseButton)
                    } else {
                        trackModShortcutKeyPressIfMatched(window, glfwKey, pressedScanCode)
                    }
                }
                return true
            }

            if (activeCustomMods.isEmpty() &&
                tryArmPendingSoloModifierRelease(
                    inputKey = inputKey,
                    previousScreen = previousScreen,
                    pressedScanCode = pressedScanCode,
                    pressedModifiers = pressedModifiers,
                    activeCustomMods = activeCustomMods,
                    existingCandidates = keyCandidates,
                    precomputedKeyCode = keyCode,
                    precomputedActiveModifiers = activeModifiers,
                    precomputedSnapshots = snapshots
                )
            ) {
                return true
            }

            // Priority protection: if OPEN_MANAGER_KEY shares a key ONLY with ignored triggers (e.g. key.command),
            // cancel native input so ignored triggers do not swallow the key and open VisualKeybindManagerScreen directly.
            if (isOpenManagerKey &&
                ConflictDetector.shouldOpenManagerDirectly(
                    pressedKey = keyCode,
                    activeModifiers = activeModifiers,
                    allBindings = snapshots,
                    screenAllowsExecution = true,
                    isScreenOpen = isScreenOpen,
                    activeCustomModifiers = activeCustomMods,
                    openManagerBindingId = KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID
                )
            ) {
                forceClearBindingsForKey(inputKey)
                resetModShortcutState()
                SimulatedKeyDispatcher.clearAll()
                mc.setScreen(VisualKeybindManagerScreen(bridge))
                return true
            }

            if (activeCustomMods.isNotEmpty()) {
                clearNonChordMappings(keyCandidates, activeCustomMods)
            }
            return false
        }

        forceClearBindingsForKey(inputKey)
        openRadialScreen(
            mc = mc,
            radialScreen = RadialKeybindScreen(
                conflictResult = result,
                bridge = bridge,
                parentScreen = parentScreen,
                pressedScanCode = pressedScanCode,
                pressedModifiers = pressedModifiers
            ),
            parentScreen = parentScreen
        )
        return true
    }

    private fun markPendingSoloChordTriggeredIfMatched(
        keyCandidates: List<KeyMapping>,
        activeCustomMods: Set<KeyCode>
    ) {
        val pending = pendingSoloRelease ?: return
        if (keyCandidates.isEmpty()) return

        val hasActiveCustomChord = activeCustomMods.any {
            it.type == pending.modifierKeyCode.type && it.value == pending.modifierKeyCode.value
        } && keyCandidates.any { mapping ->
            !configStore.isIgnored(mapping.name) &&
                RightAltRegistry.getCustomModifier(mapping)?.let { cm ->
                    cm.type == pending.modifierKeyCode.type && cm.value == pending.modifierKeyCode.value
                } == true &&
                RightAltRegistry.isCompatibleWithCurrentScreen(mapping)
        }

        val hasActiveNativeModifierBinding = keyCandidates.any { mapping ->
            !configStore.isIgnored(mapping.name) &&
                RightAltRegistry.getCustomModifier(mapping) == null &&
                RightAltRegistry.mappingMatchesPhysicalModifier(mapping, pending.modifierKey) &&
                RightAltRegistry.isCompatibleWithCurrentScreen(mapping)
        }

        if (hasActiveCustomChord || hasActiveNativeModifierBinding) {
            pending.chordTriggeredWhileHeld = true
            clearKeyMappingDownState(pending.modifierKey)
        }
    }

    private fun tryArmPendingSoloModifierRelease(
        inputKey: InputConstants.Key,
        previousScreen: Screen?,
        pressedScanCode: Int,
        pressedModifiers: Int,
        activeCustomMods: Set<KeyCode>,
        existingCandidates: List<KeyMapping>,
        precomputedKeyCode: KeyCode? = null,
        precomputedActiveModifiers: Set<KeyModifierType>? = null,
        precomputedSnapshots: List<org.ian.easykeybind.core.model.KeyBindingSnapshot>? = null
    ): Boolean {
        if (existingCandidates.isEmpty()) return false
        if (isAllowedMovementInputKey(inputKey)) return false
        if (pendingSoloRelease?.modifierKey == inputKey) return false

        val keyCode = precomputedKeyCode ?: bridge.toKeyCode(inputKey)
        val hasCustomChords = configStore.hasCustomChordsForModifier(keyCode)
        val hasNativeModTargets = RightAltRegistry.hasActiveBindingsUsingPhysicalModifier(inputKey, previousScreen)
        if (!hasCustomChords && !hasNativeModTargets) return false

        val chordIds = if (hasCustomChords) configStore.getBindingIdsUsingCustomModifier(keyCode) else emptyList()
        if (!hasNativeModTargets && chordIds.isEmpty()) return false

        val parentScreen = previousScreen?.takeUnless { it is RadialKeybindScreen }
        val isScreenOpen = parentScreen != null
        val snapshots = precomputedSnapshots ?: bridge.snapshotBindingsForKey(inputKey, previousScreen)
        val chordSnapshots = chordIds.mapNotNull { id ->
            KeyBindingIndex.getById(id)?.let { mapping -> bridge.toSnapshot(mapping, previousScreen) }
        }
        val activeModifiers = precomputedActiveModifiers ?: bridge.getActiveModifiersForKey(inputKey)

        val soloTarget = ConflictDetector.findDeferrableSoloModifierTarget(
            pressedKey = keyCode,
            activeModifiers = activeModifiers,
            allBindings = snapshots + chordSnapshots,
            screenAllowsExecution = true,
            isScreenOpen = isScreenOpen,
            activeCustomModifiers = activeCustomMods,
            hasActiveModifierBindings = hasCustomChords || hasNativeModTargets
        ) ?: return false

        val resolvedSolo = KeyBindingIndex.getById(soloTarget.id) ?: bridge.findKeyMapping(soloTarget.id)
        pendingSoloRelease = PendingSoloReleaseState(
            modifierKey = inputKey,
            modifierKeyCode = keyCode,
            soloMappingId = soloTarget.id,
            soloMapping = resolvedSolo,
            siblingIds = snapshots.map { it.id },
            scanCode = pressedScanCode,
            modifiers = pressedModifiers,
            isScreenOpen = isScreenOpen,
            targetScreen = parentScreen,
            chordTriggeredWhileHeld = false
        )
        clearKeyMappingDownState(inputKey)
        if (resolvedSolo != null &&
            resolvedSolo !== EasyKeybind.OPEN_MANAGER_KEY &&
            isPendingSoloHoldMapping(resolvedSolo)
        ) {
            (resolvedSolo as KeyMappingAccessor).`easykeybind$setIsDown`(true)
        }
        return true
    }

    private fun clearNonChordMappings(candidates: List<KeyMapping>, activeCustomMods: Set<KeyCode>) {
        for (mapping in candidates) {
            val cm = RightAltRegistry.getCustomModifier(mapping)
            val isActiveChord = cm != null && activeCustomMods.any { it.type == cm.type && it.value == cm.value }
            if (!isActiveChord) {
                val accessor = mapping as KeyMappingAccessor
                accessor.`easykeybind$setIsDown`(false)
                accessor.`easykeybind$setClickCount`(0)
            }
        }
    }
}
