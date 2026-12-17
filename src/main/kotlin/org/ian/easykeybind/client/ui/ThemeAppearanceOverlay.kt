package org.ian.easykeybind.client.ui

import net.minecraft.ChatFormatting
import net.minecraft.Util
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component
import org.ian.easykeybind.core.theme.BuiltInThemes
import org.ian.easykeybind.core.theme.ThemeBorderStyle
import org.ian.easykeybind.core.theme.ThemeColorUtils
import org.ian.easykeybind.core.theme.ThemeParticleDensity
import org.ian.easykeybind.core.theme.UiThemeProfile
import org.ian.easykeybind.platform.KeybindPlatformBridge
import org.lwjgl.glfw.GLFW
import java.io.File
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Compact, high-contrast "Appearance & Themes" modal shared by VisualKeybindManagerScreen
 * and RadialKeybindScreen. Includes a Live Mini Radial Preview, Border Style & Particle Density
 * controls, Reset to Default, and O(1) instant updates with zero disk I/O per frame.
 */
class ThemeAppearanceOverlay(
    private val bridge: KeybindPlatformBridge,
    private var screenWidth: Int,
    private var screenHeight: Int,
    private val onThemeChanged: () -> Unit = {},
    private val onClose: () -> Unit
) {
    private enum class ActiveTextField {
        NONE,
        ACCENT_HEX,
        BG_HEX,
        SAVE_NAME
    }

    private data class ClickRegion(
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
        val onClick: () -> Unit
    ) {
        fun contains(mx: Double, my: Double): Boolean =
            mx >= x && mx <= x + w && my >= y && my <= y + h
    }

    private val frameTimer = ModernUiRenderer.FrameTimer()
    private val hoverAnimator = ModernUiRenderer.HoverAnimator(speed = 20f)
    private val switchAnimator = ModernUiRenderer.SwitchAnimator(speed = 18f)
    private val themeListScroll = ModernUiRenderer.SmoothScrollState(speed = 22f)
    private val previewParticles = ThemeParticleSystem()

    private var themes: List<UiThemeProfile> = bridge.getAvailableThemes()
    private val assetBadgeByThemeId = HashMap<String, Boolean>()

    private var activeField: ActiveTextField = ActiveTextField.NONE
    private var allTextSelected: Boolean = false
    private var accentHexInput: String = ""
    private var bgHexInput: String = ""
    private var saveNameInput: String = ""
    private var accentHexError: Boolean = false
    private var bgHexError: Boolean = false

    private var statusMessage: String? = null
    private var statusColor: Int = UiTheme.EMERALD_BRIGHT
    private var statusUntilMs: Long = 0L

    private var modalX = 0
    private var modalY = 0
    private var modalW = 544
    private var modalH = 324

    private var listX = 0
    private var listY = 0
    private var listW = 136
    private var listH = 240

    private var centerX = 0
    private var centerY = 0
    private var centerW = 228
    private var centerH = 240

    private var previewX = 0
    private var previewY = 0
    private var previewW = 144
    private var previewH = 240

    private var sliderX = 0
    private var sliderY = 0
    private var sliderW = 180
    private var sliderH = 12
    private var draggingOpacity = false

    private val clickRegions = mutableListOf<ClickRegion>()

    init {
        refreshThemeCatalog(syncInputs = true)
        recomputeLayout()
    }

    fun updateScreenSize(width: Int, height: Int) {
        screenWidth = width
        screenHeight = height
        recomputeLayout()
    }

    fun hasTextFieldFocused(): Boolean = activeField != ActiveTextField.NONE

    fun isMouseOver(mouseX: Double, mouseY: Double): Boolean =
        mouseX >= modalX && mouseX <= modalX + modalW &&
            mouseY >= modalY && mouseY <= modalY + modalH

    private fun refreshThemeCatalog(syncInputs: Boolean) {
        themes = bridge.getAvailableThemes()
        assetBadgeByThemeId.clear()
        for (t in themes) {
            assetBadgeByThemeId[t.id] = bridge.hasCustomThemeAssets(t.id)
        }
        if (syncInputs) {
            syncTextFieldsFromResolved()
        }
    }

    private fun syncTextFieldsFromResolved() {
        val resolved = bridge.getResolvedActiveTheme().profile
        accentHexInput = ThemeColorUtils.formatHexRgb(resolved.accentColor)
        bgHexInput = ThemeColorUtils.formatHexRgb(resolved.panelBgColor)
        accentHexError = false
        bgHexError = false
    }

    private fun setStatus(msg: String, color: Int = UiTheme.EMERALD_BRIGHT) {
        statusMessage = msg
        statusColor = color
        statusUntilMs = System.currentTimeMillis() + 3600L
    }

    private fun recomputeLayout() {
        modalW = min(548, (screenWidth - 16).coerceAtLeast(320))
        modalH = min(326, (screenHeight - 16).coerceAtLeast(248))
        modalX = (screenWidth - modalW) / 2
        modalY = (screenHeight - modalH) / 2

        val bodyTop = modalY + 32
        val footerH = 18
        val bodyBottom = modalY + modalH - footerH - 5
        val bodyH = (bodyBottom - bodyTop).coerceAtLeast(184)

        val innerSpan = modalW - 20
        val colGap = 6
        val availColsW = innerSpan - colGap * 2
        listW = (availColsW * 0.265f).roundToInt().coerceIn(106, 146)
        previewW = (availColsW * 0.275f).roundToInt().coerceIn(104, 152)
        centerW = (availColsW - listW - previewW).coerceAtLeast(156)

        listX = modalX + 10
        listY = bodyTop
        listH = bodyH

        centerX = listX + listW + colGap
        centerY = bodyTop
        centerH = bodyH

        previewX = centerX + centerW + colGap
        previewY = bodyTop
        previewH = bodyH

        val rowH = 30
        val rowGap = 4
        val totalListH = if (themes.isEmpty()) 24 else themes.size * (rowH + rowGap) - rowGap
        themeListScroll.setMaxScroll((totalListH - (listH - 8)).coerceAtLeast(0))
    }

    fun render(guiGraphics: GuiGraphics, font: Font, mouseX: Int, mouseY: Int) {
        if (draggingOpacity && !isLeftMouseButtonPhysicallyDown()) {
            draggingOpacity = false
        }
        val dt = frameTimer.nextDeltaSeconds()
        val scrollOffset = themeListScroll.update(dt)
        clickRegions.clear()

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 420f)

        guiGraphics.fill(0, 0, screenWidth, screenHeight, UiTheme.MODAL_SCRIM)

        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = modalX,
            y = modalY,
            w = modalW,
            h = modalH,
            radius = UiTheme.RADIUS_PANEL,
            fillColor = UiTheme.PANEL_BG_POPUP,
            borderColor = UiTheme.CYAN_BORDER,
            shadowSpread = 14f,
            shadowAlpha = 0.52f,
            topHighlight = true
        )

        renderHeader(guiGraphics, font, mouseX, mouseY, dt)
        renderThemeList(guiGraphics, font, mouseX, mouseY, dt, scrollOffset)
        renderCustomizationPanel(guiGraphics, font, mouseX, mouseY, dt)
        renderLivePreviewPanel(guiGraphics, font, mouseX, mouseY, dt)
        renderFooter(guiGraphics, font)

        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun renderHeader(
        guiGraphics: GuiGraphics,
        font: Font,
        mouseX: Int,
        mouseY: Int,
        dt: Float
    ) {
        val closeSize = 15
        val closeX = modalX + modalW - closeSize - 8
        val closeY = modalY + 8
        val closeHover = mouseX in closeX..(closeX + closeSize) && mouseY in closeY..(closeY + closeSize)
        val closeHoverT = hoverAnimator.step("theme_close", closeHover, dt)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = closeX,
            y = closeY,
            w = closeSize,
            h = closeSize,
            radius = UiTheme.RADIUS_BUTTON,
            label = "",
            hoverT = closeHoverT,
            fillNormal = UiTheme.CARD_BG_SOFT,
            fillHover = UiTheme.RED_FILL_HOVER,
            borderNormal = UiTheme.PANEL_BORDER,
            borderHover = UiTheme.RED_BORDER,
            textNormal = UiTheme.TEXT_SECONDARY,
            textHover = UiTheme.TEXT_PRIMARY,
            scale = 0.85f
        )
        ModernUiRenderer.drawVectorCross(
            guiGraphics = guiGraphics,
            cx = closeX + closeSize * 0.5f,
            cy = closeY + closeSize * 0.5f,
            size = 5.5f,
            thickness = 1.4f,
            color = ModernUiRenderer.lerpColor(closeHoverT, UiTheme.TEXT_SECONDARY, UiTheme.TEXT_PRIMARY)
        )
        clickRegions += ClickRegion(closeX, closeY, closeSize, closeSize) {
            closeOverlay()
        }

        val reloadLabel = Component.translatable("easykeybind.themes.reload").string
        val reloadW = max(52, (font.width(reloadLabel) * 0.72f).roundToInt() + 14)
        val reloadX = closeX - reloadW - 5
        val reloadY = modalY + 8
        val reloadHover = mouseX in reloadX..(reloadX + reloadW) && mouseY in reloadY..(reloadY + 15)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = reloadX,
            y = reloadY,
            w = reloadW,
            h = 15,
            radius = UiTheme.RADIUS_BUTTON,
            label = reloadLabel,
            hoverT = hoverAnimator.step("theme_reload", reloadHover, dt),
            fillNormal = UiTheme.CYAN_FILL_SOFT,
            fillHover = UiTheme.CYAN_FILL_HOVER,
            borderNormal = UiTheme.CYAN_BORDER,
            borderHover = UiTheme.CYAN_ACCENT,
            textNormal = UiTheme.CYAN_TEXT,
            textHover = UiTheme.TEXT_PRIMARY,
            scale = 0.70f
        )
        clickRegions += ClickRegion(reloadX, reloadY, reloadW, 15) {
            blurActiveField(commit = true)
            bridge.reloadThemes()
            refreshThemeCatalog(syncInputs = true)
            recomputeLayout()
            previewParticles.reset()
            onThemeChanged()
            setStatus(Component.translatable("easykeybind.themes.status.reloaded", themes.size).string)
        }

        val folderLabel = Component.translatable("easykeybind.themes.open_folder").string
        val folderW = max(68, (font.width(folderLabel) * 0.72f).roundToInt() + 14)
        val folderX = reloadX - folderW - 5
        val folderY = modalY + 8
        val folderHover = mouseX in folderX..(folderX + folderW) && mouseY in folderY..(folderY + 15)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = folderX,
            y = folderY,
            w = folderW,
            h = 15,
            radius = UiTheme.RADIUS_BUTTON,
            label = folderLabel,
            hoverT = hoverAnimator.step("theme_folder", folderHover, dt),
            fillNormal = UiTheme.CARD_BG_SOFT,
            fillHover = UiTheme.CARD_BG_HOVER,
            borderNormal = UiTheme.PANEL_BORDER,
            borderHover = UiTheme.CARD_BORDER_HOVER,
            textNormal = UiTheme.TEXT_SECONDARY,
            textHover = UiTheme.TEXT_PRIMARY,
            scale = 0.70f
        )
        clickRegions += ClickRegion(folderX, folderY, folderW, 15) {
            runCatching {
                val dir = File(bridge.getThemesDirectoryPath())
                if (!dir.exists()) dir.mkdirs()
                Util.getPlatform().openFile(dir)
            }
        }

        val maxTitleW = (folderX - (modalX + 26)).coerceAtLeast(60)
        ModernUiIcons.drawTintedIcon(
            guiGraphics = guiGraphics,
            texture = ModernUiIcons.PALETTE,
            centerX = (modalX + 15.5f),
            centerY = (modalY + 15.0f),
            size = 11f,
            tintArgb = UiTheme.CYAN_ACCENT
        )
        val titleStr = RadialRenderUtils.ellipsize(
            font,
            Component.translatable("easykeybind.themes.title").string,
            maxTitleW
        )
        guiGraphics.drawString(
            font,
            Component.literal(titleStr).withStyle(ChatFormatting.BOLD),
            modalX + 25,
            modalY + 11,
            UiTheme.TEXT_PRIMARY,
            false
        )

        ModernUiRenderer.drawDivider(guiGraphics, modalX + 10, modalY + 27, modalW - 20)
    }

    private fun renderThemeList(
        guiGraphics: GuiGraphics,
        font: Font,
        mouseX: Int,
        mouseY: Int,
        dt: Float,
        scrollOffset: Int
    ) {
        ModernUiRenderer.drawSubPanel(
            guiGraphics = guiGraphics,
            x = listX,
            y = listY,
            w = listW,
            h = listH
        )

        val resolved = bridge.getResolvedActiveTheme()
        val activeId = resolved.baseThemeId
        val innerX = listX + 4
        val innerY = listY + 4
        val innerH = (listH - 8).coerceAtLeast(10)
        val hasScroll = themeListScroll.maxScroll > 0
        val cardW = listW - 8 - if (hasScroll) 5 else 0
        val rowH = 30
        val rowGap = 4

        guiGraphics.enableScissor(listX + 1, innerY, listX + listW - 1, innerY + innerH)
        var drawY = innerY - scrollOffset
        for (theme in themes) {
            if (drawY + rowH >= innerY - 4 && drawY <= innerY + innerH + 4) {
                val isSelected = theme.id == activeId
                val hovered = mouseX in innerX..(innerX + cardW) &&
                    mouseY in max(innerY, drawY)..min(innerY + innerH, drawY + rowH)
                val hoverT = hoverAnimator.step("theme_item_${theme.id}", hovered, dt)

                val fill = when {
                    isSelected -> UiTheme.CARD_ACTIVE_BG
                    else -> ModernUiRenderer.lerpColor(hoverT, UiTheme.CARD_BG_SOFT, UiTheme.CARD_BG_HOVER)
                }
                val border = when {
                    isSelected -> UiTheme.CYAN_ACCENT
                    else -> ModernUiRenderer.lerpColor(hoverT, UiTheme.CARD_BORDER, UiTheme.CARD_BORDER_HOVER)
                }
                val borderW = if (isSelected) 1.5f else 1.0f

                ModernUiRenderer.drawRoundedBox(
                    guiGraphics = guiGraphics,
                    x = innerX.toFloat(),
                    y = drawY.toFloat(),
                    w = cardW.toFloat(),
                    h = rowH.toFloat(),
                    radius = UiTheme.RADIUS_CARD,
                    fillColor = fill,
                    borderThickness = borderW,
                    borderColor = border
                )

                val swX = innerX + 5
                val swY = drawY + 6
                ModernUiRenderer.drawRoundedRect(guiGraphics, swX, swY, 8, 18, 2.0f, theme.panelBgColor)
                ModernUiRenderer.drawRoundedRect(guiGraphics, swX + 7, swY, 8, 18, 2.0f, theme.accentColor)
                ModernUiRenderer.drawRoundedOutline(guiGraphics, swX, swY, 15, 18, 2.0f, 1.0f, 0x55FFFFFF)

                val textX = swX + 19
                val textMaxW = (innerX + cardW - 5 - textX).coerceAtLeast(24)
                val nameStr = RadialRenderUtils.ellipsize(font, theme.displayName, textMaxW)
                guiGraphics.drawString(
                    font,
                    nameStr,
                    textX,
                    drawY + 5,
                    if (isSelected) UiTheme.CYAN_TEXT else UiTheme.TEXT_PRIMARY,
                    false
                )

                val tagText = when {
                    theme.isBuiltIn -> Component.translatable("easykeybind.themes.tag.builtin").string
                    theme.sourceLabel == "resource_pack" -> Component.translatable("easykeybind.themes.tag.pack").string
                    else -> Component.translatable("easykeybind.themes.tag.custom").string
                }
                val hasPng = assetBadgeByThemeId[theme.id] == true
                val subLine = if (hasPng) "$tagText • PNG" else tagText
                val pose = guiGraphics.pose()
                pose.pushPose()
                pose.translate(textX.toFloat(), (drawY + 17).toFloat(), 0f)
                pose.scale(0.70f, 0.70f, 1f)
                guiGraphics.drawString(
                    font,
                    subLine,
                    0,
                    0,
                    if (isSelected) UiTheme.TEXT_SECONDARY else UiTheme.TEXT_MUTED,
                    false
                )
                pose.popPose()

                if (mouseY in innerY..(innerY + innerH)) {
                    clickRegions += ClickRegion(innerX, max(innerY, drawY), cardW, min(rowH, innerY + innerH - drawY)) {
                        blurActiveField(commit = false)
                        bridge.selectTheme(theme.id)
                        syncTextFieldsFromResolved()
                        previewParticles.reset()
                        onThemeChanged()
                    }
                }
            }
            drawY += rowH + rowGap
        }
        guiGraphics.disableScissor()

        if (hasScroll) {
            val totalH = (themes.size * (rowH + rowGap) - rowGap).coerceAtLeast(1)
            ModernUiRenderer.drawModernScrollbar(
                guiGraphics = guiGraphics,
                x = listX + listW - 5,
                y = innerY,
                h = innerH,
                scrollOffset = scrollOffset,
                maxScroll = themeListScroll.maxScroll,
                contentRatio = innerH.toFloat() / totalH.toFloat(),
                active = false,
                accentColor = UiTheme.SCROLLBAR_THUMB_ACTIVE
            )
        }
    }

    private fun renderCustomizationPanel(
        guiGraphics: GuiGraphics,
        font: Font,
        mouseX: Int,
        mouseY: Int,
        dt: Float
    ) {
        ModernUiRenderer.drawSubPanel(
            guiGraphics = guiGraphics,
            x = centerX,
            y = centerY,
            w = centerW,
            h = centerH
        )

        val resolved = bridge.getResolvedActiveTheme()
        val state = bridge.getThemeCustomizationState()
        val pad = 7
        val cx = centerX + pad
        val cw = centerW - pad * 2
        val compact = centerH < 224
        val labelGap = if (compact) 9 else 10
        val sectionGap = if (compact) 4 else 6
        var cy = centerY + (if (compact) 5 else 7)

        // 1. Opacity Slider
        val opacityLabel = Component.translatable("easykeybind.themes.opacity").string
        val pctStr = UiTheme.formatAlphaPercent(resolved.profile.panelOpacity)
        drawScaledLabel(guiGraphics, font, opacityLabel, cx, cy, 0.88f, UiTheme.TEXT_SECONDARY)
        val pctW = (font.width(pctStr) * 0.88f).roundToInt()
        drawScaledLabel(guiGraphics, font, pctStr, cx + cw - pctW, cy, 0.88f, UiTheme.CYAN_TEXT)
        cy += labelGap

        sliderX = cx
        sliderY = cy
        sliderW = cw
        sliderH = 14
        val normOpacity = ((resolved.profile.panelOpacity - 0.15f) / 0.85f).coerceIn(0f, 1f)
        val sliderHovered = mouseX in sliderX..(sliderX + sliderW) && mouseY in sliderY..(sliderY + sliderH)
        val sliderHoverT = hoverAnimator.step("opacity_slider", sliderHovered || draggingOpacity, dt)
        ModernUiRenderer.drawModernSlider(
            guiGraphics = guiGraphics,
            x = sliderX,
            trackCenterY = sliderY + sliderH / 2,
            width = sliderW,
            ratio = normOpacity,
            hoverT = sliderHoverT,
            dragging = draggingOpacity,
            accentColor = UiTheme.CYAN_ACCENT
        )
        cy += 14 + sectionGap

        // 2. Accent Color swatches + Hex field
        drawScaledLabel(
            guiGraphics,
            font,
            Component.translatable("easykeybind.themes.accent_color").string,
            cx,
            cy,
            0.88f,
            UiTheme.TEXT_SECONDARY
        )
        cy += labelGap
        val hexBoxW = 54
        val swAreaW = cw - hexBoxW - 5
        val swSize = 12
        val swGap = 2
        val maxSw = (swAreaW / (swSize + swGap)).coerceAtLeast(1)
        for (i in 0 until min(maxSw, BuiltInThemes.ACCENT_SWATCHES.size)) {
            val col = BuiltInThemes.ACCENT_SWATCHES[i]
            val sx = cx + i * (swSize + swGap)
            val sy = cy + 1
            val selected = (col and 0xFFFFFF) == (resolved.profile.accentColor and 0xFFFFFF)
            ModernUiRenderer.drawRoundedRect(guiGraphics, sx, sy, swSize, swSize, 2.5f, col)
            ModernUiRenderer.drawRoundedOutline(
                guiGraphics,
                sx,
                sy,
                swSize,
                swSize,
                2.5f,
                if (selected) 1.5f else 1.0f,
                if (selected) UiTheme.TEXT_PRIMARY else 0x55FFFFFF
            )
            clickRegions += ClickRegion(sx, sy, swSize, swSize) {
                blurActiveField(commit = false)
                bridge.updateThemeCustomization(state.copy(overrideAccentColor = col))
                syncTextFieldsFromResolved()
                onThemeChanged()
            }
        }
        val accBoxX = cx + cw - hexBoxW
        renderInlineTextBox(
            guiGraphics = guiGraphics,
            font = font,
            x = accBoxX,
            y = cy,
            w = hexBoxW,
            h = 14,
            text = accentHexInput,
            placeholder = "#RRGGBB",
            focused = activeField == ActiveTextField.ACCENT_HEX,
            selectedAll = activeField == ActiveTextField.ACCENT_HEX && allTextSelected,
            error = accentHexError
        )
        clickRegions += ClickRegion(accBoxX, cy, hexBoxW, 14) {
            focusField(ActiveTextField.ACCENT_HEX)
        }
        cy += 14 + sectionGap

        // 3. Background Tint swatches + Hex field
        drawScaledLabel(
            guiGraphics,
            font,
            Component.translatable("easykeybind.themes.bg_tint").string,
            cx,
            cy,
            0.88f,
            UiTheme.TEXT_SECONDARY
        )
        cy += labelGap
        for (i in 0 until min(maxSw, BuiltInThemes.BG_TINT_SWATCHES.size)) {
            val col = BuiltInThemes.BG_TINT_SWATCHES[i]
            val sx = cx + i * (swSize + swGap)
            val sy = cy + 1
            val selected = (col and 0xFFFFFF) == (resolved.profile.panelBgColor and 0xFFFFFF)
            ModernUiRenderer.drawRoundedRect(guiGraphics, sx, sy, swSize, swSize, 2.5f, col)
            ModernUiRenderer.drawRoundedOutline(
                guiGraphics,
                sx,
                sy,
                swSize,
                swSize,
                2.5f,
                if (selected) 1.5f else 1.0f,
                if (selected) UiTheme.CYAN_ACCENT else 0x55FFFFFF
            )
            clickRegions += ClickRegion(sx, sy, swSize, swSize) {
                blurActiveField(commit = false)
                bridge.updateThemeCustomization(state.copy(overridePanelBgColor = col))
                syncTextFieldsFromResolved()
                onThemeChanged()
            }
        }
        val bgBoxX = cx + cw - hexBoxW
        renderInlineTextBox(
            guiGraphics = guiGraphics,
            font = font,
            x = bgBoxX,
            y = cy,
            w = hexBoxW,
            h = 14,
            text = bgHexInput,
            placeholder = "#RRGGBB",
            focused = activeField == ActiveTextField.BG_HEX,
            selectedAll = activeField == ActiveTextField.BG_HEX && allTextSelected,
            error = bgHexError
        )
        clickRegions += ClickRegion(bgBoxX, cy, hexBoxW, 14) {
            focusField(ActiveTextField.BG_HEX)
        }
        cy += 14 + sectionGap

        // 4. Border Style 3-segment pills (Thin | Medium | Glow)
        drawScaledLabel(
            guiGraphics,
            font,
            Component.translatable("easykeybind.themes.border_style").string,
            cx,
            cy,
            0.88f,
            UiTheme.TEXT_SECONDARY
        )
        cy += labelGap
        val pillGap = 3
        val pillW = (cw - pillGap * 2) / 3
        val borderOptions = listOf(
            ThemeBorderStyle.THIN to Component.translatable("easykeybind.themes.border_style.thin").string,
            ThemeBorderStyle.MEDIUM to Component.translatable("easykeybind.themes.border_style.medium").string,
            ThemeBorderStyle.GLOW to Component.translatable("easykeybind.themes.border_style.glow").string
        )
        for ((idx, pair) in borderOptions.withIndex()) {
            val (style, label) = pair
            val px = cx + idx * (pillW + pillGap)
            val w = if (idx == 2) cw - (pillW + pillGap) * 2 else pillW
            val selected = resolved.profile.borderStyle == style
            val hovered = mouseX in px..(px + w) && mouseY in cy..(cy + 14)
            val hoverT = hoverAnimator.step("border_style_${style.name}", hovered, dt)
            val fill = if (selected) UiTheme.CARD_ACTIVE_BG else ModernUiRenderer.lerpColor(hoverT, UiTheme.CARD_BG_SOFT, UiTheme.CARD_BG_HOVER)
            val border = if (selected) UiTheme.CYAN_ACCENT else ModernUiRenderer.lerpColor(hoverT, UiTheme.PANEL_BORDER, UiTheme.CARD_BORDER_HOVER)
            val txtCol = if (selected) UiTheme.CYAN_TEXT else ModernUiRenderer.lerpColor(hoverT, UiTheme.TEXT_MUTED, UiTheme.TEXT_PRIMARY)
            ModernUiRenderer.drawRoundedBox(
                guiGraphics = guiGraphics,
                x = px.toFloat(),
                y = cy.toFloat(),
                w = w.toFloat(),
                h = 14f,
                radius = UiTheme.RADIUS_BUTTON,
                fillColor = fill,
                borderThickness = if (selected) 1.5f else 1.0f,
                borderColor = border
            )
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics = guiGraphics,
                font = font,
                text = RadialRenderUtils.ellipsize(font, label, ((w - 8) / 0.68f).roundToInt().coerceAtLeast(8)),
                centerX = px + w * 0.5f,
                centerY = cy + 7.2f,
                scale = 0.68f,
                color = txtCol,
                shadow = false
            )
            clickRegions += ClickRegion(px, cy, w, 14) {
                blurActiveField(commit = true)
                bridge.updateThemeCustomization(state.copy(overrideBorderStyle = style))
                onThemeChanged()
            }
        }
        cy += 14 + sectionGap

        // 5. Particle Density 3-segment pills (Off | Low (10) | Normal (20))
        drawScaledLabel(
            guiGraphics,
            font,
            Component.translatable("easykeybind.themes.particle_density").string,
            cx,
            cy,
            0.88f,
            UiTheme.TEXT_SECONDARY
        )
        cy += labelGap
        val densityOptions = listOf(
            ThemeParticleDensity.OFF to Component.translatable("easykeybind.themes.particle_density.off").string,
            ThemeParticleDensity.LOW to Component.translatable("easykeybind.themes.particle_density.low").string,
            ThemeParticleDensity.NORMAL to Component.translatable("easykeybind.themes.particle_density.normal").string
        )
        for ((idx, pair) in densityOptions.withIndex()) {
            val (density, label) = pair
            val px = cx + idx * (pillW + pillGap)
            val w = if (idx == 2) cw - (pillW + pillGap) * 2 else pillW
            val selected = resolved.particleDensity == density
            val hovered = mouseX in px..(px + w) && mouseY in cy..(cy + 14)
            val hoverT = hoverAnimator.step("particle_density_${density.name}", hovered, dt)
            val fill = if (selected) ModernUiRenderer.withAlpha(UiTheme.EMERALD_ACCENT, 0.22f) else ModernUiRenderer.lerpColor(hoverT, UiTheme.CARD_BG_SOFT, UiTheme.CARD_BG_HOVER)
            val border = if (selected) UiTheme.EMERALD_ACCENT else ModernUiRenderer.lerpColor(hoverT, UiTheme.PANEL_BORDER, UiTheme.CARD_BORDER_HOVER)
            val txtCol = if (selected) UiTheme.EMERALD_TEXT else ModernUiRenderer.lerpColor(hoverT, UiTheme.TEXT_MUTED, UiTheme.TEXT_PRIMARY)
            ModernUiRenderer.drawRoundedBox(
                guiGraphics = guiGraphics,
                x = px.toFloat(),
                y = cy.toFloat(),
                w = w.toFloat(),
                h = 14f,
                radius = UiTheme.RADIUS_BUTTON,
                fillColor = fill,
                borderThickness = if (selected) 1.5f else 1.0f,
                borderColor = border
            )
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics = guiGraphics,
                font = font,
                text = RadialRenderUtils.ellipsize(font, label, ((w - 8) / 0.68f).roundToInt().coerceAtLeast(8)),
                centerX = px + w * 0.5f,
                centerY = cy + 7.2f,
                scale = 0.68f,
                color = txtCol,
                shadow = false
            )
            clickRegions += ClickRegion(px, cy, w, 14) {
                blurActiveField(commit = true)
                bridge.updateThemeCustomization(
                    state.copy(
                        overrideParticleDensity = density,
                        overrideParticlesEnabled = (density != ThemeParticleDensity.OFF)
                    )
                )
                previewParticles.reset()
                onThemeChanged()
            }
        }
        cy += 14 + sectionGap

        // 6. Ring Pulse Switch + Reset Theme to Default
        val halfGap = 4
        val pulseW = ((cw - halfGap) * 0.54f).roundToInt()
        val resetW = cw - pulseW - halfGap
        val pulseOn = resolved.profile.pulseAnimation
        val pulseHover = mouseX in cx..(cx + pulseW) && mouseY in cy..(cy + 15)
        val pulseHoverT = hoverAnimator.step("theme_pulse", pulseHover, dt)
        val switchAnimT = switchAnimator.step("theme_pulse_switch", pulseOn, dt)
        val pulseRowFill = ModernUiRenderer.lerpColor(pulseHoverT, UiTheme.CARD_BG_SOFT, UiTheme.CARD_BG_HOVER)
        val pulseRowBorder = if (pulseOn) UiTheme.EMERALD_BORDER else ModernUiRenderer.lerpColor(pulseHoverT, UiTheme.PANEL_BORDER, UiTheme.CARD_BORDER_HOVER)
        ModernUiRenderer.drawRoundedBox(
            guiGraphics = guiGraphics,
            x = cx.toFloat(),
            y = cy.toFloat(),
            w = pulseW.toFloat(),
            h = 15f,
            radius = UiTheme.RADIUS_BUTTON,
            fillColor = pulseRowFill,
            borderThickness = 1.0f,
            borderColor = pulseRowBorder
        )
        val switchW = 22
        val switchH = 11
        val switchX = cx + pulseW - switchW - 4
        val switchY = cy + 2
        val pulseLabelMaxW = ((switchX - cx - 6) / 0.66f).roundToInt().coerceAtLeast(16)
        val pulseTitle = RadialRenderUtils.ellipsize(font, "Ring Pulse", pulseLabelMaxW)
        RadialRenderUtils.drawScaledCenteredText(
            guiGraphics = guiGraphics,
            font = font,
            text = pulseTitle,
            centerX = cx + (switchX - cx) * 0.5f,
            centerY = cy + 7.5f,
            scale = 0.66f,
            color = if (pulseOn) UiTheme.TEXT_PRIMARY else UiTheme.TEXT_SECONDARY,
            shadow = false
        )
        ModernUiRenderer.drawModernSwitch(
            guiGraphics = guiGraphics,
            x = switchX,
            y = switchY,
            width = switchW,
            height = switchH,
            enabled = pulseOn,
            animT = switchAnimT,
            hoverT = pulseHoverT
        )
        clickRegions += ClickRegion(cx, cy, pulseW, 15) {
            blurActiveField(commit = true)
            bridge.updateThemeCustomization(state.copy(overridePulseAnimation = !pulseOn))
            onThemeChanged()
        }

        val resetX = cx + pulseW + halfGap
        val canReset = resolved.baseThemeId != BuiltInThemes.MODERN_DARK_ID || resolved.isCustomized
        val resetHover = mouseX in resetX..(resetX + resetW) && mouseY in cy..(cy + 15)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = resetX,
            y = cy,
            w = resetW,
            h = 15,
            radius = UiTheme.RADIUS_BUTTON,
            label = Component.translatable("easykeybind.themes.reset_default").string,
            hoverT = hoverAnimator.step("theme_reset", resetHover, dt),
            fillNormal = UiTheme.CARD_BG_SOFT,
            fillHover = UiTheme.AMBER_FILL_HOVER,
            borderNormal = if (canReset) UiTheme.AMBER_BORDER else UiTheme.PANEL_BORDER,
            borderHover = UiTheme.AMBER_ACCENT,
            textNormal = if (canReset) UiTheme.AMBER_TEXT else UiTheme.TEXT_MUTED,
            textHover = UiTheme.TEXT_PRIMARY,
            scale = 0.68f
        )
        clickRegions += ClickRegion(resetX, cy, resetW, 15) {
            blurActiveField(commit = false)
            bridge.selectTheme(BuiltInThemes.MODERN_DARK_ID)
            syncTextFieldsFromResolved()
            previewParticles.reset()
            onThemeChanged()
            setStatus(Component.translatable("easykeybind.themes.status.reset").string)
        }
        cy += 15 + (if (compact) 4 else 6)

        ModernUiRenderer.drawDivider(guiGraphics, cx, cy, cw)
        cy += (if (compact) 3 else 5)

        // 7. Save as Custom Theme
        drawScaledLabel(
            guiGraphics,
            font,
            Component.translatable("easykeybind.themes.save_custom").string,
            cx,
            cy,
            0.88f,
            UiTheme.TEXT_SECONDARY
        )
        cy += labelGap

        val saveBtnW = 48
        val nameBoxW = cw - saveBtnW - 4
        renderInlineTextBox(
            guiGraphics = guiGraphics,
            font = font,
            x = cx,
            y = cy,
            w = nameBoxW,
            h = 15,
            text = saveNameInput,
            placeholder = Component.translatable("easykeybind.themes.save_hint").string,
            focused = activeField == ActiveTextField.SAVE_NAME,
            selectedAll = activeField == ActiveTextField.SAVE_NAME && allTextSelected,
            error = false
        )
        clickRegions += ClickRegion(cx, cy, nameBoxW, 15) {
            focusField(ActiveTextField.SAVE_NAME)
        }

        val saveX = cx + nameBoxW + 4
        val saveHover = mouseX in saveX..(saveX + saveBtnW) && mouseY in cy..(cy + 15)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = saveX,
            y = cy,
            w = saveBtnW,
            h = 15,
            radius = UiTheme.RADIUS_BUTTON,
            label = Component.translatable("easykeybind.themes.save_btn").string,
            hoverT = hoverAnimator.step("theme_save", saveHover, dt),
            fillNormal = UiTheme.CYAN_FILL_SOFT,
            fillHover = UiTheme.CYAN_FILL_HOVER,
            borderNormal = UiTheme.CYAN_BORDER,
            borderHover = UiTheme.CYAN_ACCENT,
            textNormal = UiTheme.CYAN_TEXT,
            textHover = UiTheme.TEXT_PRIMARY,
            scale = 0.70f
        )
        clickRegions += ClickRegion(saveX, cy, saveBtnW, 15) {
            performSaveCustomTheme()
        }
    }

    private fun renderLivePreviewPanel(
        guiGraphics: GuiGraphics,
        font: Font,
        mouseX: Int,
        mouseY: Int,
        dt: Float
    ) {
        ModernUiRenderer.drawSubPanel(
            guiGraphics = guiGraphics,
            x = previewX,
            y = previewY,
            w = previewW,
            h = previewH
        )

        val resolved = bridge.getResolvedActiveTheme()
        val pad = 7
        val titleStr = Component.translatable("easykeybind.themes.preview_title").string
        drawScaledLabel(guiGraphics, font, titleStr, previewX + pad, previewY + 6, 0.86f, UiTheme.TEXT_SECONDARY)

        val themeBadge = RadialRenderUtils.ellipsize(
            font,
            resolved.profile.displayName,
            ((previewW - pad * 2) / 0.72f).roundToInt().coerceAtLeast(24)
        )
        drawScaledLabel(guiGraphics, font, themeBadge, previewX + pad, previewY + 15, 0.72f, UiTheme.CYAN_TEXT)

        val frameX = previewX + pad
        val frameY = previewY + 25
        val frameW = (previewW - pad * 2).coerceAtLeast(60)
        val infoH = 34
        val frameH = (previewH - 25 - infoH - 6).coerceAtLeast(80)

        // Subtle glass backdrop behind the mini radial disc
        val bgPreview = ThemeColorUtils.darken(UiTheme.PANEL_BG_BASE, 0.20f)
        ModernUiRenderer.drawRoundedRect(
            guiGraphics,
            frameX,
            frameY,
            frameW,
            frameH,
            UiTheme.RADIUS_BUTTON,
            ThemeColorUtils.withAlpha(bgPreview, 0.88f)
        )

        val discCx = frameX + frameW * 0.5f
        val discCy = frameY + frameH * 0.5f
        val discOuterR = (min(frameW, frameH) * 0.41f).coerceIn(28f, 54f)
        val discInnerR = (discOuterR * 0.34f).coerceIn(11f, 19f)

        // Clip particles and glow rings inside preview frame
        guiGraphics.enableScissor(frameX + 1, frameY + 1, frameX + frameW - 1, frameY + frameH - 1)
        previewParticles.updateAndRender(
            guiGraphics = guiGraphics,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            centerX = discCx,
            centerY = discCy,
            outerRadius = discOuterR,
            dt = dt
        )

        RadialRenderUtils.drawRadialDropShadow(
            guiGraphics = guiGraphics,
            centerX = discCx,
            centerY = discCy,
            outerRadius = discOuterR,
            offsetY = 2.0f,
            spread = 7.0f,
            maxAlpha = 0x5A
        )

        val sliceCount = 5
        val stepAngle = (PI * 2.0) / sliceCount
        val baseAngle = -PI * 0.5 - stepAngle * 0.5
        val distFromCenter = hypot(mouseX - discCx.toDouble(), mouseY - discCy.toDouble())
        val insideRing = mouseX in frameX..(frameX + frameW) &&
            mouseY in frameY..(frameY + frameH) &&
            distFromCenter >= discInnerR &&
            distFromCenter <= discOuterR + 3.0
        val hoveredSlice = if (insideRing) {
            var rel = atan2(mouseY - discCy.toDouble(), mouseX - discCx.toDouble()) - baseAngle
            while (rel < 0) rel += PI * 2.0
            while (rel >= PI * 2.0) rel -= PI * 2.0
            (rel / stepAngle).toInt().coerceIn(0, sliceCount - 1)
        } else {
            -1
        }

        // Draw 5 sample radial slices (slice 2 showcases secondary/group color)
        for (i in 0 until sliceCount) {
            val startA = baseAngle + i * stepAngle
            val endA = startA + stepAngle
            val isGroupDemo = i == 2
            val isHovered = hoveredSlice == i
            val hoverT = hoverAnimator.step("preview_slice_$i", isHovered, dt)
            val baseCol = if (isGroupDemo) UiTheme.RADIAL_SLICE_GROUP_BG else UiTheme.RADIAL_SLICE_BG
            val hoverCol = if (isGroupDemo) UiTheme.RADIAL_SLICE_GROUP_HOVER else UiTheme.RADIAL_SLICE_HOVER
            val fill = ModernUiRenderer.lerpColor(hoverT, baseCol, hoverCol)
            val sliceR = discOuterR + hoverT * 2.2f

            RadialRenderUtils.drawSmoothAnnularSector(
                guiGraphics = guiGraphics,
                centerX = discCx,
                centerY = discCy,
                innerRadius = discInnerR,
                outerRadius = sliceR,
                startAngleRad = startA,
                endAngleRad = endA,
                argbColor = fill
            )

            if (hoverT > 0.02f) {
                val accentEdge = if (isGroupDemo) UiTheme.SECONDARY_ACCENT else UiTheme.CYAN_ACCENT
                RadialRenderUtils.drawSmoothArcRing(
                    guiGraphics = guiGraphics,
                    centerX = discCx,
                    centerY = discCy,
                    radius = sliceR,
                    coreThickness = 1.6f,
                    startAngleRad = startA + 0.03,
                    endAngleRad = endA - 0.03,
                    argbColor = ModernUiRenderer.withAlpha(accentEdge, 0.55f + 0.45f * hoverT)
                )
            }
        }

        for (i in 0 until sliceCount) {
            val angle = baseAngle + i * stepAngle
            RadialRenderUtils.drawSmoothRadialLine(
                guiGraphics = guiGraphics,
                centerX = discCx,
                centerY = discCy,
                innerRadius = discInnerR,
                outerRadius = discOuterR,
                angleRad = angle,
                coreThickness = 0.9f,
                argbColor = UiTheme.RADIAL_DIVIDER
            )
        }

        val ringThickness = when (UiTheme.BORDER_STYLE) {
            ThemeBorderStyle.THIN -> 1.0f
            ThemeBorderStyle.MEDIUM -> 1.5f
            ThemeBorderStyle.GLOW -> 1.85f
        }
        if (UiTheme.BORDER_GLOW) {
            RadialRenderUtils.drawSmoothArcRing(
                guiGraphics = guiGraphics,
                centerX = discCx,
                centerY = discCy,
                radius = discOuterR + 0.6f,
                coreThickness = 3.2f,
                startAngleRad = 0.0,
                endAngleRad = PI * 2.0,
                argbColor = ModernUiRenderer.withAlpha(UiTheme.CYAN_ACCENT, 0.26f)
            )
        }
        RadialRenderUtils.drawSmoothArcRing(
            guiGraphics = guiGraphics,
            centerX = discCx,
            centerY = discCy,
            radius = discOuterR,
            coreThickness = ringThickness,
            startAngleRad = 0.0,
            endAngleRad = PI * 2.0,
            argbColor = UiTheme.RADIAL_OUTER_RING
        )

        if (UiTheme.PULSE_ANIMATION) {
            val pulseWave = ((sin((System.currentTimeMillis() / 1000.0) * 2.6) + 1.0) * 0.5).toFloat()
            RadialRenderUtils.drawSmoothArcRing(
                guiGraphics = guiGraphics,
                centerX = discCx,
                centerY = discCy,
                radius = discOuterR + 2.0f,
                coreThickness = 1.0f,
                startAngleRad = 0.0,
                endAngleRad = PI * 2.0,
                argbColor = ModernUiRenderer.withAlpha(UiTheme.CYAN_ACCENT, 0.14f + 0.20f * pulseWave)
            )
        }

        ThemeTextureCache.getTexture(resolved.baseThemeId, ThemeTextureSlot.RADIAL_OVERLAY)?.let { overlayTex ->
            val texSpan = discOuterR * 2.28f
            ThemeTextureCache.blitCentered(
                guiGraphics = guiGraphics,
                tex = overlayTex,
                centerX = discCx,
                centerY = discCy,
                targetWidth = texSpan,
                targetHeight = texSpan,
                alpha = (0.45f + UiTheme.PANEL_OPACITY * 0.45f).coerceIn(0.35f, 0.92f)
            )
        }

        RadialRenderUtils.drawSmoothCircle(guiGraphics, discCx, discCy, discInnerR, UiTheme.RADIAL_HUB_BG)
        RadialRenderUtils.drawSmoothArcRing(
            guiGraphics = guiGraphics,
            centerX = discCx,
            centerY = discCy,
            radius = discInnerR,
            coreThickness = 1.0f,
            startAngleRad = 0.0,
            endAngleRad = PI * 2.0,
            argbColor = UiTheme.CYAN_BORDER
        )

        ThemeTextureCache.getTexture(resolved.baseThemeId, ThemeTextureSlot.CENTER_FRAME)?.let { frameTex ->
            val frameSize = discInnerR * 2.1f
            ThemeTextureCache.blitCentered(
                guiGraphics = guiGraphics,
                tex = frameTex,
                centerX = discCx,
                centerY = discCy,
                targetWidth = frameSize,
                targetHeight = frameSize,
                alpha = 0.90f
            )
        }

        val capW = (discInnerR * 1.15f).coerceIn(16f, 22f)
        val capH = (discInnerR * 1.05f).coerceIn(15f, 20f)
        RadialRenderUtils.drawKeycapBadge(
            guiGraphics = guiGraphics,
            centerX = discCx,
            centerY = discCy,
            capWidth = capW,
            capHeight = capH,
            freeLookActive = false
        )
        RadialRenderUtils.drawScaledCenteredText(
            guiGraphics = guiGraphics,
            font = font,
            text = "R",
            centerX = discCx,
            centerY = discCy - 0.5f,
            scale = 0.72f,
            color = UiTheme.TEXT_PRIMARY,
            shadow = false
        )

        guiGraphics.disableScissor()
        ModernUiRenderer.drawRoundedOutline(
            guiGraphics,
            frameX,
            frameY,
            frameW,
            frameH,
            UiTheme.RADIUS_BUTTON,
            UiTheme.BORDER_THICKNESS,
            UiTheme.PANEL_BORDER
        )

        // Compact live specs footer below preview
        var infoY = frameY + frameH + 5
        val borderName = when (resolved.profile.borderStyle) {
            ThemeBorderStyle.THIN -> Component.translatable("easykeybind.themes.border_style.thin").string
            ThemeBorderStyle.MEDIUM -> Component.translatable("easykeybind.themes.border_style.medium").string
            ThemeBorderStyle.GLOW -> Component.translatable("easykeybind.themes.border_style.glow").string
        }
        val particlesVal = if (resolved.particlesEnabled) "${resolved.profile.particleCount}" else "0"
        drawScaledLabel(
            guiGraphics,
            font,
            "Alpha ${UiTheme.formatAlphaPercent(resolved.profile.panelOpacity)} • $borderName",
            frameX,
            infoY,
            0.70f,
            UiTheme.TEXT_SECONDARY
        )
        infoY += 10
        drawScaledLabel(
            guiGraphics,
            font,
            "${Component.translatable("easykeybind.themes.particle_density").string}: $particlesVal",
            frameX,
            infoY,
            0.70f,
            UiTheme.TEXT_MUTED
        )
        infoY += 10
        val pulseText = Component.translatable(
            if (resolved.profile.pulseAnimation) "easykeybind.themes.pulse.on" else "easykeybind.themes.pulse.off"
        ).string
        drawScaledLabel(
            guiGraphics,
            font,
            pulseText,
            frameX,
            infoY,
            0.70f,
            if (resolved.profile.pulseAnimation) UiTheme.EMERALD_TEXT else UiTheme.TEXT_MUTED
        )
    }

    private fun renderFooter(guiGraphics: GuiGraphics, font: Font) {
        val footerCenterY = modalY + modalH - 11
        val showStatus = statusMessage != null && System.currentTimeMillis() < statusUntilMs
        val escW = ModernUiRenderer.drawKeycapHint(
            guiGraphics = guiGraphics,
            font = font,
            keyLabel = "ESC",
            x = modalX + 10,
            centerY = footerCenterY,
            scale = 0.66f
        )
        val textX = modalX + 14 + escW
        val msg = if (showStatus) {
            statusMessage!!
        } else {
            Component.translatable("easykeybind.themes.footer_hint").string
        }
        val color = if (showStatus) statusColor else UiTheme.TEXT_MUTED
        val pose = guiGraphics.pose()
        pose.pushPose()
        pose.translate(textX.toFloat(), (footerCenterY - 3).toFloat(), 0f)
        pose.scale(0.72f, 0.72f, 1f)
        val clipped = RadialRenderUtils.ellipsize(font, msg, ((modalX + modalW - 10 - textX) / 0.72f).roundToInt().coerceAtLeast(24))
        guiGraphics.drawString(font, clipped, 0, 0, color, false)
        pose.popPose()
    }

    private fun drawScaledLabel(
        guiGraphics: GuiGraphics,
        font: Font,
        text: String,
        x: Int,
        y: Int,
        scale: Float,
        color: Int
    ) {
        val pose = guiGraphics.pose()
        pose.pushPose()
        pose.translate(x.toFloat(), y.toFloat(), 0f)
        pose.scale(scale, scale, 1f)
        guiGraphics.drawString(font, text, 0, 0, color, false)
        pose.popPose()
    }

    private fun renderInlineTextBox(
        guiGraphics: GuiGraphics,
        font: Font,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        text: String,
        placeholder: String,
        focused: Boolean,
        selectedAll: Boolean,
        error: Boolean
    ) {
        val border = when {
            error -> UiTheme.RED_BORDER
            focused -> UiTheme.INPUT_BORDER_FOCUS
            else -> UiTheme.INPUT_BORDER
        }
        ModernUiRenderer.drawRoundedRect(guiGraphics, x, y, w, h, UiTheme.RADIUS_BUTTON, UiTheme.INPUT_BG)
        ModernUiRenderer.drawRoundedOutline(guiGraphics, x, y, w, h, UiTheme.RADIUS_BUTTON, 1.0f, border)

        val showPlaceholder = text.isEmpty() && !focused
        val caret = if (focused && !selectedAll && (System.currentTimeMillis() / 500L) % 2L == 0L) "|" else ""
        val display = if (showPlaceholder) placeholder else "$text$caret"
        val color = if (showPlaceholder) UiTheme.TEXT_DISABLED else UiTheme.TEXT_PRIMARY
        val textScale = 0.76f
        val maxTextW = ((w - 8) / textScale).roundToInt().coerceAtLeast(10)
        val clipped = if (font.width(display) > maxTextW) {
            var s = display
            while (s.length > 1 && font.width(s) > maxTextW) {
                s = s.substring(1)
            }
            s
        } else {
            display
        }

        if (selectedAll && text.isNotEmpty()) {
            val selW = min(w - 6, (font.width(clipped) * textScale).roundToInt() + 2)
            ModernUiRenderer.drawRoundedRect(
                guiGraphics,
                x + 3,
                y + 2,
                selW,
                h - 4,
                2.0f,
                ModernUiRenderer.withAlpha(UiTheme.CYAN_ACCENT, 0.36f)
            )
        }

        val pose = guiGraphics.pose()
        pose.pushPose()
        pose.translate((x + 4).toFloat(), (y + ((h - 6) * 0.5f).roundToInt()).toFloat(), 0f)
        pose.scale(textScale, textScale, 1f)
        guiGraphics.drawString(font, clipped, 0, 0, color, false)
        pose.popPose()
    }

    private fun focusField(next: ActiveTextField) {
        if (activeField == next) {
            allTextSelected = false
            return
        }
        blurActiveField(commit = true)
        activeField = next
        allTextSelected = false
    }

    private fun blurActiveField(commit: Boolean) {
        val prev = activeField
        if (prev == ActiveTextField.NONE) {
            allTextSelected = false
            return
        }
        when (prev) {
            ActiveTextField.ACCENT_HEX -> {
                if (commit && ThemeColorUtils.isValidHexColor(accentHexInput)) {
                    tryLiveApplyHex(isAccent = true)
                }
                syncTextFieldsFromResolved()
            }
            ActiveTextField.BG_HEX -> {
                if (commit && ThemeColorUtils.isValidHexColor(bgHexInput)) {
                    tryLiveApplyHex(isAccent = false)
                }
                syncTextFieldsFromResolved()
            }
            ActiveTextField.SAVE_NAME -> Unit
            ActiveTextField.NONE -> Unit
        }
        activeField = ActiveTextField.NONE
        allTextSelected = false
    }

    private fun performSaveCustomTheme() {
        blurActiveField(commit = true)
        val fallbackName = "${bridge.getResolvedActiveTheme().profile.displayName} Custom"
        val targetName = saveNameInput.trim().ifEmpty { fallbackName }
        val saved = bridge.saveCustomTheme(targetName)
        saveNameInput = ""
        refreshThemeCatalog(syncInputs = true)
        recomputeLayout()
        previewParticles.reset()
        onThemeChanged()
        setStatus(Component.translatable("easykeybind.themes.status.saved", saved.displayName).string)
    }

    private fun applyOpacityFromMouse(mouseX: Double) {
        val ratio = ((mouseX - sliderX) / sliderW.toDouble()).toFloat().coerceIn(0f, 1f)
        val nextOpacity = (0.15f + ratio * 0.85f).coerceIn(0.15f, 1.0f)
        val snapped = (nextOpacity * 100f).roundToInt() / 100f
        val state = bridge.getThemeCustomizationState()
        bridge.updateThemeCustomization(state.copy(overrideOpacity = snapped))
        onThemeChanged()
    }

    private fun isLeftMouseButtonPhysicallyDown(): Boolean {
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window == 0L || !mc.isWindowActive) return false
        return GLFW.glfwGetMouseButton(window, GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS
    }

    private fun closeOverlay() {
        draggingOpacity = false
        blurActiveField(commit = true)
        onClose()
    }

    fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (!isMouseOver(mouseX, mouseY)) {
            if (button == 0 || button == 1) {
                closeOverlay()
            }
            return true
        }
        if (button != 0) {
            draggingOpacity = false
            return true
        }

        if (mouseX >= sliderX && mouseX <= sliderX + sliderW &&
            mouseY >= sliderY - 2 && mouseY <= sliderY + sliderH + 2
        ) {
            blurActiveField(commit = true)
            draggingOpacity = true
            applyOpacityFromMouse(mouseX)
            return true
        }

        draggingOpacity = false
        for (region in clickRegions) {
            if (region.contains(mouseX, mouseY)) {
                region.onClick()
                return true
            }
        }

        blurActiveField(commit = true)
        return true
    }

    fun mouseDragged(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (button == 0 && draggingOpacity) {
            if (!isLeftMouseButtonPhysicallyDown()) {
                draggingOpacity = false
                return false
            }
            applyOpacityFromMouse(mouseX)
            return true
        }
        return isMouseOver(mouseX, mouseY)
    }

    fun mouseReleased(button: Int): Boolean {
        if (button == 0) {
            val wasDragging = draggingOpacity
            draggingOpacity = false
            return wasDragging
        }
        return false
    }

    fun mouseScrolled(mouseX: Double, mouseY: Double, scrollY: Double): Boolean {
        if (!isMouseOver(mouseX, mouseY)) return false
        if (mouseX >= listX && mouseX <= listX + listW &&
            mouseY >= listY && mouseY <= listY + listH &&
            themeListScroll.maxScroll > 0
        ) {
            themeListScroll.scrollBy((-scrollY * 22.0).toFloat())
            return true
        }
        return true
    }

    fun keyPressed(keyCode: Int, modifiers: Int): Boolean {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            if (activeField != ActiveTextField.NONE) {
                blurActiveField(commit = false)
            } else {
                closeOverlay()
            }
            return true
        }

        if (activeField == ActiveTextField.NONE) return false

        val isCtrl = (modifiers and GLFW.GLFW_MOD_CONTROL) != 0
        if (isCtrl && keyCode == GLFW.GLFW_KEY_A) {
            allTextSelected = true
            return true
        }
        if (isCtrl && keyCode == GLFW.GLFW_KEY_C) {
            val current = activeFieldText()
            if (current.isNotEmpty()) {
                Minecraft.getInstance().keyboardHandler.clipboard = current
            }
            return true
        }
        if (isCtrl && keyCode == GLFW.GLFW_KEY_V) {
            val clip = Minecraft.getInstance().keyboardHandler.clipboard
            if (clip.isNotEmpty()) {
                if (allTextSelected) {
                    clearActiveField()
                    allTextSelected = false
                }
                for (ch in clip) {
                    appendCharToActiveField(ch)
                }
            }
            return true
        }

        when (keyCode) {
            GLFW.GLFW_KEY_BACKSPACE -> {
                if (allTextSelected) {
                    clearActiveField()
                    allTextSelected = false
                } else {
                    backspaceActiveField()
                }
                return true
            }
            GLFW.GLFW_KEY_DELETE -> {
                if (allTextSelected) {
                    clearActiveField()
                    allTextSelected = false
                }
                return true
            }
            GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                when (activeField) {
                    ActiveTextField.ACCENT_HEX -> commitHexField(isAccent = true)
                    ActiveTextField.BG_HEX -> commitHexField(isAccent = false)
                    ActiveTextField.SAVE_NAME -> performSaveCustomTheme()
                    ActiveTextField.NONE -> Unit
                }
                return true
            }
            GLFW.GLFW_KEY_TAB -> {
                val next = when (activeField) {
                    ActiveTextField.ACCENT_HEX -> ActiveTextField.BG_HEX
                    ActiveTextField.BG_HEX -> ActiveTextField.SAVE_NAME
                    ActiveTextField.SAVE_NAME -> ActiveTextField.ACCENT_HEX
                    ActiveTextField.NONE -> ActiveTextField.NONE
                }
                focusField(next)
                return true
            }
        }
        return true
    }

    fun charTyped(codePoint: Char): Boolean {
        if (activeField == ActiveTextField.NONE) return false
        if (allTextSelected) {
            if ((activeField == ActiveTextField.SAVE_NAME && !codePoint.isISOControl()) ||
                (activeField != ActiveTextField.SAVE_NAME && isAllowedHexChar(codePoint))
            ) {
                clearActiveField()
            }
            allTextSelected = false
        }
        appendCharToActiveField(codePoint)
        return true
    }

    private fun activeFieldText(): String = when (activeField) {
        ActiveTextField.ACCENT_HEX -> accentHexInput
        ActiveTextField.BG_HEX -> bgHexInput
        ActiveTextField.SAVE_NAME -> saveNameInput
        ActiveTextField.NONE -> ""
    }

    private fun clearActiveField() {
        when (activeField) {
            ActiveTextField.ACCENT_HEX -> {
                accentHexInput = ""
                accentHexError = false
            }
            ActiveTextField.BG_HEX -> {
                bgHexInput = ""
                bgHexError = false
            }
            ActiveTextField.SAVE_NAME -> {
                saveNameInput = ""
            }
            ActiveTextField.NONE -> Unit
        }
    }

    private fun appendCharToActiveField(ch: Char) {
        when (activeField) {
            ActiveTextField.ACCENT_HEX -> {
                if (isAllowedHexChar(ch) && accentHexInput.length < 9) {
                    accentHexInput += ch
                    tryLiveApplyHex(isAccent = true)
                }
            }
            ActiveTextField.BG_HEX -> {
                if (isAllowedHexChar(ch) && bgHexInput.length < 9) {
                    bgHexInput += ch
                    tryLiveApplyHex(isAccent = false)
                }
            }
            ActiveTextField.SAVE_NAME -> {
                if (!ch.isISOControl() && saveNameInput.length < 32) {
                    saveNameInput += ch
                }
            }
            ActiveTextField.NONE -> Unit
        }
    }

    private fun backspaceActiveField() {
        when (activeField) {
            ActiveTextField.ACCENT_HEX -> {
                if (accentHexInput.isNotEmpty()) {
                    accentHexInput = accentHexInput.dropLast(1)
                    tryLiveApplyHex(isAccent = true)
                }
            }
            ActiveTextField.BG_HEX -> {
                if (bgHexInput.isNotEmpty()) {
                    bgHexInput = bgHexInput.dropLast(1)
                    tryLiveApplyHex(isAccent = false)
                }
            }
            ActiveTextField.SAVE_NAME -> {
                if (saveNameInput.isNotEmpty()) {
                    saveNameInput = saveNameInput.dropLast(1)
                }
            }
            ActiveTextField.NONE -> Unit
        }
    }

    private fun isAllowedHexChar(ch: Char): Boolean {
        return ch == '#' || ch == 'x' || ch == 'X' ||
            ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'
    }

    private fun tryLiveApplyHex(isAccent: Boolean) {
        val raw = if (isAccent) accentHexInput else bgHexInput
        if (ThemeColorUtils.isValidHexColor(raw)) {
            val state = bridge.getThemeCustomizationState()
            if (isAccent) {
                val parsed = ThemeColorUtils.parseColor(raw, BuiltInThemes.MODERN_DARK.accentColor)
                accentHexError = false
                bridge.updateThemeCustomization(state.copy(overrideAccentColor = parsed))
            } else {
                val parsed = ThemeColorUtils.parseColor(raw, BuiltInThemes.MODERN_DARK.panelBgColor)
                bgHexError = false
                bridge.updateThemeCustomization(state.copy(overridePanelBgColor = parsed))
            }
            onThemeChanged()
        } else {
            if (isAccent) accentHexError = raw.isNotEmpty() else bgHexError = raw.isNotEmpty()
        }
    }

    private fun commitHexField(isAccent: Boolean) {
        val raw = if (isAccent) accentHexInput else bgHexInput
        if (ThemeColorUtils.isValidHexColor(raw)) {
            tryLiveApplyHex(isAccent)
            syncTextFieldsFromResolved()
        } else {
            if (isAccent) accentHexError = true else bgHexError = true
            setStatus(
                Component.translatable("easykeybind.themes.status.invalid_hex").string,
                UiTheme.RED_BRIGHT
            )
            syncTextFieldsFromResolved()
        }
        activeField = ActiveTextField.NONE
        allTextSelected = false
    }
}
