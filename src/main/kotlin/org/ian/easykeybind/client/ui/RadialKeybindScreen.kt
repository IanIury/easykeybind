package org.ian.easykeybind.client.ui

import com.mojang.blaze3d.platform.InputConstants
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferUploader
import net.minecraft.ChatFormatting
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.resources.language.I18n
import net.minecraft.network.chat.Component
import net.minecraft.util.Mth
import org.ian.easykeybind.core.config.KeybindConfigStore
import org.ian.easykeybind.core.conflict.ConflictDetectionResult
import org.ian.easykeybind.core.conflict.ConflictDetector
import org.ian.easykeybind.core.conflict.QuickAssignPlan
import org.ian.easykeybind.core.conflict.RadialMouseHoldTracker
import org.ian.easykeybind.core.conflict.RememberChoiceTracker
import org.ian.easykeybind.core.keyboard.KeyboardLayout
import org.ian.easykeybind.core.model.ActionGroupDefinition
import org.ian.easykeybind.core.model.ContextMenuActionType
import org.ian.easykeybind.core.model.ContextMenuState
import org.ian.easykeybind.core.model.ContextOverrideMode
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.core.model.KeyModifierType
import org.ian.easykeybind.core.model.RadialEntry
import org.ian.easykeybind.core.model.RadialSlice
import org.ian.easykeybind.core.radial.RadialGeometry
import org.ian.easykeybind.core.radial.RadialScrollTarget
import org.ian.easykeybind.core.radial.RadialScrollTargetKind
import org.ian.easykeybind.core.radial.RadialSliceOrderHelper
import org.ian.easykeybind.core.theme.ThemeBorderStyle
import org.ian.easykeybind.mixin.MinecraftAccessor
import org.ian.easykeybind.mixin.MouseHandlerAccessor
import org.ian.easykeybind.platform.ClientPlatformAdapter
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
    private val isForcedInspectMode: Boolean = false,
    private val onCloseIgnoredBindings: List<KeyBindingSnapshot> = emptyList(),
    initialBackgroundModScreen: Screen? = null,
    initialBackgroundModScreenHoldKey: KeyCode = KeyCode.UNKNOWN,
    private val initialShowIgnoredOnly: Boolean = false,
    private val isPreviewMode: Boolean = false
) : Screen(Component.translatable("easykeybind.screen.radial.title")) {

    companion object {
        private const val HOLD_TO_GROUP_MS = 400L
    }

    private data class PendingBackgroundHandoff(
        val screen: Screen,
        val holdKey: KeyCode,
        val parentScreen: Screen?
    )

    private data class PendingOnCloseIgnoredAction(
        val binding: KeyBindingSnapshot,
        val physicalKey: KeyCode,
        val scanCode: Int,
        val modifiers: Int
    )

    private data class CombatButtonRect(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int
    ) {
        fun contains(mx: Double, my: Double): Boolean =
            mx >= x && mx <= x + width && my >= y && my <= y + height
    }

    private data class SliceDragState(
        val isSatellite: Boolean,
        val sourceIndex: Int,
        val binding: KeyBindingSnapshot,
        val entry: RadialEntry? = null,
        val startX: Double,
        val startY: Double,
        var currentX: Double,
        var currentY: Double,
        var hasDragged: Boolean = false,
        var hoverTargetIndex: Int = -1,
        var hoverStartedAtMs: Long = 0L
    )

    private val parentScreen: Screen? = parentScreen?.takeUnless { it is RadialKeybindScreen }
    private var backgroundModScreen: Screen? =
        initialBackgroundModScreen?.takeUnless { it is RadialKeybindScreen || it === this.parentScreen }
    private var backgroundModScreenHoldKey: KeyCode =
        if (backgroundModScreen != null) initialBackgroundModScreenHoldKey else KeyCode.UNKNOWN
    private var backgroundModScreenInitialized: Boolean = backgroundModScreen != null

    @Volatile
    private var isClosingRadial: Boolean = false

    @Volatile
    private var updatingBackgroundModScreen: Boolean = false

    private var handingOffBackgroundModScreen: Boolean = false
    private val pendingOnCloseIgnoredActions = ArrayList<PendingOnCloseIgnoredAction>()

    fun enqueuePendingOnCloseIgnoredActions(
        bindings: List<KeyBindingSnapshot>,
        physicalKey: KeyCode,
        scanCode: Int,
        modifiers: Int
    ) {
        if (bindings.isEmpty() || physicalKey.isUnknown) return
        for (binding in bindings) {
            if (pendingOnCloseIgnoredActions.none { it.binding.id == binding.id }) {
                pendingOnCloseIgnoredActions.add(
                    PendingOnCloseIgnoredAction(
                        binding = binding,
                        physicalKey = physicalKey,
                        scanCode = scanCode,
                        modifiers = modifiers
                    )
                )
            }
        }
    }

    private inline fun runBackgroundModScreenAction(block: () -> Unit) {
        val previous = updatingBackgroundModScreen
        updatingBackgroundModScreen = true
        try {
            block()
        } finally {
            updatingBackgroundModScreen = previous
        }
    }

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

    private val conflictedKey = conflictResult.pressedKey
    private val conflictedModifier = conflictResult.activeModifier
    private val conflictedCustomModifier = conflictResult.activeCustomModifier
    private val initialLookupIds: Set<String> = conflictResult.conflictingBindings.map { it.id }.toSet()
    private var showIgnoredOnly: Boolean = initialShowIgnoredOnly
    private var openingChildSmartRulesScreen: Boolean = false
    private var allBindingsSnapshot: List<KeyBindingSnapshot> = bridge.snapshotAllBindings()
    private val mouseHoldTracker = RadialMouseHoldTracker(detectCurrentlyPressedMouseButtons())

    private fun mainOrderTriggerKey(): String =
        RadialSliceOrderHelper.mainTriggerKey(conflictedKey, conflictedModifier, conflictedCustomModifier)

    private fun satelliteOrderTriggerKey(): String =
        RadialSliceOrderHelper.satelliteTriggerKey(conflictedKey)

    private fun resolveMainEntries(rawBindings: List<KeyBindingSnapshot>): MutableList<RadialEntry> {
        if (isDefaultLookupMode) {
            val sorted = RadialSliceOrderHelper.sortBindings(
                bindings = rawBindings,
                savedOrder = bridge.getCustomSliceOrder(mainOrderTriggerKey())
            )
            return sorted.map { b ->
                RadialEntry(
                    entryId = b.id,
                    primaryBinding = b,
                    members = listOf(b)
                )
            }.toMutableList()
        }
        return bridge.resolveRadialEntries(mainOrderTriggerKey(), rawBindings).toMutableList()
    }

    private fun computeInitialEntries(initialBindings: List<KeyBindingSnapshot>): MutableList<RadialEntry> {
        val filtered = when {
            showIgnoredOnly -> initialBindings.filter { it.isIgnored }
            isPreviewMode -> initialBindings.filter { !it.isIgnored }
            !isDefaultLookupMode && !isForcedInspectMode && bridge.isSmartRulesEnabled() -> {
                val hiddenByGroup = bridge.collectHiddenBindingIdsByGroupSmartRules(mainOrderTriggerKey(), initialBindings)
                if (hiddenByGroup.isEmpty()) initialBindings else initialBindings.filter { it.id !in hiddenByGroup }
            }
            else -> initialBindings
        }
        return resolveMainEntries(filtered)
    }

    private var activeEntries: MutableList<RadialEntry> = computeInitialEntries(conflictResult.conflictingBindings)
    private var activeBindings: MutableList<KeyBindingSnapshot> = activeEntries.flatMap { it.members }.toMutableList()

    private var slices: List<RadialSlice> = RadialGeometry.buildGroupedSlices(activeEntries)
    private var satelliteBindings: List<KeyBindingSnapshot> = computeSatelliteBindings()
    private var satelliteSlices: List<RadialSlice> = RadialGeometry.buildSlices(satelliteBindings)
    private var mainCenterIgnoredBindings: List<KeyBindingSnapshot> = computeMainCenterIgnoredBindings()
    private var satelliteCenterIgnoredBindings: List<KeyBindingSnapshot> = computeSatelliteCenterIgnoredBindings()
    private var contextMenu: ContextMenuOverlay? = null
    private var ignoredTriggersOverlay: IgnoredTriggersOverlay? = null
    private var groupEditorOverlay: GroupEditorOverlay? = null
    private var virtualKeyboard: VirtualKeyboardWidget? = null

    private var openTimestampMs: Long = System.currentTimeMillis()
    private val initialRememberedUnifiedIndex: Int? = if (!isDefaultLookupMode && !isForcedInspectMode && !isPreviewMode) {
        RememberChoiceTracker.resolveRememberedTargetIndex(
            rememberChoiceEnabled = bridge.isRememberChoice(),
            rememberedChoiceId = bridge.getRememberedChoice(mainOrderTriggerKey()),
            targets = buildScrollTargets()
        )
    } else {
        null
    }
    private val initialRememberedTarget: RadialScrollTarget? =
        initialRememberedUnifiedIndex?.let { buildScrollTargets().getOrNull(it) }
    private var hasRememberedPreselection: Boolean = initialRememberedUnifiedIndex != null
    private var hasExplicitSelection: Boolean = hasRememberedPreselection
    private var combatSelectedIndex: Int = initialRememberedUnifiedIndex ?: 0
    private var lastRenderedMainHoverIndex: Int =
        if (initialRememberedTarget?.kind == RadialScrollTargetKind.MAIN_SLICE) initialRememberedTarget.sliceIndex else -1
    private var lastRenderedSatHoverIndex: Int =
        if (initialRememberedTarget?.kind == RadialScrollTargetKind.SATELLITE_SLICE) initialRememberedTarget.sliceIndex else -1
    private var lastRenderedMainCenterHovered: Boolean =
        initialRememberedTarget?.kind == RadialScrollTargetKind.MAIN_CENTER
    private var lastRenderedSatCenterHovered: Boolean =
        initialRememberedTarget?.kind == RadialScrollTargetKind.SATELLITE_CENTER
    @Volatile
    private var retriggerTriggeredCenter: Boolean = false
    private var hasScrolledInCombat: Boolean = false
    private var hasMouseMovedSinceOpen: Boolean = false
    private var initialPointerX: Double = Double.NaN
    private var initialPointerY: Double = Double.NaN
    private val frameTimer = ModernUiRenderer.FrameTimer()
    private val hoverAnimator = ModernUiRenderer.HoverAnimator(speed = 20f)
    private val switchAnimator = ModernUiRenderer.SwitchAnimator(speed = 18f)
    private val particleSystem = ThemeParticleSystem()
    private var combatToggleRect: CombatButtonRect? = null
    private var rememberToggleRect: CombatButtonRect? = null
    private var smartRulesToggleRect: CombatButtonRect? = null
    private var editLayoutToggleRect: CombatButtonRect? = null
    private var ignoredToggleRect: CombatButtonRect? = null
    private var themesToggleRect: CombatButtonRect? = null
    private var themeOverlay: ThemeAppearanceOverlay? = null
    private var isLayoutEditMode: Boolean = false
    private var activeSliceDrag: SliceDragState? = null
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
        if (window == 0L || !KeyConflictResolver.isWindowActiveAndFocused(mc)) return false
        return KeyConflictResolver.isInputKeyPhysicallyDown(
            window,
            KeyConflictResolver.bridge.toInputKey(conflictedKey)
        )
    }

    private fun computeMainCenterIgnoredBindings(): List<KeyBindingSnapshot> {
        if (isDefaultLookupMode || conflictedKey.isUnknown) return emptyList()
        val eligible = ConflictDetector.collectEligibleIgnoredBindings(
            pressedKey = conflictedKey,
            activeModifier = conflictedModifier,
            allBindings = allBindingsSnapshot,
            isScreenOpen = parentScreen != null,
            activeCustomModifier = conflictedCustomModifier
        )
        return RadialGeometry.filterCenterTriggerableIgnored(eligible)
    }

    private fun computeSatelliteCenterIgnoredBindings(): List<KeyBindingSnapshot> {
        if (isDefaultLookupMode || conflictedCustomModifier != null || conflictedKey.isUnknown || satelliteSlices.isEmpty()) {
            return emptyList()
        }
        val eligible = ConflictDetector.collectEligibleIgnoredModifierChords(
            modifierKey = conflictedKey,
            allBindings = allBindingsSnapshot,
            isScreenOpen = parentScreen != null
        )
        return RadialGeometry.filterCenterTriggerableIgnored(eligible)
    }

    private fun recomputeCenterIgnoredBindings() {
        mainCenterIgnoredBindings = computeMainCenterIgnoredBindings()
        satelliteCenterIgnoredBindings = computeSatelliteCenterIgnoredBindings()
    }

    private fun buildScrollTargets(): List<RadialScrollTarget> {
        return RadialGeometry.buildUnifiedScrollTargets(
            mainCount = slices.size,
            includeMainCenter = !isDefaultLookupMode && mainCenterIgnoredBindings.isNotEmpty(),
            satelliteCount = if (hasSatellite) satelliteSlices.size else 0,
            includeSatelliteCenter = !isDefaultLookupMode && hasSatellite && satelliteCenterIgnoredBindings.isNotEmpty()
        )
    }

    private fun totalSelectableCount(): Int = buildScrollTargets().size

    private fun resolveUnifiedTarget(unifiedIndex: Int): RadialScrollTarget? {
        return buildScrollTargets().getOrNull(unifiedIndex)
    }

    private fun computeSatelliteBindings(): List<KeyBindingSnapshot> {
        if (conflictedCustomModifier != null || isDefaultLookupMode || conflictedKey.isUnknown) {
            return emptyList()
        }
        val raw = ConflictDetector.collectModifierChords(
            modifierKey = conflictedKey,
            allBindings = allBindingsSnapshot,
            isScreenOpen = parentScreen != null,
            includeIgnored = isForcedInspectMode || showIgnoredOnly
        ).let { list ->
            if (showIgnoredOnly) {
                list.filter { b ->
                    b.isIgnored &&
                        (isForcedInspectMode || isPreviewMode || (b.isActiveInCurrentState && ConflictDetector.isContextCompatibleWithScreenState(b, parentScreen != null)))
                }
            } else {
                list
            }
        }
        return RadialSliceOrderHelper.sortBindings(
            bindings = raw,
            savedOrder = bridge.getCustomSliceOrder(satelliteOrderTriggerKey())
        )
    }

    override fun isPauseScreen(): Boolean = false

    fun getTriggerKeyCode(): KeyCode = conflictedKey

    fun getConflictedModifier(): KeyModifierType = conflictedModifier

    fun getConflictedCustomModifier(): KeyCode? = conflictedCustomModifier

    fun getParentScreenOrNull(): Screen? = parentScreen

    fun isInLayoutEditMode(): Boolean = isLayoutEditMode

    fun isModalTextInputActive(): Boolean = groupEditorOverlay != null || themeOverlay?.hasTextFieldFocused() == true

    fun allowsSecondaryKeyPassThrough(): Boolean = !isModalTextInputActive()

    fun isClosingForExternal(): Boolean = isClosingRadial

    fun isUpdatingBackgroundModScreen(): Boolean = updatingBackgroundModScreen

    fun attachBackgroundModScreen(screen: Screen, holdKey: KeyCode = KeyCode.UNKNOWN) {
        if (screen === this || screen === parentScreen || screen === backgroundModScreen) {
            if (screen === backgroundModScreen && backgroundModScreenHoldKey.isUnknown && !holdKey.isUnknown) {
                backgroundModScreenHoldKey = holdKey
            }
            return
        }
        val previous = backgroundModScreen
        backgroundModScreen = screen
        backgroundModScreenHoldKey = holdKey
        backgroundModScreenInitialized = true
        if (previous != null && previous !== screen) {
            runCatching {
                runBackgroundModScreenAction {
                    previous.removed()
                }
            }
        }
        val mc = Minecraft.getInstance()
        val win = mc.window
        val targetW = width.takeIf { it > 0 } ?: win.guiScaledWidth
        val targetH = height.takeIf { it > 0 } ?: win.guiScaledHeight
        runCatching {
            runBackgroundModScreenAction {
                screen.added()
                screen.init(mc, targetW, targetH)
            }
        }
    }

    fun detachAndRemoveBackgroundModScreen() {
        val old = backgroundModScreen ?: return
        backgroundModScreen = null
        backgroundModScreenHoldKey = KeyCode.UNKNOWN
        backgroundModScreenInitialized = false
        runCatching {
            runBackgroundModScreenAction {
                old.removed()
            }
        }
    }

    fun onIgnoredHoldKeyReleased(
        inputType: KeyInputType,
        physicalKeyCode: Int,
        scanCode: Int,
        modifiers: Int
    ) {
        val bg = backgroundModScreen ?: return
        runCatching {
            runBackgroundModScreenAction {
                if (inputType == KeyInputType.MOUSE) {
                    val (mx, my) = currentScaledMousePosition()
                    ClientPlatformAdapter.dispatchBackgroundScreenMouseReleased(bg, mx, my, physicalKeyCode)
                } else {
                    val glfwKey = if (inputType == KeyInputType.KEYBOARD) physicalKeyCode else GLFW.GLFW_KEY_UNKNOWN
                    ClientPlatformAdapter.dispatchBackgroundScreenKeyReleased(bg, glfwKey, scanCode, modifiers)
                }
            }
        }
    }

    fun canHandleHeldChord(): Boolean {
        return !isDefaultLookupMode &&
            !isForcedInspectMode &&
            !isLayoutEditMode &&
            conflictedCustomModifier == null &&
            virtualKeyboard == null &&
            contextMenu == null &&
            ignoredTriggersOverlay == null &&
            groupEditorOverlay == null &&
            themeOverlay == null
    }

    fun markTriggerKeyReleased() {
        isTriggerKeyHeld = false
    }

    fun onWindowFocusLost() {
        isTriggerKeyHeld = false
        mouseHoldTracker.clearAll()
        restoredLeftPressedByRadial = false
        restoredRightPressedByRadial = false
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
                GLFW.GLFW_MOD_ALT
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
            groupEditorOverlay?.isMouseOver(mouseX, mouseY) == true ||
            themeOverlay?.isMouseOver(mouseX, mouseY) == true ||
            virtualKeyboard?.isMouseOver(mouseX, mouseY) == true ||
            combatToggleRect?.contains(mouseX, mouseY) == true ||
            rememberToggleRect?.contains(mouseX, mouseY) == true ||
            smartRulesToggleRect?.contains(mouseX, mouseY) == true ||
            editLayoutToggleRect?.contains(mouseX, mouseY) == true ||
            ignoredToggleRect?.contains(mouseX, mouseY) == true ||
            themesToggleRect?.contains(mouseX, mouseY) == true
    }

    fun isMouseOverBlockingOverlayAtCurrentPos(): Boolean {
        val (mx, my) = currentScaledMousePosition()
        return isBlockingOverlayAt(mx, my)
    }

    fun consumeRetriggerTriggeredCenter(): Boolean {
        val triggered = retriggerTriggeredCenter
        retriggerTriggeredCenter = false
        return triggered
    }

    fun willMiddleClickConfirmSlice(): Boolean {
        if (isLayoutEditMode || totalSelectableCount() <= 0) return false
        if (isCombatMouseGrabActive()) {
            return hasScrolledInCombat || hasRememberedPreselection
        }
        return (isCombatScrollActive() && hasScrolledInCombat) || (!hasMouseMovedSinceOpen && hasRememberedPreselection)
    }

    private fun confirmScrollTarget(target: RadialScrollTarget, forceSinglePulse: Boolean = true, holdOverride: KeyCode? = null): Boolean {
        return when (target.kind) {
            RadialScrollTargetKind.MAIN_SLICE -> {
                val slice = slices.getOrNull(target.sliceIndex) ?: return false
                confirmSelection(slice, forceSinglePulse = forceSinglePulse)
                true
            }
            RadialScrollTargetKind.SATELLITE_SLICE -> {
                val slice = satelliteSlices.getOrNull(target.sliceIndex) ?: return false
                confirmSatelliteSelection(
                    slice = slice,
                    forceSinglePulse = forceSinglePulse,
                    holdPhysicalKeyOverride = holdOverride
                )
                true
            }
            RadialScrollTargetKind.MAIN_CENTER -> {
                if (mainCenterIgnoredBindings.isEmpty()) return false
                confirmMainCenterIgnored()
                true
            }
            RadialScrollTargetKind.SATELLITE_CENTER -> {
                if (!hasSatellite || satelliteCenterIgnoredBindings.isEmpty()) return false
                confirmSatelliteCenterIgnored()
                true
            }
        }
    }

    private fun resolveExplicitRetriggerTarget(): RadialScrollTarget? {
        val totalCount = totalSelectableCount()
        if (totalCount <= 0) return null

        val combatGrabbed = isCombatMouseGrabActive()
        if (combatGrabbed) {
            if (!hasScrolledInCombat && !hasRememberedPreselection) return null
            return resolveUnifiedTarget(combatSelectedIndex)
        }

        if (isCombatScrollActive() && hasScrolledInCombat) {
            return resolveUnifiedTarget(combatSelectedIndex)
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
                return RadialScrollTarget(RadialScrollTargetKind.MAIN_SLICE, liveMainIdx)
            }
            if (!isDefaultLookupMode &&
                mainCenterIgnoredBindings.isNotEmpty() &&
                RadialGeometry.isPointInCenterHub(
                    centerX = radialCenterX.toDouble(),
                    centerY = radialCenterY.toDouble(),
                    innerRadius = innerRadius.toDouble(),
                    mouseX = mx,
                    mouseY = my
                )
            ) {
                return RadialScrollTarget(RadialScrollTargetKind.MAIN_CENTER)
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
                    return RadialScrollTarget(RadialScrollTargetKind.SATELLITE_SLICE, liveSatIdx)
                }
                if (!isDefaultLookupMode &&
                    satelliteCenterIgnoredBindings.isNotEmpty() &&
                    RadialGeometry.isPointInCenterHub(
                        centerX = satCenterX.toDouble(),
                        centerY = satCenterY.toDouble(),
                        innerRadius = satInnerRadius.toDouble(),
                        mouseX = mx,
                        mouseY = my
                    )
                ) {
                    return RadialScrollTarget(RadialScrollTargetKind.SATELLITE_CENTER)
                }
            }
            return null
        }

        if (!hasRememberedPreselection) return null
        return RememberChoiceTracker.resolveRetriggerTarget(
            rememberChoiceEnabled = bridge.isRememberChoice(),
            rememberedChoiceId = bridge.getRememberedChoice(mainOrderTriggerKey()),
            explicitTarget = null,
            targets = buildScrollTargets()
        )
    }

    fun tryHandleSameKeyRetrigger(): Boolean {
        retriggerTriggeredCenter = false
        KeyConflictResolver.markKeyTriggeredCooldownAndSuppressRepeat(conflictedKey)
        if (isLayoutEditMode) {
            return false
        }
        if (isDefaultLookupMode || isForcedInspectMode || isPreviewMode || totalSelectableCount() <= 0) {
            onClose()
            return false
        }
        val selected = resolveExplicitRetriggerTarget()
        if (selected == null) {
            hasExplicitSelection = false
            onClose()
            return false
        }
        if (selected.kind == RadialScrollTargetKind.MAIN_CENTER || selected.kind == RadialScrollTargetKind.SATELLITE_CENTER) {
            retriggerTriggeredCenter = true
        }
        return confirmScrollTarget(
            target = selected,
            forceSinglePulse = false,
            holdOverride = conflictedKey
        )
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
        if (window == 0L || !KeyConflictResolver.isWindowActiveAndFocused(mc)) return emptySet()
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
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            themeOverlay?.mouseReleased(button)
        }
        val consumed = mouseHoldTracker.consumeUiConsumedRelease(button)
        if (consumed) {
            themeOverlay?.mouseReleased(button)
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && activeSliceDrag != null) {
                val (mx, my) = currentScaledMousePosition()
                finishSliceDrag(mx, my)
            }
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
        val active = window != 0L && KeyConflictResolver.isWindowActiveAndFocused(mc)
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
        if (window == 0L || !KeyConflictResolver.isWindowActiveAndFocused(mc) ||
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
        if (!ClientPlatformAdapter.isMappingModifierActive(mapping)) {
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
        if (window == 0L || !KeyConflictResolver.isWindowActiveAndFocused(mc)) {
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
        if (window == 0L || !KeyConflictResolver.isWindowActiveAndFocused(mc) || mc.overlay != null) {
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
            !isLayoutEditMode &&
            parentScreen == null &&
            contextMenu == null &&
            ignoredTriggersOverlay == null &&
            groupEditorOverlay == null &&
            themeOverlay == null &&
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
        return window != 0L && KeyConflictResolver.isWindowActiveAndFocused(mc) &&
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
        return window != 0L && KeyConflictResolver.isWindowActiveAndFocused(mc) &&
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
        if (window == 0L || !KeyConflictResolver.isWindowActiveAndFocused(mc)) return false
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
            groupEditorOverlay == null &&
            themeOverlay == null &&
            virtualKeyboard == null
    }

    fun openContextMenuForActiveCombatSlice(): Boolean {
        if (!isCombatMouseGrabActive()) return false
        val target = resolveUnifiedTarget(combatSelectedIndex) ?: return false
        return when (target.kind) {
            RadialScrollTargetKind.MAIN_SLICE -> {
                val chosen = slices.getOrNull(target.sliceIndex) ?: return false
                val anchorX = (radialCenterX + 16).toInt()
                val anchorY = (radialCenterY - 20).toInt()
                openContextMenuForSlice(chosen, anchorX, anchorY, isSatellite = false)
                true
            }
            RadialScrollTargetKind.SATELLITE_SLICE -> {
                val chosen = satelliteSlices.getOrNull(target.sliceIndex) ?: return false
                val anchorX = (satCenterX + 16).toInt()
                val anchorY = (satCenterY - 20).toInt()
                openContextMenuForSlice(chosen, anchorX, anchorY, isSatellite = true)
                true
            }
            RadialScrollTargetKind.MAIN_CENTER,
            RadialScrollTargetKind.SATELLITE_CENTER -> {
                if (conflictedKey.isUnknown) return false
                val latest = bridge.snapshotAllBindings()
                allBindingsSnapshot = latest
                val ignoredList = getIgnoredBindingsForKey(latest, conflictedKey)
                if (ignoredList.isEmpty()) return false
                ignoredTriggersOverlay = IgnoredTriggersOverlay(
                    key = conflictedKey,
                    initialIgnoredBindings = ignoredList,
                    screenWidth = width,
                    screenHeight = height,
                    onUnignoreSingle = { item ->
                        bridge.setIgnored(item.id, false)
                        val updatedAll = bridge.snapshotAllBindings()
                        allBindingsSnapshot = updatedAll
                        ignoredTriggersOverlay?.updateBindings(getIgnoredBindingsForKey(updatedAll, conflictedKey))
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
                true
            }
        }
    }

    fun closeContextMenuFromShortcut(): Boolean {
        if (contextMenu == null) return false
        contextMenu = null
        syncMouseGrabState()
        return true
    }

    fun isCombatScrollActive(): Boolean {
        return bridge.isCombatScrollMode() &&
            !isLayoutEditMode &&
            contextMenu == null &&
            ignoredTriggersOverlay == null &&
            groupEditorOverlay == null &&
            themeOverlay == null &&
            virtualKeyboard == null &&
            totalSelectableCount() > 0
    }

    fun handleCombatScroll(yOffset: Double): Boolean {
        if (!isCombatScrollActive()) return false
        if (yOffset == 0.0) return true
        val targets = buildScrollTargets()
        if (targets.isEmpty()) return true
        combatSelectedIndex = if (!hasScrolledInCombat && !hasRememberedPreselection) {
            if (yOffset < 0.0) 0 else targets.lastIndex
        } else {
            RadialGeometry.stepUnifiedTargetIndex(
                currentIndex = combatSelectedIndex.coerceIn(0, targets.lastIndex),
                scrollYOffset = yOffset,
                targets = targets
            )
        }
        hasScrolledInCombat = true
        hasExplicitSelection = true
        return true
    }

    private fun handleTriggerInputReleased(): Boolean {
        if (isLayoutEditMode || isDefaultLookupMode || isForcedInspectMode || isPreviewMode) return false
        if (isModalTextInputActive() ||
            contextMenu != null ||
            ignoredTriggersOverlay != null ||
            groupEditorOverlay != null ||
            themeOverlay != null ||
            virtualKeyboard != null
        ) {
            return false
        }
        val targets = buildScrollTargets()
        if (targets.isEmpty()) return false
        val heldMs = System.currentTimeMillis() - openTimestampMs
        if (isCombatMouseGrabActive()) {
            if (heldMs >= 220L && hasScrolledInCombat) {
                val target = resolveUnifiedTarget(combatSelectedIndex) ?: return false
                return confirmScrollTarget(target)
            }
            return false
        }
        if (isCombatScrollActive() && hasScrolledInCombat && heldMs >= 220L) {
            val target = resolveUnifiedTarget(combatSelectedIndex)
            if (target != null && (target.kind == RadialScrollTargetKind.MAIN_CENTER || target.kind == RadialScrollTargetKind.SATELLITE_CENTER)) {
                return confirmScrollTarget(target)
            }
        }
        if (hasMouseMovedSinceOpen) {
            val (mx, my) = currentScaledMousePosition()
            if (isBlockingOverlayAt(mx, my)) return false
            if (mainCenterIgnoredBindings.isNotEmpty() &&
                RadialGeometry.isPointInCenterHub(
                    centerX = radialCenterX.toDouble(),
                    centerY = radialCenterY.toDouble(),
                    innerRadius = innerRadius.toDouble(),
                    mouseX = mx,
                    mouseY = my
                )
            ) {
                confirmMainCenterIgnored()
                return true
            }
            if (hasSatellite &&
                satelliteCenterIgnoredBindings.isNotEmpty() &&
                RadialGeometry.isPointInCenterHub(
                    centerX = satCenterX.toDouble(),
                    centerY = satCenterY.toDouble(),
                    innerRadius = satInnerRadius.toDouble(),
                    mouseX = mx,
                    mouseY = my
                )
            ) {
                confirmSatelliteCenterIgnored()
                return true
            }
        }
        return false
    }

    fun onTriggerKeyReleased(glfwKey: Int, scanCode: Int): Boolean {
        if (!isTriggeredByKey(glfwKey, scanCode)) return false
        markTriggerKeyReleased()
        return handleTriggerInputReleased()
    }

    fun onTriggerMouseReleased(button: Int): Boolean {
        if (!isTriggeredByMouseButton(button)) return false
        markTriggerKeyReleased()
        return handleTriggerInputReleased()
    }

    override fun init() {
        super.init()
        openingChildSmartRulesScreen = false
        allBindingsSnapshot = bridge.snapshotAllBindings()
        satelliteBindings = computeSatelliteBindings()
        satelliteSlices = RadialGeometry.buildSlices(satelliteBindings)
        recomputeCenterIgnoredBindings()
        if (totalSelectableCount() > 0) {
            combatSelectedIndex = combatSelectedIndex.coerceIn(0, totalSelectableCount() - 1)
        } else {
            combatSelectedIndex = 0
        }
        recomputeLayout()
        backgroundModScreen?.let { bg ->
            val mc = Minecraft.getInstance()
            if (!backgroundModScreenInitialized) {
                backgroundModScreenInitialized = true
                runCatching {
                    runBackgroundModScreenAction {
                        bg.added()
                        bg.init(mc, width, height)
                    }
                }
            } else if (bg.width != width || bg.height != height) {
                runCatching {
                    runBackgroundModScreenAction {
                        bg.resize(mc, width, height)
                    }
                }
            }
        }
        syncMouseGrabState()
        restorePreHeldMouseMappings()
    }

    override fun resize(minecraft: Minecraft, width: Int, height: Int) {
        super.resize(minecraft, width, height)
        themeOverlay?.updateScreenSize(width, height)
        backgroundModScreen?.let { bg ->
            runCatching {
                runBackgroundModScreenAction {
                    bg.resize(minecraft, width, height)
                }
            }
        }
    }

    override fun tick() {
        super.tick()
        backgroundModScreen?.let { bg ->
            runCatching {
                runBackgroundModScreenAction {
                    bg.tick()
                }
            }
        }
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
            val topRightPillsBottom = 68f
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
        val bgScreen = backgroundModScreen
        if (parent != null) {
            guiGraphics.flush()
            guiGraphics.pose().pushPose()
            parent.render(guiGraphics, -1, -1, partialTick)
            guiGraphics.pose().popPose()
            guiGraphics.flush()
            RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX)
            this.renderBlurredBackground(partialTick)
            guiGraphics.fill(0, 0, width, height, UiTheme.BACKDROP_SCRIM)
        }
        if (bgScreen != null) {
            guiGraphics.flush()
            guiGraphics.pose().pushPose()
            runCatching {
                runBackgroundModScreenAction {
                    bgScreen.render(guiGraphics, -1, -1, partialTick)
                }
            }
            guiGraphics.pose().popPose()
            guiGraphics.flush()
            RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX)
        }
        if (parent == null) {
            guiGraphics.fill(0, 0, width, height, ModernUiRenderer.withAlpha(UiTheme.BACKDROP_SCRIM, 0.28f))
        }
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)

        val dt = frameTimer.nextDeltaSeconds()
        val elapsed = (System.currentTimeMillis() - openTimestampMs).coerceIn(0L, 140L)
        val rawT = elapsed / 140f
        val animScale = 0.86f + 0.14f * (1f - (1f - rawT) * (1f - rawT))

        val curInner = innerRadius * animScale
        val curOuter = outerRadius * animScale
        val curSatInner = satInnerRadius * animScale
        val curSatOuter = satOuterRadius * animScale
        val satActive = hasSatellite

        activeSliceDrag?.let { drag ->
            drag.currentX = mouseX.toDouble()
            drag.currentY = mouseY.toDouble()
            if (!drag.hasDragged && hypot(drag.currentX - drag.startX, drag.currentY - drag.startY) > 4.0) {
                drag.hasDragged = true
            }
        }

        val combatGrabbed = isCombatMouseGrabActive()
        val blockingOverlayHovered =
            contextMenu?.isMouseOver(mouseX.toDouble(), mouseY.toDouble()) == true ||
                ignoredTriggersOverlay?.isMouseOver(mouseX.toDouble(), mouseY.toDouble()) == true ||
                groupEditorOverlay?.isMouseOver(mouseX.toDouble(), mouseY.toDouble()) == true ||
                themeOverlay?.isMouseOver(mouseX.toDouble(), mouseY.toDouble()) == true ||
                virtualKeyboard?.isMouseOver(mouseX.toDouble(), mouseY.toDouble()) == true ||
                combatToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true ||
                rememberToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true ||
                smartRulesToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true ||
                editLayoutToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true ||
                ignoredToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true ||
                themesToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true

        val dragState = activeSliceDrag
        val dragTargetMainIdx = if (dragState != null && !dragState.isSatellite && slices.size > 1 && !blockingOverlayHovered) {
            val hit = RadialGeometry.hitTestSlice(
                centerX = radialCenterX.toDouble(),
                centerY = radialCenterY.toDouble(),
                innerRadius = curInner.toDouble(),
                outerRadius = (curOuter * 1.18f).toDouble(),
                sliceCount = slices.size,
                mouseX = mouseX.toDouble(),
                mouseY = mouseY.toDouble()
            )
            if (hit in slices.indices && hit != dragState.sourceIndex) hit else -1
        } else {
            -1
        }
        val dragTargetSatIdx = if (dragState != null && dragState.isSatellite && satActive && satelliteSlices.size > 1 && !blockingOverlayHovered) {
            val hit = RadialGeometry.hitTestSlice(
                centerX = satCenterX.toDouble(),
                centerY = satCenterY.toDouble(),
                innerRadius = curSatInner.toDouble(),
                outerRadius = (curSatOuter * 1.18f).toDouble(),
                sliceCount = satelliteSlices.size,
                mouseX = mouseX.toDouble(),
                mouseY = mouseY.toDouble()
            )
            if (hit in satelliteSlices.indices && hit != dragState.sourceIndex) hit else -1
        } else {
            -1
        }

        val nowMs = System.currentTimeMillis()
        val canGroupDraggedPair = !isDefaultLookupMode &&
            dragState != null &&
            !dragState.isSatellite &&
            dragTargetMainIdx in slices.indices
        if (dragState != null && !dragState.isSatellite) {
            if (canGroupDraggedPair) {
                if (dragState.hoverTargetIndex != dragTargetMainIdx) {
                    dragState.hoverTargetIndex = dragTargetMainIdx
                    dragState.hoverStartedAtMs = nowMs
                }
            } else if (dragState.hoverTargetIndex != -1) {
                dragState.hoverTargetIndex = -1
                dragState.hoverStartedAtMs = 0L
            }
        }
        val holdToGroupElapsedMs = if (canGroupDraggedPair && dragState.hoverStartedAtMs > 0L) {
            (nowMs - dragState.hoverStartedAtMs).coerceAtLeast(0L)
        } else {
            0L
        }
        val isHoldToGroupReady = canGroupDraggedPair && holdToGroupElapsedMs >= HOLD_TO_GROUP_MS
        val holdToGroupProgress = if (canGroupDraggedPair) {
            (holdToGroupElapsedMs.toFloat() / HOLD_TO_GROUP_MS.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

        val mouseHoverAllowed = hasMouseMovedSinceOpen || hasRememberedPreselection
        val mouseHoverMainIndex = when {
            slices.isEmpty() -> -1
            dragState != null -> dragTargetMainIdx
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
            dragState != null -> dragTargetSatIdx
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

        val mainCenterInteractive = !isDefaultLookupMode && mainCenterIgnoredBindings.isNotEmpty()
        val satCenterInteractive = !isDefaultLookupMode && satActive && satelliteCenterIgnoredBindings.isNotEmpty()

        val mouseHoverMainCenter = mainCenterInteractive &&
            dragState == null &&
            !combatGrabbed &&
            !blockingOverlayHovered &&
            hasMouseMovedSinceOpen &&
            mouseHoverMainIndex < 0 &&
            mouseHoverSatIndex < 0 &&
            RadialGeometry.isPointInCenterHub(
                centerX = radialCenterX.toDouble(),
                centerY = radialCenterY.toDouble(),
                innerRadius = curInner.toDouble(),
                mouseX = mouseX.toDouble(),
                mouseY = mouseY.toDouble()
            )

        val mouseHoverSatCenter = satCenterInteractive &&
            dragState == null &&
            !combatGrabbed &&
            !blockingOverlayHovered &&
            hasMouseMovedSinceOpen &&
            mouseHoverMainIndex < 0 &&
            mouseHoverSatIndex < 0 &&
            !mouseHoverMainCenter &&
            RadialGeometry.isPointInCenterHub(
                centerX = satCenterX.toDouble(),
                centerY = satCenterY.toDouble(),
                innerRadius = curSatInner.toDouble(),
                mouseX = mouseX.toDouble(),
                mouseY = mouseY.toDouble()
            )

        val totalCount = totalSelectableCount()
        val usePreselectedInNormalMode =
            dragState == null &&
                totalCount > 0 &&
                !combatGrabbed &&
                !blockingOverlayHovered &&
                ((isCombatScrollActive() && hasScrolledInCombat) ||
                    (!hasMouseMovedSinceOpen && hasRememberedPreselection && mouseHoverSatIndex < 0))

        var hoveredIndex = -1
        var hoveredSatelliteIndex = -1
        var hoveredMainCenter = false
        var hoveredSatCenter = false
        if (dragState != null) {
            hoveredIndex = dragTargetMainIdx
            hoveredSatelliteIndex = dragTargetSatIdx
        } else if (combatGrabbed) {
            if (hasScrolledInCombat || hasRememberedPreselection) {
                when (val resolved = resolveUnifiedTarget(combatSelectedIndex)) {
                    null -> Unit
                    else -> when (resolved.kind) {
                        RadialScrollTargetKind.MAIN_SLICE -> hoveredIndex = resolved.sliceIndex
                        RadialScrollTargetKind.MAIN_CENTER -> hoveredMainCenter = true
                        RadialScrollTargetKind.SATELLITE_SLICE -> hoveredSatelliteIndex = resolved.sliceIndex
                        RadialScrollTargetKind.SATELLITE_CENTER -> hoveredSatCenter = true
                    }
                }
            }
        } else if (usePreselectedInNormalMode) {
            when (val resolved = resolveUnifiedTarget(combatSelectedIndex)) {
                null -> Unit
                else -> when (resolved.kind) {
                    RadialScrollTargetKind.MAIN_SLICE -> hoveredIndex = resolved.sliceIndex
                    RadialScrollTargetKind.MAIN_CENTER -> hoveredMainCenter = true
                    RadialScrollTargetKind.SATELLITE_SLICE -> hoveredSatelliteIndex = resolved.sliceIndex
                    RadialScrollTargetKind.SATELLITE_CENTER -> hoveredSatCenter = true
                }
            }
        } else if (!blockingOverlayHovered) {
            hoveredIndex = mouseHoverMainIndex
            hoveredSatelliteIndex = if (hoveredIndex >= 0) -1 else mouseHoverSatIndex
            hoveredMainCenter = mouseHoverMainCenter
            hoveredSatCenter = mouseHoverSatCenter
        }
        lastRenderedMainHoverIndex = hoveredIndex
        lastRenderedSatHoverIndex = hoveredSatelliteIndex
        lastRenderedMainCenterHovered = hoveredMainCenter
        lastRenderedSatCenterHovered = hoveredSatCenter
        hasExplicitSelection = (hoveredIndex in slices.indices) ||
            (satActive && hoveredSatelliteIndex in satelliteSlices.indices) ||
            hoveredMainCenter ||
            hoveredSatCenter

        val freeLookEnabled = bridge.isCombatScrollMode()

        // 0. Optional Theme Particle Engine (O(1) pre-allocated <= 24 particles behind radial disc)
        particleSystem.updateAndRender(
            guiGraphics = guiGraphics,
            screenWidth = width,
            screenHeight = height,
            centerX = radialCenterX,
            centerY = radialCenterY,
            outerRadius = curOuter,
            dt = dt
        )

        // 1. Layer 1: Soft outer drop shadow + Slices (with smooth Mth.lerp hover brightness & radius expansion)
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
                argbColor = UiTheme.RADIAL_SLICE_BG
            )
        } else {
            for (slice in slices) {
                val isDragSource = dragState != null && !dragState.isSatellite && slice.index == dragState.sourceIndex
                val isDragTarget = dragState != null && !dragState.isSatellite && slice.index == dragTargetMainIdx
                val isHovered = if (dragState != null) isDragTarget else slice.index == hoveredIndex
                val isIgnored = if (slice.isGroup) slice.members.all { it.isIgnored } else slice.binding.isIgnored
                val hoverT = hoverAnimator.step("main_slice_${slice.index}", isHovered, dt)
                val sliceOuter = when {
                    isDragSource -> curOuter
                    isDragTarget -> curOuter + 5.5f
                    else -> curOuter + 4.5f * hoverT
                }

                val normalFill = when {
                    isDragSource -> ModernUiRenderer.withAlpha(UiTheme.PANEL_BG_BASE, 0.48f)
                    isIgnored -> UiTheme.RADIAL_SLICE_IGNORED_BG
                    slice.isGroup -> UiTheme.RADIAL_SLICE_GROUP_BG
                    else -> UiTheme.RADIAL_SLICE_BG
                }
                val hoverFill = when {
                    isDragTarget && isHoldToGroupReady -> 0xE60B3B2E.toInt()
                    isDragTarget -> 0xE22A1B4A.toInt()
                    isIgnored -> 0xDA4A3216.toInt()
                    freeLookEnabled -> 0xDA382214.toInt()
                    slice.isGroup -> UiTheme.RADIAL_SLICE_GROUP_HOVER
                    else -> UiTheme.RADIAL_SLICE_HOVER
                }
                val fillColor = ModernUiRenderer.lerpColor(hoverT, normalFill, hoverFill)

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

                if (isDragTarget) {
                    val ringColor = if (isHoldToGroupReady) UiTheme.EMERALD_BRIGHT else UiTheme.PURPLE_BRIGHT
                    RadialRenderUtils.drawSmoothArcRing(
                        guiGraphics = guiGraphics,
                        centerX = radialCenterX,
                        centerY = radialCenterY,
                        radius = sliceOuter,
                        coreThickness = if (isHoldToGroupReady) 3.0f else 2.6f,
                        startAngleRad = slice.startAngleRad,
                        endAngleRad = slice.endAngleRad,
                        argbColor = ringColor
                    )
                    if (!isHoldToGroupReady && holdToGroupProgress > 0.06f) {
                        val progEnd = slice.startAngleRad + (slice.endAngleRad - slice.startAngleRad) * holdToGroupProgress
                        RadialRenderUtils.drawSmoothArcRing(
                            guiGraphics = guiGraphics,
                            centerX = radialCenterX,
                            centerY = radialCenterY,
                            radius = sliceOuter - 2.6f,
                            coreThickness = 2.0f,
                            startAngleRad = slice.startAngleRad,
                            endAngleRad = progEnd,
                            argbColor = UiTheme.EMERALD_BRIGHT
                        )
                    }
                } else if (hoverT > 0.02f && !isDragSource) {
                    val accent = when {
                        isIgnored -> UiTheme.GOLD_ACCENT
                        isLayoutEditMode -> UiTheme.PURPLE_ACCENT
                        freeLookEnabled -> UiTheme.AMBER_ACCENT
                        slice.isGroup -> UiTheme.PURPLE_BRIGHT
                        else -> UiTheme.CYAN_ACCENT
                    }
                    RadialRenderUtils.drawSmoothArcRing(
                        guiGraphics = guiGraphics,
                        centerX = radialCenterX,
                        centerY = radialCenterY,
                        radius = sliceOuter,
                        coreThickness = 2.0f,
                        startAngleRad = slice.startAngleRad,
                        endAngleRad = slice.endAngleRad,
                        argbColor = ModernUiRenderer.withAlpha(accent, hoverT)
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
                    coreThickness = 1.0f,
                    argbColor = UiTheme.RADIAL_DIVIDER
                )
            }
        }

        // 3. Layer 3: Outer ring, optional custom radial_overlay.png, & Center Hub ring overlay
        val pulseWave = if (UiTheme.PULSE_ANIMATION && !isLayoutEditMode) {
            ((sin((nowMs / 1000.0) * 2.6) + 1.0) * 0.5).toFloat()
        } else {
            0.5f
        }
        val mainRingThickness = when (UiTheme.BORDER_STYLE) {
            ThemeBorderStyle.THIN -> 1.1f
            ThemeBorderStyle.MEDIUM -> 1.65f
            ThemeBorderStyle.GLOW -> 1.95f
        }
        val mainRingColor = if (isLayoutEditMode) 0x88C084FC.toInt() else UiTheme.RADIAL_OUTER_RING
        if (UiTheme.BORDER_GLOW && !isLayoutEditMode) {
            val glowHue = if (freeLookEnabled) UiTheme.AMBER_ACCENT else UiTheme.CYAN_ACCENT
            RadialRenderUtils.drawSmoothArcRing(
                guiGraphics = guiGraphics,
                centerX = radialCenterX,
                centerY = radialCenterY,
                radius = curOuter + 0.8f,
                coreThickness = 3.8f,
                startAngleRad = 0.0,
                endAngleRad = PI * 2.0,
                argbColor = ModernUiRenderer.withAlpha(glowHue, 0.24f)
            )
        }
        RadialRenderUtils.drawSmoothArcRing(
            guiGraphics = guiGraphics,
            centerX = radialCenterX,
            centerY = radialCenterY,
            radius = curOuter,
            coreThickness = mainRingThickness,
            startAngleRad = 0.0,
            endAngleRad = PI * 2.0,
            argbColor = mainRingColor
        )
        if (UiTheme.PULSE_ANIMATION && !isLayoutEditMode) {
            val outerGlowColor = if (freeLookEnabled) UiTheme.AMBER_ACCENT else UiTheme.CYAN_ACCENT
            RadialRenderUtils.drawSmoothArcRing(
                guiGraphics = guiGraphics,
                centerX = radialCenterX,
                centerY = radialCenterY,
                radius = curOuter + 2.2f,
                coreThickness = 1.1f,
                startAngleRad = 0.0,
                endAngleRad = PI * 2.0,
                argbColor = ModernUiRenderer.withAlpha(outerGlowColor, 0.12f + 0.18f * pulseWave)
            )
        }

        if (isLayoutEditMode) {
            val nowSec = nowMs / 1000.0
            val pulseAlpha = (0.58f + 0.34f * ((sin(nowSec * 3.8) + 1.0) * 0.5).toFloat()).coerceIn(0.4f, 0.95f)
            RadialRenderUtils.drawSmoothDashedArcRing(
                guiGraphics = guiGraphics,
                centerX = radialCenterX,
                centerY = radialCenterY,
                radius = curOuter + 5.0f,
                coreThickness = 1.6f,
                dashCount = 30,
                dutyCycle = 0.52f,
                rotationOffsetRad = (nowSec * 0.15) % (PI * 2.0),
                argbColor = ModernUiRenderer.withAlpha(UiTheme.PURPLE_BRIGHT, pulseAlpha)
            )
        }

        // Optional custom theme radial overlay texture (zero per-frame disk I/O via ThemeTextureCache)
        ThemeTextureCache.getTexture(UiTheme.ACTIVE_THEME.baseThemeId, ThemeTextureSlot.RADIAL_OVERLAY)?.let { overlayTex ->
            ThemeTextureCache.blitCentered(
                guiGraphics = guiGraphics,
                tex = overlayTex,
                centerX = radialCenterX,
                centerY = radialCenterY,
                targetWidth = curOuter * 2.15f,
                targetHeight = curOuter * 2.15f,
                alpha = 0.92f
            )
        }

        val mainCenterHoverT = hoverAnimator.step("main_center_hub", hoveredMainCenter && mainCenterInteractive, dt)
        val centerHubRadius = curInner * Mth.lerp(mainCenterHoverT, 1.0f, 1.08f)

        val baseHubFill = when {
            isLayoutEditMode -> 0xF2190E2B.toInt()
            freeLookEnabled -> 0xF21B110A.toInt()
            else -> UiTheme.RADIAL_HUB_BG
        }
        val hubFill = if (mainCenterHoverT > 0.01f) {
            ModernUiRenderer.lerpColor(mainCenterHoverT, baseHubFill, 0xF22D210B.toInt())
        } else {
            baseHubFill
        }
        val baseHubBorder = when {
            isLayoutEditMode -> 0xEEC084FC.toInt()
            freeLookEnabled -> 0xEEFB923C.toInt()
            else -> ModernUiRenderer.withAlpha(
                UiTheme.CYAN_ACCENT,
                if (UiTheme.PULSE_ANIMATION) (0.74f + 0.22f * pulseWave) else 0.92f
            )
        }
        val hubBorder = if (mainCenterHoverT > 0.01f) {
            ModernUiRenderer.lerpColor(mainCenterHoverT, baseHubBorder, UiTheme.GOLD_ACCENT)
        } else {
            baseHubBorder
        }

        if (mainCenterHoverT > 0.04f) {
            RadialRenderUtils.drawSmoothArcRing(
                guiGraphics = guiGraphics,
                centerX = radialCenterX,
                centerY = radialCenterY,
                radius = centerHubRadius + 2.4f,
                coreThickness = 2.0f,
                startAngleRad = 0.0,
                endAngleRad = PI * 2.0,
                argbColor = ModernUiRenderer.withAlpha(UiTheme.GOLD_ACCENT, 0.34f * mainCenterHoverT)
            )
        }

        RadialRenderUtils.drawSmoothCircle(
            guiGraphics = guiGraphics,
            centerX = radialCenterX,
            centerY = radialCenterY,
            radius = centerHubRadius,
            argbColor = hubFill
        )
        RadialRenderUtils.drawSmoothArcRing(
            guiGraphics = guiGraphics,
            centerX = radialCenterX,
            centerY = radialCenterY,
            radius = centerHubRadius,
            coreThickness = 1.7f + 0.8f * mainCenterHoverT,
            startAngleRad = 0.0,
            endAngleRad = PI * 2.0,
            argbColor = hubBorder
        )

        // Smooth pointer indicator arc right inside the center hub edge
        if (hoveredIndex >= 0) {
            val pointerAngle = if (combatGrabbed || usePreselectedInNormalMode) {
                slices[hoveredIndex].midAngleRad
            } else {
                val dx = (mouseX - radialCenterX).toDouble()
                val dy = (mouseY - radialCenterY).toDouble()
                if (hypot(dx, dy) >= centerHubRadius * 0.45) atan2(dy, dx) else null
            }
            if (pointerAngle != null) {
                RadialRenderUtils.drawSmoothArcRing(
                    guiGraphics = guiGraphics,
                    centerX = radialCenterX,
                    centerY = radialCenterY,
                    radius = centerHubRadius - 3.2f,
                    coreThickness = 2.0f,
                    startAngleRad = pointerAngle - 0.36,
                    endAngleRad = pointerAngle + 0.36,
                    argbColor = when {
                        isLayoutEditMode -> 0xFFE9D5FF.toInt()
                        freeLookEnabled || combatGrabbed -> 0xFFFDBA74.toInt()
                        else -> UiTheme.CYAN_TEXT
                    }
                )
            }
        }

        // 4. Layer 4: Slice icons (stacked for groups), 2-line wrapped full labels, [xN] / [Ignored] tags & Center Keycap/Mouse
        if (slices.isEmpty()) {
            val emptyMsg = Component.translatable(
                if (showIgnoredOnly) "easykeybind.radial.empty_ignored" else "easykeybind.radial.empty_forced"
            ).string
            RadialRenderUtils.drawCrispShadowedCenteredText(
                guiGraphics = guiGraphics,
                font = font,
                text = emptyMsg,
                centerX = radialCenterX,
                centerY = radialCenterY + (curInner + curOuter) * 0.5f,
                scale = 0.85f,
                color = UiTheme.TEXT_MUTED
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
                val isDragSource = dragState != null && !dragState.isSatellite && slice.index == dragState.sourceIndex
                val isDragTarget = dragState != null && !dragState.isSatellite && slice.index == dragTargetMainIdx
                val isHovered = if (dragState != null) isDragTarget else slice.index == hoveredIndex
                val isIgnored = if (slice.isGroup) slice.members.all { it.isIgnored } else slice.binding.isIgnored
                val hasBottomBadge = slice.isGroup || isIgnored
                val (lx, ly) = RadialGeometry.pointOnCircle(
                    radialCenterX.toDouble(),
                    radialCenterY.toDouble(),
                    labelRadius,
                    slice.midAngleRad
                )

                val fullTitle = formatSliceDisplayTitle(slice)
                val lines = RadialRenderUtils.wrapTwoLines(font, fullTitle, maxWrapUnscaled)
                val maxLineW = lines.maxOfOrNull { font.width(it) }?.coerceAtLeast(1) ?: 1
                val textScale = min(baseScale, targetScreenW / maxLineW.toFloat()).coerceAtLeast(0.48f)

                val maxIconSize = ((curOuter - curInner) * 0.34f).toInt().coerceIn(11, 22)
                val iconOffsetY = when {
                    lines.size >= 2 && hasBottomBadge -> 12.0f
                    lines.size >= 2 -> 9.5f
                    hasBottomBadge -> 9.0f
                    else -> 6.5f
                }
                val iconAlpha = when {
                    isDragSource -> 0.25f
                    isIgnored -> if (isHovered) 0.78f else 0.48f
                    isHovered -> 0.98f
                    else -> 0.84f
                }
                if (slice.isGroup) {
                    renderStackedModIcons(
                        guiGraphics = guiGraphics,
                        members = slice.members,
                        centerX = lx.toInt(),
                        centerY = (ly - iconOffsetY).toInt(),
                        maxBoxSize = maxIconSize,
                        alpha = iconAlpha
                    )
                } else {
                    RadialRenderUtils.drawInscribedModIcon(
                        guiGraphics = guiGraphics,
                        icon = ModIconCache.getIcon(slice.binding.modId),
                        centerX = lx.toInt(),
                        centerY = (ly - iconOffsetY).toInt(),
                        maxBoxW = maxIconSize,
                        maxBoxH = maxIconSize,
                        alpha = iconAlpha
                    )
                }

                val textColor = when {
                    isDragSource -> ModernUiRenderer.withAlpha(UiTheme.TEXT_MUTED, 0.35f)
                    isIgnored -> if (isHovered) UiTheme.GOLD_TEXT else UiTheme.TEXT_SECONDARY
                    isHovered -> UiTheme.TEXT_PRIMARY
                    else -> ModernUiRenderer.lerpColor(0.35f, UiTheme.TEXT_PRIMARY, UiTheme.TEXT_SECONDARY)
                }
                if (lines.size == 1) {
                    if (!isDragSource) {
                        RadialRenderUtils.drawCrispShadowedCenteredText(
                            guiGraphics = guiGraphics,
                            font = font,
                            text = lines[0],
                            centerX = lx.toFloat(),
                            centerY = (ly + if (hasBottomBadge) 4.8f else 7.5f).toFloat(),
                            scale = textScale,
                            color = textColor
                        )
                    } else {
                        RadialRenderUtils.drawScaledCenteredText(
                            guiGraphics = guiGraphics,
                            font = font,
                            text = lines[0],
                            centerX = lx.toFloat(),
                            centerY = (ly + if (hasBottomBadge) 4.8f else 7.5f).toFloat(),
                            scale = textScale,
                            color = textColor,
                            shadow = false
                        )
                    }
                } else if (lines.size >= 2) {
                    val firstLineY = (ly + if (hasBottomBadge) 1.2f else 4f).toFloat()
                    val lineStep = (font.lineHeight * textScale + 0.8f).coerceIn(6.2f, 8.2f)
                    if (!isDragSource) {
                        RadialRenderUtils.drawCrispShadowedCenteredText(
                            guiGraphics = guiGraphics,
                            font = font,
                            text = lines[0],
                            centerX = lx.toFloat(),
                            centerY = firstLineY,
                            scale = textScale,
                            color = textColor
                        )
                        RadialRenderUtils.drawCrispShadowedCenteredText(
                            guiGraphics = guiGraphics,
                            font = font,
                            text = lines[1],
                            centerX = lx.toFloat(),
                            centerY = firstLineY + lineStep,
                            scale = textScale,
                            color = textColor
                        )
                    } else {
                        RadialRenderUtils.drawScaledCenteredText(
                            guiGraphics = guiGraphics,
                            font = font,
                            text = lines[0],
                            centerX = lx.toFloat(),
                            centerY = firstLineY,
                            scale = textScale,
                            color = textColor,
                            shadow = false
                        )
                        RadialRenderUtils.drawScaledCenteredText(
                            guiGraphics = guiGraphics,
                            font = font,
                            text = lines[1],
                            centerX = lx.toFloat(),
                            centerY = firstLineY + lineStep,
                            scale = textScale,
                            color = textColor,
                            shadow = false
                        )
                    }
                }

                if (slice.isGroup && !isDragSource) {
                    val countText = "x${slice.members.size}"
                    val badgeScale = 0.56f
                    val badgeW = max(16, (font.width(countText) * badgeScale).roundToInt() + 7)
                    val badgeH = 9
                    val badgeY = if (lines.size >= 2) (ly + 14.5f).roundToInt() else (ly + 10.5f).roundToInt()
                    if (isIgnored) {
                        val tagScale = 0.54f
                        val tagW = (font.width(ignoredTag) * tagScale).roundToInt()
                        val gap = 3
                        val totalW = badgeW + gap + tagW
                        val startX = (lx - totalW * 0.5f).roundToInt()
                        ModernUiRenderer.drawPillBadge(
                            guiGraphics = guiGraphics,
                            font = font,
                            text = countText,
                            x = startX,
                            y = badgeY,
                            w = badgeW,
                            h = badgeH,
                            bgColor = UiTheme.PURPLE_FILL_SOFT,
                            borderColor = if (isHovered) UiTheme.PURPLE_BRIGHT else UiTheme.PURPLE_BORDER,
                            textColor = UiTheme.PURPLE_TEXT,
                            scale = badgeScale
                        )
                        RadialRenderUtils.drawCrispShadowedCenteredText(
                            guiGraphics = guiGraphics,
                            font = font,
                            text = ignoredTag,
                            centerX = (startX + badgeW + gap + tagW * 0.5f),
                            centerY = badgeY + badgeH * 0.5f,
                            scale = tagScale,
                            color = UiTheme.GOLD_ACCENT
                        )
                    } else {
                        ModernUiRenderer.drawPillBadge(
                            guiGraphics = guiGraphics,
                            font = font,
                            text = countText,
                            x = (lx - badgeW * 0.5f).roundToInt(),
                            y = badgeY,
                            w = badgeW,
                            h = badgeH,
                            bgColor = UiTheme.PURPLE_FILL_SOFT,
                            borderColor = if (isHovered) UiTheme.PURPLE_BRIGHT else UiTheme.PURPLE_BORDER,
                            textColor = UiTheme.PURPLE_TEXT,
                            scale = badgeScale
                        )
                    }
                } else if (isIgnored && !isDragSource) {
                    val tagY = if (lines.size >= 2) (ly + 17.5f).toFloat() else (ly + 14.5f).toFloat()
                    RadialRenderUtils.drawCrispShadowedCenteredText(
                        guiGraphics = guiGraphics,
                        font = font,
                        text = ignoredTag,
                        centerX = lx.toFloat(),
                        centerY = tagY,
                        scale = 0.60f,
                        color = UiTheme.GOLD_ACCENT
                    )
                }

                if (isLayoutEditMode && !isDragSource) {
                    val (hx, hy) = RadialGeometry.pointOnCircle(
                        radialCenterX.toDouble(),
                        radialCenterY.toDouble(),
                        (curInner + 8.5f).toDouble(),
                        slice.midAngleRad
                    )
                    val handleColor = if (isHovered || isDragTarget) {
                        UiTheme.PURPLE_TEXT
                    } else {
                        ModernUiRenderer.withAlpha(UiTheme.PURPLE_BRIGHT, 0.78f)
                    }
                    ModernUiIcons.drawTintedIcon(
                        guiGraphics = guiGraphics,
                        texture = ModernUiIcons.GRIP,
                        centerX = hx.toFloat(),
                        centerY = hy.toFloat(),
                        size = 8.5f,
                        tintArgb = handleColor
                    )
                }
            }
        }

        // Optional custom center frame texture behind keycap/mouse icon
        ThemeTextureCache.getTexture(UiTheme.ACTIVE_THEME.baseThemeId, ThemeTextureSlot.CENTER_FRAME)?.let { frameTex ->
            ThemeTextureCache.blitCentered(
                guiGraphics = guiGraphics,
                tex = frameTex,
                centerX = radialCenterX,
                centerY = radialCenterY,
                targetWidth = centerHubRadius * 2.25f,
                targetHeight = centerHubRadius * 2.25f,
                alpha = 0.94f
            )
        }

        // Center Hub: Stylized vector Mouse Icon when key is a mouse button, else 3D physical keycap badge
        renderCenterHubKey(
            guiGraphics = guiGraphics,
            curInner = curInner,
            freeLookEnabled = freeLookEnabled,
            centerHoverT = mainCenterHoverT,
            centerIgnoredCount = if (isDefaultLookupMode) 0 else mainCenterIgnoredBindings.size
        )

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
                hoveredSatCenter = hoveredSatCenter,
                dragState = dragState,
                dragTargetSatIdx = dragTargetSatIdx,
                combatGrabbed = combatGrabbed,
                freeLookEnabled = freeLookEnabled,
                usePreselectedInNormalMode = usePreselectedInNormalMode,
                dt = dt
            )
        }

        // Top-Center Compact Pill + Left-Side Description Panel when hovering a main/satellite slice or center ignored button
        val inspectedSlice = when {
            dragTargetMainIdx in slices.indices -> slices[dragTargetMainIdx]
            satActive && dragTargetSatIdx in satelliteSlices.indices -> satelliteSlices[dragTargetSatIdx]
            dragState != null -> {
                if (dragState.isSatellite) {
                    satelliteSlices.getOrNull(dragState.sourceIndex)
                } else {
                    slices.getOrNull(dragState.sourceIndex)
                }
            }
            else -> slices.getOrNull(hoveredIndex)
                ?: (if (satActive) satelliteSlices.getOrNull(hoveredSatelliteIndex) else null)
                ?: contextMenu?.slice
        }
        val inspectedCenterBindings: List<KeyBindingSnapshot>?
        val inspectedCenterIsSat: Boolean
        if (inspectedSlice == null && dragState == null) {
            when {
                hoveredMainCenter && mainCenterIgnoredBindings.isNotEmpty() -> {
                    inspectedCenterBindings = mainCenterIgnoredBindings
                    inspectedCenterIsSat = false
                }
                satActive && hoveredSatCenter && satelliteCenterIgnoredBindings.isNotEmpty() -> {
                    inspectedCenterBindings = satelliteCenterIgnoredBindings
                    inspectedCenterIsSat = true
                }
                else -> {
                    inspectedCenterBindings = null
                    inspectedCenterIsSat = false
                }
            }
        } else {
            inspectedCenterBindings = null
            inspectedCenterIsSat = false
        }

        val topBounds = when {
            inspectedSlice != null -> renderTopHoverInfoCard(guiGraphics, inspectedSlice, freeLookEnabled)
            inspectedCenterBindings != null -> renderCenterIgnoredTopCard(
                guiGraphics = guiGraphics,
                ignoredBindings = inspectedCenterBindings,
                isSatelliteCenter = inspectedCenterIsSat,
                freeLookEnabled = freeLookEnabled
            )
            else -> null
        }
        if (virtualKeyboard == null && topBounds != null) {
            if (inspectedSlice != null) {
                renderLeftDescriptionPanel(guiGraphics, inspectedSlice, curOuter, topBounds, freeLookEnabled)
            } else if (inspectedCenterBindings != null) {
                renderCenterIgnoredDetailsPanel(
                    guiGraphics = guiGraphics,
                    ignoredBindings = inspectedCenterBindings,
                    curOuterRadius = curOuter,
                    topCard = topBounds,
                    isSatelliteCenter = inspectedCenterIsSat,
                    freeLookEnabled = freeLookEnabled
                )
            }
        }

        // Top-right 2x2 discrete toggle pills (Smart Rules / Free Look / Edit Layout / Remember Choice)
        renderTopRightToggleButtons(
            guiGraphics = guiGraphics,
            mouseX = mouseX,
            mouseY = mouseY,
            combatGrabbed = combatGrabbed,
            topCardRight = topBounds?.let { it.x + it.width },
            dt = dt
        )

        // Bottom hint or Edit Layout Mode banner
        val hintCenterY = min((height - 9).toFloat(), radialCenterY + curOuter + 15f)
        if (isLayoutEditMode) {
            val bannerText = Component.translatable("easykeybind.radial.edit_layout.banner").string
            val bannerScale = if (width < 520) 0.68f else 0.76f
            val bannerW = min(width - 16, (font.width(bannerText) * bannerScale).roundToInt() + 18)
            val bannerH = 15
            val bannerX = (radialCenterX - bannerW * 0.5f).roundToInt().coerceIn(8, (width - bannerW - 8).coerceAtLeast(8))
            val bannerY = (hintCenterY - bannerH * 0.5f).roundToInt().coerceAtMost(height - bannerH - 3)
            ModernUiRenderer.drawFloatingPanel(
                guiGraphics = guiGraphics,
                x = bannerX,
                y = bannerY,
                w = bannerW,
                h = bannerH,
                radius = UiTheme.RADIUS_PILL,
                fillColor = 0xD81E1035.toInt(),
                borderColor = UiTheme.PURPLE_BORDER,
                shadowSpread = 6f,
                shadowAlpha = 0.34f,
                topHighlight = false
            )
            val clippedBanner = RadialRenderUtils.ellipsize(
                font,
                bannerText,
                ((bannerW - 12) / bannerScale).toInt().coerceAtLeast(40)
            )
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics = guiGraphics,
                font = font,
                text = clippedBanner,
                centerX = bannerX + bannerW * 0.5f,
                centerY = bannerY + bannerH * 0.5f + 0.3f,
                scale = bannerScale,
                color = UiTheme.PURPLE_TEXT,
                shadow = false
            )
        } else {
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
            val hintScale = if (width < 520) 0.72f else 0.78f
            val clippedHint = RadialRenderUtils.ellipsize(
                font,
                hintText,
                ((width - 36) / hintScale).roundToInt().coerceAtLeast(60)
            )
            val pillW = ((font.width(clippedHint) * hintScale).roundToInt() + 18).coerceAtMost(width - 16)
            val pillH = 15
            val pillX = (radialCenterX - pillW * 0.5f).roundToInt().coerceIn(8, (width - pillW - 8).coerceAtLeast(8))
            val pillY = (hintCenterY - pillH * 0.5f).roundToInt()
            ModernUiRenderer.drawFloatingPanel(
                guiGraphics = guiGraphics,
                x = pillX,
                y = pillY,
                w = pillW,
                h = pillH,
                radius = UiTheme.RADIUS_PILL,
                fillColor = UiTheme.PANEL_BG,
                borderColor = UiTheme.PANEL_BORDER_SUBTLE,
                shadowSpread = 4f,
                shadowAlpha = 0.25f,
                topHighlight = false
            )
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics = guiGraphics,
                font = font,
                text = clippedHint,
                centerX = pillX + pillW * 0.5f,
                centerY = pillY + pillH * 0.5f,
                scale = hintScale,
                color = UiTheme.TEXT_SECONDARY,
                shadow = false
            )
        }

        // 7. Virtual Keyboard widget (if open)
        virtualKeyboard?.render(guiGraphics, font, mouseX, mouseY)

        // 8. Floating Ignored Triggers Overlay (Z = 400f)
        ignoredTriggersOverlay?.render(guiGraphics, font, mouseX, mouseY)

        // 8.5 Floating Group Editor Overlay (Z = 415f)
        groupEditorOverlay?.render(guiGraphics, mouseX, mouseY)

        // 9. Right-click Context Menu (Z = 400f)
        contextMenu?.render(guiGraphics, font, mouseX, mouseY)

        // 9.2 Floating Theme & Appearance Modal
        themeOverlay?.render(guiGraphics, font, mouseX, mouseY)

        // 9.5 Floating Drag Ghost Card while reordering or grouping slices (Z = 440f)
        if (dragState != null) {
            val targetSlice = when {
                !dragState.isSatellite && dragTargetMainIdx in slices.indices -> slices[dragTargetMainIdx]
                dragState.isSatellite && satActive && dragTargetSatIdx in satelliteSlices.indices -> satelliteSlices[dragTargetSatIdx]
                else -> null
            }
            renderSliceDragGhost(guiGraphics, dragState, targetSlice, isHoldToGroupReady, holdToGroupProgress)
        }

        // 10. Top-right toggle tooltips (Z = 450f)
        if (!combatGrabbed &&
            dragState == null &&
            themeOverlay == null &&
            ignoredTriggersOverlay == null &&
            groupEditorOverlay == null &&
            contextMenu?.isMouseOver(mouseX.toDouble(), mouseY.toDouble()) != true
        ) {
            when {
                combatToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true ->
                    renderFreeLookTooltip(guiGraphics, mouseX, mouseY)
                rememberToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true ->
                    renderRememberChoiceTooltip(guiGraphics, mouseX, mouseY)
                smartRulesToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true ->
                    renderSmartRulesTooltip(guiGraphics, mouseX, mouseY)
                editLayoutToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true ->
                    renderEditLayoutTooltip(guiGraphics, mouseX, mouseY)
                ignoredToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true ->
                    renderIgnoredFilterTooltip(guiGraphics, mouseX, mouseY)
                themesToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true ->
                    renderThemesTooltip(guiGraphics, mouseX, mouseY)
            }
        }
    }

    private fun formatSliceDisplayTitle(slice: RadialSlice): String {
        if (!slice.isGroup) {
            return Component.translatable(slice.binding.id).string
        }
        if (slice.customGroupName.isNotBlank()) {
            return slice.customGroupName
        }
        val combined = slice.members.take(2).joinToString(" + ") { Component.translatable(it.id).string }
        return if (slice.members.size > 2) "$combined..." else combined
    }

    private fun pickStackedMembers(members: List<KeyBindingSnapshot>, maxIcons: Int = 3): List<KeyBindingSnapshot> {
        if (members.size <= 1) return members
        val picked = ArrayList<KeyBindingSnapshot>(min(maxIcons, members.size))
        val seenMods = HashSet<String>()
        for (member in members) {
            if (seenMods.add(member.modId)) {
                picked.add(member)
                if (picked.size >= maxIcons) return picked
            }
        }
        for (member in members) {
            if (member !in picked) {
                picked.add(member)
                if (picked.size >= maxIcons) break
            }
        }
        return picked
    }

    private fun renderStackedModIcons(
        guiGraphics: GuiGraphics,
        members: List<KeyBindingSnapshot>,
        centerX: Int,
        centerY: Int,
        maxBoxSize: Int,
        alpha: Float
    ) {
        val picked = pickStackedMembers(members, 3)
        if (picked.size <= 1) {
            val modId = picked.firstOrNull()?.modId ?: return
            RadialRenderUtils.drawInscribedModIcon(
                guiGraphics = guiGraphics,
                icon = ModIconCache.getIcon(modId),
                centerX = centerX,
                centerY = centerY,
                maxBoxW = maxBoxSize,
                maxBoxH = maxBoxSize,
                alpha = alpha
            )
            return
        }
        val layerSize = (maxBoxSize * 0.78f).roundToInt().coerceIn(9, maxBoxSize)
        val stepX = (maxBoxSize * 0.22f).roundToInt().coerceIn(2, 4)
        val stepY = (stepX * 0.65f).roundToInt().coerceIn(1, 3)
        val midIdx = (picked.size - 1) * 0.5f
        for (idx in picked.lastIndex downTo 0) {
            val member = picked[idx]
            val dx = ((idx - midIdx) * stepX).roundToInt()
            val dy = ((idx - midIdx) * stepY).roundToInt()
            val cx = centerX + dx
            val cy = centerY + dy
            val bgX = cx - layerSize / 2 - 1
            val bgY = cy - layerSize / 2 - 1
            val bgS = layerSize + 2
            val layerFade = if (idx == 0) 1.0f else (1.0f - idx * 0.10f).coerceAtLeast(0.76f)
            ModernUiRenderer.drawRoundedRect(
                guiGraphics,
                bgX,
                bgY,
                bgS,
                bgS,
                2.5f,
                ModernUiRenderer.withAlpha(0xEA090D16.toInt(), alpha)
            )
            ModernUiRenderer.drawRoundedOutline(
                guiGraphics,
                bgX,
                bgY,
                bgS,
                bgS,
                2.5f,
                1.0f,
                ModernUiRenderer.withAlpha(if (idx == 0) UiTheme.PURPLE_BORDER else UiTheme.PANEL_BORDER, alpha)
            )
            RadialRenderUtils.drawInscribedModIcon(
                guiGraphics = guiGraphics,
                icon = ModIconCache.getIcon(member.modId),
                centerX = cx,
                centerY = cy,
                maxBoxW = layerSize,
                maxBoxH = layerSize,
                alpha = (alpha * layerFade).coerceIn(0f, 1f)
            )
        }
    }

    private fun renderSliceDragGhost(
        guiGraphics: GuiGraphics,
        drag: SliceDragState,
        targetSlice: RadialSlice?,
        isHoldToGroupReady: Boolean,
        holdToGroupProgress: Float
    ) {
        val actionTitle = drag.entry?.let { entry ->
            if (entry.isGroup) {
                entry.customName.ifBlank {
                    entry.members.take(2).joinToString(" + ") { Component.translatable(it.id).string } +
                        if (entry.members.size > 2) "..." else ""
                }
            } else {
                Component.translatable(entry.primaryBinding.id).string
            }
        } ?: Component.translatable(drag.binding.id).string
        val titleScale = 0.82f
        val maxTextW = 156
        val clippedTitle = RadialRenderUtils.ellipsize(font, actionTitle, (maxTextW / titleScale).toInt())
        val titleW = (font.width(clippedTitle) * titleScale).roundToInt()

        val hintText = when {
            targetSlice == null -> null
            !drag.isSatellite && isHoldToGroupReady ->
                Component.translatable("easykeybind.radial.edit_layout.group_hint").string
            else -> {
                val targetTitle = formatSliceDisplayTitle(targetSlice)
                Component.translatable("easykeybind.radial.edit_layout.swap_hint", targetTitle).string
            }
        }
        val swapScale = 0.68f
        val clippedHint = hintText?.let { RadialRenderUtils.ellipsize(font, it, (maxTextW / swapScale).toInt()) }
        val hintW = clippedHint?.let { (font.width(it) * swapScale).roundToInt() } ?: 0

        val iconSize = 14
        val padX = 8
        val padY = 6
        val contentW = max(titleW, hintW)
        val cardW = (padX + iconSize + 6 + contentW + padX).coerceIn(96, 224)
        val cardH = if (clippedHint != null) 34 else 24
        val cardX = (drag.currentX - cardW * 0.5).roundToInt().coerceIn(6, (width - cardW - 6).coerceAtLeast(6))
        val cardY = (drag.currentY - cardH - 12).roundToInt().coerceIn(6, (height - cardH - 6).coerceAtLeast(6))

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 440f)
        val cardBorder = when {
            targetSlice != null && !drag.isSatellite && isHoldToGroupReady -> UiTheme.EMERALD_BRIGHT
            targetSlice != null -> UiTheme.CYAN_ACCENT
            else -> UiTheme.PURPLE_BRIGHT
        }
        val cardFill = if (!drag.isSatellite && isHoldToGroupReady) 0xEA0B2620.toInt() else 0xEA130F24.toInt()
        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = cardX,
            y = cardY,
            w = cardW,
            h = cardH,
            radius = UiTheme.RADIUS_CARD,
            fillColor = cardFill,
            borderColor = cardBorder,
            shadowSpread = 10f,
            shadowAlpha = 0.50f,
            topHighlight = true
        )
        val sourceMembers = drag.entry?.members ?: listOf(drag.binding)
        renderStackedModIcons(
            guiGraphics = guiGraphics,
            members = sourceMembers,
            centerX = cardX + padX + iconSize / 2,
            centerY = cardY + cardH / 2,
            maxBoxSize = iconSize,
            alpha = 1.0f
        )
        val textX = cardX + padX + iconSize + 6
        val titleY = if (clippedHint != null) cardY + padY + 4f else cardY + cardH * 0.5f
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(textX.toFloat(), titleY - font.lineHeight * titleScale * 0.5f, 0f)
        guiGraphics.pose().scale(titleScale, titleScale, 1f)
        guiGraphics.drawString(font, clippedTitle, 0, 0, UiTheme.TEXT_PRIMARY, false)
        guiGraphics.pose().popPose()
        if (clippedHint != null) {
            val hintColor = if (!drag.isSatellite && isHoldToGroupReady) UiTheme.EMERALD_TEXT else UiTheme.CYAN_TEXT
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate(textX.toFloat(), cardY + padY + 13f, 0f)
            guiGraphics.pose().scale(swapScale, swapScale, 1f)
            guiGraphics.drawString(font, clippedHint, 0, 0, hintColor, false)
            guiGraphics.pose().popPose()

            // Subtle progress bar at bottom of drag card when charging Hold-to-Group (< 400ms)
            if (!drag.isSatellite && !isHoldToGroupReady && holdToGroupProgress > 0.05f) {
                val barW = ((cardW - padX * 2) * holdToGroupProgress).roundToInt().coerceAtLeast(2)
                ModernUiRenderer.drawRoundedRect(guiGraphics, cardX + padX, cardY + cardH - 3, barW, 2, 1.0f, UiTheme.EMERALD_BRIGHT)
            }
        }
        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun renderModifierSatellite(
        guiGraphics: GuiGraphics,
        mouseX: Int,
        mouseY: Int,
        curOuter: Float,
        curSatInner: Float,
        curSatOuter: Float,
        hoveredSatelliteIndex: Int,
        hoveredSatCenter: Boolean,
        dragState: SliceDragState?,
        dragTargetSatIdx: Int,
        combatGrabbed: Boolean,
        freeLookEnabled: Boolean,
        usePreselectedInNormalMode: Boolean,
        dt: Float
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
            val mainAccent = if (freeLookEnabled) 0x88FB923C.toInt() else ModernUiRenderer.withAlpha(UiTheme.CYAN_ACCENT, 0.55f)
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
            RadialRenderUtils.drawSmoothCircle(guiGraphics, bx1, by1, 2.0f, mainAccent)
            RadialRenderUtils.drawSmoothCircle(guiGraphics, bx2, by2, 2.0f, satAccent)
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

        // Header above satellite: "Hold [M] + Key" inside a dark glass rounded pill
        val headerText = Component.translatable("easykeybind.radial.satellite.header", modLabel).string
        val headerScale = if (width < 520) 0.68f else 0.74f
        val headerCenterY = satCenterY - curSatOuter - 12f
        val headerPillW = (font.width(headerText) * headerScale).roundToInt() + 16
        val headerPillH = 15
        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = (satCenterX - headerPillW * 0.5f).roundToInt(),
            y = (headerCenterY - headerPillH * 0.5f).roundToInt(),
            w = headerPillW,
            h = headerPillH,
            radius = UiTheme.RADIUS_PILL,
            fillColor = UiTheme.PANEL_BG,
            borderColor = UiTheme.PURPLE_BORDER,
            shadowSpread = 6f,
            shadowAlpha = 0.34f,
            topHighlight = false
        )
        RadialRenderUtils.drawScaledCenteredText(
            guiGraphics = guiGraphics,
            font = font,
            text = headerText,
            centerX = satCenterX,
            centerY = headerCenterY + 0.3f,
            scale = headerScale,
            color = UiTheme.PURPLE_TEXT,
            shadow = false
        )

        // Satellite slices with smooth Mth.lerp hover brightness & radius expansion
        for (slice in satelliteSlices) {
            val isDragSource = dragState != null && dragState.isSatellite && slice.index == dragState.sourceIndex
            val isDragTarget = dragState != null && dragState.isSatellite && slice.index == dragTargetSatIdx
            val isHovered = if (dragState != null) isDragTarget else slice.index == hoveredSatelliteIndex
            val isIgnored = slice.binding.isIgnored
            val hoverT = hoverAnimator.step("sat_slice_${slice.index}", isHovered, dt)
            val sliceOuter = when {
                isDragSource -> curSatOuter
                isDragTarget -> curSatOuter + 5.0f
                else -> curSatOuter + 4.0f * hoverT
            }
            val normalFill = when {
                isDragSource -> 0x7A0E0B18.toInt()
                isIgnored -> 0xC41D1712.toInt()
                else -> 0xC6131020.toInt()
            }
            val hoverFill = when {
                isDragTarget -> 0xE65B21B6.toInt()
                isIgnored -> 0xDA4A3216.toInt()
                else -> 0xDC4C1D95.toInt()
            }
            val fillColor = ModernUiRenderer.lerpColor(hoverT, normalFill, hoverFill)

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

            if (isDragTarget) {
                RadialRenderUtils.drawSmoothArcRing(
                    guiGraphics = guiGraphics,
                    centerX = satCenterX,
                    centerY = satCenterY,
                    radius = sliceOuter,
                    coreThickness = 2.6f,
                    startAngleRad = slice.startAngleRad,
                    endAngleRad = slice.endAngleRad,
                    argbColor = UiTheme.CYAN_ACCENT
                )
            } else if (hoverT > 0.02f && !isDragSource) {
                val accent = if (isIgnored) UiTheme.GOLD_ACCENT else UiTheme.PURPLE_ACCENT
                RadialRenderUtils.drawSmoothArcRing(
                    guiGraphics = guiGraphics,
                    centerX = satCenterX,
                    centerY = satCenterY,
                    radius = sliceOuter,
                    coreThickness = 2.0f,
                    startAngleRad = slice.startAngleRad,
                    endAngleRad = slice.endAngleRad,
                    argbColor = ModernUiRenderer.withAlpha(accent, hoverT)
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
                    argbColor = 0x77581C87.toInt()
                )
            }
        }

        // Outer ring & Center purple hub
        val satRingThickness = when (UiTheme.BORDER_STYLE) {
            ThemeBorderStyle.THIN -> 1.1f
            ThemeBorderStyle.MEDIUM -> 1.65f
            ThemeBorderStyle.GLOW -> 1.95f
        }
        if (UiTheme.BORDER_GLOW && !isLayoutEditMode) {
            RadialRenderUtils.drawSmoothArcRing(
                guiGraphics = guiGraphics,
                centerX = satCenterX,
                centerY = satCenterY,
                radius = curSatOuter + 0.7f,
                coreThickness = 3.4f,
                startAngleRad = 0.0,
                endAngleRad = PI * 2.0,
                argbColor = ModernUiRenderer.withAlpha(UiTheme.SECONDARY_ACCENT, 0.24f)
            )
        }
        RadialRenderUtils.drawSmoothArcRing(
            guiGraphics = guiGraphics,
            centerX = satCenterX,
            centerY = satCenterY,
            radius = curSatOuter,
            coreThickness = satRingThickness,
            startAngleRad = 0.0,
            endAngleRad = PI * 2.0,
            argbColor = if (isLayoutEditMode) 0xCCBF84FC.toInt() else 0xAA9333EA.toInt()
        )
        if (isLayoutEditMode) {
            val nowSec = System.currentTimeMillis() / 1000.0
            val pulseAlpha = (0.58f + 0.34f * ((sin(nowSec * 3.8) + 1.0) * 0.5).toFloat()).coerceIn(0.4f, 0.95f)
            RadialRenderUtils.drawSmoothDashedArcRing(
                guiGraphics = guiGraphics,
                centerX = satCenterX,
                centerY = satCenterY,
                radius = curSatOuter + 4.5f,
                coreThickness = 1.5f,
                dashCount = 22,
                dutyCycle = 0.52f,
                rotationOffsetRad = (nowSec * 0.15) % (PI * 2.0),
                argbColor = ModernUiRenderer.withAlpha(UiTheme.PURPLE_BRIGHT, pulseAlpha)
            )
        }
        val satCenterInteractive = !isDefaultLookupMode && satelliteCenterIgnoredBindings.isNotEmpty()
        val satCenterHoverT = hoverAnimator.step("sat_center_hub", hoveredSatCenter && satCenterInteractive, dt)
        val satHubRadius = curSatInner * Mth.lerp(satCenterHoverT, 1.0f, 1.09f)
        val baseSatHubFill = 0xF2190E2B.toInt()
        val satHubFill = if (satCenterHoverT > 0.01f) {
            ModernUiRenderer.lerpColor(satCenterHoverT, baseSatHubFill, 0xF22D210B.toInt())
        } else {
            baseSatHubFill
        }
        val baseSatHubBorder = if ((freeLookEnabled || combatGrabbed) && hoveredSatelliteIndex >= 0) {
            0xEEFB923C.toInt()
        } else {
            0xEEA855F7.toInt()
        }
        val satHubBorder = if (satCenterHoverT > 0.01f) {
            ModernUiRenderer.lerpColor(satCenterHoverT, baseSatHubBorder, UiTheme.GOLD_ACCENT)
        } else {
            baseSatHubBorder
        }
        if (satCenterHoverT > 0.04f) {
            RadialRenderUtils.drawSmoothArcRing(
                guiGraphics = guiGraphics,
                centerX = satCenterX,
                centerY = satCenterY,
                radius = satHubRadius + 2.2f,
                coreThickness = 1.8f,
                startAngleRad = 0.0,
                endAngleRad = PI * 2.0,
                argbColor = ModernUiRenderer.withAlpha(UiTheme.GOLD_ACCENT, 0.34f * satCenterHoverT)
            )
        }
        RadialRenderUtils.drawSmoothCircle(
            guiGraphics = guiGraphics,
            centerX = satCenterX,
            centerY = satCenterY,
            radius = satHubRadius,
            argbColor = satHubFill
        )
        RadialRenderUtils.drawSmoothArcRing(
            guiGraphics = guiGraphics,
            centerX = satCenterX,
            centerY = satCenterY,
            radius = satHubRadius,
            coreThickness = 1.5f + 0.8f * satCenterHoverT,
            startAngleRad = 0.0,
            endAngleRad = PI * 2.0,
            argbColor = satHubBorder
        )

        if (hoveredSatelliteIndex >= 0) {
            val pointerAngle = if (combatGrabbed || usePreselectedInNormalMode) {
                satelliteSlices[hoveredSatelliteIndex].midAngleRad
            } else {
                val dx = (mouseX - satCenterX).toDouble()
                val dy = (mouseY - satCenterY).toDouble()
                if (hypot(dx, dy) >= satHubRadius * 0.45) atan2(dy, dx) else null
            }
            if (pointerAngle != null) {
                RadialRenderUtils.drawSmoothArcRing(
                    guiGraphics = guiGraphics,
                    centerX = satCenterX,
                    centerY = satCenterY,
                    radius = satHubRadius - 2.6f,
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
        val hubScale = ((curSatInner * 1.45f) / rawHubW.toFloat()).coerceIn(0.62f, 1.05f) * Mth.lerp(satCenterHoverT, 1.0f, 1.09f)
        val hubTextColor = if (satCenterHoverT > 0.01f) {
            ModernUiRenderer.lerpColor(satCenterHoverT, 0xFFE9D5FF.toInt(), UiTheme.GOLD_TEXT)
        } else {
            0xFFE9D5FF.toInt()
        }
        RadialRenderUtils.drawCrispShadowedCenteredComponent(
            guiGraphics = guiGraphics,
            font = font,
            component = Component.literal(hubText).withStyle(ChatFormatting.BOLD),
            centerX = satCenterX,
            centerY = satCenterY,
            scale = hubScale,
            color = hubTextColor
        )
        if (satCenterInteractive) {
            val countLabel = "x${satelliteCenterIgnoredBindings.size}"
            val pillScale = 0.46f
            val pillW = (font.width(countLabel) * pillScale).roundToInt() + 6
            val pillH = 8
            val pillCenterX = satCenterX + satHubRadius * 0.58f
            val pillCenterY = satCenterY - satHubRadius * 0.58f
            val pillFill = if (satCenterHoverT > 0.1f) {
                ModernUiRenderer.withAlpha(UiTheme.GOLD_ACCENT, 0.36f)
            } else {
                UiTheme.GOLD_FILL_SOFT
            }
            val pillBorder = if (satCenterHoverT > 0.1f) UiTheme.GOLD_ACCENT else UiTheme.GOLD_BORDER
            ModernUiRenderer.drawPillBadge(
                guiGraphics = guiGraphics,
                font = font,
                text = countLabel,
                x = (pillCenterX - pillW * 0.5f).roundToInt(),
                y = (pillCenterY - pillH * 0.5f).roundToInt(),
                w = pillW,
                h = pillH,
                bgColor = pillFill,
                borderColor = pillBorder,
                textColor = UiTheme.GOLD_TEXT,
                scale = pillScale
            )
        }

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
            val isDragSource = dragState != null && dragState.isSatellite && slice.index == dragState.sourceIndex
            val isDragTarget = dragState != null && dragState.isSatellite && slice.index == dragTargetSatIdx
            val isHovered = if (dragState != null) isDragTarget else slice.index == hoveredSatelliteIndex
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
                    isDragSource -> 0.25f
                    isIgnored -> if (isHovered) 0.78f else 0.48f
                    isHovered -> 0.98f
                    else -> 0.84f
                }
            )
            curY += maxIconSize + gapIconToText

            val textColor = when {
                isDragSource -> 0x5594A3B8
                isIgnored -> if (isHovered) 0xFFFDE68A.toInt() else 0xFFCBD5E1.toInt()
                isHovered -> 0xFFFFFFFF.toInt()
                else -> 0xFFE2E8F0.toInt()
            }
            if (lines.size == 1) {
                if (!isDragSource) {
                    RadialRenderUtils.drawCrispShadowedCenteredText(
                        guiGraphics = guiGraphics,
                        font = font,
                        text = lines[0],
                        centerX = lx.toFloat(),
                        centerY = curY + lineH * 0.5f,
                        scale = titleScale,
                        color = textColor
                    )
                } else {
                    RadialRenderUtils.drawScaledCenteredText(
                        guiGraphics = guiGraphics,
                        font = font,
                        text = lines[0],
                        centerX = lx.toFloat(),
                        centerY = curY + lineH * 0.5f,
                        scale = titleScale,
                        color = textColor,
                        shadow = false
                    )
                }
            } else if (lines.size >= 2) {
                if (!isDragSource) {
                    RadialRenderUtils.drawCrispShadowedCenteredText(
                        guiGraphics = guiGraphics,
                        font = font,
                        text = lines[0],
                        centerX = lx.toFloat(),
                        centerY = curY + lineH * 0.5f,
                        scale = titleScale,
                        color = textColor
                    )
                    RadialRenderUtils.drawCrispShadowedCenteredText(
                        guiGraphics = guiGraphics,
                        font = font,
                        text = lines[1],
                        centerX = lx.toFloat(),
                        centerY = curY + lineH * 1.5f + lineGap,
                        scale = titleScale,
                        color = textColor
                    )
                } else {
                    RadialRenderUtils.drawScaledCenteredText(
                        guiGraphics = guiGraphics,
                        font = font,
                        text = lines[0],
                        centerX = lx.toFloat(),
                        centerY = curY + lineH * 0.5f,
                        scale = titleScale,
                        color = textColor,
                        shadow = false
                    )
                    RadialRenderUtils.drawScaledCenteredText(
                        guiGraphics = guiGraphics,
                        font = font,
                        text = lines[1],
                        centerX = lx.toFloat(),
                        centerY = curY + lineH * 1.5f + lineGap,
                        scale = titleScale,
                        color = textColor,
                        shadow = false
                    )
                }
            }
            curY += textBlockH + gapTextToBadge

            val keyBadgeCol = if (isDragSource) 0x5594A3B8 else if (isHovered) 0xFFF3E8FF.toInt() else 0xFFD8B4FE.toInt()
            if (!isDragSource) {
                RadialRenderUtils.drawCrispShadowedCenteredText(
                    guiGraphics = guiGraphics,
                    font = font,
                    text = keyBadgeRaw,
                    centerX = lx.toFloat(),
                    centerY = curY + badgeH * 0.5f,
                    scale = keyBadgeScale,
                    color = keyBadgeCol
                )
            } else {
                RadialRenderUtils.drawScaledCenteredText(
                    guiGraphics = guiGraphics,
                    font = font,
                    text = keyBadgeRaw,
                    centerX = lx.toFloat(),
                    centerY = curY + badgeH * 0.5f,
                    scale = keyBadgeScale,
                    color = keyBadgeCol,
                    shadow = false
                )
            }

            if (isIgnored && !isDragSource) {
                curY += badgeH + gapBadgeToIgnored
                RadialRenderUtils.drawCrispShadowedCenteredText(
                    guiGraphics = guiGraphics,
                    font = font,
                    text = ignoredTag,
                    centerX = lx.toFloat(),
                    centerY = curY + ignoredH * 0.5f,
                    scale = ignoredScale,
                    color = 0xFFFBBF24.toInt()
                )
            }

            if (isLayoutEditMode && !isDragSource) {
                val (hx, hy) = RadialGeometry.pointOnCircle(
                    satCenterX.toDouble(),
                    satCenterY.toDouble(),
                    (curSatInner + 6.5f).toDouble(),
                    slice.midAngleRad
                )
                val handleColor = if (isHovered || isDragTarget) {
                    UiTheme.PURPLE_TEXT
                } else {
                    ModernUiRenderer.withAlpha(UiTheme.PURPLE_BRIGHT, 0.78f)
                }
                ModernUiIcons.drawTintedIcon(
                    guiGraphics = guiGraphics,
                    texture = ModernUiIcons.GRIP,
                    centerX = hx.toFloat(),
                    centerY = hy.toFloat(),
                    size = 7.5f,
                    tintArgb = handleColor
                )
            }
        }
    }

    private fun renderCenterHubKey(
        guiGraphics: GuiGraphics,
        curInner: Float,
        freeLookEnabled: Boolean,
        centerHoverT: Float = 0f,
        centerIgnoredCount: Int = 0
    ) {
        val subtitle = when {
            isDefaultLookupMode -> Component.translatable("easykeybind.radial.default_lookup_subtitle").string
            isForcedInspectMode -> Component.translatable(
                "easykeybind.radial.forced_lookup_subtitle",
                KeyConflictResolver.getModShortcutDisplayLabel()
            ).string
            conflictedCustomModifier != null && !conflictedCustomModifier.isUnknown ->
                "${conflictedCustomModifier.displayLabel} +"
            conflictedModifier != KeyModifierType.NONE -> Component.translatable(conflictedModifier.translationKey).string
            isPreviewMode -> Component.translatable("easykeybind.radial.preview_subtitle").string
            else -> null
        }
        val baseSubtitleColor = if (freeLookEnabled) UiTheme.AMBER_TEXT else UiTheme.CYAN_TEXT
        val subtitleColor = if (centerHoverT > 0.01f) {
            ModernUiRenderer.lerpColor(centerHoverT, baseSubtitleColor, UiTheme.GOLD_TEXT)
        } else {
            baseSubtitleColor
        }
        val labelColor = if (centerHoverT > 0.01f) {
            ModernUiRenderer.lerpColor(centerHoverT, 0xFFFFFFFF.toInt(), UiTheme.GOLD_TEXT)
        } else {
            0xFFFFFFFF.toInt()
        }
        val hubScaleFactor = Mth.lerp(centerHoverT, 1.0f, 1.08f)

        if (conflictedKey.type == KeyInputType.MOUSE) {
            val iconSize = (curInner * 0.90f * hubScaleFactor).coerceIn(16f, 30f)
            val iconCenterY = radialCenterY - if (subtitle != null) 6.5f else 4.5f
            RadialRenderUtils.drawMouseIcon(
                guiGraphics = guiGraphics,
                centerX = radialCenterX,
                centerY = iconCenterY,
                size = iconSize,
                mouseButton = conflictedKey.value,
                freeLookActive = freeLookEnabled,
                highlightT = centerHoverT,
                highlightColor = UiTheme.GOLD_ACCENT
            )
            val shortMouseLabel = KeyboardKeyInfoResolver.compactMouseLabel(
                button = conflictedKey.value,
                fallbackDisplayLabel = conflictedKey.displayLabel
            )
            RadialRenderUtils.drawCrispShadowedCenteredComponent(
                guiGraphics = guiGraphics,
                font = font,
                component = Component.literal(shortMouseLabel).withStyle(ChatFormatting.BOLD),
                centerX = radialCenterX,
                centerY = iconCenterY + iconSize * 0.5f + 5.5f,
                scale = 0.72f * hubScaleFactor,
                color = labelColor
            )
            if (subtitle != null) {
                val clippedSub = RadialRenderUtils.ellipsize(font, subtitle, (curInner * 1.5f).toInt())
                RadialRenderUtils.drawCrispShadowedCenteredText(
                    guiGraphics = guiGraphics,
                    font = font,
                    text = clippedSub,
                    centerX = radialCenterX,
                    centerY = radialCenterY + curInner * 0.56f,
                    scale = 0.56f,
                    color = subtitleColor
                )
            }
        } else {
            val keyTitle = conflictedKey.displayLabel.ifBlank { "?" }
            val boldKeyComp = Component.literal(keyTitle).withStyle(ChatFormatting.BOLD)
            val rawKeyWidth = font.width(boldKeyComp).coerceAtLeast(1)
            val maxInsideHub = curInner * 1.52f * hubScaleFactor
            val keyScale = ((curInner * 1.15f) / rawKeyWidth.toFloat()).coerceIn(0.65f, 1.38f) * hubScaleFactor
            val keyCenterY = if (subtitle != null) radialCenterY - 4.0f else radialCenterY
            val capW = max(curInner * 0.92f * hubScaleFactor, rawKeyWidth * keyScale + 10f).coerceAtMost(maxInsideHub)
            val capH = max(16f, font.lineHeight * keyScale + 9f)
                .coerceAtMost(curInner * hubScaleFactor * if (subtitle != null) 0.90f else 1.12f)

            RadialRenderUtils.drawKeycapBadge(
                guiGraphics = guiGraphics,
                centerX = radialCenterX,
                centerY = keyCenterY,
                capWidth = capW,
                capHeight = capH,
                freeLookActive = freeLookEnabled,
                highlightT = centerHoverT,
                highlightColor = UiTheme.GOLD_ACCENT
            )

            val finalKeyScale = min(keyScale, (capW - 6f).coerceAtLeast(10f) / rawKeyWidth.toFloat()).coerceAtLeast(0.52f)
            RadialRenderUtils.drawCrispShadowedCenteredComponent(
                guiGraphics = guiGraphics,
                font = font,
                component = boldKeyComp,
                centerX = radialCenterX,
                centerY = keyCenterY - 1.0f,
                scale = finalKeyScale,
                color = labelColor
            )

            if (subtitle != null) {
                val clippedSub = RadialRenderUtils.ellipsize(font, subtitle, (curInner * 1.58f).toInt())
                val subY = min(radialCenterY + curInner - 5.5f, max(keyCenterY + capH * 0.5f + 5.0f, radialCenterY + 11.5f))
                RadialRenderUtils.drawCrispShadowedCenteredText(
                    guiGraphics = guiGraphics,
                    font = font,
                    text = clippedSub,
                    centerX = radialCenterX,
                    centerY = subY,
                    scale = 0.62f,
                    color = subtitleColor
                )
            }
        }

        if (centerIgnoredCount > 0 && !isDefaultLookupMode) {
            val countLabel = "x$centerIgnoredCount"
            val pillScale = 0.50f
            val pillW = (font.width(countLabel) * pillScale).roundToInt() + 7
            val pillH = 9
            val hubR = curInner * hubScaleFactor
            val pillCenterX = radialCenterX + hubR * 0.58f
            val pillCenterY = radialCenterY - hubR * 0.58f
            val pillFill = if (centerHoverT > 0.1f) {
                ModernUiRenderer.withAlpha(UiTheme.GOLD_ACCENT, 0.36f)
            } else {
                UiTheme.GOLD_FILL_SOFT
            }
            val pillBorder = if (centerHoverT > 0.1f) UiTheme.GOLD_ACCENT else UiTheme.GOLD_BORDER
            ModernUiRenderer.drawPillBadge(
                guiGraphics = guiGraphics,
                font = font,
                text = countLabel,
                x = (pillCenterX - pillW * 0.5f).roundToInt(),
                y = (pillCenterY - pillH * 0.5f).roundToInt(),
                w = pillW,
                h = pillH,
                bgColor = pillFill,
                borderColor = pillBorder,
                textColor = UiTheme.GOLD_TEXT,
                scale = pillScale
            )
        }
    }

    private fun renderTopRightToggleButtons(
        guiGraphics: GuiGraphics,
        mouseX: Int,
        mouseY: Int,
        combatGrabbed: Boolean,
        topCardRight: Int? = null,
        dt: Float
    ) {
        var scale = if (width < 520) 0.72f else 0.78f
        val bh = 17
        val marginR = 8
        val colGap = 5
        val rowGap = 4

        val freeLookEnabled = bridge.isCombatScrollMode()
        val freeLookLabel = Component.translatable(
            if (freeLookEnabled) "easykeybind.radial.combat_mode.on" else "easykeybind.radial.combat_mode.off"
        ).string
        val rememberEnabled = bridge.isRememberChoice()
        val rememberLabel = Component.translatable(
            if (rememberEnabled) "easykeybind.radial.remember_choice.on" else "easykeybind.radial.remember_choice.off"
        ).string
        val smartRulesEnabled = bridge.isSmartRulesEnabled()
        val smartRulesLabel = Component.translatable(
            if (smartRulesEnabled) "easykeybind.radial.smart_rules.on" else "easykeybind.radial.smart_rules.off"
        ).string
        val editLayoutLabel = Component.translatable(
            if (isLayoutEditMode) "easykeybind.radial.edit_layout.on" else "easykeybind.radial.edit_layout.off"
        ).string
        val ignoredLabel = Component.translatable(
            if (showIgnoredOnly) "easykeybind.radial.ignored_filter.on" else "easykeybind.radial.ignored_filter.off"
        ).string
        val themesLabel = Component.translatable("easykeybind.radial.themes.btn").string

        var pad = 34
        val switchW = 20
        val switchH = 10
        var freeLookW = (font.width(freeLookLabel) * scale).roundToInt() + pad
        var rememberW = (font.width(rememberLabel) * scale).roundToInt() + pad
        var smartRulesW = (font.width(smartRulesLabel) * scale).roundToInt() + pad
        var editLayoutW = (font.width(editLayoutLabel) * scale).roundToInt() + pad
        var ignoredW = (font.width(ignoredLabel) * scale).roundToInt() + pad
        var themesW = (font.width(themesLabel) * scale).roundToInt() + 26

        var col1W = max(max(freeLookW, rememberW), ignoredW)
        var col0W = max(max(smartRulesW, editLayoutW), themesW)
        val reservedRightEdge = topCardRight ?: ((width + min(260, (width * 0.54f).toInt().coerceAtLeast(180))) / 2)
        if (width - marginR - col1W - colGap - col0W < reservedRightEdge + 4) {
            scale = 0.66f
            pad = 29
            freeLookW = (font.width(freeLookLabel) * scale).roundToInt() + pad
            rememberW = (font.width(rememberLabel) * scale).roundToInt() + pad
            smartRulesW = (font.width(smartRulesLabel) * scale).roundToInt() + pad
            editLayoutW = (font.width(editLayoutLabel) * scale).roundToInt() + pad
            ignoredW = (font.width(ignoredLabel) * scale).roundToInt() + pad
            themesW = (font.width(themesLabel) * scale).roundToInt() + 22
            col1W = max(max(freeLookW, rememberW), ignoredW)
            col0W = max(max(smartRulesW, editLayoutW), themesW)
        }

        val col1X = (width - marginR - col1W).coerceAtLeast(8)
        val col0X = (col1X - colGap - col0W).coerceAtLeast(8)
        val row1Y = 8
        val row2Y = row1Y + bh + rowGap
        val row3Y = row2Y + bh + rowGap

        // Aligned Grid:
        // [ Smart Rules ]   [ Free Look ]
        // [ Edit Layout ]   [ Remember Choice ]
        // [ Themes      ]   [ Ignored: Hide/Show ]
        smartRulesToggleRect = CombatButtonRect(col0X, row1Y, col0W, bh)
        combatToggleRect = CombatButtonRect(col1X, row1Y, col1W, bh)
        editLayoutToggleRect = CombatButtonRect(col0X, row2Y, col0W, bh)
        rememberToggleRect = CombatButtonRect(col1X, row2Y, col1W, bh)
        themesToggleRect = CombatButtonRect(col0X, row3Y, col0W, bh)
        ignoredToggleRect = CombatButtonRect(col1X, row3Y, col1W, bh)

        val freeLookHovered = !combatGrabbed && combatToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true
        val freeLookHoverT = hoverAnimator.step("toggle_free_look", freeLookHovered, dt)
        val freeLookFill = if (freeLookEnabled) {
            ModernUiRenderer.lerpColor(freeLookHoverT, 0xCC3B1D0A.toInt(), 0xE054280D.toInt())
        } else {
            ModernUiRenderer.lerpColor(freeLookHoverT, UiTheme.PANEL_BG, UiTheme.CARD_BG_HOVER)
        }
        val freeLookBorder = if (freeLookEnabled) {
            UiTheme.AMBER_ACCENT
        } else {
            ModernUiRenderer.lerpColor(freeLookHoverT, UiTheme.PANEL_BORDER, UiTheme.CYAN_BORDER)
        }
        val freeLookTxt = if (freeLookEnabled) UiTheme.AMBER_TEXT else ModernUiRenderer.lerpColor(freeLookHoverT, UiTheme.TEXT_SECONDARY, UiTheme.TEXT_PRIMARY)

        val rememberHovered = !combatGrabbed && rememberToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true
        val rememberHoverT = hoverAnimator.step("toggle_remember", rememberHovered, dt)
        val rememberFill = if (rememberEnabled) {
            ModernUiRenderer.lerpColor(rememberHoverT, 0xCC0D2E2C.toInt(), 0xE013423E.toInt())
        } else {
            ModernUiRenderer.lerpColor(rememberHoverT, UiTheme.PANEL_BG, UiTheme.CARD_BG_HOVER)
        }
        val rememberBorder = if (rememberEnabled) {
            UiTheme.TEAL_BORDER
        } else {
            ModernUiRenderer.lerpColor(rememberHoverT, UiTheme.PANEL_BORDER, UiTheme.CYAN_BORDER)
        }
        val rememberTxt = if (rememberEnabled) UiTheme.TEAL_TEXT else ModernUiRenderer.lerpColor(rememberHoverT, UiTheme.TEXT_SECONDARY, UiTheme.TEXT_PRIMARY)

        val smartHovered = !combatGrabbed && smartRulesToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true
        val smartHoverT = hoverAnimator.step("toggle_smart_rules", smartHovered, dt)
        val smartFill = if (smartRulesEnabled) {
            ModernUiRenderer.lerpColor(smartHoverT, 0xCC0B2E22.toInt(), 0xE0104231.toInt())
        } else {
            ModernUiRenderer.lerpColor(smartHoverT, UiTheme.PANEL_BG, UiTheme.CARD_BG_HOVER)
        }
        val smartBorder = if (smartRulesEnabled) {
            UiTheme.EMERALD_BORDER
        } else {
            ModernUiRenderer.lerpColor(smartHoverT, UiTheme.PANEL_BORDER, UiTheme.CYAN_BORDER)
        }
        val smartTxt = if (smartRulesEnabled) UiTheme.EMERALD_TEXT else ModernUiRenderer.lerpColor(smartHoverT, UiTheme.TEXT_SECONDARY, UiTheme.TEXT_PRIMARY)

        val editHovered = !combatGrabbed && editLayoutToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true
        val editHoverT = hoverAnimator.step("toggle_edit_layout", editHovered, dt)
        val editFill = if (isLayoutEditMode) {
            ModernUiRenderer.lerpColor(editHoverT, 0xCC3B1361.toInt(), 0xE04E1A80.toInt())
        } else {
            ModernUiRenderer.lerpColor(editHoverT, UiTheme.PANEL_BG, UiTheme.CARD_BG_HOVER)
        }
        val editBorder = if (isLayoutEditMode) {
            UiTheme.PURPLE_BRIGHT
        } else {
            ModernUiRenderer.lerpColor(editHoverT, UiTheme.PANEL_BORDER, UiTheme.PURPLE_BORDER)
        }
        val editTxt = if (isLayoutEditMode) UiTheme.PURPLE_TEXT else ModernUiRenderer.lerpColor(editHoverT, UiTheme.TEXT_SECONDARY, UiTheme.TEXT_PRIMARY)

        val themesActive = themeOverlay != null
        val themesHovered = !combatGrabbed && themesToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true
        val themesHoverT = hoverAnimator.step("toggle_themes", themesHovered, dt)
        val themesFill = if (themesActive) {
            ModernUiRenderer.lerpColor(themesHoverT, UiTheme.CYAN_FILL_SOFT, UiTheme.CYAN_FILL_HOVER)
        } else {
            ModernUiRenderer.lerpColor(themesHoverT, UiTheme.PANEL_BG, UiTheme.CARD_BG_HOVER)
        }
        val themesBorder = if (themesActive) {
            UiTheme.CYAN_ACCENT
        } else {
            ModernUiRenderer.lerpColor(themesHoverT, UiTheme.PANEL_BORDER, UiTheme.CYAN_BORDER)
        }
        val themesTxt = if (themesActive) {
            UiTheme.TEXT_PRIMARY
        } else {
            ModernUiRenderer.lerpColor(themesHoverT, UiTheme.CYAN_TEXT, UiTheme.TEXT_PRIMARY)
        }

        val ignoredHovered = !combatGrabbed && ignoredToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true
        val ignoredHoverT = hoverAnimator.step("toggle_ignored_filter", ignoredHovered, dt)
        val ignoredFill = if (showIgnoredOnly) {
            ModernUiRenderer.lerpColor(ignoredHoverT, 0xCC3B1319.toInt(), 0xE0521A23.toInt())
        } else {
            ModernUiRenderer.lerpColor(ignoredHoverT, UiTheme.PANEL_BG, UiTheme.CARD_BG_HOVER)
        }
        val ignoredBorder = if (showIgnoredOnly) {
            UiTheme.RED_ACCENT
        } else {
            ModernUiRenderer.lerpColor(ignoredHoverT, UiTheme.PANEL_BORDER, UiTheme.RED_BORDER)
        }
        val ignoredTxt = if (showIgnoredOnly) UiTheme.RED_TEXT else ModernUiRenderer.lerpColor(ignoredHoverT, UiTheme.TEXT_SECONDARY, UiTheme.TEXT_PRIMARY)

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 220f)
        fun drawTogglePill(
            key: String,
            px: Int,
            py: Int,
            pw: Int,
            fill: Int,
            border: Int,
            txt: Int,
            label: String,
            enabled: Boolean,
            hoverT: Float,
            onColor: Int
        ) {
            ModernUiRenderer.drawFloatingPanel(
                guiGraphics, px, py, pw, bh, UiTheme.RADIUS_PILL,
                fill, border, shadowSpread = 4f, shadowAlpha = 0.25f, topHighlight = false
            )
            val sx = px + pw - switchW - 5
            val sy = py + (bh - switchH) / 2
            val textAreaW = sx - px - 6
            val clipped = RadialRenderUtils.ellipsize(font, label, (textAreaW / scale).roundToInt().coerceAtLeast(12))
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics = guiGraphics,
                font = font,
                text = clipped,
                centerX = px + 4 + textAreaW * 0.5f,
                centerY = py + bh * 0.5f,
                scale = scale,
                color = txt,
                shadow = false
            )
            ModernUiRenderer.drawModernSwitch(
                guiGraphics = guiGraphics,
                x = sx,
                y = sy,
                width = switchW,
                height = switchH,
                enabled = enabled,
                animT = switchAnimator.step(key, enabled, dt),
                hoverT = hoverT,
                onColor = onColor
            )
        }

        // Row 1 Right: Free Look
        drawTogglePill("sw_free_look", col1X, row1Y, col1W, freeLookFill, freeLookBorder, freeLookTxt, freeLookLabel, freeLookEnabled, freeLookHoverT, UiTheme.AMBER_ACCENT)
        // Row 2 Right: Remember Choice
        drawTogglePill("sw_remember", col1X, row2Y, col1W, rememberFill, rememberBorder, rememberTxt, rememberLabel, rememberEnabled, rememberHoverT, UiTheme.TEAL_ACCENT)
        // Row 1 Left: Smart Rules
        drawTogglePill("sw_smart_rules", col0X, row1Y, col0W, smartFill, smartBorder, smartTxt, smartRulesLabel, smartRulesEnabled, smartHoverT, UiTheme.SWITCH_ON)
        // Row 2 Left: Edit Layout
        drawTogglePill("sw_edit_layout", col0X, row2Y, col0W, editFill, editBorder, editTxt, editLayoutLabel, isLayoutEditMode, editHoverT, UiTheme.PURPLE_BRIGHT)
        // Row 3 Left: Themes
        ModernUiRenderer.drawFloatingPanel(
            guiGraphics, col0X, row3Y, col0W, bh, UiTheme.RADIUS_PILL,
            themesFill, themesBorder, shadowSpread = 4f, shadowAlpha = 0.25f, topHighlight = false
        )
        ModernUiIcons.drawTintedIcon(
            guiGraphics = guiGraphics,
            texture = ModernUiIcons.PALETTE,
            centerX = col0X + 10.5f,
            centerY = row3Y + bh * 0.5f,
            size = 9.5f,
            tintArgb = themesTxt
        )
        RadialRenderUtils.drawScaledCenteredText(
            guiGraphics = guiGraphics,
            font = font,
            text = themesLabel,
            centerX = col0X + 12 + (col0W - 14) * 0.5f,
            centerY = row3Y + bh * 0.5f,
            scale = scale,
            color = themesTxt,
            shadow = false
        )
        // Row 3 Right: Ignored Filter
        drawTogglePill("sw_ignored", col1X, row3Y, col1W, ignoredFill, ignoredBorder, ignoredTxt, ignoredLabel, showIgnoredOnly, ignoredHoverT, UiTheme.RED_ACCENT)
        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun openThemeOverlay() {
        contextMenu = null
        ignoredTriggersOverlay = null
        groupEditorOverlay = null
        virtualKeyboard = null
        if (isLayoutEditMode) {
            isLayoutEditMode = false
            activeSliceDrag = null
        }
        themeOverlay = ThemeAppearanceOverlay(
            bridge = bridge,
            screenWidth = width,
            screenHeight = height,
            onThemeChanged = {
                particleSystem.reset()
            },
            onClose = {
                themeOverlay = null
                syncMouseGrabState()
            }
        )
        syncMouseGrabState()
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

    private fun renderSmartRulesTooltip(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        val enabled = bridge.isSmartRulesEnabled()
        val titleKey = if (enabled) "easykeybind.radial.smart_rules.on" else "easykeybind.radial.smart_rules.off"
        val title = Component.translatable(titleKey).withStyle(ChatFormatting.GREEN, ChatFormatting.BOLD)
        val desc = Component.translatable("easykeybind.smart_rules.tooltip").withStyle(ChatFormatting.GRAY)
        val maxTooltipW = min(220, (width - 20).coerceAtLeast(110))
        val lines = font.split(title, maxTooltipW) + font.split(desc, maxTooltipW)
        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 450f)
        guiGraphics.renderTooltip(font, lines, mouseX, mouseY)
        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun renderEditLayoutTooltip(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        val titleKey = if (isLayoutEditMode) "easykeybind.radial.edit_layout.on" else "easykeybind.radial.edit_layout.off"
        val title = Component.translatable(titleKey).withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD)
        val desc = Component.translatable("easykeybind.edit_layout.tooltip").withStyle(ChatFormatting.GRAY)
        val maxTooltipW = min(220, (width - 20).coerceAtLeast(110))
        val lines = font.split(title, maxTooltipW) + font.split(desc, maxTooltipW)
        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 450f)
        guiGraphics.renderTooltip(font, lines, mouseX, mouseY)
        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun renderIgnoredFilterTooltip(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        val titleKey = if (showIgnoredOnly) "easykeybind.radial.ignored_filter.on" else "easykeybind.radial.ignored_filter.off"
        val title = Component.translatable(titleKey).withStyle(ChatFormatting.RED, ChatFormatting.BOLD)
        val desc = Component.translatable("easykeybind.ignored_filter.tooltip").withStyle(ChatFormatting.GRAY)
        val maxTooltipW = min(220, (width - 20).coerceAtLeast(110))
        val lines = font.split(title, maxTooltipW) + font.split(desc, maxTooltipW)
        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 450f)
        guiGraphics.renderTooltip(font, lines, mouseX, mouseY)
        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun renderThemesTooltip(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        val title = Component.translatable("easykeybind.radial.themes.btn").withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)
        val desc = Component.translatable("easykeybind.radial.themes.tooltip").withStyle(ChatFormatting.GRAY)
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
        slice: RadialSlice,
        freeLookEnabled: Boolean
    ): CardBounds {
        val binding = slice.binding
        val compact = height < 310 || width < 520
        val pillH = if (compact) 21 else 25
        val padX = if (compact) 8 else 10
        val iconSize = if (compact) 14 else 16
        val iconGap = 6
        val badgeGap = 7

        val fullTitle = formatSliceDisplayTitle(slice)
        val isHoldAction = !slice.isGroup && (
            binding.id.contains("hold", ignoreCase = true) ||
                fullTitle.contains("hold", ignoreCase = true) ||
                fullTitle.contains("segurar", ignoreCase = true)
            )
        val contextText = binding.contextLabel
        val countText = if (slice.isGroup) "x${slice.members.size}" else null

        val badgeScale = if (compact) 0.64f else 0.70f
        val ctxBadgeW = (font.width(contextText) * badgeScale).roundToInt() + 12
        val countBadgeW = countText?.let { (font.width(it) * badgeScale).roundToInt() + 10 } ?: 0
        val holdBadgeW = if (isHoldAction) (font.width("HOLD") * badgeScale).roundToInt() + 12 else 0
        val extraCountGap = if (countBadgeW > 0) 4 else 0
        val interBadgeGap = if (isHoldAction) 4 else 0
        val totalBadgesW = countBadgeW + extraCountGap + ctxBadgeW + interBadgeGap + holdBadgeW
        val badgeH = if (compact) 12 else 14

        val maxPillW = (width - 20).coerceAtLeast(140)
        val fixedW = padX + iconSize + iconGap + badgeGap + totalBadgesW + padX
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
            freeLookEnabled -> UiTheme.AMBER_BORDER
            slice.isGroup -> UiTheme.PURPLE_BORDER
            binding.isIgnored -> UiTheme.GOLD_BORDER
            else -> UiTheme.CYAN_BORDER
        }
        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = pillX,
            y = pillY,
            w = pillW,
            h = pillH,
            radius = UiTheme.RADIUS_PANEL,
            fillColor = UiTheme.PANEL_BG,
            borderColor = pillBorderColor,
            shadowSpread = 8f,
            shadowAlpha = 0.38f,
            topHighlight = true
        )

        if (slice.isGroup) {
            renderStackedModIcons(
                guiGraphics = guiGraphics,
                members = slice.members,
                centerX = pillX + padX + iconSize / 2,
                centerY = pillY + pillH / 2,
                maxBoxSize = iconSize,
                alpha = 1.0f
            )
        } else {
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
        }

        val titleCenterX = pillX + padX + iconSize + iconGap + drawnTitleW * 0.5f
        RadialRenderUtils.drawScaledCenteredComponent(
            guiGraphics = guiGraphics,
            font = font,
            component = rawTitleComp,
            centerX = titleCenterX,
            centerY = pillY + pillH * 0.5f,
            scale = titleScale,
            color = UiTheme.TEXT_PRIMARY,
            shadow = false
        )

        val badgeY = pillY + (pillH - badgeH) / 2
        var curBadgeX = pillX + pillW - padX - totalBadgesW
        if (countText != null && countBadgeW > 0) {
            ModernUiRenderer.drawPillBadge(
                guiGraphics = guiGraphics,
                font = font,
                text = countText,
                x = curBadgeX,
                y = badgeY,
                w = countBadgeW,
                h = badgeH,
                bgColor = UiTheme.PURPLE_FILL_SOFT,
                borderColor = UiTheme.PURPLE_BORDER,
                textColor = UiTheme.PURPLE_TEXT,
                scale = badgeScale
            )
            curBadgeX += countBadgeW + extraCountGap
        }

        val ctxBadgeX = curBadgeX
        val (ctxFill, ctxBorder, ctxTxtColor) = when {
            contextText.startsWith("GUI", ignoreCase = true) ->
                Triple(UiTheme.PURPLE_FILL_SOFT, UiTheme.PURPLE_BORDER, UiTheme.PURPLE_TEXT)
            else ->
                Triple(UiTheme.CYAN_FILL_SOFT, UiTheme.CYAN_BORDER, UiTheme.CYAN_TEXT)
        }
        ModernUiRenderer.drawPillBadge(
            guiGraphics = guiGraphics,
            font = font,
            text = contextText,
            x = ctxBadgeX,
            y = badgeY,
            w = ctxBadgeW,
            h = badgeH,
            bgColor = ctxFill,
            borderColor = ctxBorder,
            textColor = ctxTxtColor,
            scale = badgeScale
        )

        if (isHoldAction) {
            val holdBadgeX = ctxBadgeX + ctxBadgeW + interBadgeGap
            ModernUiRenderer.drawPillBadge(
                guiGraphics = guiGraphics,
                font = font,
                text = "HOLD",
                x = holdBadgeX,
                y = badgeY,
                w = holdBadgeW,
                h = badgeH,
                bgColor = UiTheme.GOLD_FILL_SOFT,
                borderColor = UiTheme.GOLD_BORDER,
                textColor = UiTheme.GOLD_TEXT,
                scale = badgeScale
            )
        }

        guiGraphics.flush()
        guiGraphics.pose().popPose()
        return CardBounds(pillX, pillY, pillW, pillH)
    }

    private fun renderCenterIgnoredTopCard(
        guiGraphics: GuiGraphics,
        ignoredBindings: List<KeyBindingSnapshot>,
        isSatelliteCenter: Boolean,
        freeLookEnabled: Boolean
    ): CardBounds {
        val compact = height < 310 || width < 520
        val pillH = if (compact) 21 else 25
        val padX = if (compact) 8 else 10
        val iconSize = if (compact) 14 else 16
        val iconGap = 6
        val badgeGap = 7

        val titleKey = if (isSatelliteCenter) {
            "easykeybind.radial.trigger_ignored_chords_title"
        } else {
            "easykeybind.radial.trigger_ignored_title"
        }
        val fullTitle = Component.translatable(titleKey, ignoredBindings.size).string
        val badgeText = Component.translatable("easykeybind.tag.ignored").string
        val badgeScale = if (compact) 0.64f else 0.70f
        val badgeW = (font.width(badgeText) * badgeScale).roundToInt() + 12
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

        val pillBorderColor = if (freeLookEnabled) UiTheme.AMBER_BORDER else UiTheme.GOLD_BORDER
        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = pillX,
            y = pillY,
            w = pillW,
            h = pillH,
            radius = UiTheme.RADIUS_PANEL,
            fillColor = UiTheme.PANEL_BG,
            borderColor = pillBorderColor,
            shadowSpread = 8f,
            shadowAlpha = 0.38f,
            topHighlight = true
        )

        renderStackedModIcons(
            guiGraphics = guiGraphics,
            members = ignoredBindings,
            centerX = pillX + padX + iconSize / 2,
            centerY = pillY + pillH / 2,
            maxBoxSize = iconSize,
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
            color = UiTheme.GOLD_TEXT,
            shadow = false
        )

        val badgeY = pillY + (pillH - badgeH) / 2
        val badgeX = pillX + pillW - padX - badgeW
        ModernUiRenderer.drawPillBadge(
            guiGraphics = guiGraphics,
            font = font,
            text = badgeText,
            x = badgeX,
            y = badgeY,
            w = badgeW,
            h = badgeH,
            bgColor = UiTheme.GOLD_FILL_SOFT,
            borderColor = UiTheme.GOLD_BORDER,
            textColor = UiTheme.GOLD_TEXT,
            scale = badgeScale
        )

        guiGraphics.flush()
        guiGraphics.pose().popPose()
        return CardBounds(pillX, pillY, pillW, pillH)
    }

    /**
     * Left-side detail panel displayed in the free space to the left of the radial menu.
     * Shows mod, category, original defaultKey, ordered group actions (if grouped), optional lang description,
     * and conflicting actions, adapting dynamically to GUI Scale and screen dimensions.
     */
    private fun renderLeftDescriptionPanel(
        guiGraphics: GuiGraphics,
        slice: RadialSlice,
        curOuterRadius: Float,
        topCard: CardBounds,
        freeLookEnabled: Boolean
    ) {
        val binding = slice.binding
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

        val modSummary = if (slice.isGroup) {
            slice.members.map { it.modDisplayName }.distinct().joinToString(", ")
        } else {
            binding.modDisplayName
        }
        val modLine = "${Component.translatable("easykeybind.radial.detail.mod").string}: $modSummary"
        val catLine = "${Component.translatable("easykeybind.radial.detail.category").string}: ${Component.translatable(binding.categoryId).string}"
        val defLabel = binding.defaultKey.displayLabel.ifBlank {
            KeyboardKeyInfoResolver.safeGetInputKeyDisplayName(InputConstants.UNKNOWN)
        }
        val defLine = "${Component.translatable("easykeybind.radial.detail.default_key").string}: $defLabel"

        val descKey = if (!slice.isGroup) findDescriptionLangKey(binding.id) else null
        val descLines = if (descKey != null) {
            font.split(Component.translatable(descKey), scaledMaxW)
        } else {
            emptyList()
        }

        val memberIdSet = slice.members.mapTo(HashSet()) { it.id }
        val isMainSlice = activeBindings.any { it.id in memberIdSet }
        val conflictOthers = if (isMainSlice) {
            activeBindings.filter { it.id !in memberIdSet }
        } else {
            emptyList()
        }.ifEmpty {
            if (binding.key.isUnknown) {
                emptyList()
            } else {
                allBindingsSnapshot.filter { other ->
                    other.id !in memberIdSet &&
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
        val baseInfoLines = if (slice.isGroup) 2 else 3
        var contentH = pad * 2 + 16 + (lineStep * baseInfoLines) + (if (!slice.isGroup && binding.isIgnored) lineStep else 0) + 4
        val groupHeaderH = if (slice.isGroup) 3 + lineStep else 0
        val maxGroupMembersToShow = if (slice.isGroup) {
            ((maxPanelH - contentH - groupHeaderH) / lineStep).coerceIn(0, slice.members.size)
        } else {
            0
        }
        if (maxGroupMembersToShow > 0) {
            contentH += groupHeaderH + maxGroupMembersToShow * lineStep
        }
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
            freeLookEnabled -> UiTheme.AMBER_BORDER
            slice.isGroup -> UiTheme.PURPLE_BORDER
            binding.isIgnored -> UiTheme.GOLD_BORDER
            else -> UiTheme.CYAN_BORDER
        }
        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = panelX,
            y = panelY,
            w = panelW,
            h = panelH,
            radius = UiTheme.RADIUS_PANEL,
            fillColor = UiTheme.PANEL_BG,
            borderColor = panelBorderColor,
            shadowSpread = 8f,
            shadowAlpha = 0.38f,
            topHighlight = true
        )

        val tx = panelX + pad
        var ty = panelY + pad
        val bottomLimit = panelY + panelH - pad

        val headerTitle = RadialRenderUtils.ellipsize(
            font,
            Component.translatable("easykeybind.radial.details_title").string,
            innerW
        )
        val headerColor = when {
            freeLookEnabled -> UiTheme.AMBER_TEXT
            slice.isGroup -> UiTheme.PURPLE_TEXT
            else -> UiTheme.CYAN_TEXT
        }
        guiGraphics.drawString(font, Component.literal(headerTitle).withStyle(ChatFormatting.BOLD), tx, ty, headerColor, false)
        ty += 11
        ModernUiRenderer.drawDivider(
            guiGraphics = guiGraphics,
            x = tx,
            y = ty,
            w = innerW,
            color = when {
                freeLookEnabled -> ModernUiRenderer.withAlpha(UiTheme.AMBER_ACCENT, 0.35f)
                slice.isGroup -> ModernUiRenderer.withAlpha(UiTheme.PURPLE_BRIGHT, 0.35f)
                else -> UiTheme.DIVIDER
            }
        )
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
        if (!slice.isGroup) {
            drawDetailLine(catLine, 0xFFCBD5E1.toInt())
        }
        drawDetailLine(defLine, if (binding.isDefault) 0xFF34D399.toInt() else 0xFFFBBF24.toInt())
        if (!slice.isGroup && binding.isIgnored) {
            val timingName = Component.translatable(binding.ignoreTiming.translationKey).string
            drawDetailLine(
                "${Component.translatable("easykeybind.radial.detail.ignored_status").string} ($timingName)",
                0xFFFBBF24.toInt()
            )
        }

        if (maxGroupMembersToShow > 0 && ty + lineStep * 2 <= bottomLimit) {
            ty += 3
            drawDetailLine(
                Component.translatable("easykeybind.radial.detail.group_members", slice.members.size).string,
                UiTheme.PURPLE_TEXT
            )
            for (idx in 0 until maxGroupMembersToShow) {
                val member = slice.members[idx]
                val actionLabel = Component.translatable(member.id).string
                val lineColor = if (idx == 0) UiTheme.TEXT_PRIMARY else 0xFFD8D4EA.toInt()
                drawDetailLine("${idx + 1}. $actionLabel (${member.modDisplayName})", lineColor)
            }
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

    private fun renderCenterIgnoredDetailsPanel(
        guiGraphics: GuiGraphics,
        ignoredBindings: List<KeyBindingSnapshot>,
        curOuterRadius: Float,
        topCard: CardBounds,
        isSatelliteCenter: Boolean,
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

        val hintKey = when {
            freeLookEnabled -> "easykeybind.radial.trigger_ignored_free_look_hint"
            isSatelliteCenter -> "easykeybind.radial.trigger_ignored_chord_hint"
            else -> "easykeybind.radial.trigger_ignored_subtitle"
        }
        val hintLines = font.split(Component.translatable(hintKey), scaledMaxW)

        val headerAreaH = pad * 2 + 16
        val hintAreaH = hintLines.size * lineStep + 4
        val maxItemsToShow = ((maxPanelH - headerAreaH - hintAreaH) / lineStep).coerceIn(1, ignoredBindings.size)
        val hasOverflow = ignoredBindings.size > maxItemsToShow
        val shownItems = if (hasOverflow && maxItemsToShow > 1) maxItemsToShow - 1 else maxItemsToShow
        val totalLinesH = hintAreaH + shownItems * lineStep + (if (hasOverflow) lineStep else 0)
        val panelH = min(maxPanelH, headerAreaH + totalLinesH)
        val panelY = max(minTopY, (radialCenterY - panelH * 0.5f).toInt())
            .coerceAtMost((height - panelH - 8).coerceAtLeast(minTopY))

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0.0f, 0.0f, 200.0f)

        val panelBorderColor = if (freeLookEnabled) UiTheme.AMBER_BORDER else UiTheme.GOLD_BORDER
        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = panelX,
            y = panelY,
            w = panelW,
            h = panelH,
            radius = UiTheme.RADIUS_PANEL,
            fillColor = UiTheme.PANEL_BG,
            borderColor = panelBorderColor,
            shadowSpread = 8f,
            shadowAlpha = 0.38f,
            topHighlight = true
        )

        val tx = panelX + pad
        var ty = panelY + pad
        val bottomLimit = panelY + panelH - pad

        val titleKey = if (isSatelliteCenter) {
            "easykeybind.radial.trigger_ignored_chords_title"
        } else {
            "easykeybind.radial.trigger_ignored_title"
        }
        val headerTitle = RadialRenderUtils.ellipsize(
            font,
            Component.translatable(titleKey, ignoredBindings.size).string,
            innerW
        )
        guiGraphics.drawString(
            font,
            Component.literal(headerTitle).withStyle(ChatFormatting.BOLD),
            tx,
            ty,
            if (freeLookEnabled) UiTheme.AMBER_TEXT else UiTheme.GOLD_TEXT,
            false
        )
        ty += 11
        ModernUiRenderer.drawDivider(
            guiGraphics = guiGraphics,
            x = tx,
            y = ty,
            w = innerW,
            color = ModernUiRenderer.withAlpha(if (freeLookEnabled) UiTheme.AMBER_ACCENT else UiTheme.GOLD_ACCENT, 0.40f)
        )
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

        for (line in hintLines) {
            if (ty + lineStep > bottomLimit) break
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate(tx.toFloat(), ty.toFloat(), 0f)
            guiGraphics.pose().scale(textScale, textScale, 1f)
            guiGraphics.drawString(font, line, 0, 0, 0xFFB8C4D4.toInt(), false)
            guiGraphics.pose().popPose()
            ty += lineStep
        }
        ty += 3

        for (idx in 0 until shownItems) {
            val b = ignoredBindings[idx]
            val actionLabel = Component.translatable(b.id).string
            val timingName = Component.translatable(b.ignoreTiming.translationKey).string
            val lineText = if (isSatelliteCenter) {
                val secLabel = if (b.key.type == KeyInputType.MOUSE) {
                    KeyboardKeyInfoResolver.compactMouseLabel(b.key.value, b.key.displayLabel)
                } else {
                    b.key.displayLabel.ifBlank { "?" }
                }
                "[+ $secLabel] $actionLabel ($timingName)"
            } else {
                "• $actionLabel (${b.modDisplayName} • $timingName)"
            }
            drawDetailLine(lineText, if (idx == 0) UiTheme.GOLD_TEXT else 0xFFE2E8F0.toInt())
        }

        if (hasOverflow) {
            val remaining = ignoredBindings.size - shownItems
            drawDetailLine(
                Component.translatable("easykeybind.manager.tooltip.more", remaining).string,
                UiTheme.TEXT_MUTED
            )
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
        val resolvedUnifiedIndex = if (!isDefaultLookupMode && !isForcedInspectMode && !isPreviewMode) {
            RememberChoiceTracker.resolveRememberedTargetIndex(
                rememberChoiceEnabled = nowEnabled,
                rememberedChoiceId = bridge.getRememberedChoice(mainOrderTriggerKey()),
                targets = buildScrollTargets()
            )
        } else {
            null
        }
        hasRememberedPreselection = resolvedUnifiedIndex != null
        if (!hasMouseMovedSinceOpen && !hasScrolledInCombat) {
            hasExplicitSelection = resolvedUnifiedIndex != null
            combatSelectedIndex = resolvedUnifiedIndex ?: 0
        }
    }

    private fun matchesActiveModifierSnapshot(binding: KeyBindingSnapshot): Boolean {
        if (binding.key.isUnknown ||
            binding.key.type != conflictedKey.type ||
            binding.key.value != conflictedKey.value
        ) {
            return false
        }
        val custom = conflictedCustomModifier?.takeUnless { it.isUnknown }
        return if (custom != null) {
            binding.customModifier != null &&
                !binding.customModifier.isUnknown &&
                binding.customModifier.type == custom.type &&
                binding.customModifier.value == custom.value
        } else {
            !binding.hasCustomModifier && binding.modifier == conflictedModifier
        }
    }

    private fun onSmartRulesToggled() {
        bridge.toggleSmartRulesEnabled()
        refreshRadialEntries()
    }

    private fun toggleLayoutEditMode() {
        isLayoutEditMode = !isLayoutEditMode
        activeSliceDrag = null
        syncMouseGrabState()
    }

    private fun onIgnoredFilterToggled() {
        showIgnoredOnly = !showIgnoredOnly
        activeSliceDrag = null
        refreshRadialEntries()
        syncMouseGrabState()
    }

    private fun openGroupEditor(entry: RadialEntry) {
        val triggerKey = mainOrderTriggerKey()
        val availableSiblings = activeEntries
            .filter { !it.isGroup && it.entryId != entry.entryId }
            .map { it.primaryBinding }
        val keyLabel = buildString {
            val custom = conflictedCustomModifier?.takeUnless { it.isUnknown }
            if (custom != null) {
                append(custom.displayLabel.ifBlank { "?" })
                append(" + ")
            } else if (conflictedModifier != KeyModifierType.NONE) {
                append(conflictedModifier.shortLabel)
                append(" + ")
            }
            append(formatTriggerKeyHintLabel())
        }
        contextMenu = null
        ignoredTriggersOverlay = null
        activeSliceDrag = null
        groupEditorOverlay = GroupEditorOverlay(
            entry = entry,
            availableSiblings = availableSiblings,
            keyLabel = keyLabel,
            screenWidth = width,
            screenHeight = height,
            onSave = { groupId, groupName, orderedMemberIds, suppressedAutoSignatures ->
                if (entry.entryId != groupId) {
                    val oldGroupRuleKey = KeybindConfigStore.groupSmartRuleKey(entry.entryId)
                    val newGroupRuleKey = KeybindConfigStore.groupSmartRuleKey(groupId)
                    val existingRule = bridge.getSmartRule(oldGroupRuleKey)
                    if (existingRule != null) {
                        if (bridge.getSmartRule(newGroupRuleKey) == null) {
                            bridge.setSmartRule(newGroupRuleKey, existingRule)
                        }
                        bridge.setSmartRule(oldGroupRuleKey, null)
                    }
                    val existingOrder = bridge.getCustomSliceOrder(triggerKey)
                    if (existingOrder.isNotEmpty()) {
                        val memberSet = orderedMemberIds.toSet()
                        val updatedOrder = existingOrder.mapNotNull { id ->
                            when {
                                id == entry.entryId -> groupId
                                id in memberSet -> null
                                else -> id
                            }
                        }.distinct()
                        bridge.setCustomSliceOrder(triggerKey, updatedOrder)
                    }
                }
                bridge.saveOrUpdateCustomGroup(
                    triggerKey = triggerKey,
                    group = ActionGroupDefinition(
                        id = groupId,
                        name = groupName,
                        actionIds = orderedMemberIds
                    ),
                    suppressAutoSignatures = suppressedAutoSignatures
                )
                groupEditorOverlay = null
                refreshRadialEntries()
                syncMouseGrabState()
            },
            onUngroupAll = { _ ->
                bridge.ungroupRadialEntry(triggerKey, entry)
                groupEditorOverlay = null
                refreshRadialEntries()
                syncMouseGrabState()
            },
            onClose = {
                groupEditorOverlay = null
                syncMouseGrabState()
            },
            font = font
        )
        syncMouseGrabState()
    }

    private fun finishSliceDrag(mouseX: Double, mouseY: Double) {
        val drag = activeSliceDrag ?: return
        activeSliceDrag = null
        if (!drag.hasDragged && hypot(mouseX - drag.startX, mouseY - drag.startY) <= 4.0) {
            if (!drag.isSatellite && !isDefaultLookupMode && drag.sourceIndex in activeEntries.indices) {
                val tappedEntry = activeEntries[drag.sourceIndex]
                if (tappedEntry.isGroup) {
                    openGroupEditor(tappedEntry)
                }
            }
            return
        }
        if (!drag.isSatellite) {
            if (slices.size <= 1) return
            val targetIdx = RadialGeometry.hitTestSlice(
                centerX = radialCenterX.toDouble(),
                centerY = radialCenterY.toDouble(),
                innerRadius = innerRadius.toDouble(),
                outerRadius = (outerRadius * 1.18f).toDouble(),
                sliceCount = slices.size,
                mouseX = mouseX,
                mouseY = mouseY
            )
            if (targetIdx !in activeEntries.indices || targetIdx == drag.sourceIndex || drag.sourceIndex !in activeEntries.indices) {
                return
            }
            val sourceEntry = activeEntries[drag.sourceIndex]
            val targetEntry = activeEntries[targetIdx]
            val triggerKey = mainOrderTriggerKey()
            val heldMs = if (drag.hoverTargetIndex == targetIdx && drag.hoverStartedAtMs > 0L) {
                (System.currentTimeMillis() - drag.hoverStartedAtMs).coerceAtLeast(0L)
            } else {
                0L
            }
            if (!isDefaultLookupMode && heldMs >= HOLD_TO_GROUP_MS) {
                val mergedGroup = bridge.mergeRadialEntriesIntoGroup(
                    triggerKey = triggerKey,
                    sourceEntry = sourceEntry,
                    targetEntry = targetEntry,
                    visibleEntryIds = activeEntries.map { it.entryId }
                )
                refreshRadialEntries()
                val newIdx = if (mergedGroup != null) {
                    slices.indexOfFirst { it.entryId == mergedGroup.id }
                } else {
                    -1
                }
                val resolvedIdx = if (newIdx >= 0) {
                    newIdx
                } else {
                    targetIdx.coerceIn(0, (slices.size - 1).coerceAtLeast(0))
                }
                lastRenderedMainHoverIndex = resolvedIdx
                combatSelectedIndex = resolvedIdx.coerceIn(0, (totalSelectableCount() - 1).coerceAtLeast(0))
            } else {
                val visibleIds = activeEntries.map { it.entryId }
                val updatedOrder = RadialSliceOrderHelper.swapInOrder(
                    existingOrder = bridge.getCustomSliceOrder(triggerKey),
                    visibleIds = visibleIds,
                    idA = sourceEntry.entryId,
                    idB = targetEntry.entryId
                )
                bridge.setCustomSliceOrder(triggerKey, updatedOrder)
                activeEntries[drag.sourceIndex] = targetEntry
                activeEntries[targetIdx] = sourceEntry
                activeBindings = activeEntries.flatMap { it.members }.toMutableList()
                slices = RadialGeometry.buildGroupedSlices(activeEntries)
                lastRenderedMainHoverIndex = targetIdx
                combatSelectedIndex = targetIdx.coerceIn(0, (totalSelectableCount() - 1).coerceAtLeast(0))
            }
        } else {
            if (!hasSatellite || satelliteSlices.size <= 1) return
            val targetIdx = RadialGeometry.hitTestSlice(
                centerX = satCenterX.toDouble(),
                centerY = satCenterY.toDouble(),
                innerRadius = satInnerRadius.toDouble(),
                outerRadius = (satOuterRadius * 1.18f).toDouble(),
                sliceCount = satelliteSlices.size,
                mouseX = mouseX,
                mouseY = mouseY
            )
            if (targetIdx !in satelliteBindings.indices || targetIdx == drag.sourceIndex || drag.sourceIndex !in satelliteBindings.indices) {
                return
            }
            val sourceBinding = satelliteBindings[drag.sourceIndex]
            val targetBinding = satelliteBindings[targetIdx]
            val visibleIds = satelliteBindings.map { it.id }
            val triggerKey = satelliteOrderTriggerKey()
            val updatedOrder = RadialSliceOrderHelper.swapInOrder(
                existingOrder = bridge.getCustomSliceOrder(triggerKey),
                visibleIds = visibleIds,
                idA = sourceBinding.id,
                idB = targetBinding.id
            )
            bridge.setCustomSliceOrder(triggerKey, updatedOrder)
            val mutableSat = satelliteBindings.toMutableList()
            mutableSat[drag.sourceIndex] = targetBinding
            mutableSat[targetIdx] = sourceBinding
            satelliteBindings = mutableSat
            satelliteSlices = RadialGeometry.buildSlices(satelliteBindings)
            lastRenderedSatHoverIndex = targetIdx
        }
    }

    private fun refreshRadialEntries() {
        val latestList = bridge.snapshotAllBindings()
        allBindingsSnapshot = latestList
        val isScreenOpen = parentScreen != null

        val rawActive = when {
            showIgnoredOnly -> {
                if (isDefaultLookupMode) {
                    latestList.filter { it.id in initialLookupIds && it.isIgnored }
                } else {
                    latestList.filter { b ->
                        b.isIgnored &&
                            matchesActiveModifierSnapshot(b) &&
                            (isForcedInspectMode || isPreviewMode || (b.isActiveInCurrentState && ConflictDetector.isContextCompatibleWithScreenState(b, isScreenOpen)))
                    }
                }
            }
            isDefaultLookupMode -> {
                latestList.filter { it.id in initialLookupIds }
            }
            isForcedInspectMode -> latestList.filter { b ->
                matchesActiveModifierSnapshot(b)
            }
            isPreviewMode -> latestList.filter { b ->
                !b.isIgnored && matchesActiveModifierSnapshot(b)
            }
            else -> {
                val rawPool = latestList.filter { b ->
                    !b.isIgnored &&
                        matchesActiveModifierSnapshot(b) &&
                        b.isActiveInCurrentState &&
                        ConflictDetector.isContextCompatibleWithScreenState(b, isScreenOpen)
                }
                if (bridge.isSmartRulesEnabled()) {
                    val hiddenByGroup = bridge.collectHiddenBindingIdsByGroupSmartRules(mainOrderTriggerKey(), rawPool)
                    rawPool.filter { it.id !in hiddenByGroup && it.matchesSmartRuleInCurrentState }
                } else {
                    rawPool
                }
            }
        }
        activeEntries = resolveMainEntries(rawActive)
        activeBindings = activeEntries.flatMap { it.members }.toMutableList()

        slices = RadialGeometry.buildGroupedSlices(activeEntries)
        satelliteBindings = computeSatelliteBindings()
        satelliteSlices = RadialGeometry.buildSlices(satelliteBindings)
        recomputeCenterIgnoredBindings()
        val targets = buildScrollTargets()
        val total = targets.size
        if (!hasMouseMovedSinceOpen && !hasScrolledInCombat && !isDefaultLookupMode && !isForcedInspectMode && !isPreviewMode) {
            val rememberedIdx = RememberChoiceTracker.resolveRememberedTargetIndex(
                rememberChoiceEnabled = bridge.isRememberChoice(),
                rememberedChoiceId = bridge.getRememberedChoice(mainOrderTriggerKey()),
                targets = targets
            )
            hasRememberedPreselection = rememberedIdx != null
            hasExplicitSelection = rememberedIdx != null
            combatSelectedIndex = rememberedIdx ?: 0
        } else {
            combatSelectedIndex = if (total > 0) combatSelectedIndex.coerceIn(0, total - 1) else 0
        }
        if (lastRenderedMainHoverIndex !in slices.indices) {
            lastRenderedMainHoverIndex = -1
        }
        if (lastRenderedSatHoverIndex !in satelliteSlices.indices) {
            lastRenderedSatHoverIndex = -1
        }
        recomputeLayout()
        virtualKeyboard?.refreshFromPlatform()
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

    override fun mouseDragged(mouseX: Double, mouseY: Double, button: Int, dragX: Double, dragY: Double): Boolean {
        val activeThemeModal = themeOverlay
        if (activeThemeModal != null) {
            return activeThemeModal.mouseDragged(mouseX, mouseY, button)
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            activeSliceDrag?.let { drag ->
                hasMouseMovedSinceOpen = true
                drag.currentX = mouseX
                drag.currentY = mouseY
                if (!drag.hasDragged && hypot(mouseX - drag.startX, mouseY - drag.startY) > 4.0) {
                    drag.hasDragged = true
                }
                return true
            }
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY)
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
        val activeThemeModal = themeOverlay
        if (activeThemeModal != null) {
            mouseHoldTracker.markUiConsumedPress(button)
            return activeThemeModal.mouseClicked(mouseX, mouseY, button)
        }

        val groupEditor = groupEditorOverlay
        if (groupEditor != null) {
            mouseHoldTracker.markUiConsumedPress(button)
            if (groupEditor.isMouseOver(mouseX, mouseY)) {
                return groupEditor.handleClick(mouseX, mouseY, button)
            } else {
                groupEditorOverlay = null
                syncMouseGrabState()
                return true
            }
        }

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
                    if (smartRulesToggleRect?.contains(mouseX, mouseY) == true) {
                        onSmartRulesToggled()
                        syncMouseGrabState()
                        return true
                    }
                    if (editLayoutToggleRect?.contains(mouseX, mouseY) == true) {
                        toggleLayoutEditMode()
                        return true
                    }
                    if (themesToggleRect?.contains(mouseX, mouseY) == true) {
                        openThemeOverlay()
                        return true
                    }
                    if (ignoredToggleRect?.contains(mouseX, mouseY) == true) {
                        onIgnoredFilterToggled()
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
                when (val clickResult = menu.handleClickResult(mouseX, mouseY, button)) {
                    is ContextMenuClickResult.Basic -> {
                        executeContextAction(clickResult.binding, clickResult.action, menu.quickPlan)
                    }
                    is ContextMenuClickResult.IgnoreWithTiming -> {
                        bridge.setIgnoredWithTiming(clickResult.binding.id, true, clickResult.timing)
                        contextMenu = null
                        val remove = clickResult.applyIgnore && !showIgnoredOnly && !isDefaultLookupMode && !isForcedInspectMode && !isPreviewMode
                        refreshBindingsAfterEdit(clickResult.binding.id, removeIfResolved = remove)
                        syncMouseGrabState()
                    }
                    is ContextMenuClickResult.SetContextOverride -> {
                        bridge.setContextOverride(clickResult.binding.id, clickResult.mode)
                        contextMenu = null
                        val updatedSnapshot = bridge.snapshotAllBindings().firstOrNull { it.id == clickResult.binding.id }
                        val resolvedByContext = !showIgnoredOnly &&
                            !isDefaultLookupMode &&
                            !isForcedInspectMode &&
                            !isPreviewMode &&
                            updatedSnapshot != null &&
                            !updatedSnapshot.isActiveInCurrentState
                        refreshBindingsAfterEdit(clickResult.binding.id, removeIfResolved = resolvedByContext)
                        syncMouseGrabState()
                    }
                    is ContextMenuClickResult.OpenSmartRuleForTarget -> {
                        bridge.setSmartRulesEnabled(true)
                        val capturedContext = bridge.getCurrentRuleContext()
                        contextMenu = null
                        val targetSlice = clickResult.groupSlice
                        val targetGroupDisplayName = if (clickResult.isGroupTarget) {
                            formatSliceDisplayTitle(targetSlice)
                        } else {
                            ""
                        }
                        openingChildSmartRulesScreen = true
                        Minecraft.getInstance().setScreen(
                            SmartVisibilityRulesScreen(
                                binding = clickResult.binding,
                                bridge = bridge,
                                parentScreen = this,
                                initialRuleContext = capturedContext,
                                ruleKeyOverride = clickResult.ruleKey,
                                groupMembers = if (clickResult.isGroupTarget) targetSlice.members else emptyList(),
                                groupDisplayName = targetGroupDisplayName,
                                onSaved = {
                                    if (clickResult.isGroupTarget) {
                                        refreshRadialEntries()
                                        val minNeeded = if (isDefaultLookupMode || isForcedInspectMode || isPreviewMode) 1 else 2
                                        if (!showIgnoredOnly &&
                                            activeBindings.size < minNeeded &&
                                            virtualKeyboard == null &&
                                            !isLayoutEditMode &&
                                            groupEditorOverlay == null
                                        ) {
                                            closeAndRestoreScreen()
                                        } else {
                                            syncMouseGrabState()
                                        }
                                    } else {
                                        val updatedSnapshot = bridge.snapshotAllBindings().firstOrNull { it.id == clickResult.binding.id }
                                        val resolvedByRule = !showIgnoredOnly &&
                                            !isDefaultLookupMode &&
                                            !isForcedInspectMode &&
                                            !isPreviewMode &&
                                            updatedSnapshot != null &&
                                            !updatedSnapshot.matchesSmartRuleInCurrentState
                                        refreshBindingsAfterEdit(clickResult.binding.id, removeIfResolved = resolvedByRule)
                                        syncMouseGrabState()
                                    }
                                }
                            )
                        )
                    }
                    null -> Unit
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
                    if (smartRulesToggleRect?.contains(mouseX, mouseY) == true) {
                        onSmartRulesToggled()
                        syncMouseGrabState()
                        return true
                    }
                    if (editLayoutToggleRect?.contains(mouseX, mouseY) == true) {
                        toggleLayoutEditMode()
                        return true
                    }
                    if (themesToggleRect?.contains(mouseX, mouseY) == true) {
                        openThemeOverlay()
                        return true
                    }
                    if (ignoredToggleRect?.contains(mouseX, mouseY) == true) {
                        onIgnoredFilterToggled()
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
                val target = resolveUnifiedTarget(combatSelectedIndex)
                if (target != null && confirmScrollTarget(target)) {
                    return true
                }
            }
            return true
        }

        // Top-right toggle buttons (Smart Rules, Free Look, Edit Layout, Remember Choice, Themes, Ignored)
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
        if (button == 0 && smartRulesToggleRect?.contains(mouseX, mouseY) == true) {
            mouseHoldTracker.markUiConsumedPress(button)
            onSmartRulesToggled()
            syncMouseGrabState()
            return true
        }
        if (button == 0 && editLayoutToggleRect?.contains(mouseX, mouseY) == true) {
            mouseHoldTracker.markUiConsumedPress(button)
            toggleLayoutEditMode()
            return true
        }
        if (button == 0 && themesToggleRect?.contains(mouseX, mouseY) == true) {
            mouseHoldTracker.markUiConsumedPress(button)
            openThemeOverlay()
            return true
        }
        if (button == 0 && ignoredToggleRect?.contains(mouseX, mouseY) == true) {
            mouseHoldTracker.markUiConsumedPress(button)
            onIgnoredFilterToggled()
            return true
        }

        val keyboard = virtualKeyboard
        if (keyboard != null && keyboard.isMouseOver(mouseX, mouseY)) {
            mouseHoldTracker.markUiConsumedPress(button)
            return keyboard.handleClick(mouseX, mouseY, button)
        }

        // Middle-click when Free Look is ON in GUI (ungrabbed) or on remembered pre-selected slice confirms active choice
        if (!isLayoutEditMode &&
            button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE &&
            totalSelectableCount() > 0 &&
            ((isCombatScrollActive() && hasScrolledInCombat) || (!hasMouseMovedSinceOpen && hasRememberedPreselection))
        ) {
            val target = resolveUnifiedTarget(combatSelectedIndex)
            if (target != null && confirmScrollTarget(target)) {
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

        val hitMainCenter = !isDefaultLookupMode &&
            mainCenterIgnoredBindings.isNotEmpty() &&
            RadialGeometry.isPointInCenterHub(
                centerX = radialCenterX.toDouble(),
                centerY = radialCenterY.toDouble(),
                innerRadius = innerRadius.toDouble(),
                mouseX = mouseX,
                mouseY = mouseY
            )

        val hitSatCenter = !isDefaultLookupMode &&
            satActive &&
            satelliteCenterIgnoredBindings.isNotEmpty() &&
            RadialGeometry.isPointInCenterHub(
                centerX = satCenterX.toDouble(),
                centerY = satCenterY.toDouble(),
                innerRadius = satInnerRadius.toDouble(),
                mouseX = mouseX,
                mouseY = mouseY
            )

        val distFromCenter = hypot(mouseX - radialCenterX, mouseY - radialCenterY)
        val distFromSatCenter = if (satActive) {
            hypot(mouseX - satCenterX, mouseY - satCenterY)
        } else {
            Double.MAX_VALUE
        }

        if (isLayoutEditMode && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            if (hitMainIndex in slices.indices) {
                hasMouseMovedSinceOpen = true
                activeSliceDrag = SliceDragState(
                    isSatellite = false,
                    sourceIndex = hitMainIndex,
                    binding = slices[hitMainIndex].binding,
                    entry = activeEntries.getOrNull(hitMainIndex),
                    startX = mouseX,
                    startY = mouseY,
                    currentX = mouseX,
                    currentY = mouseY
                )
                return true
            } else if (hitSatIndex in satelliteSlices.indices) {
                hasMouseMovedSinceOpen = true
                activeSliceDrag = SliceDragState(
                    isSatellite = true,
                    sourceIndex = hitSatIndex,
                    binding = satelliteSlices[hitSatIndex].binding,
                    entry = null,
                    startX = mouseX,
                    startY = mouseY,
                    currentX = mouseX,
                    currentY = mouseY
                )
                return true
            }
            // Do not close radial on accidental outside click while in Edit Layout Mode
            return true
        }

        // Explicit Left-Click on center hub runs eligible ignored binds even before mouse movement with Remember Choice: ON
        if (!isLayoutEditMode && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            if (hitMainCenter) {
                confirmMainCenterIgnored()
                return true
            }
            if (hitSatCenter) {
                confirmSatelliteCenterIgnored()
                return true
            }
        }

        if (!isLayoutEditMode &&
            !hasMouseMovedSinceOpen &&
            hasRememberedPreselection &&
            totalSelectableCount() > 0 &&
            distFromCenter <= outerRadius * 1.4 &&
            hitSatIndex !in satelliteSlices.indices
        ) {
            val preselectedTarget = resolveUnifiedTarget(combatSelectedIndex)
            if (preselectedTarget != null) {
                if (button == 0) {
                    if (confirmScrollTarget(preselectedTarget)) {
                        return true
                    }
                } else if (button == 1) {
                    when (preselectedTarget.kind) {
                        RadialScrollTargetKind.MAIN_SLICE -> slices.getOrNull(preselectedTarget.sliceIndex)?.let { preselected ->
                            openContextMenuForSlice(preselected, mouseX.toInt(), mouseY.toInt(), isSatellite = false)
                            return true
                        }
                        RadialScrollTargetKind.SATELLITE_SLICE -> satelliteSlices.getOrNull(preselectedTarget.sliceIndex)?.let { preselected ->
                            openContextMenuForSlice(preselected, mouseX.toInt(), mouseY.toInt(), isSatellite = true)
                            return true
                        }
                        RadialScrollTargetKind.MAIN_CENTER,
                        RadialScrollTargetKind.SATELLITE_CENTER -> Unit
                    }
                }
            }
        }

        if (hitMainIndex in slices.indices) {
            val clickedSlice = slices[hitMainIndex]
            if (button == 0) {
                confirmSelection(clickedSlice)
                return true
            } else if (button == 1) {
                openContextMenuForSlice(clickedSlice, mouseX.toInt(), mouseY.toInt(), isSatellite = false)
                return true
            }
        } else if (hitSatIndex in satelliteSlices.indices) {
            val clickedSatSlice = satelliteSlices[hitSatIndex]
            if (button == 0) {
                confirmSatelliteSelection(clickedSatSlice)
                return true
            } else if (button == 1) {
                openContextMenuForSlice(clickedSatSlice, mouseX.toInt(), mouseY.toInt(), isSatellite = true)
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
        if (themeOverlay?.mouseReleased(button) == true) {
            mouseHoldTracker.consumeMouseReleased(button)
            return true
        }
        if (isCombatGameplayMouseButton(button)) {
            return false
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && activeSliceDrag != null) {
            finishSliceDrag(mouseX, mouseY)
        }
        if (!mouseHoldTracker.consumeMouseReleased(button)) {
            return false
        }
        return super.mouseReleased(mouseX, mouseY, button)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        val activeThemeModal = themeOverlay
        if (activeThemeModal != null) {
            return activeThemeModal.mouseScrolled(mouseX, mouseY, scrollY)
        }
        val groupEditor = groupEditorOverlay
        if (groupEditor != null) {
            return groupEditor.handleScroll(scrollY)
        }
        val ignoredPanel = ignoredTriggersOverlay
        if (ignoredPanel != null) {
            return ignoredPanel.handleScroll(scrollY)
        }
        if (isCombatScrollActive()) {
            return handleCombatScroll(scrollY)
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
    }

    override fun charTyped(codePoint: Char, modifiers: Int): Boolean {
        if (themeOverlay?.charTyped(codePoint) == true) {
            return true
        }
        if (groupEditorOverlay?.handleCharTyped(codePoint, modifiers) == true) {
            return true
        }
        return super.charTyped(codePoint, modifiers)
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        val currentWin = Minecraft.getInstance().window?.window ?: 0L
        if (KeyConflictResolver.isSystemOrSuperKeyEvent(currentWin, keyCode, GLFW.GLFW_PRESS, modifiers)) {
            return false
        }
        val activeThemeModal = themeOverlay
        if (activeThemeModal != null) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                KeyConflictResolver.clearFreshScreenKeyPress()
            }
            if (activeThemeModal.keyPressed(keyCode, modifiers)) {
                return true
            }
            return !isMovementKey(keyCode, scanCode)
        }

        val groupEditor = groupEditorOverlay
        if (groupEditor != null) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                KeyConflictResolver.clearFreshScreenKeyPress()
            }
            if (groupEditor.handleKeyPressed(keyCode, scanCode, modifiers)) {
                return true
            }
            return !isMovementKey(keyCode, scanCode)
        }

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
            if (isLayoutEditMode) {
                toggleLayoutEditMode()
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

    override fun removed() {
        pendingOnCloseIgnoredActions.clear()
        if (!openingChildSmartRulesScreen) {
            showIgnoredOnly = false
        }
        val bg = backgroundModScreen
        val handoff = handingOffBackgroundModScreen
        backgroundModScreen = null
        backgroundModScreenHoldKey = KeyCode.UNKNOWN
        backgroundModScreenInitialized = false
        handingOffBackgroundModScreen = false
        if (bg != null && !handoff) {
            runCatching {
                runBackgroundModScreenAction {
                    bg.removed()
                }
            }
        }
        KeyConflictResolver.onRadialScreenRemoved(this)
        super.removed()
    }

    override fun onClose() {
        closeAndRestoreScreen()
    }

    fun closeForExternalDispatch() {
        closeAndRestoreScreen(runCloseIgnored = false, runSecondaryOnClose = false)
    }

    private fun closeAndRestoreScreen(
        extraSuppressedKeys: Collection<KeyCode> = emptyList(),
        runCloseIgnored: Boolean = true,
        deferBackgroundFocusHandoff: Boolean = false,
        suppressedExcludedIds: Set<String> = emptySet(),
        runSecondaryOnClose: Boolean = true
    ): PendingBackgroundHandoff? {
        openingChildSmartRulesScreen = false
        showIgnoredOnly = false
        themeOverlay?.mouseReleased(GLFW.GLFW_MOUSE_BUTTON_LEFT)
        val queuedSecondaryOnClose = if (runSecondaryOnClose && pendingOnCloseIgnoredActions.isNotEmpty()) {
            ArrayList(pendingOnCloseIgnoredActions).also { pendingOnCloseIgnoredActions.clear() }
        } else {
            pendingOnCloseIgnoredActions.clear()
            emptyList()
        }
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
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
        val bg = backgroundModScreen
        val bgHoldKey = backgroundModScreenHoldKey
        val shouldKeepBgAlive = if (bg != null && runCloseIgnored) {
            if (parent != null) {
                true
            } else {
                !bgHoldKey.isUnknown &&
                    window != 0L &&
                    KeyConflictResolver.isWindowActiveAndFocused(mc) &&
                    KeyConflictResolver.isInputKeyPhysicallyDown(window, KeyConflictResolver.bridge.toInputKey(bgHoldKey))
            }
        } else {
            false
        }

        backgroundModScreen = null
        backgroundModScreenHoldKey = KeyCode.UNKNOWN
        backgroundModScreenInitialized = false
        if (bg != null && !shouldKeepBgAlive) {
            runCatching {
                runBackgroundModScreenAction {
                    bg.removed()
                }
            }
        }

        val pendingHandoff = if (bg != null && shouldKeepBgAlive) {
            PendingBackgroundHandoff(bg, bgHoldKey, parent)
        } else {
            null
        }
        val canDirectHandoffWithoutScreenClear = pendingHandoff != null &&
            !deferBackgroundFocusHandoff &&
            parent == null &&
            onCloseIgnoredBindings.isEmpty() &&
            queuedSecondaryOnClose.isEmpty()

        val ignoredOnCloseIds = if (runCloseIgnored) {
            onCloseIgnoredBindings.map { it.id }.toSet()
        } else {
            emptySet()
        }

        isClosingRadial = true
        try {
            KeyConflictResolver.runWithCloseTransitionSuppression(suppressedKeys) {
                KeyConflictResolver.suppressOtherMappingsOnKeyUntilRelease(
                    triggerKey = conflictedKey,
                    allowedMappingIds = suppressedExcludedIds + ignoredOnCloseIds
                )
                if (parent != null) {
                    KeyConflictResolver.schedulePostCloseHeldMouseResync(preservedButtons)
                    this.removed()
                    (mc as MinecraftAccessor).`easykeybind$setScreenField`(parent)
                    restoreInitialMousePosition(parent)
                    KeyConflictResolver.restoreHeldMouseButtons(preservedButtons, allowWhenScreenOpen = true)
                    KeyConflictResolver.clearPostCloseHeldMouseResync()
                    KeyConflictResolver.resyncSecondaryHeldKeysAfterClose(suppressedKeys)
                } else if (canDirectHandoffWithoutScreenClear) {
                    KeyConflictResolver.resyncMovementKeys()
                    KeyConflictResolver.schedulePostCloseHeldMouseResync(preservedButtons)
                    handingOffBackgroundModScreen = true
                    this.removed()
                    BufferUploader.reset()
                    mc.mouseHandler.releaseMouse()
                    (mc as MinecraftAccessor).`easykeybind$setScreenField`(pendingHandoff!!.screen)
                    KeyConflictResolver.restoreHeldMouseButtons(preservedButtons, allowWhenScreenOpen = true)
                    KeyConflictResolver.clearPostCloseHeldMouseResync()
                    KeyConflictResolver.resyncSecondaryHeldKeysAfterClose(suppressedKeys)
                    if (!pendingHandoff.holdKey.isUnknown) {
                        KeyConflictResolver.markSuppressRadialUntilRelease(pendingHandoff.holdKey)
                        KeyConflictResolver.markKeyTriggeredCooldownAndSuppressRepeat(
                            keyCode = pendingHandoff.holdKey,
                            suppressRepeat = true,
                            applyCooldown = true
                        )
                    }
                } else {
                    KeyConflictResolver.resyncMovementKeys()
                    KeyConflictResolver.schedulePostCloseHeldMouseResync(preservedButtons)
                    mc.setScreen(null)
                    mc.mouseHandler.grabMouse()
                    KeyConflictResolver.resyncMovementKeys()
                    KeyConflictResolver.restoreHeldMouseButtons(preservedButtons, allowWhenScreenOpen = false)
                    KeyConflictResolver.resyncSecondaryHeldKeysAfterClose(suppressedKeys)
                    KeyConflictResolver.schedulePostCloseMovementResync()
                }
            }
        } finally {
            isClosingRadial = false
        }

        if (runCloseIgnored && onCloseIgnoredBindings.isNotEmpty()) {
            SimulatedKeyDispatcher.triggerIgnoredBindings(
                ignoredBindings = onCloseIgnoredBindings,
                physicalKey = conflictedKey,
                scanCode = pressedScanCode,
                modifiers = pressedModifiers,
                parentScreen = parent,
                allowHold = true
            )
            if (mc.screen != null && mc.screen !== parent) {
                KeyConflictResolver.markSuppressRadialUntilRelease(conflictedKey)
                KeyConflictResolver.markKeyTriggeredCooldownAndSuppressRepeat(
                    keyCode = conflictedKey,
                    suppressRepeat = true,
                    applyCooldown = true
                )
            }
        }

        if (queuedSecondaryOnClose.isNotEmpty()) {
            val groupedByKey = LinkedHashMap<KeyCode, MutableList<PendingOnCloseIgnoredAction>>()
            for (action in queuedSecondaryOnClose) {
                groupedByKey.getOrPut(action.physicalKey) { ArrayList() }.add(action)
            }
            for ((secKey, actions) in groupedByKey) {
                val stillPhysicallyDown = bridge.isKeyCodePhysicallyDown(secKey)
                val first = actions.first()
                SimulatedKeyDispatcher.triggerIgnoredBindings(
                    ignoredBindings = actions.map { it.binding },
                    physicalKey = secKey,
                    scanCode = first.scanCode,
                    modifiers = first.modifiers,
                    parentScreen = parent,
                    allowHold = stillPhysicallyDown,
                    holdPhysicalKey = secKey
                )
                if (mc.screen != null && mc.screen !== parent) {
                    KeyConflictResolver.markSuppressRadialUntilRelease(secKey)
                    KeyConflictResolver.markKeyTriggeredCooldownAndSuppressRepeat(
                        keyCode = secKey,
                        suppressRepeat = true,
                        applyCooldown = true
                    )
                }
            }
            if (parent == null) {
                KeyConflictResolver.resyncMovementKeys()
                KeyConflictResolver.restorePostCloseHeldMouseButtonsIfAny()
            }
        }

        if (pendingHandoff != null) {
            if (deferBackgroundFocusHandoff) {
                return pendingHandoff
            }
            if (!canDirectHandoffWithoutScreenClear) {
                finishDeferredBackgroundHandoff(pendingHandoff)
            }
        }
        return null
    }

    private fun finishDeferredBackgroundHandoff(handoff: PendingBackgroundHandoff?) {
        if (handoff == null) return
        val mc = Minecraft.getInstance()
        val bg = handoff.screen
        val expectedScreen = handoff.parentScreen
        val window = mc.window?.window ?: 0L
        val stillCanFocus = mc.screen === expectedScreen && (
            expectedScreen != null ||
                (!handoff.holdKey.isUnknown &&
                    window != 0L &&
                    KeyConflictResolver.isWindowActiveAndFocused(mc) &&
                    KeyConflictResolver.isInputKeyPhysicallyDown(window, KeyConflictResolver.bridge.toInputKey(handoff.holdKey)))
            )
        if (!stillCanFocus) {
            runCatching {
                runBackgroundModScreenAction {
                    bg.removed()
                }
            }
            return
        }
        BufferUploader.reset()
        mc.mouseHandler.releaseMouse()
        (mc as MinecraftAccessor).`easykeybind$setScreenField`(bg)
        if (!handoff.holdKey.isUnknown) {
            KeyConflictResolver.markSuppressRadialUntilRelease(handoff.holdKey)
            KeyConflictResolver.markKeyTriggeredCooldownAndSuppressRepeat(
                keyCode = handoff.holdKey,
                suppressRepeat = true,
                applyCooldown = true
            )
        }
    }

    private fun discardBackgroundHandoff(handoff: PendingBackgroundHandoff?) {
        val bg = handoff?.screen ?: return
        runCatching {
            runBackgroundModScreenAction {
                bg.removed()
            }
        }
    }

    fun restoreInitialMousePositionForExternal(parent: Screen) {
        restoreInitialMousePosition(parent)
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
        if (!isDefaultLookupMode && !isForcedInspectMode && !isPreviewMode) {
            val legacyKey = if (conflictedCustomModifier == null && conflictedModifier == KeyModifierType.NONE) {
                conflictedKey
            } else {
                KeyCode.UNKNOWN
            }
            bridge.recordRememberedChoice(
                triggerKey = mainOrderTriggerKey(),
                choiceId = RememberChoiceTracker.sliceChoiceId(slice.index),
                legacyKey = legacyKey,
                legacySliceIndex = slice.index
            )
        }
        KeyConflictResolver.markKeyTriggeredCooldownAndSuppressRepeat(conflictedKey)
        val conflictingIds = activeBindings.map { it.id }
        val chosenIds = if (slice.isGroup) slice.members.map { it.id }.toSet() else setOf(slice.binding.id)
        val parent = parentScreen
        val mc = Minecraft.getInstance()
        if (isPreviewMode && (mc.level == null || mc.player == null)) {
            val pendingBg = closeAndRestoreScreen(
                deferBackgroundFocusHandoff = true,
                suppressedExcludedIds = chosenIds
            )
            discardBackgroundHandoff(pendingBg)
            if (!slice.isGroup && slice.binding.id == KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID) {
                mc.setScreen(VisualKeybindManagerScreen(bridge, parent))
            }
            return
        }
        if (slice.isGroup) {
            val orderedIds = slice.members.map { it.id }
            if (parent != null) {
                val pendingBg = closeAndRestoreScreen(
                    deferBackgroundFocusHandoff = true,
                    suppressedExcludedIds = chosenIds
                )
                bridge.triggerGroupScreenBinding(
                    orderedKeyIds = orderedIds,
                    conflictingKeyIds = conflictingIds,
                    parentScreen = parent,
                    physicalKey = conflictedKey,
                    scanCode = pressedScanCode,
                    modifiers = pressedModifiers
                )
                finishDeferredBackgroundHandoff(pendingBg)
            } else {
                val pendingBg = closeAndRestoreScreen(
                    deferBackgroundFocusHandoff = true,
                    suppressedExcludedIds = chosenIds
                )
                bridge.triggerGroupBinding(
                    orderedKeyIds = orderedIds,
                    conflictingKeyIds = conflictingIds,
                    physicalKey = conflictedKey,
                    activeModifier = conflictedModifier,
                    activeCustomModifier = conflictedCustomModifier,
                    scanCode = pressedScanCode,
                    modifiers = pressedModifiers,
                    recordGrace = !isDefaultLookupMode && !isForcedInspectMode && !isPreviewMode,
                    forceSinglePulse = forceSinglePulse
                )
                KeyConflictResolver.resyncMovementKeys()
                KeyConflictResolver.restorePostCloseHeldMouseButtonsIfAny()
                finishDeferredBackgroundHandoff(pendingBg)
            }
            return
        }
        if (parent != null) {
            val pendingBg = closeAndRestoreScreen(
                deferBackgroundFocusHandoff = true,
                suppressedExcludedIds = chosenIds
            )
            bridge.triggerScreenBinding(
                keyId = slice.binding.id,
                conflictingKeyIds = conflictingIds,
                parentScreen = parent,
                physicalKey = conflictedKey,
                scanCode = pressedScanCode,
                modifiers = pressedModifiers
            )
            finishDeferredBackgroundHandoff(pendingBg)
        } else {
            val pendingBg = closeAndRestoreScreen(
                deferBackgroundFocusHandoff = true,
                suppressedExcludedIds = chosenIds
            )
            if (slice.binding.id == KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID) {
                discardBackgroundHandoff(pendingBg)
                mc.setScreen(VisualKeybindManagerScreen(bridge))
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
                recordGrace = !isDefaultLookupMode && !isForcedInspectMode && !isPreviewMode,
                forceSinglePulse = forceSinglePulse
            )
            KeyConflictResolver.resyncMovementKeys()
            KeyConflictResolver.restorePostCloseHeldMouseButtonsIfAny()
            finishDeferredBackgroundHandoff(pendingBg)
        }
    }

    private fun confirmSatelliteSelection(
        slice: RadialSlice,
        forceSinglePulse: Boolean = true,
        holdPhysicalKeyOverride: KeyCode? = null
    ) {
        if (!isDefaultLookupMode && !isForcedInspectMode && !isPreviewMode) {
            bridge.recordRememberedChoice(
                triggerKey = mainOrderTriggerKey(),
                choiceId = RememberChoiceTracker.satelliteSliceChoiceId(slice.index),
                legacyKey = conflictedKey,
                legacySliceIndex = -1
            )
        }
        val secondaryKey = slice.binding.key
        val secondaryScanCode = resolveScanCodeForKey(secondaryKey)
        KeyConflictResolver.markKeyTriggeredCooldownAndSuppressRepeat(conflictedKey)
        KeyConflictResolver.markKeyTriggeredCooldownAndSuppressRepeat(secondaryKey)
        val chosenIds = setOf(slice.binding.id)
        val conflictingIds = conflictingIdsForBinding(slice.binding)
        val parent = parentScreen
        val mc = Minecraft.getInstance()
        if (isPreviewMode && (mc.level == null || mc.player == null)) {
            val pendingBg = closeAndRestoreScreen(
                listOf(secondaryKey),
                deferBackgroundFocusHandoff = true,
                suppressedExcludedIds = chosenIds
            )
            KeyConflictResolver.suppressOtherMappingsOnKeyUntilRelease(secondaryKey, chosenIds)
            discardBackgroundHandoff(pendingBg)
            if (slice.binding.id == KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID) {
                mc.setScreen(VisualKeybindManagerScreen(bridge, parent))
            }
            return
        }
        if (parent != null) {
            val pendingBg = closeAndRestoreScreen(
                listOf(secondaryKey),
                deferBackgroundFocusHandoff = true,
                suppressedExcludedIds = chosenIds
            )
            KeyConflictResolver.suppressOtherMappingsOnKeyUntilRelease(secondaryKey, chosenIds)
            bridge.triggerScreenBinding(
                keyId = slice.binding.id,
                conflictingKeyIds = conflictingIds,
                parentScreen = parent,
                physicalKey = secondaryKey,
                scanCode = secondaryScanCode,
                modifiers = pressedModifiers
            )
            finishDeferredBackgroundHandoff(pendingBg)
        } else {
            val pendingBg = closeAndRestoreScreen(
                listOf(secondaryKey),
                deferBackgroundFocusHandoff = true,
                suppressedExcludedIds = chosenIds
            )
            KeyConflictResolver.suppressOtherMappingsOnKeyUntilRelease(secondaryKey, chosenIds)
            if (slice.binding.id == KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID) {
                discardBackgroundHandoff(pendingBg)
                mc.setScreen(VisualKeybindManagerScreen(bridge))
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
            finishDeferredBackgroundHandoff(pendingBg)
        }
    }

    private fun confirmMainCenterIgnored() {
        val eligible = mainCenterIgnoredBindings
        if (eligible.isEmpty()) return
        if (!isDefaultLookupMode && !isForcedInspectMode && !isPreviewMode) {
            val legacyKey = if (conflictedCustomModifier == null && conflictedModifier == KeyModifierType.NONE) {
                conflictedKey
            } else {
                KeyCode.UNKNOWN
            }
            bridge.recordRememberedChoice(
                triggerKey = mainOrderTriggerKey(),
                choiceId = RememberChoiceTracker.CENTER_IGNORED_CHOICE_ID,
                legacyKey = legacyKey,
                legacySliceIndex = -1
            )
        }
        KeyConflictResolver.markKeyTriggeredCooldownAndSuppressRepeat(conflictedKey)
        val chosenIds = eligible.mapTo(HashSet()) { it.id }
        val parent = parentScreen
        val mc = Minecraft.getInstance()
        if (isPreviewMode && (mc.level == null || mc.player == null)) {
            val pendingBg = closeAndRestoreScreen(
                runCloseIgnored = false,
                deferBackgroundFocusHandoff = true,
                suppressedExcludedIds = chosenIds
            )
            discardBackgroundHandoff(pendingBg)
            return
        }
        val pendingBg = closeAndRestoreScreen(
            runCloseIgnored = false,
            deferBackgroundFocusHandoff = true,
            suppressedExcludedIds = chosenIds
        )
        val allowHold = bridge.isKeyCodePhysicallyDown(conflictedKey)
        bridge.triggerIgnoredBindings(
            bindings = eligible,
            physicalKey = conflictedKey,
            scanCode = pressedScanCode,
            modifiers = pressedModifiers,
            parentScreen = parent,
            allowHold = allowHold,
            holdPhysicalKey = conflictedKey
        )
        if (mc.screen != null && mc.screen !== parent) {
            KeyConflictResolver.markSuppressRadialUntilRelease(conflictedKey)
            KeyConflictResolver.markKeyTriggeredCooldownAndSuppressRepeat(
                keyCode = conflictedKey,
                suppressRepeat = true,
                applyCooldown = true
            )
        }
        if (parent == null) {
            KeyConflictResolver.resyncMovementKeys()
            KeyConflictResolver.restorePostCloseHeldMouseButtonsIfAny()
        }
        finishDeferredBackgroundHandoff(pendingBg)
    }

    private fun confirmSatelliteCenterIgnored() {
        val eligible = satelliteCenterIgnoredBindings
        if (!hasSatellite || eligible.isEmpty()) return
        if (!isDefaultLookupMode && !isForcedInspectMode && !isPreviewMode) {
            bridge.recordRememberedChoice(
                triggerKey = mainOrderTriggerKey(),
                choiceId = RememberChoiceTracker.SATELLITE_CENTER_IGNORED_CHOICE_ID,
                legacyKey = conflictedKey,
                legacySliceIndex = -1
            )
            for (chordBinding in eligible) {
                if (chordBinding.key.isUnknown) continue
                val chordTriggerKey = RadialSliceOrderHelper.mainTriggerKey(
                    key = chordBinding.key,
                    modifier = chordBinding.modifier,
                    customModifier = chordBinding.customModifier ?: conflictedKey
                )
                bridge.recordRememberedChoice(
                    triggerKey = chordTriggerKey,
                    choiceId = RememberChoiceTracker.CENTER_IGNORED_CHOICE_ID
                )
            }
        }
        KeyConflictResolver.markKeyTriggeredCooldownAndSuppressRepeat(conflictedKey)
        val secondaryKeys = eligible.map { it.key }.filter { !it.isUnknown }.distinct()
        for (secKey in secondaryKeys) {
            KeyConflictResolver.markKeyTriggeredCooldownAndSuppressRepeat(secKey)
        }
        val chosenIds = eligible.mapTo(HashSet()) { it.id }
        val parent = parentScreen
        val mc = Minecraft.getInstance()
        if (isPreviewMode && (mc.level == null || mc.player == null)) {
            val pendingBg = closeAndRestoreScreen(
                extraSuppressedKeys = secondaryKeys,
                runCloseIgnored = false,
                deferBackgroundFocusHandoff = true,
                suppressedExcludedIds = chosenIds
            )
            for (secKey in secondaryKeys) {
                KeyConflictResolver.suppressOtherMappingsOnKeyUntilRelease(secKey, chosenIds)
            }
            discardBackgroundHandoff(pendingBg)
            return
        }
        val pendingBg = closeAndRestoreScreen(
            extraSuppressedKeys = secondaryKeys,
            runCloseIgnored = false,
            deferBackgroundFocusHandoff = true,
            suppressedExcludedIds = chosenIds
        )
        for (secKey in secondaryKeys) {
            KeyConflictResolver.suppressOtherMappingsOnKeyUntilRelease(secKey, chosenIds)
        }
        val allowHold = bridge.isKeyCodePhysicallyDown(conflictedKey)
        bridge.triggerIgnoredBindings(
            bindings = eligible,
            physicalKey = conflictedKey,
            scanCode = pressedScanCode,
            modifiers = pressedModifiers,
            parentScreen = parent,
            allowHold = allowHold,
            holdPhysicalKey = conflictedKey
        )
        if (mc.screen != null && mc.screen !== parent) {
            KeyConflictResolver.markSuppressRadialUntilRelease(conflictedKey)
            KeyConflictResolver.markKeyTriggeredCooldownAndSuppressRepeat(
                keyCode = conflictedKey,
                suppressRepeat = true,
                applyCooldown = true
            )
        }
        if (parent == null) {
            KeyConflictResolver.resyncMovementKeys()
            KeyConflictResolver.restorePostCloseHeldMouseButtonsIfAny()
        }
        finishDeferredBackgroundHandoff(pendingBg)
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

    private fun openContextMenuForSlice(
        slice: RadialSlice,
        anchorX: Int,
        anchorY: Int,
        isSatellite: Boolean = false
    ) {
        val latest = bridge.snapshotAllBindings()
        allBindingsSnapshot = latest
        val targetKey = if (slice.binding.key.isUnknown) conflictedKey else slice.binding.key
        val ignoredCount = getIgnoredBindingsForKey(latest, targetKey).size
        val hintCenterY = min((height - 9).toFloat(), radialCenterY + outerRadius + 14f)
        val maxBottomY = min(height - 24, (hintCenterY - 10f).toInt())
        val canGroupInRadial = !isSatellite &&
            !isDefaultLookupMode &&
            (slice.isGroup || activeEntries.size >= 2)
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
            canGroupInRadial = canGroupInRadial,
            font = font,
            smartRulesSnapshot = bridge.getSmartRulesSnapshot()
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
                    refreshBindingsAfterEdit(
                        target.id,
                        removeIfResolved = !showIgnoredOnly && !isDefaultLookupMode && !isForcedInspectMode && !isPreviewMode
                    )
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
                val shouldRemove = if (showIgnoredOnly) {
                    !nowIgnored
                } else {
                    nowIgnored && !isDefaultLookupMode && !isForcedInspectMode && !isPreviewMode
                }
                refreshBindingsAfterEdit(target.id, removeIfResolved = shouldRemove)
                syncMouseGrabState()
            }
            ContextMenuActionType.SET_SMART_RULE -> {
                bridge.setSmartRulesEnabled(true)
                val capturedContext = bridge.getCurrentRuleContext()
                contextMenu = null
                openingChildSmartRulesScreen = true
                Minecraft.getInstance().setScreen(
                    SmartVisibilityRulesScreen(
                        binding = target,
                        bridge = bridge,
                        parentScreen = this,
                        initialRuleContext = capturedContext,
                        onSaved = {
                            val updatedSnapshot = bridge.snapshotAllBindings().firstOrNull { it.id == target.id }
                            val resolvedByRule = !showIgnoredOnly &&
                                !isDefaultLookupMode &&
                                !isForcedInspectMode &&
                                !isPreviewMode &&
                                updatedSnapshot != null &&
                                !updatedSnapshot.matchesSmartRuleInCurrentState
                            refreshBindingsAfterEdit(target.id, removeIfResolved = resolvedByRule)
                            syncMouseGrabState()
                        }
                    )
                )
            }
            ContextMenuActionType.MANAGE_GROUP -> {
                val entry = contextMenu?.slice?.let { menuSlice ->
                    activeEntries.firstOrNull { it.entryId == menuSlice.entryId }
                } ?: activeEntries.firstOrNull { e -> e.members.any { it.id == target.id } }
                contextMenu = null
                if (entry != null && !isDefaultLookupMode) {
                    openGroupEditor(entry)
                } else {
                    syncMouseGrabState()
                }
            }
            ContextMenuActionType.SET_IGNORE_TIMING,
            ContextMenuActionType.SET_CONTEXT_OVERRIDE -> Unit
        }
    }

    private fun refreshBindingsAfterEdit(
        editedId: String,
        removeIfResolved: Boolean,
        addIfMissingForKey: Boolean = false
    ) {
        val latestList = bridge.snapshotAllBindings()
        allBindingsSnapshot = latestList
        if (showIgnoredOnly) {
            refreshRadialEntries()
            return
        }
        val latestById = latestList.associateBy { it.id }

        val wasMainBinding = activeBindings.any { it.id == editedId }
        val updatedPool: MutableList<KeyBindingSnapshot>
        if (removeIfResolved && wasMainBinding) {
            updatedPool = activeBindings.filterNot { it.id == editedId }.toMutableList()
            val minNeeded = if (isDefaultLookupMode || isForcedInspectMode || isPreviewMode) 1 else 2
            if (updatedPool.size < minNeeded && virtualKeyboard == null && !isLayoutEditMode && groupEditorOverlay == null) {
                closeAndRestoreScreen()
                return
            }
            if (updatedPool.isEmpty() && virtualKeyboard == null) {
                closeAndRestoreScreen()
                return
            }
        } else {
            updatedPool = activeBindings.mapNotNull { old -> latestById[old.id] }.toMutableList()
            if (addIfMissingForKey && updatedPool.none { it.id == editedId }) {
                latestById[editedId]?.let { updated ->
                    if (!updated.key.isUnknown &&
                        updated.key.type == conflictedKey.type &&
                        updated.key.value == conflictedKey.value &&
                        !updated.hasCustomModifier
                    ) {
                        updatedPool += updated
                    }
                }
            }
        }

        activeEntries = resolveMainEntries(updatedPool)
        activeBindings = activeEntries.flatMap { it.members }.toMutableList()
        slices = RadialGeometry.buildGroupedSlices(activeEntries)
        satelliteBindings = computeSatelliteBindings()
        satelliteSlices = RadialGeometry.buildSlices(satelliteBindings)
        recomputeCenterIgnoredBindings()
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
