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
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyModifierType
import org.ian.easykeybind.mixin.KeyMappingAccessor
import org.ian.easykeybind.mixin.MinecraftAccessor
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

    @Volatile
    private var pendingPostCloseMovementResync = false

    private val discoveredExtraMouseButtons = ConcurrentHashMap.newKeySet<Int>()
    private val heldInputKeys = ConcurrentHashMap.newKeySet<InputConstants.Key>()
    val lastSelectedIndexByKey: MutableMap<InputConstants.Key, Int> = ConcurrentHashMap()

    fun init(configDir: Path) {
        if (initialized) return
        configStore = KeybindConfigStore(configDir).apply { load() }
        RightAltRegistry.attachStore(configStore)
        bridge = NeoForgeKeyMappingBridge(configStore)
        val mc = Minecraft.getInstance()
        if (!KeyBindingIndex.isPopulated()) {
            KeyBindingIndex.rebuild(mc.options.keyMappings.toList())
        }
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
            }
            if (scanCode > 0) {
                heldInputKeys.remove(InputConstants.Type.SCANCODE.getOrCreate(scanCode))
            }
        }
    }

    fun isScancodePhysicallyDown(window: Long, scanCode: Int): Boolean {
        if (scanCode <= 0 || window == 0L) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || !mc.isWindowActive) return false
        return InputConstants.Type.SCANCODE.getOrCreate(scanCode) in heldInputKeys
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
        if (clearPhysicalKeys) {
            heldInputKeys.clear()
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

    fun onClientTickPre() {
        val mc = Minecraft.getInstance()
        if (!mc.isWindowActive) {
            heldInputKeys.clear()
        }
        if (!pendingPostCloseMovementResync) return
        if (mc.screen != null) return
        pendingPostCloseMovementResync = false
        resyncMovementKeys()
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

    fun forceClearBindingsForKey(inputKey: InputConstants.Key) {
        SimulatedKeyDispatcher.clearAll()
        if (inputKey == InputConstants.UNKNOWN) return
        val mappings = KeyBindingIndex.getByKey(inputKey)
        if (mappings.isEmpty()) return
        for (mapping in mappings) {
            val accessor = mapping as KeyMappingAccessor
            accessor.`easykeybind$setIsDown`(false)
            accessor.`easykeybind$setClickCount`(0)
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

    private fun openRadialScreen(
        mc: Minecraft,
        radialScreen: RadialKeybindScreen,
        parentScreen: Screen?
    ) {
        if (parentScreen == null) {
            mc.setScreen(radialScreen)
            return
        }
        // Preserve parentScreen intact without triggering Screen.removed() or Menu.removed()
        BufferUploader.reset()
        mc.mouseHandler.releaseMouse()
        KeyMapping.releaseAll()
        (mc as MinecraftAccessor).`easykeybind$setScreenField`(radialScreen)
        radialScreen.added()
        val win = mc.window
        radialScreen.init(mc, win.guiScaledWidth, win.guiScaledHeight)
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
        if (!isOpenManagerKey && keyCandidates.size < 2) return false

        val activeCustomMods = RightAltRegistry.getActiveCustomModifiersForKey(inputKey)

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
                }
                return false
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
