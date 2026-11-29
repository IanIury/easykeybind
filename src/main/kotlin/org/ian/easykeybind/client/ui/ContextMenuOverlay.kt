package org.ian.easykeybind.client.ui

import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component
import org.ian.easykeybind.core.config.KeybindConfigStore
import org.ian.easykeybind.core.conflict.QuickBindPlanner
import org.ian.easykeybind.core.keyboard.KeyboardLayout
import org.ian.easykeybind.core.model.ContextMenuActionType
import org.ian.easykeybind.core.model.ContextMenuState
import org.ian.easykeybind.core.model.KeyBindingSnapshot

/**
 * Floating right-click context menu displayed next to a radial slice
 * with dynamic height calculation, screen boundary clamping, and Z-index 400f elevation.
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
    }
) {
    private data class RowItem(
        val action: ContextMenuActionType,
        val label: String,
        val badge: String? = null,
        val enabled: Boolean = true,
        val isAccent: Boolean = false,
        val isDanger: Boolean = false,
        val y: Int,
        val height: Int
    )

    val binding: KeyBindingSnapshot = state.slice.binding
    val quickPlan = QuickBindPlanner.findQuickAssignment(
        target = binding,
        allBindings = allBindings,
        availableInputIds = KeyboardKeyInfoResolver.getAvailableLayoutInputIds()
    )

    val panelWidth = 198
    val panelHeight: Int
    val panelX: Int
    val panelY: Int

    private val rows = mutableListOf<RowItem>()

    init {
        val headerHeight = 29
        val itemHeight = 18
        val paddingVertical = 6
        val dividerGap = 4

        val isIgnored = binding.isIgnored
        val itemCount = 7
        panelHeight = headerHeight + dividerGap + (itemCount * itemHeight) + (paddingVertical * 2)
        panelX = (state.anchorX + 10).coerceIn(6, (screenWidth - panelWidth - 6).coerceAtLeast(6))
        panelY = (state.anchorY - 14).coerceIn(6, (screenHeight - panelHeight - 6).coerceAtLeast(6))

        var curY = panelY + headerHeight + dividerGap + paddingVertical

        fun addRow(
            action: ContextMenuActionType,
            label: String,
            badge: String? = null,
            enabled: Boolean = true,
            isAccent: Boolean = false,
            isDanger: Boolean = false
        ) {
            rows += RowItem(action, label, badge, enabled, isAccent, isDanger, curY, itemHeight)
            curY += itemHeight
        }

        addRow(
            action = ContextMenuActionType.SET_EXCLUSIVE,
            label = Component.translatable("easykeybind.context.set_exclusive").string,
            isAccent = true
        )

        val quickBadge = quickPlan?.let { plan ->
            val keyLabel = KeyboardLayout.allKeys.firstOrNull {
                it.inputType == plan.key.type && it.glfwCode == plan.key.value
            }?.let {
                KeyboardKeyInfoResolver.resolve(it).keycapLabel
            } ?: plan.key.displayLabel
            plan.modifier.formatWithKey(keyLabel)
        }
        addRow(
            action = ContextMenuActionType.QUICK_ASSIGN,
            label = Component.translatable("easykeybind.context.quick_assign").string,
            badge = quickBadge ?: Component.translatable("easykeybind.context.none_free").string,
            enabled = quickPlan != null,
            isAccent = quickPlan != null
        )

        addRow(
            action = ContextMenuActionType.OPEN_VIRTUAL_KEYBOARD,
            label = Component.translatable("easykeybind.context.change_key").string
        )

        addRow(
            action = ContextMenuActionType.RESTORE_DEFAULT,
            label = Component.translatable("easykeybind.context.restore_default").string,
            isAccent = !binding.isDefault
        )

        addRow(
            action = ContextMenuActionType.UNBIND,
            label = Component.translatable("easykeybind.context.unbind").string,
            isDanger = true
        )

        addRow(
            action = ContextMenuActionType.TOGGLE_IGNORE,
            label = Component.translatable(
                if (isIgnored) "easykeybind.context.unignore" else "easykeybind.context.ignore"
            ).string,
            enabled = binding.id != KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID
        )

        addRow(
            action = ContextMenuActionType.OPEN_IGNORED_TRIGGERS,
            label = Component.translatable("easykeybind.context.ignored_triggers_for_key", ignoredCountForKey).string,
            badge = if (ignoredCountForKey > 0) "$ignoredCountForKey" else "0",
            enabled = ignoredCountForKey > 0,
            isAccent = ignoredCountForKey > 0
        )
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

        RadialRenderUtils.drawSoftCard(
            guiGraphics = guiGraphics,
            x = panelX,
            y = panelY,
            width = panelWidth,
            height = panelHeight,
            fillColor = 0xF2101520.toInt(),
            borderColor = 0xFF38BDF8.toInt()
        )

        // Header
        val actionTitle = RadialRenderUtils.ellipsize(
            font,
            Component.translatable(binding.id).string,
            panelWidth - 14
        )
        guiGraphics.drawString(font, actionTitle, panelX + 7, panelY + 6, 0xFFF8FAFC.toInt(), true)

        val subTitle = RadialRenderUtils.ellipsize(
            font,
            "${binding.modDisplayName} • ${binding.formatCombo()}",
            panelWidth - 14
        )
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate((panelX + 7).toFloat(), (panelY + 17).toFloat(), 0f)
        guiGraphics.pose().scale(0.8f, 0.8f, 1f)
        guiGraphics.drawString(font, subTitle, 0, 0, 0xFF94A3B8.toInt(), false)
        guiGraphics.pose().popPose()

        guiGraphics.fill(panelX + 5, panelY + 28, panelX + panelWidth - 5, panelY + 29, 0xFF283244.toInt())

        // Action rows
        for (row in rows) {
            val hovered = mouseX >= panelX + 4 && mouseX <= panelX + panelWidth - 4 &&
                mouseY >= row.y && mouseY < row.y + row.height
            if (hovered && row.enabled) {
                val hoverColor = if (row.isDanger) 0x60EF4444 else 0x6038BDF8
                guiGraphics.fill(panelX + 4, row.y, panelX + panelWidth - 4, row.y + row.height - 1, hoverColor)
            }

            val textColor = when {
                !row.enabled -> 0xFF64748B.toInt()
                row.isDanger -> if (hovered) 0xFFFCA5A5.toInt() else 0xFFF87171.toInt()
                row.isAccent -> if (hovered) 0xFF7DD3FC.toInt() else 0xFF38BDF8.toInt()
                else -> if (hovered) 0xFFFFFFFF.toInt() else 0xFFE2E8F0.toInt()
            }

            val badgeReserve = row.badge?.let { (font.width(it) + 14).coerceAtLeast(32) } ?: 16
            val maxLabelW = panelWidth - badgeReserve - 10
            val clippedLabel = RadialRenderUtils.ellipsize(font, row.label, maxLabelW)
            guiGraphics.drawString(font, clippedLabel, panelX + 8, row.y + 5, textColor, false)

            if (row.badge != null) {
                val badgeColor = if (row.enabled) 0xFF34D399.toInt() else 0xFFF87171.toInt()
                val bw = font.width(row.badge)
                guiGraphics.drawString(font, row.badge, panelX + panelWidth - bw - 8, row.y + 5, badgeColor, false)
            }
        }

        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }
}
