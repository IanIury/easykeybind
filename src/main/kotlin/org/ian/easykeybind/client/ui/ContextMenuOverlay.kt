package org.ian.easykeybind.client.ui

import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component
import org.ian.easykeybind.core.config.KeybindConfigStore
import org.ian.easykeybind.core.conflict.QuickBindPlanner
import org.ian.easykeybind.core.keyboard.KeyboardLayout
import org.ian.easykeybind.core.model.ContextMenuActionType
import org.ian.easykeybind.core.model.ContextMenuState
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.core.model.KeyModifierType
import org.ian.easykeybind.platform.ModIconCache
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Floating right-click context menu displayed next to a radial slice
 * with compact dynamic sizing, grouped dividers, mini-keycap header, screen clamping, and Z-index 400f elevation.
 */
class ContextMenuOverlay(
    state: ContextMenuState,
    allBindings: List<KeyBindingSnapshot>,
    screenWidth: Int,
    screenHeight: Int,
    ignoredCountForKey: Int = allBindings.count {
        !state.slice.binding.key.isUnknown &&
            it.key.type == state.slice.binding.key.type &&
            it.key.value == state.slice.binding.key.value &&
            it.isIgnored
    },
    maxBottomY: Int = screenHeight - 24,
    font: Font = Minecraft.getInstance().font
) {
    private enum class MenuTone {
        STANDARD,
        PRIORITY,
        MODIFIER,
        DANGER
    }

    private data class RowItem(
        val action: ContextMenuActionType,
        val label: String,
        val badge: String? = null,
        val enabled: Boolean = true,
        val tone: MenuTone = MenuTone.STANDARD,
        val y: Int,
        val height: Int
    )

    val binding: KeyBindingSnapshot = state.slice.binding
    val quickPlan = QuickBindPlanner.findQuickAssignment(
        target = binding,
        allBindings = allBindings,
        availableInputIds = KeyboardKeyInfoResolver.getAvailableLayoutInputIds()
    )

    val panelWidth: Int
    val panelHeight: Int
    val panelX: Int
    val panelY: Int

    private val headerHeight = 30
    private val padX = 8
    private val keycapText: String
    private val rows = mutableListOf<RowItem>()
    private val dividerYs = mutableListOf<Int>()

    init {
        val itemHeight = 17
        val padTop = 4
        val padBottom = 5
        val dividerGap = 7
        val badgeScale = 0.72f
        val capScale = 0.80f

        val isIgnored = binding.isIgnored
        val isChord = binding.hasCustomModifier || binding.modifier != KeyModifierType.NONE

        val rawKeyPart = when {
            binding.key.isUnknown -> Component.translatable("easykeybind.key.none").string
            binding.key.type == KeyInputType.MOUSE ->
                KeyboardKeyInfoResolver.compactMouseLabel(binding.key.value, binding.key.displayLabel)
            else -> binding.key.displayLabel.ifBlank { "?" }
        }
        keycapText = if (binding.key.isUnknown) rawKeyPart else binding.formatCombo(rawKeyPart)

        val quickBadge = quickPlan?.let { plan ->
            val keyLabel = KeyboardLayout.allKeys.firstOrNull {
                it.inputType == plan.key.type && it.glfwCode == plan.key.value
            }?.let {
                KeyboardKeyInfoResolver.resolve(it).keycapLabel
            } ?: plan.key.displayLabel
            plan.modifier.formatWithKey(keyLabel)
        }

        // Group 1: Priority / Quick Rebind
        val group1 = listOf(
            RowItem(
                action = ContextMenuActionType.SET_EXCLUSIVE,
                label = Component.translatable("easykeybind.context.set_exclusive").string,
                badge = null,
                enabled = true,
                tone = MenuTone.PRIORITY,
                y = 0,
                height = itemHeight
            ),
            RowItem(
                action = ContextMenuActionType.QUICK_ASSIGN,
                label = Component.translatable("easykeybind.context.quick_assign").string,
                badge = quickBadge ?: Component.translatable("easykeybind.context.none_free").string,
                enabled = quickPlan != null,
                tone = if (quickPlan != null) MenuTone.MODIFIER else MenuTone.STANDARD,
                y = 0,
                height = itemHeight
            )
        )

        // Group 2: Key Editing
        val group2 = listOf(
            RowItem(
                action = ContextMenuActionType.OPEN_VIRTUAL_KEYBOARD,
                label = Component.translatable("easykeybind.context.change_key").string,
                badge = null,
                enabled = true,
                tone = MenuTone.STANDARD,
                y = 0,
                height = itemHeight
            ),
            RowItem(
                action = ContextMenuActionType.RESTORE_DEFAULT,
                label = Component.translatable("easykeybind.context.restore_default").string,
                badge = null,
                enabled = true,
                tone = MenuTone.STANDARD,
                y = 0,
                height = itemHeight
            )
        )

        // Group 3: Filter / Ignored
        val group3 = listOf(
            RowItem(
                action = ContextMenuActionType.TOGGLE_IGNORE,
                label = Component.translatable(
                    if (isIgnored) "easykeybind.context.unignore" else "easykeybind.context.ignore"
                ).string,
                badge = null,
                enabled = binding.id != KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID,
                tone = if (isIgnored) MenuTone.PRIORITY else MenuTone.DANGER,
                y = 0,
                height = itemHeight
            ),
            RowItem(
                action = ContextMenuActionType.OPEN_IGNORED_TRIGGERS,
                label = Component.translatable("easykeybind.context.ignored_triggers_for_key").string,
                badge = "$ignoredCountForKey",
                enabled = ignoredCountForKey > 0,
                tone = MenuTone.STANDARD,
                y = 0,
                height = itemHeight
            )
        )

        // Group 4: Destructive Action (Always Last)
        val group4 = listOf(
            RowItem(
                action = ContextMenuActionType.UNBIND,
                label = Component.translatable(
                    if (isChord) "easykeybind.context.unbind_chord" else "easykeybind.context.unbind"
                ).string,
                badge = null,
                enabled = true,
                tone = MenuTone.DANGER,
                y = 0,
                height = itemHeight
            )
        )

        val groups = listOf(group1, group2, group3, group4)

        val actionTitleStr = Component.translatable(binding.id).string
        val capW = max(18, (font.width(keycapText) * capScale).roundToInt() + 10)
        val headerTitleW = max(font.width(actionTitleStr), (font.width(binding.modDisplayName) * 0.78f).roundToInt())
        val headerNeededW = padX + 16 + 6 + headerTitleW + 10 + capW + padX

        val maxRowNeededW = groups.flatten().maxOf { item ->
            val pillReserve = item.badge?.let { badge ->
                val pillW = max(16, (font.width(badge) * badgeScale).roundToInt() + 10)
                10 + pillW
            } ?: 0
            padX * 2 + font.width(item.label) + pillReserve
        }

        val maxAllowedW = min(296, (screenWidth - 12).coerceAtLeast(140))
        panelWidth = max(maxRowNeededW, min(headerNeededW, 248)).coerceIn(min(156, maxAllowedW), maxAllowedW)

        val totalRows = groups.sumOf { it.size }
        val dividerCount = groups.size - 1
        panelHeight = headerHeight + padTop + (totalRows * itemHeight) + (dividerCount * dividerGap) + padBottom

        panelX = (state.anchorX + 10).coerceIn(6, (screenWidth - panelWidth - 6).coerceAtLeast(6))
        val clampedMaxBottom = maxBottomY.coerceIn(panelHeight + 6, (screenHeight - 6).coerceAtLeast(panelHeight + 6))
        panelY = (state.anchorY - 14).coerceIn(6, (clampedMaxBottom - panelHeight).coerceAtLeast(6))

        var curY = panelY + headerHeight + padTop
        groups.forEachIndexed { idx, group ->
            if (idx > 0) {
                dividerYs += curY + (dividerGap / 2)
                curY += dividerGap
            }
            for (item in group) {
                rows += item.copy(y = curY, height = itemHeight)
                curY += itemHeight
            }
        }
    }

    fun isMouseOver(mouseX: Double, mouseY: Double): Boolean {
        return mouseX >= panelX && mouseX <= panelX + panelWidth &&
            mouseY >= panelY && mouseY <= panelY + panelHeight
    }

    fun handleClick(mouseX: Double, mouseY: Double, button: Int): ContextMenuActionType? {
        if (button != 0) return null
        for (row in rows) {
            if (mouseX >= panelX + 4 && mouseX <= panelX + panelWidth - 4 &&
                mouseY >= row.y && mouseY < row.y + row.height
            ) {
                return if (row.enabled) row.action else null
            }
        }
        return null
    }

    fun render(guiGraphics: GuiGraphics, font: Font, mouseX: Int, mouseY: Int) {
        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0.0f, 0.0f, 400.0f)

        val x = panelX
        val y = panelY
        val w = panelWidth
        val h = panelHeight

        // Layered external drop shadow so the radial wheel never bleeds through behind the menu
        guiGraphics.fill(x + 3, y + 4, x + w + 4, y + h + 5, 0x48000000)
        guiGraphics.fill(x + 5, y + 6, x + w + 6, y + h + 7, 0x2A000000)
        guiGraphics.fill(x + 7, y + 8, x + w + 8, y + h + 9, 0x14000000)

        // Nearly-opaque dark surface (0xF50B111E) with subtle blue border (0xFF2B4C7E)
        RadialRenderUtils.drawSoftCard(
            guiGraphics = guiGraphics,
            x = x,
            y = y,
            width = w,
            height = h,
            fillColor = 0xF50B111E.toInt(),
            borderColor = 0xFF2B4C7E.toInt()
        )

        // Header: Mod icon + action/mod text on left, chamfered mini-keycap on right
        val capScale = 0.80f
        val maxCapW = (w * 0.36f).roundToInt().coerceIn(22, 90)
        val capLabel = RadialRenderUtils.ellipsize(font, keycapText, ((maxCapW - 8) / capScale).toInt().coerceAtLeast(8))
        val capW = max(18, (font.width(capLabel) * capScale).roundToInt() + 10).coerceAtMost(maxCapW)
        val capH = 14
        val capX = x + w - padX - capW
        val capY = y + (headerHeight - capH) / 2

        val iconSize = 16
        RadialRenderUtils.drawInscribedModIcon(
            guiGraphics = guiGraphics,
            icon = ModIconCache.getIcon(binding.modId),
            centerX = x + padX + iconSize / 2,
            centerY = y + headerHeight / 2,
            maxBoxW = iconSize,
            maxBoxH = iconSize,
            alpha = 1.0f
        )

        val textLeft = x + padX + iconSize + 6
        val maxTextW = (capX - 8 - textLeft).coerceAtLeast(30)
        val actionTitle = RadialRenderUtils.ellipsize(font, Component.translatable(binding.id).string, maxTextW)
        guiGraphics.drawString(font, actionTitle, textLeft, y + 5, 0xFFF8FAFC.toInt(), true)

        val subTitle = RadialRenderUtils.ellipsize(font, binding.modDisplayName, (maxTextW / 0.78f).toInt().coerceAtLeast(24))
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(textLeft.toFloat(), (y + 16).toFloat(), 0f)
        guiGraphics.pose().scale(0.78f, 0.78f, 1f)
        guiGraphics.drawString(font, subTitle, 0, 0, 0xFF94A3B8.toInt(), false)
        guiGraphics.pose().popPose()

        // Chamfered mini-keycap badge on the right
        guiGraphics.fill(capX + 1, capY, capX + capW - 1, capY + capH, 0xFF0A101C.toInt())
        guiGraphics.fill(capX, capY + 1, capX + capW, capY + capH - 1, 0xFF0A101C.toInt())
        guiGraphics.fill(capX + 1, capY + 1, capX + capW - 1, capY + capH - 2, 0xFF152238.toInt())
        guiGraphics.fill(capX + 2, capY + 1, capX + capW - 2, capY + 2, 0x44FFFFFF)
        guiGraphics.fill(capX + 1, capY, capX + capW - 1, capY + 1, 0xFF3B6199.toInt())
        guiGraphics.fill(capX + 1, capY + capH - 1, capX + capW - 1, capY + capH, 0xFF28426B.toInt())
        guiGraphics.fill(capX, capY + 1, capX + 1, capY + capH - 1, 0xFF3B6199.toInt())
        guiGraphics.fill(capX + capW - 1, capY + 1, capX + capW, capY + capH - 1, 0xFF3B6199.toInt())

        RadialRenderUtils.drawScaledCenteredComponent(
            guiGraphics = guiGraphics,
            font = font,
            component = Component.literal(capLabel).withStyle(ChatFormatting.BOLD),
            centerX = capX + capW * 0.5f,
            centerY = capY + capH * 0.5f - 0.5f,
            scale = capScale,
            color = 0xFFF8FAFC.toInt(),
            shadow = false
        )

        // Header bottom divider + logical group dividers (0x33FFFFFF)
        guiGraphics.fill(x + 6, y + headerHeight - 1, x + w - 6, y + headerHeight, 0x33FFFFFF)
        for (divY in dividerYs) {
            guiGraphics.fill(x + padX, divY, x + w - padX, divY + 1, 0x33FFFFFF)
        }

        // Action rows
        val badgeScale = 0.72f
        val pillH = 11
        for (row in rows) {
            val hovered = mouseX >= x + 4 && mouseX <= x + w - 4 &&
                mouseY >= row.y && mouseY < row.y + row.height

            if (hovered && row.enabled) {
                val (hoverFill, hoverBorder, barColor) = when (row.tone) {
                    MenuTone.PRIORITY -> Triple(0x345CE1E6, 0x665CE1E6.toInt(), 0xFF5CE1E6.toInt())
                    MenuTone.MODIFIER -> Triple(0x34A855F7, 0x66C49BFF.toInt(), 0xFFC49BFF.toInt())
                    MenuTone.DANGER -> Triple(0x34EF4444, 0x66FF6B6B.toInt(), 0xFFFF6B6B.toInt())
                    MenuTone.STANDARD -> Triple(0x3438BDF8, 0x6660A5FA.toInt(), 0xFF38BDF8.toInt())
                }
                val rx = x + 4
                val ry = row.y
                val rw = w - 8
                val rh = row.height - 1
                guiGraphics.fill(rx, ry, rx + rw, ry + rh, hoverFill)
                guiGraphics.renderOutline(rx, ry, rw, rh, hoverBorder)
                guiGraphics.fill(rx, ry + 1, rx + 2, ry + rh - 1, barColor)
            }

            val textColor = when {
                !row.enabled -> 0xFF5A6577.toInt()
                row.tone == MenuTone.PRIORITY -> if (hovered) 0xFF9BF3F6.toInt() else 0xFF5CE1E6.toInt()
                row.tone == MenuTone.MODIFIER -> if (hovered) 0xFFDEC7FF.toInt() else 0xFFC49BFF.toInt()
                row.tone == MenuTone.DANGER -> if (hovered) 0xFFFF9494.toInt() else 0xFFFF6B6B.toInt()
                else -> if (hovered) 0xFFFFFFFF.toInt() else 0xFFE6EDF3.toInt()
            }

            val pillW = row.badge?.let { max(16, (font.width(it) * badgeScale).roundToInt() + 10) }
            val badgeReserve = pillW?.let { it + 10 } ?: 0
            val maxLabelW = (w - padX * 2 - badgeReserve).coerceAtLeast(24)
            val clippedLabel = RadialRenderUtils.ellipsize(font, row.label, maxLabelW)
            val textY = row.y + (row.height - font.lineHeight) / 2
            guiGraphics.drawString(font, clippedLabel, x + padX, textY, textColor, hovered && row.enabled)

            if (row.badge != null && pillW != null) {
                val pillX = x + w - padX - pillW
                val pillY = row.y + (row.height - pillH) / 2
                val (pillFill, pillBorder, pillTxt) = when {
                    !row.enabled -> Triple(0xFF0E1524.toInt(), 0xFF233044.toInt(), 0xFF5A6577.toInt())
                    row.tone == MenuTone.PRIORITY -> Triple(0xCC0D232A.toInt(), 0x885CE1E6.toInt(), 0xFF9BF3F6.toInt())
                    row.tone == MenuTone.MODIFIER -> Triple(0xCC1E1433.toInt(), 0x88C49BFF.toInt(), 0xFFDCC2FF.toInt())
                    row.tone == MenuTone.DANGER -> Triple(0xCC2C1116.toInt(), 0x88FF6B6B.toInt(), 0xFFFF9494.toInt())
                    else -> Triple(0xCC0F192B.toInt(), 0x883B6199.toInt(), 0xFFBAE6FD.toInt())
                }
                // Chamfered dark mini-pill badge
                guiGraphics.fill(pillX + 1, pillY, pillX + pillW - 1, pillY + pillH, pillFill)
                guiGraphics.fill(pillX, pillY + 1, pillX + pillW, pillY + pillH - 1, pillFill)
                guiGraphics.fill(pillX + 1, pillY, pillX + pillW - 1, pillY + 1, pillBorder)
                guiGraphics.fill(pillX + 1, pillY + pillH - 1, pillX + pillW - 1, pillY + pillH, pillBorder)
                guiGraphics.fill(pillX, pillY + 1, pillX + 1, pillY + pillH - 1, pillBorder)
                guiGraphics.fill(pillX + pillW - 1, pillY + 1, pillX + pillW, pillY + pillH - 1, pillBorder)

                RadialRenderUtils.drawScaledCenteredText(
                    guiGraphics = guiGraphics,
                    font = font,
                    text = row.badge,
                    centerX = pillX + pillW * 0.5f,
                    centerY = pillY + pillH * 0.5f + 0.5f,
                    scale = badgeScale,
                    color = pillTxt,
                    shadow = false
                )
            }
        }

        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }
}
