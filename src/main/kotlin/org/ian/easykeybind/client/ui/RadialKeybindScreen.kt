package org.ian.easykeybind.client.ui

import com.mojang.blaze3d.platform.InputConstants
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.ChatFormatting
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.resources.language.I18n
import net.minecraft.network.chat.Component
import org.ian.easykeybind.core.config.KeybindConfigStore
import org.ian.easykeybind.core.conflict.ConflictDetectionResult
import org.ian.easykeybind.core.conflict.ConflictDetector
import org.ian.easykeybind.core.conflict.QuickAssignPlan
import org.ian.easykeybind.core.conflict.RadialMouseHoldTracker
import org.ian.easykeybind.core.conflict.RememberChoiceTracker
import org.ian.easykeybind.core.keyboard.KeyboardLayout
import org.ian.easykeybind.core.model.ContextMenuActionType
import org.ian.easykeybind.core.model.ContextMenuState
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.core.model.KeyModifierType
import org.ian.easykeybind.core.model.RadialSlice
import org.ian.easykeybind.core.radial.RadialGeometry
import org.ian.easykeybind.mixin.MinecraftAccessor
import org.ian.easykeybind.mixin.MouseHandlerAccessor
import org.ian.easykeybind.platform.CombatMouseAccess
import org.ian.easykeybind.platform.KeyConflictResolver
import org.ian.easykeybind.platform.KeybindPlatformBridge
import org.ian.easykeybind.platform.ModIconCache
import org.ian.easykeybind.platform.RightAltRegistry
import org.ian.easykeybind.platform.SimulatedKeyDispatcher
import org.lwjgl.glfw.GLFW
import org.lwjgl.opengl.GL11
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Modern, anti-aliased, non-pausing Radial ("Pie") Keybind Conflict Screen.
 * - Keeps player movement active while open (blocking the conflicted trigger key itself).
 * - Supports optional Combat Scroll Mode (free camera mouse grab + scroll selection + middle click).
 * - Renders stylized vector mouse icon in center hub when triggered by mouse buttons.
 * - Supports configurable mod shortcut forced inspection showing [Ignored] badges and IgnoredTriggersOverlay management.
 * - Displays a compact Modifier Chords Satellite radial on the right when the opened key also acts as a custom chord modifier.
 */
