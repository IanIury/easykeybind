package org.ian.easykeybind.platform

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.neoforged.neoforge.client.ClientHooks
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.mixin.KeyMappingAccessor
import org.ian.easykeybind.mixin.MinecraftAccessor
import org.lwjgl.glfw.GLFW

/**
 * Dispatches ONLY the selected KeyMapping in complete 1:1 isolation:
 * - Immediate execution with mc.screen == null (no deferred tick delay).
 * - Isolated KeyMapping state (isDown + clickCount) without static KeyMapping.click/set.
 * - Faithful native NeoForge input event dispatch (ClientHooks.onKeyInput / onMouseButtonPre+Post).
 * - Automatic HOLD vs 2-tick TAP synchronization via physical GLFW state, emitting a single GLFW_RELEASE.
 */
object SimulatedKeyDispatcher {

    private const val TAP_HOLD_TICKS = 2

    private data class DispatchSession(
        val inputType: KeyInputType,
        val physicalInputKey: InputConstants.Key,
        val physicalKeyCode: Int,
        val scanCode: Int,
        val holdInputType: KeyInputType,
        val holdInputKey: InputConstants.Key,
        val holdKeyCode: Int,
        val modifiers: Int,
        val activeMapping: KeyMapping,
        val conflictingMappings: List<KeyMapping>,
        var isHeldMode: Boolean,
        var remainingTapTicks: Int,
        var seenTickPreCount: Int = 0,
        var seenTickPostCount: Int = 0,
        var pendingReleaseModifiers: Int? = null,
        var releaseEmitted: Boolean = false
    )

    private data class PendingGuiKeyDispatch(
        val targetScreen: Screen,
        val targetMapping: KeyMapping,
        val conflictingMappings: List<KeyMapping>,
        val keyCode: Int,
        val scanCode: Int,
        val modifiers: Int,
        @Volatile var hasRenderedFrame: Boolean = false,
        var ticksWaiting: Int = 0
    )

    @Volatile
    private var currentSession: DispatchSession? = null

    @Volatile
    private var pendingGuiDispatch: PendingGuiKeyDispatch? = null

    @Volatile
    private var internalSetDownBypassMapping: KeyMapping? = null

    fun triggerImmediateIsolated(
        targetMapping: KeyMapping,
        allConflictingMappings: List<KeyMapping>,
        physicalKey: KeyCode,
        scanCode: Int = 0,
        modifiers: Int = 0,
        forceSinglePulse: Boolean = false,
        holdPhysicalKey: KeyCode = physicalKey
    ) {
        currentSession?.let { previous ->
            releaseSession(previous, emitEvent = true)
        }

        val mc = Minecraft.getInstance()
        val siblings = allConflictingMappings.filter { it !== targetMapping }

        resetMappingState(targetMapping)
        for (sibling in siblings) {
            resetMappingState(sibling)
        }

        // Never inject world input while a Screen is open
        if (mc.screen != null) {
            return
        }

        // Clear screen-open missTime (10000) so Attack/Use execute immediately
        (mc as MinecraftAccessor).`easykeybind$setMissTime`(0)

        val resolvedTargetKey = KeyConflictResolver.bridge.toKeyCode(targetMapping.key)
        val dispatchKey = if (!resolvedTargetKey.isUnknown) resolvedTargetKey else physicalKey
        val effectiveScanCode = when (dispatchKey.type) {
            KeyInputType.KEYBOARD -> if (scanCode != 0 && dispatchKey == physicalKey) {
                scanCode
            } else {
                GLFW.glfwGetKeyScancode(dispatchKey.value).coerceAtLeast(0)
            }
            KeyInputType.SCANCODE -> if (scanCode != 0 && dispatchKey == physicalKey) {
                scanCode
            } else {
                dispatchKey.value
            }
            KeyInputType.MOUSE -> 0
        }
        val effectiveModifiers = resolveDispatchModifiers(targetMapping, modifiers)

        val physicalInputKey = KeyConflictResolver.bridge.toInputKey(dispatchKey)
        val effectiveHoldKey = if (holdPhysicalKey.isUnknown) dispatchKey else holdPhysicalKey
        val holdInputKey = KeyConflictResolver.bridge.toInputKey(effectiveHoldKey)
        val physicallyHeld = !forceSinglePulse && isPhysicallyPressed(effectiveHoldKey.type, effectiveHoldKey.value)
        val session = DispatchSession(
            inputType = dispatchKey.type,
            physicalInputKey = physicalInputKey,
            physicalKeyCode = dispatchKey.value,
            scanCode = effectiveScanCode,
            holdInputType = effectiveHoldKey.type,
            holdInputKey = holdInputKey,
            holdKeyCode = effectiveHoldKey.value,
            modifiers = effectiveModifiers,
            activeMapping = targetMapping,
            conflictingMappings = siblings,
            isHeldMode = physicallyHeld,
            remainingTapTicks = TAP_HOLD_TICKS
        )
        currentSession = session

        ExclusiveDispatchContext.runWithExclusive(targetMapping) {
            setMappingDownInternal(targetMapping, true)
            val targetAccessor = targetMapping as KeyMappingAccessor
            targetAccessor.`easykeybind$setClickCount`(targetAccessor.`easykeybind$getClickCount`() + 1)
            for (sibling in siblings) {
                resetMappingState(sibling)
            }
        }

        if (!dispatchKey.isUnknown && dispatchKey.value >= 0) {
            emitInputEvent(session, GLFW.GLFW_PRESS, effectiveModifiers)
        }
    }

