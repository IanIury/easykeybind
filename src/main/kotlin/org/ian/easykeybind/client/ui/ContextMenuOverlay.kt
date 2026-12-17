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
import org.ian.easykeybind.core.model.ContextOverrideMode
import org.ian.easykeybind.core.model.IgnoreExecutionTiming
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.core.model.KeyModifierType
import org.ian.easykeybind.core.model.RadialSlice
import org.ian.easykeybind.core.model.SmartRuleCondition
import org.ian.easykeybind.platform.ModIconCache
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

sealed class ContextMenuClickResult {
    data class Basic(
        val action: ContextMenuActionType,
        val binding: KeyBindingSnapshot
    ) : ContextMenuClickResult()

    data class IgnoreWithTiming(
        val binding: KeyBindingSnapshot,
        val timing: IgnoreExecutionTiming,
        val applyIgnore: Boolean
    ) : ContextMenuClickResult()

    data class SetContextOverride(
        val binding: KeyBindingSnapshot,
        val mode: ContextOverrideMode
    ) : ContextMenuClickResult()

    data class OpenSmartRuleForTarget(
        val ruleKey: String,
        val binding: KeyBindingSnapshot,
        val isGroupTarget: Boolean,
        val groupSlice: RadialSlice
    ) : ContextMenuClickResult()
}

/**
 * Floating right-click context menu displayed next to a radial slice
 * with compact dynamic sizing, grouped dividers, mini-keycap header,
 * compact opaque submenus (Ignore Timing / Conflict Context / Smart Rule Target), hover description tooltips,
 * screen clamping, and Z-index 400f/410f/420f elevation.
 */
