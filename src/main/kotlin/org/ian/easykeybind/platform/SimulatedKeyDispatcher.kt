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
        val modifiers: Int,
        val activeMapping: KeyMapping,
        val conflictingMappings: List<KeyMapping>,
        val isHeldMode: Boolean,
        var remainingTapTicks: Int,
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

    fun triggerImmediateIsolated(
        targetMapping: KeyMapping,
        allConflictingMappings: List<KeyMapping>,
        physicalKey: KeyCode,
        scanCode: Int = 0,
        modifiers: Int = 0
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

        val effectiveScanCode = when (physicalKey.type) {
            KeyInputType.KEYBOARD -> if (scanCode != 0) scanCode else GLFW.glfwGetKeyScancode(physicalKey.value).coerceAtLeast(0)
            KeyInputType.SCANCODE -> if (scanCode != 0) scanCode else physicalKey.value
            KeyInputType.MOUSE -> 0
        }

        val physicalInputKey = KeyConflictResolver.bridge.toInputKey(physicalKey)
        val physicallyHeld = isPhysicallyPressed(physicalKey.type, physicalKey.value)
        val session = DispatchSession(
            inputType = physicalKey.type,
            physicalInputKey = physicalInputKey,
            physicalKeyCode = physicalKey.value,
            scanCode = effectiveScanCode,
            modifiers = modifiers,
            activeMapping = targetMapping,
            conflictingMappings = siblings,
            isHeldMode = physicallyHeld,
            remainingTapTicks = if (physicallyHeld) 0 else TAP_HOLD_TICKS
        )
        currentSession = session

        val targetAccessor = targetMapping as KeyMappingAccessor
        targetAccessor.`easykeybind$setClickCount`(targetAccessor.`easykeybind$getClickCount`() + 1)
        targetAccessor.`easykeybind$setIsDown`(true)
        for (sibling in siblings) {
            resetMappingState(sibling)
        }

        if (!physicalKey.isUnknown && physicalKey.value >= 0) {
            emitInputEvent(session, GLFW.GLFW_PRESS, modifiers)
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
        if (session.inputType == KeyInputType.MOUSE) return false

        val releasedInputKey = KeyConflictResolver.resolveKeyboardInputKey(key, scanCode)
        if (releasedInputKey == InputConstants.UNKNOWN || releasedInputKey != session.physicalInputKey) {
            return false
        }

        releaseSession(session, emitEvent = true, overrideModifiers = modifiers)
        return true
    }

    @JvmStatic
    fun handlePhysicalMouseRelease(window: Long, button: Int, modifiers: Int): Boolean {
        val session = currentSession ?: return false
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        if (session.inputType != KeyInputType.MOUSE || session.physicalKeyCode != button) {
            return false
        }

        releaseSession(session, emitEvent = true, overrideModifiers = modifiers)
        return true
    }

    @JvmStatic
    fun shouldSuppressRepeat(window: Long, key: Int, scanCode: Int): Boolean {
        val session = currentSession ?: return false
        if (!session.isHeldMode || session.releaseEmitted) return false
        if (session.inputType == KeyInputType.MOUSE) return false
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        val repeatedInputKey = KeyConflictResolver.resolveKeyboardInputKey(key, scanCode)
        return repeatedInputKey != InputConstants.UNKNOWN && repeatedInputKey == session.physicalInputKey
    }

    @JvmStatic
    fun isForcedDown(keyMapping: KeyMapping): Boolean {
        val session = currentSession ?: return false
        if (session.releaseEmitted) return false
        if (!session.isHeldMode && session.remainingTapTicks <= 0) return false
        return session.activeMapping === keyMapping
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
        if (session.activeMapping !== keyMapping) return false
        if (keyCode == InputConstants.UNKNOWN) return false
        return keyMapping.key == keyCode && keyMapping.keyConflictContext.isActive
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

        if (!mc.isWindowActive || mc.screen != null) {
            releaseSession(session, emitEvent = true)
            return
        }

        if (session.isHeldMode) {
            if (!isPhysicallyPressed(session.inputType, session.physicalKeyCode)) {
                releaseSession(session, emitEvent = true)
                return
            }
            applySessionDownState(session)
        } else if (session.remainingTapTicks > 0) {
            applySessionDownState(session)
        }
    }

    fun onClientTickPost() {
        val session = currentSession ?: return
        if (session.isHeldMode) return

        session.remainingTapTicks--
        if (session.remainingTapTicks <= 0) {
            releaseSession(session, emitEvent = true)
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
        (session.activeMapping as KeyMappingAccessor).`easykeybind$setIsDown`(true)
        for (sibling in session.conflictingMappings) {
            resetMappingState(sibling)
        }
    }

    private fun emitInputEvent(session: DispatchSession, action: Int, modifiers: Int) {
        KeyConflictResolver.runWithoutInterception {
            ExclusiveDispatchContext.runWithExclusive(session.activeMapping) {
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

    private fun resetMappingState(mapping: KeyMapping) {
        val accessor = mapping as KeyMappingAccessor
        accessor.`easykeybind$setIsDown`(false)
        accessor.`easykeybind$setClickCount`(0)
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