    fun triggerInScreen(
        targetMapping: KeyMapping,
        allConflictingMappings: List<KeyMapping>,
        parentScreen: Screen,
        physicalKey: KeyCode,
        scanCode: Int,
        modifiers: Int
    ) {
        clearAll()

        resetMappingState(targetMapping)
        for (mapping in allConflictingMappings) {
            resetMappingState(mapping)
        }

        val mc = Minecraft.getInstance()
        if (targetMapping === org.ian.easykeybind.EasyKeybind.OPEN_MANAGER_KEY) {
            mc.setScreen(org.ian.easykeybind.client.ui.VisualKeybindManagerScreen(KeyConflictResolver.bridge))
            return
        }

        val currentScreen = mc.screen
        if (currentScreen !== parentScreen) {
            currentScreen?.removed()
            (mc as MinecraftAccessor).`easykeybind$setScreenField`(parentScreen)
        }

        val win = mc.window
        val scaledX = mc.mouseHandler.xpos() * win.guiScaledWidth.toDouble() / win.screenWidth.coerceAtLeast(1).toDouble()
        val scaledY = mc.mouseHandler.ypos() * win.guiScaledHeight.toDouble() / win.screenHeight.coerceAtLeast(1).toDouble()
        parentScreen.mouseMoved(scaledX, scaledY)

        // Case 1: Container close action -> close container screen immediately
        if (targetMapping === mc.options.keyInventory && parentScreen is AbstractContainerScreen<*>) {
            parentScreen.onClose()
            return
        }

        // Case 2: Other GUI mod actions -> schedule keyPressed after next rendered frame on parentScreen
        val keyCode = when {
            physicalKey.type == KeyInputType.KEYBOARD && !physicalKey.isUnknown -> physicalKey.value
            targetMapping.key.type == InputConstants.Type.KEYSYM && targetMapping.key != InputConstants.UNKNOWN -> targetMapping.key.value
            else -> GLFW.GLFW_KEY_UNKNOWN
        }
        val effectiveScanCode = when {
            scanCode != 0 -> scanCode
            physicalKey.type == KeyInputType.SCANCODE && !physicalKey.isUnknown -> physicalKey.value
            keyCode != GLFW.GLFW_KEY_UNKNOWN -> GLFW.glfwGetKeyScancode(keyCode).coerceAtLeast(0)
            else -> 0
        }
        if (keyCode == GLFW.GLFW_KEY_UNKNOWN && effectiveScanCode <= 0) {
            return
        }

        pendingGuiDispatch = PendingGuiKeyDispatch(
            targetScreen = parentScreen,
            targetMapping = targetMapping,
            conflictingMappings = allConflictingMappings,
            keyCode = keyCode,
            scanCode = effectiveScanCode,
            modifiers = modifiers
        )
    }

    fun onScreenRenderPost(screen: Screen) {
        val pending = pendingGuiDispatch ?: return
        val mc = Minecraft.getInstance()
        if (mc.screen === pending.targetScreen && screen === pending.targetScreen) {
            pending.hasRenderedFrame = true
        }
    }

    fun onRenderFramePost() {
        val pending = pendingGuiDispatch ?: return
        if (!pending.hasRenderedFrame) return
        executePendingGuiDispatch(pending)
    }

