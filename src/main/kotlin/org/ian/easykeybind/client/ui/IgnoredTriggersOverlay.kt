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

    private var ignoredBindings: MutableList<KeyBindingSnapshot> = initialIgnoredBindings.toMutableList()
    private val clickRegions = mutableListOf<ClickRegion>()

    private val panelWidth = min(310, (screenWidth - 20).coerceAtLeast(210))
    private var panelHeight = 140
    private var panelX = 0
    private var panelY = 0
    private var listTop = 0
    private var listBottom = 0
    private var scrollOffset = 0
    private var maxScroll = 0

    init {
        recomputeBounds()
    }

    fun updateBindings(latestIgnored: List<KeyBindingSnapshot>) {
        ignoredBindings = latestIgnored.toMutableList()
        recomputeBounds()
    }

    private fun recomputeBounds() {
        val headerH = 26
        val footerH = 26
        val rowH = 30
        val rowGap = 4
        val contentH = if (ignoredBindings.isEmpty()) 36 else ignoredBindings.size * (rowH + rowGap) - rowGap
        val desiredH = headerH + 8 + contentH + 8 + footerH
        val maxH = (screenHeight - 24).coerceAtLeast(110)
        panelHeight = min(desiredH, maxH)
        panelX = (screenWidth - panelWidth) / 2
        panelY = (screenHeight - panelHeight) / 2
        listTop = panelY + headerH + 4
        listBottom = panelY + panelHeight - footerH - 4
        val viewH = (listBottom - listTop).coerceAtLeast(1)
        maxScroll = (contentH - viewH).coerceAtLeast(0)
        scrollOffset = scrollOffset.coerceIn(0, maxScroll)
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
        if (maxScroll <= 0) return false
        val delta = (-scrollY * 18).roundToInt()
        scrollOffset = (scrollOffset + delta).coerceIn(0, maxScroll)
        return true
    }

    fun render(guiGraphics: GuiGraphics, font: Font, mouseX: Int, mouseY: Int) {
        clickRegions.clear()

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 400f)

        RadialRenderUtils.drawSoftCard(
            guiGraphics = guiGraphics,
            x = panelX,
            y = panelY,
            width = panelWidth,
            height = panelHeight,
            fillColor = 0xF50E1522.toInt(),
            borderColor = 0xFF38BDF8.toInt()
        )

        // Header
        val title = Component.translatable(
            "easykeybind.ignored_panel.title",
            key.displayLabel,
            ignoredBindings.size
        ).string
        guiGraphics.drawString(
            font,
            Component.literal(RadialRenderUtils.ellipsize(font, title, panelWidth - 34)).withStyle(ChatFormatting.BOLD),
            panelX + 9,
            panelY + 8,
            0xFFF8FAFC.toInt(),
            true
        )

        // Close button
        val closeSize = 14
        val closeX = panelX + panelWidth - closeSize - 6
        val closeY = panelY + 6
        val closeHover = mouseX >= closeX && mouseX <= closeX + closeSize &&
            mouseY >= closeY && mouseY <= closeY + closeSize
        RadialRenderUtils.drawPanel(
            guiGraphics,
            closeX,
            closeY,
            closeSize,
            closeSize,
            if (closeHover) 0xCC991B1B.toInt() else 0xAA1E293B.toInt(),
            if (closeHover) 0xFFF87171.toInt() else 0xFF475569.toInt()
        )
        RadialRenderUtils.drawScaledCenteredText(
            guiGraphics,
            font,
            "×",
            closeX + closeSize * 0.5f,
            closeY + closeSize * 0.5f,
            0.85f,
            0xFFFFFFFF.toInt(),
            false
        )
        clickRegions += ClickRegion(closeX, closeY, closeSize, closeSize, onClose)

        guiGraphics.fill(panelX + 6, panelY + 24, panelX + panelWidth - 6, panelY + 25, 0xFF283244.toInt())

        // Scrollable list
        val rowH = 30
        val rowGap = 4
        val innerX = panelX + 8
        val innerW = panelWidth - 16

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
                0xFF94A3B8.toInt(),
                false
            )
        } else {
            var y = listTop - scrollOffset
            for (b in ignoredBindings) {
                if (y + rowH >= listTop && y <= listBottom) {
                    RadialRenderUtils.drawPanel(
                        guiGraphics,
                        innerX,
                        y,
                        innerW,
                        rowH,
                        0xCC151E30.toInt(),
                        0xFF2A384E.toInt()
                    )

                    val icon = ModIconCache.getIcon(b.modId)
                    RadialRenderUtils.drawInscribedModIcon(guiGraphics, icon, innerX + 12, y + rowH / 2, 16, 16, 1.0f)

                    val btnLabel = Component.translatable("easykeybind.ignored_panel.unignore").string
                    val btnW = (font.width(btnLabel) * 0.78f).roundToInt().coerceIn(66, 108) + 10
                    val btnH = 16
                    val btnX = innerX + innerW - btnW - 5
                    val btnY = y + (rowH - btnH) / 2

                    val textW = (btnX - (innerX + 24) - 6).coerceAtLeast(50)
                    val actionLabel = RadialRenderUtils.ellipsize(
                        font,
                        Component.translatable(b.id).string,
                        textW
                    )
                    guiGraphics.drawString(font, actionLabel, innerX + 24, y + 5, 0xFFF1F5F9.toInt(), false)

                    val subLabel = RadialRenderUtils.ellipsize(
                        font,
                        "${b.modDisplayName} • ${b.modifier.formatWithKey(b.key.displayLabel)}",
                        (textW / 0.75f).toInt()
                    )
                    guiGraphics.pose().pushPose()
                    guiGraphics.pose().translate((innerX + 24).toFloat(), (y + 16).toFloat(), 0f)
                    guiGraphics.pose().scale(0.75f, 0.75f, 1f)
                    guiGraphics.drawString(font, subLabel, 0, 0, 0xFF94A3B8.toInt(), false)
                    guiGraphics.pose().popPose()

                    val btnHover = mouseX >= btnX && mouseX <= btnX + btnW &&
                        mouseY >= btnY && mouseY <= btnY + btnH &&
                        mouseY in listTop..listBottom
                    RadialRenderUtils.drawPanel(
                        guiGraphics,
                        btnX,
                        btnY,
                        btnW,
                        btnH,
                        if (btnHover) 0xFF0284C7.toInt() else 0xFF0F3B5C.toInt(),
                        if (btnHover) 0xFF7DD3FC.toInt() else 0xFF38BDF8.toInt()
                    )
                    RadialRenderUtils.drawScaledCenteredText(
                        guiGraphics,
                        font,
                        btnLabel,
                        btnX + btnW * 0.5f,
                        btnY + btnH * 0.5f,
                        0.76f,
                        0xFFFFFFFF.toInt(),
                        false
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
        guiGraphics.disableScissor()

        // Footer: "Designorar Todos desta Tecla"
        val footerY = panelY + panelHeight - 22
        val allEnabled = ignoredBindings.isNotEmpty()
        val allLabel = Component.translatable("easykeybind.ignored_panel.unignore_all").string
        val allBtnX = panelX + 8
        val allBtnW = panelWidth - 16
        val allBtnH = 16
        val allHover = allEnabled && mouseX >= allBtnX && mouseX <= allBtnX + allBtnW &&
            mouseY >= footerY && mouseY <= footerY + allBtnH

        RadialRenderUtils.drawPanel(
            guiGraphics,
            allBtnX,
            footerY,
            allBtnW,
            allBtnH,
            when {
                !allEnabled -> 0xAA1E293B.toInt()
                allHover -> 0xFF047857.toInt()
                else -> 0xFF065F46.toInt()
            },
            when {
                !allEnabled -> 0xFF334155.toInt()
                allHover -> 0xFF6EE7B7.toInt()
                else -> 0xFF10B981.toInt()
            }
        )
        RadialRenderUtils.drawScaledCenteredText(
            guiGraphics,
            font,
            allLabel,
            allBtnX + allBtnW * 0.5f,
            footerY + allBtnH * 0.5f,
            0.80f,
            if (allEnabled) 0xFFECFDF5.toInt() else 0xFF64748B.toInt(),
            false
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
