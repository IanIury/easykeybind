package org.ian.easykeybind.client.ui

import net.minecraft.ChatFormatting
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.platform.ModIconCache
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Floating Z-400 overlay listing all ignored triggers bound to the radial's key,
 * allowing individual unignoring ("Restaurar / Designorar") or bulk "Designorar Todos desta Tecla".
 */
class IgnoredTriggersOverlay(
    private val key: KeyCode,
    initialIgnoredBindings: List<KeyBindingSnapshot>,
    private val screenWidth: Int,
    private val screenHeight: Int,
    private val onUnignoreSingle: (KeyBindingSnapshot) -> Unit,
    private val onUnignoreAll: (List<KeyBindingSnapshot>) -> Unit,
    private val onClose: () -> Unit
) {
    private data class ClickRegion(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val onClick: () -> Unit
    ) {
        fun contains(mx: Double, my: Double): Boolean =
            mx >= x && mx <= x + width && my >= y && my <= y + height
    }

    private val frameTimer = ModernUiRenderer.FrameTimer()
    private val hoverAnimator = ModernUiRenderer.HoverAnimator()
    private val scrollState = ModernUiRenderer.SmoothScrollState()

    private var ignoredBindings: MutableList<KeyBindingSnapshot> = initialIgnoredBindings.toMutableList()
    private val clickRegions = mutableListOf<ClickRegion>()

    private val panelWidth = min(316, (screenWidth - 20).coerceAtLeast(220))
    private var panelHeight = 148
    private var panelX = 0
    private var panelY = 0
    private var listTop = 0
    private var listBottom = 0
    private var contentHeight = 0

    init {
        recomputeBounds()
    }

    fun updateBindings(latestIgnored: List<KeyBindingSnapshot>) {
        ignoredBindings = latestIgnored.toMutableList()
        recomputeBounds()
    }

    private fun recomputeBounds() {
        val headerH = 28
        val footerH = 28
        val rowH = 32
        val rowGap = UiTheme.CARD_GAP
        contentHeight = if (ignoredBindings.isEmpty()) 40 else ignoredBindings.size * (rowH + rowGap) - rowGap
        val desiredH = headerH + 8 + contentHeight + 8 + footerH
        val maxH = (screenHeight - 24).coerceAtLeast(116)
        panelHeight = min(desiredH, maxH)
        panelX = (screenWidth - panelWidth) / 2
        panelY = (screenHeight - panelHeight) / 2
        listTop = panelY + headerH + 4
        listBottom = panelY + panelHeight - footerH - 4
        val viewH = (listBottom - listTop).coerceAtLeast(1)
        scrollState.setMaxScroll((contentHeight - viewH).coerceAtLeast(0))
    }

    fun isMouseOver(mouseX: Double, mouseY: Double): Boolean =
        mouseX >= panelX && mouseX <= panelX + panelWidth &&
            mouseY >= panelY && mouseY <= panelY + panelHeight

    fun handleClick(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (button != 0) return isMouseOver(mouseX, mouseY)
        for (region in clickRegions) {
            if (region.contains(mouseX, mouseY)) {
                region.onClick()
                return true
            }
        }
        return isMouseOver(mouseX, mouseY)
    }

    fun handleScroll(scrollY: Double): Boolean {
        if (scrollState.maxScroll <= 0) return false
        scrollState.scrollBy((-scrollY * 22.0).toFloat())
        return true
    }

    fun render(guiGraphics: GuiGraphics, font: Font, mouseX: Int, mouseY: Int) {
        val dt = frameTimer.nextDeltaSeconds()
        val currentScroll = scrollState.update(dt)
        clickRegions.clear()

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 400f)

        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = panelX,
            y = panelY,
            w = panelWidth,
            h = panelHeight,
            radius = UiTheme.RADIUS_PANEL,
            fillColor = UiTheme.PANEL_BG_POPUP,
            borderColor = UiTheme.PANEL_BORDER,
            shadowSpread = 10f,
            shadowAlpha = 0.44f,
            topHighlight = true
        )

        // Header
        val title = Component.translatable(
            "easykeybind.ignored_panel.title",
            key.displayLabel,
            ignoredBindings.size
        ).string
        guiGraphics.drawString(
            font,
            Component.literal(RadialRenderUtils.ellipsize(font, title, panelWidth - 38)).withStyle(ChatFormatting.BOLD),
            panelX + 10,
            panelY + 9,
            UiTheme.TEXT_PRIMARY,
            false
        )

        // Close button
        val closeSize = 15
        val closeX = panelX + panelWidth - closeSize - 7
        val closeY = panelY + 6
        val closeHover = mouseX >= closeX && mouseX <= closeX + closeSize &&
            mouseY >= closeY && mouseY <= closeY + closeSize
        val closeT = hoverAnimator.step("close", closeHover, dt)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = closeX,
            y = closeY,
            w = closeSize,
            h = closeSize,
            radius = UiTheme.RADIUS_BUTTON,
            label = "",
            hoverT = closeT,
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
            color = ModernUiRenderer.lerpColor(closeT, UiTheme.TEXT_SECONDARY, UiTheme.TEXT_PRIMARY)
        )
        clickRegions += ClickRegion(closeX, closeY, closeSize, closeSize, onClose)

        ModernUiRenderer.drawDivider(guiGraphics, panelX + 8, panelY + 26, panelWidth - 16)

        // Scrollable list
        val rowH = 32
        val rowGap = UiTheme.CARD_GAP
        val hasScroll = scrollState.maxScroll > 0
        val innerX = panelX + 8
        val innerW = panelWidth - 16 - if (hasScroll) 7 else 0

        guiGraphics.enableScissor(panelX + 2, listTop, panelX + panelWidth - 2, listBottom)
        if (ignoredBindings.isEmpty()) {
            val emptyText = Component.translatable("easykeybind.ignored_panel.empty").string
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics,
                font,
                emptyText,
                panelX + panelWidth * 0.5f,
                (listTop + listBottom) * 0.5f,
                0.85f,
                UiTheme.TEXT_MUTED,
                false
            )
        } else {
            var y = listTop - currentScroll
            for (b in ignoredBindings) {
                if (y + rowH >= listTop && y <= listBottom) {
                    val rowHovered = mouseX in innerX until (innerX + innerW) &&
                        mouseY in maxOf(y, listTop)..minOf(y + rowH, listBottom)
                    val rowT = hoverAnimator.step("row_${b.id}", rowHovered, dt)
                    val rowBg = ModernUiRenderer.lerpColor(rowT, UiTheme.CARD_BG_SOFT, UiTheme.CARD_BG_HOVER)
                    val rowBorder = ModernUiRenderer.lerpColor(rowT, UiTheme.CARD_BORDER, UiTheme.CARD_BORDER_HOVER)

                    ModernUiRenderer.drawRoundedRect(guiGraphics, innerX, y, innerW, rowH, UiTheme.RADIUS_CARD, rowBg)
                    ModernUiRenderer.drawRoundedOutline(guiGraphics, innerX, y, innerW, rowH, UiTheme.RADIUS_CARD, 1.0f, rowBorder)

                    val icon = ModIconCache.getIcon(b.modId)
                    RadialRenderUtils.drawInscribedModIcon(guiGraphics, icon, innerX + 13, y + rowH / 2, 16, 16, 1.0f)

                    val btnLabel = Component.translatable("easykeybind.ignored_panel.unignore").string
                    val btnW = (font.width(btnLabel) * 0.78f).roundToInt().coerceIn(66, 108) + 12
                    val btnH = 17
                    val btnX = innerX + innerW - btnW - 6
                    val btnY = y + (rowH - btnH) / 2

                    val textW = (btnX - (innerX + 26) - 6).coerceAtLeast(50)
                    val actionLabel = RadialRenderUtils.ellipsize(
                        font,
                        Component.translatable(b.id).string,
                        textW
                    )
                    guiGraphics.drawString(font, actionLabel, innerX + 26, y + 6, UiTheme.TEXT_PRIMARY, false)

                    val subLabel = RadialRenderUtils.ellipsize(
                        font,
                        "${b.modDisplayName} • ${b.modifier.formatWithKey(b.key.displayLabel)}",
                        (textW / 0.75f).toInt()
                    )
                    guiGraphics.pose().pushPose()
                    guiGraphics.pose().translate((innerX + 26).toFloat(), (y + 17).toFloat(), 0f)
                    guiGraphics.pose().scale(0.75f, 0.75f, 1f)
                    guiGraphics.drawString(font, subLabel, 0, 0, UiTheme.TEXT_MUTED, false)
                    guiGraphics.pose().popPose()

                    val btnHover = mouseX >= btnX && mouseX <= btnX + btnW &&
                        mouseY >= btnY && mouseY <= btnY + btnH &&
                        mouseY in listTop..listBottom
                    val btnT = hoverAnimator.step("btn_${b.id}", btnHover, dt)
                    ModernUiRenderer.drawModernButton(
                        guiGraphics = guiGraphics,
                        font = font,
                        x = btnX,
                        y = btnY,
                        w = btnW,
                        h = btnH,
                        radius = UiTheme.RADIUS_BUTTON,
                        label = btnLabel,
                        hoverT = btnT,
                        fillNormal = UiTheme.CYAN_FILL_SOFT,
                        fillHover = UiTheme.CYAN_FILL_HOVER,
                        borderNormal = UiTheme.CYAN_BORDER,
                        borderHover = UiTheme.CYAN_ACCENT,
                        textNormal = UiTheme.CYAN_TEXT,
                        textHover = UiTheme.TEXT_PRIMARY,
                        scale = 0.75f
                    )

                    val clippedTop = maxOf(btnY, listTop)
                    val clippedBottom = minOf(btnY + btnH, listBottom)
                    if (clippedBottom > clippedTop) {
                        val target = b
                        clickRegions += ClickRegion(btnX, clippedTop, btnW, clippedBottom - clippedTop) {
                            onUnignoreSingle(target)
                        }
                    }
                }
                y += rowH + rowGap
            }
        }
        guiGraphics.flush()
        guiGraphics.disableScissor()

        if (hasScroll) {
            val viewH = (listBottom - listTop).coerceAtLeast(1)
            ModernUiRenderer.drawModernScrollbar(
                guiGraphics = guiGraphics,
                x = panelX + panelWidth - 9,
                y = listTop + 2,
                h = (viewH - 4).coerceAtLeast(16),
                scrollOffset = currentScroll,
                maxScroll = scrollState.maxScroll,
                contentRatio = viewH.toFloat() / contentHeight.coerceAtLeast(1).toFloat(),
                active = false,
                accentColor = UiTheme.CYAN_ACCENT
            )
        }

        // Footer: "Designorar Todos desta Tecla"
        ModernUiRenderer.drawDivider(guiGraphics, panelX + 8, panelY + panelHeight - 28, panelWidth - 16)
        val footerY = panelY + panelHeight - 23
        val allEnabled = ignoredBindings.isNotEmpty()
        val allLabel = Component.translatable("easykeybind.ignored_panel.unignore_all").string
        val allBtnX = panelX + 8
        val allBtnW = panelWidth - 16
        val allBtnH = 17
        val allHover = allEnabled && mouseX >= allBtnX && mouseX <= allBtnX + allBtnW &&
            mouseY >= footerY && mouseY <= footerY + allBtnH
        val allT = hoverAnimator.step("unignore_all", allHover, dt)

        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = allBtnX,
            y = footerY,
            w = allBtnW,
            h = allBtnH,
            radius = UiTheme.RADIUS_BUTTON,
            label = allLabel,
            hoverT = if (allEnabled) allT else 0f,
            fillNormal = if (allEnabled) UiTheme.EMERALD_FILL_SOFT else UiTheme.CARD_BG_SOFT,
            fillHover = if (allEnabled) UiTheme.EMERALD_FILL_HOVER else UiTheme.CARD_BG_SOFT,
            borderNormal = if (allEnabled) UiTheme.EMERALD_BORDER else UiTheme.PANEL_BORDER_SUBTLE,
            borderHover = if (allEnabled) UiTheme.EMERALD_ACCENT else UiTheme.PANEL_BORDER_SUBTLE,
            textNormal = if (allEnabled) UiTheme.EMERALD_TEXT else UiTheme.TEXT_DISABLED,
            textHover = if (allEnabled) UiTheme.TEXT_PRIMARY else UiTheme.TEXT_DISABLED,
            scale = 0.78f
        )
        if (allEnabled) {
            val snapshot = ignoredBindings.toList()
            clickRegions += ClickRegion(allBtnX, footerY, allBtnW, allBtnH) {
                onUnignoreAll(snapshot)
            }
        }

        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }
}