    private fun executePendingGuiDispatch(pending: PendingGuiKeyDispatch) {
        if (pendingGuiDispatch !== pending) return
        pendingGuiDispatch = null

        val mc = Minecraft.getInstance()
        val targetScreen = pending.targetScreen
        if (mc.screen !== targetScreen) return

        resetMappingState(pending.targetMapping)
        for (mapping in pending.conflictingMappings) {
            resetMappingState(mapping)
        }

        KeyConflictResolver.runWithoutInterception {
            ExclusiveDispatchContext.runWithExclusive(pending.targetMapping) {
                var handled = false
                Screen.wrapScreenError({
                    targetScreen.afterKeyboardAction()
                    handled = ClientHooks.onScreenKeyPressedPre(
                        targetScreen,
                        pending.keyCode,
                        pending.scanCode,
                        pending.modifiers
                    )
                    if (!handled) {
                        handled = targetScreen.keyPressed(pending.keyCode, pending.scanCode, pending.modifiers)
                    }
                    if (!handled) {
                        handled = ClientHooks.onScreenKeyPressedPost(
                            targetScreen,
                            pending.keyCode,
                            pending.scanCode,
                            pending.modifiers
                        )
                    }
                }, "keyPressed event handler", targetScreen.javaClass.canonicalName)
                if (!handled && mc.screen === targetScreen) {
                    ClientHooks.onKeyInput(pending.keyCode, pending.scanCode, GLFW.GLFW_PRESS, pending.modifiers)
                }
            }
        }
    }

    @JvmStatic
    fun handlePhysicalKeyRelease(window: Long, key: Int, scanCode: Int, modifiers: Int): Boolean {
        val session = currentSession ?: return false
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        if (session.holdInputType == KeyInputType.MOUSE) return false

        val releasedInputKey = KeyConflictResolver.resolveKeyboardInputKey(key, scanCode)
        if (releasedInputKey == InputConstants.UNKNOWN || releasedInputKey != session.holdInputKey) {
            return false
        }

        if (!session.isHeldMode) {
            KeyConflictResolver.clearNonTargetMappingsForKey(releasedInputKey, session.activeMapping)
            return true
        }

        if (session.remainingTapTicks > 0) {
            session.isHeldMode = false
            session.pendingReleaseModifiers = modifiers
            KeyConflictResolver.clearNonTargetMappingsForKey(releasedInputKey, session.activeMapping)
            return true
        }

        releaseSession(session, emitEvent = true, overrideModifiers = modifiers)
        return true
    }

    @JvmStatic
    fun handlePhysicalMouseRelease(window: Long, button: Int, modifiers: Int): Boolean {
        val session = currentSession ?: return false
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        if (session.holdInputType != KeyInputType.MOUSE || session.holdKeyCode != button) {
            return false
        }

        if (!session.isHeldMode) {
            KeyConflictResolver.clearNonTargetMappingsForKey(session.holdInputKey, session.activeMapping)
            return true
        }

        if (session.remainingTapTicks > 0) {
            session.isHeldMode = false
            session.pendingReleaseModifiers = modifiers
            KeyConflictResolver.clearNonTargetMappingsForKey(session.holdInputKey, session.activeMapping)
            return true
        }

        releaseSession(session, emitEvent = true, overrideModifiers = modifiers)
        return true
    }

    @JvmStatic
    fun shouldSuppressRepeat(window: Long, key: Int, scanCode: Int): Boolean {
        val session = currentSession ?: return false
        if (!session.isHeldMode || session.releaseEmitted) return false
        if (session.holdInputType == KeyInputType.MOUSE) return false
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        val repeatedInputKey = KeyConflictResolver.resolveKeyboardInputKey(key, scanCode)
        return repeatedInputKey != InputConstants.UNKNOWN && repeatedInputKey == session.holdInputKey
    }

    @JvmStatic
    fun isForcedDown(keyMapping: KeyMapping): Boolean {
        val session = currentSession ?: return false
        if (session.releaseEmitted) return false
        if (!session.isHeldMode && session.remainingTapTicks <= 0) return false
        return session.activeMapping === keyMapping
    }

    @JvmStatic
    fun isManagedSessionInputKey(inputKey: InputConstants.Key): Boolean {
        if (inputKey == InputConstants.UNKNOWN) return false
        val session = currentSession ?: return false
        if (session.releaseEmitted) return false
        if (!session.isHeldMode && session.remainingTapTicks <= 0) return false
        return session.holdInputKey == inputKey || session.physicalInputKey == inputKey
    }

