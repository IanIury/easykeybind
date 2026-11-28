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
import org.ian.easykeybind.core.conflict.ConflictDetectionResult
import org.ian.easykeybind.core.conflict.QuickAssignPlan
import org.ian.easykeybind.core.conflict.RememberChoiceTracker
import org.ian.easykeybind.core.keyboard.KeyboardLayout
import org.ian.easykeybind.core.model.ContextMenuActionType
import org.ian.easykeybind.core.model.ContextMenuState
import org.ian.easykeybind.core.model.KeyBindingSnapshot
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
import org.lwjgl.glfw.GLFW
import org.lwjgl.opengl.GL11
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Modern, anti-aliased, non-pausing Radial ("Pie") Keybind Conflict Screen.
 * - Keeps player movement active while open (blocking the conflicted trigger key itself).
 * - Supports optional Combat Scroll Mode (free camera mouse grab + scroll selection + middle click).
 * - Renders stylized vector mouse icon in center hub when triggered by mouse buttons.
 * - Supports configurable mod shortcut forced inspection showing [Ignored] badges and IgnoredTriggersOverlay management.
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

    private var slices: List<RadialSlice> = RadialGeometry.buildSlices(activeBindings)
    private var contextMenu: ContextMenuOverlay? = null
    private var ignoredTriggersOverlay: IgnoredTriggersOverlay? = null
    private var virtualKeyboard: VirtualKeyboardWidget? = null

    private var openTimestampMs: Long = System.currentTimeMillis()
    private var combatSelectedIndex: Int = RememberChoiceTracker.resolveInitialSliceIndex(
        rememberChoiceEnabled = bridge.isRememberChoice(),
        rememberedIndex = bridge.getRememberedSliceIndex(conflictedKey, slices.size),
        sliceCount = slices.size
    )
    private var hasScrolledInCombat: Boolean = false
    private var hasMouseMovedSinceOpen: Boolean = false
    private var initialPointerX: Double = Double.NaN
    private var initialPointerY: Double = Double.NaN
    private var combatToggleRect: CombatButtonRect? = null
    private var rememberToggleRect: CombatButtonRect? = null

    private var radialCenterX: Float = 0f
    private var radialCenterY: Float = 0f
    private var innerRadius: Float = 30f
    private var outerRadius: Float = 100f

    override fun isPauseScreen(): Boolean = false

    fun isTriggeredByKey(glfwKey: Int, scanCode: Int): Boolean {
        if (conflictedKey.isUnknown) return false
        return when (conflictedKey.type) {
            KeyInputType.KEYBOARD -> conflictedKey.value == glfwKey
            KeyInputType.SCANCODE -> conflictedKey.value == scanCode
            KeyInputType.MOUSE -> false
        }
    }

    fun isTriggeredByMouseTrigger(button: Int): Boolean {
        if (button < 3 || conflictedKey.isUnknown) return false
        return conflictedKey.type == KeyInputType.MOUSE && conflictedKey.value == button
    }

    fun tryHandleDoubleTapTrigger(): Boolean {
        if (isDefaultLookupMode || isForcedInspectMode || slices.isEmpty()) return false
        val targetIdx = RememberChoiceTracker.resolveDoubleTapSliceIndex(
            rememberChoiceEnabled = bridge.isRememberChoice(),
            rememberedIndex = bridge.getRememberedSliceIndex(conflictedKey, slices.size),
            sliceCount = slices.size,
            openTimestampMs = openTimestampMs,
            nowMs = System.currentTimeMillis()
        ) ?: return false
        confirmSelection(slices[targetIdx])
        return true
    }

    fun isTriggeredByInputKey(inputKey: InputConstants.Key): Boolean {
        if (conflictedKey.isUnknown || inputKey == InputConstants.UNKNOWN) return false
        return when (conflictedKey.type) {
            KeyInputType.KEYBOARD -> inputKey.type == InputConstants.Type.KEYSYM && inputKey.value == conflictedKey.value
            KeyInputType.SCANCODE -> inputKey.type == InputConstants.Type.SCANCODE && inputKey.value == conflictedKey.value
            KeyInputType.MOUSE -> inputKey.type == InputConstants.Type.MOUSE && inputKey.value == conflictedKey.value
        }
    }

    fun isTriggeredByMapping(mapping: KeyMapping): Boolean {
        if (conflictedKey.isUnknown || mapping.isUnbound) return false
        return isTriggeredByInputKey(mapping.key)
    }

    fun isCombatMouseGrabActive(): Boolean {
        return bridge.isCombatScrollMode() &&
            parentScreen == null &&
            contextMenu == null &&
            ignoredTriggersOverlay == null &&
            virtualKeyboard == null
    }

    fun isCombatScrollActive(): Boolean {
        return bridge.isCombatScrollMode() &&
            contextMenu == null &&
            ignoredTriggersOverlay == null &&
            virtualKeyboard == null &&
            slices.isNotEmpty()
    }

    fun handleCombatScroll(yOffset: Double): Boolean {
        if (!isCombatScrollActive()) return false
        if (yOffset == 0.0) return true
        val step = if (yOffset < 0.0) 1 else -1
        combatSelectedIndex = Math.floorMod(combatSelectedIndex + step, slices.size)
        hasScrolledInCombat = true
        return true
    }

    fun onTriggerKeyReleased(glfwKey: Int, scanCode: Int): Boolean {
        if (!isTriggeredByKey(glfwKey, scanCode)) return false
        if (!isCombatMouseGrabActive() || slices.isEmpty()) return false
        val heldMs = System.currentTimeMillis() - openTimestampMs
        if (heldMs >= 220L && hasScrolledInCombat) {
            val targetSlice = slices[combatSelectedIndex.coerceIn(slices.indices)]
            confirmSelection(targetSlice)
            return true
        }
        return false
    }

    override fun init() {
        super.init()
        allBindingsSnapshot = bridge.snapshotAllBindings()
        recomputeLayout()
        syncMouseGrabState()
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
        } else {
            val topReserve = if (height < 310) 62f else 82f
            val availVerticalR = (height - (if (height < 310) 88f else 108f)) * 0.43f
            val availHorizR = width * 0.20f
            val maxRadialRadius = min(104f, min(availVerticalR, availHorizR)).coerceIn(54f, 104f)
            outerRadius = maxRadialRadius
            innerRadius = (outerRadius * 0.34f).coerceIn(20f, 36f)
            val centerY = max(height * 0.56f, topReserve + outerRadius).coerceAtMost(height - outerRadius - 20f)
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

        val combatGrabbed = isCombatMouseGrabActive()
        val blockingOverlayHovered =
            contextMenu?.isMouseOver(mouseX.toDouble(), mouseY.toDouble()) == true ||
                ignoredTriggersOverlay?.isMouseOver(mouseX.toDouble(), mouseY.toDouble()) == true ||
                virtualKeyboard?.isMouseOver(mouseX.toDouble(), mouseY.toDouble()) == true ||
                combatToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true ||
                rememberToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true

        val mouseHoverIndex = when {
            slices.isEmpty() -> -1
            combatGrabbed -> combatSelectedIndex.coerceIn(slices.indices)
            blockingOverlayHovered -> -1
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

        val usePreselectedInNormalMode =
            slices.isNotEmpty() &&
                !combatGrabbed &&
                !blockingOverlayHovered &&
                ((isCombatScrollActive() && hasScrolledInCombat) || !hasMouseMovedSinceOpen)

        val hoveredIndex = when {
            slices.isEmpty() -> -1
            combatGrabbed -> combatSelectedIndex.coerceIn(slices.indices)
            usePreselectedInNormalMode -> combatSelectedIndex.coerceIn(slices.indices)
            else -> mouseHoverIndex
        }

        // 1. Layer 1: Slices (or empty ring when forced open on an unbound key)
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

        // 3. Layer 3: Outer ring & Center Blue Circle overlay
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
            argbColor = 0xF20D2342.toInt()
        )
        RadialRenderUtils.drawSmoothArcRing(
            guiGraphics = guiGraphics,
            centerX = radialCenterX,
            centerY = radialCenterY,
            radius = curInner,
            coreThickness = 1.6f,
            startAngleRad = 0.0,
            endAngleRad = PI * 2.0,
            argbColor = if (combatGrabbed) 0xEEFB923C.toInt() else 0xEE38BDF8.toInt()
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
                    argbColor = if (combatGrabbed) 0xFFFDBA74.toInt() else 0xFF7DD3FC.toInt()
                )
            }
        }

        // 4. Layer 4: Slice icons, labels, [Ignored] tag & Center Hub Key / Vector Mouse Icon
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
            val labelRadius = (curInner + curOuter) * 0.52
            val ignoredTag = Component.translatable("easykeybind.tag.ignored").string
            for (slice in slices) {
                val isHovered = slice.index == hoveredIndex
                val isIgnored = slice.binding.isIgnored
                val (lx, ly) = RadialGeometry.pointOnCircle(
                    radialCenterX.toDouble(),
                    radialCenterY.toDouble(),
                    labelRadius,
                    slice.midAngleRad
                )

                val icon = ModIconCache.getIcon(slice.binding.modId)
                val maxIconSize = ((curOuter - curInner) * 0.42f).toInt().coerceIn(13, 26)
                RadialRenderUtils.drawInscribedModIcon(
                    guiGraphics = guiGraphics,
                    icon = icon,
                    centerX = lx.toInt(),
                    centerY = (ly - if (isIgnored) 8 else 6).toInt(),
                    maxBoxW = maxIconSize,
                    maxBoxH = maxIconSize,
                    alpha = when {
                        isIgnored -> if (isHovered) 0.78f else 0.48f
                        isHovered -> 0.98f
                        else -> 0.80f
                    }
                )

                val maxTextW = if (slices.size <= 3) 72 else if (slices.size <= 6) 58 else 44
                val shortTitle = RadialRenderUtils.ellipsize(
                    font,
                    Component.translatable(slice.binding.id).string,
                    maxTextW
                )
                RadialRenderUtils.drawScaledCenteredText(
                    guiGraphics = guiGraphics,
                    font = font,
                    text = shortTitle,
                    centerX = lx.toFloat(),
                    centerY = (ly + if (isIgnored) 7 else 10).toFloat(),
                    scale = if (isHovered) 0.82f else 0.75f,
                    color = when {
                        isIgnored -> if (isHovered) 0xFFFDE68A.toInt() else 0xFFCBD5E1.toInt()
                        isHovered -> 0xFFFFFFFF.toInt()
                        else -> 0xFFE2E8F0.toInt()
                    },
                    shadow = true
                )

                if (isIgnored) {
                    RadialRenderUtils.drawScaledCenteredText(
                        guiGraphics = guiGraphics,
                        font = font,
                        text = ignoredTag,
                        centerX = lx.toFloat(),
                        centerY = (ly + 16).toFloat(),
                        scale = 0.60f,
                        color = 0xFFFBBF24.toInt(),
                        shadow = true
                    )
                }
            }
        }

        // Center Hub: Stylized vector Mouse Icon when key is a mouse button, else bold key label
        renderCenterHubKey(guiGraphics, curInner)

        // Top-right discrete Free Look & Remember Choice toggle pills
        renderTopRightToggleButtons(guiGraphics, mouseX, mouseY, combatGrabbed)

        // Bottom hint
        val hintKey = when {
            combatGrabbed -> "easykeybind.screen.radial.hint_combat"
            isForcedInspectMode -> "easykeybind.screen.radial.hint_forced"
            else -> "easykeybind.screen.radial.hint"
        }
        val hintText = Component.translatable(hintKey).string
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

        // 6. Top-Center Header Card + Left-Side Description Panel when hovering a slice
        val hoveredSlice = slices.getOrNull(hoveredIndex) ?: contextMenu?.let { menu ->
            slices.firstOrNull { it.binding.id == menu.binding.id }
        }
        if (hoveredSlice != null) {
            val topBounds = renderTopHoverInfoCard(guiGraphics, hoveredSlice.binding)
            if (virtualKeyboard == null) {
                renderLeftDescriptionPanel(guiGraphics, hoveredSlice.binding, curOuter, topBounds)
            }
        }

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

    private fun renderCenterHubKey(guiGraphics: GuiGraphics, curInner: Float) {
        val subtitle = when {
            isDefaultLookupMode -> Component.translatable("easykeybind.radial.default_lookup_subtitle").string
            isForcedInspectMode -> Component.translatable(
                "easykeybind.radial.forced_lookup_subtitle",
                KeyConflictResolver.getModShortcutDisplayLabel()
            ).string
            conflictedCustomModifier != null && !conflictedCustomModifier.isUnknown ->
                "${conflictedCustomModifier.displayLabel} +"
            conflictedModifier != KeyModifierType.NONE -> conflictedModifier.shortLabel
            else -> null
        }

        if (conflictedKey.type == KeyInputType.MOUSE) {
            val iconSize = (curInner * 0.90f).coerceIn(16f, 28f)
            val iconCenterY = radialCenterY - if (subtitle != null) 6.5f else 4.5f
            RadialRenderUtils.drawMouseIcon(
                guiGraphics = guiGraphics,
                centerX = radialCenterX,
                centerY = iconCenterY,
                size = iconSize,
                mouseButton = conflictedKey.value
            )
            val shortMouseLabel = when (conflictedKey.value) {
                0 -> "LMB"
                1 -> "RMB"
                2 -> "MMB"
                else -> "M${conflictedKey.value + 1}"
            }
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
                    color = 0xFF7DD3FC.toInt(),
                    shadow = true
                )
            }
            return
        }

        val keyTitle = conflictedKey.displayLabel.ifBlank { "?" }
        val boldKeyText = RadialRenderUtils.ellipsize(font, keyTitle, (curInner * 1.45f).toInt())
        val boldKeyComp = Component.literal(boldKeyText).withStyle(ChatFormatting.BOLD)
        val rawKeyWidth = font.width(boldKeyComp).coerceAtLeast(1)
        val keyScale = ((curInner * 1.45f) / rawKeyWidth.toFloat()).coerceIn(0.80f, 1.6f)
        val keyCenterY = if (subtitle != null) radialCenterY - 4.0f else radialCenterY

        RadialRenderUtils.drawScaledCenteredComponent(
            guiGraphics = guiGraphics,
            font = font,
            component = boldKeyComp,
            centerX = radialCenterX,
            centerY = keyCenterY,
            scale = keyScale,
            color = 0xFFFFFFFF.toInt(),
            shadow = true
        )

        if (subtitle != null) {
            val clippedSub = RadialRenderUtils.ellipsize(font, subtitle, (curInner * 1.6f).toInt())
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics = guiGraphics,
                font = font,
                text = clippedSub,
                centerX = radialCenterX,
                centerY = radialCenterY + 10.5f,
                scale = 0.64f,
                color = 0xFF7DD3FC.toInt(),
                shadow = true
            )
        }
    }

    private fun renderTopRightToggleButtons(
        guiGraphics: GuiGraphics,
        mouseX: Int,
        mouseY: Int,
        combatGrabbed: Boolean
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

        val topCardMaxW = min(330, (width * 0.66f).toInt().coerceAtLeast(200))
        val topCardRight = (width + topCardMaxW) / 2
        val sideBySideX = freeLookX - 6 - rememberW
        val (rememberX, rememberY) = if (sideBySideX >= topCardRight + 6) {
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

    private fun renderTopHoverInfoCard(guiGraphics: GuiGraphics, binding: KeyBindingSnapshot): CardBounds {
        val compact = height < 310 || width < 520
        val cardMaxWidth = min(330, (width * 0.66f).toInt().coerceAtLeast(200))
        val padX = if (compact) 8 else 10
        val padY = if (compact) 6 else 8
        val iconBoxSize = if (compact) 28 else 34
        val textColXOffset = padX + iconBoxSize + 8
        val textColWidth = cardMaxWidth - textColXOffset - padX
        val infoScale = if (compact) 0.78f else 0.84f
        val scaledMaxWidth = (textColWidth / infoScale).toInt().coerceAtLeast(80)

        val titleComp = Component.translatable(binding.id).withStyle(ChatFormatting.BOLD)
        val modAndCategory = "${binding.modDisplayName}  •  ${Component.translatable(binding.categoryId).string}"
        val statusBadge = if (binding.isDefault) {
            Component.translatable("easykeybind.radial.status.default").string
        } else {
            Component.translatable("easykeybind.radial.status.modified", binding.defaultKey.displayLabel).string
        }
        val techMeta = "${binding.formatCombo()}  •  ${binding.contextLabel}  •  $statusBadge"

        val baseTextHeight = 11 + 10 + 9
        val cardHeight = max(iconBoxSize + padY * 2, padY * 2 + baseTextHeight)
        val cardX = (width - cardMaxWidth) / 2
        val cardY = if (compact) 6 else 10

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0.0f, 0.0f, 200.0f)

        RadialRenderUtils.drawSoftCard(
            guiGraphics = guiGraphics,
            x = cardX,
            y = cardY,
            width = cardMaxWidth,
            height = cardHeight,
            fillColor = 0xE60D1320.toInt(),
            borderColor = 0xCC38BDF8.toInt()
        )

        val iconFrameX = cardX + padX
        val iconFrameY = cardY + (cardHeight - iconBoxSize) / 2
        RadialRenderUtils.drawPanel(
            guiGraphics = guiGraphics,
            x = iconFrameX,
            y = iconFrameY,
            width = iconBoxSize,
            height = iconBoxSize,
            fillColor = 0xAA162033.toInt(),
            borderColor = 0xFF283548.toInt()
        )
        val icon = ModIconCache.getIcon(binding.modId)
        RadialRenderUtils.drawInscribedModIcon(
            guiGraphics = guiGraphics,
            icon = icon,
            centerX = iconFrameX + iconBoxSize / 2,
            centerY = iconFrameY + iconBoxSize / 2,
            maxBoxW = iconBoxSize - 4,
            maxBoxH = iconBoxSize - 4,
            alpha = 1.0f
        )

        val tx = cardX + textColXOffset
        var ty = cardY + padY

        val clippedTitle = RadialRenderUtils.ellipsize(font, titleComp.string, textColWidth)
        guiGraphics.drawString(font, Component.literal(clippedTitle).withStyle(ChatFormatting.BOLD), tx, ty, 0xFFF8FAFC.toInt(), true)
        ty += 11

        val clippedModCat = RadialRenderUtils.ellipsize(font, modAndCategory, scaledMaxWidth)
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(tx.toFloat(), ty.toFloat(), 0f)
        guiGraphics.pose().scale(infoScale, infoScale, 1f)
        guiGraphics.drawString(font, clippedModCat, 0, 0, 0xFF7DD3FC.toInt(), false)
        guiGraphics.pose().popPose()
        ty += 10

        val metaColor = if (binding.isDefault) 0xFF34D399.toInt() else 0xFFFBBF24.toInt()
        val clippedMeta = RadialRenderUtils.ellipsize(font, techMeta, scaledMaxWidth)
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(tx.toFloat(), ty.toFloat(), 0f)
        guiGraphics.pose().scale(infoScale, infoScale, 1f)
        guiGraphics.drawString(font, clippedMeta, 0, 0, metaColor, false)
        guiGraphics.pose().popPose()

        guiGraphics.flush()
        guiGraphics.pose().popPose()
        return CardBounds(cardX, cardY, cardMaxWidth, cardHeight)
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
        topCard: CardBounds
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
        val defLabel = binding.defaultKey.displayLabel.ifBlank { "None" }
        val defLine = "${Component.translatable("easykeybind.radial.detail.default_key").string}: $defLabel"

        val descKey = findDescriptionLangKey(binding.id)
        val descLines = if (descKey != null) {
            font.split(Component.translatable(descKey), scaledMaxW)
        } else {
            emptyList()
        }

        val conflictOthers = activeBindings.filter { it.id != binding.id }.ifEmpty {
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

        RadialRenderUtils.drawSoftCard(
            guiGraphics = guiGraphics,
            x = panelX,
            y = panelY,
            width = panelW,
            height = panelH,
            fillColor = 0xE60D1320.toInt(),
            borderColor = if (binding.isIgnored) 0x99F59E0B.toInt() else 0x9938BDF8.toInt()
        )

        val tx = panelX + pad
        var ty = panelY + pad
        val bottomLimit = panelY + panelH - pad

        val headerTitle = RadialRenderUtils.ellipsize(
            font,
            Component.translatable("easykeybind.radial.details_title").string,
            innerW
        )
        guiGraphics.drawString(font, Component.literal(headerTitle).withStyle(ChatFormatting.BOLD), tx, ty, 0xFF7DD3FC.toInt(), true)
        ty += 11
        guiGraphics.fill(tx, ty, tx + innerW, ty + 1, 0xFF243044.toInt())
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

    private fun onRememberChoiceToggled() {
        val nowEnabled = bridge.toggleRememberChoice()
        if (!hasMouseMovedSinceOpen && !hasScrolledInCombat) {
            combatSelectedIndex = RememberChoiceTracker.resolveInitialSliceIndex(
                rememberChoiceEnabled = nowEnabled,
                rememberedIndex = bridge.getRememberedSliceIndex(conflictedKey, slices.size),
                sliceCount = slices.size
            )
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
        val ignoredPanel = ignoredTriggersOverlay
        if (ignoredPanel != null) {
            if (ignoredPanel.isMouseOver(mouseX, mouseY)) {
                return ignoredPanel.handleClick(mouseX, mouseY, button)
            } else {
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
            }
        }

        val menu = contextMenu
        if (menu != null) {
            if (menu.isMouseOver(mouseX, mouseY)) {
                val action = menu.handleClick(mouseX, mouseY, button)
                if (action != null) {
                    executeContextAction(menu.binding, action, menu.quickPlan)
                }
                return true
            } else {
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
            }
        }

        // Combat Scroll Mode with grabbed mouse: Middle-Click confirms, Right-Click opens options for selected slice
        if (isCombatMouseGrabActive()) {
            if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE && slices.isNotEmpty()) {
                val chosen = slices[combatSelectedIndex.coerceIn(slices.indices)]
                confirmSelection(chosen)
                return true
            }
            if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT && slices.isNotEmpty()) {
                val chosen = slices[combatSelectedIndex.coerceIn(slices.indices)]
                openContextMenuForSlice(chosen, (radialCenterX + 16).toInt(), (radialCenterY - 20).toInt())
                return true
            }
            return true
        }

        // Top-right toggle buttons (Free Look & Remember Choice)
        if (button == 0 && combatToggleRect?.contains(mouseX, mouseY) == true) {
            bridge.toggleCombatScrollMode()
            syncMouseGrabState()
            return true
        }
        if (button == 0 && rememberToggleRect?.contains(mouseX, mouseY) == true) {
            onRememberChoiceToggled()
            syncMouseGrabState()
            return true
        }

        val keyboard = virtualKeyboard
        if (keyboard != null && keyboard.isMouseOver(mouseX, mouseY)) {
            return keyboard.handleClick(mouseX, mouseY, button)
        }

        // Middle-click when Free Look is ON in GUI (ungrabbed) or on pre-selected slice confirms active choice
        if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE && slices.isNotEmpty() &&
            ((isCombatScrollActive() && hasScrolledInCombat) || !hasMouseMovedSinceOpen)
        ) {
            val chosen = slices[combatSelectedIndex.coerceIn(slices.indices)]
            confirmSelection(chosen)
            return true
        }

        val hitIndex = RadialGeometry.hitTestSlice(
            centerX = radialCenterX.toDouble(),
            centerY = radialCenterY.toDouble(),
            innerRadius = innerRadius.toDouble(),
            outerRadius = outerRadius.toDouble(),
            sliceCount = slices.size,
            mouseX = mouseX,
            mouseY = mouseY
        )

        val distFromCenter = hypot(mouseX - radialCenterX, mouseY - radialCenterY)
        if (!hasMouseMovedSinceOpen && slices.isNotEmpty() && distFromCenter <= outerRadius * 1.4) {
            val preselected = slices[combatSelectedIndex.coerceIn(slices.indices)]
            if (button == 0) {
                confirmSelection(preselected)
                return true
            } else if (button == 1) {
                openContextMenuForSlice(preselected, mouseX.toInt(), mouseY.toInt())
                return true
            }
        }

        if (hitIndex in slices.indices) {
            val clickedSlice = slices[hitIndex]
            if (button == 0) {
                confirmSelection(clickedSlice)
                return true
            } else if (button == 1) {
                openContextMenuForSlice(clickedSlice, mouseX.toInt(), mouseY.toInt())
                return true
            }
        } else if (button == 0 && distFromCenter > outerRadius * 1.4) {
            if (virtualKeyboard == null) {
                onClose()
                return true
            }
        }

        return super.mouseClicked(mouseX, mouseY, button)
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

    private fun closeAndRestoreScreen() {
        val mc = Minecraft.getInstance()
        val parent = parentScreen
        if (parent != null) {
            this.removed()
            (mc as MinecraftAccessor).`easykeybind$setScreenField`(parent)
            restoreInitialMousePosition(parent)
        } else {
            KeyConflictResolver.resyncMovementKeys()
            mc.setScreen(null)
            mc.mouseHandler.grabMouse()
            KeyConflictResolver.resyncMovementKeys()
            KeyConflictResolver.schedulePostCloseMovementResync()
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

    private fun confirmSelection(slice: RadialSlice) {
        if (!isDefaultLookupMode && !isForcedInspectMode) {
            bridge.recordRememberedSliceIndex(conflictedKey, slice.index)
        }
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
            bridge.triggerSingleBinding(
                keyId = slice.binding.id,
                conflictingKeyIds = conflictingIds,
                physicalKey = conflictedKey,
                activeModifier = conflictedModifier,
                activeCustomModifier = conflictedCustomModifier,
                scanCode = pressedScanCode,
                modifiers = pressedModifiers,
                recordGrace = !isDefaultLookupMode && !isForcedInspectMode
            )
            KeyConflictResolver.resyncMovementKeys()
        }
    }

    private fun openContextMenuForSlice(slice: RadialSlice, anchorX: Int, anchorY: Int) {
        val latest = bridge.snapshotAllBindings()
        allBindingsSnapshot = latest
        val ignoredCount = getIgnoredBindingsForCurrentKey(latest).size
        contextMenu = ContextMenuOverlay(
            state = ContextMenuState(
                slice = slice,
                anchorX = anchorX,
                anchorY = anchorY
            ),
            allBindings = latest,
            screenWidth = width,
            screenHeight = height,
            ignoredCountForKey = ignoredCount
        )
        syncMouseGrabState()
    }

    private fun getIgnoredBindingsForCurrentKey(source: List<KeyBindingSnapshot>): List<KeyBindingSnapshot> {
        if (conflictedKey.isUnknown) return emptyList()
        return source.filter { b ->
            !b.key.isUnknown &&
                b.key.type == conflictedKey.type &&
                b.key.value == conflictedKey.value &&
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
                val conflictingIds = activeBindings.map { it.id }
                bridge.setExclusive(target.id, conflictingIds)
                contextMenu = null
                closeAndRestoreScreen()
            }
            ContextMenuActionType.QUICK_ASSIGN -> {
                if (quickPlan != null) {
                    val resolvedKey = KeyboardLayout.allKeys.firstOrNull { it.glfwCode == quickPlan.key.value }?.let {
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
                val ignoredList = getIgnoredBindingsForCurrentKey(latest)
                ignoredTriggersOverlay = IgnoredTriggersOverlay(
                    key = conflictedKey,
                    initialIgnoredBindings = ignoredList,
                    screenWidth = width,
                    screenHeight = height,
                    onUnignoreSingle = { item ->
                        bridge.setIgnored(item.id, false)
                        val updatedAll = bridge.snapshotAllBindings()
                        allBindingsSnapshot = updatedAll
                        ignoredTriggersOverlay?.updateBindings(getIgnoredBindingsForCurrentKey(updatedAll))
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

        if (removeIfResolved) {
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
                        updated.key.value == conflictedKey.value
                    ) {
                        activeBindings += updated
                    }
                }
            }
        }

        slices = RadialGeometry.buildSlices(activeBindings)
        if (slices.isNotEmpty()) {
            combatSelectedIndex = combatSelectedIndex.coerceIn(slices.indices)
        } else {
            combatSelectedIndex = 0
        }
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