class ContextMenuOverlay(
    state: ContextMenuState,
    allBindings: List<KeyBindingSnapshot>,
    private val screenWidth: Int,
    private val screenHeight: Int,
    ignoredCountForKey: Int = allBindings.count {
        !state.slice.binding.key.isUnknown &&
            it.key.type == state.slice.binding.key.type &&
            it.key.value == state.slice.binding.key.value &&
            it.isIgnored
    },
    maxBottomY: Int = screenHeight - 24,
    private val canGroupInRadial: Boolean = false,
    private val font: Font = Minecraft.getInstance().font,
    private val smartRulesSnapshot: Map<String, SmartRuleCondition> = emptyMap()
) {
    private enum class MenuTone {
        STANDARD,
        PRIORITY,
        MODIFIER,
        DANGER
    }

    private enum class SubmenuKind {
        IGNORE_TIMING,
        CONTEXT_OVERRIDE,
        SMART_RULE_TARGET
    }

    private data class RowItem(
        val action: ContextMenuActionType,
        val label: String,
        val description: String,
        val badge: String? = null,
        val enabled: Boolean = true,
        val tone: MenuTone = MenuTone.STANDARD,
        val submenuKind: SubmenuKind? = null,
        val y: Int,
        val height: Int
    )

    private data class SubmenuLayout(
        val kind: SubmenuKind,
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val items: List<SubmenuEntry>
    ) {
        fun contains(mx: Double, my: Double): Boolean =
            mx >= x && mx <= x + width && my >= y && my <= y + height
    }

    private data class SubmenuEntry(
        val label: String,
        val selected: Boolean,
        val enabled: Boolean = true,
        val badge: String? = null,
        val description: String = "",
        val timing: IgnoreExecutionTiming? = null,
        val contextMode: ContextOverrideMode? = null,
        val isDivider: Boolean = false,
        val isGroupTarget: Boolean = false,
        val smartRuleKey: String? = null,
        val smartTargetBinding: KeyBindingSnapshot? = null,
        val y: Int,
        val height: Int
    )

    val slice: RadialSlice = state.slice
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

    private val frameTimer = ModernUiRenderer.FrameTimer()
    private val hoverAnimator = ModernUiRenderer.HoverAnimator(speed = 22f)

    private val headerHeight = 32
    private val padX = 8
    private val keycapText: String
    private val rows = mutableListOf<RowItem>()
    private val dividerYs = mutableListOf<Int>()
    private var activeSubmenu: SubmenuLayout? = null

    init {
        val itemHeight = 18
        val padTop = 5
        val padBottom = 5
        val dividerGap = 9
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

        val groupRuleKey = if (slice.isGroup) KeybindConfigStore.groupSmartRuleKey(slice.entryId) else null
        val groupRule = groupRuleKey?.let { smartRulesSnapshot[it] }?.takeUnless { it.isEmpty }
        val memberRuleCount = if (slice.isGroup) {
            slice.members.count { m ->
                ((smartRulesSnapshot[m.id] ?: m.smartRule)?.takeUnless { it.isEmpty }) != null
            }
        } else {
            0
        }
        val hasGroupOrMemberSmartRule = if (slice.isGroup) {
            groupRule != null || memberRuleCount > 0
        } else {
            binding.hasSmartRule
        }
        val smartRuleBadge = if (slice.isGroup) {
            when {
                groupRule != null -> "${groupRule.totalConditionCount}"
                memberRuleCount > 0 -> "$memberRuleCount"
                else -> null
            }
        } else {
            binding.smartRule?.takeIf { !it.isEmpty }?.let { rule ->
                Component.translatable("easykeybind.context.smart_rules.count", rule.totalConditionCount).string
            }
        }

        // Group 1: Priority / Quick Rebind
        val group1 = listOf(
            RowItem(
                action = ContextMenuActionType.SET_EXCLUSIVE,
                label = Component.translatable("easykeybind.context.set_exclusive").string,
                description = Component.translatable("easykeybind.context.desc.set_exclusive").string,
                badge = null,
                enabled = true,
                tone = MenuTone.PRIORITY,
                y = 0,
                height = itemHeight
            ),
            RowItem(
                action = ContextMenuActionType.QUICK_ASSIGN,
                label = Component.translatable("easykeybind.context.quick_assign").string,
                description = Component.translatable("easykeybind.context.desc.quick_assign").string,
                badge = quickBadge ?: Component.translatable("easykeybind.context.none_free").string,
                enabled = quickPlan != null,
                tone = if (quickPlan != null) MenuTone.MODIFIER else MenuTone.STANDARD,
                y = 0,
                height = itemHeight
            )
        )

        // Group 2: Key Editing, Conflict Context, Smart Visibility Rules & Action Grouping
        val group2 = listOf(
            RowItem(
                action = ContextMenuActionType.OPEN_VIRTUAL_KEYBOARD,
                label = Component.translatable("easykeybind.context.change_key").string,
                description = Component.translatable("easykeybind.context.desc.change_key").string,
                badge = null,
                enabled = true,
                tone = MenuTone.STANDARD,
                y = 0,
                height = itemHeight
            ),
            RowItem(
                action = ContextMenuActionType.RESTORE_DEFAULT,
                label = Component.translatable("easykeybind.context.restore_default").string,
                description = Component.translatable("easykeybind.context.desc.restore_default").string,
                badge = null,
                enabled = true,
                tone = MenuTone.STANDARD,
                y = 0,
                height = itemHeight
            ),
            RowItem(
                action = ContextMenuActionType.SET_CONTEXT_OVERRIDE,
                label = Component.translatable("easykeybind.context.conflict_context").string,
                description = Component.translatable("easykeybind.context.desc.conflict_context").string,
                badge = binding.contextOverride.badgeLabel,
                enabled = true,
                tone = if (binding.contextOverride != ContextOverrideMode.DEFAULT) MenuTone.PRIORITY else MenuTone.STANDARD,
                submenuKind = SubmenuKind.CONTEXT_OVERRIDE,
                y = 0,
                height = itemHeight
            ),
            RowItem(
                action = ContextMenuActionType.SET_SMART_RULE,
                label = Component.translatable("easykeybind.context.smart_rules").string,
                description = Component.translatable(
                    if (slice.isGroup) "easykeybind.context.desc.smart_rules_group" else "easykeybind.context.desc.smart_rules"
                ).string,
                badge = smartRuleBadge,
                enabled = true,
                tone = if (hasGroupOrMemberSmartRule) MenuTone.MODIFIER else MenuTone.STANDARD,
                submenuKind = if (slice.isGroup) SubmenuKind.SMART_RULE_TARGET else null,
                y = 0,
                height = itemHeight
            ),
            RowItem(
                action = ContextMenuActionType.MANAGE_GROUP,
                label = Component.translatable(
                    if (slice.isGroup) "easykeybind.context.edit_group" else "easykeybind.context.group_actions"
                ).string,
                description = Component.translatable(
                    if (slice.isGroup) "easykeybind.context.desc.edit_group" else "easykeybind.context.desc.group_actions"
                ).string,
                badge = if (slice.isGroup) "x${slice.members.size}" else null,
                enabled = slice.isGroup || canGroupInRadial,
                tone = if (slice.isGroup) MenuTone.MODIFIER else MenuTone.STANDARD,
                submenuKind = null,
                y = 0,
                height = itemHeight
            )
        )

        // Group 3: Filter / Ignored & Timing
        val canIgnore = binding.id != KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID
        val group3 = buildList {
            if (!isIgnored) {
                add(
                    RowItem(
                        action = ContextMenuActionType.TOGGLE_IGNORE,
                        label = Component.translatable("easykeybind.context.ignore").string,
                        description = Component.translatable("easykeybind.context.desc.ignore").string,
                        badge = null,
                        enabled = canIgnore,
                        tone = MenuTone.DANGER,
                        submenuKind = if (canIgnore) SubmenuKind.IGNORE_TIMING else null,
                        y = 0,
                        height = itemHeight
                    )
                )
            } else {
                add(
                    RowItem(
                        action = ContextMenuActionType.TOGGLE_IGNORE,
                        label = Component.translatable("easykeybind.context.unignore").string,
                        description = Component.translatable("easykeybind.context.desc.unignore").string,
                        badge = null,
                        enabled = canIgnore,
                        tone = MenuTone.PRIORITY,
                        submenuKind = null,
                        y = 0,
                        height = itemHeight
                    )
                )
                add(
                    RowItem(
                        action = ContextMenuActionType.SET_IGNORE_TIMING,
                        label = Component.translatable("easykeybind.context.ignore_timing").string,
                        description = Component.translatable("easykeybind.context.desc.ignore_timing").string,
                        badge = binding.ignoreTiming.badgeLabel,
                        enabled = canIgnore,
                        tone = MenuTone.MODIFIER,
                        submenuKind = if (canIgnore) SubmenuKind.IGNORE_TIMING else null,
                        y = 0,
                        height = itemHeight
                    )
                )
            }
            add(
                RowItem(
                    action = ContextMenuActionType.OPEN_IGNORED_TRIGGERS,
                    label = Component.translatable("easykeybind.context.ignored_triggers_for_key").string,
                    description = Component.translatable("easykeybind.context.desc.ignored_triggers").string,
                    badge = "$ignoredCountForKey",
                    enabled = ignoredCountForKey > 0,
                    tone = MenuTone.STANDARD,
                    y = 0,
                    height = itemHeight
                )
            )
        }

        // Group 4: Destructive Action (Always Last)
        val group4 = listOf(
            RowItem(
                action = ContextMenuActionType.UNBIND,
                label = Component.translatable(
                    if (isChord) "easykeybind.context.unbind_chord" else "easykeybind.context.unbind"
                ).string,
                description = Component.translatable(
                    if (isChord) "easykeybind.context.desc.unbind_chord" else "easykeybind.context.desc.unbind"
                ).string,
                badge = null,
                enabled = true,
                tone = MenuTone.DANGER,
                y = 0,
                height = itemHeight
            )
        )

        val groups = listOf(group1, group2, group3, group4)

        val actionTitleStr = if (slice.isGroup) {
            slice.customGroupName.ifBlank {
                "${Component.translatable(binding.id).string} (+${slice.members.size - 1})"
            }
        } else {
            Component.translatable(binding.id).string
        }
        val capW = max(18, (font.width(keycapText) * capScale).roundToInt() + 10)
        val headerTitleW = max(font.width(actionTitleStr), (font.width(binding.modDisplayName) * 0.78f).roundToInt())
        val headerNeededW = padX + 16 + 6 + headerTitleW + 10 + capW + padX

        val maxRowNeededW = groups.flatten().maxOf { item ->
            val pillReserve = item.badge?.let { badge ->
                val pillW = max(18, (font.width(badge) * badgeScale).roundToInt() + 10)
                10 + pillW
            } ?: 0
            padX * 2 + font.width(item.label) + pillReserve
        }

        val maxAllowedW = min(312, (screenWidth - 12).coerceAtLeast(140))
        panelWidth = max(maxRowNeededW, min(headerNeededW, 256)).coerceIn(min(164, maxAllowedW), maxAllowedW)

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
        val inMain = mouseX >= panelX && mouseX <= panelX + panelWidth &&
            mouseY >= panelY && mouseY <= panelY + panelHeight
        if (inMain) return true
        return activeSubmenu?.contains(mouseX, mouseY) == true
    }

    fun handleClickResult(mouseX: Double, mouseY: Double, button: Int): ContextMenuClickResult? {
        if (button != 0) return null

        val sub = activeSubmenu
        if (sub != null && sub.contains(mouseX, mouseY)) {
            for (entry in sub.items) {
                if (mouseY >= entry.y && mouseY < entry.y + entry.height) {
                    if (!entry.enabled) return null
                    return when (sub.kind) {
                        SubmenuKind.IGNORE_TIMING -> {
                            val timing = entry.timing ?: return null
                            ContextMenuClickResult.IgnoreWithTiming(
                                binding = binding,
                                timing = timing,
                                applyIgnore = !binding.isIgnored
                            )
                        }
                        SubmenuKind.CONTEXT_OVERRIDE -> {
                            val mode = entry.contextMode ?: return null
                            ContextMenuClickResult.SetContextOverride(
                                binding = binding,
                                mode = mode
                            )
                        }
                        SubmenuKind.SMART_RULE_TARGET -> {
                            val ruleKey = entry.smartRuleKey ?: return null
                            val targetBinding = entry.smartTargetBinding ?: return null
                            ContextMenuClickResult.OpenSmartRuleForTarget(
                                ruleKey = ruleKey,
                                binding = targetBinding,
                                isGroupTarget = entry.isGroupTarget,
                                groupSlice = slice
                            )
                        }
                    }
                }
            }
            return null
        }

        for (row in rows) {
            if (mouseX >= panelX + 4 && mouseX <= panelX + panelWidth - 4 &&
                mouseY >= row.y && mouseY < row.y + row.height
            ) {
                if (!row.enabled) return null
                val kind = row.submenuKind
                if (kind != null) {
                    activeSubmenu = buildSubmenuLayout(kind, row.y)
                    return null
                }
                return ContextMenuClickResult.Basic(row.action, binding)
            }
        }
        return null
    }

    private fun updateHoveredSubmenu(mouseX: Int, mouseY: Int) {
        val mx = mouseX.toDouble()
        val my = mouseY.toDouble()
        val current = activeSubmenu
        if (current != null && current.contains(mx, my)) {
            return
        }
        val hoveredRow = rows.firstOrNull { row ->
            mx >= panelX + 4 && mx <= panelX + panelWidth - 4 &&
                my >= row.y && my < row.y + row.height
        }
        if (hoveredRow != null) {
            val kind = hoveredRow.submenuKind
            if (hoveredRow.enabled && kind != null) {
                if (current == null || current.kind != kind || current.y != hoveredRow.y) {
                    activeSubmenu = buildSubmenuLayout(kind, hoveredRow.y)
                }
            } else {
                activeSubmenu = null
            }
        } else if (current != null &&
            !(mx >= panelX - 6 && mx <= panelX + panelWidth + 6 && my >= panelY && my <= panelY + panelHeight)
        ) {
            activeSubmenu = null
        }
    }

    private data class SubmenuDraft(
        val label: String,
        val selected: Boolean,
        val enabled: Boolean = true,
        val badge: String? = null,
        val description: String = "",
        val timing: IgnoreExecutionTiming? = null,
        val contextMode: ContextOverrideMode? = null,
        val isDivider: Boolean = false,
        val isGroupTarget: Boolean = false,
        val smartRuleKey: String? = null,
        val smartTargetBinding: KeyBindingSnapshot? = null
    )

    private fun buildSubmenuLayout(kind: SubmenuKind, anchorRowY: Int): SubmenuLayout {
        val itemH = 17
        val dividerH = 7
        val padTop = 4
        val padBottom = 4
        val badgeScale = 0.68f
        val entriesDraft: List<SubmenuDraft> = when (kind) {
            SubmenuKind.IGNORE_TIMING -> IgnoreExecutionTiming.entries.map { timing ->
                val badge = if (timing == IgnoreExecutionTiming.ALWAYS_ON_PRESS) {
                    Component.translatable("easykeybind.ignore_timing.always_on_press.rec").string
                } else {
                    null
                }
                val descKey = "${timing.translationKey}.desc"
                SubmenuDraft(
                    label = Component.translatable(timing.translationKey).string,
                    selected = binding.isIgnored && binding.ignoreTiming == timing,
                    badge = badge,
                    description = Component.translatable(descKey).string,
                    timing = timing
                )
            }
            SubmenuKind.CONTEXT_OVERRIDE -> ContextOverrideMode.entries.map { mode ->
                SubmenuDraft(
                    label = Component.translatable(mode.translationKey).string,
                    selected = binding.contextOverride == mode,
                    contextMode = mode
                )
            }
            SubmenuKind.SMART_RULE_TARGET -> buildList {
                val groupDisplayName = slice.customGroupName.ifBlank {
                    slice.members.take(2).joinToString(" + ") { Component.translatable(it.id).string } +
                        if (slice.members.size > 2) "..." else ""
                }
                val groupRuleKey = KeybindConfigStore.groupSmartRuleKey(slice.entryId)
                val groupRule = smartRulesSnapshot[groupRuleKey]?.takeUnless { it.isEmpty }
                val groupBadge = groupRule?.let {
                    Component.translatable("easykeybind.context.smart_rules.count", it.totalConditionCount).string
                }
                add(
                    SubmenuDraft(
                        label = Component.translatable("easykeybind.context.smart_rules.entire_group", groupDisplayName).string,
                        selected = groupRule != null,
                        enabled = true,
                        badge = groupBadge,
                        description = Component.translatable("easykeybind.context.desc.smart_rules.entire_group").string,
                        isGroupTarget = true,
                        smartRuleKey = groupRuleKey,
                        smartTargetBinding = slice.binding
                    )
                )
                add(
                    SubmenuDraft(
                        label = "",
                        selected = false,
                        enabled = false,
                        isDivider = true
                    )
                )
                slice.members.forEachIndexed { idx, member ->
                    val mRule = (smartRulesSnapshot[member.id] ?: member.smartRule)?.takeUnless { it.isEmpty }
                    val mBadge = mRule?.let {
                        Component.translatable("easykeybind.context.smart_rules.count", it.totalConditionCount).string
                    }
                    val actionLabel = Component.translatable(member.id).string
                    add(
                        SubmenuDraft(
                            label = "${idx + 1}. $actionLabel",
                            selected = mRule != null,
                            enabled = true,
                            badge = mBadge,
                            description = Component.translatable(
                                "easykeybind.context.desc.smart_rules.member",
                                member.modDisplayName
                            ).string,
                            smartRuleKey = member.id,
                            smartTargetBinding = member
                        )
                    )
                }
            }
        }

        val checkReserve = 14
        val maxTextW = entriesDraft.maxOfOrNull { draft ->
            if (draft.isDivider) return@maxOfOrNull 0
            val pillReserve = draft.badge?.let { badgeText ->
                max(18, (font.width(badgeText) * badgeScale).roundToInt() + 8) + 8
            } ?: 0
            font.width(draft.label) + pillReserve
        } ?: 80
        val maxSubW = min(if (kind == SubmenuKind.SMART_RULE_TARGET) 260 else 230, (screenWidth - 16).coerceAtLeast(110))
        val subW = (padX * 2 + checkReserve + maxTextW).coerceIn(min(132, maxSubW), maxSubW)
        val subH = padTop + entriesDraft.sumOf { if (it.isDivider) dividerH else itemH } + padBottom

        val subX = if (panelX + panelWidth + 4 + subW <= screenWidth - 6) {
            panelX + panelWidth + 4
        } else {
            (panelX - subW - 4).coerceAtLeast(6)
        }
        val subY = (anchorRowY - 3).coerceIn(6, (screenHeight - subH - 6).coerceAtLeast(6))

        var curY = subY + padTop
        val items = entriesDraft.map { draft ->
            val h = if (draft.isDivider) dividerH else itemH
            val item = SubmenuEntry(
                label = draft.label,
                selected = draft.selected,
                enabled = draft.enabled,
                badge = draft.badge,
                description = draft.description,
                timing = draft.timing,
                contextMode = draft.contextMode,
                isDivider = draft.isDivider,
                isGroupTarget = draft.isGroupTarget,
                smartRuleKey = draft.smartRuleKey,
                smartTargetBinding = draft.smartTargetBinding,
                y = curY,
                height = h
            )
            curY += h
            item
        }
        return SubmenuLayout(kind, subX, subY, subW, subH, items)
    }

    fun render(guiGraphics: GuiGraphics, font: Font, mouseX: Int, mouseY: Int) {
        val dt = frameTimer.nextDeltaSeconds()
        updateHoveredSubmenu(mouseX, mouseY)

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0.0f, 0.0f, 400.0f)

        val x = panelX
        val y = panelY
        val w = panelWidth
        val h = panelHeight

        // Figma-style dark translucent floating card with smooth shadow & 1px border
        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = x,
            y = y,
            w = w,
            h = h,
            radius = UiTheme.RADIUS_PANEL,
            fillColor = UiTheme.PANEL_BG_POPUP,
            borderColor = UiTheme.PANEL_BORDER,
            shadowSpread = 10f,
            shadowAlpha = 0.45f,
            topHighlight = true
        )

        // Header: Mod icon + action/mod text on left, rounded mini-keycap on right
        val capScale = 0.80f
        val maxCapW = (w * 0.36f).roundToInt().coerceIn(22, 90)
        val capLabel = RadialRenderUtils.ellipsize(font, keycapText, ((maxCapW - 8) / capScale).toInt().coerceAtLeast(8))
        val capW = max(18, (font.width(capLabel) * capScale).roundToInt() + 10).coerceAtMost(maxCapW)
        val capH = 16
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
        val rawHeaderTitle = if (slice.isGroup) {
            slice.customGroupName.ifBlank {
                "${Component.translatable(binding.id).string} (+${slice.members.size - 1})"
            }
        } else {
            Component.translatable(binding.id).string
        }
        val actionTitle = RadialRenderUtils.ellipsize(font, rawHeaderTitle, maxTextW)
        guiGraphics.drawString(font, actionTitle, textLeft, y + 6, UiTheme.TEXT_PRIMARY, false)

        val subTitle = RadialRenderUtils.ellipsize(font, binding.modDisplayName, (maxTextW / 0.78f).toInt().coerceAtLeast(24))
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(textLeft.toFloat(), (y + 17).toFloat(), 0f)
        guiGraphics.pose().scale(0.78f, 0.78f, 1f)
        guiGraphics.drawString(font, subTitle, 0, 0, UiTheme.TEXT_MUTED, false)
        guiGraphics.pose().popPose()

        // Modern rounded mini-keycap badge on the right
        ModernUiRenderer.drawModernKeycap(
            guiGraphics = guiGraphics,
            x = capX,
            y = capY,
            w = capW,
            h = capH,
            radius = UiTheme.RADIUS_KEYCAP,
            topFill = 0xFF152238.toInt(),
            skirtFill = UiTheme.KEYCAP_FREE_SKIRT,
            borderColor = UiTheme.CYAN_BORDER
        )

        RadialRenderUtils.drawScaledCenteredComponent(
            guiGraphics = guiGraphics,
            font = font,
            component = Component.literal(capLabel).withStyle(ChatFormatting.BOLD),
            centerX = capX + capW * 0.5f,
            centerY = capY + (capH - 2) * 0.5f,
            scale = capScale,
            color = UiTheme.TEXT_PRIMARY,
            shadow = false
        )

        // Header bottom divider + logical group dividers
        ModernUiRenderer.drawDivider(guiGraphics, x + 8, y + headerHeight - 1, w - 16)
        for (divY in dividerYs) {
            ModernUiRenderer.drawDivider(guiGraphics, x + padX, divY, w - padX * 2)
        }

        // Action rows with smooth Mth.lerp hover transitions
        val badgeScale = 0.72f
        val pillH = 12
        var directlyHoveredRow: RowItem? = null
        for (row in rows) {
            val pointerOnRow = mouseX >= x + 4 && mouseX <= x + w - 4 &&
                mouseY >= row.y && mouseY < row.y + row.height
            if (pointerOnRow) {
                directlyHoveredRow = row
            }
            val submenuOpenForRow = activeSubmenu?.kind != null && row.submenuKind == activeSubmenu?.kind
            val hovered = (submenuOpenForRow || pointerOnRow) && row.enabled
            val hoverT = hoverAnimator.step("row_${row.action}", hovered, dt)

            val (baseFill, baseBorder, barColor) = when (row.tone) {
                MenuTone.PRIORITY -> Triple(UiTheme.CYAN_FILL_SOFT, UiTheme.CYAN_BORDER, UiTheme.CYAN_ACCENT)
                MenuTone.MODIFIER -> Triple(UiTheme.PURPLE_FILL_SOFT, UiTheme.PURPLE_BORDER, UiTheme.PURPLE_BRIGHT)
                MenuTone.DANGER -> Triple(UiTheme.RED_FILL_SOFT, UiTheme.RED_BORDER, UiTheme.RED_BRIGHT)
                MenuTone.STANDARD -> Triple(0x2838BDF8, 0x5538BDF8, UiTheme.CYAN_ACCENT)
            }

            if (hoverT > 0.01f) {
                val rx = x + 4
                val ry = row.y
                val rw = w - 8
                val rh = row.height - 1
                val alphaMul = if (submenuOpenForRow) max(hoverT, 0.9f) else hoverT
                ModernUiRenderer.drawRoundedRect(
                    guiGraphics, rx, ry, rw, rh, 4.0f,
                    ModernUiRenderer.withAlpha(baseFill, alphaMul)
                )
                ModernUiRenderer.drawRoundedOutline(
                    guiGraphics, rx, ry, rw, rh, 4.0f, 1.0f,
                    ModernUiRenderer.withAlpha(baseBorder, alphaMul)
                )
                ModernUiRenderer.drawRoundedRect(
                    guiGraphics, rx + 1, ry + 2, if (submenuOpenForRow) 2 else 2, rh - 4, 1.0f,
                    ModernUiRenderer.withAlpha(barColor, alphaMul)
                )
            }

            val (normalTxt, hoverTxt) = when {
                !row.enabled -> UiTheme.TEXT_DISABLED to UiTheme.TEXT_DISABLED
                row.tone == MenuTone.PRIORITY -> UiTheme.CYAN_TEXT to UiTheme.TEXT_PRIMARY
                row.tone == MenuTone.MODIFIER -> UiTheme.PURPLE_TEXT to UiTheme.TEXT_PRIMARY
                row.tone == MenuTone.DANGER -> UiTheme.RED_TEXT to UiTheme.TEXT_PRIMARY
                else -> UiTheme.TEXT_SECONDARY to UiTheme.TEXT_PRIMARY
            }
            val textColor = ModernUiRenderer.lerpColor(hoverT, normalTxt, hoverTxt)

            val hasSub = row.submenuKind != null
            val chevronReserve = if (hasSub) 10 else 0
            val pillW = row.badge?.let { max(18, (font.width(it) * badgeScale).roundToInt() + 10) }
            val badgeReserve = (pillW?.let { it + 8 } ?: 0) + chevronReserve
            val maxLabelW = (w - padX * 2 - badgeReserve).coerceAtLeast(24)
            val clippedLabel = RadialRenderUtils.ellipsize(font, row.label, maxLabelW)
            val textY = row.y + (row.height - font.lineHeight) / 2
            guiGraphics.drawString(font, clippedLabel, x + padX, textY, textColor, false)

            if (row.badge != null && pillW != null) {
                val pillX = x + w - padX - chevronReserve - pillW
                val pillY = row.y + (row.height - pillH) / 2
                val (pillFill, pillBorder, pillTxt) = when {
                    !row.enabled -> Triple(UiTheme.CARD_BG_SOFT, UiTheme.PANEL_BORDER_SUBTLE, UiTheme.TEXT_DISABLED)
                    row.tone == MenuTone.PRIORITY -> Triple(UiTheme.CYAN_FILL_SOFT, UiTheme.CYAN_BORDER, UiTheme.CYAN_TEXT)
                    row.tone == MenuTone.MODIFIER -> Triple(UiTheme.PURPLE_FILL_SOFT, UiTheme.PURPLE_BORDER, UiTheme.PURPLE_TEXT)
                    row.tone == MenuTone.DANGER -> Triple(UiTheme.RED_FILL_SOFT, UiTheme.RED_BORDER, UiTheme.RED_TEXT)
                    else -> Triple(0x2838BDF8, UiTheme.PANEL_BORDER, UiTheme.TEXT_SECONDARY)
                }
                ModernUiRenderer.drawPillBadge(
                    guiGraphics = guiGraphics,
                    font = font,
                    text = row.badge,
                    x = pillX,
                    y = pillY,
                    w = pillW,
                    h = pillH,
                    bgColor = pillFill,
                    borderColor = pillBorder,
                    textColor = pillTxt,
                    scale = badgeScale
                )
            }
            if (hasSub) {
                val chevCol = if (!row.enabled) UiTheme.TEXT_DISABLED else textColor
                ModernUiRenderer.drawVectorChevron(
                    guiGraphics = guiGraphics,
                    cx = x + w - padX - 2.5f,
                    cy = row.y + row.height * 0.5f,
                    size = 4.6f,
                    direction = ModernUiRenderer.ChevronDirection.RIGHT,
                    thickness = 1.35f,
                    color = chevCol
                )
            }
        }

        guiGraphics.flush()
        guiGraphics.pose().popPose()

        activeSubmenu?.let { renderSubmenu(guiGraphics, it, mouseX, mouseY, dt) }

        if (activeSubmenu == null && directlyHoveredRow != null && directlyHoveredRow.description.isNotBlank()) {
            renderRowTooltip(guiGraphics, font, directlyHoveredRow)
        }
    }

    private fun renderRowTooltip(guiGraphics: GuiGraphics, font: Font, row: RowItem) {
        val titleScale = 0.80f
        val bodyScale = 0.74f
        val innerPadX = 8
        val innerPadY = 6
        val maxTooltipW = min(200, (screenWidth - 16).coerceAtLeast(110))
        val wrapWidth = ((maxTooltipW - innerPadX * 2 - 4) / bodyScale).toInt().coerceAtLeast(70)
        val wrappedLines = font.split(Component.literal(row.description), wrapWidth)
        if (wrappedLines.isEmpty()) return

        val titleW = (font.width(row.label) * titleScale).roundToInt()
        val maxBodyW = wrappedLines.maxOf { (font.width(it) * bodyScale).roundToInt() }
        val tipW = (max(titleW, maxBodyW) + innerPadX * 2 + 4).coerceIn(min(110, maxTooltipW), maxTooltipW)
        val titleH = (font.lineHeight * titleScale).roundToInt() + 3
        val lineStep = ((font.lineHeight + 1) * bodyScale).roundToInt().coerceAtLeast(7)
        val tipH = innerPadY + titleH + wrappedLines.size * lineStep + innerPadY

        val rightX = panelX + panelWidth + 6
        val leftX = panelX - tipW - 6
        val fitsRight = rightX + tipW <= screenWidth - 6
        val fitsLeft = leftX >= 6

        val tipX = when {
            fitsRight -> rightX
            fitsLeft -> leftX
            else -> (screenWidth - tipW - 6).coerceAtLeast(6)
        }
        val tipY = (row.y - 2).coerceIn(6, (screenHeight - tipH - 6).coerceAtLeast(6))

        val accentColor = when {
            !row.enabled -> UiTheme.TEXT_MUTED
            row.tone == MenuTone.PRIORITY -> UiTheme.CYAN_ACCENT
            row.tone == MenuTone.MODIFIER -> UiTheme.PURPLE_BRIGHT
            row.tone == MenuTone.DANGER -> UiTheme.RED_BRIGHT
            else -> UiTheme.CYAN_ACCENT
        }

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0.0f, 0.0f, 420.0f)

        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = tipX,
            y = tipY,
            w = tipW,
            h = tipH,
            radius = UiTheme.RADIUS_CARD,
            fillColor = UiTheme.PANEL_BG_POPUP,
            borderColor = UiTheme.PANEL_BORDER,
            shadowSpread = 10f,
            shadowAlpha = 0.42f,
            topHighlight = true
        )
        // 2px tone-colored left accent stripe
        ModernUiRenderer.drawRoundedRect(guiGraphics, tipX + 2, tipY + 4, 2, tipH - 8, 1.0f, accentColor)

        val textX = (tipX + innerPadX + 2).toFloat()
        var curY = tipY + innerPadY

        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(textX, curY.toFloat(), 0f)
        guiGraphics.pose().scale(titleScale, titleScale, 1f)
        guiGraphics.drawString(font, row.label, 0, 0, accentColor, false)
        guiGraphics.pose().popPose()
        curY += titleH

        for (line in wrappedLines) {
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate(textX, curY.toFloat(), 0f)
            guiGraphics.pose().scale(bodyScale, bodyScale, 1f)
            guiGraphics.drawString(font, line, 0, 0, UiTheme.TEXT_SECONDARY, false)
            guiGraphics.pose().popPose()
            curY += lineStep
        }

        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun renderSubmenu(guiGraphics: GuiGraphics, sub: SubmenuLayout, mouseX: Int, mouseY: Int, dt: Float) {
        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0.0f, 0.0f, 410.0f)

        val sx = sub.x
        val sy = sub.y
        val sw = sub.width
        val sh = sub.height

        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = sx,
            y = sy,
            w = sw,
            h = sh,
            radius = UiTheme.RADIUS_PANEL,
            fillColor = UiTheme.PANEL_BG_POPUP,
            borderColor = UiTheme.PANEL_BORDER,
            shadowSpread = 10f,
            shadowAlpha = 0.45f,
            topHighlight = true
        )

        val defaultUseViolet = sub.kind == SubmenuKind.IGNORE_TIMING
        val defaultAccentColor = if (defaultUseViolet) UiTheme.PURPLE_BRIGHT else UiTheme.CYAN_ACCENT
        val defaultHoverFill = if (defaultUseViolet) UiTheme.PURPLE_FILL_SOFT else UiTheme.CYAN_FILL_SOFT
        val defaultHoverBorder = if (defaultUseViolet) UiTheme.PURPLE_BORDER else UiTheme.CYAN_BORDER
        val badgeScale = 0.68f
        val pillH = 11
        var hoveredEntry: SubmenuEntry? = null
        var hoveredEntryAccent = defaultAccentColor

        sub.items.forEachIndexed { idx, entry ->
            if (entry.isDivider) {
                val divY = entry.y + entry.height / 2
                ModernUiRenderer.drawDivider(guiGraphics, sx + padX, divY, sw - padX * 2, color = 0x33FFFFFF)
                return@forEachIndexed
            }
            val useViolet = defaultUseViolet || entry.isGroupTarget
            val entryAccent = if (useViolet) UiTheme.PURPLE_BRIGHT else defaultAccentColor
            val entryHoverFill = if (useViolet) UiTheme.PURPLE_FILL_SOFT else defaultHoverFill
            val entryHoverBorder = if (useViolet) UiTheme.PURPLE_BORDER else defaultHoverBorder

            val hovered = entry.enabled && mouseX >= sx + 4 && mouseX <= sx + sw - 4 &&
                mouseY >= entry.y && mouseY < entry.y + entry.height
            if (hovered) {
                hoveredEntry = entry
                hoveredEntryAccent = entryAccent
            }
            val hoverT = hoverAnimator.step("sub_${sub.kind}_${idx}_${entry.label}", hovered, dt)
            if (entry.isGroupTarget) {
                val rx = sx + 4
                val ry = entry.y
                val rw = sw - 8
                val rh = entry.height - 1
                val fillMul = if (hovered) max(hoverT, 0.85f) else 0.42f
                ModernUiRenderer.drawRoundedRect(
                    guiGraphics, rx, ry, rw, rh, 4.0f,
                    ModernUiRenderer.withAlpha(UiTheme.PURPLE_FILL_SOFT, fillMul)
                )
                ModernUiRenderer.drawRoundedOutline(
                    guiGraphics, rx, ry, rw, rh, 4.0f, 1.0f,
                    ModernUiRenderer.withAlpha(UiTheme.PURPLE_BORDER, if (hovered) 0.95f else 0.50f)
                )
                if (hoverT > 0.01f) {
                    ModernUiRenderer.drawRoundedRect(
                        guiGraphics, rx + 1, ry + 2, 2, rh - 4, 1.0f,
                        ModernUiRenderer.withAlpha(UiTheme.PURPLE_BRIGHT, hoverT)
                    )
                }
            } else if (hoverT > 0.01f) {
                val rx = sx + 4
                val ry = entry.y
                val rw = sw - 8
                val rh = entry.height - 1
                ModernUiRenderer.drawRoundedRect(
                    guiGraphics, rx, ry, rw, rh, 4.0f,
                    ModernUiRenderer.withAlpha(entryHoverFill, hoverT)
                )
                ModernUiRenderer.drawRoundedOutline(
                    guiGraphics, rx, ry, rw, rh, 4.0f, 1.0f,
                    ModernUiRenderer.withAlpha(entryHoverBorder, hoverT)
                )
                ModernUiRenderer.drawRoundedRect(
                    guiGraphics, rx + 1, ry + 2, 2, rh - 4, 1.0f,
                    ModernUiRenderer.withAlpha(entryAccent, hoverT)
                )
            }

            val textY = entry.y + (entry.height - font.lineHeight) / 2
            if (entry.selected) {
                ModernUiRenderer.drawVectorCheck(
                    guiGraphics = guiGraphics,
                    cx = sx + 10.0f,
                    cy = entry.y + entry.height * 0.5f,
                    size = 5.5f,
                    thickness = 1.45f,
                    color = entryAccent
                )
            }
            val badgeW = entry.badge?.let { max(18, (font.width(it) * badgeScale).roundToInt() + 8) }
            val badgeReserve = badgeW?.let { it + 8 } ?: 0
            val labelX = sx + padX + 10
            val maxLblW = (sw - padX - 10 - padX - badgeReserve).coerceAtLeast(24)
            val clipped = RadialRenderUtils.ellipsize(font, entry.label, maxLblW)
            val normalCol = when {
                !entry.enabled -> UiTheme.TEXT_DISABLED
                entry.isGroupTarget -> if (entry.selected) UiTheme.PURPLE_BRIGHT else UiTheme.PURPLE_TEXT
                entry.selected -> entryAccent
                else -> UiTheme.TEXT_SECONDARY
            }
            val color = if (!entry.enabled) {
                UiTheme.TEXT_DISABLED
            } else {
                ModernUiRenderer.lerpColor(hoverT, normalCol, UiTheme.TEXT_PRIMARY)
            }
            guiGraphics.drawString(font, clipped, labelX, textY, color, false)

            if (entry.badge != null && badgeW != null) {
                val pillX = sx + sw - padX - badgeW
                val pillY = entry.y + (entry.height - pillH) / 2
                val (pillBg, pillBorder, pillTxt) = if (entry.isGroupTarget) {
                    Triple(UiTheme.PURPLE_FILL_SOFT, UiTheme.PURPLE_BORDER, UiTheme.PURPLE_TEXT)
                } else {
                    Triple(UiTheme.EMERALD_FILL_SOFT, UiTheme.EMERALD_BORDER, UiTheme.EMERALD_TEXT)
                }
                ModernUiRenderer.drawPillBadge(
                    guiGraphics = guiGraphics,
                    font = font,
                    text = entry.badge,
                    x = pillX,
                    y = pillY,
                    w = badgeW,
                    h = pillH,
                    bgColor = pillBg,
                    borderColor = pillBorder,
                    textColor = pillTxt,
                    scale = badgeScale
                )
            }
        }

        guiGraphics.flush()
        guiGraphics.pose().popPose()

        val tipEntry = hoveredEntry
        if (tipEntry != null && tipEntry.description.isNotBlank()) {
            renderSubmenuTooltip(guiGraphics, font, sub, tipEntry, hoveredEntryAccent)
        }
    }

    private fun renderSubmenuTooltip(
        guiGraphics: GuiGraphics,
        font: Font,
        sub: SubmenuLayout,
        entry: SubmenuEntry,
        accentColor: Int
    ) {
        val titleScale = 0.78f
        val bodyScale = 0.72f
        val innerPadX = 8
        val innerPadY = 5
        val maxTooltipW = min(195, (screenWidth - 16).coerceAtLeast(110))
        val wrapWidth = ((maxTooltipW - innerPadX * 2 - 4) / bodyScale).toInt().coerceAtLeast(70)
        val wrappedLines = font.split(Component.literal(entry.description), wrapWidth)
        if (wrappedLines.isEmpty()) return

        val titleW = (font.width(entry.label) * titleScale).roundToInt()
        val maxBodyW = wrappedLines.maxOf { (font.width(it) * bodyScale).roundToInt() }
        val tipW = (max(titleW, maxBodyW) + innerPadX * 2 + 4).coerceIn(min(110, maxTooltipW), maxTooltipW)
        val titleH = (font.lineHeight * titleScale).roundToInt() + 2
        val lineStep = ((font.lineHeight + 1) * bodyScale).roundToInt().coerceAtLeast(7)
        val tipH = innerPadY + titleH + wrappedLines.size * lineStep + innerPadY

        val subRightOfMain = sub.x >= panelX + panelWidth
        val farSideX = if (subRightOfMain) sub.x + sub.width + 6 else sub.x - tipW - 6
        val oppositeMainX = if (subRightOfMain) panelX - tipW - 6 else panelX + panelWidth + 6
        val belowSubY = sub.y + sub.height + 5
        val aboveSubY = sub.y - tipH - 5

        val (tipX, tipY) = when {
            farSideX >= 6 && farSideX + tipW <= screenWidth - 6 -> {
                farSideX to (entry.y - 2).coerceIn(6, (screenHeight - tipH - 6).coerceAtLeast(6))
            }
            oppositeMainX >= 6 && oppositeMainX + tipW <= screenWidth - 6 -> {
                oppositeMainX to (entry.y - 2).coerceIn(6, (screenHeight - tipH - 6).coerceAtLeast(6))
            }
            belowSubY + tipH <= screenHeight - 6 -> {
                sub.x.coerceIn(6, (screenWidth - tipW - 6).coerceAtLeast(6)) to belowSubY
            }
            aboveSubY >= 6 -> {
                sub.x.coerceIn(6, (screenWidth - tipW - 6).coerceAtLeast(6)) to aboveSubY
            }
            else -> return
        }

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0.0f, 0.0f, 420.0f)

        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = tipX,
            y = tipY,
            w = tipW,
            h = tipH,
            radius = UiTheme.RADIUS_CARD,
            fillColor = UiTheme.PANEL_BG_POPUP,
            borderColor = UiTheme.PANEL_BORDER,
            shadowSpread = 10f,
            shadowAlpha = 0.42f,
            topHighlight = true
        )
        ModernUiRenderer.drawRoundedRect(guiGraphics, tipX + 2, tipY + 4, 2, tipH - 8, 1.0f, accentColor)

        val textX = (tipX + innerPadX + 2).toFloat()
        var curY = tipY + innerPadY

        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(textX, curY.toFloat(), 0f)
        guiGraphics.pose().scale(titleScale, titleScale, 1f)
        guiGraphics.drawString(font, entry.label, 0, 0, accentColor, false)
        guiGraphics.pose().popPose()
        curY += titleH

        for (line in wrappedLines) {
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate(textX, curY.toFloat(), 0f)
            guiGraphics.pose().scale(bodyScale, bodyScale, 1f)
            guiGraphics.drawString(font, line, 0, 0, UiTheme.TEXT_SECONDARY, false)
            guiGraphics.pose().popPose()
            curY += lineStep
        }

        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }
}