class RadialKeybindScreen(
    conflictResult: ConflictDetectionResult,
    private val bridge: KeybindPlatformBridge,
    parentScreen: Screen?,
    private val pressedScanCode: Int = 0,
    private val pressedModifiers: Int = 0,
    private val isDefaultLookupMode: Boolean = false,
    private val isForcedInspectMode: Boolean = false
) : Screen(Component.translatable("easykeybind.screen.radial.title")) {

    private data class CombatButtonRect(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int
    ) {
        fun contains(mx: Double, my: Double): Boolean =
            mx >= x && mx <= x + width && my >= y && my <= y + height
    }

    private val parentScreen: Screen? = parentScreen?.takeUnless { it is RadialKeybindScreen }
    private val initialMouseX: Double
    private val initialMouseY: Double
    private val initialScaledMouseX: Double
    private val initialScaledMouseY: Double

    init {
        if (this.parentScreen != null) {
            val mc = Minecraft.getInstance()
            val mh = mc.mouseHandler
            val win = mc.window
            initialMouseX = mh.xpos()
            initialMouseY = mh.ypos()
            val screenW = win.screenWidth.coerceAtLeast(1)
            val screenH = win.screenHeight.coerceAtLeast(1)
            initialScaledMouseX = initialMouseX * win.guiScaledWidth.toDouble() / screenW.toDouble()
            initialScaledMouseY = initialMouseY * win.guiScaledHeight.toDouble() / screenH.toDouble()
        } else {
            initialMouseX = 0.0
            initialMouseY = 0.0
            initialScaledMouseX = 0.0
            initialScaledMouseY = 0.0
        }
    }

    private var activeBindings: MutableList<KeyBindingSnapshot> =
        conflictResult.conflictingBindings.toMutableList()
    private var allBindingsSnapshot: List<KeyBindingSnapshot> = bridge.snapshotAllBindings()
    private val conflictedKey = conflictResult.pressedKey
    private val conflictedModifier = conflictResult.activeModifier
    private val conflictedCustomModifier = conflictResult.activeCustomModifier
    private val mouseHoldTracker = RadialMouseHoldTracker(detectCurrentlyPressedMouseButtons())

    private var slices: List<RadialSlice> = RadialGeometry.buildSlices(activeBindings)
    private var satelliteBindings: List<KeyBindingSnapshot> = computeSatelliteBindings()
    private var satelliteSlices: List<RadialSlice> = RadialGeometry.buildSlices(satelliteBindings)
    private var contextMenu: ContextMenuOverlay? = null
    private var ignoredTriggersOverlay: IgnoredTriggersOverlay? = null
    private var virtualKeyboard: VirtualKeyboardWidget? = null

    private var openTimestampMs: Long = System.currentTimeMillis()
    private val initialRememberedIndex: Int? = RememberChoiceTracker.resolveInitialRememberedIndex(
        rememberChoiceEnabled = bridge.isRememberChoice(),
        rememberedIndex = bridge.getRememberedSliceIndex(conflictedKey, slices.size),
        sliceCount = slices.size
    )
    private var hasRememberedPreselection: Boolean = initialRememberedIndex != null
    private var hasExplicitSelection: Boolean = hasRememberedPreselection
    private var combatSelectedIndex: Int = initialRememberedIndex ?: 0
    private var lastRenderedMainHoverIndex: Int = initialRememberedIndex ?: -1
    private var lastRenderedSatHoverIndex: Int = -1
    private var hasScrolledInCombat: Boolean = false
    private var hasMouseMovedSinceOpen: Boolean = false
    private var initialPointerX: Double = Double.NaN
    private var initialPointerY: Double = Double.NaN
    private var combatToggleRect: CombatButtonRect? = null
    private var rememberToggleRect: CombatButtonRect? = null
    private var restoredLeftPressedByRadial: Boolean = false
    private var restoredRightPressedByRadial: Boolean = false

    @Volatile
    private var isTriggerKeyHeld: Boolean = computeInitialTriggerKeyHeld()

    private var radialCenterX: Float = 0f
    private var radialCenterY: Float = 0f
    private var innerRadius: Float = 30f
    private var outerRadius: Float = 100f

    private var satCenterX: Float = 0f
    private var satCenterY: Float = 0f
    private var satInnerRadius: Float = 20f
    private var satOuterRadius: Float = 66f

    private val hasSatellite: Boolean
        get() = satelliteSlices.isNotEmpty() && virtualKeyboard == null

    private fun computeInitialTriggerKeyHeld(): Boolean {
        if (conflictedKey.isUnknown) return false
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window == 0L || !mc.isWindowActive) return false
        return KeyConflictResolver.isInputKeyPhysicallyDown(
            window,
            KeyConflictResolver.bridge.toInputKey(conflictedKey)
        )
    }

    private fun totalSelectableCount(): Int =
        slices.size + if (hasSatellite) satelliteSlices.size else 0

    private fun resolveUnifiedSlice(unifiedIndex: Int): Pair<Boolean, RadialSlice>? {
        if (unifiedIndex in slices.indices) {
            return false to slices[unifiedIndex]
        }
        if (hasSatellite) {
            val satIdx = unifiedIndex - slices.size
            if (satIdx in satelliteSlices.indices) {
                return true to satelliteSlices[satIdx]
            }
        }
        return null
    }

    private fun computeSatelliteBindings(): List<KeyBindingSnapshot> {
        if (conflictedCustomModifier != null || isDefaultLookupMode || conflictedKey.isUnknown) {
            return emptyList()
        }
        return ConflictDetector.collectModifierChords(
            modifierKey = conflictedKey,
            allBindings = allBindingsSnapshot,
            isScreenOpen = parentScreen != null,
            includeIgnored = isForcedInspectMode
        )
    }

    override fun isPauseScreen(): Boolean = false

    fun getTriggerKeyCode(): KeyCode = conflictedKey

    fun getParentScreenOrNull(): Screen? = parentScreen

    fun canHandleHeldChord(): Boolean {
        return !isDefaultLookupMode &&
            !isForcedInspectMode &&
            conflictedCustomModifier == null &&
            virtualKeyboard == null &&
            contextMenu == null &&
            ignoredTriggersOverlay == null
    }

    fun markTriggerKeyReleased() {
        isTriggerKeyHeld = false
    }

    fun isTriggerKeyPhysicallyHeld(window: Long): Boolean {
        if (!isTriggerKeyHeld || conflictedKey.isUnknown) return false
        val inputKey = KeyConflictResolver.bridge.toInputKey(conflictedKey)
        val down = KeyConflictResolver.isInputKeyPhysicallyDown(window, inputKey)
        if (!down) {
            isTriggerKeyHeld = false
        }
        return down
    }

    fun hasExtraModifiersForRetrigger(modifiers: Int): Boolean {
        val relevantBits = modifiers and (
            GLFW.GLFW_MOD_SHIFT or
                GLFW.GLFW_MOD_CONTROL or
                GLFW.GLFW_MOD_ALT or
                GLFW.GLFW_MOD_SUPER
            )
        var expectedBits = when (conflictedModifier) {
            KeyModifierType.NONE -> 0
            KeyModifierType.SHIFT, KeyModifierType.RIGHT_SHIFT -> GLFW.GLFW_MOD_SHIFT
            KeyModifierType.CONTROL, KeyModifierType.RIGHT_CONTROL -> GLFW.GLFW_MOD_CONTROL
            KeyModifierType.ALT -> GLFW.GLFW_MOD_ALT
            KeyModifierType.RIGHT_ALT -> GLFW.GLFW_MOD_ALT or GLFW.GLFW_MOD_CONTROL
        }
        if (conflictedKey.type == KeyInputType.KEYBOARD) {
            expectedBits = expectedBits or when (conflictedKey.value) {
                GLFW.GLFW_KEY_LEFT_SHIFT, GLFW.GLFW_KEY_RIGHT_SHIFT -> GLFW.GLFW_MOD_SHIFT
                GLFW.GLFW_KEY_LEFT_CONTROL, GLFW.GLFW_KEY_RIGHT_CONTROL -> GLFW.GLFW_MOD_CONTROL
                GLFW.GLFW_KEY_LEFT_ALT -> GLFW.GLFW_MOD_ALT
                GLFW.GLFW_KEY_RIGHT_ALT -> GLFW.GLFW_MOD_ALT or GLFW.GLFW_MOD_CONTROL
                else -> 0
            }
        }
        return (relevantBits and expectedBits.inv()) != 0
    }

    fun isTriggeredByKey(glfwKey: Int, scanCode: Int): Boolean {
        if (conflictedKey.isUnknown) return false
        val inputKey = KeyConflictResolver.resolveKeyboardInputKey(glfwKey, scanCode)
        return isTriggeredByInputKey(inputKey)
    }

    fun isTriggeredByMouseTrigger(button: Int): Boolean {
        if (button < 3 || conflictedKey.isUnknown) return false
        return conflictedKey.type == KeyInputType.MOUSE && conflictedKey.value == button
    }

    fun isTriggeredByMouseButton(button: Int): Boolean {
        if (button < 0 || conflictedKey.isUnknown) return false
        return conflictedKey.type == KeyInputType.MOUSE && conflictedKey.value == button
    }

    private fun currentScaledMousePosition(): Pair<Double, Double> {
        val mc = Minecraft.getInstance()
        val win = mc.window
        val screenW = win.screenWidth.coerceAtLeast(1)
        val screenH = win.screenHeight.coerceAtLeast(1)
        val mx = mc.mouseHandler.xpos() * win.guiScaledWidth.toDouble() / screenW.toDouble()
        val my = mc.mouseHandler.ypos() * win.guiScaledHeight.toDouble() / screenH.toDouble()
        return mx to my
    }

    private fun isBlockingOverlayAt(mouseX: Double, mouseY: Double): Boolean {
        return contextMenu?.isMouseOver(mouseX, mouseY) == true ||
            ignoredTriggersOverlay?.isMouseOver(mouseX, mouseY) == true ||
            virtualKeyboard?.isMouseOver(mouseX, mouseY) == true ||
            combatToggleRect?.contains(mouseX, mouseY) == true ||
            rememberToggleRect?.contains(mouseX, mouseY) == true
    }

    private fun resolveExplicitRetriggerSelection(): Pair<Boolean, RadialSlice>? {
        val totalCount = totalSelectableCount()
        if (totalCount <= 0) return null

        val combatGrabbed = isCombatMouseGrabActive()
        if (combatGrabbed) {
            if (!hasScrolledInCombat && !hasRememberedPreselection) return null
            return resolveUnifiedSlice(combatSelectedIndex)
        }

        if (isCombatScrollActive() && hasScrolledInCombat) {
            return resolveUnifiedSlice(combatSelectedIndex)
        }

        if (hasMouseMovedSinceOpen) {
            val (mx, my) = currentScaledMousePosition()
            if (isBlockingOverlayAt(mx, my)) return null
            val liveMainIdx = if (slices.isEmpty()) {
                -1
            } else {
                RadialGeometry.hitTestSlice(
                    centerX = radialCenterX.toDouble(),
                    centerY = radialCenterY.toDouble(),
                    innerRadius = innerRadius.toDouble(),
                    outerRadius = outerRadius.toDouble(),
                    sliceCount = slices.size,
                    mouseX = mx,
                    mouseY = my
                )
            }
            if (liveMainIdx in slices.indices) {
                return false to slices[liveMainIdx]
            }
            if (hasSatellite) {
                val liveSatIdx = RadialGeometry.hitTestSlice(
                    centerX = satCenterX.toDouble(),
                    centerY = satCenterY.toDouble(),
                    innerRadius = satInnerRadius.toDouble(),
                    outerRadius = satOuterRadius.toDouble(),
                    sliceCount = satelliteSlices.size,
                    mouseX = mx,
                    mouseY = my
                )
                if (liveSatIdx in satelliteSlices.indices) {
                    return true to satelliteSlices[liveSatIdx]
                }
            }
            return null
        }

        if (!hasRememberedPreselection) return null
        val targetMainIdx = RememberChoiceTracker.resolveRetriggerSliceIndex(
            rememberChoiceEnabled = bridge.isRememberChoice(),
            rememberedIndex = bridge.getRememberedSliceIndex(conflictedKey, slices.size),
            explicitlyHighlightedIndex = lastRenderedMainHoverIndex.takeIf { hasExplicitSelection && it in slices.indices },
            sliceCount = slices.size
        ) ?: return null
        return false to slices[targetMainIdx]
    }

    fun tryHandleSameKeyRetrigger(): Boolean {
        KeyConflictResolver.markKeyTriggeredCooldownAndSuppressRepeat(conflictedKey)
        if (isDefaultLookupMode || isForcedInspectMode || totalSelectableCount() <= 0) {
            onClose()
            return false
        }
        val selected = resolveExplicitRetriggerSelection()
        if (selected == null) {
            hasExplicitSelection = false
            onClose()
            return false
        }
        val (isSat, targetSlice) = selected
        if (isSat) {
            confirmSatelliteSelection(
                slice = targetSlice,
                forceSinglePulse = false,
                holdPhysicalKeyOverride = conflictedKey
            )
        } else {
            confirmSelection(targetSlice, forceSinglePulse = false)
        }
        return true
    }

    fun isTriggeredByInputKey(inputKey: InputConstants.Key): Boolean {
        if (conflictedKey.isUnknown || inputKey == InputConstants.UNKNOWN) return false
        return inputKey == KeyConflictResolver.bridge.toInputKey(conflictedKey)
    }

    fun isTriggeredByMapping(mapping: KeyMapping): Boolean {
        if (conflictedKey.isUnknown || mapping.isUnbound) return false
        return isTriggeredByInputKey(mapping.key)
    }

    private fun detectCurrentlyPressedMouseButtons(): Set<Int> {
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window == 0L || !mc.isWindowActive) return emptySet()
        val held = LinkedHashSet<Int>()
        for (button in GLFW.GLFW_MOUSE_BUTTON_1..GLFW.GLFW_MOUSE_BUTTON_8) {
            if (GLFW.glfwGetMouseButton(window, button) == GLFW.GLFW_PRESS) {
                held.add(button)
            }
        }
        return held
    }

    fun onRawMouseButtonPress(button: Int) {
        mouseHoldTracker.onRawPress(button)
    }

    fun isUiConsumedMouseButton(button: Int): Boolean {
        return mouseHoldTracker.isUiConsumedButton(button)
    }

    fun consumeUiConsumedMouseRelease(button: Int): Boolean {
        val consumed = mouseHoldTracker.consumeUiConsumedRelease(button)
        if (consumed) {
            val accessor = Minecraft.getInstance().mouseHandler as? MouseHandlerAccessor
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                restoredLeftPressedByRadial = false
                accessor?.`easykeybind$setLeftPressed`(false)
            } else if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                restoredRightPressedByRadial = false
                accessor?.`easykeybind$setRightPressed`(false)
            }
        }
        return consumed
    }

    fun handlePreHeldMouseRelease(button: Int): Boolean {
        val wasPreHeld = mouseHoldTracker.onRawRelease(button)
        if (wasPreHeld) {
            val accessor = Minecraft.getInstance().mouseHandler as? MouseHandlerAccessor
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                restoredLeftPressedByRadial = false
                accessor?.`easykeybind$setLeftPressed`(false)
            } else if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                restoredRightPressedByRadial = false
                accessor?.`easykeybind$setRightPressed`(false)
            }
            KeyConflictResolver.clearKeyMappingDownState(InputConstants.Type.MOUSE.getOrCreate(button))
        }
        return wasPreHeld
    }

    fun restorePreHeldMouseHandlerButtons() {
        val mc = Minecraft.getInstance()
        val accessor = mc.mouseHandler as? MouseHandlerAccessor ?: return
        if (parentScreen != null) return
        val window = mc.window?.window ?: 0L
        val active = window != 0L && mc.isWindowActive
        val excludedTrigger = conflictedKey.takeIf { it.type == KeyInputType.MOUSE }?.value

        val shouldHoldLeft = active &&
            excludedTrigger != GLFW.GLFW_MOUSE_BUTTON_LEFT &&
            !mouseHoldTracker.isUiConsumedButton(GLFW.GLFW_MOUSE_BUTTON_LEFT) &&
            mouseHoldTracker.isPreHeld(GLFW.GLFW_MOUSE_BUTTON_LEFT) &&
            GLFW.glfwGetMouseButton(window, GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS

        if (shouldHoldLeft) {
            accessor.`easykeybind$setLeftPressed`(true)
            restoredLeftPressedByRadial = true
        } else if (restoredLeftPressedByRadial) {
            accessor.`easykeybind$setLeftPressed`(false)
            restoredLeftPressedByRadial = false
        }

        val shouldHoldRight = active &&
            excludedTrigger != GLFW.GLFW_MOUSE_BUTTON_RIGHT &&
            !mouseHoldTracker.isUiConsumedButton(GLFW.GLFW_MOUSE_BUTTON_RIGHT) &&
            mouseHoldTracker.isPreHeld(GLFW.GLFW_MOUSE_BUTTON_RIGHT) &&
            GLFW.glfwGetMouseButton(window, GLFW.GLFW_MOUSE_BUTTON_RIGHT) == GLFW.GLFW_PRESS

        if (shouldHoldRight) {
            accessor.`easykeybind$setRightPressed`(true)
            restoredRightPressedByRadial = true
        } else if (restoredRightPressedByRadial) {
            accessor.`easykeybind$setRightPressed`(false)
            restoredRightPressedByRadial = false
        }
    }

    fun shouldPreserveHeldMouseButton(inputKey: InputConstants.Key): Boolean {
        if (inputKey.type != InputConstants.Type.MOUSE) return false
        if (isTriggeredByInputKey(inputKey)) return false
        val button = inputKey.value
        if (mouseHoldTracker.isUiConsumedButton(button)) return false
        val isTrackedPreHeld = mouseHoldTracker.isPreHeld(button)
        val isActiveFreeLookGameplay = parentScreen == null &&
            isCombatMouseGrabActive() &&
            button in KeyConflictResolver.getGameplayMouseButtons()
        if (!isTrackedPreHeld && !isActiveFreeLookGameplay) return false
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window == 0L || !mc.isWindowActive ||
            GLFW.glfwGetMouseButton(window, button) != GLFW.GLFW_PRESS
        ) {
            mouseHoldTracker.onRawRelease(button)
            return false
        }
        return true
    }

    fun shouldPreserveHeldMouseMapping(mapping: KeyMapping): Boolean {
        if (mapping.isUnbound || isTriggeredByMapping(mapping)) return false
        if (!shouldPreserveHeldMouseButton(mapping.key)) return false
        if (SimulatedKeyDispatcher.isSuppressedConflicting(mapping)) return false
        if (!RightAltRegistry.isModifierAndChordSatisfied(mapping)) return false
        if (RightAltRegistry.isSuppressedByActiveChordOrRightSide(mapping)) return false
        if (mapping.keyModifier != net.neoforged.neoforge.client.settings.KeyModifier.NONE &&
            !mapping.keyModifier.isActive(net.neoforged.neoforge.client.settings.KeyConflictContext.UNIVERSAL)
        ) {
            return false
        }
        if (!RightAltRegistry.isCompatibleWithScreen(mapping, parentScreen)) {
            return false
        }
        return true
    }

    fun restorePreHeldMouseMappings() {
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window == 0L || !mc.isWindowActive) {
            mouseHoldTracker.pruneReleasedButtons(emptySet())
            restorePreHeldMouseHandlerButtons()
            return
        }
        val physicallyDown = detectCurrentlyPressedMouseButtons()
        mouseHoldTracker.pruneReleasedButtons(physicallyDown)
        restorePreHeldMouseHandlerButtons()
        val excludedTrigger = conflictedKey.takeIf { it.type == KeyInputType.MOUSE }?.value
        val buttonsToRestore = LinkedHashSet<Int>()
        buttonsToRestore.addAll(mouseHoldTracker.getPreservedButtonsOnClose(physicallyDown, excludedTrigger))
        if (isCombatMouseGrabActive()) {
            for (btn in KeyConflictResolver.getGameplayMouseButtons()) {
                if (btn in physicallyDown && btn != excludedTrigger && !mouseHoldTracker.isUiConsumedButton(btn)) {
                    buttonsToRestore.add(btn)
                }
            }
        }
        if (buttonsToRestore.isNotEmpty()) {
            KeyConflictResolver.restoreHeldMouseButtons(buttonsToRestore, allowWhenScreenOpen = true)
        }
    }

    fun syncMaskedGameplayMouseMappings() {
        if (parentScreen != null) return
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window == 0L || !mc.isWindowActive || mc.overlay != null) {
            mouseHoldTracker.pruneReleasedButtons(emptySet())
            restorePreHeldMouseHandlerButtons()
            return
        }
        val physicallyDown = detectCurrentlyPressedMouseButtons()
        mouseHoldTracker.pruneReleasedButtons(physicallyDown)
        restorePreHeldMouseHandlerButtons()

        val excludedTrigger = conflictedKey.takeIf { it.type == KeyInputType.MOUSE }?.value
        val activeButtons = LinkedHashSet<Int>()
        activeButtons.addAll(mouseHoldTracker.getPreservedButtonsOnClose(physicallyDown, excludedTrigger))
        if (isCombatMouseGrabActive()) {
            for (btn in KeyConflictResolver.getGameplayMouseButtons()) {
                if (btn in physicallyDown && btn != excludedTrigger && !mouseHoldTracker.isUiConsumedButton(btn)) {
                    activeButtons.add(btn)
                }
            }
            if (GLFW.GLFW_MOUSE_BUTTON_LEFT in physicallyDown &&
                excludedTrigger != GLFW.GLFW_MOUSE_BUTTON_LEFT &&
                !mouseHoldTracker.isUiConsumedButton(GLFW.GLFW_MOUSE_BUTTON_LEFT)
            ) {
                activeButtons.add(GLFW.GLFW_MOUSE_BUTTON_LEFT)
            }
            if (GLFW.GLFW_MOUSE_BUTTON_RIGHT in physicallyDown &&
                excludedTrigger != GLFW.GLFW_MOUSE_BUTTON_RIGHT &&
                !mouseHoldTracker.isUiConsumedButton(GLFW.GLFW_MOUSE_BUTTON_RIGHT)
            ) {
                activeButtons.add(GLFW.GLFW_MOUSE_BUTTON_RIGHT)
            }
        }

        for (btn in activeButtons) {
            KeyConflictResolver.applyCombatGameplayMouseState(
                inputKey = InputConstants.Type.MOUSE.getOrCreate(btn),
                pressed = true,
                incrementClick = false
            )
        }
    }

    fun wasMousePressedInGuiAfterOpen(button: Int): Boolean {
        return mouseHoldTracker.hasPressedAfterOpen(button)
    }

    fun isCombatMouseGrabActive(): Boolean {
        return bridge.isCombatScrollMode() &&
            parentScreen == null &&
            contextMenu == null &&
            ignoredTriggersOverlay == null &&
            virtualKeyboard == null
    }

    fun isCombatGameplayInputActive(): Boolean = isCombatMouseGrabActive()

    fun isCombatGameplayMouseButton(button: Int): Boolean {
        if (!isCombatMouseGrabActive() || button < 0) return false
        if (mouseHoldTracker.isUiConsumedButton(button)) return false
        return button == GLFW.GLFW_MOUSE_BUTTON_LEFT ||
            button == GLFW.GLFW_MOUSE_BUTTON_RIGHT ||
            button in KeyConflictResolver.getGameplayMouseButtons()
    }

    fun isCombatGameplayMouseKey(inputKey: InputConstants.Key): Boolean {
        return inputKey.type == InputConstants.Type.MOUSE && isCombatGameplayMouseButton(inputKey.value)
    }

    fun isAttackActionPhysicallyDown(): Boolean {
        if (parentScreen != null) return false
        val mc = Minecraft.getInstance()
        val key = mc.options.keyAttack.key
        if (key.type != InputConstants.Type.MOUSE || key.value < 0) return false
        if (!isCombatMouseGrabActive() && !mouseHoldTracker.isPreHeld(key.value)) return false
        if (isTriggeredByInputKey(key)) return false
        if (mouseHoldTracker.isUiConsumedButton(key.value)) return false
        val window = mc.window?.window ?: 0L
        return window != 0L && mc.isWindowActive &&
            GLFW.glfwGetMouseButton(window, key.value) == GLFW.GLFW_PRESS
    }

    fun isUseActionPhysicallyDown(): Boolean {
        if (parentScreen != null) return false
        val mc = Minecraft.getInstance()
        val key = mc.options.keyUse.key
        if (key.type != InputConstants.Type.MOUSE || key.value < 0) return false
        if (!isCombatMouseGrabActive() && !mouseHoldTracker.isPreHeld(key.value)) return false
        if (isTriggeredByInputKey(key)) return false
        if (mouseHoldTracker.isUiConsumedButton(key.value)) return false
        val window = mc.window?.window ?: 0L
        return window != 0L && mc.isWindowActive &&
            GLFW.glfwGetMouseButton(window, key.value) == GLFW.GLFW_PRESS
    }

    fun shouldAllowContinuousUseInFreeCursor(useMapping: KeyMapping): Boolean {
        return parentScreen == null && shouldPreserveHeldMouseMapping(useMapping)
    }

    fun hasAnyPhysicallyHeldPreHeldButton(): Boolean {
        val snapshot = mouseHoldTracker.getPreHeldSnapshot()
        if (snapshot.isEmpty()) return false
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window == 0L || !mc.isWindowActive) return false
        val excludedTrigger = conflictedKey.takeIf { it.type == KeyInputType.MOUSE }?.value
        for (button in snapshot) {
            if (button == excludedTrigger) continue
            if (mouseHoldTracker.isUiConsumedButton(button)) continue
            if (GLFW.glfwGetMouseButton(window, button) == GLFW.GLFW_PRESS) {
                return true
            }
        }
        return false
    }

    fun shouldMaskScreenForGameplayTick(): Boolean {
        if (parentScreen != null) return false
        val mc = Minecraft.getInstance()
        if (mc.overlay != null) return false
        if (isCombatMouseGrabActive()) return true
        return hasAnyPhysicallyHeldPreHeldButton()
    }

    fun isContextMenuOpenInCombatMode(): Boolean {
        return bridge.isCombatScrollMode() &&
            parentScreen == null &&
            contextMenu != null &&
            ignoredTriggersOverlay == null &&
            virtualKeyboard == null
    }

    fun openContextMenuForActiveCombatSlice(): Boolean {
        if (!isCombatMouseGrabActive()) return false
        val chosenPair = resolveUnifiedSlice(combatSelectedIndex) ?: return false
        val (isSat, chosen) = chosenPair
        val anchorX = ((if (isSat) satCenterX else radialCenterX) + 16).toInt()
        val anchorY = ((if (isSat) satCenterY else radialCenterY) - 20).toInt()
        openContextMenuForSlice(chosen, anchorX, anchorY)
        return true
    }

    fun closeContextMenuFromShortcut(): Boolean {
        if (contextMenu == null) return false
        contextMenu = null
        syncMouseGrabState()
        return true
    }

    fun isCombatScrollActive(): Boolean {
        return bridge.isCombatScrollMode() &&
            contextMenu == null &&
            ignoredTriggersOverlay == null &&
            virtualKeyboard == null &&
            totalSelectableCount() > 0
    }

    fun handleCombatScroll(yOffset: Double): Boolean {
        if (!isCombatScrollActive()) return false
        if (yOffset == 0.0) return true
        val satCount = if (hasSatellite) satelliteSlices.size else 0
        val totalCount = slices.size + satCount
        if (totalCount <= 0) return true
        combatSelectedIndex = if (!hasScrolledInCombat && !hasRememberedPreselection) {
            if (yOffset < 0.0) 0 else totalCount - 1
        } else {
            RadialGeometry.stepUnifiedIndex(
                currentIndex = combatSelectedIndex,
                scrollYOffset = yOffset,
                mainCount = slices.size,
                satelliteCount = satCount
            )
        }
        hasScrolledInCombat = true
        hasExplicitSelection = true
        return true
    }

    fun onTriggerKeyReleased(glfwKey: Int, scanCode: Int): Boolean {
        if (!isTriggeredByKey(glfwKey, scanCode)) return false
        markTriggerKeyReleased()
        if (!isCombatMouseGrabActive() || totalSelectableCount() == 0) return false
        val heldMs = System.currentTimeMillis() - openTimestampMs
        if (heldMs >= 220L && hasScrolledInCombat) {
            val (isSat, targetSlice) = resolveUnifiedSlice(combatSelectedIndex) ?: return false
            if (isSat) {
                confirmSatelliteSelection(targetSlice)
            } else {
                confirmSelection(targetSlice)
            }
            return true
        }
        return false
    }

    override fun init() {
        super.init()
        allBindingsSnapshot = bridge.snapshotAllBindings()
        satelliteBindings = computeSatelliteBindings()
        satelliteSlices = RadialGeometry.buildSlices(satelliteBindings)
        if (totalSelectableCount() > 0) {
            combatSelectedIndex = combatSelectedIndex.coerceIn(0, totalSelectableCount() - 1)
        } else {
            combatSelectedIndex = 0
        }
        recomputeLayout()
        syncMouseGrabState()
        restorePreHeldMouseMappings()
    }

    private fun syncMouseGrabState() {
        val mc = Minecraft.getInstance()
        if (isCombatMouseGrabActive()) {
            (mc.mouseHandler as? CombatMouseAccess)?.`easykeybind$ensureGrabbedForCombatRadial`()
        } else {
            mc.mouseHandler.releaseMouse()
        }
    }

    private fun recomputeLayout() {
        val keyboard = virtualKeyboard

        if (keyboard != null) {
            val gap = if (width < 520) 8 else 14
            val maxRadialR = min(94f, min(width * 0.165f, height * 0.25f)).coerceAtLeast(52f)
            outerRadius = maxRadialR
            innerRadius = (outerRadius * 0.34f).coerceIn(20f, 34f)
            val topReserve = if (height < 300) 62f else 76f
            val centerY = max(height * 0.56f, topReserve + outerRadius).coerceAtMost(height - outerRadius - 20f)

            val availKbWidth = (width - (outerRadius * 2).toInt() - gap - 16).coerceIn(240, 560)
            val totalBlockWidth = (outerRadius * 2).toInt() + gap + availKbWidth
            val blockStartX = max(6, (width - totalBlockWidth) / 2)
            radialCenterX = (blockStartX + outerRadius).coerceAtLeast(outerRadius + 6f)
            radialCenterY = centerY

            val kbX = (radialCenterX + outerRadius + gap).toInt().coerceAtMost(width - availKbWidth - 6)
            val maxKbHeight = (height - 14).coerceAtLeast(130)
            keyboard.layout(kbX, 0, availKbWidth, font, maxKbHeight)
            val kbY = (centerY.toInt() - keyboard.height / 2).coerceIn(6, (height - keyboard.height - 6).coerceAtLeast(6))
            keyboard.layout(kbX, kbY, availKbWidth, font, maxKbHeight)
        } else if (satelliteSlices.isNotEmpty()) {
            val topReserve = if (height < 310) 48f else 60f
            val availVerticalR = (height - (if (height < 310) 80f else 98f)) * 0.44f
            val availHorizR = if (width < 520) width * 0.175f else width * 0.20f
            outerRadius = min(104f, min(availVerticalR, availHorizR)).coerceIn(52f, 104f)
            innerRadius = (outerRadius * 0.34f).coerceIn(19f, 36f)
            val centerY = max(height * 0.55f, topReserve + outerRadius).coerceAtMost(height - outerRadius - 20f)
            radialCenterY = centerY

            val rightEdgeReserve = 10f
            val topRightPillsBottom = if (width < 760) 48f else 30f
            val satGap = if (width < 540) 14f else 22f
            val maxSatRByHeight = ((height - max(topRightPillsBottom + 24f, 46f) - 16f) * 0.5f)
                .coerceAtMost(outerRadius * 0.76f)
            val desiredSatR = (outerRadius * 0.72f).coerceIn(36f, 76f)
                .coerceAtMost(maxSatRByHeight.coerceAtLeast(34f))
            val maxSatHoriz = ((width - rightEdgeReserve - satGap - (outerRadius * 2f + 12f)) * 0.5f)
                .coerceAtLeast(32f)
            satOuterRadius = min(desiredSatR, maxSatHoriz).coerceIn(34f, 76f)
            satInnerRadius = (satOuterRadius * 0.32f).coerceIn(13f, 25f)

            val neededRightSpan = outerRadius + satGap + satOuterRadius * 2f + rightEdgeReserve
            val centeredMainX = width * 0.5f
            radialCenterX = if (centeredMainX + neededRightSpan <= width) {
                centeredMainX
            } else {
                (width - neededRightSpan).coerceAtLeast(outerRadius + 10f)
            }
            satCenterX = (radialCenterX + outerRadius + satGap + satOuterRadius)
                .coerceAtMost(width - satOuterRadius - 8f)
            val satMinCenterY = topRightPillsBottom + 24f + satOuterRadius
            val satMaxCenterY = height - satOuterRadius - 14f
            satCenterY = radialCenterY.coerceIn(satMinCenterY, max(satMinCenterY, satMaxCenterY))
        } else {
            val topReserve = if (height < 310) 48f else 60f
            val availVerticalR = (height - (if (height < 310) 80f else 98f)) * 0.44f
            val availHorizR = width * 0.20f
            val maxRadialRadius = min(104f, min(availVerticalR, availHorizR)).coerceIn(54f, 104f)
            outerRadius = maxRadialRadius
            innerRadius = (outerRadius * 0.34f).coerceIn(20f, 36f)
            val centerY = max(height * 0.55f, topReserve + outerRadius).coerceAtMost(height - outerRadius - 20f)
            radialCenterX = width * 0.5f
            radialCenterY = centerY
        }
    }

    override fun renderBackground(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        val parent = parentScreen
        if (parent != null) {
            guiGraphics.flush()
            guiGraphics.pose().pushPose()
            parent.render(guiGraphics, -1, -1, partialTick)
            guiGraphics.pose().popPose()
            guiGraphics.flush()
            RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX)
            this.renderBlurredBackground(partialTick)
            guiGraphics.fill(0, 0, width, height, 0x6C080B12)
        } else {
            guiGraphics.fill(0, 0, width, height, 0x36080B12)
        }
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)

        val elapsed = (System.currentTimeMillis() - openTimestampMs).coerceIn(0L, 140L)
        val rawT = elapsed / 140f
        val animScale = 0.86f + 0.14f * (1f - (1f - rawT) * (1f - rawT))

        val curInner = innerRadius * animScale
        val curOuter = outerRadius * animScale
        val curSatInner = satInnerRadius * animScale
        val curSatOuter = satOuterRadius * animScale
        val satActive = hasSatellite

        val combatGrabbed = isCombatMouseGrabActive()
        val blockingOverlayHovered =
            contextMenu?.isMouseOver(mouseX.toDouble(), mouseY.toDouble()) == true ||
                ignoredTriggersOverlay?.isMouseOver(mouseX.toDouble(), mouseY.toDouble()) == true ||
                virtualKeyboard?.isMouseOver(mouseX.toDouble(), mouseY.toDouble()) == true ||
                combatToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true ||
                rememberToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true

        val mouseHoverAllowed = hasMouseMovedSinceOpen || hasRememberedPreselection
        val mouseHoverMainIndex = when {
            slices.isEmpty() -> -1
            combatGrabbed || blockingOverlayHovered || !mouseHoverAllowed -> -1
            else -> RadialGeometry.hitTestSlice(
                centerX = radialCenterX.toDouble(),
                centerY = radialCenterY.toDouble(),
                innerRadius = curInner.toDouble(),
                outerRadius = curOuter.toDouble(),
                sliceCount = slices.size,
                mouseX = mouseX.toDouble(),
                mouseY = mouseY.toDouble()
            )
        }

        val mouseHoverSatIndex = when {
            !satActive -> -1
            combatGrabbed || blockingOverlayHovered || !mouseHoverAllowed -> -1
            else -> RadialGeometry.hitTestSlice(
                centerX = satCenterX.toDouble(),
                centerY = satCenterY.toDouble(),
                innerRadius = curSatInner.toDouble(),
                outerRadius = curSatOuter.toDouble(),
                sliceCount = satelliteSlices.size,
                mouseX = mouseX.toDouble(),
                mouseY = mouseY.toDouble()
            )
        }

        val totalCount = totalSelectableCount()
        val usePreselectedInNormalMode =
            totalCount > 0 &&
                !combatGrabbed &&
                !blockingOverlayHovered &&
                ((isCombatScrollActive() && hasScrolledInCombat) ||
                    (!hasMouseMovedSinceOpen && hasRememberedPreselection && mouseHoverSatIndex < 0))

        var hoveredIndex = -1
        var hoveredSatelliteIndex = -1
        if (combatGrabbed) {
            if (hasScrolledInCombat || hasRememberedPreselection) {
                val resolved = resolveUnifiedSlice(combatSelectedIndex)
                if (resolved != null) {
                    if (resolved.first) {
                        hoveredSatelliteIndex = resolved.second.index
                    } else {
                        hoveredIndex = resolved.second.index
                    }
                }
            }
        } else if (usePreselectedInNormalMode) {
            val resolved = resolveUnifiedSlice(combatSelectedIndex)
            if (resolved != null) {
                if (resolved.first) {
                    hoveredSatelliteIndex = resolved.second.index
                } else {
                    hoveredIndex = resolved.second.index
                }
            }
        } else if (!blockingOverlayHovered) {
            hoveredIndex = mouseHoverMainIndex
            hoveredSatelliteIndex = if (hoveredIndex >= 0) -1 else mouseHoverSatIndex
        }
        lastRenderedMainHoverIndex = hoveredIndex
        lastRenderedSatHoverIndex = hoveredSatelliteIndex
        hasExplicitSelection = (hoveredIndex in slices.indices) || (satActive && hoveredSatelliteIndex in satelliteSlices.indices)

        val freeLookEnabled = bridge.isCombatScrollMode()

        // 1. Layer 1: Soft outer drop shadow + Slices (or empty ring when forced open on an unbound key)
        RadialRenderUtils.drawRadialDropShadow(
            guiGraphics = guiGraphics,
            centerX = radialCenterX,
            centerY = radialCenterY,
            outerRadius = curOuter
        )

        if (slices.isEmpty()) {
            RadialRenderUtils.drawSmoothAnnularSector(
                guiGraphics = guiGraphics,
                centerX = radialCenterX,
                centerY = radialCenterY,
                innerRadius = curInner,
                outerRadius = curOuter,
                startAngleRad = 0.0,
                endAngleRad = PI * 2.0,
                argbColor = 0xAA101725.toInt()
            )
        } else {
            for (slice in slices) {
                val isHovered = slice.index == hoveredIndex
                val isIgnored = slice.binding.isIgnored
                val sliceOuter = if (isHovered) curOuter + 4f else curOuter
                val fillColor = when {
                    isIgnored && isHovered -> 0xD44A3216.toInt()
                    isIgnored -> 0xC4221B14.toInt()
                    isHovered -> 0xD41E3A5F.toInt()
                    else -> 0xC4101725.toInt()
                }

                RadialRenderUtils.drawSmoothAnnularSector(
                    guiGraphics = guiGraphics,
                    centerX = radialCenterX,
                    centerY = radialCenterY,
                    innerRadius = curInner,
                    outerRadius = sliceOuter,
                    startAngleRad = slice.startAngleRad,
                    endAngleRad = slice.endAngleRad,
                    argbColor = fillColor
                )

                if (isHovered) {
                    RadialRenderUtils.drawSmoothArcRing(
                        guiGraphics = guiGraphics,
                        centerX = radialCenterX,
                        centerY = radialCenterY,
                        radius = sliceOuter,
                        coreThickness = 2.0f,
                        startAngleRad = slice.startAngleRad,
                        endAngleRad = slice.endAngleRad,
                        argbColor = if (isIgnored) 0xFFF59E0B.toInt() else 0xFF38BDF8.toInt()
                    )
                }
            }
        }

        // 2. Layer 2: Dividers strictly between curInner and curOuter
        if (slices.size > 1) {
            for (slice in slices) {
                RadialRenderUtils.drawSmoothRadialLine(
                    guiGraphics = guiGraphics,
                    centerX = radialCenterX,
                    centerY = radialCenterY,
                    innerRadius = curInner,
                    outerRadius = curOuter,
                    angleRad = slice.startAngleRad,
                    coreThickness = 1.1f,
                    argbColor = 0xBB334155.toInt()
                )
            }
        }

        // 3. Layer 3: Outer ring & Center Hub ring overlay (mode-aware accent: Cyan standard vs Orange Free Look)
        RadialRenderUtils.drawSmoothArcRing(
            guiGraphics = guiGraphics,
            centerX = radialCenterX,
            centerY = radialCenterY,
            radius = curOuter,
            coreThickness = 1.5f,
            startAngleRad = 0.0,
            endAngleRad = PI * 2.0,
            argbColor = 0xAA64748B.toInt()
        )

        RadialRenderUtils.drawSmoothCircle(
            guiGraphics = guiGraphics,
            centerX = radialCenterX,
            centerY = radialCenterY,
            radius = curInner,
            argbColor = if (freeLookEnabled) 0xF21B110A.toInt() else 0xF20D2342.toInt()
        )
        RadialRenderUtils.drawSmoothArcRing(
            guiGraphics = guiGraphics,
            centerX = radialCenterX,
            centerY = radialCenterY,
            radius = curInner,
            coreThickness = 1.7f,
            startAngleRad = 0.0,
            endAngleRad = PI * 2.0,
            argbColor = if (freeLookEnabled) 0xEEFB923C.toInt() else 0xEE38BDF8.toInt()
        )

        // Smooth pointer indicator arc right inside the center hub edge
        if (hoveredIndex >= 0) {
            val pointerAngle = if (combatGrabbed || usePreselectedInNormalMode) {
                slices[hoveredIndex].midAngleRad
            } else {
                val dx = (mouseX - radialCenterX).toDouble()
                val dy = (mouseY - radialCenterY).toDouble()
                if (hypot(dx, dy) >= curInner * 0.45) atan2(dy, dx) else null
            }
            if (pointerAngle != null) {
                RadialRenderUtils.drawSmoothArcRing(
                    guiGraphics = guiGraphics,
                    centerX = radialCenterX,
                    centerY = radialCenterY,
                    radius = curInner - 3.2f,
                    coreThickness = 2.0f,
                    startAngleRad = pointerAngle - 0.36,
                    endAngleRad = pointerAngle + 0.36,
                    argbColor = if (freeLookEnabled || combatGrabbed) 0xFFFDBA74.toInt() else 0xFF7DD3FC.toInt()
                )
            }
        }

        // 4. Layer 4: Slice icons, 2-line wrapped full labels (0.8f scale), [Ignored] tag & Center Keycap/Mouse
        if (slices.isEmpty()) {
            val emptyMsg = Component.translatable("easykeybind.radial.empty_forced").string
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics = guiGraphics,
                font = font,
                text = emptyMsg,
                centerX = radialCenterX,
                centerY = radialCenterY + (curInner + curOuter) * 0.5f,
                scale = 0.85f,
                color = 0xFF94A3B8.toInt(),
                shadow = true
            )
        } else {
            val labelRadius = (curInner + curOuter) * 0.50
            val ignoredTag = Component.translatable("easykeybind.tag.ignored").string
            val usefulBandW = (curOuter - curInner - 16f)
                .coerceAtLeast((curOuter - curInner) * 0.68f)
                .coerceAtLeast(24f)
            val angularChord = if (slices.size <= 1) {
                usefulBandW
            } else {
                (2.0 * labelRadius * sin(PI / slices.size)).toFloat() * 0.80f
            }
            val targetScreenW = min(usefulBandW, angularChord).coerceAtLeast(24f)
            val baseScale = 0.80f
            val maxWrapUnscaled = (targetScreenW / baseScale).roundToInt().coerceAtLeast(42)

            for (slice in slices) {
                val isHovered = slice.index == hoveredIndex
                val isIgnored = slice.binding.isIgnored
                val (lx, ly) = RadialGeometry.pointOnCircle(
                    radialCenterX.toDouble(),
                    radialCenterY.toDouble(),
                    labelRadius,
                    slice.midAngleRad
                )

                val fullTitle = Component.translatable(slice.binding.id).string
                val lines = RadialRenderUtils.wrapTwoLines(font, fullTitle, maxWrapUnscaled)
                val maxLineW = lines.maxOfOrNull { font.width(it) }?.coerceAtLeast(1) ?: 1
                val textScale = min(baseScale, targetScreenW / maxLineW.toFloat()).coerceAtLeast(0.48f)

                val icon = ModIconCache.getIcon(slice.binding.modId)
                val maxIconSize = ((curOuter - curInner) * 0.34f).toInt().coerceIn(11, 22)
                val iconOffsetY = when {
                    lines.size >= 2 && isIgnored -> 11.5f
                    lines.size >= 2 -> 9.5f
                    isIgnored -> 8.5f
                    else -> 6.5f
                }
                RadialRenderUtils.drawInscribedModIcon(
                    guiGraphics = guiGraphics,
                    icon = icon,
                    centerX = lx.toInt(),
                    centerY = (ly - iconOffsetY).toInt(),
                    maxBoxW = maxIconSize,
                    maxBoxH = maxIconSize,
                    alpha = when {
                        isIgnored -> if (isHovered) 0.78f else 0.48f
                        isHovered -> 0.98f
                        else -> 0.82f
                    }
                )

                val textColor = when {
                    isIgnored -> if (isHovered) 0xFFFDE68A.toInt() else 0xFFCBD5E1.toInt()
                    isHovered -> 0xFFFFFFFF.toInt()
                    else -> 0xFFE2E8F0.toInt()
                }
                if (lines.size == 1) {
                    RadialRenderUtils.drawScaledCenteredText(
                        guiGraphics = guiGraphics,
                        font = font,
                        text = lines[0],
                        centerX = lx.toFloat(),
                        centerY = (ly + if (isIgnored) 5.5f else 7.5f).toFloat(),
                        scale = textScale,
                        color = textColor,
                        shadow = true
                    )
                } else if (lines.size >= 2) {
                    val firstLineY = (ly + if (isIgnored) 2f else 4f).toFloat()
                    val lineStep = (font.lineHeight * textScale + 0.8f).coerceIn(6.2f, 8.2f)
                    RadialRenderUtils.drawScaledCenteredText(
                        guiGraphics = guiGraphics,
                        font = font,
                        text = lines[0],
                        centerX = lx.toFloat(),
                        centerY = firstLineY,
                        scale = textScale,
                        color = textColor,
                        shadow = true
                    )
                    RadialRenderUtils.drawScaledCenteredText(
                        guiGraphics = guiGraphics,
                        font = font,
                        text = lines[1],
                        centerX = lx.toFloat(),
                        centerY = firstLineY + lineStep,
                        scale = textScale,
                        color = textColor,
                        shadow = true
                    )
                }

                if (isIgnored) {
                    val tagY = if (lines.size >= 2) (ly + 17.5f).toFloat() else (ly + 14.5f).toFloat()
                    RadialRenderUtils.drawScaledCenteredText(
                        guiGraphics = guiGraphics,
                        font = font,
                        text = ignoredTag,
                        centerX = lx.toFloat(),
                        centerY = tagY,
                        scale = 0.60f,
                        color = 0xFFFBBF24.toInt(),
                        shadow = true
                    )
                }
            }
        }

        // Center Hub: Stylized vector Mouse Icon when key is a mouse button, else 3D physical keycap badge
        renderCenterHubKey(guiGraphics, curInner, freeLookEnabled)

        // 5. Right-Side Modifier Chords Satellite (when active key is also used as custom modifier)
        if (satActive) {
            renderModifierSatellite(
                guiGraphics = guiGraphics,
                mouseX = mouseX,
                mouseY = mouseY,
                curOuter = curOuter,
                curSatInner = curSatInner,
                curSatOuter = curSatOuter,
                hoveredSatelliteIndex = hoveredSatelliteIndex,
                combatGrabbed = combatGrabbed,
                freeLookEnabled = freeLookEnabled,
                usePreselectedInNormalMode = usePreselectedInNormalMode
            )
        }

        // Top-Center Compact Pill + Left-Side Description Panel when hovering a main or satellite slice
        val inspectedBinding = slices.getOrNull(hoveredIndex)?.binding
            ?: (if (satActive) satelliteSlices.getOrNull(hoveredSatelliteIndex)?.binding else null)
            ?: contextMenu?.binding
        val topBounds = if (inspectedBinding != null) {
            renderTopHoverInfoCard(guiGraphics, inspectedBinding, freeLookEnabled)
        } else {
            null
        }
        if (inspectedBinding != null && virtualKeyboard == null && topBounds != null) {
            renderLeftDescriptionPanel(guiGraphics, inspectedBinding, curOuter, topBounds, freeLookEnabled)
        }

        // Top-right discrete Free Look & Remember Choice toggle pills
        renderTopRightToggleButtons(
            guiGraphics = guiGraphics,
            mouseX = mouseX,
            mouseY = mouseY,
            combatGrabbed = combatGrabbed,
            topCardRight = topBounds?.let { it.x + it.width }
        )

        // Bottom hint
        val triggerHintLabel = formatTriggerKeyHintLabel()
        val hintText = if (combatGrabbed) {
            Component.translatable(
                "easykeybind.screen.radial.hint_combat",
                triggerHintLabel,
                KeyConflictResolver.getModShortcutDisplayLabel()
            ).string
        } else if (isForcedInspectMode) {
            Component.translatable("easykeybind.screen.radial.hint_forced").string
        } else {
            Component.translatable("easykeybind.screen.radial.hint", triggerHintLabel).string
        }
        RadialRenderUtils.drawScaledCenteredText(
            guiGraphics = guiGraphics,
            font = font,
            text = hintText,
            centerX = radialCenterX,
            centerY = min((height - 9).toFloat(), radialCenterY + curOuter + 14f),
            scale = if (width < 520) 0.72f else 0.80f,
            color = 0xFFCBD5E1.toInt(),
            shadow = true
        )

        // 7. Virtual Keyboard widget (if open)
        virtualKeyboard?.render(guiGraphics, font, mouseX, mouseY)

        // 8. Floating Ignored Triggers Overlay (Z = 400f)
        ignoredTriggersOverlay?.render(guiGraphics, font, mouseX, mouseY)

        // 9. Right-click Context Menu (Z = 400f)
        contextMenu?.render(guiGraphics, font, mouseX, mouseY)

        // 10. Top-right toggle tooltips (Z = 450f)
        if (!combatGrabbed &&
            ignoredTriggersOverlay == null &&
            contextMenu?.isMouseOver(mouseX.toDouble(), mouseY.toDouble()) != true
        ) {
            when {
                combatToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true ->
                    renderFreeLookTooltip(guiGraphics, mouseX, mouseY)
                rememberToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true ->
                    renderRememberChoiceTooltip(guiGraphics, mouseX, mouseY)
            }
        }
    }

    private fun renderModifierSatellite(
        guiGraphics: GuiGraphics,
        mouseX: Int,
        mouseY: Int,
        curOuter: Float,
        curSatInner: Float,
        curSatOuter: Float,
        hoveredSatelliteIndex: Int,
        combatGrabbed: Boolean,
        freeLookEnabled: Boolean,
        usePreselectedInNormalMode: Boolean
    ) {
        val modLabel = if (conflictedKey.type == KeyInputType.MOUSE) {
            KeyboardKeyInfoResolver.compactMouseLabel(conflictedKey.value, conflictedKey.displayLabel)
        } else {
            conflictedKey.displayLabel.ifBlank { "?" }
        }

        // Subtle anti-aliased connecting bridge between main radial outer ring and purple satellite ring
        val dxBridge = satCenterX - radialCenterX
        val dyBridge = satCenterY - radialCenterY
        val distBridge = hypot(dxBridge, dyBridge)
        if (distBridge > curOuter + curSatOuter + 4f) {
            val ux = dxBridge / distBridge
            val uy = dyBridge / distBridge
            val bx1 = radialCenterX + ux * (curOuter + 2f)
            val by1 = radialCenterY + uy * (curOuter + 2f)
            val bx2 = satCenterX - ux * (curSatOuter + 2f)
            val by2 = satCenterY - uy * (curSatOuter + 2f)
            val mainAccent = if (freeLookEnabled) 0x88FB923C.toInt() else 0x8838BDF8.toInt()
            val satAccent = 0xAAA855F7.toInt()
            RadialRenderUtils.drawSmoothSegment(
                guiGraphics = guiGraphics,
                x1 = bx1,
                y1 = by1,
                x2 = bx2,
                y2 = by2,
                coreThickness = 1.4f,
                startColor = mainAccent,
                endColor = satAccent
            )
            guiGraphics.fill((bx1 - 1).toInt(), (by1 - 1).toInt(), (bx1 + 2).toInt(), (by1 + 2).toInt(), mainAccent)
            guiGraphics.fill((bx2 - 1).toInt(), (by2 - 1).toInt(), (bx2 + 2).toInt(), (by2 + 2).toInt(), satAccent)
        }

        // Soft ambient drop shadow behind satellite wheel
        RadialRenderUtils.drawRadialDropShadow(
            guiGraphics = guiGraphics,
            centerX = satCenterX,
            centerY = satCenterY,
            outerRadius = curSatOuter,
            offsetY = 2.5f,
            spread = 11.0f,
            maxAlpha = 0x68
        )

        // Header above satellite: "Hold [M] + Key" inside a dark semi-transparent contrast pill
        val headerText = Component.translatable("easykeybind.radial.satellite.header", modLabel).string
        val headerScale = if (width < 520) 0.68f else 0.74f
        val headerCenterY = satCenterY - curSatOuter - 12f
        val headerPillW = (font.width(headerText) * headerScale).roundToInt() + 14
        val headerPillH = 14
        RadialRenderUtils.drawSoftCard(
            guiGraphics = guiGraphics,
            x = (satCenterX - headerPillW * 0.5f).roundToInt(),
            y = (headerCenterY - headerPillH * 0.5f).roundToInt(),
            width = headerPillW,
            height = headerPillH,
            fillColor = 0xD80B0F1A.toInt(),
            borderColor = 0x99A855F7.toInt()
        )
        RadialRenderUtils.drawScaledCenteredText(
            guiGraphics = guiGraphics,
            font = font,
            text = headerText,
            centerX = satCenterX,
            centerY = headerCenterY,
            scale = headerScale,
            color = 0xFFE9D5FF.toInt(),
            shadow = true
        )

        // Satellite slices
        for (slice in satelliteSlices) {
            val isHovered = slice.index == hoveredSatelliteIndex
            val isIgnored = slice.binding.isIgnored
            val sliceOuter = if (isHovered) curSatOuter + 3.5f else curSatOuter
            val fillColor = when {
                isIgnored && isHovered -> 0xD44A3216.toInt()
                isIgnored -> 0xC4221B14.toInt()
                isHovered -> 0xDC4C1D95.toInt()
                else -> 0xC419132B.toInt()
            }

            RadialRenderUtils.drawSmoothAnnularSector(
                guiGraphics = guiGraphics,
                centerX = satCenterX,
                centerY = satCenterY,
                innerRadius = curSatInner,
                outerRadius = sliceOuter,
                startAngleRad = slice.startAngleRad,
                endAngleRad = slice.endAngleRad,
                argbColor = fillColor
            )

            if (isHovered) {
                RadialRenderUtils.drawSmoothArcRing(
                    guiGraphics = guiGraphics,
                    centerX = satCenterX,
                    centerY = satCenterY,
                    radius = sliceOuter,
                    coreThickness = 2.0f,
                    startAngleRad = slice.startAngleRad,
                    endAngleRad = slice.endAngleRad,
                    argbColor = if (isIgnored) 0xFFF59E0B.toInt() else 0xFFA855F7.toInt()
                )
            }
        }

        // Dividers
        if (satelliteSlices.size > 1) {
            for (slice in satelliteSlices) {
                RadialRenderUtils.drawSmoothRadialLine(
                    guiGraphics = guiGraphics,
                    centerX = satCenterX,
                    centerY = satCenterY,
                    innerRadius = curSatInner,
                    outerRadius = curSatOuter,
                    angleRad = slice.startAngleRad,
                    coreThickness = 1.0f,
                    argbColor = 0xBB4C1D95.toInt()
                )
            }
        }

        // Outer ring & Center purple hub
        RadialRenderUtils.drawSmoothArcRing(
            guiGraphics = guiGraphics,
            centerX = satCenterX,
            centerY = satCenterY,
            radius = curSatOuter,
            coreThickness = 1.4f,
            startAngleRad = 0.0,
            endAngleRad = PI * 2.0,
            argbColor = 0xAA9333EA.toInt()
        )
        RadialRenderUtils.drawSmoothCircle(
            guiGraphics = guiGraphics,
            centerX = satCenterX,
            centerY = satCenterY,
            radius = curSatInner,
            argbColor = 0xF21E1035.toInt()
        )
        RadialRenderUtils.drawSmoothArcRing(
            guiGraphics = guiGraphics,
            centerX = satCenterX,
            centerY = satCenterY,
            radius = curSatInner,
            coreThickness = 1.5f,
            startAngleRad = 0.0,
            endAngleRad = PI * 2.0,
            argbColor = if ((freeLookEnabled || combatGrabbed) && hoveredSatelliteIndex >= 0) 0xEEFB923C.toInt() else 0xEEA855F7.toInt()
        )

        if (hoveredSatelliteIndex >= 0) {
            val pointerAngle = if (combatGrabbed || usePreselectedInNormalMode) {
                satelliteSlices[hoveredSatelliteIndex].midAngleRad
            } else {
                val dx = (mouseX - satCenterX).toDouble()
                val dy = (mouseY - satCenterY).toDouble()
                if (hypot(dx, dy) >= curSatInner * 0.45) atan2(dy, dx) else null
            }
            if (pointerAngle != null) {
                RadialRenderUtils.drawSmoothArcRing(
                    guiGraphics = guiGraphics,
                    centerX = satCenterX,
                    centerY = satCenterY,
                    radius = curSatInner - 2.6f,
                    coreThickness = 1.8f,
                    startAngleRad = pointerAngle - 0.38,
                    endAngleRad = pointerAngle + 0.38,
                    argbColor = if (freeLookEnabled || combatGrabbed) 0xFFFDBA74.toInt() else 0xFFD8B4FE.toInt()
                )
            }
        }

        // Center Hub compact label: "[M] +"
        val hubText = RadialRenderUtils.ellipsize(font, "$modLabel +", (curSatInner * 1.65f).toInt().coerceAtLeast(18))
        val rawHubW = font.width(hubText).coerceAtLeast(1)
        val hubScale = ((curSatInner * 1.45f) / rawHubW.toFloat()).coerceIn(0.62f, 1.05f)
        RadialRenderUtils.drawScaledCenteredComponent(
            guiGraphics = guiGraphics,
            font = font,
            component = Component.literal(hubText).withStyle(ChatFormatting.BOLD),
            centerX = satCenterX,
            centerY = satCenterY,
            scale = hubScale,
            color = 0xFFE9D5FF.toInt(),
            shadow = true
        )

        // Satellite slice icons, compact 2-line wrapped action title (0.65f-0.68f, ellipsis only if >2 lines), and secondary key badge (+ K)
        val bandThickness = (curSatOuter - curSatInner).coerceAtLeast(18f)
        val labelRadius = (curSatInner + curSatOuter) * 0.50
        val ignoredTag = Component.translatable("easykeybind.tag.ignored").string
        val satBandMaxW = ((bandThickness * 1.15f) - 8f)
            .coerceAtLeast(bandThickness * 0.65f)
            .coerceAtLeast(22f)
        val satChord = if (satelliteSlices.size <= 1) {
            satBandMaxW
        } else {
            (2.0 * labelRadius * sin(PI / satelliteSlices.size)).toFloat() * 0.80f
        }
        val satBaseScale = if (bandThickness < 42f) 0.65f else 0.68f

        for (slice in satelliteSlices) {
            val isHovered = slice.index == hoveredSatelliteIndex
            val isIgnored = slice.binding.isIgnored
            val (lx, ly) = RadialGeometry.pointOnCircle(
                satCenterX.toDouble(),
                satCenterY.toDouble(),
                labelRadius,
                slice.midAngleRad
            )

            val radialHorizontalRoom = (bandThickness - 8f) / max(0.75f, abs(cos(slice.midAngleRad)).toFloat())
            val sliceMaxW = min(min(satBandMaxW, satChord), radialHorizontalRoom).coerceAtLeast(20f)
            val satMaxWrapUnscaled = (sliceMaxW / satBaseScale).toInt().coerceAtLeast(14)

            val fullTitle = Component.translatable(slice.binding.id).string
            val lines = RadialRenderUtils.wrapTwoLinesWithEllipsis(font, fullTitle, satMaxWrapUnscaled)
            val maxLineW = lines.maxOfOrNull { font.width(it) }?.coerceAtLeast(1) ?: 1
            val titleScale = min(satBaseScale, sliceMaxW / maxLineW.toFloat())

            val secondaryKeyLabel = if (slice.binding.key.type == KeyInputType.MOUSE) {
                KeyboardKeyInfoResolver.compactMouseLabel(slice.binding.key.value, slice.binding.key.displayLabel)
            } else {
                slice.binding.key.displayLabel.ifBlank { "?" }
            }
            val keyBadgeRaw = "+ $secondaryKeyLabel"
            val keyBadgeW = font.width(keyBadgeRaw).coerceAtLeast(1)
            val keyBadgeScale = min(0.56f, sliceMaxW / keyBadgeW.toFloat()).coerceAtLeast(0.42f)

            val maxIconSize = (bandThickness * 0.25f).toInt().coerceIn(8, 13)
            val lineH = font.lineHeight * titleScale
            val lineGap = 1.0f
            val textBlockH = when {
                lines.isEmpty() -> 0f
                lines.size == 1 -> lineH
                else -> lineH * 2f + lineGap
            }
            val badgeH = font.lineHeight * keyBadgeScale
            val ignoredScale = 0.48f
            val ignoredH = if (isIgnored) font.lineHeight * ignoredScale else 0f
            val gapIconToText = if (bandThickness < 42f) 1.5f else 2.0f
            val gapTextToBadge = if (bandThickness < 42f) 1.5f else 2.0f
            val gapBadgeToIgnored = if (isIgnored) 1.0f else 0f

            val totalStackH = maxIconSize + gapIconToText + textBlockH + gapTextToBadge + badgeH + gapBadgeToIgnored + ignoredH
            var curY = (ly - totalStackH * 0.5).toFloat()

            val icon = ModIconCache.getIcon(slice.binding.modId)
            RadialRenderUtils.drawInscribedModIcon(
                guiGraphics = guiGraphics,
                icon = icon,
                centerX = lx.toInt(),
                centerY = (curY + maxIconSize * 0.5f).roundToInt(),
                maxBoxW = maxIconSize,
                maxBoxH = maxIconSize,
                alpha = when {
                    isIgnored -> if (isHovered) 0.78f else 0.48f
                    isHovered -> 0.98f
                    else -> 0.84f
                }
            )
            curY += maxIconSize + gapIconToText

            val textColor = when {
                isIgnored -> if (isHovered) 0xFFFDE68A.toInt() else 0xFFCBD5E1.toInt()
                isHovered -> 0xFFFFFFFF.toInt()
                else -> 0xFFE2E8F0.toInt()
            }
            if (lines.size == 1) {
                RadialRenderUtils.drawScaledCenteredText(
                    guiGraphics = guiGraphics,
                    font = font,
                    text = lines[0],
                    centerX = lx.toFloat(),
                    centerY = curY + lineH * 0.5f,
                    scale = titleScale,
                    color = textColor,
                    shadow = true
                )
            } else if (lines.size >= 2) {
                RadialRenderUtils.drawScaledCenteredText(
                    guiGraphics = guiGraphics,
                    font = font,
                    text = lines[0],
                    centerX = lx.toFloat(),
                    centerY = curY + lineH * 0.5f,
                    scale = titleScale,
                    color = textColor,
                    shadow = true
                )
                RadialRenderUtils.drawScaledCenteredText(
                    guiGraphics = guiGraphics,
                    font = font,
                    text = lines[1],
                    centerX = lx.toFloat(),
                    centerY = curY + lineH * 1.5f + lineGap,
                    scale = titleScale,
                    color = textColor,
                    shadow = true
                )
            }
            curY += textBlockH + gapTextToBadge

            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics = guiGraphics,
                font = font,
                text = keyBadgeRaw,
                centerX = lx.toFloat(),
                centerY = curY + badgeH * 0.5f,
                scale = keyBadgeScale,
                color = if (isHovered) 0xFFF3E8FF.toInt() else 0xFFD8B4FE.toInt(),
                shadow = true
            )

            if (isIgnored) {
                curY += badgeH + gapBadgeToIgnored
                RadialRenderUtils.drawScaledCenteredText(
                    guiGraphics = guiGraphics,
                    font = font,
                    text = ignoredTag,
                    centerX = lx.toFloat(),
                    centerY = curY + ignoredH * 0.5f,
                    scale = ignoredScale,
                    color = 0xFFFBBF24.toInt(),
                    shadow = true
                )
            }
        }
    }

    private fun renderCenterHubKey(guiGraphics: GuiGraphics, curInner: Float, freeLookEnabled: Boolean) {
        val subtitle = when {
            isDefaultLookupMode -> Component.translatable("easykeybind.radial.default_lookup_subtitle").string
            isForcedInspectMode -> Component.translatable(
                "easykeybind.radial.forced_lookup_subtitle",
                "R-Alt + ${KeyConflictResolver.getModShortcutDisplayLabel()}"
            ).string
            conflictedCustomModifier != null && !conflictedCustomModifier.isUnknown ->
                "${conflictedCustomModifier.displayLabel} +"
            conflictedModifier != KeyModifierType.NONE -> Component.translatable(conflictedModifier.translationKey).string
            else -> null
        }
        val subtitleColor = if (freeLookEnabled) 0xFFFDBA74.toInt() else 0xFF7DD3FC.toInt()

        if (conflictedKey.type == KeyInputType.MOUSE) {
            val iconSize = (curInner * 0.90f).coerceIn(16f, 28f)
            val iconCenterY = radialCenterY - if (subtitle != null) 6.5f else 4.5f
            RadialRenderUtils.drawMouseIcon(
                guiGraphics = guiGraphics,
                centerX = radialCenterX,
                centerY = iconCenterY,
                size = iconSize,
                mouseButton = conflictedKey.value,
                freeLookActive = freeLookEnabled
            )
            val shortMouseLabel = KeyboardKeyInfoResolver.compactMouseLabel(
                button = conflictedKey.value,
                fallbackDisplayLabel = conflictedKey.displayLabel
            )
            RadialRenderUtils.drawScaledCenteredComponent(
                guiGraphics = guiGraphics,
                font = font,
                component = Component.literal(shortMouseLabel).withStyle(ChatFormatting.BOLD),
                centerX = radialCenterX,
                centerY = iconCenterY + iconSize * 0.5f + 5.5f,
                scale = 0.72f,
                color = 0xFFFFFFFF.toInt(),
                shadow = true
            )
            if (subtitle != null) {
                val clippedSub = RadialRenderUtils.ellipsize(font, subtitle, (curInner * 1.5f).toInt())
                RadialRenderUtils.drawScaledCenteredText(
                    guiGraphics = guiGraphics,
                    font = font,
                    text = clippedSub,
                    centerX = radialCenterX,
                    centerY = radialCenterY + curInner * 0.56f,
                    scale = 0.56f,
                    color = subtitleColor,
                    shadow = true
                )
            }
            return
        }

        val keyTitle = conflictedKey.displayLabel.ifBlank { "?" }
        val boldKeyComp = Component.literal(keyTitle).withStyle(ChatFormatting.BOLD)
        val rawKeyWidth = font.width(boldKeyComp).coerceAtLeast(1)
        val maxInsideHub = curInner * 1.52f
        val keyScale = ((curInner * 1.15f) / rawKeyWidth.toFloat()).coerceIn(0.65f, 1.38f)
        val keyCenterY = if (subtitle != null) radialCenterY - 4.0f else radialCenterY
        val capW = max(curInner * 0.92f, rawKeyWidth * keyScale + 10f).coerceAtMost(maxInsideHub)
        val capH = max(16f, font.lineHeight * keyScale + 9f)
            .coerceAtMost(curInner * if (subtitle != null) 0.90f else 1.12f)

        RadialRenderUtils.drawKeycapBadge(
            guiGraphics = guiGraphics,
            centerX = radialCenterX,
            centerY = keyCenterY,
            capWidth = capW,
            capHeight = capH,
            freeLookActive = freeLookEnabled
        )

        val finalKeyScale = min(keyScale, (capW - 6f).coerceAtLeast(10f) / rawKeyWidth.toFloat()).coerceAtLeast(0.52f)
        RadialRenderUtils.drawScaledCenteredComponent(
            guiGraphics = guiGraphics,
            font = font,
            component = boldKeyComp,
            centerX = radialCenterX,
            centerY = keyCenterY - 1.0f,
            scale = finalKeyScale,
            color = 0xFFFFFFFF.toInt(),
            shadow = true
        )

        if (subtitle != null) {
            val clippedSub = RadialRenderUtils.ellipsize(font, subtitle, (curInner * 1.58f).toInt())
            val subY = min(radialCenterY + curInner - 5.5f, max(keyCenterY + capH * 0.5f + 5.0f, radialCenterY + 11.5f))
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics = guiGraphics,
                font = font,
                text = clippedSub,
                centerX = radialCenterX,
                centerY = subY,
                scale = 0.62f,
                color = subtitleColor,
                shadow = true
            )
        }
    }

    private fun renderTopRightToggleButtons(
        guiGraphics: GuiGraphics,
        mouseX: Int,
        mouseY: Int,
        combatGrabbed: Boolean,
        topCardRight: Int? = null
    ) {
        val scale = if (width < 520) 0.72f else 0.78f
        val bh = 16

        val freeLookEnabled = bridge.isCombatScrollMode()
        val freeLookLabel = Component.translatable(
            if (freeLookEnabled) "easykeybind.radial.combat_mode.on" else "easykeybind.radial.combat_mode.off"
        ).string
        val freeLookW = (font.width(freeLookLabel) * scale).roundToInt() + 12
        val freeLookX = width - freeLookW - 8
        val freeLookY = 8
        combatToggleRect = CombatButtonRect(freeLookX, freeLookY, freeLookW, bh)

        val rememberEnabled = bridge.isRememberChoice()
        val rememberLabel = Component.translatable(
            if (rememberEnabled) "easykeybind.radial.remember_choice.on" else "easykeybind.radial.remember_choice.off"
        ).string
        val rememberW = (font.width(rememberLabel) * scale).roundToInt() + 12

        val reservedRightEdge = topCardRight ?: ((width + min(260, (width * 0.54f).toInt().coerceAtLeast(180))) / 2)
        val sideBySideX = freeLookX - 6 - rememberW
        val (rememberX, rememberY) = if (sideBySideX >= reservedRightEdge + 6) {
            sideBySideX to freeLookY
        } else {
            (width - rememberW - 8) to (freeLookY + bh + 4)
        }
        rememberToggleRect = CombatButtonRect(rememberX, rememberY, rememberW, bh)

        val freeLookHovered = !combatGrabbed && combatToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true
        val freeLookFill = when {
            freeLookEnabled -> if (freeLookHovered) 0xDD9A3412.toInt() else 0xCC7C2D12.toInt()
            freeLookHovered -> 0xDD1E3A5F.toInt()
            else -> 0xBB0F172A.toInt()
        }
        val freeLookBorder = when {
            freeLookEnabled -> 0xFFFB923C.toInt()
            freeLookHovered -> 0xFF38BDF8.toInt()
            else -> 0xFF334155.toInt()
        }
        val freeLookTxt = if (freeLookEnabled) 0xFFFED7AA.toInt() else 0xFFCBD5E1.toInt()

        val rememberHovered = !combatGrabbed && rememberToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true
        val rememberFill = when {
            rememberEnabled -> if (rememberHovered) 0xDD115E59.toInt() else 0xCC134E4A.toInt()
            rememberHovered -> 0xDD1E3A5F.toInt()
            else -> 0xBB0F172A.toInt()
        }
        val rememberBorder = when {
            rememberEnabled -> 0xFF2DD4BF.toInt()
            rememberHovered -> 0xFF38BDF8.toInt()
            else -> 0xFF334155.toInt()
        }
        val rememberTxt = if (rememberEnabled) 0xFFCCFBF1.toInt() else 0xFFCBD5E1.toInt()

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 220f)
        RadialRenderUtils.drawPanel(guiGraphics, freeLookX, freeLookY, freeLookW, bh, freeLookFill, freeLookBorder)
        RadialRenderUtils.drawScaledCenteredText(
            guiGraphics = guiGraphics,
            font = font,
            text = freeLookLabel,
            centerX = freeLookX + freeLookW * 0.5f,
            centerY = freeLookY + bh * 0.5f,
            scale = scale,
            color = freeLookTxt,
            shadow = false
        )
        RadialRenderUtils.drawPanel(guiGraphics, rememberX, rememberY, rememberW, bh, rememberFill, rememberBorder)
        RadialRenderUtils.drawScaledCenteredText(
            guiGraphics = guiGraphics,
            font = font,
            text = rememberLabel,
            centerX = rememberX + rememberW * 0.5f,
            centerY = rememberY + bh * 0.5f,
            scale = scale,
            color = rememberTxt,
            shadow = false
        )
        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun renderFreeLookTooltip(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        val enabled = bridge.isCombatScrollMode()
        val titleKey = if (enabled) "easykeybind.radial.combat_mode.on" else "easykeybind.radial.combat_mode.off"
        val title = Component.translatable(titleKey).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD)
        val desc = Component.translatable("easykeybind.free_look.tooltip").withStyle(ChatFormatting.GRAY)
        val maxTooltipW = min(220, (width - 20).coerceAtLeast(110))
        val lines = font.split(title, maxTooltipW) + font.split(desc, maxTooltipW)
        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 450f)
        guiGraphics.renderTooltip(font, lines, mouseX, mouseY)
        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun renderRememberChoiceTooltip(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        val enabled = bridge.isRememberChoice()
        val titleKey = if (enabled) "easykeybind.radial.remember_choice.on" else "easykeybind.radial.remember_choice.off"
        val title = Component.translatable(titleKey).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)
        val desc = Component.translatable("easykeybind.remember_choice.tooltip").withStyle(ChatFormatting.GRAY)
        val maxTooltipW = min(220, (width - 20).coerceAtLeast(110))
        val lines = font.split(title, maxTooltipW) + font.split(desc, maxTooltipW)
        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 450f)
        guiGraphics.renderTooltip(font, lines, mouseX, mouseY)
        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private data class CardBounds(val x: Int, val y: Int, val width: Int, val height: Int)

    private fun renderTopHoverInfoCard(
        guiGraphics: GuiGraphics,
        binding: KeyBindingSnapshot,
        freeLookEnabled: Boolean
    ): CardBounds {
        val compact = height < 310 || width < 520
        val pillH = if (compact) 21 else 25
        val padX = if (compact) 7 else 9
        val iconSize = if (compact) 14 else 16
        val iconGap = 6
        val badgeGap = 7

        val fullTitle = Component.translatable(binding.id).string
        val isHoldAction = binding.id.contains("hold", ignoreCase = true) ||
            fullTitle.contains("hold", ignoreCase = true) ||
            fullTitle.contains("segurar", ignoreCase = true)
        val badgeText = if (isHoldAction) "HOLD" else binding.contextLabel

        val badgeScale = if (compact) 0.64f else 0.70f
        val badgeW = (font.width(badgeText) * badgeScale).roundToInt() + 10
        val badgeH = if (compact) 12 else 14

        val maxPillW = (width - 20).coerceAtLeast(140)
        val fixedW = padX + iconSize + iconGap + badgeGap + badgeW + padX
        val maxTitleAvailW = (maxPillW - fixedW).coerceAtLeast(60)
        val rawTitleComp = Component.literal(fullTitle).withStyle(ChatFormatting.BOLD)
        val rawTitleW = font.width(rawTitleComp).coerceAtLeast(1)
        val baseTitleScale = if (compact) 0.88f else 0.96f
        val titleScale = min(baseTitleScale, maxTitleAvailW / rawTitleW.toFloat()).coerceAtLeast(0.55f)
        val drawnTitleW = (rawTitleW * titleScale).roundToInt()

        val pillW = (fixedW + drawnTitleW).coerceIn(110, maxPillW)
        val pillX = (width - pillW) / 2
        val pillY = if (compact) 6 else 10

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0.0f, 0.0f, 200.0f)

        val pillBorderColor = when {
            freeLookEnabled -> 0xCCFB923C.toInt()
            binding.isIgnored -> 0xCCF59E0B.toInt()
            else -> 0xCC38BDF8.toInt()
        }
        RadialRenderUtils.drawSoftCard(
            guiGraphics = guiGraphics,
            x = pillX,
            y = pillY,
            width = pillW,
            height = pillH,
            fillColor = 0xE60D1320.toInt(),
            borderColor = pillBorderColor
        )

        val icon = ModIconCache.getIcon(binding.modId)
        RadialRenderUtils.drawInscribedModIcon(
            guiGraphics = guiGraphics,
            icon = icon,
            centerX = pillX + padX + iconSize / 2,
            centerY = pillY + pillH / 2,
            maxBoxW = iconSize,
            maxBoxH = iconSize,
            alpha = 1.0f
        )

        val titleCenterX = pillX + padX + iconSize + iconGap + drawnTitleW * 0.5f
        RadialRenderUtils.drawScaledCenteredComponent(
            guiGraphics = guiGraphics,
            font = font,
            component = rawTitleComp,
            centerX = titleCenterX,
            centerY = pillY + pillH * 0.5f,
            scale = titleScale,
            color = 0xFFF8FAFC.toInt(),
            shadow = true
        )

        val badgeX = pillX + pillW - padX - badgeW
        val badgeY = pillY + (pillH - badgeH) / 2
        val (badgeFill, badgeBorder, badgeTxtColor) = when (badgeText) {
            "HOLD" -> Triple(0x44F59E0B, 0xAAF59E0B.toInt(), 0xFFFCD34D.toInt())
            "GUI" -> Triple(0x44A855F7, 0xAAA855F7.toInt(), 0xFFE9D5FF.toInt())
            else -> Triple(0x440EA5E9, 0xAA38BDF8.toInt(), 0xFF7DD3FC.toInt())
        }
        RadialRenderUtils.drawPanel(guiGraphics, badgeX, badgeY, badgeW, badgeH, badgeFill, badgeBorder)
        RadialRenderUtils.drawScaledCenteredText(
            guiGraphics = guiGraphics,
            font = font,
            text = badgeText,
            centerX = badgeX + badgeW * 0.5f,
            centerY = badgeY + badgeH * 0.5f,
            scale = badgeScale,
            color = badgeTxtColor,
            shadow = false
        )

        guiGraphics.flush()
        guiGraphics.pose().popPose()
        return CardBounds(pillX, pillY, pillW, pillH)
    }

    /**
     * Left-side detail panel displayed in the free space to the left of the radial menu.
     * Shows mod, category, original defaultKey, optional lang description (only when present),
     * and conflicting actions, adapting dynamically to GUI Scale and screen dimensions.
     */
    private fun renderLeftDescriptionPanel(
        guiGraphics: GuiGraphics,
        binding: KeyBindingSnapshot,
        curOuterRadius: Float,
        topCard: CardBounds,
        freeLookEnabled: Boolean
    ) {
        val gapToRadial = if (width < 540) 8 else 14
        val radialLeftEdge = (radialCenterX - curOuterRadius).toInt()
        val availLeftW = radialLeftEdge - gapToRadial - 8
        if (availLeftW < 106) return

        val panelW = min(226, availLeftW)
        val panelX = (radialLeftEdge - gapToRadial - panelW).coerceAtLeast(8)
        val pad = if (panelW < 150) 7 else 9
        val innerW = panelW - pad * 2
        val textScale = if (width < 540 || height < 310) 0.76f else 0.83f
        val lineStep = if (textScale < 0.8f) 8 else 9
        val scaledMaxW = (innerW / textScale).toInt().coerceAtLeast(65)

        val overlapsTopCardX = panelX < topCard.x + topCard.width + 4
        val minTopY = if (overlapsTopCardX) topCard.y + topCard.height + 6 else 8
        val maxPanelH = (height - minTopY - 8).coerceAtLeast(60)

        val modLine = "${Component.translatable("easykeybind.radial.detail.mod").string}: ${binding.modDisplayName}"
        val catLine = "${Component.translatable("easykeybind.radial.detail.category").string}: ${Component.translatable(binding.categoryId).string}"
        val defLabel = binding.defaultKey.displayLabel.ifBlank {
            KeyboardKeyInfoResolver.safeGetInputKeyDisplayName(InputConstants.UNKNOWN)
        }
        val defLine = "${Component.translatable("easykeybind.radial.detail.default_key").string}: $defLabel"

        val descKey = findDescriptionLangKey(binding.id)
        val descLines = if (descKey != null) {
            font.split(Component.translatable(descKey), scaledMaxW)
        } else {
            emptyList()
        }

        val isMainSlice = activeBindings.any { it.id == binding.id }
        val conflictOthers = if (isMainSlice) {
            activeBindings.filter { it.id != binding.id }
        } else {
            emptyList()
        }.ifEmpty {
            if (binding.key.isUnknown) {
                emptyList()
            } else {
                allBindingsSnapshot.filter { other ->
                    other.id != binding.id &&
                        !other.key.isUnknown &&
                        other.key.type == binding.key.type &&
                        other.key.value == binding.key.value &&
                        other.context.conflictsWith(binding.context) &&
                        other.modifier == binding.modifier &&
                        other.customModifier == binding.customModifier
                }
            }
        }

        // Compute dynamic height capped within screen bounds
        var contentH = pad * 2 + 16 + (lineStep * 3) + (if (binding.isIgnored) lineStep else 0) + 4
        if (descLines.isNotEmpty()) {
            contentH += 3 + lineStep + (descLines.size * lineStep)
        }
        val conflictHeaderH = if (conflictOthers.isNotEmpty()) 3 + lineStep else 0
        val maxConflictsToShow = ((maxPanelH - contentH - conflictHeaderH) / lineStep).coerceIn(0, conflictOthers.size)
        if (maxConflictsToShow > 0) {
            contentH += conflictHeaderH + maxConflictsToShow * lineStep
        }

        val panelH = min(maxPanelH, contentH)
        val panelY = max(minTopY, (radialCenterY - panelH * 0.5f).toInt())
            .coerceAtMost((height - panelH - 8).coerceAtLeast(minTopY))

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0.0f, 0.0f, 200.0f)

        val panelBorderColor = when {
            freeLookEnabled -> 0xBBFB923C.toInt()
            binding.isIgnored -> 0x99F59E0B.toInt()
            else -> 0x9938BDF8.toInt()
        }
        RadialRenderUtils.drawSoftCard(
            guiGraphics = guiGraphics,
            x = panelX,
            y = panelY,
            width = panelW,
            height = panelH,
            fillColor = 0xE60D1320.toInt(),
            borderColor = panelBorderColor
        )

        val tx = panelX + pad
        var ty = panelY + pad
        val bottomLimit = panelY + panelH - pad

        val headerTitle = RadialRenderUtils.ellipsize(
            font,
            Component.translatable("easykeybind.radial.details_title").string,
            innerW
        )
        val headerColor = if (freeLookEnabled) 0xFFFDBA74.toInt() else 0xFF7DD3FC.toInt()
        guiGraphics.drawString(font, Component.literal(headerTitle).withStyle(ChatFormatting.BOLD), tx, ty, headerColor, true)
        ty += 11
        guiGraphics.fill(tx, ty, tx + innerW, ty + 1, if (freeLookEnabled) 0x55FB923C else 0xFF243044.toInt())
        ty += 5

        fun drawDetailLine(text: String, color: Int) {
            if (ty + lineStep > bottomLimit) return
            val clipped = RadialRenderUtils.ellipsize(font, text, scaledMaxW)
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate(tx.toFloat(), ty.toFloat(), 0f)
            guiGraphics.pose().scale(textScale, textScale, 1f)
            guiGraphics.drawString(font, clipped, 0, 0, color, false)
            guiGraphics.pose().popPose()
            ty += lineStep
        }

        drawDetailLine(modLine, 0xFFE2E8F0.toInt())
        drawDetailLine(catLine, 0xFFCBD5E1.toInt())
        drawDetailLine(defLine, if (binding.isDefault) 0xFF34D399.toInt() else 0xFFFBBF24.toInt())
        if (binding.isIgnored) {
            drawDetailLine(Component.translatable("easykeybind.radial.detail.ignored_status").string, 0xFFFBBF24.toInt())
        }

        // Dedicated Command Description section when mod provides a lang description key
        if (descLines.isNotEmpty() && ty + lineStep * 2 <= bottomLimit) {
            ty += 3
            drawDetailLine(Component.translatable("easykeybind.radial.detail.description").string, 0xFF7DD3FC.toInt())
            for (line in descLines) {
                if (ty + lineStep > bottomLimit) break
                guiGraphics.pose().pushPose()
                guiGraphics.pose().translate(tx.toFloat(), ty.toFloat(), 0f)
                guiGraphics.pose().scale(textScale, textScale, 1f)
                guiGraphics.drawString(font, line, 0, 0, 0xFFB8C4D4.toInt(), false)
                guiGraphics.pose().popPose()
                ty += lineStep
            }
        }

        if (maxConflictsToShow > 0 && ty + lineStep * 2 <= bottomLimit) {
            ty += 3
            drawDetailLine(Component.translatable("easykeybind.radial.detail.conflicts").string, 0xFFFCA5A5.toInt())
            for (idx in 0 until maxConflictsToShow) {
                val other = conflictOthers[idx]
                val actionLabel = Component.translatable(other.id).string
                drawDetailLine("• $actionLabel (${other.modDisplayName})", 0xFFB8C4D4.toInt())
            }
        }

        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun findDescriptionLangKey(keyId: String): String? {
        val candidates = listOf(
            "$keyId.desc",
            "$keyId.description",
            "$keyId.tooltip",
            "$keyId.info",
            "description.$keyId"
        )
        return candidates.firstOrNull { I18n.exists(it) }
    }

    private fun formatTriggerKeyHintLabel(): String {
        if (conflictedKey.isUnknown) return "?"
        return if (conflictedKey.type == KeyInputType.MOUSE) {
            KeyboardKeyInfoResolver.compactMouseLabel(conflictedKey.value, conflictedKey.displayLabel)
        } else {
            conflictedKey.displayLabel.ifBlank { "?" }
        }
    }

    private fun onRememberChoiceToggled() {
        val nowEnabled = bridge.toggleRememberChoice()
        val resolvedIndex = RememberChoiceTracker.resolveInitialRememberedIndex(
            rememberChoiceEnabled = nowEnabled,
            rememberedIndex = bridge.getRememberedSliceIndex(conflictedKey, slices.size),
            sliceCount = slices.size
        )
        hasRememberedPreselection = resolvedIndex != null
        if (!hasMouseMovedSinceOpen && !hasScrolledInCombat) {
            hasExplicitSelection = resolvedIndex != null
            combatSelectedIndex = resolvedIndex ?: 0
        }
    }

    override fun mouseMoved(mouseX: Double, mouseY: Double) {
        if (initialPointerX.isNaN()) {
            initialPointerX = mouseX
            initialPointerY = mouseY
        } else if (hypot(mouseX - initialPointerX, mouseY - initialPointerY) > 2.5) {
            hasMouseMovedSinceOpen = true
        }
        super.mouseMoved(mouseX, mouseY)
    }

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (!mouseHoldTracker.shouldAllowMouseClicked(button)) {
            return false
        }
        val handled = handleMouseClickedInternal(mouseX, mouseY, button)
        if (handled) {
            mouseHoldTracker.markUiConsumedPress(button)
        }
        return handled
    }

    private fun handleMouseClickedInternal(mouseX: Double, mouseY: Double, button: Int): Boolean {
        val ignoredPanel = ignoredTriggersOverlay
        if (ignoredPanel != null) {
            if (ignoredPanel.isMouseOver(mouseX, mouseY)) {
                mouseHoldTracker.markUiConsumedPress(button)
                return ignoredPanel.handleClick(mouseX, mouseY, button)
            } else {
                mouseHoldTracker.markUiConsumedPress(button)
                ignoredTriggersOverlay = null
                if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                    if (combatToggleRect?.contains(mouseX, mouseY) == true) {
                        bridge.toggleCombatScrollMode()
                        syncMouseGrabState()
                        return true
                    }
                    if (rememberToggleRect?.contains(mouseX, mouseY) == true) {
                        onRememberChoiceToggled()
                        syncMouseGrabState()
                        return true
                    }
                    val keyboard = virtualKeyboard
                    if (keyboard != null && keyboard.isMouseOver(mouseX, mouseY)) {
                        syncMouseGrabState()
                        return keyboard.handleClick(mouseX, mouseY, button)
                    }
                    syncMouseGrabState()
                    return true
                }
                syncMouseGrabState()
                if (isCombatMouseGrabActive()) {
                    return true
                }
            }
        }

        val menu = contextMenu
        if (menu != null) {
            if (menu.isMouseOver(mouseX, mouseY)) {
                mouseHoldTracker.markUiConsumedPress(button)
                val action = menu.handleClick(mouseX, mouseY, button)
                if (action != null) {
                    executeContextAction(menu.binding, action, menu.quickPlan)
                }
                return true
            } else {
                mouseHoldTracker.markUiConsumedPress(button)
                contextMenu = null
                if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                    if (combatToggleRect?.contains(mouseX, mouseY) == true) {
                        bridge.toggleCombatScrollMode()
                        syncMouseGrabState()
                        return true
                    }
                    if (rememberToggleRect?.contains(mouseX, mouseY) == true) {
                        onRememberChoiceToggled()
                        syncMouseGrabState()
                        return true
                    }
                    val keyboard = virtualKeyboard
                    if (keyboard != null && keyboard.isMouseOver(mouseX, mouseY)) {
                        syncMouseGrabState()
                        return keyboard.handleClick(mouseX, mouseY, button)
                    }
                    syncMouseGrabState()
                    return true
                }
                syncMouseGrabState()
                if (isCombatMouseGrabActive()) {
                    return true
                }
            }
        }

        // Combat Scroll Mode with grabbed mouse: Middle-Click confirms; LMB & RMB remain free for gameplay
        if (isCombatMouseGrabActive()) {
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT || button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                return false
            }
            if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE && (hasScrolledInCombat || hasRememberedPreselection)) {
                val chosenPair = resolveUnifiedSlice(combatSelectedIndex)
                if (chosenPair != null) {
                    val (isSat, chosen) = chosenPair
                    if (isSat) confirmSatelliteSelection(chosen) else confirmSelection(chosen)
                    return true
                }
            }
            return true
        }

        // Top-right toggle buttons (Free Look & Remember Choice)
        if (button == 0 && combatToggleRect?.contains(mouseX, mouseY) == true) {
            mouseHoldTracker.markUiConsumedPress(button)
            bridge.toggleCombatScrollMode()
            syncMouseGrabState()
            return true
        }
        if (button == 0 && rememberToggleRect?.contains(mouseX, mouseY) == true) {
            mouseHoldTracker.markUiConsumedPress(button)
            onRememberChoiceToggled()
            syncMouseGrabState()
            return true
        }

        val keyboard = virtualKeyboard
        if (keyboard != null && keyboard.isMouseOver(mouseX, mouseY)) {
            mouseHoldTracker.markUiConsumedPress(button)
            return keyboard.handleClick(mouseX, mouseY, button)
        }

        // Middle-click when Free Look is ON in GUI (ungrabbed) or on remembered pre-selected slice confirms active choice
        if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE && totalSelectableCount() > 0 &&
            ((isCombatScrollActive() && hasScrolledInCombat) || (!hasMouseMovedSinceOpen && hasRememberedPreselection))
        ) {
            val chosenPair = resolveUnifiedSlice(combatSelectedIndex)
            if (chosenPair != null) {
                val (isSat, chosen) = chosenPair
                if (isSat) confirmSatelliteSelection(chosen) else confirmSelection(chosen)
                return true
            }
        }

        val hitMainIndex = RadialGeometry.hitTestSlice(
            centerX = radialCenterX.toDouble(),
            centerY = radialCenterY.toDouble(),
            innerRadius = innerRadius.toDouble(),
            outerRadius = outerRadius.toDouble(),
            sliceCount = slices.size,
            mouseX = mouseX,
            mouseY = mouseY
        )

        val satActive = hasSatellite
        val hitSatIndex = if (satActive) {
            RadialGeometry.hitTestSlice(
                centerX = satCenterX.toDouble(),
                centerY = satCenterY.toDouble(),
                innerRadius = satInnerRadius.toDouble(),
                outerRadius = satOuterRadius.toDouble(),
                sliceCount = satelliteSlices.size,
                mouseX = mouseX,
                mouseY = mouseY
            )
        } else {
            -1
        }

        val distFromCenter = hypot(mouseX - radialCenterX, mouseY - radialCenterY)
        val distFromSatCenter = if (satActive) {
            hypot(mouseX - satCenterX, mouseY - satCenterY)
        } else {
            Double.MAX_VALUE
        }

        if (!hasMouseMovedSinceOpen && hasRememberedPreselection && totalSelectableCount() > 0 &&
            distFromCenter <= outerRadius * 1.4 &&
            hitSatIndex !in satelliteSlices.indices
        ) {
            val preselectedPair = resolveUnifiedSlice(combatSelectedIndex)
            if (preselectedPair != null) {
                val (isSat, preselected) = preselectedPair
                if (button == 0) {
                    if (isSat) confirmSatelliteSelection(preselected) else confirmSelection(preselected)
                    return true
                } else if (button == 1) {
                    openContextMenuForSlice(preselected, mouseX.toInt(), mouseY.toInt())
                    return true
                }
            }
        }

        if (hitMainIndex in slices.indices) {
            val clickedSlice = slices[hitMainIndex]
            if (button == 0) {
                confirmSelection(clickedSlice)
                return true
            } else if (button == 1) {
                openContextMenuForSlice(clickedSlice, mouseX.toInt(), mouseY.toInt())
                return true
            }
        } else if (hitSatIndex in satelliteSlices.indices) {
            val clickedSatSlice = satelliteSlices[hitSatIndex]
            if (button == 0) {
                confirmSatelliteSelection(clickedSatSlice)
                return true
            } else if (button == 1) {
                openContextMenuForSlice(clickedSatSlice, mouseX.toInt(), mouseY.toInt())
                return true
            }
        } else if (button == 0 &&
            distFromCenter > outerRadius * 1.4 &&
            (!satActive || distFromSatCenter > satOuterRadius * 1.4)
        ) {
            if (virtualKeyboard == null) {
                onClose()
                return true
            }
        }

        return super.mouseClicked(mouseX, mouseY, button)
    }

    override fun mouseReleased(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (isCombatGameplayMouseButton(button)) {
            return false
        }
        if (!mouseHoldTracker.consumeMouseReleased(button)) {
            return false
        }
        return super.mouseReleased(mouseX, mouseY, button)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        val ignoredPanel = ignoredTriggersOverlay
        if (ignoredPanel != null) {
            return ignoredPanel.handleScroll(scrollY)
        }
        if (isCombatScrollActive()) {
            return handleCombatScroll(scrollY)
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            KeyConflictResolver.clearFreshScreenKeyPress()
            if (ignoredTriggersOverlay != null) {
                ignoredTriggersOverlay = null
                syncMouseGrabState()
                return true
            }
            if (contextMenu != null) {
                contextMenu = null
                syncMouseGrabState()
                return true
            }
            if (virtualKeyboard != null) {
                virtualKeyboard = null
                recomputeLayout()
                syncMouseGrabState()
                return true
            }
            onClose()
            return true
        }

        val isFreshPress = KeyConflictResolver.consumeFreshScreenKeyPress(keyCode, scanCode)
        if (!isFreshPress) {
            return false
        }

        val window = Minecraft.getInstance().window?.window ?: 0L
        if (window != 0L && KeyConflictResolver.tryHandleRadialOpenManagerKeyContextMenu(window, this, keyCode, scanCode)) {
            return true
        }
        if (window != 0L && KeyConflictResolver.tryHandleHeldRadialChordPress(window, this, keyCode, scanCode, modifiers)) {
            return true
        }

        if (isMovementKey(keyCode, scanCode)) {
            return false
        }

        return false
    }

    override fun keyReleased(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (isMovementKey(keyCode, scanCode)) {
            return false
        }
        return super.keyReleased(keyCode, scanCode, modifiers)
    }

    override fun onClose() {
        closeAndRestoreScreen()
    }

    fun closeForExternalDispatch() {
        closeAndRestoreScreen()
    }

    private fun closeAndRestoreScreen(extraSuppressedKeys: Collection<KeyCode> = emptyList()) {
        val mc = Minecraft.getInstance()
        val physicallyDown = detectCurrentlyPressedMouseButtons()
        mouseHoldTracker.pruneReleasedButtons(physicallyDown)
        val excludedTrigger = conflictedKey.takeIf { it.type == KeyInputType.MOUSE }?.value
        val preservedButtons = mouseHoldTracker.getPreservedButtonsOnClose(physicallyDown, excludedTrigger).toMutableSet()
        if (isCombatMouseGrabActive()) {
            for (btn in KeyConflictResolver.getGameplayMouseButtons()) {
                if (btn in physicallyDown && btn != excludedTrigger && !mouseHoldTracker.isUiConsumedButton(btn)) {
                    preservedButtons.add(btn)
                }
            }
            if (GLFW.GLFW_MOUSE_BUTTON_LEFT in physicallyDown &&
                excludedTrigger != GLFW.GLFW_MOUSE_BUTTON_LEFT &&
                !mouseHoldTracker.isUiConsumedButton(GLFW.GLFW_MOUSE_BUTTON_LEFT)
            ) {
                preservedButtons.add(GLFW.GLFW_MOUSE_BUTTON_LEFT)
            }
            if (GLFW.GLFW_MOUSE_BUTTON_RIGHT in physicallyDown &&
                excludedTrigger != GLFW.GLFW_MOUSE_BUTTON_RIGHT &&
                !mouseHoldTracker.isUiConsumedButton(GLFW.GLFW_MOUSE_BUTTON_RIGHT)
            ) {
                preservedButtons.add(GLFW.GLFW_MOUSE_BUTTON_RIGHT)
            }
        }
        val suppressedKeys = if (extraSuppressedKeys.isEmpty()) {
            listOf(conflictedKey)
        } else {
            listOf(conflictedKey) + extraSuppressedKeys
        }
        val parent = parentScreen
        KeyConflictResolver.runWithCloseTransitionSuppression(suppressedKeys) {
            if (parent != null) {
                KeyConflictResolver.schedulePostCloseHeldMouseResync(preservedButtons)
                this.removed()
                (mc as MinecraftAccessor).`easykeybind$setScreenField`(parent)
                restoreInitialMousePosition(parent)
                KeyConflictResolver.restoreHeldMouseButtons(preservedButtons, allowWhenScreenOpen = true)
                KeyConflictResolver.clearPostCloseHeldMouseResync()
            } else {
                KeyConflictResolver.resyncMovementKeys()
                KeyConflictResolver.schedulePostCloseHeldMouseResync(preservedButtons)
                mc.setScreen(null)
                mc.mouseHandler.grabMouse()
                KeyConflictResolver.resyncMovementKeys()
                KeyConflictResolver.restoreHeldMouseButtons(preservedButtons, allowWhenScreenOpen = false)
                KeyConflictResolver.schedulePostCloseMovementResync()
            }
        }
    }

    private fun restoreInitialMousePosition(parent: Screen) {
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window != 0L) {
            GLFW.glfwSetCursorPos(window, initialMouseX, initialMouseY)
        }
        (mc.mouseHandler as? MouseHandlerAccessor)?.let { accessor ->
            accessor.`easykeybind$setXpos`(initialMouseX)
            accessor.`easykeybind$setYpos`(initialMouseY)
        }
        parent.mouseMoved(initialScaledMouseX, initialScaledMouseY)
    }

    private fun confirmSelection(slice: RadialSlice, forceSinglePulse: Boolean = true) {
        if (!isDefaultLookupMode && !isForcedInspectMode) {
            bridge.recordRememberedSliceIndex(conflictedKey, slice.index)
        }
        KeyConflictResolver.markKeyTriggeredCooldownAndSuppressRepeat(conflictedKey)
        val conflictingIds = activeBindings.map { it.id }
        val parent = parentScreen
        if (parent != null) {
            closeAndRestoreScreen()
            bridge.triggerScreenBinding(
                keyId = slice.binding.id,
                conflictingKeyIds = conflictingIds,
                parentScreen = parent,
                physicalKey = conflictedKey,
                scanCode = pressedScanCode,
                modifiers = pressedModifiers
            )
        } else {
            closeAndRestoreScreen()
            if (slice.binding.id == KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID) {
                Minecraft.getInstance().setScreen(VisualKeybindManagerScreen(bridge))
                return
            }
            bridge.triggerSingleBinding(
                keyId = slice.binding.id,
                conflictingKeyIds = conflictingIds,
                physicalKey = conflictedKey,
                activeModifier = conflictedModifier,
                activeCustomModifier = conflictedCustomModifier,
                scanCode = pressedScanCode,
                modifiers = pressedModifiers,
                recordGrace = !isDefaultLookupMode && !isForcedInspectMode,
                forceSinglePulse = forceSinglePulse
            )
            KeyConflictResolver.resyncMovementKeys()
            KeyConflictResolver.restorePostCloseHeldMouseButtonsIfAny()
        }
    }

    private fun confirmSatelliteSelection(
        slice: RadialSlice,
        forceSinglePulse: Boolean = true,
        holdPhysicalKeyOverride: KeyCode? = null
    ) {
        val secondaryKey = slice.binding.key
        val secondaryScanCode = resolveScanCodeForKey(secondaryKey)
        KeyConflictResolver.markKeyTriggeredCooldownAndSuppressRepeat(conflictedKey)
        KeyConflictResolver.markKeyTriggeredCooldownAndSuppressRepeat(secondaryKey)
        val conflictingIds = conflictingIdsForBinding(slice.binding)
        val parent = parentScreen
        if (parent != null) {
            closeAndRestoreScreen(listOf(secondaryKey))
            bridge.triggerScreenBinding(
                keyId = slice.binding.id,
                conflictingKeyIds = conflictingIds,
                parentScreen = parent,
                physicalKey = secondaryKey,
                scanCode = secondaryScanCode,
                modifiers = pressedModifiers
            )
        } else {
            closeAndRestoreScreen(listOf(secondaryKey))
            if (slice.binding.id == KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID) {
                Minecraft.getInstance().setScreen(VisualKeybindManagerScreen(bridge))
                return
            }
            bridge.triggerSingleBinding(
                keyId = slice.binding.id,
                conflictingKeyIds = conflictingIds,
                physicalKey = secondaryKey,
                activeModifier = slice.binding.modifier,
                activeCustomModifier = slice.binding.customModifier ?: conflictedKey,
                scanCode = secondaryScanCode,
                modifiers = pressedModifiers,
                recordGrace = false,
                forceSinglePulse = forceSinglePulse,
                holdPhysicalKey = holdPhysicalKeyOverride ?: secondaryKey
            )
            KeyConflictResolver.resyncMovementKeys()
            KeyConflictResolver.restorePostCloseHeldMouseButtonsIfAny()
        }
    }

    private fun resolveScanCodeForKey(key: KeyCode): Int {
        return when (key.type) {
            KeyInputType.KEYBOARD -> GLFW.glfwGetKeyScancode(key.value).coerceAtLeast(0)
            KeyInputType.SCANCODE -> key.value
            KeyInputType.MOUSE -> 0
        }
    }

    private fun conflictingIdsForBinding(binding: KeyBindingSnapshot): List<String> {
        if (binding.key.isUnknown) return listOf(binding.id)
        val matched = allBindingsSnapshot.filter { other ->
            !other.key.isUnknown &&
                other.key.type == binding.key.type &&
                other.key.value == binding.key.value &&
                other.context.conflictsWith(binding.context)
        }.map { it.id }
        return if (binding.id in matched) matched else listOf(binding.id) + matched
    }

    private fun openContextMenuForSlice(slice: RadialSlice, anchorX: Int, anchorY: Int) {
        val latest = bridge.snapshotAllBindings()
        allBindingsSnapshot = latest
        val targetKey = if (slice.binding.key.isUnknown) conflictedKey else slice.binding.key
        val ignoredCount = getIgnoredBindingsForKey(latest, targetKey).size
        val hintCenterY = min((height - 9).toFloat(), radialCenterY + outerRadius + 14f)
        val maxBottomY = min(height - 24, (hintCenterY - 10f).toInt())
        contextMenu = ContextMenuOverlay(
            state = ContextMenuState(
                slice = slice,
                anchorX = anchorX,
                anchorY = anchorY
            ),
            allBindings = latest,
            screenWidth = width,
            screenHeight = height,
            ignoredCountForKey = ignoredCount,
            maxBottomY = maxBottomY,
            font = font
        )
        syncMouseGrabState()
    }

    private fun getIgnoredBindingsForKey(
        source: List<KeyBindingSnapshot>,
        key: KeyCode
    ): List<KeyBindingSnapshot> {
        if (key.isUnknown) return emptyList()
        return source.filter { b ->
            !b.key.isUnknown &&
                b.key.type == key.type &&
                b.key.value == key.value &&
                b.isIgnored
        }
    }

    private fun executeContextAction(
        target: KeyBindingSnapshot,
        action: ContextMenuActionType,
        quickPlan: QuickAssignPlan?
    ) {
        when (action) {
            ContextMenuActionType.SET_EXCLUSIVE -> {
                val conflictingIds = if (activeBindings.any { it.id == target.id }) {
                    activeBindings.map { it.id }
                } else {
                    conflictingIdsForBinding(target)
                }
                bridge.setExclusive(target.id, conflictingIds)
                contextMenu = null
                closeAndRestoreScreen()
            }
            ContextMenuActionType.QUICK_ASSIGN -> {
                if (quickPlan != null) {
                    val resolvedKey = KeyboardLayout.allKeys.firstOrNull {
                        it.inputType == quickPlan.key.type && it.glfwCode == quickPlan.key.value
                    }?.let {
                        KeyboardKeyInfoResolver.toKeyCode(it)
                    } ?: quickPlan.key
                    bridge.rebind(target.id, resolvedKey, quickPlan.modifier)
                    contextMenu = null
                    refreshBindingsAfterEdit(target.id, removeIfResolved = !isDefaultLookupMode && !isForcedInspectMode)
                    syncMouseGrabState()
                }
            }
            ContextMenuActionType.OPEN_VIRTUAL_KEYBOARD -> {
                contextMenu = null
                val widget = virtualKeyboard ?: VirtualKeyboardWidget(
                    targetBinding = target,
                    bridge = bridge,
                    onBindingChanged = { updatedId ->
                        refreshBindingsAfterEdit(updatedId, removeIfResolved = false)
                    },
                    onCloseRequested = {
                        virtualKeyboard = null
                        recomputeLayout()
                        syncMouseGrabState()
                    }
                )
                widget.setTarget(target)
                virtualKeyboard = widget
                recomputeLayout()
                syncMouseGrabState()
            }
            ContextMenuActionType.OPEN_IGNORED_TRIGGERS -> {
                contextMenu = null
                val latest = bridge.snapshotAllBindings()
                allBindingsSnapshot = latest
                val targetKey = if (target.key.isUnknown) conflictedKey else target.key
                val ignoredList = getIgnoredBindingsForKey(latest, targetKey)
                ignoredTriggersOverlay = IgnoredTriggersOverlay(
                    key = targetKey,
                    initialIgnoredBindings = ignoredList,
                    screenWidth = width,
                    screenHeight = height,
                    onUnignoreSingle = { item ->
                        bridge.setIgnored(item.id, false)
                        val updatedAll = bridge.snapshotAllBindings()
                        allBindingsSnapshot = updatedAll
                        ignoredTriggersOverlay?.updateBindings(getIgnoredBindingsForKey(updatedAll, targetKey))
                        refreshBindingsAfterEdit(item.id, removeIfResolved = false, addIfMissingForKey = true)
                    },
                    onUnignoreAll = { items ->
                        bridge.unignoreAll(items.map { it.id })
                        ignoredTriggersOverlay = null
                        val updatedAll = bridge.snapshotAllBindings()
                        allBindingsSnapshot = updatedAll
                        for (item in items) {
                            refreshBindingsAfterEdit(item.id, removeIfResolved = false, addIfMissingForKey = true)
                        }
                        syncMouseGrabState()
                    },
                    onClose = {
                        ignoredTriggersOverlay = null
                        syncMouseGrabState()
                    }
                )
                syncMouseGrabState()
            }
            ContextMenuActionType.RESTORE_DEFAULT -> {
                bridge.resetToDefault(target.id)
                contextMenu = null
                refreshBindingsAfterEdit(target.id, removeIfResolved = false)
                syncMouseGrabState()
            }
            ContextMenuActionType.UNBIND -> {
                bridge.unbind(target.id)
                contextMenu = null
                refreshBindingsAfterEdit(target.id, removeIfResolved = !isDefaultLookupMode)
                syncMouseGrabState()
            }
            ContextMenuActionType.TOGGLE_IGNORE -> {
                val nowIgnored = bridge.toggleIgnored(target.id)
                contextMenu = null
                if (nowIgnored && !isDefaultLookupMode && !isForcedInspectMode) {
                    refreshBindingsAfterEdit(target.id, removeIfResolved = true)
                } else {
                    refreshBindingsAfterEdit(target.id, removeIfResolved = false)
                }
                syncMouseGrabState()
            }
        }
    }

    private fun refreshBindingsAfterEdit(
        editedId: String,
        removeIfResolved: Boolean,
        addIfMissingForKey: Boolean = false
    ) {
        val latestList = bridge.snapshotAllBindings()
        allBindingsSnapshot = latestList
        val latestById = latestList.associateBy { it.id }

        val wasMainBinding = activeBindings.any { it.id == editedId }
        if (removeIfResolved && wasMainBinding) {
            activeBindings.removeAll { it.id == editedId }
            val minNeeded = if (isDefaultLookupMode || isForcedInspectMode) 1 else 2
            if (activeBindings.size < minNeeded && virtualKeyboard == null) {
                closeAndRestoreScreen()
                return
            }
        } else {
            activeBindings = activeBindings.mapNotNull { old -> latestById[old.id] }.toMutableList()
            if (addIfMissingForKey && activeBindings.none { it.id == editedId }) {
                latestById[editedId]?.let { updated ->
                    if (!updated.key.isUnknown &&
                        updated.key.type == conflictedKey.type &&
                        updated.key.value == conflictedKey.value &&
                        !updated.hasCustomModifier
                    ) {
                        activeBindings += updated
                    }
                }
            }
        }

        slices = RadialGeometry.buildSlices(activeBindings)
        satelliteBindings = computeSatelliteBindings()
        satelliteSlices = RadialGeometry.buildSlices(satelliteBindings)
        val total = totalSelectableCount()
        if (total > 0) {
            combatSelectedIndex = combatSelectedIndex.coerceIn(0, total - 1)
        } else {
            combatSelectedIndex = 0
        }
        recomputeLayout()
        virtualKeyboard?.refreshFromPlatform()
    }

    private fun isMovementKey(keyCode: Int, scanCode: Int): Boolean {
        val options = Minecraft.getInstance().options
        return options.keyUp.matches(keyCode, scanCode) ||
            options.keyDown.matches(keyCode, scanCode) ||
            options.keyLeft.matches(keyCode, scanCode) ||
            options.keyRight.matches(keyCode, scanCode) ||
            options.keyJump.matches(keyCode, scanCode) ||
            options.keyShift.matches(keyCode, scanCode) ||
            options.keySprint.matches(keyCode, scanCode)
    }
}
