package org.ian.easykeybind.platform

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.neoforged.neoforge.client.ClientHooks
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.mixin.KeyMappingAccessor
import org.ian.easykeybind.mixin.MinecraftAccessor
import org.ian.easykeybind.mixin.MouseHandlerAccessor
import org.lwjgl.glfw.GLFW
import java.util.concurrent.CopyOnWriteArrayList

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
        val activeMappings: List<KeyMapping>,
        val conflictingMappings: List<KeyMapping>,
        var isHeldMode: Boolean,
        var remainingTapTicks: Int,
        var seenTickPreCount: Int = 0,
        var seenTickPostCount: Int = 0,
        var pendingReleaseModifiers: Int? = null,
        var releaseEmitted: Boolean = false
    )

    private data class IgnoredDispatchSession(
        val inputType: KeyInputType,
        val physicalInputKey: InputConstants.Key,
        val physicalKeyCode: Int,
        val scanCode: Int,
        val holdInputType: KeyInputType,
        val holdInputKey: InputConstants.Key,
        val holdKeyCode: Int,
        val modifiers: Int,
        val activeMapping: KeyMapping,
        val isScreenSession: Boolean = false,
        var isHeldMode: Boolean,
        var remainingTapTicks: Int,
        var seenTickPreCount: Int = 0,
        var seenTickPostCount: Int = 0,
        var pendingReleaseModifiers: Int? = null,
        var releaseEmitted: Boolean = false
    )

    private data class GuiDispatchStep(
        val targetMapping: KeyMapping? = null,
        val externalBindId: String? = null,
        val targetInputKey: InputConstants.Key,
        val keyCode: Int,
        val scanCode: Int,
        val modifiers: Int
    )

    private data class PendingGuiKeyDispatch(
        val targetScreen: Screen,
        val steps: List<GuiDispatchStep>,
        val conflictingMappings: List<KeyMapping> = emptyList(),
        val physicalKey: KeyCode = KeyCode.UNKNOWN,
        @Volatile var hasRenderedFrame: Boolean = false,
        var ticksWaiting: Int = 0
    )

    @Volatile
    private var currentSession: DispatchSession? = null

    private val activeIgnoredSessions = CopyOnWriteArrayList<IgnoredDispatchSession>()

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
        triggerGroupImmediateIsolated(
            orderedTargets = listOf(targetMapping),
            allConflictingMappings = allConflictingMappings,
            physicalKey = physicalKey,
            scanCode = scanCode,
            modifiers = modifiers,
            forceSinglePulse = forceSinglePulse,
            holdPhysicalKey = holdPhysicalKey
        )
    }

    fun triggerGroupImmediateIsolated(
        orderedTargets: List<KeyMapping>,
        allConflictingMappings: List<KeyMapping>,
        physicalKey: KeyCode,
        scanCode: Int = 0,
        modifiers: Int = 0,
        forceSinglePulse: Boolean = false,
        holdPhysicalKey: KeyCode = physicalKey
    ) {
        val targets = ArrayList<KeyMapping>(orderedTargets.size)
        for (candidate in orderedTargets) {
            if (targets.none { it === candidate }) {
                targets.add(candidate)
            }
        }
        if (targets.isEmpty()) return

        currentSession?.let { previous ->
            releaseSession(previous, emitEvent = true)
        }

        val mc = Minecraft.getInstance()
        val siblings = allConflictingMappings.filter { candidate ->
            targets.none { it === candidate } && !isActiveIgnoredMapping(candidate)
        }

        for (target in targets) {
            resetMappingState(target)
        }
        for (sibling in siblings) {
            resetMappingState(sibling)
        }

        // Never inject world input while a Screen is open
        if (mc.screen != null) {
            return
        }

        // Clear screen-open missTime (10000) so Attack/Use execute immediately
        (mc as MinecraftAccessor).`easykeybind$setMissTime`(0)

        val primaryTarget = targets.first()
        val resolvedTargetKey = KeyConflictResolver.bridge.toKeyCode(primaryTarget.key)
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
        val effectiveModifiers = resolveDispatchModifiers(primaryTarget, modifiers)

        val physicalInputKey = KeyConflictResolver.bridge.toInputKey(dispatchKey)
        val effectiveHoldKey = if (holdPhysicalKey.isUnknown) dispatchKey else holdPhysicalKey
        val holdInputKey = KeyConflictResolver.bridge.toInputKey(effectiveHoldKey)
        val physicallyHeld = !forceSinglePulse &&
            isHoldPhysicallyPressed(holdInputKey, effectiveHoldKey.type, effectiveHoldKey.value)
        val session = DispatchSession(
            inputType = dispatchKey.type,
            physicalInputKey = physicalInputKey,
            physicalKeyCode = dispatchKey.value,
            scanCode = effectiveScanCode,
            holdInputType = effectiveHoldKey.type,
            holdInputKey = holdInputKey,
            holdKeyCode = effectiveHoldKey.value,
            modifiers = effectiveModifiers,
            activeMappings = targets,
            conflictingMappings = siblings,
            isHeldMode = physicallyHeld,
            remainingTapTicks = TAP_HOLD_TICKS
        )
        currentSession = session

        for (target in targets) {
            ExclusiveDispatchContext.runWithExclusive(target) {
                setMappingDownInternal(target, true)
                val targetAccessor = target as KeyMappingAccessor
                targetAccessor.`easykeybind$setClickCount`(targetAccessor.`easykeybind$getClickCount`() + 1)
            }
        }
        for (sibling in siblings) {
            if (!isActiveIgnoredMapping(sibling)) {
                resetMappingState(sibling)
            }
        }

        if (!dispatchKey.isUnknown && dispatchKey.value >= 0) {
            if (dispatchKey.type == KeyInputType.MOUSE && physicallyHeld) {
                syncMouseHandlerPressedState(dispatchKey.value, pressed = true, allowWhenMaskedRadial = false)
            }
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
            if (!isActiveIgnoredMapping(mapping)) {
                resetMappingState(mapping)
            }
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

        val step = buildMappingGuiStep(targetMapping, physicalKey, scanCode, modifiers) ?: return
        pendingGuiDispatch = PendingGuiKeyDispatch(
            targetScreen = parentScreen,
            steps = listOf(step),
            conflictingMappings = allConflictingMappings,
            physicalKey = physicalKey
        )
    }

    fun triggerExternalInScreen(
        externalBind: ExternalBindEntry,
        allConflictingMappings: List<KeyMapping>,
        parentScreen: Screen,
        physicalKey: KeyCode,
        scanCode: Int,
        modifiers: Int
    ) {
        clearAll()
        for (mapping in allConflictingMappings) {
            if (!isActiveIgnoredMapping(mapping)) {
                resetMappingState(mapping)
            }
        }

        val mc = Minecraft.getInstance()
        val currentScreen = mc.screen
        if (currentScreen !== parentScreen) {
            currentScreen?.removed()
            (mc as MinecraftAccessor).`easykeybind$setScreenField`(parentScreen)
        }

        val win = mc.window
        val scaledX = mc.mouseHandler.xpos() * win.guiScaledWidth.toDouble() / win.screenWidth.coerceAtLeast(1).toDouble()
        val scaledY = mc.mouseHandler.ypos() * win.guiScaledHeight.toDouble() / win.screenHeight.coerceAtLeast(1).toDouble()
        parentScreen.mouseMoved(scaledX, scaledY)

        val step = buildExternalGuiStep(externalBind, physicalKey, scanCode, modifiers) ?: return
        pendingGuiDispatch = PendingGuiKeyDispatch(
            targetScreen = parentScreen,
            steps = listOf(step),
            conflictingMappings = allConflictingMappings,
            physicalKey = physicalKey
        )
    }

    fun triggerGroupInScreen(
        orderedIds: List<String>,
        allConflictingMappings: List<KeyMapping>,
        parentScreen: Screen,
        physicalKey: KeyCode,
        scanCode: Int,
        modifiers: Int
    ) {
        if (orderedIds.isEmpty()) return
        clearAll()
        for (mapping in allConflictingMappings) {
            if (!isActiveIgnoredMapping(mapping)) {
                resetMappingState(mapping)
            }
        }

        val mc = Minecraft.getInstance()
        val steps = ArrayList<GuiDispatchStep>(orderedIds.size)
        for (id in orderedIds) {
            val ext = ExternalBindRegistry.getById(id)
            if (ext != null) {
                buildExternalGuiStep(ext, physicalKey, scanCode, modifiers)?.let(steps::add)
                continue
            }
            val mapping = KeyConflictResolver.bridge.findKeyMapping(id) ?: continue
            if (mapping === org.ian.easykeybind.EasyKeybind.OPEN_MANAGER_KEY) {
                mc.setScreen(org.ian.easykeybind.client.ui.VisualKeybindManagerScreen(KeyConflictResolver.bridge))
                return
            }
            resetMappingState(mapping)
            buildMappingGuiStep(mapping, physicalKey, scanCode, modifiers)?.let(steps::add)
        }
        if (steps.isEmpty()) return

        val currentScreen = mc.screen
        if (currentScreen !== parentScreen) {
            currentScreen?.removed()
            (mc as MinecraftAccessor).`easykeybind$setScreenField`(parentScreen)
        }

        val win = mc.window
        val scaledX = mc.mouseHandler.xpos() * win.guiScaledWidth.toDouble() / win.screenWidth.coerceAtLeast(1).toDouble()
        val scaledY = mc.mouseHandler.ypos() * win.guiScaledHeight.toDouble() / win.screenHeight.coerceAtLeast(1).toDouble()
        parentScreen.mouseMoved(scaledX, scaledY)

        if (steps.size == 1 &&
            steps[0].targetMapping === mc.options.keyInventory &&
            parentScreen is AbstractContainerScreen<*>
        ) {
            parentScreen.onClose()
            return
        }

        pendingGuiDispatch = PendingGuiKeyDispatch(
            targetScreen = parentScreen,
            steps = steps,
            conflictingMappings = allConflictingMappings,
            physicalKey = physicalKey
        )
    }

    private fun buildMappingGuiStep(
        targetMapping: KeyMapping,
        physicalKey: KeyCode,
        scanCode: Int,
        modifiers: Int
    ): GuiDispatchStep? {
        val physicalInputKey = KeyConflictResolver.bridge.toInputKey(physicalKey)
        val targetInputKey = if (targetMapping.key != InputConstants.UNKNOWN) {
            targetMapping.key
        } else {
            physicalInputKey
        }
        val effectiveModifiers = resolveDispatchModifiers(targetMapping, modifiers)
        val isMouseInput = targetInputKey.type == InputConstants.Type.MOUSE

        val keyCode = when {
            isMouseInput -> GLFW.GLFW_KEY_UNKNOWN
            targetInputKey.type == InputConstants.Type.KEYSYM && targetInputKey != InputConstants.UNKNOWN -> targetInputKey.value
            physicalKey.type == KeyInputType.KEYBOARD && !physicalKey.isUnknown -> physicalKey.value
            else -> GLFW.GLFW_KEY_UNKNOWN
        }
        val effectiveScanCode = when {
            isMouseInput -> 0
            targetInputKey.type == InputConstants.Type.SCANCODE -> targetInputKey.value
            scanCode != 0 && targetInputKey == physicalInputKey -> scanCode
            physicalKey.type == KeyInputType.SCANCODE && !physicalKey.isUnknown -> physicalKey.value
            keyCode != GLFW.GLFW_KEY_UNKNOWN -> GLFW.glfwGetKeyScancode(keyCode).coerceAtLeast(0)
            else -> 0
        }
        if (!isMouseInput && keyCode == GLFW.GLFW_KEY_UNKNOWN && effectiveScanCode <= 0) {
            return null
        }
        return GuiDispatchStep(
            targetMapping = targetMapping,
            externalBindId = null,
            targetInputKey = targetInputKey,
            keyCode = keyCode,
            scanCode = effectiveScanCode,
            modifiers = effectiveModifiers
        )
    }

    private fun buildExternalGuiStep(
        externalBind: ExternalBindEntry,
        physicalKey: KeyCode,
        scanCode: Int,
        modifiers: Int
    ): GuiDispatchStep? {
        val physicalInputKey = KeyConflictResolver.bridge.toInputKey(physicalKey)
        val targetInputKey = if (!externalBind.isUnbound) externalBind.key else physicalInputKey
        val effectiveModifiers = resolveExternalDispatchModifiers(externalBind, modifiers)
        val isMouseInput = targetInputKey.type == InputConstants.Type.MOUSE

        val keyCode = when {
            isMouseInput -> GLFW.GLFW_KEY_UNKNOWN
            targetInputKey.type == InputConstants.Type.KEYSYM && targetInputKey != InputConstants.UNKNOWN -> targetInputKey.value
            physicalKey.type == KeyInputType.KEYBOARD && !physicalKey.isUnknown -> physicalKey.value
            else -> GLFW.GLFW_KEY_UNKNOWN
        }
        val effectiveScanCode = when {
            isMouseInput -> 0
            targetInputKey.type == InputConstants.Type.SCANCODE -> targetInputKey.value
            scanCode != 0 && targetInputKey == physicalInputKey -> scanCode
            physicalKey.type == KeyInputType.SCANCODE && !physicalKey.isUnknown -> physicalKey.value
            keyCode != GLFW.GLFW_KEY_UNKNOWN -> GLFW.glfwGetKeyScancode(keyCode).coerceAtLeast(0)
            else -> 0
        }
        if (!isMouseInput && keyCode == GLFW.GLFW_KEY_UNKNOWN && effectiveScanCode <= 0) {
            return null
        }
        return GuiDispatchStep(
            targetMapping = null,
            externalBindId = externalBind.id,
            targetInputKey = targetInputKey,
            keyCode = keyCode,
            scanCode = effectiveScanCode,
            modifiers = effectiveModifiers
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

        for (step in pending.steps) {
            step.targetMapping?.let(::resetMappingState)
        }
        for (mapping in pending.conflictingMappings) {
            if (!isActiveIgnoredMapping(mapping)) {
                resetMappingState(mapping)
            }
        }

        val win = mc.window
        val scaledX = mc.mouseHandler.xpos() * win.guiScaledWidth.toDouble() / win.screenWidth.coerceAtLeast(1).toDouble()
        val scaledY = mc.mouseHandler.ypos() * win.guiScaledHeight.toDouble() / win.screenHeight.coerceAtLeast(1).toDouble()

        for (step in pending.steps) {
            if (mc.screen !== targetScreen) break

            val externalId = step.externalBindId
            if (externalId != null) {
                KeyConflictResolver.runWithoutInterception {
                    ExternalBindRegistry.dispatchInScreen(
                        id = externalId,
                        targetScreen = targetScreen,
                        scaledMouseX = scaledX,
                        scaledMouseY = scaledY,
                        physicalKey = pending.physicalKey,
                        scanCode = step.scanCode,
                        modifiers = step.modifiers
                    )
                }
                continue
            }

            val targetMapping = step.targetMapping ?: continue
            if (targetMapping === mc.options.keyInventory && targetScreen is AbstractContainerScreen<*>) {
                targetScreen.onClose()
                break
            }

            KeyConflictResolver.runWithoutInterception {
                ExclusiveDispatchContext.runWithExclusive(targetMapping) {
                    if (step.targetInputKey != InputConstants.UNKNOWN) {
                        KeyMapping.set(step.targetInputKey, true)
                        KeyMapping.click(step.targetInputKey)
                    }
                    setMappingDownInternal(targetMapping, true)
                    if (step.targetInputKey.type == InputConstants.Type.MOUSE) {
                        val button = step.targetInputKey.value
                        var handled = false
                        Screen.wrapScreenError({
                            targetScreen.afterMouseAction()
                            handled = ClientHooks.onScreenMouseClickedPre(targetScreen, scaledX, scaledY, button)
                            if (!handled) {
                                handled = targetScreen.mouseClicked(scaledX, scaledY, button)
                            }
                            if (!handled) {
                                handled = ClientHooks.onScreenMouseClickedPost(targetScreen, scaledX, scaledY, button, false)
                            }
                        }, "mouseClicked event handler", targetScreen.javaClass.canonicalName)
                        if (!handled && mc.screen === targetScreen) {
                            if (!ClientHooks.onMouseButtonPre(button, GLFW.GLFW_PRESS, step.modifiers)) {
                                ClientHooks.onMouseButtonPost(button, GLFW.GLFW_PRESS, step.modifiers)
                            }
                        }
                        if (mc.screen === targetScreen) {
                            Screen.wrapScreenError({
                                var relHandled = ClientHooks.onScreenMouseReleasedPre(targetScreen, scaledX, scaledY, button)
                                if (!relHandled) {
                                    relHandled = targetScreen.mouseReleased(scaledX, scaledY, button)
                                }
                                if (!relHandled) {
                                    ClientHooks.onScreenMouseReleasedPost(targetScreen, scaledX, scaledY, button, false)
                                }
                            }, "mouseReleased event handler", targetScreen.javaClass.canonicalName)
                        }
                        if (!ClientHooks.onMouseButtonPre(button, GLFW.GLFW_RELEASE, step.modifiers)) {
                            ClientHooks.onMouseButtonPost(button, GLFW.GLFW_RELEASE, step.modifiers)
                        }
                    } else {
                        var handled = false
                        Screen.wrapScreenError({
                            targetScreen.afterKeyboardAction()
                            handled = ClientHooks.onScreenKeyPressedPre(
                                targetScreen,
                                step.keyCode,
                                step.scanCode,
                                step.modifiers
                            )
                            if (!handled) {
                                handled = targetScreen.keyPressed(step.keyCode, step.scanCode, step.modifiers)
                            }
                            if (!handled) {
                                handled = ClientHooks.onScreenKeyPressedPost(
                                    targetScreen,
                                    step.keyCode,
                                    step.scanCode,
                                    step.modifiers
                                )
                            }
                        }, "keyPressed event handler", targetScreen.javaClass.canonicalName)
                        if (!handled && mc.screen === targetScreen) {
                            ClientHooks.onKeyInput(step.keyCode, step.scanCode, GLFW.GLFW_PRESS, step.modifiers)
                        }
                        if (mc.screen === targetScreen) {
                            Screen.wrapScreenError({
                                var relHandled = ClientHooks.onScreenKeyReleasedPre(
                                    targetScreen,
                                    step.keyCode,
                                    step.scanCode,
                                    step.modifiers
                                )
                                if (!relHandled) {
                                    relHandled = targetScreen.keyReleased(step.keyCode, step.scanCode, step.modifiers)
                                }
                                if (!relHandled) {
                                    ClientHooks.onScreenKeyReleasedPost(
                                        targetScreen,
                                        step.keyCode,
                                        step.scanCode,
                                        step.modifiers
                                    )
                                }
                            }, "keyReleased event handler", targetScreen.javaClass.canonicalName)
                        }
                        if (step.keyCode != GLFW.GLFW_KEY_UNKNOWN || step.scanCode > 0) {
                            ClientHooks.onKeyInput(step.keyCode, step.scanCode, GLFW.GLFW_RELEASE, step.modifiers)
                        }
                    }
                    if (step.targetInputKey != InputConstants.UNKNOWN) {
                        KeyMapping.set(step.targetInputKey, false)
                    }
                }
            }
            resetMappingState(targetMapping)
        }
    }

    fun triggerIgnoredBindings(
        ignoredBindings: List<KeyBindingSnapshot>,
        physicalKey: KeyCode,
        scanCode: Int = 0,
        modifiers: Int = 0,
        parentScreen: Screen? = null,
        allowHold: Boolean = false,
        maskOpenRadialAsNull: Boolean = false,
        holdPhysicalKey: KeyCode = KeyCode.UNKNOWN
    ) {
        if (ignoredBindings.isEmpty()) return
        val mc = Minecraft.getInstance()

        for (snapshot in ignoredBindings) {
            val externalEntry = ExternalBindRegistry.getById(snapshot.id)
            if (externalEntry != null) {
                if (parentScreen != null) {
                    dispatchIgnoredExternalInScreen(
                        entry = externalEntry,
                        parentScreen = parentScreen,
                        physicalKey = physicalKey,
                        scanCode = scanCode,
                        modifiers = modifiers
                    )
                }
                continue
            }

            val target = KeyConflictResolver.bridge.findKeyMapping(snapshot.id) ?: continue
            if (target === org.ian.easykeybind.EasyKeybind.OPEN_MANAGER_KEY) continue

            if (parentScreen != null) {
                dispatchIgnoredInScreen(
                    targetMapping = target,
                    parentScreen = parentScreen,
                    physicalKey = physicalKey,
                    scanCode = scanCode,
                    modifiers = modifiers
                )
                continue
            }

            if (mc.screen != null && !(maskOpenRadialAsNull && mc.screen is org.ian.easykeybind.client.ui.RadialKeybindScreen)) {
                continue
            }

            activeIgnoredSessions.removeAll { existing -> existing.activeMapping === target }
            resetMappingState(target)
            (mc as MinecraftAccessor).`easykeybind$setMissTime`(0)

            val resolvedTargetKey = KeyConflictResolver.bridge.toKeyCode(target.key)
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
            val effectiveModifiers = resolveDispatchModifiers(target, modifiers)
            val physicalInputKey = KeyConflictResolver.bridge.toInputKey(dispatchKey)
            val effectiveHoldKey = when {
                !holdPhysicalKey.isUnknown -> holdPhysicalKey
                !physicalKey.isUnknown -> physicalKey
                else -> dispatchKey
            }
            val holdInputKey = KeyConflictResolver.bridge.toInputKey(effectiveHoldKey)
            val physicallyHeld = allowHold && !effectiveHoldKey.isUnknown &&
                isHoldPhysicallyPressed(holdInputKey, effectiveHoldKey.type, effectiveHoldKey.value)

            val session = IgnoredDispatchSession(
                inputType = dispatchKey.type,
                physicalInputKey = physicalInputKey,
                physicalKeyCode = dispatchKey.value,
                scanCode = effectiveScanCode,
                holdInputType = effectiveHoldKey.type,
                holdInputKey = holdInputKey,
                holdKeyCode = effectiveHoldKey.value,
                modifiers = effectiveModifiers,
                activeMapping = target,
                isScreenSession = false,
                isHeldMode = physicallyHeld,
                remainingTapTicks = TAP_HOLD_TICKS
            )
            activeIgnoredSessions.add(session)

            ExclusiveDispatchContext.runWithExclusive(target) {
                setMappingDownInternal(target, true)
                val targetAccessor = target as KeyMappingAccessor
                targetAccessor.`easykeybind$setClickCount`(targetAccessor.`easykeybind$getClickCount`() + 1)
            }

            if (!dispatchKey.isUnknown && dispatchKey.value >= 0) {
                if (dispatchKey.type == KeyInputType.MOUSE && physicallyHeld) {
                    syncMouseHandlerPressedState(
                        button = dispatchKey.value,
                        pressed = true,
                        allowWhenMaskedRadial = maskOpenRadialAsNull
                    )
                }
                emitIgnoredInputEvent(session, GLFW.GLFW_PRESS, effectiveModifiers, maskOpenRadialAsNull)
            }
            executeIgnoredVanillaActionIfNeeded(mc, target, maskOpenRadialAsNull)
        }
    }

    private fun isVanillaHandleKeybindsSingleClick(mc: Minecraft, target: KeyMapping): Boolean {
        val options = mc.options
        if (target === options.keySwapOffhand ||
            target === options.keyDrop ||
            target === options.keyTogglePerspective
        ) {
            return true
        }
        return options.keyHotbarSlots.any { it === target }
    }

    private fun executeIgnoredVanillaActionIfNeeded(
        mc: Minecraft,
        target: KeyMapping,
        maskOpenRadialAsNull: Boolean
    ) {
        if (mc.level == null || mc.player == null || mc.gameMode == null) return
        val isPickItem = target === mc.options.keyPickItem
        val isSingleHandleKeybind = !isPickItem && isVanillaHandleKeybindsSingleClick(mc, target)
        if (!isPickItem && !isSingleHandleKeybind) return

        val maskedRadial = (mc.screen as? org.ian.easykeybind.client.ui.RadialKeybindScreen)
            ?.takeIf { maskOpenRadialAsNull && it.getParentScreenOrNull() == null }
        if (mc.screen != null && maskedRadial == null) return

        val mcAccessor = mc as MinecraftAccessor
        val runAction = {
            if (maskedRadial != null) {
                KeyConflictResolver.setMaskedRadialScreen(maskedRadial)
                mcAccessor.`easykeybind$setScreenField`(null)
            }
            try {
                if (isPickItem) {
                    if (mc.hitResult == null && mc.cameraEntity != null) {
                        mc.gameRenderer.pick(1.0f)
                    }
                    while (target.consumeClick()) {
                        mcAccessor.`easykeybind$pickBlock`()
                    }
                } else {
                    mcAccessor.`easykeybind$handleKeybinds`()
                }
            } finally {
                if (maskedRadial != null) {
                    KeyConflictResolver.setMaskedRadialScreen(null)
                    if (mc.screen == null) {
                        mcAccessor.`easykeybind$setScreenField`(maskedRadial)
                    } else if (mc.screen !== maskedRadial) {
                        maskedRadial.removed()
                    }
                }
            }
        }

        KeyConflictResolver.runWithoutInterception {
            if (isPickItem) {
                ExclusiveDispatchContext.runWithStrictExclusive(target) {
                    runAction()
                }
            } else {
                ExclusiveDispatchContext.runWithExclusive(target) {
                    runAction()
                }
            }
        }
    }

    private fun dispatchIgnoredInScreen(
        targetMapping: KeyMapping,
        parentScreen: Screen,
        physicalKey: KeyCode,
        scanCode: Int,
        modifiers: Int
    ) {
        val mc = Minecraft.getInstance()
        val mcAccessor = mc as MinecraftAccessor
        val maskedRadial = (mc.screen as? org.ian.easykeybind.client.ui.RadialKeybindScreen)
            ?.takeIf { it.getParentScreenOrNull() === parentScreen }
        val activeTargetScreen = if (maskedRadial != null) {
            parentScreen
        } else {
            mc.screen?.takeIf { it === parentScreen } ?: return
        }

        resetMappingState(targetMapping)
        if (targetMapping === mc.options.keyInventory && activeTargetScreen is AbstractContainerScreen<*>) {
            if (maskedRadial != null) {
                mcAccessor.`easykeybind$setScreenField`(activeTargetScreen)
                maskedRadial.removed()
            }
            activeTargetScreen.onClose()
            return
        }

        val physicalInputKey = KeyConflictResolver.bridge.toInputKey(physicalKey)
        val targetInputKey = if (targetMapping.key != InputConstants.UNKNOWN) {
            targetMapping.key
        } else {
            physicalInputKey
        }
        val effectiveModifiers = resolveDispatchModifiers(targetMapping, modifiers)
        val isMouseInput = targetInputKey.type == InputConstants.Type.MOUSE

        val keyCode = when {
            isMouseInput -> GLFW.GLFW_KEY_UNKNOWN
            targetInputKey.type == InputConstants.Type.KEYSYM && targetInputKey != InputConstants.UNKNOWN -> targetInputKey.value
            physicalKey.type == KeyInputType.KEYBOARD && !physicalKey.isUnknown -> physicalKey.value
            else -> GLFW.GLFW_KEY_UNKNOWN
        }
        val effectiveScanCode = when {
            isMouseInput -> 0
            targetInputKey.type == InputConstants.Type.SCANCODE -> targetInputKey.value
            scanCode != 0 && targetInputKey == physicalInputKey -> scanCode
            physicalKey.type == KeyInputType.SCANCODE && !physicalKey.isUnknown -> physicalKey.value
            keyCode != GLFW.GLFW_KEY_UNKNOWN -> GLFW.glfwGetKeyScancode(keyCode).coerceAtLeast(0)
            else -> 0
        }
        if (!isMouseInput && keyCode == GLFW.GLFW_KEY_UNKNOWN && effectiveScanCode <= 0) return

        val resolvedInputType = if (isMouseInput) KeyInputType.MOUSE else physicalKey.type
        val resolvedCode = if (isMouseInput) targetInputKey.value else keyCode

        val tempSession = IgnoredDispatchSession(
            inputType = resolvedInputType,
            physicalInputKey = targetInputKey,
            physicalKeyCode = resolvedCode,
            scanCode = effectiveScanCode,
            holdInputType = resolvedInputType,
            holdInputKey = targetInputKey,
            holdKeyCode = resolvedCode,
            modifiers = effectiveModifiers,
            activeMapping = targetMapping,
            isScreenSession = true,
            isHeldMode = false,
            remainingTapTicks = 1
        )
        activeIgnoredSessions.add(tempSession)
        try {
            if (maskedRadial != null) {
                KeyConflictResolver.setMaskedRadialScreen(maskedRadial)
                mcAccessor.`easykeybind$setScreenField`(activeTargetScreen)
                maskedRadial.restoreInitialMousePositionForExternal(activeTargetScreen)
            } else {
                val win = mc.window
                val scaledX = mc.mouseHandler.xpos() * win.guiScaledWidth.toDouble() / win.screenWidth.coerceAtLeast(1).toDouble()
                val scaledY = mc.mouseHandler.ypos() * win.guiScaledHeight.toDouble() / win.screenHeight.coerceAtLeast(1).toDouble()
                activeTargetScreen.mouseMoved(scaledX, scaledY)
            }

            val win = mc.window
            val scaledX = mc.mouseHandler.xpos() * win.guiScaledWidth.toDouble() / win.screenWidth.coerceAtLeast(1).toDouble()
            val scaledY = mc.mouseHandler.ypos() * win.guiScaledHeight.toDouble() / win.screenHeight.coerceAtLeast(1).toDouble()

            KeyConflictResolver.runWithoutInterception {
                ExclusiveDispatchContext.runWithExclusive(targetMapping) {
                    if (targetInputKey != InputConstants.UNKNOWN) {
                        KeyMapping.set(targetInputKey, true)
                        KeyMapping.click(targetInputKey)
                    }
                    setMappingDownInternal(targetMapping, true)
                    if (isMouseInput) {
                        val button = targetInputKey.value
                        var handled = false
                        Screen.wrapScreenError({
                            activeTargetScreen.afterMouseAction()
                            handled = ClientHooks.onScreenMouseClickedPre(activeTargetScreen, scaledX, scaledY, button)
                            if (!handled) {
                                handled = activeTargetScreen.mouseClicked(scaledX, scaledY, button)
                            }
                            if (!handled) {
                                handled = ClientHooks.onScreenMouseClickedPost(activeTargetScreen, scaledX, scaledY, button, false)
                            }
                        }, "mouseClicked event handler", activeTargetScreen.javaClass.canonicalName)
                        if (!handled && mc.screen === activeTargetScreen) {
                            if (!ClientHooks.onMouseButtonPre(button, GLFW.GLFW_PRESS, effectiveModifiers)) {
                                ClientHooks.onMouseButtonPost(button, GLFW.GLFW_PRESS, effectiveModifiers)
                            }
                        }
                        if (mc.screen === activeTargetScreen) {
                            Screen.wrapScreenError({
                                var relHandled = ClientHooks.onScreenMouseReleasedPre(activeTargetScreen, scaledX, scaledY, button)
                                if (!relHandled) {
                                    relHandled = activeTargetScreen.mouseReleased(scaledX, scaledY, button)
                                }
                                if (!relHandled) {
                                    ClientHooks.onScreenMouseReleasedPost(activeTargetScreen, scaledX, scaledY, button, false)
                                }
                            }, "mouseReleased event handler", activeTargetScreen.javaClass.canonicalName)
                        }
                        if (!ClientHooks.onMouseButtonPre(button, GLFW.GLFW_RELEASE, effectiveModifiers)) {
                            ClientHooks.onMouseButtonPost(button, GLFW.GLFW_RELEASE, effectiveModifiers)
                        }
                    } else {
                        var handled = false
                        Screen.wrapScreenError({
                            activeTargetScreen.afterKeyboardAction()
                            handled = ClientHooks.onScreenKeyPressedPre(
                                activeTargetScreen,
                                keyCode,
                                effectiveScanCode,
                                effectiveModifiers
                            )
                            if (!handled) {
                                handled = activeTargetScreen.keyPressed(keyCode, effectiveScanCode, effectiveModifiers)
                            }
                            if (!handled) {
                                handled = ClientHooks.onScreenKeyPressedPost(
                                    activeTargetScreen,
                                    keyCode,
                                    effectiveScanCode,
                                    effectiveModifiers
                                )
                            }
                        }, "keyPressed event handler", activeTargetScreen.javaClass.canonicalName)
                        if (!handled && mc.screen === activeTargetScreen) {
                            ClientHooks.onKeyInput(keyCode, effectiveScanCode, GLFW.GLFW_PRESS, effectiveModifiers)
                        }
                        if (mc.screen === activeTargetScreen) {
                            Screen.wrapScreenError({
                                var relHandled = ClientHooks.onScreenKeyReleasedPre(
                                    activeTargetScreen,
                                    keyCode,
                                    effectiveScanCode,
                                    effectiveModifiers
                                )
                                if (!relHandled) {
                                    relHandled = activeTargetScreen.keyReleased(keyCode, effectiveScanCode, effectiveModifiers)
                                }
                                if (!relHandled) {
                                    ClientHooks.onScreenKeyReleasedPost(
                                        activeTargetScreen,
                                        keyCode,
                                        effectiveScanCode,
                                        effectiveModifiers
                                    )
                                }
                            }, "keyReleased event handler", activeTargetScreen.javaClass.canonicalName)
                        }
                        if (keyCode != GLFW.GLFW_KEY_UNKNOWN || effectiveScanCode > 0) {
                            ClientHooks.onKeyInput(keyCode, effectiveScanCode, GLFW.GLFW_RELEASE, effectiveModifiers)
                        }
                    }
                    if (targetInputKey != InputConstants.UNKNOWN) {
                        KeyMapping.set(targetInputKey, false)
                    }
                }
            }
        } finally {
            if (maskedRadial != null) {
                KeyConflictResolver.setMaskedRadialScreen(null)
                if (mc.screen === activeTargetScreen) {
                    mcAccessor.`easykeybind$setScreenField`(maskedRadial)
                } else if (mc.screen !== maskedRadial) {
                    maskedRadial.removed()
                }
            }
            tempSession.releaseEmitted = true
            activeIgnoredSessions.remove(tempSession)
            resetMappingState(targetMapping)
        }
    }

    @JvmStatic
    fun handlePhysicalKeyReleaseForIgnored(window: Long, key: Int, scanCode: Int, modifiers: Int) {
        if (activeIgnoredSessions.isEmpty()) return
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return
        val releasedInputKey = KeyConflictResolver.resolveKeyboardInputKey(key, scanCode)
        if (releasedInputKey == InputConstants.UNKNOWN) return

        for (session in activeIgnoredSessions) {
            if (session.releaseEmitted || session.holdInputType == KeyInputType.MOUSE) continue
            if (releasedInputKey != session.holdInputKey || !session.isHeldMode) continue
            if (session.remainingTapTicks > 0) {
                session.isHeldMode = false
                session.pendingReleaseModifiers = modifiers
            } else {
                releaseIgnoredSession(session, emitEvent = true, overrideModifiers = modifiers)
            }
        }
    }

    @JvmStatic
    fun handlePhysicalMouseReleaseForIgnored(window: Long, button: Int, modifiers: Int) {
        if (activeIgnoredSessions.isEmpty()) return
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return

        for (session in activeIgnoredSessions) {
            if (session.releaseEmitted || session.holdInputType != KeyInputType.MOUSE) continue
            if (session.holdKeyCode != button || !session.isHeldMode) continue
            if (session.remainingTapTicks > 0) {
                session.isHeldMode = false
                session.pendingReleaseModifiers = modifiers
            } else {
                releaseIgnoredSession(session, emitEvent = true, overrideModifiers = modifiers)
            }
        }
    }

    @JvmStatic
    fun handlePhysicalKeyRelease(window: Long, key: Int, scanCode: Int, modifiers: Int): Boolean {
        handlePhysicalKeyReleaseForIgnored(window, key, scanCode, modifiers)

        val session = currentSession ?: return false
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        if (session.holdInputType == KeyInputType.MOUSE) return false

        val releasedInputKey = KeyConflictResolver.resolveKeyboardInputKey(key, scanCode)
        if (releasedInputKey == InputConstants.UNKNOWN || releasedInputKey != session.holdInputKey) {
            return false
        }

        if (!session.isHeldMode) {
            KeyConflictResolver.clearNonTargetMappingsForKey(releasedInputKey, session.activeMappings)
            return true
        }

        if (session.remainingTapTicks > 0) {
            session.isHeldMode = false
            session.pendingReleaseModifiers = modifiers
            KeyConflictResolver.clearNonTargetMappingsForKey(releasedInputKey, session.activeMappings)
            return true
        }

        releaseSession(session, emitEvent = true, overrideModifiers = modifiers)
        return true
    }

    @JvmStatic
    fun handlePhysicalMouseRelease(window: Long, button: Int, modifiers: Int): Boolean {
        handlePhysicalMouseReleaseForIgnored(window, button, modifiers)

        val session = currentSession ?: return false
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        if (session.holdInputType != KeyInputType.MOUSE || session.holdKeyCode != button) {
            return false
        }

        if (!session.isHeldMode) {
            KeyConflictResolver.clearNonTargetMappingsForKey(session.holdInputKey, session.activeMappings)
            return true
        }

        if (session.remainingTapTicks > 0) {
            session.isHeldMode = false
            session.pendingReleaseModifiers = modifiers
            KeyConflictResolver.clearNonTargetMappingsForKey(session.holdInputKey, session.activeMappings)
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
    fun isActiveIgnoredMapping(keyMapping: KeyMapping): Boolean {
        if (activeIgnoredSessions.isEmpty()) return false
        for (session in activeIgnoredSessions) {
            if (session.releaseEmitted) continue
            if (!session.isHeldMode && session.remainingTapTicks <= 0) continue
            if (session.activeMapping === keyMapping) return true
        }
        return false
    }

    @JvmStatic
    fun isActiveWorldIgnoredMapping(keyMapping: KeyMapping): Boolean {
        if (activeIgnoredSessions.isEmpty()) return false
        for (session in activeIgnoredSessions) {
            if (session.releaseEmitted || session.isScreenSession) continue
            if (!session.isHeldMode && session.remainingTapTicks <= 0) continue
            if (session.activeMapping === keyMapping) return true
        }
        return false
    }

    @JvmStatic
    fun hasActiveWorldIgnoredSession(): Boolean {
        if (activeIgnoredSessions.isEmpty()) return false
        for (session in activeIgnoredSessions) {
            if (session.releaseEmitted || session.isScreenSession) continue
            if (session.isHeldMode || session.remainingTapTicks > 0) return true
        }
        return false
    }

    @JvmStatic
    fun getMostRecentActiveIgnoredHoldKey(): KeyCode {
        if (activeIgnoredSessions.isEmpty()) return KeyCode.UNKNOWN
        for (i in activeIgnoredSessions.size - 1 downTo 0) {
            val session = activeIgnoredSessions.getOrNull(i) ?: continue
            if (session.releaseEmitted || session.isScreenSession) continue
            if (!session.isHeldMode && session.remainingTapTicks <= 0) continue
            if (session.holdInputKey != InputConstants.UNKNOWN) {
                return KeyConflictResolver.bridge.toKeyCode(session.holdInputKey)
            }
        }
        return KeyCode.UNKNOWN
    }

    @JvmStatic
    fun isActiveIgnoredHoldKey(inputKey: InputConstants.Key): Boolean {
        if (inputKey == InputConstants.UNKNOWN || activeIgnoredSessions.isEmpty()) return false
        for (session in activeIgnoredSessions) {
            if (session.releaseEmitted || session.isScreenSession) continue
            if (!session.isHeldMode && session.remainingTapTicks <= 0) continue
            if (session.holdInputKey == inputKey) return true
        }
        return false
    }

    @JvmStatic
    fun isForcedDown(keyMapping: KeyMapping): Boolean {
        if (isActiveIgnoredMapping(keyMapping)) return true
        val session = currentSession ?: return false
        if (session.releaseEmitted) return false
        if (!session.isHeldMode && session.remainingTapTicks <= 0) return false
        return session.activeMappings.any { it === keyMapping }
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
        if (isActiveIgnoredMapping(keyMapping)) return false
        val session = currentSession ?: return false
        if (!session.isHeldMode && session.remainingTapTicks <= 0 && !session.releaseEmitted) return false
        if (session.activeMappings.any { it === keyMapping }) return false
        return session.conflictingMappings.any { it === keyMapping }
    }

    @JvmStatic
    fun isForcedTargetKeyMatch(keyMapping: KeyMapping, keyCode: InputConstants.Key): Boolean {
        if (keyCode == InputConstants.UNKNOWN) return false
        if (isActiveIgnoredMapping(keyMapping) && keyMapping.key == keyCode) {
            return true
        }
        val session = currentSession ?: return false
        if (session.releaseEmitted) return false
        if (!session.isHeldMode && session.remainingTapTicks <= 0) return false
        if (session.activeMappings.none { it === keyMapping }) return false
        return keyMapping.key == keyCode && (session.isHeldMode || keyMapping.keyConflictContext.isActive)
    }

    @JvmStatic
    fun isInternalSetDownBypassActive(keyMapping: KeyMapping): Boolean {
        return internalSetDownBypassMapping === keyMapping
    }

    @JvmStatic
    fun hasAnyActiveSession(): Boolean {
        return pendingGuiDispatch != null || currentSession != null || activeIgnoredSessions.isNotEmpty()
    }

    @JvmStatic
    fun shouldPreserveInReleaseAll(keyMapping: KeyMapping): Boolean {
        if (activeIgnoredSessions.isEmpty()) return false
        for (session in activeIgnoredSessions) {
            if (session.releaseEmitted) continue
            if (session.activeMapping !== keyMapping) continue
            if (session.isHeldMode) {
                if (isHoldPhysicallyPressed(session.holdInputKey, session.holdInputType, session.holdKeyCode)) {
                    return true
                }
            } else if (session.remainingTapTicks > 0) {
                return true
            }
        }
        return false
    }

    fun capturePreOpenIgnoredHolds(
        excludeTriggerKey: InputConstants.Key,
        parentScreen: Screen?,
        radialScreen: org.ian.easykeybind.client.ui.RadialKeybindScreen? = null
    ) {
        if (!KeyConflictResolver.isInitialized()) return
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window == 0L || !KeyConflictResolver.isWindowActiveAndFocused(mc)) return
        if (mc.level == null || mc.player == null) return
        if (radialScreen != null && !radialScreen.allowsSecondaryKeyPassThrough()) return

        val store = KeyConflictResolver.configStore
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<KeyMapping, Boolean>())

        fun tryCaptureMapping(mapping: KeyMapping) {
            if (!seen.add(mapping)) return
            if (mapping === org.ian.easykeybind.EasyKeybind.OPEN_MANAGER_KEY) return
            if (mapping.isUnbound) return
            val inputKey = mapping.key
            if (inputKey == InputConstants.UNKNOWN) return
            if (KeyConflictResolver.isSystemSuperOrPrintScreenInputKey(inputKey)) return
            if (excludeTriggerKey != InputConstants.UNKNOWN && inputKey == excludeTriggerKey) return
            if (radialScreen != null && radialScreen.isTriggeredByMapping(mapping)) return

            if (!store.isIgnored(mapping.name)) return
            if (store.getIgnoreTiming(mapping.name) != org.ian.easykeybind.core.model.IgnoreExecutionTiming.ALWAYS_ON_PRESS) {
                return
            }
            if (KeyConflictResolver.isMappingSuppressedUntilPhysicalRelease(mapping)) return
            if (isSuppressedConflicting(mapping)) return
            if (!KeyConflictResolver.isInputKeyPhysicallyDown(window, inputKey)) return
            if (!RightAltRegistry.isCompatibleWithScreen(mapping, parentScreen)) return
            if (!RightAltRegistry.isModifierAndChordSatisfied(mapping)) return
            if (mapping.keyModifier != net.neoforged.neoforge.client.settings.KeyModifier.NONE &&
                !mapping.keyModifier.isActive(net.neoforged.neoforge.client.settings.KeyConflictContext.UNIVERSAL)
            ) {
                return
            }
            if (RightAltRegistry.isSuppressedByActiveChordOrRightSide(mapping)) return

            var existing: IgnoredDispatchSession? = null
            for (session in activeIgnoredSessions) {
                if (!session.releaseEmitted && session.activeMapping === mapping) {
                    existing = session
                    break
                }
            }
            if (existing != null) {
                existing.isHeldMode = true
                setMappingDownInternal(mapping, true)
                (mapping as KeyMappingAccessor).`easykeybind$setIsDown`(true)
                return
            }

            val keyCode = KeyConflictResolver.bridge.toKeyCode(inputKey)
            if (keyCode.isUnknown || keyCode.value < 0) return
            val scanCode = when (inputKey.type) {
                InputConstants.Type.KEYSYM -> GLFW.glfwGetKeyScancode(inputKey.value).coerceAtLeast(0)
                InputConstants.Type.SCANCODE -> inputKey.value
                InputConstants.Type.MOUSE -> 0
            }
            val effectiveModifiers = resolveDispatchModifiers(mapping, 0)
            val session = IgnoredDispatchSession(
                inputType = keyCode.type,
                physicalInputKey = inputKey,
                physicalKeyCode = keyCode.value,
                scanCode = scanCode,
                holdInputType = keyCode.type,
                holdInputKey = inputKey,
                holdKeyCode = keyCode.value,
                modifiers = effectiveModifiers,
                activeMapping = mapping,
                isScreenSession = false,
                isHeldMode = true,
                remainingTapTicks = 0
            )
            activeIgnoredSessions.add(session)
            setMappingDownInternal(mapping, true)
            (mapping as KeyMappingAccessor).`easykeybind$setIsDown`(true)
            if (keyCode.type == KeyInputType.MOUSE) {
                syncMouseHandlerPressedState(
                    button = keyCode.value,
                    pressed = true,
                    allowWhenMaskedRadial = true
                )
            }
        }

        if (KeyBindingIndex.isPopulated()) {
            for (list in KeyBindingIndex.getKeyIndexView().values) {
                for (mapping in list) {
                    tryCaptureMapping(mapping)
                }
            }
        }
        for (mapping in mc.options.keyMappings) {
            tryCaptureMapping(mapping)
        }
    }

    @JvmStatic
    fun reapplyOnSetAll() {
        if (!KeyConflictResolver.isWindowActiveAndFocused()) return
        if (activeIgnoredSessions.isNotEmpty()) {
            val activeIgnoredMappings = ArrayList<KeyMapping>(activeIgnoredSessions.size)
            for (ignored in activeIgnoredSessions) {
                if (!ignored.releaseEmitted && (ignored.isHeldMode || ignored.remainingTapTicks > 0)) {
                    activeIgnoredMappings.add(ignored.activeMapping)
                }
            }
            if (activeIgnoredMappings.isNotEmpty()) {
                applyIgnoredDownGroup(activeIgnoredMappings)
            }
        }
        val session = currentSession ?: return
        if (session.releaseEmitted) return
        if (!session.isHeldMode && session.remainingTapTicks <= 0) return
        applySessionDownState(session)
    }

    fun onExternalScreenOpenedFromIgnored(newScreen: Screen?) {
        if (newScreen == null) return
        if (newScreen is org.ian.easykeybind.client.ui.RadialKeybindScreen ||
            newScreen is org.ian.easykeybind.client.ui.VisualKeybindManagerScreen ||
            newScreen is org.ian.easykeybind.client.ui.SmartVisibilityRulesScreen ||
            newScreen is org.ian.easykeybind.client.ui.FirstRunPresetOverlay
        ) {
            return
        }
        if (activeIgnoredSessions.isEmpty()) return
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window == 0L || !KeyConflictResolver.isWindowActiveAndFocused(mc)) return

        for (session in activeIgnoredSessions) {
            if (session.releaseEmitted || session.isScreenSession) continue
            if (!session.isHeldMode && session.remainingTapTicks <= 0) continue
            val holdKey = session.holdInputKey
            if (holdKey != InputConstants.UNKNOWN && KeyConflictResolver.isInputKeyPhysicallyDown(window, holdKey)) {
                KeyConflictResolver.markSuppressRadialUntilRelease(holdKey)
                KeyConflictResolver.markInputKeyCooldownAndSuppressRepeat(
                    inputKey = holdKey,
                    suppressRepeat = true,
                    applyCooldown = true,
                    window = window
                )
            }
        }
    }

    fun onClientTickPre() {
        val mc = Minecraft.getInstance()
        pendingGuiDispatch?.let { pending ->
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

        if (activeIgnoredSessions.isNotEmpty()) {
            val activeIgnoredMappings = ArrayList<KeyMapping>(activeIgnoredSessions.size)
            for (ignored in activeIgnoredSessions) {
                if (ignored.isScreenSession) continue
                if (!KeyConflictResolver.isWindowActiveAndFocused(mc) || mc.level == null || mc.player == null) {
                    releaseIgnoredSession(
                        session = ignored,
                        emitEvent = mc.level != null && mc.player != null,
                        notifyOpenExternalScreenOnRelease = true
                    )
                    continue
                }
                ignored.seenTickPreCount++
                if (ignored.isHeldMode) {
                    if (!isHoldPhysicallyPressed(ignored.holdInputKey, ignored.holdInputType, ignored.holdKeyCode)) {
                        if (ignored.remainingTapTicks <= 0) {
                            releaseIgnoredSession(
                                session = ignored,
                                emitEvent = true,
                                notifyOpenExternalScreenOnRelease = true
                            )
                            continue
                        }
                        ignored.isHeldMode = false
                    }
                    activeIgnoredMappings.add(ignored.activeMapping)
                    if (ignored.inputType == KeyInputType.MOUSE) {
                        syncMouseHandlerPressedState(
                            button = ignored.physicalKeyCode,
                            pressed = true,
                            allowWhenMaskedRadial = true
                        )
                    }
                } else if (ignored.remainingTapTicks > 0) {
                    activeIgnoredMappings.add(ignored.activeMapping)
                }
            }
            if (activeIgnoredMappings.isNotEmpty()) {
                applyIgnoredDownGroup(activeIgnoredMappings)
            }
        }

        val session = currentSession ?: return

        val currentScreen = mc.screen
        val isOwnModScreen = currentScreen is org.ian.easykeybind.client.ui.RadialKeybindScreen ||
            currentScreen is org.ian.easykeybind.client.ui.VisualKeybindManagerScreen
        if (!KeyConflictResolver.isWindowActiveAndFocused(mc) || mc.level == null || mc.player == null || isOwnModScreen) {
            releaseSession(session, emitEvent = mc.level != null && mc.player != null)
            return
        }
        if (!session.isHeldMode && currentScreen != null) {
            releaseSession(session, emitEvent = true)
            return
        }

        session.seenTickPreCount++
        if (session.isHeldMode) {
            if (!isHoldPhysicallyPressed(session.holdInputKey, session.holdInputType, session.holdKeyCode)) {
                if (session.remainingTapTicks <= 0) {
                    releaseSession(session, emitEvent = true)
                    return
                }
                session.isHeldMode = false
            }
            applySessionDownState(session)
            if (session.inputType == KeyInputType.MOUSE && session.isHeldMode) {
                syncMouseHandlerPressedState(
                    button = session.physicalKeyCode,
                    pressed = true,
                    allowWhenMaskedRadial = false
                )
            }
        } else if (session.remainingTapTicks > 0) {
            applySessionDownState(session)
        }
    }

    fun onClientTickPost() {
        if (activeIgnoredSessions.isNotEmpty()) {
            for (ignored in activeIgnoredSessions) {
                if (ignored.isScreenSession) continue
                if (ignored.seenTickPreCount <= ignored.seenTickPostCount) continue
                ignored.seenTickPostCount++
                if (ignored.remainingTapTicks > 0) {
                    ignored.remainingTapTicks--
                }
                if (ignored.isHeldMode) continue
                if (ignored.remainingTapTicks <= 0) {
                    releaseIgnoredSession(
                        session = ignored,
                        emitEvent = true,
                        overrideModifiers = ignored.pendingReleaseModifiers ?: ignored.modifiers,
                        notifyOpenExternalScreenOnRelease = true
                    )
                }
            }
        }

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

    fun clearAll(includeIgnored: Boolean = false) {
        pendingGuiDispatch = null
        if (includeIgnored && activeIgnoredSessions.isNotEmpty()) {
            for (ignored in activeIgnoredSessions) {
                releaseIgnoredSession(ignored, emitEvent = false)
            }
            activeIgnoredSessions.clear()
        }
        val session = currentSession ?: return
        releaseSession(session, emitEvent = false)
    }

    private fun releaseIgnoredSession(
        session: IgnoredDispatchSession,
        emitEvent: Boolean,
        overrideModifiers: Int = session.modifiers,
        notifyOpenExternalScreenOnRelease: Boolean = false
    ) {
        if (session.releaseEmitted) {
            activeIgnoredSessions.remove(session)
            return
        }
        session.releaseEmitted = true
        resetMappingState(session.activeMapping)
        try {
            if (emitEvent && !session.isScreenSession && session.physicalKeyCode >= 0) {
                if (session.inputType == KeyInputType.MOUSE) {
                    syncMouseHandlerPressedState(
                        button = session.physicalKeyCode,
                        pressed = false,
                        allowWhenMaskedRadial = true
                    )
                }
                val mc = Minecraft.getInstance()
                val radialScreen = (mc.screen as? org.ian.easykeybind.client.ui.RadialKeybindScreen)
                    ?: KeyConflictResolver.getMaskedRadialScreenOrNull()
                emitIgnoredInputEvent(
                    session = session,
                    action = GLFW.GLFW_RELEASE,
                    modifiers = overrideModifiers,
                    maskOpenRadialAsNull = radialScreen != null && mc.screen === radialScreen && radialScreen.getParentScreenOrNull() == null,
                    notifyOpenExternalScreenOnRelease = notifyOpenExternalScreenOnRelease
                )
                if (radialScreen != null && (mc.screen === radialScreen || KeyConflictResolver.getMaskedRadialScreenOrNull() === radialScreen)) {
                    radialScreen.onIgnoredHoldKeyReleased(
                        inputType = session.inputType,
                        physicalKeyCode = session.physicalKeyCode,
                        scanCode = session.scanCode,
                        modifiers = overrideModifiers
                    )
                }
            }
        } finally {
            activeIgnoredSessions.remove(session)
        }
    }

    private fun applyIgnoredDownGroup(mappings: List<KeyMapping>) {
        for (mapping in mappings) {
            setMappingDownInternal(mapping, true)
            (mapping as KeyMappingAccessor).`easykeybind$setIsDown`(true)
        }
    }

    private fun emitIgnoredInputEvent(
        session: IgnoredDispatchSession,
        action: Int,
        modifiers: Int,
        maskOpenRadialAsNull: Boolean,
        notifyOpenExternalScreenOnRelease: Boolean = false
    ) {
        val mc = Minecraft.getInstance()
        val maskedRadial = (mc.screen as? org.ian.easykeybind.client.ui.RadialKeybindScreen)
            ?.takeIf { maskOpenRadialAsNull && it.getParentScreenOrNull() == null }
        val mcAccessor = mc as MinecraftAccessor
        KeyConflictResolver.runWithoutInterception {
            ExclusiveDispatchContext.runWithExclusive(session.activeMapping) {
                if (maskedRadial != null) {
                    KeyConflictResolver.setMaskedRadialScreen(maskedRadial)
                    mcAccessor.`easykeybind$setScreenField`(null)
                }
                try {
                    if (action == GLFW.GLFW_RELEASE && maskedRadial == null && notifyOpenExternalScreenOnRelease) {
                        val activeScreen = mc.screen
                        if (activeScreen != null &&
                            activeScreen !is org.ian.easykeybind.client.ui.RadialKeybindScreen &&
                            activeScreen !is org.ian.easykeybind.client.ui.VisualKeybindManagerScreen &&
                            activeScreen !is org.ian.easykeybind.client.ui.SmartVisibilityRulesScreen &&
                            activeScreen !is org.ian.easykeybind.client.ui.FirstRunPresetOverlay
                        ) {
                            if (session.inputType == KeyInputType.MOUSE) {
                                val win = mc.window
                                val scaledX = mc.mouseHandler.xpos() * win.guiScaledWidth.toDouble() / win.screenWidth.coerceAtLeast(1).toDouble()
                                val scaledY = mc.mouseHandler.ypos() * win.guiScaledHeight.toDouble() / win.screenHeight.coerceAtLeast(1).toDouble()
                                val button = session.physicalKeyCode
                                Screen.wrapScreenError({
                                    var handled = ClientHooks.onScreenMouseReleasedPre(activeScreen, scaledX, scaledY, button)
                                    if (!handled) {
                                        handled = activeScreen.mouseReleased(scaledX, scaledY, button)
                                    }
                                    if (!handled) {
                                        ClientHooks.onScreenMouseReleasedPost(activeScreen, scaledX, scaledY, button, false)
                                    }
                                }, "mouseReleased event handler", activeScreen.javaClass.canonicalName)
                            } else {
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
                        }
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
                } finally {
                    if (maskedRadial != null) {
                        KeyConflictResolver.setMaskedRadialScreen(null)
                        if (mc.screen == null) {
                            mcAccessor.`easykeybind$setScreenField`(maskedRadial)
                        } else if (mc.screen !== maskedRadial) {
                            maskedRadial.removed()
                        }
                    }
                }
            }
        }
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

        for (mapping in session.activeMappings) {
            resetMappingState(mapping)
        }
        for (sibling in session.conflictingMappings) {
            if (!isActiveIgnoredMapping(sibling)) {
                resetMappingState(sibling)
            }
        }

        try {
            if (emitEvent && session.physicalKeyCode >= 0) {
                if (session.inputType == KeyInputType.MOUSE) {
                    syncMouseHandlerPressedState(
                        button = session.physicalKeyCode,
                        pressed = false,
                        allowWhenMaskedRadial = false
                    )
                }
                emitInputEvent(session, GLFW.GLFW_RELEASE, overrideModifiers)
            }
        } finally {
            if (currentSession === session) {
                currentSession = null
            }
        }
    }

    private fun applySessionDownState(session: DispatchSession) {
        ExclusiveDispatchContext.runWithExclusiveGroup(session.activeMappings) {
            for (mapping in session.activeMappings) {
                setMappingDownInternal(mapping, true)
                (mapping as KeyMappingAccessor).`easykeybind$setIsDown`(true)
            }
        }
        for (sibling in session.conflictingMappings) {
            if (!isActiveIgnoredMapping(sibling)) {
                resetMappingState(sibling)
            }
        }
    }

    private fun emitInputEvent(session: DispatchSession, action: Int, modifiers: Int) {
        KeyConflictResolver.runWithoutInterception {
            ExclusiveDispatchContext.runWithExclusiveGroup(session.activeMappings) {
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

    private fun dispatchIgnoredExternalInScreen(
        entry: ExternalBindEntry,
        parentScreen: Screen,
        physicalKey: KeyCode,
        scanCode: Int,
        modifiers: Int
    ) {
        val mc = Minecraft.getInstance()
        val mcAccessor = mc as MinecraftAccessor
        val maskedRadial = (mc.screen as? org.ian.easykeybind.client.ui.RadialKeybindScreen)
            ?.takeIf { it.getParentScreenOrNull() === parentScreen }
        val activeTargetScreen = if (maskedRadial != null) {
            parentScreen
        } else {
            mc.screen?.takeIf { it === parentScreen } ?: return
        }

        val effectiveModifiers = resolveExternalDispatchModifiers(entry, modifiers)
        try {
            if (maskedRadial != null) {
                KeyConflictResolver.setMaskedRadialScreen(maskedRadial)
                mcAccessor.`easykeybind$setScreenField`(activeTargetScreen)
                maskedRadial.restoreInitialMousePositionForExternal(activeTargetScreen)
            } else {
                val win = mc.window
                val scaledX = mc.mouseHandler.xpos() * win.guiScaledWidth.toDouble() / win.screenWidth.coerceAtLeast(1).toDouble()
                val scaledY = mc.mouseHandler.ypos() * win.guiScaledHeight.toDouble() / win.screenHeight.coerceAtLeast(1).toDouble()
                activeTargetScreen.mouseMoved(scaledX, scaledY)
            }

            val win = mc.window
            val scaledX = mc.mouseHandler.xpos() * win.guiScaledWidth.toDouble() / win.screenWidth.coerceAtLeast(1).toDouble()
            val scaledY = mc.mouseHandler.ypos() * win.guiScaledHeight.toDouble() / win.screenHeight.coerceAtLeast(1).toDouble()

            KeyConflictResolver.runWithoutInterception {
                ExternalBindRegistry.dispatchInScreen(
                    id = entry.id,
                    targetScreen = activeTargetScreen,
                    scaledMouseX = scaledX,
                    scaledMouseY = scaledY,
                    physicalKey = physicalKey,
                    scanCode = scanCode,
                    modifiers = effectiveModifiers
                )
            }
        } finally {
            if (maskedRadial != null) {
                KeyConflictResolver.setMaskedRadialScreen(null)
                if (mc.screen === activeTargetScreen) {
                    mcAccessor.`easykeybind$setScreenField`(maskedRadial)
                } else if (mc.screen !== maskedRadial) {
                    maskedRadial.removed()
                }
            }
        }
    }

    private fun resolveExternalDispatchModifiers(entry: ExternalBindEntry, fallbackModifiers: Int): Int {
        if (RightAltRegistry.getRequiredRightSideModifier(entry) != null) {
            return fallbackModifiers
        }
        return when (entry.standardModifier) {
            org.ian.easykeybind.core.model.KeyModifierType.SHIFT -> GLFW.GLFW_MOD_SHIFT
            org.ian.easykeybind.core.model.KeyModifierType.CONTROL -> GLFW.GLFW_MOD_CONTROL
            org.ian.easykeybind.core.model.KeyModifierType.ALT -> GLFW.GLFW_MOD_ALT
            else -> 0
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

    private fun isHoldPhysicallyPressed(
        holdInputKey: InputConstants.Key,
        fallbackType: KeyInputType,
        fallbackCode: Int
    ): Boolean {
        val window = Minecraft.getInstance().window?.window ?: 0L
        if (window == 0L) return false
        if (holdInputKey != InputConstants.UNKNOWN) {
            return KeyConflictResolver.isInputKeyPhysicallyDown(window, holdInputKey)
        }
        return isPhysicallyPressed(fallbackType, fallbackCode)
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

    private fun syncMouseHandlerPressedState(
        button: Int,
        pressed: Boolean,
        allowWhenMaskedRadial: Boolean
    ) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT && button != GLFW.GLFW_MOUSE_BUTTON_RIGHT) return
        val mc = Minecraft.getInstance()
        val activeScreen = mc.screen
        val allowedScreen = when {
            activeScreen == null -> true
            allowWhenMaskedRadial && activeScreen is org.ian.easykeybind.client.ui.RadialKeybindScreen ->
                activeScreen.isCombatMouseGrabActive()
            allowWhenMaskedRadial && KeyConflictResolver.getMaskedRadialScreenOrNull()?.isCombatMouseGrabActive() == true ->
                true
            else -> false
        }
        if (!allowedScreen) return
        val effectivePressed = if (!KeyConflictResolver.isWindowActiveAndFocused(mc)) {
            false
        } else if (pressed) {
            true
        } else {
            isPhysicallyPressed(KeyInputType.MOUSE, button)
        }
        val mhAccessor = mc.mouseHandler as? MouseHandlerAccessor ?: return
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            mhAccessor.`easykeybind$setLeftPressed`(effectivePressed)
            if (!effectivePressed && mc.player != null && mc.gameMode != null && mc.options.keyAttack.matchesMouse(button)) {
                (mc as MinecraftAccessor).`easykeybind$continueAttack`(false)
            }
        } else if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            mhAccessor.`easykeybind$setRightPressed`(effectivePressed)
        }
    }
}
