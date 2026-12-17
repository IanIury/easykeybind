package org.ian.easykeybind.client.ui

import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import org.ian.easykeybind.core.conflict.SmartRuleEvaluator
import org.ian.easykeybind.core.conflict.TargetMatcher
import org.ian.easykeybind.core.model.BlockCheckMode
import org.ian.easykeybind.core.model.ConditionType
import org.ian.easykeybind.core.model.EntityCheckMode
import org.ian.easykeybind.core.model.HandFilter
import org.ian.easykeybind.core.model.InventoryScope
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.core.model.PlayerRuleContext
import org.ian.easykeybind.core.model.RuleGroup
import org.ian.easykeybind.core.model.RuleScope
import org.ian.easykeybind.core.model.ScreenDescriptor
import org.ian.easykeybind.core.model.SmartRuleCondition
import org.ian.easykeybind.core.model.VisibilityCondition
import org.ian.easykeybind.platform.KeybindPlatformBridge
import org.ian.easykeybind.platform.ModIconCache
import org.ian.easykeybind.platform.SmartRuleRegistryHelper
import org.lwjgl.glfw.GLFW
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Dedicated dark-themed editor screen for multi-group Smart Visibility Rules.
 * Supports:
 * - Multiple RuleGroups combined with OR (each scoped to ANY / IN_GAME / GUI)
 * - Multiple VisibilityConditions per group combined with AND
 * - 7 color-coded condition categories via scrollable "+ Add Rule" popover (including Block / Looking At / Standing On)
 * - Single ALLOW / REQUIRE vs BLOCK / HIDE toggle per condition
 * - Unified removable target chips (#vanilla, #modid, #tag:path, ns:id, #any, #empty, #interactable, ScreenName)
 * - Real-time registry/tag autocomplete dropdown + red visual validation for unknown targets
 * - Scrollable Held Tags & Recent GUIs popovers
 * - Real-time Preview: VISIBLE / HIDDEN badge evaluated against current player context
 */
class SmartVisibilityRulesScreen(
    private val binding: KeyBindingSnapshot,
    private val bridge: KeybindPlatformBridge,
    private val parentScreen: Screen?,
    private val initialRuleContext: PlayerRuleContext? = null,
    private val onSaved: (SmartRuleCondition?) -> Unit = {},
    private val ruleKeyOverride: String? = null,
    private val groupMembers: List<KeyBindingSnapshot> = emptyList(),
    private val groupDisplayName: String = ""
) : Screen(Component.translatable("easykeybind.smart_screen.title")) {

    private val targetRuleKey: String = ruleKeyOverride ?: binding.id
    private val isGroupTarget: Boolean = ruleKeyOverride != null && groupMembers.size > 1
    private val primaryTargetModId: String = if (isGroupTarget) {
        groupMembers.firstOrNull { it.modId != "minecraft" && it.modId != "unknown" }?.modId
            ?: groupMembers.firstOrNull()?.modId
            ?: binding.modId
    } else {
        binding.modId
    }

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

    private data class SliderRegion(
        val groupIdx: Int,
        val condIdx: Int,
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int
    ) {
        fun contains(mx: Double, my: Double): Boolean =
            mx >= x - 3 && mx <= x + width + 3 && my >= y - 3 && my <= y + height + 3
    }

    private data class AddRulePopover(
        val groupIdx: Int,
        val anchorX: Int,
        val anchorY: Int
    )

    private data class RecentGuiPopover(
        val groupIdx: Int,
        val condIdx: Int,
        val anchorX: Int,
        val anchorY: Int
    )

    private data class HeldTagsPopover(
        val groupIdx: Int,
        val condIdx: Int,
        val tags: List<String>,
        val anchorX: Int,
        val anchorY: Int
    )

    private data class MutableCondition(
        val type: ConditionType,
        val targets: MutableList<String> = mutableListOf(),
        var inverted: Boolean = false,
        var handFilter: HandFilter = HandFilter.EITHER_HAND,
        var inventoryScope: InventoryScope = InventoryScope.INVENTORY_AND_CURIOS,
        var entityMode: EntityCheckMode = EntityCheckMode.LOOKING_AT,
        var blockMode: BlockCheckMode = BlockCheckMode.LOOKING_AT,
        var nearbyRadius: Double = 6.0
    ) {
        fun maxRadius(): Double = if (type == ConditionType.BLOCK) 16.0 else 32.0

        fun toImmutable(): VisibilityCondition = VisibilityCondition(
            type = type,
            targets = targets.toList(),
            inverted = inverted,
            handFilter = handFilter,
            inventoryScope = inventoryScope,
            entityMode = entityMode,
            blockMode = blockMode,
            nearbyRadius = nearbyRadius.coerceIn(1.0, maxRadius())
        )
    }

    private data class MutableGroup(
        var scope: RuleScope = RuleScope.ANY,
        val conditions: MutableList<MutableCondition> = mutableListOf()
    ) {
        fun toImmutable(): RuleGroup = RuleGroup(
            scope = scope,
            conditions = conditions.map { it.toImmutable() }
        )
    }

    private val frameTimer = ModernUiRenderer.FrameTimer()
    private val hoverAnimator = ModernUiRenderer.HoverAnimator(speed = 18f)
    private var lastDt = 0.016f

    private val draftGroups: MutableList<MutableGroup> = mutableListOf()
    private val previewContext: PlayerRuleContext = initialRuleContext ?: bridge.getCurrentRuleContext()
    private val recentScreens: List<ScreenDescriptor> = bridge.getRecentScreens()

    // Shared inline target EditBox for the currently active condition
    private var targetEditBox: EditBox? = null
    private var activeInputTarget: Pair<Int, Int>? = null
    private var activeInputRect: IntArray? = null // [x, y, w, h]

    // Real-time Autocomplete dropdown state
    private var autocompleteSuggestions: List<String> = emptyList()
    private var autocompleteSelectedIndex: Int = -1
    private var autocompleteScrollOffset: Int = 0
    private var autocompleteRect: IntArray? = null // [x, y, w, h, maxScroll]
    private var autocompleteDismissed: Boolean = false
    private val autocompleteClickRegions = mutableListOf<ClickRegion>()

    // Layout geometry
    private var panelX = 0
    private var panelY = 0
    private var panelW = 0
    private var panelH = 0
    private var headerH = 42
    private var toolbarH = 26
    private var footerH = 34
    private var bodyTop = 0
    private var bodyBottom = 0
    private var bodyLeft = 0
    private var bodyRight = 0

    // Scrolling & dragging
    private val bodyScroll = ModernUiRenderer.SmoothScrollState(speed = 20f)
    private var scrollToBottomNextFrame = false
    private var isDraggingScrollbar = false
    private var scrollbarTrackX = 0
    private var scrollbarTrackY = 0
    private var scrollbarTrackH = 0
    private var scrollbarThumbY = 0
    private var scrollbarThumbH = 0
    private var scrollbarDragGrabOffset = 0

    private var draggingSlider: Pair<Int, Int>? = null

    // Popovers
    private var addRulePopover: AddRulePopover? = null
    private var addRulePopoverRect: IntArray? = null // [x, y, w, h, maxScroll]
    private val addRuleScroll = ModernUiRenderer.SmoothScrollState(speed = 22f)
    private var recentGuiPopover: RecentGuiPopover? = null
    private var recentGuiPopoverRect: IntArray? = null // [x, y, w, h, maxScroll]
    private val recentGuiScroll = ModernUiRenderer.SmoothScrollState(speed = 22f)
    private var heldTagsPopover: HeldTagsPopover? = null
    private var heldTagsPopoverRect: IntArray? = null // [x, y, w, h, maxScroll]
    private val heldTagsScroll = ModernUiRenderer.SmoothScrollState(speed = 22f)

    // Per-frame hit targets & tooltips
    private val headerClickRegions = mutableListOf<ClickRegion>()
    private val bodyClickRegions = mutableListOf<ClickRegion>()
    private val footerClickRegions = mutableListOf<ClickRegion>()
    private val popoverClickRegions = mutableListOf<ClickRegion>()
    private val sliderRegions = mutableListOf<SliderRegion>()
    private var pendingTooltipLines: List<FormattedCharSequence>? = null

    private val keycapText: String

    init {
        val existing = bridge.getSmartRule(targetRuleKey) ?: if (!isGroupTarget) binding.smartRule else null
        if (existing != null) {
            for (group in existing.groups) {
                val mg = MutableGroup(scope = group.scope)
                for (cond in group.conditions) {
                    val maxR = if (cond.type == ConditionType.BLOCK) 16.0 else 32.0
                    mg.conditions += MutableCondition(
                        type = cond.type,
                        targets = cond.targets.toMutableList(),
                        inverted = cond.inverted,
                        handFilter = cond.handFilter,
                        inventoryScope = cond.inventoryScope,
                        entityMode = cond.entityMode,
                        blockMode = cond.blockMode,
                        nearbyRadius = cond.nearbyRadius.coerceIn(1.0, maxR)
                    )
                }
                draftGroups += mg
            }
        }

        val rawKeyPart = when {
            binding.key.isUnknown -> Component.translatable("easykeybind.key.none").string
            binding.key.type == KeyInputType.MOUSE ->
                KeyboardKeyInfoResolver.compactMouseLabel(binding.key.value, binding.key.displayLabel)
            else -> binding.key.displayLabel.ifBlank { "?" }
        }
        keycapText = if (binding.key.isUnknown) rawKeyPart else binding.formatCombo(rawKeyPart)
    }

    override fun isPauseScreen(): Boolean = false

    override fun init() {
        super.init()
        frameTimer.reset()
        val prevText = targetEditBox?.value ?: ""
        val box = EditBox(
            font,
            0,
            0,
            120,
            14,
            Component.translatable("easykeybind.smart_screen.target_hint")
        )
        box.setBordered(false)
        box.setMaxLength(120)
        box.setHint(Component.translatable("easykeybind.smart_screen.target_hint").withStyle(ChatFormatting.DARK_GRAY))
        box.setTextColor(UiTheme.TEXT_PRIMARY)
        box.value = prevText
        box.visible = false
        box.setResponder { text ->
            autocompleteDismissed = false
            updateAutocompleteForCurrentTarget(text)
        }
        targetEditBox = addRenderableWidget(box)
        recomputeLayout()
    }

    private fun recomputeLayout() {
        panelW = min(560, (width - 20).coerceAtLeast(280))
        panelH = min(388, (height - 18).coerceAtLeast(200))
        panelX = (width - panelW) / 2
        panelY = (height - panelH) / 2
        headerH = 42
        toolbarH = 26
        footerH = 34
        bodyTop = panelY + headerH + toolbarH
        bodyBottom = panelY + panelH - footerH
        bodyLeft = panelX + 10
        bodyRight = panelX + panelW - 14
    }

    private fun buildDraftRule(): SmartRuleCondition? {
        if (draftGroups.isEmpty()) return null
        return SmartRuleCondition(draftGroups.map { it.toImmutable() }).normalized()
    }

    private fun categoryColor(type: ConditionType): Int = when (type) {
        ConditionType.HOLDING_ITEM -> 0xFFF59E0B.toInt()         // Amber
        ConditionType.INVENTORY_CURIOS -> 0xFF10B981.toInt()     // Emerald
        ConditionType.RIDING_ENTITY -> 0xFFA855F7.toInt()        // Purple
        ConditionType.GUI_SCREEN -> 0xFF06B6D4.toInt()           // Cyan
        ConditionType.EFFECTS -> 0xFFEC4899.toInt()              // Magenta
        ConditionType.ENTITY_TARGET_NEARBY -> 0xFF6366F1.toInt() // Indigo
        ConditionType.BLOCK -> 0xFF84CC16.toInt()                // Olive-Green
        ConditionType.PLAYER_STATE -> 0xFF14B8A6.toInt()         // Cyan-Emerald
    }

    private fun categoryFillTint(type: ConditionType): Int = when (type) {
        ConditionType.HOLDING_ITEM -> 0x28F59E0B
        ConditionType.INVENTORY_CURIOS -> 0x2810B981
        ConditionType.RIDING_ENTITY -> 0x28A855F7
        ConditionType.GUI_SCREEN -> 0x2806B6D4
        ConditionType.EFFECTS -> 0x28EC4899
        ConditionType.ENTITY_TARGET_NEARBY -> 0x286366F1
        ConditionType.BLOCK -> 0x2884CC16
        ConditionType.PLAYER_STATE -> 0x2814B8A6
    }

    private fun isAnyPopoverOpen(): Boolean =
        addRulePopover != null || recentGuiPopover != null || heldTagsPopover != null

    private fun closeAllPopovers() {
        addRulePopover = null
        recentGuiPopover = null
        heldTagsPopover = null
    }

    private fun isAutocompleteOpen(): Boolean {
        val box = targetEditBox
        return !isAnyPopoverOpen() &&
            !autocompleteDismissed &&
            activeInputTarget != null &&
            activeInputRect != null &&
            box != null &&
            box.visible &&
            box.isFocused &&
            autocompleteSuggestions.isNotEmpty()
    }

    private fun updateAutocompleteForCurrentTarget(rawQuery: String) {
        val target = activeInputTarget
        val cond = target?.let { draftGroups.getOrNull(it.first)?.conditions?.getOrNull(it.second) }
        if (cond == null) {
            autocompleteSuggestions = emptyList()
            autocompleteSelectedIndex = -1
            autocompleteScrollOffset = 0
            return
        }
        val activeSegment = rawQuery.substringAfterLast(',').substringAfterLast(';').trim()
        val suggestions = SmartRuleRegistryHelper.suggestTargets(cond.type, activeSegment, recentScreens, limit = 60)
            .filter { sug -> cond.targets.none { it.equals(sug, ignoreCase = true) } }
        autocompleteSuggestions = suggestions
        autocompleteSelectedIndex = if (autocompleteSelectedIndex in suggestions.indices) autocompleteSelectedIndex else -1
        autocompleteScrollOffset = 0
    }

    private fun isInputQueryValid(type: ConditionType, rawInput: String): Boolean {
        val tokens = rawInput.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return true
        return tokens.all { SmartRuleRegistryHelper.isTargetValid(type, it) }
    }

    private fun addTargetsToCondition(groupIdx: Int, condIdx: Int, rawInput: String) {
        val cond = draftGroups.getOrNull(groupIdx)?.conditions?.getOrNull(condIdx) ?: return
        val tokens = rawInput.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
        for (raw in tokens) {
            val normalized = if (cond.type == ConditionType.GUI_SCREEN && !raw.startsWith("#")) {
                raw
            } else {
                raw.lowercase()
            }
            if (cond.targets.none { it.equals(normalized, ignoreCase = true) }) {
                cond.targets += normalized
            }
        }
        updateAutocompleteForCurrentTarget(targetEditBox?.value ?: "")
    }

    private fun commitActiveEditBox() {
        val target = activeInputTarget ?: return
        val box = targetEditBox ?: return
        val text = box.value.trim()
        if (text.isNotEmpty()) {
            addTargetsToCondition(target.first, target.second, text)
            box.value = ""
        }
    }

    private fun saveAndClose() {
        commitActiveEditBox()
        val normalized = buildDraftRule()
        bridge.setSmartRule(targetRuleKey, normalized)
        Minecraft.getInstance().setScreen(parentScreen)
        onSaved(normalized)
    }

    private fun cancelAndClose() {
        Minecraft.getInstance().setScreen(parentScreen)
    }

    override fun renderBackground(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        this.renderBlurredBackground(partialTick)
        guiGraphics.fill(0, 0, width, height, UiTheme.MODAL_SCRIM)
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        lastDt = frameTimer.nextDeltaSeconds()
        bodyScroll.update(lastDt)
        addRuleScroll.update(lastDt)
        recentGuiScroll.update(lastDt)
        heldTagsScroll.update(lastDt)

        recomputeLayout()
        headerClickRegions.clear()
        bodyClickRegions.clear()
        footerClickRegions.clear()
        popoverClickRegions.clear()
        autocompleteClickRegions.clear()
        sliderRegions.clear()
        activeInputRect = null
        autocompleteRect = null
        addRulePopoverRect = null
        recentGuiPopoverRect = null
        heldTagsPopoverRect = null
        pendingTooltipLines = null

        renderBackground(guiGraphics, mouseX, mouseY, partialTick)

        val x = panelX
        val y = panelY
        val w = panelW
        val h = panelH

        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = x,
            y = y,
            w = w,
            h = h,
            radius = UiTheme.RADIUS_PANEL,
            fillColor = UiTheme.PANEL_BG,
            borderColor = UiTheme.PANEL_BORDER,
            shadowSpread = 10f,
            shadowAlpha = 0.42f,
            topHighlight = true
        )

        renderHeader(guiGraphics, mouseX, mouseY)
        renderToolbar(guiGraphics, mouseX, mouseY)
        renderBody(guiGraphics, mouseX, mouseY)
        renderFooter(guiGraphics, mouseX, mouseY)

        // Position & render shared inline EditBox inside rounded input frame
        val box = targetEditBox
        val inputRect = activeInputRect
        val popoversOpen = isAnyPopoverOpen()
        if (box != null && inputRect != null && !popoversOpen &&
            inputRect[1] >= bodyTop && inputRect[1] + inputRect[3] <= bodyBottom
        ) {
            val activeCond = activeInputTarget?.let { draftGroups.getOrNull(it.first)?.conditions?.getOrNull(it.second) }
            val inputValid = activeCond == null || isInputQueryValid(activeCond.type, box.value)
            val inputHover = mouseX in inputRect[0]..(inputRect[0] + inputRect[2]) &&
                mouseY in inputRect[1]..(inputRect[1] + inputRect[3])
            val frameBorder = when {
                !inputValid -> UiTheme.RED_BRIGHT
                box.isFocused -> UiTheme.INPUT_BORDER_FOCUS
                inputHover -> UiTheme.CARD_BORDER_HOVER
                else -> UiTheme.INPUT_BORDER
            }
            ModernUiRenderer.drawRoundedRect(
                guiGraphics,
                inputRect[0],
                inputRect[1],
                inputRect[2],
                inputRect[3],
                UiTheme.RADIUS_BUTTON,
                UiTheme.INPUT_BG
            )
            ModernUiRenderer.drawRoundedOutline(
                guiGraphics,
                inputRect[0],
                inputRect[1],
                inputRect[2],
                inputRect[3],
                UiTheme.RADIUS_BUTTON,
                1.0f,
                frameBorder
            )
            val hintKey = if (activeCond?.type == ConditionType.PLAYER_STATE) {
                "easykeybind.smart_screen.target_hint.player_state"
            } else {
                "easykeybind.smart_screen.target_hint"
            }
            box.setHint(Component.translatable(hintKey).withStyle(ChatFormatting.DARK_GRAY))
            box.setTextColor(if (inputValid) UiTheme.TEXT_PRIMARY else UiTheme.RED_BRIGHT)
            box.x = inputRect[0] + 5
            box.y = inputRect[1] + (inputRect[3] - font.lineHeight) / 2 + 1
            box.width = (inputRect[2] - 10).coerceAtLeast(24)
            box.height = inputRect[3] - 2
            box.visible = true
            guiGraphics.flush()
            box.render(guiGraphics, mouseX, mouseY, partialTick)
            if (!inputValid && inputHover) {
                pendingTooltipLines = font.split(
                    Component.translatable("easykeybind.smart_screen.invalid_target_tooltip", box.value.trim()),
                    220
                )
            }
        } else if (box != null) {
            box.visible = false
        }

        // Autocomplete dropdown & floating popovers above everything
        if (isAutocompleteOpen()) {
            renderAutocompleteDropdown(guiGraphics, mouseX, mouseY)
        }
        addRulePopover?.let { renderAddRulePopover(guiGraphics, it, mouseX, mouseY) }
        recentGuiPopover?.let { renderRecentGuiPopover(guiGraphics, it, mouseX, mouseY) }
        heldTagsPopover?.let { renderHeldTagsPopover(guiGraphics, it, mouseX, mouseY) }

        pendingTooltipLines?.let { lines ->
            guiGraphics.flush()
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate(0f, 0f, 460f)
            guiGraphics.renderTooltip(font, lines, mouseX, mouseY)
            guiGraphics.flush()
            guiGraphics.pose().popPose()
        }
    }

    private fun renderHeader(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        val x = panelX
        val y = panelY
        val w = panelW

        ModernUiRenderer.drawDivider(guiGraphics, x + 6, y + headerH - 1, w - 12)

        // Close button (top-right)
        val closeSize = 16
        val closeX = x + w - 10 - closeSize
        val closeY = y + (headerH - closeSize) / 2
        val closeHovered = mouseX in closeX..(closeX + closeSize) && mouseY in closeY..(closeY + closeSize)
        val closeT = hoverAnimator.step("smart_close", closeHovered, lastDt)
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
            scale = 0.92f
        )
        ModernUiRenderer.drawVectorCross(
            guiGraphics = guiGraphics,
            cx = closeX + closeSize * 0.5f,
            cy = closeY + closeSize * 0.5f,
            size = 6.0f,
            thickness = 1.45f,
            color = ModernUiRenderer.lerpColor(closeT, UiTheme.TEXT_SECONDARY, UiTheme.TEXT_PRIMARY)
        )
        headerClickRegions += ClickRegion(closeX, closeY, closeSize, closeSize) { cancelAndClose() }

        // Live Preview: VISIBLE / HIDDEN pill badge
        val previewVisible = SmartRuleEvaluator.evaluate(buildDraftRule(), previewContext)
        val previewText = Component.translatable(
            if (previewVisible) "easykeybind.smart_screen.preview.visible" else "easykeybind.smart_screen.preview.hidden"
        ).string
        val previewScale = 0.76f
        val previewW = (font.width(previewText) * previewScale).roundToInt() + 20
        val previewH = 16
        val previewX = closeX - 8 - previewW
        val previewY = y + (headerH - previewH) / 2
        val previewFill = if (previewVisible) UiTheme.EMERALD_FILL_SOFT else UiTheme.RED_FILL_SOFT
        val previewBorder = if (previewVisible) UiTheme.EMERALD_BORDER else UiTheme.RED_BORDER
        val previewDot = if (previewVisible) UiTheme.EMERALD_BRIGHT else UiTheme.RED_BRIGHT
        val previewColor = if (previewVisible) UiTheme.EMERALD_TEXT else UiTheme.RED_TEXT
        val pillR = min(UiTheme.RADIUS_PILL, previewH * 0.5f)
        ModernUiRenderer.drawRoundedRect(guiGraphics, previewX, previewY, previewW, previewH, pillR, previewFill)
        ModernUiRenderer.drawRoundedOutline(guiGraphics, previewX, previewY, previewW, previewH, pillR, 1.0f, previewBorder)
        RadialRenderUtils.drawSmoothCircle(
            guiGraphics = guiGraphics,
            centerX = previewX + 7.5f,
            centerY = previewY + previewH * 0.5f,
            radius = 2.3f,
            argbColor = previewDot
        )
        RadialRenderUtils.drawScaledCenteredText(
            guiGraphics,
            font,
            previewText,
            previewX + 8 + (previewW - 8) * 0.5f,
            previewY + previewH * 0.5f + 0.4f,
            previewScale,
            previewColor,
            false
        )

        // Current key mini-keycap badge
        val capScale = 0.78f
        val capLabel = RadialRenderUtils.ellipsize(font, keycapText, 78)
        val capW = max(20, (font.width(capLabel) * capScale).roundToInt() + 10)
        val capH = 15
        val capX = previewX - 8 - capW
        val capY = y + (headerH - capH) / 2
        ModernUiRenderer.drawModernKeycap(
            guiGraphics = guiGraphics,
            x = capX,
            y = capY,
            w = capW,
            h = capH,
            radius = UiTheme.RADIUS_KEYCAP,
            topFill = 0xFF152238.toInt(),
            skirtFill = 0xFF0A101C.toInt(),
            borderColor = UiTheme.CYAN_BORDER
        )
        RadialRenderUtils.drawScaledCenteredComponent(
            guiGraphics,
            font,
            Component.literal(capLabel).withStyle(ChatFormatting.BOLD),
            capX + capW * 0.5f,
            capY + (capH - 2) * 0.5f + 0.5f,
            capScale,
            UiTheme.TEXT_PRIMARY,
            false
        )

        // Left: Mod icon(s) + Action/Group Name + Subtitle
        val iconSize = 20
        val iconCenterX = x + 12 + iconSize / 2
        val iconCenterY = y + headerH / 2
        if (isGroupTarget) {
            renderStackedGroupIcons(
                guiGraphics = guiGraphics,
                members = groupMembers,
                centerX = iconCenterX,
                centerY = iconCenterY,
                maxBoxSize = iconSize
            )
        } else {
            RadialRenderUtils.drawInscribedModIcon(
                guiGraphics = guiGraphics,
                icon = ModIconCache.getIcon(binding.modId),
                centerX = iconCenterX,
                centerY = iconCenterY,
                maxBoxW = iconSize,
                maxBoxH = iconSize,
                alpha = 1.0f
            )
        }

        val textLeft = x + 12 + iconSize + 8
        var titleX = textLeft
        if (isGroupTarget) {
            val groupBadge = Component.translatable("easykeybind.smart_screen.group_badge").string
            val badgeScale = 0.64f
            val badgeW = (font.width(groupBadge) * badgeScale).roundToInt() + 10
            val badgeH = 11
            ModernUiRenderer.drawPillBadge(
                guiGraphics = guiGraphics,
                font = font,
                text = groupBadge,
                x = titleX,
                y = y + 8,
                w = badgeW,
                h = badgeH,
                bgColor = UiTheme.PURPLE_FILL_SOFT,
                borderColor = UiTheme.PURPLE_BORDER,
                textColor = UiTheme.PURPLE_TEXT,
                scale = badgeScale
            )
            titleX += badgeW + 5
        }

        val maxTitleW = (capX - 10 - titleX).coerceAtLeast(36)
        val rawTitle = if (isGroupTarget) {
            groupDisplayName.ifBlank {
                val combined = groupMembers.take(2).joinToString(" + ") { Component.translatable(it.id).string }
                if (groupMembers.size > 2) "$combined..." else combined
            }
        } else {
            Component.translatable(binding.id).string
        }
        val actionTitle = RadialRenderUtils.ellipsize(font, rawTitle, maxTitleW)
        guiGraphics.drawString(font, actionTitle, titleX, y + 9, UiTheme.TEXT_PRIMARY, false)

        val maxSubW = (capX - 10 - textLeft).coerceAtLeast(48)
        val screenSubtitle = if (isGroupTarget) {
            val modsList = groupMembers.map { it.modDisplayName }.distinct()
            val distinctModsText = if (modsList.size <= 2) {
                modsList.joinToString(", ")
            } else {
                modsList.take(2).joinToString(", ") + " +${modsList.size - 2}"
            }
            Component.translatable(
                "easykeybind.smart_screen.group_subtitle",
                groupMembers.size,
                distinctModsText
            ).string
        } else {
            Component.translatable(
                "easykeybind.smart_screen.subtitle",
                binding.modDisplayName
            ).string
        }
        val clippedSub = RadialRenderUtils.ellipsize(font, screenSubtitle, (maxSubW / 0.76f).toInt().coerceAtLeast(32))
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(textLeft.toFloat(), (y + 22).toFloat(), 0f)
        guiGraphics.pose().scale(0.76f, 0.76f, 1f)
        guiGraphics.drawString(font, clippedSub, 0, 0, UiTheme.TEXT_MUTED, false)
        guiGraphics.pose().popPose()
    }

    private fun renderStackedGroupIcons(
        guiGraphics: GuiGraphics,
        members: List<KeyBindingSnapshot>,
        centerX: Int,
        centerY: Int,
        maxBoxSize: Int
    ) {
        val picked = ArrayList<KeyBindingSnapshot>(min(3, members.size))
        val seenMods = HashSet<String>()
        for (member in members) {
            if (seenMods.add(member.modId)) {
                picked.add(member)
                if (picked.size >= 3) break
            }
        }
        if (picked.size < 3) {
            for (member in members) {
                if (member !in picked) {
                    picked.add(member)
                    if (picked.size >= 3) break
                }
            }
        }
        if (picked.size <= 1) {
            val modId = picked.firstOrNull()?.modId ?: binding.modId
            RadialRenderUtils.drawInscribedModIcon(
                guiGraphics = guiGraphics,
                icon = ModIconCache.getIcon(modId),
                centerX = centerX,
                centerY = centerY,
                maxBoxW = maxBoxSize,
                maxBoxH = maxBoxSize,
                alpha = 1.0f
            )
            return
        }
        val layerSize = (maxBoxSize * 0.76f).roundToInt().coerceIn(9, maxBoxSize)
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
                0xEA090D16.toInt()
            )
            ModernUiRenderer.drawRoundedOutline(
                guiGraphics,
                bgX,
                bgY,
                bgS,
                bgS,
                2.5f,
                1.0f,
                if (idx == 0) UiTheme.PURPLE_BORDER else UiTheme.PANEL_BORDER
            )
            RadialRenderUtils.drawInscribedModIcon(
                guiGraphics = guiGraphics,
                icon = ModIconCache.getIcon(member.modId),
                centerX = cx,
                centerY = cy,
                maxBoxW = layerSize,
                maxBoxH = layerSize,
                alpha = layerFade
            )
        }
    }

    private fun renderToolbar(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        val x = panelX
        val y = panelY + headerH
        val w = panelW

        ModernUiRenderer.drawDivider(guiGraphics, x + 8, y + toolbarH - 1, w - 16)

        // "+ Add Group" button on right
        val addGroupLabel = Component.translatable("easykeybind.smart_screen.add_group").string
        val btnScale = 0.78f
        val btnW = (font.width(addGroupLabel) * btnScale).roundToInt() + 14
        val btnH = 16
        val btnX = x + w - 12 - btnW
        val btnY = y + (toolbarH - btnH) / 2
        val hovered = mouseX in btnX..(btnX + btnW) && mouseY in btnY..(btnY + btnH)
        val addT = hoverAnimator.step("smart_add_group", hovered, lastDt)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = btnX,
            y = btnY,
            w = btnW,
            h = btnH,
            radius = UiTheme.RADIUS_BUTTON,
            label = addGroupLabel,
            hoverT = addT,
            fillNormal = UiTheme.CYAN_FILL_SOFT,
            fillHover = UiTheme.CYAN_FILL_HOVER,
            borderNormal = UiTheme.CYAN_BORDER,
            borderHover = UiTheme.CYAN_ACCENT,
            textNormal = UiTheme.CYAN_TEXT,
            textHover = UiTheme.TEXT_PRIMARY,
            scale = btnScale
        )
        headerClickRegions += ClickRegion(btnX, btnY, btnW, btnH) {
            commitActiveEditBox()
            closeAllPopovers()
            draftGroups += MutableGroup(scope = RuleScope.ANY)
            scrollToBottomNextFrame = true
        }

        // Left: Logic hint
        val hintText = Component.translatable("easykeybind.smart_screen.logic_hint").string
        val maxHintW = ((btnX - 10 - (x + 12)) / 0.74f).toInt().coerceAtLeast(40)
        val clippedHint = RadialRenderUtils.ellipsize(font, hintText, maxHintW)
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate((x + 12).toFloat(), (y + 9).toFloat(), 0f)
        guiGraphics.pose().scale(0.74f, 0.74f, 1f)
        guiGraphics.drawString(font, clippedHint, 0, 0, UiTheme.TEXT_MUTED, false)
        guiGraphics.pose().popPose()
    }

    private fun renderBody(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        val viewW = (bodyRight - bodyLeft).coerceAtLeast(120)
        val viewH = (bodyBottom - bodyTop).coerceAtLeast(60)
        val popoversBlockingHover = isAnyPopoverOpen() || isAutocompleteOpen()

        guiGraphics.flush()
        guiGraphics.enableScissor(bodyLeft - 2, bodyTop, bodyRight + 6, bodyBottom)

        var curY = bodyTop + 6 - bodyScroll.intOffset
        val contentStartY = curY

        if (draftGroups.isEmpty()) {
            val emptyCardH = 74
            val cardY = bodyTop + ((viewH - emptyCardH) / 2).coerceAtLeast(10)
            ModernUiRenderer.drawRoundedRect(
                guiGraphics,
                bodyLeft + 12,
                cardY,
                viewW - 24,
                emptyCardH,
                UiTheme.RADIUS_CARD,
                UiTheme.CARD_BG
            )
            ModernUiRenderer.drawRoundedOutline(
                guiGraphics,
                bodyLeft + 12,
                cardY,
                viewW - 24,
                emptyCardH,
                UiTheme.RADIUS_CARD,
                1.0f,
                UiTheme.PANEL_BORDER
            )
            val emptyTitle = Component.translatable("easykeybind.smart_screen.empty_title").string
            val emptyDesc = Component.translatable("easykeybind.smart_screen.empty_desc").string
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics,
                font,
                emptyTitle,
                bodyLeft + viewW * 0.5f,
                cardY + 16f,
                0.90f,
                UiTheme.TEXT_PRIMARY,
                false
            )
            val descClipped = RadialRenderUtils.ellipsize(font, emptyDesc, ((viewW - 44) / 0.74f).toInt().coerceAtLeast(40))
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics,
                font,
                descClipped,
                bodyLeft + viewW * 0.5f,
                cardY + 30f,
                0.74f,
                UiTheme.TEXT_MUTED,
                false
            )
            val ctaLabel = Component.translatable("easykeybind.smart_screen.add_first_group").string
            val ctaW = (font.width(ctaLabel) * 0.80f).roundToInt() + 18
            val ctaH = 18
            val ctaX = bodyLeft + (viewW - ctaW) / 2
            val ctaY = cardY + 46
            val ctaHover = !popoversBlockingHover && mouseX in ctaX..(ctaX + ctaW) && mouseY in ctaY..(ctaY + ctaH)
            val ctaT = hoverAnimator.step("smart_first_group", ctaHover, lastDt)
            ModernUiRenderer.drawModernButton(
                guiGraphics = guiGraphics,
                font = font,
                x = ctaX,
                y = ctaY,
                w = ctaW,
                h = ctaH,
                radius = UiTheme.RADIUS_BUTTON,
                label = ctaLabel,
                hoverT = ctaT,
                fillNormal = UiTheme.CYAN_FILL_SOFT,
                fillHover = UiTheme.CYAN_FILL_HOVER,
                borderNormal = UiTheme.CYAN_BORDER,
                borderHover = UiTheme.CYAN_ACCENT,
                textNormal = UiTheme.CYAN_TEXT,
                textHover = UiTheme.TEXT_PRIMARY,
                scale = 0.80f
            )
            registerBodyClick(ctaX, ctaY, ctaW, ctaH) {
                draftGroups += MutableGroup(scope = RuleScope.ANY)
            }
            curY = cardY + emptyCardH + 10
        } else {
            for (groupIdx in draftGroups.indices) {
                val group = draftGroups[groupIdx]
                if (groupIdx > 0) {
                    // Subtle OR pill divider between groups
                    val divY = curY + 5
                    val orLabel = Component.translatable("easykeybind.smart_screen.or").string
                    val orW = (font.width(orLabel) * 0.72f).roundToInt() + 14
                    val orX = bodyLeft + (viewW - orW) / 2
                    ModernUiRenderer.drawDivider(guiGraphics, bodyLeft + 16, divY + 5, (orX - 6 - (bodyLeft + 16)).coerceAtLeast(4))
                    ModernUiRenderer.drawDivider(guiGraphics, orX + orW + 6, divY + 5, (bodyRight - 16 - (orX + orW + 6)).coerceAtLeast(4))
                    ModernUiRenderer.drawPillBadge(
                        guiGraphics = guiGraphics,
                        font = font,
                        text = orLabel,
                        x = orX,
                        y = divY,
                        w = orW,
                        h = 11,
                        bgColor = UiTheme.CYAN_FILL_SOFT,
                        borderColor = UiTheme.CYAN_BORDER,
                        textColor = UiTheme.CYAN_TEXT,
                        scale = 0.72f
                    )
                    curY += 20
                }

                curY = renderGroupCard(guiGraphics, groupIdx, group, bodyLeft, curY, viewW, mouseX, mouseY, popoversBlockingHover)
                curY += UiTheme.CARD_GAP
            }
        }

        val totalContentH = (curY - contentStartY) + 12
        bodyScroll.setMaxScroll(totalContentH - viewH)
        if (scrollToBottomNextFrame) {
            bodyScroll.setTarget(bodyScroll.maxScroll.toFloat())
            scrollToBottomNextFrame = false
        }

        guiGraphics.flush()
        guiGraphics.disableScissor()

        // Modern rounded scrollbar on the right edge if scrollable
        if (bodyScroll.maxScroll > 0) {
            scrollbarTrackX = panelX + panelW - 7
            scrollbarTrackY = bodyTop + 4
            scrollbarTrackH = (viewH - 8).coerceAtLeast(24)
            val hoverScroll = isDraggingScrollbar || (
                mouseX in (scrollbarTrackX - 3)..(scrollbarTrackX + 6) &&
                    mouseY in scrollbarTrackY..(scrollbarTrackY + scrollbarTrackH)
                )
            val ratio = viewH.toFloat() / (viewH + bodyScroll.maxScroll).toFloat()
            val (thumbY, thumbH) = ModernUiRenderer.drawModernScrollbar(
                guiGraphics = guiGraphics,
                x = scrollbarTrackX,
                y = scrollbarTrackY,
                h = scrollbarTrackH,
                scrollOffset = bodyScroll.intOffset,
                maxScroll = bodyScroll.maxScroll,
                contentRatio = ratio,
                active = hoverScroll
            )
            scrollbarThumbY = thumbY
            scrollbarThumbH = thumbH
        }
    }

    private fun renderGroupCard(
        guiGraphics: GuiGraphics,
        groupIdx: Int,
        group: MutableGroup,
        cardX: Int,
        cardY: Int,
        cardW: Int,
        mouseX: Int,
        mouseY: Int,
        blockHover: Boolean
    ): Int {
        val innerX = cardX + 8
        val innerW = (cardW - 16).coerceAtLeast(100)
        val groupHeaderH = 22

        // Pre-measure height so we can paint card background first
        val measuredBodyH = measureGroupBodyHeight(group, innerW)
        val cardH = groupHeaderH + measuredBodyH + 8

        val immutableGroup = group.toImmutable()
        val scopeMatches = SmartRuleEvaluator.matchesScope(group.scope, previewContext.isScreenOpen)
        val groupMatches = !immutableGroup.isEmpty && SmartRuleEvaluator.evaluateGroup(immutableGroup, previewContext)
        val borderColor = when {
            groupMatches -> UiTheme.EMERALD_BORDER
            !scopeMatches -> UiTheme.PANEL_BORDER_SUBTLE
            else -> UiTheme.PANEL_BORDER
        }
        val scopeAccent = when (group.scope) {
            RuleScope.GUI -> UiTheme.TEAL_ACCENT
            RuleScope.IN_GAME -> UiTheme.EMERALD_ACCENT
            RuleScope.ANY -> UiTheme.CYAN_ACCENT
        }

        if (cardY + cardH >= bodyTop - 4 && cardY <= bodyBottom + 4) {
            ModernUiRenderer.drawSubPanel(
                guiGraphics = guiGraphics,
                x = cardX,
                y = cardY,
                w = cardW,
                h = cardH,
                radius = UiTheme.RADIUS_SUBPANEL,
                fillColor = UiTheme.SUBPANEL_BG,
                borderColor = borderColor
            )
            // 3px scope-colored left accent stripe inside rounded bounds
            ModernUiRenderer.drawRoundedRect(
                guiGraphics,
                cardX + 2,
                cardY + 5,
                3,
                (cardH - 10).coerceAtLeast(4),
                1.5f,
                scopeAccent
            )
            // Group header hairline divider
            ModernUiRenderer.drawDivider(guiGraphics, cardX + 8, cardY + groupHeaderH - 1, cardW - 14)

            // Left: Group # + status tag
            val groupLabel = Component.translatable("easykeybind.smart_screen.group_title", groupIdx + 1).string
            guiGraphics.drawString(font, groupLabel, innerX, cardY + 7, UiTheme.TEXT_PRIMARY, false)
            val titleW = font.width(groupLabel)

            // Live group status tag (vector indicator + crisp label)
            val (statusText, statusColor) = when {
                group.conditions.isEmpty() -> Component.translatable("easykeybind.smart_screen.group_empty_tag").string to UiTheme.TEXT_MUTED
                !scopeMatches -> Component.translatable("easykeybind.smart_screen.scope_inactive").string to UiTheme.AMBER_ACCENT
                groupMatches -> Component.translatable("easykeybind.smart_screen.match_yes").string to UiTheme.EMERALD_BRIGHT
                else -> Component.translatable("easykeybind.smart_screen.match_no").string to UiTheme.TEXT_SECONDARY
            }
            var statusX = innerX + titleW + 7
            if (group.conditions.isNotEmpty() && scopeMatches) {
                val dotCy = cardY + 10.5f
                if (groupMatches) {
                    RadialRenderUtils.drawSmoothCircle(guiGraphics, statusX + 2.2f, dotCy, 2.2f, UiTheme.EMERALD_BRIGHT)
                } else {
                    RadialRenderUtils.drawSmoothArcRing(guiGraphics, statusX + 2.2f, dotCy, 2.2f, 1.0f, 0.0, kotlin.math.PI * 2.0, UiTheme.TEXT_MUTED)
                }
                statusX += 7
            }
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate(statusX.toFloat(), (cardY + 8).toFloat(), 0f)
            guiGraphics.pose().scale(0.70f, 0.70f, 1f)
            guiGraphics.drawString(font, statusText, 0, 0, statusColor, false)
            guiGraphics.pose().popPose()

            // Right: Delete Group button
            val delSize = 14
            val delX = cardX + cardW - 6 - delSize
            val delY = cardY + 4
            val delHover = !blockHover && mouseX in delX..(delX + delSize) && mouseY in delY..(delY + delSize) && mouseY in bodyTop..bodyBottom
            val delT = hoverAnimator.step("smart_del_grp_$groupIdx", delHover, lastDt)
            ModernUiRenderer.drawModernButton(
                guiGraphics = guiGraphics,
                font = font,
                x = delX,
                y = delY,
                w = delSize,
                h = delSize,
                radius = UiTheme.RADIUS_BUTTON,
                label = "",
                hoverT = delT,
                fillNormal = UiTheme.CARD_BG_SOFT,
                fillHover = UiTheme.RED_FILL_HOVER,
                borderNormal = UiTheme.PANEL_BORDER_SUBTLE,
                borderHover = UiTheme.RED_BORDER,
                textNormal = UiTheme.RED_TEXT,
                textHover = UiTheme.TEXT_PRIMARY,
                scale = 0.85f
            )
            ModernUiRenderer.drawVectorCross(
                guiGraphics = guiGraphics,
                cx = delX + delSize * 0.5f,
                cy = delY + delSize * 0.5f,
                size = 5.0f,
                thickness = 1.35f,
                color = ModernUiRenderer.lerpColor(delT, UiTheme.RED_TEXT, UiTheme.TEXT_PRIMARY)
            )
            registerBodyClick(delX, delY, delSize, delSize) {
                commitActiveEditBox()
                activeInputTarget = null
                closeAllPopovers()
                if (groupIdx in draftGroups.indices) {
                    draftGroups.removeAt(groupIdx)
                }
            }

            // "+ Add Rule" button
            val addRuleLabel = Component.translatable("easykeybind.smart_screen.add_rule").string
            val addW = (font.width(addRuleLabel) * 0.72f).roundToInt() + 12
            val addH = 14
            val addX = delX - 5 - addW
            val addY = cardY + 4
            val addHover = !blockHover && mouseX in addX..(addX + addW) && mouseY in addY..(addY + addH) && mouseY in bodyTop..bodyBottom
            val isAddPopoverOpen = addRulePopover?.groupIdx == groupIdx
            val addT = hoverAnimator.step("smart_add_rule_$groupIdx", addHover || isAddPopoverOpen, lastDt)
            ModernUiRenderer.drawModernButton(
                guiGraphics = guiGraphics,
                font = font,
                x = addX,
                y = addY,
                w = addW,
                h = addH,
                radius = UiTheme.RADIUS_BUTTON,
                label = addRuleLabel,
                hoverT = addT,
                fillNormal = UiTheme.CYAN_FILL_SOFT,
                fillHover = UiTheme.CYAN_FILL_HOVER,
                borderNormal = UiTheme.CYAN_BORDER,
                borderHover = UiTheme.CYAN_ACCENT,
                textNormal = UiTheme.CYAN_TEXT,
                textHover = UiTheme.TEXT_PRIMARY,
                scale = 0.72f
            )
            registerBodyClick(addX, addY, addW, addH) {
                commitActiveEditBox()
                val wasSame = addRulePopover?.groupIdx == groupIdx
                closeAllPopovers()
                if (!wasSame) {
                    addRuleScroll.jumpTo(0f)
                    addRulePopover = AddRulePopover(groupIdx = groupIdx, anchorX = addX, anchorY = addY + addH + 2)
                }
            }

            // Scope selector pills [ANY] [IN_GAME] [GUI] to the left of "+ Add Rule"
            var scopeRightX = addX - 8
            for (scope in RuleScope.entries.reversed()) {
                val lbl = scope.badgeLabel
                val pw = (font.width(lbl) * 0.68f).roundToInt() + 10
                val px = scopeRightX - pw
                val py = cardY + 4
                val ph = 14
                val selected = group.scope == scope
                val pHover = !blockHover && mouseX in px..(px + pw) && mouseY in py..(py + ph) && mouseY in bodyTop..bodyBottom
                val pT = hoverAnimator.step("smart_scope_${groupIdx}_${scope.name}", pHover, lastDt)
                val (pFill, pBorder, pTxt) = when {
                    selected && scope == RuleScope.GUI -> Triple(UiTheme.TEAL_FILL_SOFT, UiTheme.TEAL_BORDER, UiTheme.TEAL_TEXT)
                    selected && scope == RuleScope.IN_GAME -> Triple(UiTheme.EMERALD_FILL_SOFT, UiTheme.EMERALD_BORDER, UiTheme.EMERALD_TEXT)
                    selected -> Triple(UiTheme.CYAN_FILL_SOFT, UiTheme.CYAN_BORDER, UiTheme.CYAN_TEXT)
                    else -> Triple(
                        ModernUiRenderer.lerpColor(pT, UiTheme.INPUT_BG, UiTheme.CARD_BG_HOVER),
                        ModernUiRenderer.lerpColor(pT, UiTheme.PANEL_BORDER_SUBTLE, UiTheme.CARD_BORDER_HOVER),
                        ModernUiRenderer.lerpColor(pT, UiTheme.TEXT_MUTED, UiTheme.TEXT_PRIMARY)
                    )
                }
                val pillR = min(UiTheme.RADIUS_PILL, ph * 0.5f)
                ModernUiRenderer.drawRoundedRect(guiGraphics, px, py, pw, ph, pillR, pFill)
                ModernUiRenderer.drawRoundedOutline(guiGraphics, px, py, pw, ph, pillR, 1.0f, pBorder)
                RadialRenderUtils.drawScaledCenteredText(
                    guiGraphics,
                    font,
                    lbl,
                    px + pw * 0.5f,
                    py + ph * 0.5f + 0.5f,
                    0.68f,
                    pTxt,
                    false
                )
                registerBodyClick(px, py, pw, ph) {
                    group.scope = scope
                }
                scopeRightX = px - 3
            }
        }

        // Render conditions inside group
        var curY = cardY + groupHeaderH + 5
        if (group.conditions.isEmpty()) {
            val emptyHint = Component.translatable("easykeybind.smart_screen.group_no_rules").string
            if (curY + 14 >= bodyTop && curY <= bodyBottom) {
                guiGraphics.pose().pushPose()
                guiGraphics.pose().translate((innerX + 2).toFloat(), (curY + 3).toFloat(), 0f)
                guiGraphics.pose().scale(0.74f, 0.74f, 1f)
                guiGraphics.drawString(font, emptyHint, 0, 0, 0xFF64748B.toInt(), false)
                guiGraphics.pose().popPose()
            }
            curY += 16
        } else {
            for (condIdx in group.conditions.indices) {
                if (condIdx > 0) {
                    if (curY + 12 >= bodyTop && curY <= bodyBottom) {
                        val andLabel = Component.translatable("easykeybind.smart_screen.and").string
                        guiGraphics.pose().pushPose()
                        guiGraphics.pose().translate((innerX + 8).toFloat(), (curY + 2).toFloat(), 0f)
                        guiGraphics.pose().scale(0.66f, 0.66f, 1f)
                        guiGraphics.drawString(font, andLabel, 0, 0, 0xFF64748B.toInt(), false)
                        guiGraphics.pose().popPose()
                    }
                    curY += 11
                }
                curY = renderConditionCard(
                    guiGraphics,
                    groupIdx,
                    condIdx,
                    group.conditions[condIdx],
                    innerX,
                    curY,
                    innerW,
                    mouseX,
                    mouseY,
                    blockHover
                )
            }
        }

        return cardY + cardH
    }

    private fun measureGroupBodyHeight(group: MutableGroup, innerW: Int): Int {
        if (group.conditions.isEmpty()) return 21
        var h = 5
        group.conditions.forEachIndexed { idx, cond ->
            if (idx > 0) h += 11
            h += measureConditionHeight(cond, innerW)
        }
        return h
    }

    private fun measureConditionHeight(cond: MutableCondition, cardW: Int): Int {
        val innerW = (cardW - 18).coerceAtLeast(80)
        val headerRowH = 20
        val extraSliderH = if (
            (cond.type == ConditionType.ENTITY_TARGET_NEARBY && cond.entityMode == EntityCheckMode.NEARBY) ||
            (cond.type == ConditionType.BLOCK && cond.blockMode == BlockCheckMode.NEARBY)
        ) 18 else 0
        val chipsRows = countChipRows(cond.targets, innerW)
        val chipsH = max(16, chipsRows * 16)
        val inputAndQuickH = measureQuickAddRowHeight(cond, innerW)
        return 5 + headerRowH + extraSliderH + 3 + chipsH + 4 + inputAndQuickH + 6
    }

    private fun countChipRows(targets: List<String>, maxW: Int): Int {
        if (targets.isEmpty()) return 1
        var rows = 1
        var x = 0
        for (token in targets) {
            val w = (font.width(token) * 0.72f).roundToInt() + 18
            if (x > 0 && x + w > maxW) {
                rows++
                x = w + 4
            } else {
                x += w + 4
            }
        }
        return rows
    }

    private fun getHeldTagsForCondition(cond: MutableCondition): List<String> {
        val items = when (cond.type) {
            ConditionType.HOLDING_ITEM -> when (cond.handFilter) {
                HandFilter.MAIN_HAND -> listOfNotNull(previewContext.mainHandItem)
                HandFilter.OFF_HAND -> listOfNotNull(previewContext.offHandItem)
                HandFilter.EITHER_HAND -> listOfNotNull(previewContext.mainHandItem, previewContext.offHandItem)
            }
            ConditionType.INVENTORY_CURIOS -> buildList {
                previewContext.hoveredSlotItem?.let { add(it) }
                previewContext.mainHandItem?.let { add(it) }
                previewContext.offHandItem?.let { add(it) }
            }
            else -> emptyList()
        }
        return items.flatMap { it.tags }.distinct().sorted()
    }

    private fun buildQuickAddButtons(cond: MutableCondition): List<Pair<String, () -> Unit>> {
        val list = mutableListOf<Pair<String, () -> Unit>>()
        val seenLabels = HashSet<String>()
        val ownMod = primaryTargetModId.takeIf { it != "minecraft" && it != "unknown" }

        fun addToken(token: String) {
            val normalized = if (cond.type == ConditionType.GUI_SCREEN && !token.startsWith("#")) token else token.lowercase()
            if (cond.targets.none { it.equals(normalized, ignoreCase = true) }) {
                cond.targets += normalized
                updateAutocompleteForCurrentTarget(targetEditBox?.value ?: "")
            }
        }

        fun addQuick(label: String, token: String) {
            if (seenLabels.add(label.lowercase())) {
                list += label to { addToken(token) }
            }
        }

        fun addModQuick(modId: String?) {
            val m = modId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "unknown" } ?: return
            val token = if (m == "minecraft") "#vanilla" else "#$m"
            addQuick("+ $token", token)
        }

        when (cond.type) {
            ConditionType.HOLDING_ITEM -> {
                val held = when (cond.handFilter) {
                    HandFilter.MAIN_HAND -> previewContext.mainHandItem
                    HandFilter.OFF_HAND -> previewContext.offHandItem
                    HandFilter.EITHER_HAND -> previewContext.mainHandItem ?: previewContext.offHandItem
                }
                if (held != null) {
                    addQuick(Component.translatable("easykeybind.smart_screen.quick.held_item").string, held.itemId)
                    addModQuick(held.modId)
                }
                if (ownMod != null) {
                    addQuick(Component.translatable("easykeybind.smart_screen.quick.bind_mod", ownMod).string, "#$ownMod")
                }
                addQuick("+ #vanilla", "#vanilla")
            }
            ConditionType.INVENTORY_CURIOS -> {
                val held = previewContext.mainHandItem ?: previewContext.offHandItem
                if (held != null) {
                    addQuick(Component.translatable("easykeybind.smart_screen.quick.held_item").string, held.itemId)
                }
                val hovered = previewContext.hoveredSlotItem
                if (hovered != null) {
                    addQuick(Component.translatable("easykeybind.smart_screen.quick.hovered_item").string, hovered.itemId)
                }
                if (ownMod != null) {
                    addQuick(Component.translatable("easykeybind.smart_screen.quick.bind_mod", ownMod).string, "#$ownMod")
                }
                addQuick("+ #vanilla", "#vanilla")
            }
            ConditionType.RIDING_ENTITY -> {
                val mount = previewContext.ridingEntity
                if (mount != null) {
                    addQuick(Component.translatable("easykeybind.smart_screen.quick.current_mount").string, mount.entityId)
                    addModQuick(mount.modId)
                }
                if (ownMod != null) {
                    addQuick(Component.translatable("easykeybind.smart_screen.quick.bind_mod", ownMod).string, "#$ownMod")
                }
                addQuick("+ #vanilla", "#vanilla")
            }
            ConditionType.GUI_SCREEN -> {
                val cur = previewContext.currentScreen
                if (cur != null) {
                    addQuick(Component.translatable("easykeybind.smart_screen.quick.current_gui").string, cur.simpleName)
                    addModQuick(cur.modId)
                }
                if (ownMod != null) {
                    addQuick(Component.translatable("easykeybind.smart_screen.quick.bind_mod", ownMod).string, "#$ownMod")
                }
                addQuick("+ #vanilla", "#vanilla")
            }
            ConditionType.EFFECTS -> {
                val eff = previewContext.activeEffects.firstOrNull()
                if (eff != null) {
                    addQuick(Component.translatable("easykeybind.smart_screen.quick.active_effect").string, eff.effectId)
                }
                if (ownMod != null) {
                    addQuick(Component.translatable("easykeybind.smart_screen.quick.bind_mod", ownMod).string, "#$ownMod")
                }
                addQuick("+ #vanilla", "#vanilla")
            }
            ConditionType.ENTITY_TARGET_NEARBY -> {
                val target = previewContext.lookedAtEntity
                if (target != null) {
                    addQuick(Component.translatable("easykeybind.smart_screen.quick.target_entity").string, target.entityId)
                    addModQuick(target.modId)
                } else {
                    val nearest = previewContext.nearbyEntities.minByOrNull { it.distance }
                    if (nearest != null) {
                        addQuick(Component.translatable("easykeybind.smart_screen.quick.nearest_entity").string, nearest.entityId)
                    }
                }
                if (ownMod != null) {
                    addQuick(Component.translatable("easykeybind.smart_screen.quick.bind_mod", ownMod).string, "#$ownMod")
                }
                addQuick("+ #vanilla", "#vanilla")
                addQuick(Component.translatable("easykeybind.smart_screen.quick.interactable").string, "#interactable")
            }
            ConditionType.BLOCK -> {
                val targetBlock = previewContext.lookedAtBlock?.takeIf { !it.isAir }
                if (targetBlock != null) {
                    addQuick(Component.translatable("easykeybind.smart_screen.quick.target_block").string, targetBlock.blockId)
                    addModQuick(targetBlock.modId)
                }
                val standingBlock = previewContext.standingOnBlock?.takeIf { !it.isAir }
                if (standingBlock != null) {
                    addQuick(Component.translatable("easykeybind.smart_screen.quick.standing_block").string, standingBlock.blockId)
                    addModQuick(standingBlock.modId)
                }
                if (ownMod != null) {
                    addQuick(Component.translatable("easykeybind.smart_screen.quick.bind_mod", ownMod).string, "#$ownMod")
                }
                addQuick("+ #vanilla", "#vanilla")
                addQuick(Component.translatable("easykeybind.smart_screen.quick.interactable").string, "#interactable")
            }
            ConditionType.PLAYER_STATE -> {
                for (stateToken in TargetMatcher.PRIMARY_PLAYER_STATE_TOKENS) {
                    addQuick("+ $stateToken", stateToken)
                }
            }
        }

        // Universal wildcards available across all categories
        addQuick(Component.translatable("easykeybind.smart_screen.quick.any").string, "#any")
        addQuick(Component.translatable("easykeybind.smart_screen.quick.empty").string, "#empty")

        return list
    }

    private fun measureQuickAddRowHeight(cond: MutableCondition, innerW: Int): Int {
        // Input box (134px) + "+" button (18px) + quick pills wrapping if needed
        var x = 156
        var rows = 1
        val quickButtons = buildQuickAddButtons(cond)
        val hasHeldTagsBtn = getHeldTagsForCondition(cond).isNotEmpty()
        val hasPickGuiBtn = cond.type == ConditionType.GUI_SCREEN
        val allLabels = buildList {
            for ((lbl, _) in quickButtons) add(lbl)
            if (hasHeldTagsBtn) add(Component.translatable("easykeybind.smart_screen.quick.held_tag").string)
            if (hasPickGuiBtn) add(Component.translatable("easykeybind.smart_screen.quick.pick_gui").string)
        }
        for (lbl in allLabels) {
            val w = (font.width(lbl) * 0.68f).roundToInt() + 10
            if (x > 0 && x + w > innerW) {
                rows++
                x = w + 4
            } else {
                x += w + 4
            }
        }
        return rows * 17
    }

    private fun renderConditionCard(
        guiGraphics: GuiGraphics,
        groupIdx: Int,
        condIdx: Int,
        cond: MutableCondition,
        cardX: Int,
        cardY: Int,
        cardW: Int,
        mouseX: Int,
        mouseY: Int,
        blockHover: Boolean
    ): Int {
        val cardH = measureConditionHeight(cond, cardW)
        val visible = cardY + cardH >= bodyTop - 4 && cardY <= bodyBottom + 4
        if (!visible) return cardY + cardH

        val accent = categoryColor(cond.type)
        val tint = categoryFillTint(cond.type)
        val innerX = cardX + 10
        val innerW = (cardW - 18).coerceAtLeast(80)

        ModernUiRenderer.drawRoundedRect(
            guiGraphics,
            cardX,
            cardY,
            cardW,
            cardH,
            UiTheme.RADIUS_CARD,
            UiTheme.CARD_BG_SOFT
        )
        ModernUiRenderer.drawRoundedOutline(
            guiGraphics,
            cardX,
            cardY,
            cardW,
            cardH,
            UiTheme.RADIUS_CARD,
            1.0f,
            UiTheme.PANEL_BORDER_SUBTLE
        )
        // 3px category-colored left accent stripe
        ModernUiRenderer.drawRoundedRect(
            guiGraphics,
            cardX + 2,
            cardY + 5,
            3,
            (cardH - 10).coerceAtLeast(4),
            1.5f,
            accent
        )

        var curY = cardY + 5

        // --- Row 1: Category pill + ALLOW/BLOCK toggle + Mode selector + Match check + Delete ---
        val catLabel = Component.translatable(cond.type.translationKey).string
        val catW = (font.width(catLabel) * 0.72f).roundToInt() + 10
        val row1H = 15
        val row1R = min(UiTheme.RADIUS_PILL, row1H * 0.5f)
        ModernUiRenderer.drawRoundedRect(guiGraphics, innerX, curY, catW, row1H, row1R, tint)
        ModernUiRenderer.drawRoundedOutline(guiGraphics, innerX, curY, catW, row1H, row1R, 1.0f, accent)
        RadialRenderUtils.drawScaledCenteredText(
            guiGraphics,
            font,
            catLabel,
            innerX + catW * 0.5f,
            curY + row1H * 0.5f + 0.5f,
            0.72f,
            UiTheme.TEXT_PRIMARY,
            false
        )

        // Single inverted toggle: ALLOW / REQUIRE (emerald) vs BLOCK / HIDE (red)
        val invLabel = Component.translatable(
            if (cond.inverted) "easykeybind.smart_screen.mode.block" else "easykeybind.smart_screen.mode.allow"
        ).string
        val invW = (font.width(invLabel) * 0.70f).roundToInt() + 10
        val invX = innerX + catW + 5
        val invHover = !blockHover && mouseX in invX..(invX + invW) && mouseY in curY..(curY + row1H) && mouseY in bodyTop..bodyBottom
        val invT = hoverAnimator.step("smart_inv_${groupIdx}_${condIdx}", invHover, lastDt)
        val (invFill, invBorder, invTxt) = if (cond.inverted) {
            Triple(
                ModernUiRenderer.lerpColor(invT, UiTheme.RED_FILL_SOFT, UiTheme.RED_FILL_HOVER),
                ModernUiRenderer.lerpColor(invT, UiTheme.RED_BORDER, UiTheme.RED_BRIGHT),
                ModernUiRenderer.lerpColor(invT, UiTheme.RED_TEXT, UiTheme.TEXT_PRIMARY)
            )
        } else {
            Triple(
                ModernUiRenderer.lerpColor(invT, UiTheme.EMERALD_FILL_SOFT, UiTheme.EMERALD_FILL_HOVER),
                ModernUiRenderer.lerpColor(invT, UiTheme.EMERALD_BORDER, UiTheme.EMERALD_BRIGHT),
                ModernUiRenderer.lerpColor(invT, UiTheme.EMERALD_TEXT, UiTheme.TEXT_PRIMARY)
            )
        }
        ModernUiRenderer.drawRoundedRect(guiGraphics, invX, curY, invW, row1H, row1R, invFill)
        ModernUiRenderer.drawRoundedOutline(guiGraphics, invX, curY, invW, row1H, row1R, 1.0f, invBorder)
        RadialRenderUtils.drawScaledCenteredText(
            guiGraphics,
            font,
            invLabel,
            invX + invW * 0.5f,
            curY + row1H * 0.5f + 0.5f,
            0.70f,
            invTxt,
            false
        )
        registerBodyClick(invX, curY, invW, row1H) {
            cond.inverted = !cond.inverted
        }

        // Delete condition button on far right
        val delSize = 14
        val delX = cardX + cardW - 6 - delSize
        val delY = curY
        val delHover = !blockHover && mouseX in delX..(delX + delSize) && mouseY in delY..(delY + delSize) && mouseY in bodyTop..bodyBottom
        val delT = hoverAnimator.step("smart_del_cond_${groupIdx}_${condIdx}", delHover, lastDt)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = delX,
            y = delY,
            w = delSize,
            h = delSize,
            radius = UiTheme.RADIUS_BUTTON,
            label = "",
            hoverT = delT,
            fillNormal = UiTheme.CARD_BG_SOFT,
            fillHover = UiTheme.RED_FILL_HOVER,
            borderNormal = UiTheme.PANEL_BORDER_SUBTLE,
            borderHover = UiTheme.RED_BORDER,
            textNormal = UiTheme.RED_TEXT,
            textHover = UiTheme.TEXT_PRIMARY,
            scale = 0.84f
        )
        ModernUiRenderer.drawVectorCross(
            guiGraphics = guiGraphics,
            cx = delX + delSize * 0.5f,
            cy = delY + delSize * 0.5f,
            size = 4.8f,
            thickness = 1.35f,
            color = ModernUiRenderer.lerpColor(delT, UiTheme.RED_TEXT, UiTheme.TEXT_PRIMARY)
        )
        registerBodyClick(delX, delY, delSize, delSize) {
            commitActiveEditBox()
            if (activeInputTarget == (groupIdx to condIdx)) {
                activeInputTarget = null
            }
            closeAllPopovers()
            draftGroups.getOrNull(groupIdx)?.conditions?.removeAt(condIdx)
        }

        // Condition live match check icon just left of delete button
        val condMatches = SmartRuleEvaluator.evaluateCondition(cond.toImmutable(), previewContext)
        val iconCx = delX - 8.5f
        val iconCy = curY + 7.0f
        when {
            cond.targets.isEmpty() -> {
                guiGraphics.drawString(font, "!", delX - 10, curY + 3, UiTheme.AMBER_ACCENT, false)
            }
            condMatches -> {
                ModernUiRenderer.drawVectorCheck(guiGraphics, iconCx, iconCy, 6.2f, 1.5f, UiTheme.EMERALD_BRIGHT)
            }
            else -> {
                ModernUiRenderer.drawVectorCross(guiGraphics, iconCx, iconCy, 5.2f, 1.35f, UiTheme.TEXT_MUTED)
            }
        }

        // Mode selector pill(s) between ALLOW/BLOCK and status icon
        val modeStartX = invX + invW + 6
        val modeMaxRight = delX - 16
        val modeHoverKey = "smart_mode_${groupIdx}_${condIdx}"
        when (cond.type) {
            ConditionType.HOLDING_ITEM -> {
                renderCycleOrPills(
                    guiGraphics = guiGraphics,
                    x = modeStartX,
                    y = curY,
                    maxRight = modeMaxRight,
                    height = row1H,
                    options = HandFilter.entries,
                    selected = cond.handFilter,
                    labelFn = { Component.translatable(it.translationKey).string },
                    accent = accent,
                    hoverKeyPrefix = modeHoverKey,
                    mouseX = mouseX,
                    mouseY = mouseY,
                    blockHover = blockHover,
                    onSelect = { cond.handFilter = it }
                )
            }
            ConditionType.INVENTORY_CURIOS -> {
                renderCycleOrPills(
                    guiGraphics = guiGraphics,
                    x = modeStartX,
                    y = curY,
                    maxRight = modeMaxRight,
                    height = row1H,
                    options = InventoryScope.entries,
                    selected = cond.inventoryScope,
                    labelFn = { Component.translatable(it.translationKey).string },
                    accent = accent,
                    hoverKeyPrefix = modeHoverKey,
                    mouseX = mouseX,
                    mouseY = mouseY,
                    blockHover = blockHover,
                    onSelect = { cond.inventoryScope = it }
                )
            }
            ConditionType.ENTITY_TARGET_NEARBY -> {
                renderCycleOrPills(
                    guiGraphics = guiGraphics,
                    x = modeStartX,
                    y = curY,
                    maxRight = modeMaxRight,
                    height = row1H,
                    options = EntityCheckMode.entries,
                    selected = cond.entityMode,
                    labelFn = { Component.translatable(it.translationKey).string },
                    accent = accent,
                    hoverKeyPrefix = modeHoverKey,
                    mouseX = mouseX,
                    mouseY = mouseY,
                    blockHover = blockHover,
                    onSelect = { cond.entityMode = it }
                )
            }
            ConditionType.BLOCK -> {
                renderCycleOrPills(
                    guiGraphics = guiGraphics,
                    x = modeStartX,
                    y = curY,
                    maxRight = modeMaxRight,
                    height = row1H,
                    options = BlockCheckMode.entries,
                    selected = cond.blockMode,
                    labelFn = { Component.translatable(it.translationKey).string },
                    accent = accent,
                    hoverKeyPrefix = modeHoverKey,
                    mouseX = mouseX,
                    mouseY = mouseY,
                    blockHover = blockHover,
                    onSelect = { cond.blockMode = it }
                )
            }
            else -> Unit
        }

        curY += 20

        // Optional radius slider row for ENTITY_TARGET_NEARBY + NEARBY (1..32) or BLOCK + NEARBY (1..16)
        if ((cond.type == ConditionType.ENTITY_TARGET_NEARBY && cond.entityMode == EntityCheckMode.NEARBY) ||
            (cond.type == ConditionType.BLOCK && cond.blockMode == BlockCheckMode.NEARBY)
        ) {
            val maxR = cond.maxRadius()
            val radiusLabel = Component.translatable(
                "easykeybind.smart_screen.radius_label",
                String.format("%.1f", cond.nearbyRadius.coerceIn(1.0, maxR))
            ).string
            val radiusColor = if (cond.type == ConditionType.BLOCK) 0xFFBEF264.toInt() else 0xFFA5B4FC.toInt()
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate(innerX.toFloat(), (curY + 4).toFloat(), 0f)
            guiGraphics.pose().scale(0.74f, 0.74f, 1f)
            guiGraphics.drawString(font, radiusLabel, 0, 0, radiusColor, false)
            guiGraphics.pose().popPose()

            val lblW = (font.width(radiusLabel) * 0.74f).roundToInt() + 10
            val sliderX = innerX + lblW
            val sliderW = min(150, (innerW - lblW - 8).coerceAtLeast(60))
            val sliderY = curY + 5

            val norm = ((cond.nearbyRadius - 1.0) / (maxR - 1.0)).coerceIn(0.0, 1.0).toFloat()
            val sliderHover = !blockHover && mouseX in sliderX..(sliderX + sliderW) &&
                mouseY in (sliderY - 3)..(sliderY + 11) && mouseY in bodyTop..bodyBottom
            val sliderDrag = draggingSlider == (groupIdx to condIdx)
            val sliderT = hoverAnimator.step("smart_slider_${groupIdx}_${condIdx}", sliderHover || sliderDrag, lastDt)
            ModernUiRenderer.drawModernSlider(
                guiGraphics = guiGraphics,
                x = sliderX,
                trackCenterY = sliderY + 4,
                width = sliderW,
                ratio = norm,
                hoverT = sliderT,
                dragging = sliderDrag,
                accentColor = accent
            )
            sliderRegions += SliderRegion(groupIdx, condIdx, sliderX, sliderY - 3, sliderW, 14)
            curY += 18
        }

        curY += 3

        // --- Row 2: Target Chips (auto-wrapping) with registry/tag validation ---
        if (cond.targets.isEmpty()) {
            val emptyMsgKey = if (cond.type == ConditionType.PLAYER_STATE) {
                "easykeybind.smart_screen.no_targets.player_state"
            } else {
                "easykeybind.smart_screen.no_targets"
            }
            val emptyTargetsMsg = Component.translatable(emptyMsgKey).string
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate(innerX.toFloat(), (curY + 4).toFloat(), 0f)
            guiGraphics.pose().scale(0.72f, 0.72f, 1f)
            guiGraphics.drawString(font, emptyTargetsMsg, 0, 0, UiTheme.AMBER_ACCENT, false)
            guiGraphics.pose().popPose()
            curY += 16
        } else {
            var chipX = innerX
            val chipH = 13
            val chipR = min(UiTheme.RADIUS_PILL, chipH * 0.5f)
            var rowStartY = curY
            val targetsSnapshot = cond.targets.toList()
            for (token in targetsSnapshot) {
                val chipW = (font.width(token) * 0.72f).roundToInt() + 18
                if (chipX > innerX && chipX + chipW > innerX + innerW) {
                    chipX = innerX
                    rowStartY += 16
                }
                val isValid = SmartRuleRegistryHelper.isTargetValid(cond.type, token)
                val (cFill, cBorder, cText) = when {
                    !isValid ->
                        Triple(UiTheme.RED_FILL_SOFT, UiTheme.RED_BRIGHT, UiTheme.RED_BRIGHT)
                    token.equals("#any", ignoreCase = true) ||
                        token.equals("#empty", ignoreCase = true) ||
                        token.equals("#interactable", ignoreCase = true) ->
                        Triple(UiTheme.PURPLE_FILL_SOFT, UiTheme.PURPLE_BORDER, UiTheme.PURPLE_TEXT)
                    token.equals("#vanilla", ignoreCase = true) ->
                        Triple(UiTheme.CYAN_FILL_SOFT, UiTheme.CYAN_BORDER, UiTheme.CYAN_TEXT)
                    token.startsWith("#") && ':' in token ->
                        Triple(UiTheme.GOLD_FILL_SOFT, UiTheme.GOLD_BORDER, UiTheme.GOLD_TEXT)
                    token.startsWith("#") ->
                        Triple(UiTheme.CARD_BG_SOFT, accent, UiTheme.TEXT_PRIMARY)
                    else ->
                        Triple(UiTheme.EMERALD_FILL_SOFT, UiTheme.EMERALD_BORDER, UiTheme.EMERALD_TEXT)
                }
                val chipHover = !blockHover && mouseX in chipX..(chipX + chipW) &&
                    mouseY in rowStartY..(rowStartY + chipH) && mouseY in bodyTop..bodyBottom
                val chipT = hoverAnimator.step("smart_chip_${groupIdx}_${condIdx}_$token", chipHover, lastDt)
                if (chipHover && !isValid) {
                    pendingTooltipLines = font.split(
                        Component.translatable("easykeybind.smart_screen.invalid_target_tooltip", token),
                        220
                    )
                }
                val drawFill = ModernUiRenderer.lerpColor(chipT, cFill, UiTheme.RED_FILL_SOFT)
                val drawBorder = ModernUiRenderer.lerpColor(chipT, cBorder, UiTheme.RED_BRIGHT)
                val drawText = if (!isValid && chipHover) UiTheme.RED_TEXT else cText
                ModernUiRenderer.drawRoundedRect(guiGraphics, chipX, rowStartY, chipW, chipH, chipR, drawFill)
                ModernUiRenderer.drawRoundedOutline(guiGraphics, chipX, rowStartY, chipW, chipH, chipR, 1.0f, drawBorder)

                guiGraphics.pose().pushPose()
                guiGraphics.pose().translate((chipX + 5).toFloat(), (rowStartY + 4).toFloat(), 0f)
                guiGraphics.pose().scale(0.72f, 0.72f, 1f)
                guiGraphics.drawString(font, token, 0, 0, drawText, false)
                guiGraphics.pose().popPose()

                ModernUiRenderer.drawVectorCross(
                    guiGraphics = guiGraphics,
                    cx = chipX + chipW - 5.5f,
                    cy = rowStartY + chipH * 0.5f,
                    size = 4.2f,
                    thickness = 1.25f,
                    color = ModernUiRenderer.lerpColor(chipT, UiTheme.TEXT_MUTED, UiTheme.RED_TEXT)
                )

                registerBodyClick(chipX, rowStartY, chipW, chipH) {
                    cond.targets.remove(token)
                    updateAutocompleteForCurrentTarget(targetEditBox?.value ?: "")
                }
                chipX += chipW + 4
            }
            curY = rowStartY + 16
        }

        curY += 4

        // --- Row 3: Inline Input + "+" + Quick-Add Context Pills ---
        val inputW = 132
        val inputH = 14
        val isActiveInput = activeInputTarget == (groupIdx to condIdx)
        if (isActiveInput) {
            activeInputRect = intArrayOf(innerX, curY, inputW, inputH)
        } else {
            val inputHover = !blockHover && mouseX in innerX..(innerX + inputW) &&
                mouseY in curY..(curY + inputH) && mouseY in bodyTop..bodyBottom
            val inT = hoverAnimator.step("smart_in_${groupIdx}_${condIdx}", inputHover, lastDt)
            ModernUiRenderer.drawRoundedRect(
                guiGraphics,
                innerX,
                curY,
                inputW,
                inputH,
                UiTheme.RADIUS_BUTTON,
                UiTheme.INPUT_BG
            )
            ModernUiRenderer.drawRoundedOutline(
                guiGraphics,
                innerX,
                curY,
                inputW,
                inputH,
                UiTheme.RADIUS_BUTTON,
                1.0f,
                ModernUiRenderer.lerpColor(inT, UiTheme.INPUT_BORDER, UiTheme.CYAN_BORDER)
            )
            val phKey = if (cond.type == ConditionType.PLAYER_STATE) {
                "easykeybind.smart_screen.target_hint.player_state"
            } else {
                "easykeybind.smart_screen.target_hint"
            }
            val placeholder = Component.translatable(phKey).string
            val clippedPh = RadialRenderUtils.ellipsize(font, placeholder, ((inputW - 10) / 0.70f).toInt())
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate((innerX + 5).toFloat(), (curY + 4).toFloat(), 0f)
            guiGraphics.pose().scale(0.70f, 0.70f, 1f)
            guiGraphics.drawString(font, clippedPh, 0, 0, UiTheme.TEXT_MUTED, false)
            guiGraphics.pose().popPose()

            registerBodyClick(innerX, curY, inputW, inputH) {
                commitActiveEditBox()
                closeAllPopovers()
                autocompleteDismissed = false
                activeInputTarget = groupIdx to condIdx
                targetEditBox?.let { box ->
                    box.value = ""
                    box.isFocused = true
                    this.focused = box
                }
                updateAutocompleteForCurrentTarget("")
            }
        }

        // "+" button next to input
        val plusX = innerX + inputW + 3
        val plusW = 16
        val plusHover = !blockHover && mouseX in plusX..(plusX + plusW) &&
            mouseY in curY..(curY + inputH) && mouseY in bodyTop..bodyBottom
        val plusT = hoverAnimator.step("smart_plus_${groupIdx}_${condIdx}", plusHover, lastDt)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = plusX,
            y = curY,
            w = plusW,
            h = inputH,
            radius = UiTheme.RADIUS_BUTTON,
            label = "+",
            hoverT = plusT,
            fillNormal = UiTheme.CYAN_FILL_SOFT,
            fillHover = UiTheme.CYAN_FILL_HOVER,
            borderNormal = UiTheme.CYAN_BORDER,
            borderHover = UiTheme.CYAN_ACCENT,
            textNormal = UiTheme.CYAN_TEXT,
            textHover = UiTheme.TEXT_PRIMARY,
            scale = 0.84f
        )
        registerBodyClick(plusX, curY, plusW, inputH) {
            if (isActiveInput) {
                commitActiveEditBox()
            } else {
                closeAllPopovers()
                autocompleteDismissed = false
                activeInputTarget = groupIdx to condIdx
                targetEditBox?.let { box ->
                    box.value = ""
                    box.isFocused = true
                    this.focused = box
                }
                updateAutocompleteForCurrentTarget("")
            }
        }

        // Quick-add pills flowing from plusX + plusW + 5
        var qx = plusX + plusW + 5
        var qy = curY
        val pillR = min(UiTheme.RADIUS_PILL, inputH * 0.5f)
        val quickButtons = buildQuickAddButtons(cond)
        for ((lbl, action) in quickButtons) {
            val qw = (font.width(lbl) * 0.68f).roundToInt() + 10
            if (qx > innerX && qx + qw > innerX + innerW) {
                qx = innerX
                qy += 17
            }
            val qHover = !blockHover && mouseX in qx..(qx + qw) && mouseY in qy..(qy + inputH) && mouseY in bodyTop..bodyBottom
            val qT = hoverAnimator.step("smart_q_${groupIdx}_${condIdx}_$lbl", qHover, lastDt)
            ModernUiRenderer.drawRoundedRect(
                guiGraphics,
                qx,
                qy,
                qw,
                inputH,
                pillR,
                ModernUiRenderer.lerpColor(qT, UiTheme.CARD_BG_SOFT, UiTheme.CYAN_FILL_SOFT)
            )
            ModernUiRenderer.drawRoundedOutline(
                guiGraphics,
                qx,
                qy,
                qw,
                inputH,
                pillR,
                1.0f,
                ModernUiRenderer.lerpColor(qT, UiTheme.PANEL_BORDER, UiTheme.CYAN_BORDER)
            )
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics,
                font,
                lbl,
                qx + qw * 0.5f,
                qy + inputH * 0.5f + 0.5f,
                0.68f,
                ModernUiRenderer.lerpColor(qT, UiTheme.CYAN_TEXT, UiTheme.TEXT_PRIMARY),
                false
            )
            registerBodyClick(qx, qy, qw, inputH) {
                action()
            }
            qx += qw + 4
        }

        // "+ Held Tag" popover button for HOLDING_ITEM / INVENTORY_CURIOS when held/hovered item has tags
        val heldTags = getHeldTagsForCondition(cond)
        if (heldTags.isNotEmpty()) {
            val tagLbl = Component.translatable("easykeybind.smart_screen.quick.held_tag").string
            val tagW = (font.width(tagLbl) * 0.68f).roundToInt() + 17
            if (qx > innerX && qx + tagW > innerX + innerW) {
                qx = innerX
                qy += 17
            }
            val tagHover = !blockHover && mouseX in qx..(qx + tagW) && mouseY in qy..(qy + inputH) && mouseY in bodyTop..bodyBottom
            val isTagsOpen = heldTagsPopover?.let { it.groupIdx == groupIdx && it.condIdx == condIdx } == true
            val tagT = hoverAnimator.step("smart_htag_${groupIdx}_${condIdx}", tagHover || isTagsOpen, lastDt)
            ModernUiRenderer.drawRoundedRect(
                guiGraphics,
                qx,
                qy,
                tagW,
                inputH,
                pillR,
                ModernUiRenderer.lerpColor(tagT, UiTheme.AMBER_FILL_SOFT, UiTheme.AMBER_FILL_HOVER)
            )
            ModernUiRenderer.drawRoundedOutline(
                guiGraphics,
                qx,
                qy,
                tagW,
                inputH,
                pillR,
                1.0f,
                ModernUiRenderer.lerpColor(tagT, UiTheme.AMBER_BORDER, UiTheme.AMBER_ACCENT)
            )
            val tagTxtColor = ModernUiRenderer.lerpColor(tagT, UiTheme.AMBER_TEXT, UiTheme.TEXT_PRIMARY)
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics,
                font,
                tagLbl,
                qx + (tagW - 9) * 0.5f,
                qy + inputH * 0.5f,
                0.68f,
                tagTxtColor,
                false
            )
            ModernUiRenderer.drawVectorChevron(
                guiGraphics = guiGraphics,
                cx = qx + tagW - 6.5f,
                cy = qy + inputH * 0.5f,
                size = 4.2f,
                direction = ModernUiRenderer.ChevronDirection.DOWN,
                thickness = 1.25f,
                color = tagTxtColor
            )
            val anchorX = qx
            val anchorY = qy + inputH + 2
            registerBodyClick(qx, qy, tagW, inputH) {
                commitActiveEditBox()
                val wasSame = isTagsOpen
                closeAllPopovers()
                if (!wasSame) {
                    heldTagsScroll.jumpTo(0f)
                    heldTagsPopover = HeldTagsPopover(groupIdx, condIdx, heldTags, anchorX, anchorY)
                }
            }
            qx += tagW + 4
        }

        // "+ Pick GUI..." button for GUI_SCREEN (always visible)
        if (cond.type == ConditionType.GUI_SCREEN) {
            val recLbl = Component.translatable("easykeybind.smart_screen.quick.pick_gui").string
            val recW = (font.width(recLbl) * 0.68f).roundToInt() + 10
            if (qx > innerX && qx + recW > innerX + innerW) {
                qx = innerX
                qy += 17
            }
            val recHover = !blockHover && mouseX in qx..(qx + recW) && mouseY in qy..(qy + inputH) && mouseY in bodyTop..bodyBottom
            val isRecOpen = recentGuiPopover?.let { it.groupIdx == groupIdx && it.condIdx == condIdx } == true
            val recT = hoverAnimator.step("smart_rgui_${groupIdx}_${condIdx}", recHover || isRecOpen, lastDt)
            ModernUiRenderer.drawRoundedRect(
                guiGraphics,
                qx,
                qy,
                recW,
                inputH,
                pillR,
                ModernUiRenderer.lerpColor(recT, UiTheme.TEAL_FILL_SOFT, UiTheme.TEAL_FILL_HOVER)
            )
            ModernUiRenderer.drawRoundedOutline(
                guiGraphics,
                qx,
                qy,
                recW,
                inputH,
                pillR,
                1.0f,
                ModernUiRenderer.lerpColor(recT, UiTheme.TEAL_BORDER, UiTheme.TEAL_ACCENT)
            )
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics,
                font,
                recLbl,
                qx + recW * 0.5f,
                qy + inputH * 0.5f + 0.5f,
                0.68f,
                ModernUiRenderer.lerpColor(recT, UiTheme.TEAL_TEXT, UiTheme.TEXT_PRIMARY),
                false
            )
            val anchorX = qx
            val anchorY = qy + inputH + 2
            registerBodyClick(qx, qy, recW, inputH) {
                commitActiveEditBox()
                val wasSame = isRecOpen
                closeAllPopovers()
                if (!wasSame) {
                    recentGuiScroll.jumpTo(0f)
                    recentGuiPopover = RecentGuiPopover(groupIdx, condIdx, anchorX, anchorY)
                }
            }
        }

        return cardY + cardH
    }

    private fun <T> renderCycleOrPills(
        guiGraphics: GuiGraphics,
        x: Int,
        y: Int,
        maxRight: Int,
        height: Int,
        options: List<T>,
        selected: T,
        labelFn: (T) -> String,
        accent: Int,
        hoverKeyPrefix: String,
        mouseX: Int,
        mouseY: Int,
        blockHover: Boolean,
        onSelect: (T) -> Unit
    ) {
        val availW = (maxRight - x).coerceAtLeast(36)
        val neededTotal = options.sumOf { (font.width(labelFn(it)) * 0.66f).roundToInt() + 9 + 3 }
        val pillR = min(UiTheme.RADIUS_PILL, height * 0.5f)
        if (neededTotal <= availW) {
            var px = x
            for (opt in options) {
                val lbl = labelFn(opt)
                val pw = (font.width(lbl) * 0.66f).roundToInt() + 9
                val isSel = opt == selected
                val hover = !blockHover && mouseX in px..(px + pw) && mouseY in y..(y + height) && mouseY in bodyTop..bodyBottom
                val hT = hoverAnimator.step("${hoverKeyPrefix}_$opt", hover, lastDt)
                val fill = if (isSel) {
                    ModernUiRenderer.lerpColor(hT, UiTheme.CYAN_FILL_SOFT, UiTheme.CYAN_FILL_HOVER)
                } else {
                    ModernUiRenderer.lerpColor(hT, UiTheme.INPUT_BG, UiTheme.CARD_BG_HOVER)
                }
                val border = if (isSel) {
                    accent
                } else {
                    ModernUiRenderer.lerpColor(hT, UiTheme.PANEL_BORDER_SUBTLE, UiTheme.CARD_BORDER_HOVER)
                }
                val txtCol = if (isSel) {
                    UiTheme.TEXT_PRIMARY
                } else {
                    ModernUiRenderer.lerpColor(hT, UiTheme.TEXT_MUTED, UiTheme.TEXT_PRIMARY)
                }
                ModernUiRenderer.drawRoundedRect(guiGraphics, px, y, pw, height, pillR, fill)
                ModernUiRenderer.drawRoundedOutline(guiGraphics, px, y, pw, height, pillR, 1.0f, border)
                RadialRenderUtils.drawScaledCenteredText(
                    guiGraphics,
                    font,
                    lbl,
                    px + pw * 0.5f,
                    y + height * 0.5f + 0.5f,
                    0.66f,
                    txtCol,
                    false
                )
                registerBodyClick(px, y, pw, height) { onSelect(opt) }
                px += pw + 3
            }
        } else {
            // Compact single cycle button when space is tight
            val lbl = labelFn(selected)
            val pw = min(availW, (font.width(lbl) * 0.68f).roundToInt() + 18)
            val hover = !blockHover && mouseX in x..(x + pw) && mouseY in y..(y + height) && mouseY in bodyTop..bodyBottom
            val hT = hoverAnimator.step("${hoverKeyPrefix}_cycle", hover, lastDt)
            ModernUiRenderer.drawRoundedBox(
                guiGraphics = guiGraphics,
                x = x.toFloat(),
                y = y.toFloat(),
                w = pw.toFloat(),
                h = height.toFloat(),
                radius = pillR,
                fillColor = ModernUiRenderer.lerpColor(hT, UiTheme.CARD_BG_SOFT, UiTheme.CARD_BG_HOVER),
                borderThickness = 1.0f,
                borderColor = accent
            )
            val clippedLbl = RadialRenderUtils.ellipsize(font, lbl, ((pw - 16) / 0.68f).roundToInt().coerceAtLeast(8))
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics,
                font,
                clippedLbl,
                x + (pw - 9) * 0.5f,
                y + height * 0.5f,
                0.68f,
                UiTheme.TEXT_PRIMARY,
                false
            )
            ModernUiRenderer.drawVectorChevron(
                guiGraphics = guiGraphics,
                cx = x + pw - 6.5f,
                cy = y + height * 0.5f,
                size = 4.2f,
                direction = ModernUiRenderer.ChevronDirection.DOWN,
                thickness = 1.25f,
                color = UiTheme.TEXT_PRIMARY
            )
            registerBodyClick(x, y, pw, height) {
                val nextIdx = (options.indexOf(selected) + 1) % options.size
                onSelect(options[nextIdx])
            }
        }
    }

    private fun renderFooter(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        val x = panelX
        val y = panelY + panelH - footerH
        val w = panelW

        ModernUiRenderer.drawDivider(guiGraphics, x + 6, y, w - 12)

        val btnH = 20
        val btnY = y + (footerH - btnH) / 2
        val popoversOpen = isAnyPopoverOpen()

        // Left: Clear All Rules
        val clearLabel = Component.translatable("easykeybind.smart_screen.clear_all").string
        val clearW = (font.width(clearLabel) * 0.80f).roundToInt() + 16
        val clearX = x + 12
        val clearEnabled = draftGroups.isNotEmpty()
        val clearHover = !popoversOpen && clearEnabled && mouseX in clearX..(clearX + clearW) && mouseY in btnY..(btnY + btnH)
        val clearT = hoverAnimator.step("smart_clear", clearHover, lastDt)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = clearX,
            y = btnY,
            w = clearW,
            h = btnH,
            radius = UiTheme.RADIUS_BUTTON,
            label = clearLabel,
            hoverT = if (clearEnabled) clearT else 0f,
            fillNormal = if (clearEnabled) UiTheme.RED_FILL_SOFT else UiTheme.CARD_BG_SOFT,
            fillHover = UiTheme.RED_FILL_HOVER,
            borderNormal = if (clearEnabled) UiTheme.RED_BORDER else UiTheme.PANEL_BORDER_SUBTLE,
            borderHover = UiTheme.RED_BRIGHT,
            textNormal = if (clearEnabled) UiTheme.RED_TEXT else UiTheme.TEXT_DISABLED,
            textHover = UiTheme.TEXT_PRIMARY,
            scale = 0.80f
        )
        if (clearEnabled) {
            footerClickRegions += ClickRegion(clearX, btnY, clearW, btnH) {
                draftGroups.clear()
                activeInputTarget = null
                closeAllPopovers()
                bodyScroll.jumpTo(0f)
            }
        }

        // Right: Save Rules (primary) & Cancel
        val saveLabel = Component.translatable("easykeybind.smart_screen.save").string
        val saveW = (font.width(saveLabel) * 0.82f).roundToInt() + 20
        val saveX = x + w - 12 - saveW
        val saveHover = !popoversOpen && mouseX in saveX..(saveX + saveW) && mouseY in btnY..(btnY + btnH)
        val saveT = hoverAnimator.step("smart_save", saveHover, lastDt)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = saveX,
            y = btnY,
            w = saveW,
            h = btnH,
            radius = UiTheme.RADIUS_BUTTON,
            label = saveLabel,
            hoverT = saveT,
            fillNormal = UiTheme.EMERALD_FILL_SOFT,
            fillHover = UiTheme.EMERALD_FILL_HOVER,
            borderNormal = UiTheme.EMERALD_BORDER,
            borderHover = UiTheme.EMERALD_BRIGHT,
            textNormal = UiTheme.EMERALD_TEXT,
            textHover = UiTheme.TEXT_PRIMARY,
            scale = 0.82f
        )
        footerClickRegions += ClickRegion(saveX, btnY, saveW, btnH) { saveAndClose() }

        val cancelLabel = Component.translatable("easykeybind.smart_screen.cancel").string
        val cancelW = (font.width(cancelLabel) * 0.80f).roundToInt() + 18
        val cancelX = saveX - 8 - cancelW
        val cancelHover = !popoversOpen && mouseX in cancelX..(cancelX + cancelW) && mouseY in btnY..(btnY + btnH)
        val cancelT = hoverAnimator.step("smart_cancel", cancelHover, lastDt)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = cancelX,
            y = btnY,
            w = cancelW,
            h = btnH,
            radius = UiTheme.RADIUS_BUTTON,
            label = cancelLabel,
            hoverT = cancelT,
            fillNormal = UiTheme.CARD_BG_SOFT,
            fillHover = UiTheme.CARD_BG_HOVER,
            borderNormal = UiTheme.PANEL_BORDER,
            borderHover = UiTheme.CARD_BORDER_HOVER,
            textNormal = UiTheme.TEXT_SECONDARY,
            textHover = UiTheme.TEXT_PRIMARY,
            scale = 0.80f
        )
        footerClickRegions += ClickRegion(cancelX, btnY, cancelW, btnH) { cancelAndClose() }
    }

    private fun renderAddRulePopover(guiGraphics: GuiGraphics, pop: AddRulePopover, mouseX: Int, mouseY: Int) {
        val types = ConditionType.entries
        val itemH = 28
        val pad = 5
        val popW = min(232, (width - 16).coerceAtLeast(160))
        val contentH = types.size * itemH
        val maxVisibleH = min(contentH + pad * 2, (height - 20).coerceAtLeast(90))
        val popH = maxVisibleH
        addRuleScroll.setMaxScroll(contentH - (popH - pad * 2))

        val popX = pop.anchorX.coerceIn(6, (width - popW - 6).coerceAtLeast(6))
        val popY = if (pop.anchorY + popH <= height - 6) {
            pop.anchorY
        } else {
            (pop.anchorY - popH - 18).coerceIn(6, (height - popH - 6).coerceAtLeast(6))
        }
        addRulePopoverRect = intArrayOf(popX, popY, popW, popH, addRuleScroll.maxScroll)

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 410f)

        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = popX,
            y = popY,
            w = popW,
            h = popH,
            radius = UiTheme.RADIUS_PANEL,
            fillColor = UiTheme.PANEL_BG_POPUP,
            borderColor = UiTheme.CYAN_BORDER,
            shadowSpread = 8f,
            shadowAlpha = 0.44f,
            topHighlight = true
        )

        val clipTop = popY + pad
        val clipBottom = popY + popH - pad
        val listRightPad = if (addRuleScroll.maxScroll > 0) 10 else 4
        guiGraphics.flush()
        guiGraphics.enableScissor(popX + 2, clipTop, popX + popW - 2, clipBottom)

        var curY = clipTop - addRuleScroll.intOffset
        for (type in types) {
            val accent = categoryColor(type)
            val rx = popX + 4
            val rw = popW - 4 - listRightPad
            val rh = itemH - 2
            val hovered = mouseX in rx..(rx + rw) && mouseY in curY..(curY + rh) && mouseY in clipTop..clipBottom
            val hT = hoverAnimator.step("smart_addpop_${type.name}", hovered, lastDt)
            if (hT > 0.01f) {
                ModernUiRenderer.drawRoundedRect(
                    guiGraphics,
                    rx,
                    curY,
                    rw,
                    rh,
                    UiTheme.RADIUS_BUTTON,
                    ModernUiRenderer.withAlpha(UiTheme.CARD_BG_HOVER, hT)
                )
                ModernUiRenderer.drawRoundedOutline(
                    guiGraphics,
                    rx,
                    curY,
                    rw,
                    rh,
                    UiTheme.RADIUS_BUTTON,
                    1.0f,
                    ModernUiRenderer.withAlpha(accent, hT)
                )
            }
            ModernUiRenderer.drawRoundedRect(guiGraphics, rx + 3, curY + 3, 2, rh - 6, 1.0f, accent)

            val title = Component.translatable(type.translationKey).string
            val desc = Component.translatable(type.descriptionKey).string
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate((rx + 10).toFloat(), (curY + 3).toFloat(), 0f)
            guiGraphics.pose().scale(0.80f, 0.80f, 1f)
            guiGraphics.drawString(font, title, 0, 0, ModernUiRenderer.lerpColor(hT, accent, UiTheme.TEXT_PRIMARY), false)
            guiGraphics.pose().popPose()

            val clippedDesc = RadialRenderUtils.ellipsize(font, desc, ((rw - 14) / 0.68f).toInt().coerceAtLeast(30))
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate((rx + 10).toFloat(), (curY + 14).toFloat(), 0f)
            guiGraphics.pose().scale(0.68f, 0.68f, 1f)
            guiGraphics.drawString(font, clippedDesc, 0, 0, UiTheme.TEXT_MUTED, false)
            guiGraphics.pose().popPose()

            val clippedTop = max(curY, clipTop)
            val clippedBot = min(curY + rh, clipBottom)
            if (clippedBot > clippedTop) {
                popoverClickRegions += ClickRegion(rx, clippedTop, rw, clippedBot - clippedTop) {
                    val grp = draftGroups.getOrNull(pop.groupIdx)
                    if (grp != null) {
                        val defaultTargets = mutableListOf<String>()
                        val ownMod = primaryTargetModId.takeIf { it != "minecraft" && it != "unknown" }
                        if (type == ConditionType.INVENTORY_CURIOS && ownMod != null) {
                            defaultTargets += "#$ownMod"
                        } else if (type == ConditionType.RIDING_ENTITY && previewContext.ridingEntity != null) {
                            defaultTargets += "#${previewContext.ridingEntity.modId}"
                        } else if (type == ConditionType.GUI_SCREEN && previewContext.currentScreen != null) {
                            defaultTargets += previewContext.currentScreen.simpleName
                        }
                        val newCond = MutableCondition(
                            type = type,
                            targets = defaultTargets
                        )
                        grp.conditions += newCond
                        val newCondIdx = grp.conditions.lastIndex
                        autocompleteDismissed = false
                        activeInputTarget = pop.groupIdx to newCondIdx
                        targetEditBox?.let { box ->
                            box.value = ""
                            box.isFocused = true
                            this.focused = box
                        }
                        updateAutocompleteForCurrentTarget("")
                    }
                    closeAllPopovers()
                }
            }
            curY += itemH
        }

        guiGraphics.flush()
        guiGraphics.disableScissor()

        if (addRuleScroll.maxScroll > 0) {
            ModernUiRenderer.drawModernScrollbar(
                guiGraphics = guiGraphics,
                x = popX + popW - 6,
                y = clipTop,
                h = (clipBottom - clipTop).coerceAtLeast(12),
                scrollOffset = addRuleScroll.intOffset,
                maxScroll = addRuleScroll.maxScroll,
                contentRatio = (popH - pad * 2).toFloat() / contentH.toFloat(),
                active = false,
                accentColor = UiTheme.CYAN_ACCENT
            )
        }

        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private data class GuiPickEntry(
        val screen: ScreenDescriptor,
        val isCurrentActive: Boolean
    )

    private fun renderRecentGuiPopover(guiGraphics: GuiGraphics, pop: RecentGuiPopover, mouseX: Int, mouseY: Int) {
        val entries = buildList {
            val active = previewContext.currentScreen
            if (active != null) {
                add(GuiPickEntry(active, isCurrentActive = true))
            }
            for (recent in recentScreens) {
                if (active != null && recent.simpleName.equals(active.simpleName, ignoreCase = true)) {
                    continue
                }
                add(GuiPickEntry(recent, isCurrentActive = false))
            }
        }

        val itemH = 18
        val headerBarH = 16
        val footerBarH = 21
        val pad = 5
        val popW = min(264, (width - 16).coerceAtLeast(180))
        val contentH = if (entries.isEmpty()) 24 else entries.size * itemH
        val maxAvailBodyH = (height - headerBarH - footerBarH - pad * 2 - 24).coerceIn(itemH * 2, 162)
        val bodyH = min(contentH, maxAvailBodyH).coerceAtLeast(22)
        val popH = headerBarH + pad + bodyH + pad + footerBarH
        recentGuiScroll.setMaxScroll((contentH - bodyH).coerceAtLeast(0))

        val popX = pop.anchorX.coerceIn(6, (width - popW - 6).coerceAtLeast(6))
        val popY = if (pop.anchorY + popH <= height - 6) {
            pop.anchorY
        } else {
            (pop.anchorY - popH - 18).coerceIn(6, (height - popH - 6).coerceAtLeast(6))
        }
        recentGuiPopoverRect = intArrayOf(popX, popY, popW, popH, recentGuiScroll.maxScroll)

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 410f)

        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = popX,
            y = popY,
            w = popW,
            h = popH,
            radius = UiTheme.RADIUS_PANEL,
            fillColor = UiTheme.PANEL_BG_POPUP,
            borderColor = UiTheme.TEAL_BORDER,
            shadowSpread = 8f,
            shadowAlpha = 0.44f,
            topHighlight = true
        )

        // Header title bar
        ModernUiRenderer.drawDivider(guiGraphics, popX + 6, popY + headerBarH - 1, popW - 12)
        val titleStr = Component.translatable("easykeybind.smart_screen.pick_gui.title").string
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate((popX + 7).toFloat(), (popY + 5).toFloat(), 0f)
        guiGraphics.pose().scale(0.74f, 0.74f, 1f)
        guiGraphics.drawString(font, titleStr, 0, 0, UiTheme.TEAL_TEXT, false)
        guiGraphics.pose().popPose()

        val clipTop = popY + headerBarH + pad
        val clipBottom = clipTop + bodyH
        val listRightPad = if (recentGuiScroll.maxScroll > 0) 9 else 4

        guiGraphics.flush()
        guiGraphics.enableScissor(popX + 2, clipTop, popX + popW - 2, clipBottom)

        if (entries.isEmpty()) {
            val emptyHint = RadialRenderUtils.ellipsize(
                font,
                Component.translatable("easykeybind.smart_screen.pick_gui.empty_recent").string,
                ((popW - 14) / 0.68f).toInt().coerceAtLeast(32)
            )
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate((popX + 7).toFloat(), (clipTop + 7).toFloat(), 0f)
            guiGraphics.pose().scale(0.68f, 0.68f, 1f)
            guiGraphics.drawString(font, emptyHint, 0, 0, UiTheme.TEXT_MUTED, false)
            guiGraphics.pose().popPose()
        } else {
            val activeBadgeLabel = Component.translatable("easykeybind.smart_screen.pick_gui.active").string
            val activeBadgeW = (font.width(activeBadgeLabel) * 0.60f).roundToInt() + 8
            var curY = clipTop - recentGuiScroll.intOffset
            for ((idx, entry) in entries.withIndex()) {
                val scr = entry.screen
                val rx = popX + 4
                val rw = popW - 4 - listRightPad
                val rh = itemH - 2
                val modToken = if (scr.modId == "minecraft") "#vanilla" else if (scr.modId != "unknown") "#${scr.modId}" else null
                val modPillW = modToken?.let { (font.width(it) * 0.66f).roundToInt() + 10 } ?: 0
                val nameW = (rw - modPillW - (if (modPillW > 0) 4 else 0)).coerceAtLeast(36)

                val inClip = mouseY in clipTop..clipBottom
                val nameHover = inClip && mouseX in rx..(rx + nameW) && mouseY in curY..(curY + rh)
                val nT = hoverAnimator.step("smart_recpop_${idx}_${scr.simpleName}", nameHover, lastDt)
                if (nT > 0.01f || entry.isCurrentActive) {
                    val bgFill = if (entry.isCurrentActive) {
                        ModernUiRenderer.lerpColor(nT, UiTheme.EMERALD_FILL_SOFT, UiTheme.CYAN_FILL_SOFT)
                    } else {
                        ModernUiRenderer.withAlpha(UiTheme.CYAN_FILL_SOFT, nT)
                    }
                    val bgBorder = if (entry.isCurrentActive) {
                        ModernUiRenderer.lerpColor(nT, UiTheme.EMERALD_BORDER, UiTheme.CYAN_BORDER)
                    } else {
                        ModernUiRenderer.withAlpha(UiTheme.CYAN_BORDER, nT)
                    }
                    ModernUiRenderer.drawRoundedRect(guiGraphics, rx, curY, nameW, rh, UiTheme.RADIUS_BUTTON, bgFill)
                    ModernUiRenderer.drawRoundedOutline(guiGraphics, rx, curY, nameW, rh, UiTheme.RADIUS_BUTTON, 1.0f, bgBorder)
                }

                var labelAreaW = nameW - 8
                if (entry.isCurrentActive) {
                    val bx = rx + nameW - activeBadgeW - 3
                    val by = curY + 2
                    val bh = rh - 4
                    ModernUiRenderer.drawPillBadge(
                        guiGraphics = guiGraphics,
                        font = font,
                        text = activeBadgeLabel,
                        x = bx,
                        y = by,
                        w = activeBadgeW,
                        h = bh,
                        bgColor = UiTheme.EMERALD_FILL_SOFT,
                        borderColor = UiTheme.EMERALD_BORDER,
                        textColor = UiTheme.EMERALD_TEXT,
                        scale = 0.60f
                    )
                    labelAreaW = (bx - (rx + 5)).coerceAtLeast(24)
                }

                val clippedName = RadialRenderUtils.ellipsize(
                    font,
                    scr.simpleName,
                    (labelAreaW / 0.74f).toInt().coerceAtLeast(24)
                )
                guiGraphics.pose().pushPose()
                guiGraphics.pose().translate((rx + 4).toFloat(), (curY + 4).toFloat(), 0f)
                guiGraphics.pose().scale(0.74f, 0.74f, 1f)
                guiGraphics.drawString(
                    font,
                    clippedName,
                    0,
                    0,
                    if (entry.isCurrentActive) {
                        ModernUiRenderer.lerpColor(nT, UiTheme.EMERALD_TEXT, UiTheme.TEXT_PRIMARY)
                    } else {
                        ModernUiRenderer.lerpColor(nT, UiTheme.TEXT_SECONDARY, UiTheme.TEXT_PRIMARY)
                    },
                    false
                )
                guiGraphics.pose().popPose()

                val clippedTop = max(curY, clipTop)
                val clippedBot = min(curY + rh, clipBottom)
                if (clippedBot > clippedTop) {
                    popoverClickRegions += ClickRegion(rx, clippedTop, nameW, clippedBot - clippedTop) {
                        addTargetsToCondition(pop.groupIdx, pop.condIdx, scr.simpleName)
                        recentGuiPopover = null
                    }
                }

                if (modToken != null && modPillW > 0) {
                    val mx = rx + rw - modPillW
                    val modHover = inClip && mouseX in mx..(mx + modPillW) && mouseY in curY..(curY + rh)
                    val mT = hoverAnimator.step("smart_recmod_${idx}_${scr.simpleName}", modHover, lastDt)
                    val pillR = min(UiTheme.RADIUS_PILL, (rh - 2) * 0.5f)
                    ModernUiRenderer.drawRoundedRect(
                        guiGraphics,
                        mx,
                        curY + 1,
                        modPillW,
                        rh - 2,
                        pillR,
                        ModernUiRenderer.lerpColor(mT, UiTheme.TEAL_FILL_SOFT, UiTheme.TEAL_FILL_HOVER)
                    )
                    ModernUiRenderer.drawRoundedOutline(
                        guiGraphics,
                        mx,
                        curY + 1,
                        modPillW,
                        rh - 2,
                        pillR,
                        1.0f,
                        ModernUiRenderer.lerpColor(mT, UiTheme.TEAL_BORDER, UiTheme.TEAL_ACCENT)
                    )
                    RadialRenderUtils.drawScaledCenteredText(
                        guiGraphics,
                        font,
                        modToken,
                        mx + modPillW * 0.5f,
                        curY + rh * 0.5f + 0.5f,
                        0.66f,
                        ModernUiRenderer.lerpColor(mT, UiTheme.TEAL_TEXT, UiTheme.TEXT_PRIMARY),
                        false
                    )
                    if (clippedBot > clippedTop) {
                        popoverClickRegions += ClickRegion(mx, clippedTop, modPillW, clippedBot - clippedTop) {
                            addTargetsToCondition(pop.groupIdx, pop.condIdx, modToken)
                            recentGuiPopover = null
                        }
                    }
                }
                curY += itemH
            }
        }

        guiGraphics.flush()
        guiGraphics.disableScissor()

        if (recentGuiScroll.maxScroll > 0) {
            ModernUiRenderer.drawModernScrollbar(
                guiGraphics = guiGraphics,
                x = popX + popW - 6,
                y = clipTop,
                h = (clipBottom - clipTop).coerceAtLeast(12),
                scrollOffset = recentGuiScroll.intOffset,
                maxScroll = recentGuiScroll.maxScroll,
                contentRatio = bodyH.toFloat() / contentH.toFloat(),
                active = false,
                accentColor = UiTheme.TEAL_ACCENT
            )
        }

        // Pinned footer quick-add: "+ Same Mod GUIs (#modid / #vanilla)"
        val footerTop = popY + popH - footerBarH
        ModernUiRenderer.drawDivider(guiGraphics, popX + 6, footerTop, popW - 12)
        val sameModToken = if (primaryTargetModId == "minecraft" || primaryTargetModId == "unknown") {
            "#vanilla"
        } else {
            "#${primaryTargetModId.lowercase()}"
        }
        val sameModLabel = Component.translatable("easykeybind.smart_screen.pick_gui.same_mod", sameModToken).string
        val fx = popX + 5
        val fy = footerTop + 4
        val fw = popW - 10
        val fh = footerBarH - 7
        val fHover = mouseX in fx..(fx + fw) && mouseY in fy..(fy + fh)
        val fT = hoverAnimator.step("smart_pickgui_samemod", fHover, lastDt)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = fx,
            y = fy,
            w = fw,
            h = fh,
            radius = UiTheme.RADIUS_BUTTON,
            label = sameModLabel,
            hoverT = fT,
            fillNormal = UiTheme.CYAN_FILL_SOFT,
            fillHover = UiTheme.CYAN_FILL_HOVER,
            borderNormal = UiTheme.CYAN_BORDER,
            borderHover = UiTheme.CYAN_ACCENT,
            textNormal = UiTheme.CYAN_TEXT,
            textHover = UiTheme.TEXT_PRIMARY,
            scale = 0.68f
        )
        popoverClickRegions += ClickRegion(fx, fy, fw, fh) {
            addTargetsToCondition(pop.groupIdx, pop.condIdx, sameModToken)
            recentGuiPopover = null
        }

        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun renderHeldTagsPopover(guiGraphics: GuiGraphics, pop: HeldTagsPopover, mouseX: Int, mouseY: Int) {
        val itemH = 16
        val headerBarH = 16
        val pad = 5
        val maxTagW = pop.tags.maxOfOrNull { (font.width("#$it") * 0.74f).roundToInt() } ?: 100
        val popW = min(250, max(160, maxTagW + 24)).coerceAtMost((width - 16).coerceAtLeast(130))
        val contentH = pop.tags.size * itemH
        val maxBodyH = min(contentH, 160 - headerBarH - pad * 2).coerceAtLeast(itemH)
        val popH = headerBarH + pad * 2 + maxBodyH
        heldTagsScroll.setMaxScroll(contentH - maxBodyH)

        val popX = pop.anchorX.coerceIn(6, (width - popW - 6).coerceAtLeast(6))
        val popY = if (pop.anchorY + popH <= height - 6) {
            pop.anchorY
        } else {
            (pop.anchorY - popH - 18).coerceIn(6, (height - popH - 6).coerceAtLeast(6))
        }
        heldTagsPopoverRect = intArrayOf(popX, popY, popW, popH, heldTagsScroll.maxScroll)

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 410f)

        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = popX,
            y = popY,
            w = popW,
            h = popH,
            radius = UiTheme.RADIUS_PANEL,
            fillColor = UiTheme.PANEL_BG_POPUP,
            borderColor = UiTheme.AMBER_BORDER,
            shadowSpread = 8f,
            shadowAlpha = 0.44f,
            topHighlight = true
        )

        // Title bar hairline divider
        ModernUiRenderer.drawDivider(guiGraphics, popX + 6, popY + headerBarH - 1, popW - 12)
        val titleStr = Component.translatable("easykeybind.smart_screen.held_tags.title").string
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate((popX + 7).toFloat(), (popY + 5).toFloat(), 0f)
        guiGraphics.pose().scale(0.74f, 0.74f, 1f)
        guiGraphics.drawString(font, titleStr, 0, 0, UiTheme.AMBER_TEXT, false)
        guiGraphics.pose().popPose()

        val clipTop = popY + headerBarH + pad
        val clipBottom = popY + popH - pad
        val listRightPad = if (heldTagsScroll.maxScroll > 0) 9 else 4
        guiGraphics.flush()
        guiGraphics.enableScissor(popX + 2, clipTop, popX + popW - 2, clipBottom)

        var curY = clipTop - heldTagsScroll.intOffset
        for (rawTag in pop.tags) {
            val token = "#$rawTag"
            val rx = popX + 4
            val rw = popW - 4 - listRightPad
            val rh = itemH - 2
            val hovered = mouseX in rx..(rx + rw) && mouseY in curY..(curY + rh) && mouseY in clipTop..clipBottom
            val tT = hoverAnimator.step("smart_tagpop_$rawTag", hovered, lastDt)
            if (tT > 0.01f) {
                ModernUiRenderer.drawRoundedRect(
                    guiGraphics,
                    rx,
                    curY,
                    rw,
                    rh,
                    UiTheme.RADIUS_BUTTON,
                    ModernUiRenderer.withAlpha(UiTheme.AMBER_FILL_SOFT, tT)
                )
                ModernUiRenderer.drawRoundedOutline(
                    guiGraphics,
                    rx,
                    curY,
                    rw,
                    rh,
                    UiTheme.RADIUS_BUTTON,
                    1.0f,
                    ModernUiRenderer.withAlpha(UiTheme.AMBER_BORDER, tT)
                )
            }
            val clippedTag = RadialRenderUtils.ellipsize(font, token, ((rw - 10) / 0.72f).toInt().coerceAtLeast(24))
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate((rx + 5).toFloat(), (curY + 3).toFloat(), 0f)
            guiGraphics.pose().scale(0.72f, 0.72f, 1f)
            guiGraphics.drawString(font, clippedTag, 0, 0, ModernUiRenderer.lerpColor(tT, UiTheme.AMBER_TEXT, UiTheme.TEXT_PRIMARY), false)
            guiGraphics.pose().popPose()

            val clippedTop = max(curY, clipTop)
            val clippedBot = min(curY + rh, clipBottom)
            if (clippedBot > clippedTop) {
                popoverClickRegions += ClickRegion(rx, clippedTop, rw, clippedBot - clippedTop) {
                    addTargetsToCondition(pop.groupIdx, pop.condIdx, token)
                    heldTagsPopover = null
                }
            }
            curY += itemH
        }

        guiGraphics.flush()
        guiGraphics.disableScissor()

        if (heldTagsScroll.maxScroll > 0) {
            ModernUiRenderer.drawModernScrollbar(
                guiGraphics = guiGraphics,
                x = popX + popW - 6,
                y = clipTop,
                h = (clipBottom - clipTop).coerceAtLeast(12),
                scrollOffset = heldTagsScroll.intOffset,
                maxScroll = heldTagsScroll.maxScroll,
                contentRatio = maxBodyH.toFloat() / contentH.toFloat(),
                active = false,
                accentColor = UiTheme.AMBER_ACCENT
            )
        }

        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun renderAutocompleteDropdown(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        val ir = activeInputRect ?: return
        val suggestions = autocompleteSuggestions
        if (suggestions.isEmpty()) return

        val rowH = 15
        val pad = 4
        val maxVisibleRows = 6
        val visibleRows = min(maxVisibleRows, suggestions.size)
        val maxItemW = suggestions.take(20).maxOfOrNull { (font.width(it) * 0.72f).roundToInt() } ?: 110
        val dropW = min(256, max(ir[2] + 44, maxItemW + 24)).coerceAtMost((width - 16).coerceAtLeast(140))
        val dropH = pad * 2 + visibleRows * rowH
        val maxDropScroll = (suggestions.size - visibleRows).coerceAtLeast(0)
        autocompleteScrollOffset = autocompleteScrollOffset.coerceIn(0, maxDropScroll)

        val dropX = ir[0].coerceIn(6, (width - dropW - 6).coerceAtLeast(6))
        val belowY = ir[1] + ir[3] + 2
        val dropY = if (belowY + dropH <= height - 6) {
            belowY
        } else {
            (ir[1] - dropH - 2).coerceIn(6, (height - dropH - 6).coerceAtLeast(6))
        }
        autocompleteRect = intArrayOf(dropX, dropY, dropW, dropH, maxDropScroll)

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 410f)

        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = dropX,
            y = dropY,
            w = dropW,
            h = dropH,
            radius = UiTheme.RADIUS_PANEL,
            fillColor = UiTheme.PANEL_BG_POPUP,
            borderColor = UiTheme.CYAN_BORDER,
            shadowSpread = 8f,
            shadowAlpha = 0.44f,
            topHighlight = true
        )

        val listRightPad = if (maxDropScroll > 0) 9 else 4
        val startIdx = autocompleteScrollOffset
        val endIdx = min(suggestions.size, startIdx + visibleRows)
        for (idx in startIdx until endIdx) {
            val sug = suggestions[idx]
            val ry = dropY + pad + (idx - startIdx) * rowH
            val rx = dropX + 4
            val rw = dropW - 4 - listRightPad
            val rh = rowH - 1
            val mouseHovered = mouseX in rx..(rx + rw) && mouseY in ry..(ry + rh)
            if (mouseHovered) {
                autocompleteSelectedIndex = idx
            }
            val selected = idx == autocompleteSelectedIndex
            if (selected || mouseHovered) {
                ModernUiRenderer.drawRoundedRect(guiGraphics, rx, ry, rw, rh, UiTheme.RADIUS_BUTTON, UiTheme.CYAN_FILL_SOFT)
                ModernUiRenderer.drawRoundedOutline(guiGraphics, rx, ry, rw, rh, UiTheme.RADIUS_BUTTON, 1.0f, UiTheme.CYAN_BORDER)
            }

            val textColor = when {
                selected || mouseHovered -> UiTheme.TEXT_PRIMARY
                sug.equals("#any", true) || sug.equals("#empty", true) || sug.equals("#interactable", true) ->
                    UiTheme.PURPLE_TEXT
                sug.equals("#vanilla", true) -> UiTheme.CYAN_TEXT
                sug.startsWith("#") && ':' in sug -> UiTheme.GOLD_TEXT
                sug.startsWith("#") -> UiTheme.CYAN_ACCENT
                else -> UiTheme.EMERALD_TEXT
            }
            val clipped = RadialRenderUtils.ellipsize(font, sug, ((rw - 10) / 0.72f).toInt().coerceAtLeast(24))
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate((rx + 5).toFloat(), (ry + 4).toFloat(), 0f)
            guiGraphics.pose().scale(0.72f, 0.72f, 1f)
            guiGraphics.drawString(font, clipped, 0, 0, textColor, false)
            guiGraphics.pose().popPose()

            autocompleteClickRegions += ClickRegion(rx, ry, rw, rh) {
                acceptAutocompleteSuggestion(sug)
            }
        }

        if (maxDropScroll > 0) {
            ModernUiRenderer.drawModernScrollbar(
                guiGraphics = guiGraphics,
                x = dropX + dropW - 6,
                y = dropY + pad,
                h = (dropH - pad * 2).coerceAtLeast(12),
                scrollOffset = autocompleteScrollOffset,
                maxScroll = maxDropScroll,
                contentRatio = visibleRows.toFloat() / suggestions.size.toFloat(),
                active = false,
                accentColor = UiTheme.CYAN_ACCENT
            )
        }

        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun acceptAutocompleteSuggestion(suggestion: String) {
        val target = activeInputTarget ?: return
        val box = targetEditBox ?: return
        val currentText = box.value
        val lastSep = max(currentText.lastIndexOf(','), currentText.lastIndexOf(';'))
        if (lastSep >= 0) {
            val prefixTokens = currentText.substring(0, lastSep)
            if (prefixTokens.isNotBlank()) {
                addTargetsToCondition(target.first, target.second, prefixTokens)
            }
        }
        addTargetsToCondition(target.first, target.second, suggestion)
        box.value = ""
        box.isFocused = true
        this.focused = box
        autocompleteSelectedIndex = -1
        autocompleteDismissed = false
        updateAutocompleteForCurrentTarget("")
    }

    private fun registerBodyClick(x: Int, y: Int, w: Int, h: Int, onClick: () -> Unit) {
        val top = max(y, bodyTop)
        val bot = min(y + h, bodyBottom)
        if (bot > top) {
            bodyClickRegions += ClickRegion(x, top, w, bot - top, onClick)
        }
    }

    private fun updateSliderFromMouse(region: SliderRegion, mouseX: Double) {
        val cond = draftGroups.getOrNull(region.groupIdx)?.conditions?.getOrNull(region.condIdx) ?: return
        val maxR = cond.maxRadius()
        val t = ((mouseX - region.x) / region.width.toDouble()).coerceIn(0.0, 1.0)
        val rawBlocks = 1.0 + t * (maxR - 1.0)
        cond.nearbyRadius = ((rawBlocks * 2.0).roundToInt() / 2.0).coerceIn(1.0, maxR)
    }

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (button == 0) {
            // 1. Popover clicks take highest priority
            if (isAnyPopoverOpen()) {
                for (region in popoverClickRegions) {
                    if (region.contains(mouseX, mouseY)) {
                        region.onClick()
                        return true
                    }
                }
                closeAllPopovers()
                return true
            }

            // 1b. Autocomplete dropdown clicks
            if (isAutocompleteOpen()) {
                for (region in autocompleteClickRegions) {
                    if (region.contains(mouseX, mouseY)) {
                        region.onClick()
                        return true
                    }
                }
            }

            // 2. Active inline EditBox click (checks padded rounded frame as well as EditBox bounds)
            val box = targetEditBox
            val ir = activeInputRect
            val inInputFrame = ir != null &&
                mouseX >= ir[0] && mouseX <= ir[0] + ir[2] &&
                mouseY >= ir[1] && mouseY <= ir[1] + ir[3]
            if (box != null && box.visible &&
                (inInputFrame || (mouseX >= box.x && mouseX <= box.x + box.width &&
                    mouseY >= box.y && mouseY <= box.y + box.height))
            ) {
                autocompleteDismissed = false
                box.isFocused = true
                this.focused = box
                updateAutocompleteForCurrentTarget(box.value)
                box.mouseClicked(mouseX, mouseY, button)
                return true
            }

            // 3. Scrollbar thumb/track click
            if (bodyScroll.maxScroll > 0 &&
                mouseX >= scrollbarTrackX - 3 && mouseX <= scrollbarTrackX + 7 &&
                mouseY >= scrollbarTrackY && mouseY <= scrollbarTrackY + scrollbarTrackH
            ) {
                isDraggingScrollbar = true
                scrollbarDragGrabOffset = if (mouseY >= scrollbarThumbY && mouseY <= scrollbarThumbY + scrollbarThumbH) {
                    (mouseY - scrollbarThumbY).toInt()
                } else {
                    scrollbarThumbH / 2
                }
                updateScrollFromMouse(mouseY)
                return true
            }

            // 4. Radius sliders
            for (slider in sliderRegions) {
                if (slider.contains(mouseX, mouseY) && mouseY >= bodyTop && mouseY <= bodyBottom) {
                    draggingSlider = slider.groupIdx to slider.condIdx
                    updateSliderFromMouse(slider, mouseX)
                    return true
                }
            }

            // 5. Header / Footer / Body regions
            for (region in headerClickRegions) {
                if (region.contains(mouseX, mouseY)) {
                    region.onClick()
                    return true
                }
            }
            for (region in footerClickRegions) {
                if (region.contains(mouseX, mouseY)) {
                    region.onClick()
                    return true
                }
            }
            for (region in bodyClickRegions) {
                if (region.contains(mouseX, mouseY)) {
                    region.onClick()
                    return true
                }
            }

            // Clicking outside EditBox commits/blurs it
            if (activeInputTarget != null) {
                commitActiveEditBox()
                targetEditBox?.isFocused = false
            }
        }
        return super.mouseClicked(mouseX, mouseY, button)
    }

    override fun mouseDragged(mouseX: Double, mouseY: Double, button: Int, dragX: Double, dragY: Double): Boolean {
        if (button == 0) {
            if (isDraggingScrollbar && bodyScroll.maxScroll > 0) {
                updateScrollFromMouse(mouseY)
                return true
            }
            val dragKey = draggingSlider
            if (dragKey != null) {
                val slider = sliderRegions.firstOrNull { it.groupIdx == dragKey.first && it.condIdx == dragKey.second }
                if (slider != null) {
                    updateSliderFromMouse(slider, mouseX)
                    return true
                }
            }
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY)
    }

    override fun mouseReleased(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (button == 0) {
            isDraggingScrollbar = false
            draggingSlider = null
        }
        return super.mouseReleased(mouseX, mouseY, button)
    }

    private fun updateScrollFromMouse(mouseY: Double) {
        val travel = (scrollbarTrackH - scrollbarThumbH).coerceAtLeast(1)
        val relative = (mouseY - scrollbarTrackY - scrollbarDragGrabOffset).coerceIn(0.0, travel.toDouble())
        val target = ((relative / travel.toDouble()) * bodyScroll.maxScroll).toFloat()
        bodyScroll.jumpTo(target)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        val pop = addRulePopover
        val popRect = addRulePopoverRect
        if (pop != null && popRect != null &&
            mouseX >= popRect[0] && mouseX <= popRect[0] + popRect[2] &&
            mouseY >= popRect[1] && mouseY <= popRect[1] + popRect[3]
        ) {
            addRuleScroll.scrollBy((-scrollY * 18).toFloat())
            return true
        }
        val recPop = recentGuiPopover
        val recRect = recentGuiPopoverRect
        if (recPop != null && recRect != null &&
            mouseX >= recRect[0] && mouseX <= recRect[0] + recRect[2] &&
            mouseY >= recRect[1] && mouseY <= recRect[1] + recRect[3]
        ) {
            recentGuiScroll.scrollBy((-scrollY * 18).toFloat())
            return true
        }
        val tagPop = heldTagsPopover
        val tagRect = heldTagsPopoverRect
        if (tagPop != null && tagRect != null &&
            mouseX >= tagRect[0] && mouseX <= tagRect[0] + tagRect[2] &&
            mouseY >= tagRect[1] && mouseY <= tagRect[1] + tagRect[3]
        ) {
            heldTagsScroll.scrollBy((-scrollY * 16).toFloat())
            return true
        }
        val autoRect = autocompleteRect
        if (isAutocompleteOpen() && autoRect != null &&
            mouseX >= autoRect[0] && mouseX <= autoRect[0] + autoRect[2] &&
            mouseY >= autoRect[1] && mouseY <= autoRect[1] + autoRect[3]
        ) {
            val step = if (scrollY > 0) -1 else if (scrollY < 0) 1 else 0
            autocompleteScrollOffset = (autocompleteScrollOffset + step).coerceIn(0, autoRect[4])
            return true
        }
        if (bodyScroll.maxScroll > 0) {
            bodyScroll.scrollBy((-scrollY * 22).toFloat())
            return true
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            if (isAnyPopoverOpen()) {
                closeAllPopovers()
                return true
            }
            if (isAutocompleteOpen()) {
                autocompleteDismissed = true
                return true
            }
            val box = targetEditBox
            if (box != null && box.isFocused) {
                commitActiveEditBox()
                box.isFocused = false
                activeInputTarget = null
                return true
            }
            cancelAndClose()
            return true
        }

        val box = targetEditBox
        if (box != null && box.visible && box.isFocused) {
            if (isAutocompleteOpen()) {
                val maxIdx = autocompleteSuggestions.lastIndex
                val visibleRows = 6
                if (keyCode == GLFW.GLFW_KEY_DOWN && maxIdx >= 0) {
                    autocompleteSelectedIndex = if (autocompleteSelectedIndex < maxIdx) autocompleteSelectedIndex + 1 else 0
                    if (autocompleteSelectedIndex < autocompleteScrollOffset) {
                        autocompleteScrollOffset = autocompleteSelectedIndex
                    } else if (autocompleteSelectedIndex >= autocompleteScrollOffset + visibleRows) {
                        autocompleteScrollOffset = autocompleteSelectedIndex - visibleRows + 1
                    }
                    return true
                }
                if (keyCode == GLFW.GLFW_KEY_UP && maxIdx >= 0) {
                    autocompleteSelectedIndex = if (autocompleteSelectedIndex > 0) autocompleteSelectedIndex - 1 else maxIdx
                    if (autocompleteSelectedIndex < autocompleteScrollOffset) {
                        autocompleteScrollOffset = autocompleteSelectedIndex
                    } else if (autocompleteSelectedIndex >= autocompleteScrollOffset + visibleRows) {
                        autocompleteScrollOffset = autocompleteSelectedIndex - visibleRows + 1
                    }
                    return true
                }
                if (keyCode == GLFW.GLFW_KEY_TAB && autocompleteSuggestions.isNotEmpty()) {
                    val chosen = autocompleteSuggestions.getOrElse(autocompleteSelectedIndex) { autocompleteSuggestions.first() }
                    acceptAutocompleteSuggestion(chosen)
                    return true
                }
                if ((keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) &&
                    autocompleteSelectedIndex in autocompleteSuggestions.indices
                ) {
                    acceptAutocompleteSuggestion(autocompleteSuggestions[autocompleteSelectedIndex])
                    return true
                }
            }

            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                commitActiveEditBox()
                return true
            }
            if (box.keyPressed(keyCode, scanCode, modifiers)) {
                return true
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers)
    }

    override fun charTyped(codePoint: Char, modifiers: Int): Boolean {
        val box = targetEditBox
        if (box != null && box.visible && box.isFocused) {
            if (box.charTyped(codePoint, modifiers)) {
                return true
            }
        }
        return super.charTyped(codePoint, modifiers)
    }

    override fun onClose() {
        cancelAndClose()
    }
}
