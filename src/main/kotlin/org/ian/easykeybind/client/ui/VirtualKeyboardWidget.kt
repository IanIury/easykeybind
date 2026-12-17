package org.ian.easykeybind.client.ui

import net.minecraft.ChatFormatting
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component
import org.ian.easykeybind.core.conflict.QuickBindPlanner
import org.ian.easykeybind.core.keyboard.KeyboardLayout
import org.ian.easykeybind.core.keyboard.VirtualKeyCellState
import org.ian.easykeybind.core.keyboard.VirtualKeyDef
import org.ian.easykeybind.core.keyboard.VirtualKeyStatus
import org.ian.easykeybind.core.keyboard.VirtualKeyboardState
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.core.model.KeyModifierType
import org.ian.easykeybind.core.model.ModifierFilter
import org.ian.easykeybind.platform.KeybindPlatformBridge
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Interactive full-size visual keyboard + Mouse Block widget ("Change Key")
 * rendered alongside the Radial Menu.
 * Supports R-Shift, R-Ctrl, R-Alt, and Custom Key Chords (e.g. I + U).
 */
class VirtualKeyboardWidget(
    targetBinding: KeyBindingSnapshot,
    private val bridge: KeybindPlatformBridge,
    private val onBindingChanged: (updatedTargetId: String) -> Unit,
    private val onCloseRequested: () -> Unit
) {
    private data class KeyRect(
        val keyDef: VirtualKeyDef,
        val keycapLabel: String,
        val displayTitle: String,
        val nameKey: String,
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int
    ) {
        fun contains(mx: Double, my: Double): Boolean =
            mx >= x && mx <= x + width && my >= y && my <= y + height
    }

    private data class FilterButtonRect(
        val modifier: KeyModifierType,
        val isCustomPill: Boolean,
        val label: String,
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int
    ) {
        fun contains(mx: Double, my: Double): Boolean =
            mx >= x && mx <= x + width && my >= y && my <= y + height
    }

    val state = VirtualKeyboardState(
        targetBindingId = targetBinding.id,
        initialModifier = targetBinding.modifier,
        initialCustomModifier = targetBinding.customModifier
    )

    var x: Int = 0
        private set
    var y: Int = 0
        private set
    var width: Int = 460
        private set
    var height: Int = 186
        private set

    private val frameTimer = ModernUiRenderer.FrameTimer()
    private val hoverAnimator = ModernUiRenderer.HoverAnimator()

    private var currentTarget: KeyBindingSnapshot = targetBinding
    private val keyRects = mutableListOf<KeyRect>()
    private val filterRects = mutableListOf<FilterButtonRect>()
    private var closeBtnX = 0
    private var closeBtnY = 0
    private val closeBtnSize = 14

    private var mouseBlockBoxX = 0
    private var mouseBlockBoxY = 0
    private var mouseBlockBoxW = 0
    private var mouseBlockBoxH = 0

    private var lastPanelX = 0
    private var lastPanelY = 0
    private var lastMaxWidth = 460
    private var lastMaxHeight = 280
    private var lastFont: Font? = null

    init {
        refreshFromPlatform()
    }

    fun setTarget(binding: KeyBindingSnapshot) {
        currentTarget = binding
        state.targetBindingId = binding.id
        state.modifierFilter = ModifierFilter(
            standard = if (binding.hasCustomModifier) KeyModifierType.NONE else binding.modifier,
            customKey = binding.customModifier
        )
        refreshFromPlatform()
        lastFont?.let { layout(lastPanelX, lastPanelY, lastMaxWidth, it, lastMaxHeight) }
    }

    fun refreshFromPlatform() {
        val all = bridge.snapshotAllBindings()
        all.firstOrNull { it.id == state.targetBindingId }?.let { currentTarget = it }
        state.refresh(all, bridge.getDiscoveredMouseButtons())
    }

    fun layout(panelX: Int, panelY: Int, maxWidth: Int, font: Font, maxHeight: Int = 280) {
        lastPanelX = panelX
        lastPanelY = panelY
        lastMaxWidth = maxWidth
        lastMaxHeight = maxHeight
        lastFont = font

        width = maxWidth.coerceIn(250, 560)
        val innerPad = if (width < 320) 5 else 8
        val headerH = 20
        val filterH = 15
        val legendH = 13
        val rowGap = if (width < 340) 2 else 3
        val keyGap = if (width < 340) 1 else 2

        val usableKeyW = width - innerPad * 2
        val unitPx = usableKeyW / KeyboardLayout.TOTAL_WIDTH_UNITS

        val overhead = innerPad * 2 + headerH + 3 + filterH + 5 + legendH + 3
        val maxKeyH = ((maxHeight - overhead - (KeyboardLayout.TOTAL_ROWS - 1) * rowGap) / KeyboardLayout.TOTAL_ROWS)
            .coerceAtLeast(12)
        val keyH = (unitPx * 0.94f).roundToInt().coerceIn(12, min(22, maxKeyH))

        val keyAreaTop = panelY + innerPad + headerH + 3 + filterH + 5
        height = (keyAreaTop - panelY) +
            KeyboardLayout.TOTAL_ROWS * keyH +
            (KeyboardLayout.TOTAL_ROWS - 1) * rowGap +
            legendH +
            innerPad
        x = panelX
        y = panelY

        closeBtnX = x + width - innerPad - closeBtnSize
        closeBtnY = y + innerPad + 1

        // Modifier pill bar across top
        filterRects.clear()
        val standardModifiers = listOf(
            KeyModifierType.NONE,
            KeyModifierType.SHIFT,
            KeyModifierType.RIGHT_SHIFT,
            KeyModifierType.CONTROL,
            KeyModifierType.RIGHT_CONTROL,
            KeyModifierType.ALT,
            KeyModifierType.RIGHT_ALT
        )
        val activeCustom = state.customModifierKey
        val pillEntries = buildList {
            for (mod in standardModifiers) {
                val label = Component.translatable(mod.translationKey).string
                add(Triple(mod, false, label))
            }
            if (activeCustom != null && !activeCustom.isUnknown) {
                add(
                    Triple(
                        KeyModifierType.NONE,
                        true,
                        Component.translatable("easykeybind.modifier.custom_pill", activeCustom.displayLabel).string
                    )
                )
            }
        }

        val filterTop = y + innerPad + headerH + 2
        val filterGap = 2
        val usableFilterW = width - innerPad * 2
        val weights = pillEntries.map { (_, _, label) ->
            (font.width(label) * 0.78f + 8).roundToInt().coerceAtLeast(24)
        }
        val totalWeight = weights.sum().toFloat().coerceAtLeast(1f)
        var fx = x + innerPad
        val availForButtons = usableFilterW - filterGap * (pillEntries.size - 1)
        pillEntries.forEachIndexed { idx, (mod, isCustom, label) ->
            val bw = if (idx == pillEntries.lastIndex) {
                (x + width - innerPad) - fx
            } else {
                ((weights[idx] / totalWeight) * availForButtons).roundToInt().coerceAtLeast(18)
            }
            filterRects += FilterButtonRect(mod, isCustom, label, fx, filterTop, bw, filterH)
            fx += bw + filterGap
        }

        // Full-size 3-block keyboard + Mouse Block
        val extraMouseButtons = bridge.getDiscoveredMouseButtons() +
            state.getAllCellStates().keys.filter { it.type == KeyInputType.MOUSE }.map { it.code }
        val mouseDefs = KeyboardLayout.mouseKeys(extraMouseButtons.toSet())
        val allDefs = KeyboardLayout.allKeys + mouseDefs

        keyRects.clear()
        for (keyDef in allDefs) {
            val kx = (x + innerPad + keyDef.xUnits * unitPx).roundToInt()
            val kxEnd = (x + innerPad + (keyDef.xUnits + keyDef.widthUnits) * unitPx).roundToInt()
            val kw = (kxEnd - kx - keyGap).coerceAtLeast(6)
            val rowY = keyAreaTop + keyDef.rowIndex * (keyH + rowGap)
            val kh = keyDef.heightRows * keyH + (keyDef.heightRows - 1) * rowGap

            val info = KeyboardKeyInfoResolver.resolve(keyDef)
            keyRects += KeyRect(
                keyDef = keyDef,
                keycapLabel = info.keycapLabel,
                displayTitle = info.displayTitle,
                nameKey = info.nameKey,
                x = kx,
                y = rowY,
                width = kw,
                height = kh
            )
        }

        val mouseStartX = (x + innerPad + KeyboardLayout.MOUSE_BLOCK_OFFSET_UNITS * unitPx).roundToInt() - 2
        val mouseEndX = (x + innerPad + (KeyboardLayout.MOUSE_BLOCK_OFFSET_UNITS + KeyboardLayout.MOUSE_BLOCK_WIDTH_UNITS) * unitPx).roundToInt() - keyGap + 2
        val mouseMaxRow = mouseDefs.maxOfOrNull { it.rowIndex + it.heightRows } ?: 4
        mouseBlockBoxX = mouseStartX
        mouseBlockBoxY = keyAreaTop - 2
        mouseBlockBoxW = (mouseEndX - mouseStartX).coerceAtLeast(14)
        mouseBlockBoxH = mouseMaxRow * keyH + (mouseMaxRow - 1) * rowGap + 4
    }

    fun isMouseOver(mouseX: Double, mouseY: Double): Boolean =
        mouseX >= x && mouseX <= x + width && mouseY >= y && mouseY <= y + height

    fun handleClick(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (button != 0 && button != 1) return false

        if (button == 0) {
            // Close button
            if (mouseX >= closeBtnX && mouseX <= closeBtnX + closeBtnSize &&
                mouseY >= closeBtnY && mouseY <= closeBtnY + closeBtnSize
            ) {
                onCloseRequested()
                return true
            }

            // Modifier pill tabs
            for (filter in filterRects) {
                if (filter.contains(mouseX, mouseY)) {
                    if (filter.isCustomPill) {
                        state.selectedModifier = KeyModifierType.NONE
                    } else {
                        state.selectedModifier = filter.modifier
                    }
                    refreshFromPlatform()
                    lastFont?.let { layout(lastPanelX, lastPanelY, lastMaxWidth, it, lastMaxHeight) }
                    return true
                }
            }

            // Keyboard or Mouse cell -> rebind immediately & refresh colors live
            for (kr in keyRects) {
                if (kr.contains(mouseX, mouseY)) {
                    val chosenKey = KeyCode(
                        type = kr.keyDef.inputType,
                        value = kr.keyDef.glfwCode,
                        nameKey = kr.nameKey,
                        displayLabel = kr.displayTitle
                    )
                    if (QuickBindPlanner.isSystemSuperOrPrintScreenKey(chosenKey)) {
                        return true
                    }
                    if (!VirtualKeyboardState.isKeyCompatibleWithModifier(chosenKey, state.modifierFilter)) {
                        return true
                    }
                    bridge.rebind(
                        keyId = currentTarget.id,
                        key = chosenKey,
                        modifier = state.selectedModifier,
                        customModifier = state.customModifierKey
                    )
                    refreshFromPlatform()
                    onBindingChanged(currentTarget.id)
                    return true
                }
            }
        } else {
            // Right-click on any key/mouse cell toggles it as Modifier (native tab or Custom Chord)
            for (kr in keyRects) {
                if (kr.contains(mouseX, mouseY)) {
                    val chosenMod = KeyCode(
                        type = kr.keyDef.inputType,
                        value = kr.keyDef.glfwCode,
                        nameKey = kr.nameKey,
                        displayLabel = kr.keycapLabel
                    )
                    if (QuickBindPlanner.isSystemSuperOrPrintScreenKey(chosenMod)) {
                        return true
                    }
                    state.toggleModifierForKey(chosenMod)
                    refreshFromPlatform()
                    lastFont?.let { layout(lastPanelX, lastPanelY, lastMaxWidth, it, lastMaxHeight) }
                    return true
                }
            }
        }

        return isMouseOver(mouseX, mouseY)
    }

    fun render(guiGraphics: GuiGraphics, font: Font, mouseX: Int, mouseY: Int) {
        val dt = frameTimer.nextDeltaSeconds()

        // Floating dark-glass panel backdrop
        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = x,
            y = y,
            w = width,
            h = height,
            radius = UiTheme.RADIUS_PANEL,
            fillColor = UiTheme.PANEL_BG_POPUP,
            borderColor = UiTheme.PANEL_BORDER,
            shadowSpread = 10f,
            shadowAlpha = 0.45f,
            topHighlight = true
        )

        val innerPad = if (width < 320) 5 else 8
        // Header: target action name + current combo
        val actionTitle = Component.translatable(currentTarget.id).string
        val currentCombo = currentTarget.formatCombo()
        val headerTitle = RadialRenderUtils.ellipsize(
            font,
            "${Component.translatable("easykeybind.keyboard.title").string}: $actionTitle [$currentCombo]",
            width - innerPad * 2 - closeBtnSize - 6
        )
        guiGraphics.drawString(font, headerTitle, x + innerPad, y + innerPad + 2, UiTheme.TEXT_PRIMARY, false)

        // Close button
        val closeHover = mouseX >= closeBtnX && mouseX <= closeBtnX + closeBtnSize &&
            mouseY >= closeBtnY && mouseY <= closeBtnY + closeBtnSize
        val closeT = hoverAnimator.step("close", closeHover, dt)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = closeBtnX,
            y = closeBtnY,
            w = closeBtnSize,
            h = closeBtnSize,
            radius = UiTheme.RADIUS_BUTTON,
            label = "",
            hoverT = closeT,
            fillNormal = UiTheme.CARD_BG_SOFT,
            fillHover = UiTheme.RED_FILL_HOVER,
            borderNormal = UiTheme.PANEL_BORDER,
            borderHover = UiTheme.RED_BORDER,
            textNormal = UiTheme.TEXT_SECONDARY,
            textHover = UiTheme.TEXT_PRIMARY,
            scale = 0.82f
        )
        ModernUiRenderer.drawVectorCross(
            guiGraphics = guiGraphics,
            cx = closeBtnX + closeBtnSize * 0.5f,
            cy = closeBtnY + closeBtnSize * 0.5f,
            size = 5.2f,
            thickness = 1.4f,
            color = ModernUiRenderer.lerpColor(closeT, UiTheme.TEXT_SECONDARY, UiTheme.TEXT_PRIMARY)
        )

        // Modifier pill bar with smooth Mth.lerp hover transitions
        for (filter in filterRects) {
            val selected = if (filter.isCustomPill) {
                state.modifierFilter.isCustom
            } else {
                !state.modifierFilter.isCustom && filter.modifier == state.selectedModifier
            }
            val hovered = filter.contains(mouseX.toDouble(), mouseY.toDouble())
            val hoverT = hoverAnimator.step("filter_${filter.modifier}_${filter.isCustomPill}", hovered, dt)

            val (fill, border, textColor) = when {
                filter.isCustomPill -> Triple(
                    ModernUiRenderer.lerpColor(hoverT, UiTheme.PURPLE_FILL_SOFT, UiTheme.PURPLE_FILL_HOVER),
                    ModernUiRenderer.lerpColor(hoverT, UiTheme.PURPLE_BORDER, UiTheme.PURPLE_BRIGHT),
                    ModernUiRenderer.lerpColor(hoverT, UiTheme.PURPLE_TEXT, UiTheme.TEXT_PRIMARY)
                )
                selected -> Triple(
                    ModernUiRenderer.lerpColor(hoverT, UiTheme.CYAN_FILL_SOFT, UiTheme.CYAN_FILL_HOVER),
                    ModernUiRenderer.lerpColor(hoverT, UiTheme.CYAN_BORDER, UiTheme.CYAN_ACCENT),
                    ModernUiRenderer.lerpColor(hoverT, UiTheme.CYAN_TEXT, UiTheme.TEXT_PRIMARY)
                )
                else -> Triple(
                    ModernUiRenderer.lerpColor(hoverT, UiTheme.CARD_BG_SOFT, UiTheme.CARD_BG_HOVER),
                    ModernUiRenderer.lerpColor(hoverT, UiTheme.PANEL_BORDER, UiTheme.CARD_BORDER_HOVER),
                    ModernUiRenderer.lerpColor(hoverT, UiTheme.TEXT_SECONDARY, UiTheme.TEXT_PRIMARY)
                )
            }

            ModernUiRenderer.drawRoundedRect(guiGraphics, filter.x, filter.y, filter.width, filter.height, UiTheme.RADIUS_BUTTON, fill)
            ModernUiRenderer.drawRoundedOutline(guiGraphics, filter.x, filter.y, filter.width, filter.height, UiTheme.RADIUS_BUTTON, 1.0f, border)

            val rawW = font.width(filter.label).coerceAtLeast(1)
            val fitScale = ((filter.width - 4).toFloat() / rawW.toFloat()).coerceIn(0.45f, 0.78f)
            val clipped = RadialRenderUtils.ellipsize(
                font,
                filter.label,
                ((filter.width - 4) / fitScale).toInt().coerceAtLeast(4)
            )
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics = guiGraphics,
                font = font,
                text = clipped,
                centerX = filter.x + filter.width * 0.5f,
                centerY = filter.y + filter.height * 0.5f + 0.4f,
                scale = fitScale,
                color = textColor,
                shadow = false
            )
        }

        // Subtle Mouse Block frame
        if (mouseBlockBoxW > 0 && mouseBlockBoxH > 0) {
            ModernUiRenderer.drawRoundedRect(
                guiGraphics,
                mouseBlockBoxX,
                mouseBlockBoxY,
                mouseBlockBoxW,
                mouseBlockBoxH,
                UiTheme.RADIUS_CARD,
                0x36080C14
            )
            ModernUiRenderer.drawRoundedOutline(
                guiGraphics,
                mouseBlockBoxX,
                mouseBlockBoxY,
                mouseBlockBoxW,
                mouseBlockBoxH,
                UiTheme.RADIUS_CARD,
                1.0f,
                UiTheme.PANEL_BORDER_SUBTLE
            )
        }

        // Virtual keyboard + Mouse keys
        var hoveredCell: Pair<KeyRect, VirtualKeyCellState>? = null
        for (kr in keyRects) {
            val cell = state.getCellState(kr.keyDef.inputId) ?: continue
            val hovered = kr.contains(mouseX.toDouble(), mouseY.toDouble())
            if (hovered) {
                hoveredCell = kr to cell
            }
            val hoverT = hoverAnimator.step("key_${kr.keyDef.inputId}", hovered, dt)

            val isCustomModSource = state.modifierFilter.matchesCustomKey(
                KeyCode(kr.keyDef.inputType, kr.keyDef.glfwCode, kr.nameKey, kr.displayTitle)
            )
            val hasModifierHighlight = cell.isModifierInUse || cell.isActiveModifierFilter || isCustomModSource
            val (primaryFill, primaryBorder, primarySkirt, primaryText) = resolveModernKeyColors(cell, hoverT)
            val modFill = ModernUiRenderer.lerpColor(hoverT, UiTheme.KEYCAP_MOD_TOP, UiTheme.KEYCAP_MOD_HOVER)
            val modBorder = ModernUiRenderer.lerpColor(hoverT, UiTheme.KEYCAP_MOD_BORDER, UiTheme.KEYCAP_MOD_BORDER_HOVER)

            val badgeDotColor = when {
                cell.status == VirtualKeyStatus.CONFLICT -> UiTheme.RED_BRIGHT
                cell.allBindingsForKeyAndModifier.size >= 2 -> UiTheme.TEAL_ACCENT
                else -> null
            }
            val selectedRingColor = when {
                isCustomModSource || cell.isActiveModifierFilter -> UiTheme.PURPLE_BRIGHT
                cell.isAssignedToTarget -> UiTheme.KEYCAP_SELECTED_RING
                else -> 0
            }

            val textColor = if (hasModifierHighlight && cell.status != VirtualKeyStatus.FREE) {
                ModernUiRenderer.drawModernKeycap(
                    guiGraphics = guiGraphics,
                    x = kr.x,
                    y = kr.y,
                    w = kr.width,
                    h = kr.height,
                    radius = UiTheme.RADIUS_KEYCAP,
                    topFill = primaryFill,
                    skirtFill = primarySkirt,
                    borderColor = primaryBorder,
                    isDualSplit = true,
                    modTopFill = modFill,
                    modBorderColor = modBorder,
                    selectedRingColor = selectedRingColor,
                    badgeDotColor = badgeDotColor
                )
                UiTheme.TEXT_PRIMARY
            } else if (hasModifierHighlight) {
                ModernUiRenderer.drawModernKeycap(
                    guiGraphics = guiGraphics,
                    x = kr.x,
                    y = kr.y,
                    w = kr.width,
                    h = kr.height,
                    radius = UiTheme.RADIUS_KEYCAP,
                    topFill = modFill,
                    skirtFill = UiTheme.KEYCAP_MOD_SKIRT,
                    borderColor = modBorder,
                    selectedRingColor = selectedRingColor,
                    badgeDotColor = badgeDotColor
                )
                ModernUiRenderer.lerpColor(hoverT, UiTheme.PURPLE_TEXT, UiTheme.TEXT_PRIMARY)
            } else {
                ModernUiRenderer.drawModernKeycap(
                    guiGraphics = guiGraphics,
                    x = kr.x,
                    y = kr.y,
                    w = kr.width,
                    h = kr.height,
                    radius = UiTheme.RADIUS_KEYCAP,
                    topFill = primaryFill,
                    skirtFill = primarySkirt,
                    borderColor = primaryBorder,
                    selectedRingColor = selectedRingColor,
                    badgeDotColor = badgeDotColor
                )
                primaryText
            }

            val baseScale = when {
                kr.keycapLabel.length >= 4 -> 0.56f
                kr.keycapLabel.length == 3 -> 0.64f
                else -> 0.78f
            }
            val rawTextW = font.width(kr.keycapLabel).coerceAtLeast(1)
            val fitScale = ((kr.width - 2).toFloat() / rawTextW.toFloat()).coerceIn(0.42f, baseScale)
            val clipped = RadialRenderUtils.ellipsize(font, kr.keycapLabel, ((kr.width - 2) / fitScale).toInt().coerceAtLeast(4))
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics = guiGraphics,
                font = font,
                text = clipped,
                centerX = kr.x + kr.width * 0.5f,
                centerY = kr.y + (kr.height - 2) * 0.5f + 0.5f,
                scale = fitScale,
                color = textColor,
                shadow = false
            )
        }

        // Legend at bottom (Free, In Use, Conflict, Modifier)
        val legendY = y + height - innerPad - 8
        drawLegendRow(guiGraphics, font, x + innerPad, legendY, width - innerPad * 2)

        // Tooltip on hover (drawn last in render pass)
        hoveredCell?.let { (kr, cell) ->
            renderKeyTooltip(guiGraphics, font, kr, cell, mouseX, mouseY)
        }
    }

    private data class KeyVisualColors(
        val topFill: Int,
        val borderColor: Int,
        val skirtFill: Int,
        val textColor: Int
    )

    private fun resolveModernKeyColors(
        cell: VirtualKeyCellState,
        hoverT: Float
    ): KeyVisualColors {
        return when (cell.status) {
            VirtualKeyStatus.FREE -> KeyVisualColors(
                topFill = ModernUiRenderer.lerpColor(hoverT, UiTheme.KEYCAP_FREE_TOP, UiTheme.KEYCAP_FREE_HOVER),
                borderColor = ModernUiRenderer.lerpColor(hoverT, UiTheme.KEYCAP_FREE_BORDER, UiTheme.KEYCAP_FREE_BORDER_HOVER),
                skirtFill = UiTheme.KEYCAP_FREE_SKIRT,
                textColor = ModernUiRenderer.lerpColor(hoverT, UiTheme.TEXT_SECONDARY, UiTheme.TEXT_PRIMARY)
            )
            VirtualKeyStatus.IN_USE -> KeyVisualColors(
                topFill = ModernUiRenderer.lerpColor(hoverT, UiTheme.KEYCAP_IN_USE_TOP, UiTheme.KEYCAP_IN_USE_HOVER),
                borderColor = ModernUiRenderer.lerpColor(hoverT, UiTheme.KEYCAP_IN_USE_BORDER, UiTheme.KEYCAP_IN_USE_BORDER_HOVER),
                skirtFill = UiTheme.KEYCAP_IN_USE_SKIRT,
                textColor = ModernUiRenderer.lerpColor(hoverT, UiTheme.TEAL_TEXT, UiTheme.TEXT_PRIMARY)
            )
            VirtualKeyStatus.CONFLICT -> KeyVisualColors(
                topFill = ModernUiRenderer.lerpColor(hoverT, UiTheme.KEYCAP_CONFLICT_TOP, UiTheme.KEYCAP_CONFLICT_HOVER),
                borderColor = ModernUiRenderer.lerpColor(hoverT, UiTheme.KEYCAP_CONFLICT_BORDER, UiTheme.KEYCAP_CONFLICT_BORDER_HOVER),
                skirtFill = UiTheme.KEYCAP_CONFLICT_SKIRT,
                textColor = ModernUiRenderer.lerpColor(hoverT, UiTheme.RED_TEXT, UiTheme.TEXT_PRIMARY)
            )
        }
    }

    private fun drawLegendRow(
        guiGraphics: GuiGraphics,
        font: Font,
        startX: Int,
        ly: Int,
        availWidth: Int
    ) {
        val entries = listOf(
            Triple(UiTheme.KEYCAP_FREE_TOP, UiTheme.KEYCAP_FREE_BORDER, Component.translatable("easykeybind.manager.legend.free").string),
            Triple(UiTheme.KEYCAP_IN_USE_TOP, UiTheme.KEYCAP_IN_USE_BORDER, Component.translatable("easykeybind.manager.legend.in_use").string),
            Triple(UiTheme.KEYCAP_CONFLICT_TOP, UiTheme.KEYCAP_CONFLICT_BORDER, Component.translatable("easykeybind.manager.legend.conflict").string),
            Triple(UiTheme.KEYCAP_MOD_TOP, UiTheme.KEYCAP_MOD_BORDER, Component.translatable("easykeybind.manager.legend.modifier").string)
        )
        val baseScale = 0.78f
        val gap = 8
        val totalRawW = entries.sumOf { 11 + (font.width(it.third) * baseScale).roundToInt() } + gap * (entries.size - 1)
        val scale = if (totalRawW > availWidth && availWidth > 60) {
            (baseScale * (availWidth.toFloat() / totalRawW.toFloat())).coerceAtLeast(0.55f)
        } else {
            baseScale
        }
        val itemGap = if (totalRawW > availWidth) 4 else gap
        var lx = startX
        for ((fill, border, label) in entries) {
            drawLegendSwatch(guiGraphics, font, lx, ly, fill, border, label, scale)
            lx += 11 + (font.width(label) * scale).roundToInt() + itemGap
        }
    }

    private fun drawLegendSwatch(
        guiGraphics: GuiGraphics,
        font: Font,
        lx: Int,
        ly: Int,
        fill: Int,
        border: Int,
        label: String,
        scale: Float = 0.78f
    ) {
        ModernUiRenderer.drawModernKeycap(
            guiGraphics = guiGraphics,
            x = lx,
            y = ly + 1,
            w = 8,
            h = 8,
            radius = 2.0f,
            topFill = fill,
            skirtFill = UiTheme.KEYCAP_FREE_SKIRT,
            borderColor = border
        )
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate((lx + 11).toFloat(), (ly + 1).toFloat(), 0f)
        guiGraphics.pose().scale(scale, scale, 1f)
        guiGraphics.drawString(font, label, 0, 0, UiTheme.TEXT_MUTED, false)
        guiGraphics.pose().popPose()
    }

    private fun renderKeyTooltip(
        guiGraphics: GuiGraphics,
        font: Font,
        kr: KeyRect,
        cell: VirtualKeyCellState,
        mouseX: Int,
        mouseY: Int
    ) {
        val lines = mutableListOf<Component>()
        val hoveredCode = KeyCode(kr.keyDef.inputType, kr.keyDef.glfwCode, kr.nameKey, kr.displayTitle)
        val isCustomModSource = state.modifierFilter.matchesCustomKey(hoveredCode)
        val isBindCompatible = VirtualKeyboardState.isKeyCompatibleWithModifier(hoveredCode, state.modifierFilter)
        val comboTitle = if (isCustomModSource) {
            kr.displayTitle
        } else {
            state.modifierFilter.formatWithKey(kr.displayTitle)
        }
        lines += Component.literal(comboTitle).withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD)

        val statusLine = when (cell.status) {
            VirtualKeyStatus.FREE -> Component.translatable("easykeybind.keyboard.status.free")
                .withStyle(ChatFormatting.GRAY)
            VirtualKeyStatus.IN_USE -> Component.translatable("easykeybind.keyboard.status.in_use")
                .withStyle(ChatFormatting.AQUA)
            VirtualKeyStatus.CONFLICT -> Component.translatable(
                "easykeybind.keyboard.status.conflict",
                cell.sameContextBindings.size.coerceAtLeast(cell.allBindingsForKeyAndModifier.size)
            ).withStyle(ChatFormatting.RED)
        }
        lines += statusLine

        if (cell.allBindingsForKeyAndModifier.isNotEmpty()) {
            lines += Component.empty()
            val sameIds = cell.sameContextBindings.mapTo(HashSet()) { it.id }
            for (b in cell.allBindingsForKeyAndModifier) {
                val actionText = Component.translatable(b.id).string
                val contextHint = if (b.id in sameIds) "" else " [${Component.translatable("easykeybind.keyboard.other_context").string}]"
                val color = if (b.id == currentTarget.id) {
                    ChatFormatting.GOLD
                } else if (b.id in sameIds && cell.status == VirtualKeyStatus.CONFLICT) {
                    ChatFormatting.LIGHT_PURPLE
                } else {
                    ChatFormatting.GREEN
                }
                lines += Component.literal("• $actionText ").withStyle(color)
                    .append(Component.literal("(${b.modDisplayName})$contextHint").withStyle(ChatFormatting.DARK_GRAY))
            }
        }

        if (cell.modifierUsedInBindings.isNotEmpty()) {
            lines += Component.empty()
            lines += Component.translatable("easykeybind.keyboard.used_as_modifier_in")
                .withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD)
            val maxEntries = 10
            val modBindings = cell.modifierUsedInBindings.sortedBy { Component.translatable(it.id).string.lowercase() }
            for (b in modBindings.take(maxEntries)) {
                val combo = b.formatCombo()
                val actionName = Component.translatable(b.id).string
                lines += Component.literal("• $combo ").withStyle(ChatFormatting.LIGHT_PURPLE)
                    .append(Component.literal("($actionName)").withStyle(ChatFormatting.GRAY))
            }
            if (modBindings.size > maxEntries) {
                lines += Component.literal("• +${modBindings.size - maxEntries}...").withStyle(ChatFormatting.DARK_GRAY)
            }
        }

        lines += Component.empty()
        if (isBindCompatible) {
            lines += Component.translatable("easykeybind.keyboard.click_to_bind")
                .withStyle(ChatFormatting.YELLOW, ChatFormatting.ITALIC)
        }
        lines += Component.translatable("easykeybind.keyboard.right_click_mod", kr.keycapLabel)
            .withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.ITALIC)

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0.0f, 0.0f, 400.0f)
        guiGraphics.renderComponentTooltip(font, lines, mouseX, mouseY)
        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }
}