    @JvmStatic
    fun isSuppressedConflicting(keyMapping: KeyMapping): Boolean {
        val session = currentSession ?: return false
        if (!session.isHeldMode && session.remainingTapTicks <= 0 && !session.releaseEmitted) return false
        return session.conflictingMappings.any { it === keyMapping }
    }

    @JvmStatic
    fun isForcedTargetKeyMatch(keyMapping: KeyMapping, keyCode: InputConstants.Key): Boolean {
        val session = currentSession ?: return false
        if (session.releaseEmitted) return false
        if (!session.isHeldMode && session.remainingTapTicks <= 0) return false
        if (session.activeMapping !== keyMapping) return false
        if (keyCode == InputConstants.UNKNOWN) return false
        return keyMapping.key == keyCode && (session.isHeldMode || keyMapping.keyConflictContext.isActive)
    }

    @JvmStatic
    fun isInternalSetDownBypassActive(keyMapping: KeyMapping): Boolean {
        return internalSetDownBypassMapping === keyMapping
    }

    @JvmStatic
    fun reapplyOnSetAll() {
        val session = currentSession ?: return
        if (session.releaseEmitted) return
        if (!session.isHeldMode && session.remainingTapTicks <= 0) return
        applySessionDownState(session)
    }

    fun onClientTickPre() {
        pendingGuiDispatch?.let { pending ->
            val mc = Minecraft.getInstance()
            if (mc.screen !== pending.targetScreen) {
                pendingGuiDispatch = null
            } else if (pending.hasRenderedFrame) {
                executePendingGuiDispatch(pending)
            } else {
                pending.ticksWaiting++
                if (pending.ticksWaiting > 10) {
                    pendingGuiDispatch = null
                }
            }
        }

        val session = currentSession ?: return
        val mc = Minecraft.getInstance()

        val currentScreen = mc.screen
        val isOwnModScreen = currentScreen is org.ian.easykeybind.client.ui.RadialKeybindScreen ||
            currentScreen is org.ian.easykeybind.client.ui.VisualKeybindManagerScreen
        if (!mc.isWindowActive || isOwnModScreen) {
            releaseSession(session, emitEvent = true)
            return
        }
        if (!session.isHeldMode && currentScreen != null) {
            releaseSession(session, emitEvent = true)
            return
        }

        session.seenTickPreCount++
        if (session.isHeldMode) {
            if (!isPhysicallyPressed(session.holdInputType, session.holdKeyCode)) {
                if (session.remainingTapTicks <= 0) {
                    releaseSession(session, emitEvent = true)
                    return
                }
                session.isHeldMode = false
            }
            applySessionDownState(session)
        } else if (session.remainingTapTicks > 0) {
            applySessionDownState(session)
        }
    }

    fun onClientTickPost() {
        val session = currentSession ?: return
        if (session.seenTickPreCount <= session.seenTickPostCount) return
        session.seenTickPostCount++
        if (session.remainingTapTicks > 0) {
            session.remainingTapTicks--
        }
        if (session.isHeldMode) return

        if (session.remainingTapTicks <= 0) {
            releaseSession(
                session,
                emitEvent = true,
                overrideModifiers = session.pendingReleaseModifiers ?: session.modifiers
            )
        }
    }

    fun clearAll() {
        pendingGuiDispatch = null
        val session = currentSession ?: return
        releaseSession(session, emitEvent = false)
    }

    private fun releaseSession(
        session: DispatchSession,
        emitEvent: Boolean,
        overrideModifiers: Int = session.modifiers
    ) {
        if (session.releaseEmitted) {
            if (currentSession === session) {
                currentSession = null
            }
            return
        }
        session.releaseEmitted = true

        resetMappingState(session.activeMapping)
        for (sibling in session.conflictingMappings) {
            resetMappingState(sibling)
        }

        try {
            if (emitEvent && session.physicalKeyCode >= 0) {
                emitInputEvent(session, GLFW.GLFW_RELEASE, overrideModifiers)
            }
        } finally {
            if (currentSession === session) {
                currentSession = null
            }
        }
    }

