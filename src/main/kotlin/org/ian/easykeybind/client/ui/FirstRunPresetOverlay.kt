package org.ian.easykeybind.client.ui

import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import org.ian.easykeybind.core.model.FirstRunPresetChoice
import org.ian.easykeybind.platform.KeybindPlatformBridge
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * First-run centered pill overlay shown on the first in-game key conflict when no preset
 * preference has been chosen yet. Lets the player apply the built-in Recommended Preset
 * (separated In-Game vs GUI contexts) or keep default settings, then resumes conflict resolution.
 */
class FirstRunPresetOverlay(
    private val bridge: KeybindPlatformBridge,
    private val keyLabel: String,
    private val conflictCount: Int,
    private val onDecision: (appliedRecommended: Boolean) -> Unit
) : Screen(Component.translatable("easykeybind.firstrun.title")) {

    private val frameTimer = ModernUiRenderer.FrameTimer()
    private val hoverAnimator = ModernUiRenderer.HoverAnimator()

    private var cardX = 0
    private var cardY = 0
    private var cardW = 0
    private var cardH = 0

    private var recBtnX = 0
    private var recBtnY = 0
    private var recBtnW = 0
    private var recBtnH = 24

    private var defBtnX = 0
    private var defBtnY = 0
    private var defBtnW = 0
    private var defBtnH = 24

    override fun isPauseScreen(): Boolean = false

    override fun init() {
        super.init()
        frameTimer.reset()
        val recComp = Component.translatable("easykeybind.firstrun.use_recommended").withStyle(ChatFormatting.BOLD)
        val defComp = Component.translatable("easykeybind.firstrun.keep_default")

        recBtnW = max(148, font.width(recComp) + 28)
        defBtnW = max(126, font.width(defComp) + 28)
        val buttonsRowW = recBtnW + 10 + defBtnW

        val titleW = font.width(title.copy().withStyle(ChatFormatting.BOLD))
        val subtitleComp = Component.translatable("easykeybind.firstrun.subtitle", keyLabel, conflictCount)
        cardW = max(buttonsRowW + 36, max(titleW + 44, 360)).coerceAtMost((width - 24).coerceAtLeast(250))

        val bodyLines = font.split(subtitleComp, cardW - 36)
        val bodyH = bodyLines.size * (font.lineHeight + 2)
        val stacked = buttonsRowW + 28 > cardW
        val buttonsBlockH = if (stacked) (recBtnH * 2 + 8) else recBtnH
        cardH = 54 + bodyH + buttonsBlockH + 16

        cardX = (width - cardW) / 2
        cardY = (height - cardH) / 2

        if (stacked) {
            recBtnW = cardW - 36
            defBtnW = cardW - 36
            recBtnX = cardX + 18
            recBtnY = cardY + 54 + bodyH
            defBtnX = cardX + 18
            defBtnY = recBtnY + recBtnH + 8
        } else {
            val totalW = recBtnW + 10 + defBtnW
            val startX = cardX + (cardW - totalW) / 2
            recBtnX = startX
            recBtnY = cardY + 54 + bodyH
            defBtnX = startX + recBtnW + 10
            defBtnY = recBtnY
        }
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        val dt = frameTimer.nextDeltaSeconds()
        guiGraphics.fill(0, 0, width, height, UiTheme.MODAL_SCRIM)

        // Floating dark-glass rounded card with soft drop shadow & subtle border
        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = cardX,
            y = cardY,
            w = cardW,
            h = cardH,
            radius = UiTheme.RADIUS_PANEL,
            fillColor = UiTheme.PANEL_BG_POPUP,
            borderColor = UiTheme.CYAN_BORDER,
            shadowSpread = 12f,
            shadowAlpha = 0.48f,
            topHighlight = true
        )

        // Rounded Pill Badge + Title
        val badgeText = "EASY KEYBIND"
        val badgeW = (font.width(badgeText) * 0.72f).roundToInt() + 16
        val badgeH = 13
        val badgeX = cardX + (cardW - badgeW) / 2
        val badgeY = cardY + 10
        ModernUiRenderer.drawPillBadge(
            guiGraphics = guiGraphics,
            font = font,
            text = badgeText,
            x = badgeX,
            y = badgeY,
            w = badgeW,
            h = badgeH,
            bgColor = UiTheme.TEAL_FILL_SOFT,
            borderColor = UiTheme.TEAL_BORDER,
            textColor = UiTheme.TEAL_TEXT,
            scale = 0.72f
        )

        val titleY = badgeY + 17
        guiGraphics.drawCenteredString(
            font,
            title.copy().withStyle(ChatFormatting.BOLD),
            cardX + cardW / 2,
            titleY,
            UiTheme.TEXT_PRIMARY
        )

        val subtitleComp = Component.translatable("easykeybind.firstrun.subtitle", keyLabel, conflictCount)
        val lines = font.split(subtitleComp, cardW - 36)
        var textY = titleY + font.lineHeight + 7
        for (line in lines) {
            val lineW = font.width(line)
            guiGraphics.drawString(font, line, cardX + (cardW - lineW) / 2, textY, UiTheme.TEXT_SECONDARY, false)
            textY += font.lineHeight + 2
        }

        // Button 1: Use Recommended Preset (Teal/Emerald emphasis with smooth Mth.lerp hover)
        val recHovered = mouseX in recBtnX until (recBtnX + recBtnW) && mouseY in recBtnY until (recBtnY + recBtnH)
        val recHoverT = hoverAnimator.step("rec", recHovered, dt)
        val recFill = ModernUiRenderer.lerpColor(recHoverT, UiTheme.TEAL_FILL_SOFT, UiTheme.TEAL_FILL_HOVER)
        val recBorder = ModernUiRenderer.lerpColor(recHoverT, UiTheme.TEAL_BORDER, UiTheme.TEAL_ACCENT)
        val recTextCol = ModernUiRenderer.lerpColor(recHoverT, UiTheme.TEAL_TEXT, UiTheme.TEXT_PRIMARY)

        ModernUiRenderer.drawRoundedRect(guiGraphics, recBtnX, recBtnY, recBtnW, recBtnH, UiTheme.RADIUS_BUTTON, recFill)
        ModernUiRenderer.drawRoundedOutline(guiGraphics, recBtnX, recBtnY, recBtnW, recBtnH, UiTheme.RADIUS_BUTTON, 1.0f, recBorder)
        val recComp = Component.translatable("easykeybind.firstrun.use_recommended").withStyle(ChatFormatting.BOLD)
        val recTextW = font.width(recComp).coerceAtLeast(1)
        val recScale = min(1.0f, (recBtnW - 18).coerceAtLeast(40) / recTextW.toFloat()).coerceAtLeast(0.68f)
        RadialRenderUtils.drawScaledCenteredComponent(
            guiGraphics = guiGraphics,
            font = font,
            component = recComp,
            centerX = recBtnX + recBtnW * 0.5f,
            centerY = recBtnY + recBtnH * 0.5f + 0.3f,
            scale = recScale,
            color = recTextCol,
            shadow = false
        )

        // Button 2: Keep Default Settings (Subtle secondary button with smooth Mth.lerp hover)
        val defHovered = mouseX in defBtnX until (defBtnX + defBtnW) && mouseY in defBtnY until (defBtnY + defBtnH)
        val defHoverT = hoverAnimator.step("def", defHovered, dt)
        val defFill = ModernUiRenderer.lerpColor(defHoverT, UiTheme.CARD_BG_SOFT, UiTheme.CARD_BG_HOVER)
        val defBorder = ModernUiRenderer.lerpColor(defHoverT, UiTheme.PANEL_BORDER, UiTheme.CARD_BORDER_HOVER)
        val defTextCol = ModernUiRenderer.lerpColor(defHoverT, UiTheme.TEXT_SECONDARY, UiTheme.TEXT_PRIMARY)

        ModernUiRenderer.drawRoundedRect(guiGraphics, defBtnX, defBtnY, defBtnW, defBtnH, UiTheme.RADIUS_BUTTON, defFill)
        ModernUiRenderer.drawRoundedOutline(guiGraphics, defBtnX, defBtnY, defBtnW, defBtnH, UiTheme.RADIUS_BUTTON, 1.0f, defBorder)
        val defComp = Component.translatable("easykeybind.firstrun.keep_default")
        val defTextW = font.width(defComp).coerceAtLeast(1)
        val defScale = min(1.0f, (defBtnW - 18).coerceAtLeast(40) / defTextW.toFloat()).coerceAtLeast(0.68f)
        RadialRenderUtils.drawScaledCenteredComponent(
            guiGraphics = guiGraphics,
            font = font,
            component = defComp,
            centerX = defBtnX + defBtnW * 0.5f,
            centerY = defBtnY + defBtnH * 0.5f + 0.3f,
            scale = defScale,
            color = defTextCol,
            shadow = false
        )
    }

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (button != 0) return super.mouseClicked(mouseX, mouseY, button)
        val mx = mouseX.toInt()
        val my = mouseY.toInt()

        if (mx in recBtnX until (recBtnX + recBtnW) && my in recBtnY until (recBtnY + recBtnH)) {
            bridge.applyRecommendedPreset()
            Minecraft.getInstance().setScreen(null)
            onDecision(true)
            return true
        }
        if (mx in defBtnX until (defBtnX + defBtnW) && my in defBtnY until (defBtnY + defBtnH)) {
            bridge.setSelectedPresetProfile(FirstRunPresetChoice.DEFAULT)
            Minecraft.getInstance().setScreen(null)
            onDecision(false)
            return true
        }
        return super.mouseClicked(mouseX, mouseY, button)
    }

    override fun onClose() {
        bridge.setSelectedPresetProfile(FirstRunPresetChoice.DEFAULT)
        Minecraft.getInstance().setScreen(null)
        onDecision(false)
    }
}