    private fun applySessionDownState(session: DispatchSession) {
        ExclusiveDispatchContext.runWithExclusive(session.activeMapping) {
            setMappingDownInternal(session.activeMapping, true)
            (session.activeMapping as KeyMappingAccessor).`easykeybind$setIsDown`(true)
        }
        for (sibling in session.conflictingMappings) {
            resetMappingState(sibling)
        }
    }

    private fun emitInputEvent(session: DispatchSession, action: Int, modifiers: Int) {
        KeyConflictResolver.runWithoutInterception {
            ExclusiveDispatchContext.runWithExclusive(session.activeMapping) {
                val activeScreen = Minecraft.getInstance().screen
                if (action == GLFW.GLFW_RELEASE &&
                    activeScreen != null &&
                    activeScreen !is org.ian.easykeybind.client.ui.RadialKeybindScreen &&
                    activeScreen !is org.ian.easykeybind.client.ui.VisualKeybindManagerScreen &&
                    session.inputType != KeyInputType.MOUSE
                ) {
                    val keyCode = if (session.inputType == KeyInputType.KEYBOARD) {
                        session.physicalKeyCode
                    } else {
                        GLFW.GLFW_KEY_UNKNOWN
                    }
                    Screen.wrapScreenError({
                        var handled = ClientHooks.onScreenKeyReleasedPre(
                            activeScreen,
                            keyCode,
                            session.scanCode,
                            modifiers
                        )
                        if (!handled) {
                            handled = activeScreen.keyReleased(keyCode, session.scanCode, modifiers)
                        }
                        if (!handled) {
                            ClientHooks.onScreenKeyReleasedPost(
                                activeScreen,
                                keyCode,
                                session.scanCode,
                                modifiers
                            )
                        }
                    }, "keyReleased event handler", activeScreen.javaClass.canonicalName)
                }
                when (session.inputType) {
                    KeyInputType.KEYBOARD -> {
                        ClientHooks.onKeyInput(session.physicalKeyCode, session.scanCode, action, modifiers)
                    }
                    KeyInputType.SCANCODE -> {
                        ClientHooks.onKeyInput(GLFW.GLFW_KEY_UNKNOWN, session.scanCode, action, modifiers)
                    }
                    KeyInputType.MOUSE -> {
                        if (!ClientHooks.onMouseButtonPre(session.physicalKeyCode, action, modifiers)) {
                            ClientHooks.onMouseButtonPost(session.physicalKeyCode, action, modifiers)
                        }
                    }
                }
            }
        }
    }

    fun resetMappingDownState(mapping: KeyMapping) {
        resetMappingState(mapping)
    }

    private fun resetMappingState(mapping: KeyMapping) {
        setMappingDownInternal(mapping, false)
        val accessor = mapping as KeyMappingAccessor
        accessor.`easykeybind$setIsDown`(false)
        accessor.`easykeybind$setClickCount`(0)
    }

    private fun resolveDispatchModifiers(targetMapping: KeyMapping, fallbackModifiers: Int): Int {
        return when (targetMapping.keyModifier) {
            net.neoforged.neoforge.client.settings.KeyModifier.SHIFT -> GLFW.GLFW_MOD_SHIFT
            net.neoforged.neoforge.client.settings.KeyModifier.CONTROL -> GLFW.GLFW_MOD_CONTROL
            net.neoforged.neoforge.client.settings.KeyModifier.ALT -> GLFW.GLFW_MOD_ALT
            else -> {
                if (RightAltRegistry.getRequiredRightSideModifier(targetMapping) != null) {
                    fallbackModifiers
                } else {
                    0
                }
            }
        }
    }

    private fun setMappingDownInternal(mapping: KeyMapping, down: Boolean) {
        val previous = internalSetDownBypassMapping
        internalSetDownBypassMapping = mapping
        try {
            mapping.setDown(down)
        } finally {
            internalSetDownBypassMapping = previous
        }
    }

    private fun isPhysicallyPressed(type: KeyInputType, code: Int): Boolean {
        val window = Minecraft.getInstance().window?.window ?: 0L
        if (window == 0L || code < 0) return false
        return when (type) {
            KeyInputType.KEYBOARD -> InputConstants.isKeyDown(window, code)
            KeyInputType.MOUSE -> GLFW.glfwGetMouseButton(window, code) == GLFW.GLFW_PRESS
            KeyInputType.SCANCODE -> KeyConflictResolver.isScancodePhysicallyDown(window, code)
        }
    }
}
