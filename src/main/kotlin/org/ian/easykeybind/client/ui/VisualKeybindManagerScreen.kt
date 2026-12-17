package org.ian.easykeybind.client.ui

import net.minecraft.ChatFormatting
import net.minecraft.Util
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.util.Mth
import org.ian.easykeybind.core.config.KeybindConfigStore
import org.ian.easykeybind.core.conflict.ConflictDetectionResult
import org.ian.easykeybind.core.conflict.ConflictDetector
import org.ian.easykeybind.core.conflict.QuickBindPlanner
import org.ian.easykeybind.core.keyboard.KeyboardLayout
import org.ian.easykeybind.core.keyboard.LegendFooterLayout
import org.ian.easykeybind.core.keyboard.VirtualKeyCellState
import org.ian.easykeybind.core.keyboard.VirtualKeyDef
import org.ian.easykeybind.core.keyboard.VirtualKeyStatus
import org.ian.easykeybind.core.keyboard.VirtualKeyboardState
import org.ian.easykeybind.core.model.ContextOverrideMode
import org.ian.easykeybind.core.model.IgnoreExecutionTiming
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.core.model.KeyModifierType
import org.ian.easykeybind.core.model.ModifierFilter
import org.ian.easykeybind.core.model.SmartRuleCondition
import org.ian.easykeybind.core.model.VirtualInputId
import org.ian.easykeybind.platform.KeyConflictResolver
import org.ian.easykeybind.platform.KeybindPlatformBridge
import org.ian.easykeybind.platform.ModIconCache
import org.ian.easykeybind.platform.RebindSpec
import org.lwjgl.glfw.GLFW
import java.io.File
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Dedicated full-screen Interactive Visual Keybind Manager opened by tapping the mod shortcut (default `/`).
 * Supports full-size 100% keyboard + Mouse Block visualization, GUI Scale responsiveness, search highlighting,
 * lateral/bottom Inspector Panel, Drag & Drop Move/Swap, Right-Click Context Menu, Presets Modal, and Custom Key Chords.
 */
class VisualKeybindManagerScreen(
    private val bridge: KeybindPlatformBridge,
    private val parentScreen: Screen? = null
) : Screen(Component.translatable("easykeybind.manager.title")) {

    private data class KeyRect(
        val keyDef: VirtualKeyDef,
        val info: ResolvedKeyInfo,
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int
    ) {
        fun contains(mx: Double, my: Double): Boolean =
            mx >= x && mx <= x + width && my >= y && my <= y + height
    }

    private data class FilterTabRect(
        val modifier: KeyModifierType,
        val isCustomPill: Boolean,
        val baseLabel: String,
        val conflictCount: Int,
        val label: String,
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int
    ) {
        fun contains(mx: Double, my: Double): Boolean =
            mx >= x && mx <= x + width && my >= y && my <= y + height
    }

    private enum class QuickVisualFilter(val translationKey: String) {
        ALL("easykeybind.manager.quick_filter.all"),
        CONFLICTS("easykeybind.manager.quick_filter.conflicts"),
        CHORDS("easykeybind.manager.quick_filter.chords"),
        IGNORED("easykeybind.manager.quick_filter.ignored")
    }

    private data class QuickFilterTabRect(
        val filter: QuickVisualFilter,
        val label: String,
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int
    ) {
        fun contains(mx: Double, my: Double): Boolean =
            mx >= x && mx <= x + width && my >= y && my <= y + height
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

    private enum class KeyMenuAction {
        PREVIEW_IN_RADIAL,
        PREVIEW_IGNORED_IN_RADIAL,
        IGNORE_ALL_ALWAYS,
        UNIGNORE_ALL_ON_KEY,
        RESTORE_DEFAULTS,
        UNBIND_ALL,
        USE_AS_MODIFIER,
        AUTO_RESOLVE,
        MOVE_MODIFIER_BINDS,
        SWAP_MODIFIER_BINDS
    }

    private enum class KeyMenuTone {
        STANDARD,
        MODIFIER,
        DANGER
    }

    private data class KeyMenuItem(
        val action: KeyMenuAction,
        val label: String,
        val badge: String?,
        val enabled: Boolean,
        val tone: KeyMenuTone,
        val y: Int,
        val height: Int
    )

    private class KeyContextMenu(
        val title: String,
        val statusText: String,
        val statusColor: Int,
        val keyRect: KeyRect?,
        val sourceModifierFilter: ModifierFilter?,
        val sourceModifierLabel: String?,
        val items: List<KeyMenuItem>,
        val dividerYs: List<Int>,
        val headerHeight: Int,
        val panelX: Int,
        val panelY: Int,
        val panelWidth: Int,
        val panelHeight: Int
    ) {
        fun isMouseOver(mx: Double, my: Double): Boolean =
            mx >= panelX && mx <= panelX + panelWidth && my >= panelY && my <= panelY + panelHeight

        fun hitTest(mx: Double, my: Double): KeyMenuItem? {
            if (!isMouseOver(mx, my)) return null
            return items.firstOrNull { my >= it.y && my < it.y + it.height && it.enabled }
        }
    }

    private data class PendingModifierTransfer(
        val sourceFilter: ModifierFilter,
        val sourceLabel: String,
        val swap: Boolean
    )

    private sealed class SearchSuggestion {
        data class ModSuggestion(
            val modId: String,
            val displayName: String,
            val bindCount: Int
        ) : SearchSuggestion()

        data class ActionSuggestion(
            val binding: KeyBindingSnapshot,
            val actionName: String,
            val keycapLabel: String
        ) : SearchSuggestion()
    }

    private data class CardRect(
        val binding: KeyBindingSnapshot,
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int
    ) {
        fun contains(mx: Double, my: Double): Boolean =
            mx >= x && mx <= x + width && my >= y && my <= y + height
    }

    private data class PendingCardDrag(
        val binding: KeyBindingSnapshot,
        val startX: Double,
        val startY: Double
    )

    private val frameTimer = ModernUiRenderer.FrameTimer()
    private val hoverAnimator = ModernUiRenderer.HoverAnimator(speed = 18f)
    private val switchAnimator = ModernUiRenderer.SwitchAnimator(speed = 18f)
    private var lastDt = 0.016f

    private val keyboardState = VirtualKeyboardState("", KeyModifierType.NONE)
    private var allBindings: List<KeyBindingSnapshot> = emptyList()

    private var selectedInputId: VirtualInputId? = null
    private var quickFilter: QuickVisualFilter = QuickVisualFilter.ALL
    private var searchQuery: String = ""
    private var matchingSearchKeys: Set<VirtualInputId> = emptySet()
    private var matchingSearchBindings: List<KeyBindingSnapshot> = emptyList()
    private var isBindPickerOpen: Boolean = false
    private var suppressSearchResponder: Boolean = false

    // Search bar Autocomplete state
    private var searchSuggestions: List<SearchSuggestion> = emptyList()
    private var autocompleteSelectedIndex: Int = -1
    private val autocompleteScroll = ModernUiRenderer.SmoothScrollState(speed = 22f)
    private var searchAutocompleteDismissed: Boolean = false
    private var autocompleteBounds: IntArray? = null // [x, y, w, h]
    private var autocompleteListTop: Int = 0
    private var autocompleteListBottom: Int = 0
    private val autocompleteClickRegions = mutableListOf<ClickRegion>()

    // Action Card Accordion & Direct Set Key Capture & Card-to-Key Drag
    private val expandedCardBindingIds = HashSet<String>()
    private val cardExpandAnim = HashMap<String, Float>()
    private val inspectorCardRects = mutableListOf<CardRect>()
    private var pendingCardDrag: PendingCardDrag? = null
    private var activeCardDragBinding: KeyBindingSnapshot? = null
    private var capturingBindingId: String? = null
    private var captureHeldFirstKey: KeyCode? = null
    private var captureHeldFirstStdMod: KeyModifierType? = null
    private var captureFirstKeyTimeMs: Long = 0L
    private var captureCancelBtnRect: ClickRegion? = null

    private val inspectorScroll = ModernUiRenderer.SmoothScrollState(speed = 20f)
    private var inspScrollbarTrackX = 0
    private var inspScrollbarTrackY = 0
    private var inspScrollbarTrackH = 0
    private var inspScrollbarThumbY = 0
    private var inspScrollbarThumbH = 0
    private var inspScrollbarDragging = false
    private var inspScrollbarDragGrabOffset = 0

    // Top bar widgets & rects
    private var searchBox: EditBox? = null
    private var searchFrameX = 0
    private var searchFrameY = 0
    private var searchFrameW = 0
    private var searchFrameH = 16
    private var clearSearchRect: ClickRegion? = null
    private var themesBtnRect: ClickRegion? = null
    private var presetsBtnRect: ClickRegion? = null
    private var combatToggleRect: ClickRegion? = null
    private var globalResetBtnRect: ClickRegion? = null
    private var closeBtnRect: ClickRegion? = null
    private var soloDeferBadgeRect: ClickRegion? = null
    private var transferCancelBtnRect: ClickRegion? = null

    // Theme appearance modal state
    private var themeOverlay: ThemeAppearanceOverlay? = null

    // Presets modal state & widgets
    private var isPresetsModalOpen: Boolean = false
    private var presetNameBox: EditBox? = null
    private var presetFrameX = 0
    private var presetFrameY = 0
    private var presetFrameW = 0
    private var presetFrameH = 16
    private var presetSavedNames: List<String> = emptyList()
    private val presetListScroll = ModernUiRenderer.SmoothScrollState(speed = 20f)
    private var presetScrollbarTrackX = 0
    private var presetScrollbarTrackY = 0
    private var presetScrollbarTrackH = 0
    private var presetScrollbarThumbY = 0
    private var presetScrollbarThumbH = 0
    private var presetScrollbarDragging = false
    private var presetScrollbarDragGrabOffset = 0
    private var presetListViewTop: Int = 0
    private var presetListViewBottom: Int = 0
    private var presetModalX: Int = 0
    private var presetModalY: Int = 0
    private var presetModalW: Int = 0
    private var presetModalH: Int = 0
    private var presetStatusText: String? = null
    private var presetStatusColor: Int = UiTheme.EMERALD_BRIGHT
    private val presetClickRegions = mutableListOf<ClickRegion>()

    private val hasModalOpen: Boolean
        get() = isPresetsModalOpen || themeOverlay != null

    // Layout rects
    private var topBarX = 0
    private var topBarY = 0
    private var topBarW = 0
    private var topBarH = 26

    private var kbPanelX = 0
    private var kbPanelY = 0
    private var kbPanelW = 0
    private var kbPanelH = 0
    private var kbMaxH = 200
    private var kbFillPanelH: Int? = null

    private var mouseBlockBoxX = 0
    private var mouseBlockBoxY = 0
    private var mouseBlockBoxW = 0
    private var mouseBlockBoxH = 0

    private var inspX = 0
    private var inspY = 0
    private var inspW = 0
    private var inspH = 0
    private var inspListTop = 0
    private var inspListBottom = 0

    private val keyRects = mutableListOf<KeyRect>()
    private val filterTabs = mutableListOf<FilterTabRect>()
    private val quickFilterTabs = mutableListOf<QuickFilterTabRect>()
    private val inspectorClickRegions = mutableListOf<ClickRegion>()

    // Drag & Drop state
    private var pendingDragKey: KeyRect? = null
    private var dragStartX = 0.0
    private var dragStartY = 0.0
    private var activeDragSource: KeyRect? = null

    // Right-click Context Menu
    private var keyContextMenu: KeyContextMenu? = null

    // Batch modifier Move/Swap visual target selection mode
    private var pendingModifierTransfer: PendingModifierTransfer? = null

    // Two-click "Reset Mod" confirmation deadline
    private var resetConfirmUntilMs: Long = 0L
    private var suppressSuperRenderBackground: Boolean = false

    private fun isResetConfirmArmed(): Boolean = System.currentTimeMillis() <= resetConfirmUntilMs

    private fun cancelKeyCapture() {
        capturingBindingId = null
        captureHeldFirstKey = null
        captureHeldFirstStdMod = null
        captureFirstKeyTimeMs = 0L
        captureCancelBtnRect = null
    }

    private fun finishKeyCapture(
        bindId: String,
        key: KeyCode,
        stdMod: KeyModifierType,
        customMod: KeyCode?
    ) {
        cancelKeyCapture()
        expandedCardBindingIds.add(bindId)
        if (searchQuery.isBlank() && selectedInputId != null) {
            keyboardState.modifierFilter = ModifierFilter(
                standard = if (customMod != null && !customMod.isUnknown) KeyModifierType.NONE else stdMod,
                customKey = customMod?.takeUnless { it.isUnknown }
            )
            selectedInputId = VirtualInputId(key.type, key.value)
            isBindPickerOpen = false
            inspectorScroll.jumpTo(0f)
        }
        refreshData()
    }

    private fun isSearchAutocompleteVisible(): Boolean {
        return !hasModalOpen &&
            pendingModifierTransfer == null &&
            capturingBindingId == null &&
            searchBox?.isFocused == true &&
            searchQuery.isNotBlank() &&
            searchSuggestions.isNotEmpty() &&
            !searchAutocompleteDismissed
    }

    private fun stepCardExpand(bindingId: String, dt: Float): Float {
        val expanded = bindingId in expandedCardBindingIds || capturingBindingId == bindingId
        val target = if (expanded) 1f else 0f
        val cur = cardExpandAnim[bindingId] ?: 0f
        val next = Mth.lerp(ModernUiRenderer.expLerpFactor(16f, dt), cur, target)
        val snapped = if (kotlin.math.abs(next - target) < 0.004f) target else next
        if (snapped == 0f) {
            cardExpandAnim.remove(bindingId)
        } else {
            cardExpandAnim[bindingId] = snapped
        }
        return snapped
    }

    private fun drawGlassPanel(
        guiGraphics: GuiGraphics,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        fillColor: Int = UiTheme.PANEL_BG,
        borderColor: Int = UiTheme.PANEL_BORDER,
        withShadow: Boolean = true
    ) {
        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = x,
            y = y,
            w = width,
            h = height,
            radius = UiTheme.RADIUS_PANEL,
            fillColor = fillColor,
            borderColor = borderColor,
            shadowSpread = if (withShadow) 8f else 0f,
            shadowAlpha = if (withShadow) 0.34f else 0f,
            topHighlight = true
        )
    }

    override fun isPauseScreen(): Boolean = false

    override fun init() {
        super.init()
        frameTimer.reset()
        pendingModifierTransfer = null
        keyContextMenu = null
        resetConfirmUntilMs = 0L
        inspScrollbarDragging = false
        presetScrollbarDragging = false
        cancelKeyCapture()
        pendingCardDrag = null
        activeCardDragBinding = null
        searchAutocompleteDismissed = false
        autocompleteSelectedIndex = -1
        autocompleteScroll.jumpTo(0f)
        autocompleteBounds = null
        autocompleteClickRegions.clear()
        val previousQuery = searchQuery
        val previousPresetName = presetNameBox?.value ?: ""
        val searchBoxW = computeSearchBoxWidth()

        val box = EditBox(
            font,
            0,
            0,
            searchBoxW,
            16,
            Component.translatable("easykeybind.manager.search_hint")
        )
        box.setBordered(false)
        box.setMaxLength(80)
        box.setHint(Component.translatable("easykeybind.manager.search_hint").withStyle(ChatFormatting.DARK_GRAY))
        box.setTextColor(UiTheme.TEXT_PRIMARY)
        box.value = previousQuery
        box.visible = !hasModalOpen
        box.setResponder { query ->
            searchQuery = query
            inspectorScroll.jumpTo(0f)
            if (!suppressSearchResponder) {
                selectedInputId = null
                isBindPickerOpen = false
                cancelKeyCapture()
                searchAutocompleteDismissed = false
                autocompleteSelectedIndex = -1
                autocompleteScroll.jumpTo(0f)
            }
            updateSearchMatches()
        }
        searchBox = addRenderableWidget(box)

        val pBox = EditBox(
            font,
            0,
            0,
            140,
            16,
            Component.translatable("easykeybind.manager.presets.name_hint")
        )
        pBox.setBordered(false)
        pBox.setMaxLength(48)
        pBox.setHint(Component.translatable("easykeybind.manager.presets.name_hint").withStyle(ChatFormatting.DARK_GRAY))
        pBox.setTextColor(UiTheme.TEXT_PRIMARY)
        pBox.value = previousPresetName
        pBox.visible = isPresetsModalOpen
        presetNameBox = addRenderableWidget(pBox)

        if (isPresetsModalOpen) {
            presetSavedNames = bridge.listSavedPresets()
        }

        refreshData()
        computeLayout()
    }

    override fun onClose() {
        pendingModifierTransfer = null
        keyContextMenu = null
        isPresetsModalOpen = false
        themeOverlay = null
        resetConfirmUntilMs = 0L
        inspScrollbarDragging = false
        presetScrollbarDragging = false
        cancelKeyCapture()
        pendingCardDrag = null
        activeCardDragBinding = null
        searchAutocompleteDismissed = true
        autocompleteBounds = null
        searchBox?.visible = true
        presetNameBox?.visible = false
        val restoreTarget = parentScreen?.takeUnless {
            it is RadialKeybindScreen || it is VisualKeybindManagerScreen
        }
        minecraft?.setScreen(restoreTarget)
    }

    override fun resize(minecraft: Minecraft, width: Int, height: Int) {
        super.resize(minecraft, width, height)
        themeOverlay?.updateScreenSize(width, height)
    }

    private fun computeThemesButtonWidth(): Int {
        val lblW = font.width(Component.translatable("easykeybind.manager.btn.themes").string)
        val scale = if (width < 540) 0.72f else 0.76f
        return (lblW * scale).roundToInt().coerceIn(48, 86) + 20
    }

    private fun computePresetsButtonWidth(): Int {
        val lblW = font.width(Component.translatable("easykeybind.manager.btn.presets").string)
        val scale = if (width < 540) 0.72f else 0.76f
        return (lblW * scale).roundToInt().coerceIn(48, 86) + 12
    }

    private fun computeCombatToggleWidth(): Int {
        val onW = font.width(Component.translatable("easykeybind.manager.combat_on").string)
        val offW = font.width(Component.translatable("easykeybind.manager.combat_off").string)
        val scale = if (width < 540) 0.72f else 0.76f
        return (max(onW, offW) * scale).roundToInt().coerceIn(58, 120) + 12
    }

    private fun computeGlobalResetWidth(): Int {
        val normalW = font.width(Component.translatable("easykeybind.manager.btn.reset_global").string)
        val confirmW = font.width(Component.translatable("easykeybind.manager.btn.reset_confirm").string)
        val scale = if (width < 540) 0.70f else 0.75f
        return (max(normalW, confirmW) * scale).roundToInt().coerceIn(58, 128) + 12
    }

    private fun computeSearchBoxWidth(): Int {
        val outerMargin = if (width < 520) 6 else 12
        val titleZoneW = if (width < 540) 60 else 112
        val themesW = computeThemesButtonWidth()
        val presetsW = computePresetsButtonWidth()
        val combatW = computeCombatToggleWidth()
        val resetW = computeGlobalResetWidth()
        val closeW = if (width < 540) 38 else 48
        return (width - outerMargin * 2 - titleZoneW - themesW - presetsW - combatW - resetW - closeW - 52).coerceIn(48, 180)
    }

    private fun refreshData() {
        allBindings = bridge.snapshotAllBindings()
        keyboardState.refresh(allBindings, bridge.getDiscoveredMouseButtons())
        updateSearchMatches()
        if (kbPanelW > 0) {
            layoutKeyboardInPanel(kbPanelX, kbPanelY, kbPanelW, kbMaxH, kbFillPanelH)
        }
    }

    private fun formatCompactKeycap(binding: KeyBindingSnapshot): String {
        if (binding.key.isUnknown) {
            return KeyboardKeyInfoResolver.safeGetInputKeyDisplayName(com.mojang.blaze3d.platform.InputConstants.UNKNOWN)
        }
        val keyPart = if (binding.key.type == KeyInputType.MOUSE) {
            KeyboardKeyInfoResolver.compactMouseLabel(binding.key.value, binding.key.displayLabel)
        } else {
            val matchedRect = keyRects.firstOrNull {
                it.keyDef.inputType == binding.key.type && it.keyDef.glfwCode == binding.key.value
            }
            matchedRect?.info?.keycapLabel ?: binding.key.displayLabel
        }
        return binding.formatCombo(keyPart)
    }

    private fun updateSearchMatches() {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) {
            matchingSearchKeys = emptySet()
            matchingSearchBindings = emptyList()
            searchSuggestions = emptyList()
            autocompleteSelectedIndex = -1
            autocompleteBounds = null
            autocompleteClickRegions.clear()
            return
        }

        val matches = allBindings.filter { binding ->
            val translatedName = Component.translatable(binding.id).string.lowercase()
            val translatedCat = Component.translatable(binding.categoryId).string.lowercase()
            translatedName.contains(q) ||
                binding.id.lowercase().contains(q) ||
                binding.modDisplayName.lowercase().contains(q) ||
                binding.modId.lowercase().contains(q) ||
                translatedCat.contains(q)
        }
        matchingSearchBindings = matches
        matchingSearchKeys = matches.mapNotNull { b ->
            if (!b.key.isUnknown && b.matchesFilter(keyboardState.modifierFilter)) {
                VirtualInputId(b.key.type, b.key.value)
            } else {
                null
            }
        }.toSet()

        val modCounts = LinkedHashMap<String, Pair<String, Int>>()
        for (b in allBindings) {
            val prev = modCounts[b.modId]
            if (prev == null) {
                modCounts[b.modId] = b.modDisplayName to 1
            } else {
                modCounts[b.modId] = prev.first to (prev.second + 1)
            }
        }
        val modSuggestions = modCounts.entries
            .filter { (modId, pair) ->
                modId.lowercase().contains(q) || pair.first.lowercase().contains(q)
            }
            .sortedWith(
                compareByDescending<Map.Entry<String, Pair<String, Int>>> {
                    it.value.first.lowercase().startsWith(q) || it.key.lowercase().startsWith(q)
                }.thenByDescending { it.value.second }
                    .thenBy { it.value.first.lowercase() }
            )
            .take(4)
            .map { (modId, pair) ->
                SearchSuggestion.ModSuggestion(
                    modId = modId,
                    displayName = pair.first,
                    bindCount = pair.second
                )
            }

        val actionSuggestions = matches
            .map { b -> b to Component.translatable(b.id).string }
            .sortedWith(
                compareByDescending<Pair<KeyBindingSnapshot, String>> {
                    it.second.lowercase().startsWith(q)
                }.thenBy { it.second.lowercase() }
            )
            .take(10)
            .map { (b, actionName) ->
                SearchSuggestion.ActionSuggestion(
                    binding = b,
                    actionName = actionName,
                    keycapLabel = formatCompactKeycap(b)
                )
            }

        searchSuggestions = modSuggestions + actionSuggestions
        if (searchSuggestions.isEmpty()) {
            autocompleteSelectedIndex = -1
        } else if (autocompleteSelectedIndex >= searchSuggestions.size) {
            autocompleteSelectedIndex = searchSuggestions.lastIndex
        }
    }

    private fun openThemeOverlay() {
        closePresetsModal()
        keyContextMenu = null
        activeDragSource = null
        pendingDragKey = null
        pendingCardDrag = null
        activeCardDragBinding = null
        cancelKeyCapture()
        searchAutocompleteDismissed = true
        isBindPickerOpen = false
        searchBox?.visible = false
        searchBox?.isFocused = false
        themeOverlay = ThemeAppearanceOverlay(
            bridge = bridge,
            screenWidth = width,
            screenHeight = height,
            onThemeChanged = {},
            onClose = { closeThemeOverlay() }
        )
    }

    private fun closeThemeOverlay() {
        themeOverlay = null
        searchBox?.visible = (pendingModifierTransfer == null && !isPresetsModalOpen)
    }

    private fun openPresetsModal() {
        themeOverlay = null
        keyContextMenu = null
        activeDragSource = null
        pendingDragKey = null
        pendingCardDrag = null
        activeCardDragBinding = null
        cancelKeyCapture()
        searchAutocompleteDismissed = true
        isBindPickerOpen = false
        presetStatusText = null
        presetListScroll.jumpTo(0f)
        presetScrollbarDragging = false
        isPresetsModalOpen = true
        presetSavedNames = bridge.listSavedPresets()
        searchBox?.visible = false
        searchBox?.isFocused = false
        presetNameBox?.visible = true
        presetNameBox?.isFocused = true
        computeLayout()
    }

    private fun closePresetsModal() {
        isPresetsModalOpen = false
        presetStatusText = null
        presetClickRegions.clear()
        presetScrollbarDragging = false
        presetNameBox?.isFocused = false
        presetNameBox?.visible = false
        searchBox?.visible = (pendingModifierTransfer == null && themeOverlay == null)
    }

    private fun openSmartRuleModal(binding: KeyBindingSnapshot) {
        closePresetsModal()
        themeOverlay = null
        keyContextMenu = null
        activeDragSource = null
        pendingDragKey = null
        pendingCardDrag = null
        activeCardDragBinding = null
        cancelKeyCapture()
        searchAutocompleteDismissed = true
        isBindPickerOpen = false
        val capturedContext = bridge.getCurrentRuleContext()
        Minecraft.getInstance().setScreen(
            SmartVisibilityRulesScreen(
                binding = binding,
                bridge = bridge,
                parentScreen = this,
                initialRuleContext = capturedContext,
                onSaved = { savedRule ->
                    if (savedRule != null && !savedRule.isEmpty) {
                        bridge.setSmartRulesEnabled(true)
                    }
                    refreshData()
                }
            )
        )
    }

    private fun computeLayout() {
        val outerMargin = if (width < 520) 6 else 10
        topBarX = outerMargin
        topBarY = outerMargin
        topBarW = width - outerMargin * 2
        topBarH = if (height < 300) 24 else 28

        val closeW = if (width < 540) 38 else 48
        val closeH = topBarH - 8
        val closeX = topBarX + topBarW - closeW - 4
        val closeY = topBarY + (topBarH - closeH) / 2
        closeBtnRect = ClickRegion(closeX, closeY, closeW, closeH) { onClose() }

        val resetW = computeGlobalResetWidth()
        val resetX = closeX - resetW - 4
        globalResetBtnRect = ClickRegion(resetX, closeY, resetW, closeH) {
            keyContextMenu = null
            activeDragSource = null
            pendingDragKey = null
            pendingCardDrag = null
            activeCardDragBinding = null
            cancelKeyCapture()
            expandedCardBindingIds.clear()
            cardExpandAnim.clear()
            if (isResetConfirmArmed()) {
                bridge.resetAllModSettings()
                resetConfirmUntilMs = 0L
                keyboardState.selectedModifier = KeyModifierType.NONE
                quickFilter = QuickVisualFilter.ALL
                selectedInputId = null
                isBindPickerOpen = false
                inspectorScroll.jumpTo(0f)
                refreshData()
            } else {
                resetConfirmUntilMs = System.currentTimeMillis() + 4000L
            }
        }

        val combatW = computeCombatToggleWidth()
        val combatX = resetX - combatW - 4
        combatToggleRect = ClickRegion(combatX, closeY, combatW, closeH) {
            bridge.toggleCombatScrollMode()
        }

        val presetsW = computePresetsButtonWidth()
        val presetsX = combatX - presetsW - 4
        presetsBtnRect = ClickRegion(presetsX, closeY, presetsW, closeH) {
            openPresetsModal()
        }

        val themesW = computeThemesButtonWidth()
        val themesX = presetsX - themesW - 4
        themesBtnRect = ClickRegion(themesX, closeY, themesW, closeH) {
            openThemeOverlay()
        }

        val clearSize = 14
        val clearX = themesX - clearSize - 5
        val clearY = topBarY + (topBarH - clearSize) / 2
        clearSearchRect = ClickRegion(clearX, clearY, clearSize, clearSize) {
            suppressSearchResponder = true
            searchBox?.value = ""
            suppressSearchResponder = false
            searchQuery = ""
            selectedInputId = null
            isBindPickerOpen = false
            cancelKeyCapture()
            searchAutocompleteDismissed = true
            autocompleteSelectedIndex = -1
            inspectorScroll.jumpTo(0f)
            updateSearchMatches()
        }

        val searchW = computeSearchBoxWidth()
        searchFrameH = 16
        searchFrameW = searchW
        searchFrameX = clearX - searchW - 4
        searchFrameY = topBarY + (topBarH - searchFrameH) / 2
        searchBox?.let { box ->
            box.x = searchFrameX + 6
            box.y = searchFrameY + (searchFrameH - font.lineHeight) / 2 + 1
            box.width = (searchFrameW - 12).coerceAtLeast(24)
            box.height = searchFrameH - 2
        }

        presetModalW = min(380, (width - 24).coerceAtLeast(240))
        presetModalH = min(314, (height - 24).coerceAtLeast(190))
        presetModalX = (width - presetModalW) / 2
        presetModalY = (height - presetModalH) / 2
        run {
            val modalPad = 12
            val saveBtnW = 54
            presetFrameW = (presetModalW - modalPad * 2 - saveBtnW - 6).coerceAtLeast(80)
            presetFrameH = 16
            presetFrameX = presetModalX + modalPad
            presetFrameY = presetModalY + 31
            presetNameBox?.let { pBox ->
                pBox.x = presetFrameX + 6
                pBox.y = presetFrameY + (presetFrameH - font.lineHeight) / 2 + 1
                pBox.width = (presetFrameW - 12).coerceAtLeast(40)
                pBox.height = presetFrameH - 2
            }
        }

        val bodyGap = if (height < 300) 5 else UiTheme.PANEL_GAP
        val bodyTop = topBarY + topBarH + bodyGap
        val bodyH = (height - outerMargin - bodyTop).coerceAtLeast(120)

        val stackedMode = width < 620
        if (!stackedMode) {
            val colGap = if (width < 740) 6 else UiTheme.PANEL_GAP
            inspW = (topBarW * 0.32f).roundToInt().coerceIn(195, 315)
            kbPanelW = topBarW - inspW - colGap
            kbPanelX = outerMargin
            kbPanelY = bodyTop
            layoutKeyboardInPanel(kbPanelX, kbPanelY, kbPanelW, bodyH, fillPanelHeight = bodyH)

            inspX = kbPanelX + kbPanelW + colGap
            inspY = bodyTop
            inspH = bodyH
        } else {
            kbPanelX = outerMargin
            kbPanelY = bodyTop
            kbPanelW = topBarW
            val maxKbCap = (bodyH - 80).coerceAtLeast(156)
            val maxKbH = (bodyH * 0.62f).roundToInt().coerceIn(156, min(204, maxKbCap))
            layoutKeyboardInPanel(kbPanelX, kbPanelY, kbPanelW, maxKbH, fillPanelHeight = null)

            inspX = outerMargin
            inspY = kbPanelY + kbPanelH + (if (height < 300) 5 else UiTheme.PANEL_GAP)
            inspW = topBarW
            inspH = (height - outerMargin - inspY).coerceAtLeast(72)
        }
    }

    private fun layoutKeyboardInPanel(
        panelX: Int,
        panelY: Int,
        panelW: Int,
        maxH: Int,
        fillPanelHeight: Int?
    ) {
        kbMaxH = maxH
        kbFillPanelH = fillPanelHeight

        val pad = if (panelW < 420) 5 else 8
        val filterH = if (height < 300) 14 else 16
        val quickFilterH = if (height < 300) 12 else 14
        val footerH = LegendFooterLayout.DEFAULT.totalHeight
        val footerTopGap = 6
        val rowGap = if (panelW < 450 || height < 310) 2 else 3
        val keyGap = if (panelW < 450) 1 else 2

        val usableKeyW = panelW - pad * 2
        val unitPx = usableKeyW / KeyboardLayout.TOTAL_WIDTH_UNITS

        val overhead = pad * 2 + filterH + 4 + quickFilterH + 5 + footerH + footerTopGap
        val maxKeyH = ((maxH - overhead - (KeyboardLayout.TOTAL_ROWS - 1) * rowGap) / KeyboardLayout.TOTAL_ROWS)
            .coerceAtLeast(11)
        val keyH = (unitPx * 1.02f).roundToInt().coerceIn(11, min(30, maxKeyH))

        val gridH = KeyboardLayout.TOTAL_ROWS * keyH + (KeyboardLayout.TOTAL_ROWS - 1) * rowGap
        val naturalHeight = overhead + gridH
        kbPanelH = fillPanelHeight ?: naturalHeight

        val filterTop = panelY + pad
        val quickFilterTop = filterTop + filterH + 4
        val keyGridTopMin = quickFilterTop + quickFilterH + 5
        val keyGridBottomMax = panelY + kbPanelH - pad - footerH - footerTopGap
        val extraVertical = ((keyGridBottomMax - keyGridTopMin) - gridH).coerceAtLeast(0) / 2
        val keyAreaTop = keyGridTopMin + extraVertical

        val extraMouseButtons = bridge.getDiscoveredMouseButtons() +
            keyboardState.getAllCellStates().keys.filter { it.type == KeyInputType.MOUSE }.map { it.code }
        val extraMouseSet = extraMouseButtons.toSet()

        // Modifier pill bar
        filterTabs.clear()
        val standardModifiers = listOf(
            KeyModifierType.NONE,
            KeyModifierType.SHIFT,
            KeyModifierType.RIGHT_SHIFT,
            KeyModifierType.CONTROL,
            KeyModifierType.RIGHT_CONTROL,
            KeyModifierType.ALT,
            KeyModifierType.RIGHT_ALT
        )
        val activeCustom = keyboardState.customModifierKey
        val pillEntries = buildList {
            for (mod in standardModifiers) {
                val baseLabel = Component.translatable(mod.translationKey).string
                val tabFilter = ModifierFilter(standard = mod, customKey = null)
                val conflictCount = VirtualKeyboardState.countConflictingKeys(tabFilter, allBindings, extraMouseSet)
                add(Triple(mod, false, Pair(baseLabel, conflictCount)))
            }
            if (activeCustom != null && !activeCustom.isUnknown) {
                val baseLabel = Component.translatable("easykeybind.modifier.custom_pill", activeCustom.displayLabel).string
                val tabFilter = ModifierFilter(standard = KeyModifierType.NONE, customKey = activeCustom)
                val conflictCount = VirtualKeyboardState.countConflictingKeys(tabFilter, allBindings, extraMouseSet)
                add(Triple(KeyModifierType.NONE, true, Pair(baseLabel, conflictCount)))
            }
        }

        val tabGap = 2
        val weights = pillEntries.map { (_, _, meta) ->
            val (baseLabel, conflictCount) = meta
            val fullLabel = if (conflictCount > 0) "$baseLabel [$conflictCount]" else baseLabel
            (font.width(fullLabel) * 0.78f + 9).roundToInt().coerceAtLeast(24)
        }
        val totalW = weights.sum().toFloat().coerceAtLeast(1f)
        val availTabW = usableKeyW - tabGap * (pillEntries.size - 1)
        var fx = panelX + pad
        pillEntries.forEachIndexed { idx, (mod, isCustom, meta) ->
            val (baseLabel, conflictCount) = meta
            val fullLabel = if (conflictCount > 0) "$baseLabel [$conflictCount]" else baseLabel
            val tw = if (idx == pillEntries.lastIndex) {
                (panelX + panelW - pad) - fx
            } else {
                ((weights[idx] / totalW) * availTabW).roundToInt().coerceAtLeast(18)
            }
            filterTabs += FilterTabRect(mod, isCustom, baseLabel, conflictCount, fullLabel, fx, filterTop, tw, filterH)
            fx += tw + tabGap
        }

        // Quick filter bar directly beneath modifier tabs
        quickFilterTabs.clear()
        val qGap = 3
        val qEntries = QuickVisualFilter.entries.map { qf ->
            qf to Component.translatable(qf.translationKey).string
        }
        val qWidths = qEntries.map { (_, lbl) ->
            (font.width(lbl) * 0.72f + 12).roundToInt().coerceAtLeast(32)
        }
        val totalQW = qWidths.sum() + qGap * (qEntries.size - 1)
        var qx = panelX + pad
        if (totalQW > usableKeyW) {
            val scaleDown = usableKeyW.toFloat() / totalQW.toFloat().coerceAtLeast(1f)
            qEntries.forEachIndexed { idx, (qf, lbl) ->
                val qw = if (idx == qEntries.lastIndex) {
                    (panelX + panelW - pad) - qx
                } else {
                    (qWidths[idx] * scaleDown).roundToInt().coerceAtLeast(24)
                }
                quickFilterTabs += QuickFilterTabRect(qf, lbl, qx, quickFilterTop, qw, quickFilterH)
                qx += qw + qGap
            }
        } else {
            qEntries.forEachIndexed { idx, (qf, lbl) ->
                val qw = qWidths[idx]
                quickFilterTabs += QuickFilterTabRect(qf, lbl, qx, quickFilterTop, qw, quickFilterH)
                qx += qw + qGap
            }
        }

        // Keyboard + Mouse Block keys
        val mouseDefs = KeyboardLayout.mouseKeys(extraMouseSet)
        val allDefs = KeyboardLayout.allKeys + mouseDefs

        keyRects.clear()
        for (keyDef in allDefs) {
            val kx = (panelX + pad + keyDef.xUnits * unitPx).roundToInt()
            val kxEnd = (panelX + pad + (keyDef.xUnits + keyDef.widthUnits) * unitPx).roundToInt()
            val kw = (kxEnd - kx - keyGap).coerceAtLeast(6)
            val rowY = keyAreaTop + keyDef.rowIndex * (keyH + rowGap)
            val kh = keyDef.heightRows * keyH + (keyDef.heightRows - 1) * rowGap

            keyRects += KeyRect(
                keyDef = keyDef,
                info = KeyboardKeyInfoResolver.resolve(keyDef),
                x = kx,
                y = rowY,
                width = kw,
                height = kh
            )
        }

        val mouseStartX = (panelX + pad + KeyboardLayout.MOUSE_BLOCK_OFFSET_UNITS * unitPx).roundToInt() - 2
        val mouseEndX = (panelX + pad + (KeyboardLayout.MOUSE_BLOCK_OFFSET_UNITS + KeyboardLayout.MOUSE_BLOCK_WIDTH_UNITS) * unitPx).roundToInt() - keyGap + 2
        val mouseMaxRow = mouseDefs.maxOfOrNull { it.rowIndex + it.heightRows } ?: 4
        mouseBlockBoxX = mouseStartX
        mouseBlockBoxY = keyAreaTop - 2
        mouseBlockBoxW = (mouseEndX - mouseStartX).coerceAtLeast(14)
        mouseBlockBoxH = mouseMaxRow * keyH + (mouseMaxRow - 1) * rowGap + 4
    }

    override fun renderBackground(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        if (suppressSuperRenderBackground) return
        if (minecraft?.level == null) {
            this.renderPanorama(guiGraphics, partialTick)
        }
        this.renderBlurredBackground(partialTick)
        guiGraphics.fill(0, 0, width, height, UiTheme.BACKDROP_SCRIM)
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        lastDt = frameTimer.nextDeltaSeconds()
        inspectorScroll.update(lastDt)
        presetListScroll.update(lastDt)
        autocompleteScroll.update(lastDt)

        searchBox?.visible = (pendingModifierTransfer == null && !hasModalOpen)
        presetNameBox?.visible = isPresetsModalOpen

        renderBackground(guiGraphics, mouseX, mouseY, partialTick)

        renderTopBar(guiGraphics, mouseX, mouseY)
        renderKeyboardPanel(guiGraphics, mouseX, mouseY)
        renderInspectorPanel(guiGraphics, mouseX, mouseY)

        // Render EditBox widget inside top bar without re-running renderBackground
        suppressSuperRenderBackground = true
        try {
            super.render(guiGraphics, mouseX, mouseY, partialTick)
        } finally {
            suppressSuperRenderBackground = false
        }

        // Render clear button ('x') next to search box
        if (pendingModifierTransfer == null && !hasModalOpen) {
            clearSearchRect?.let { clear ->
                val hovered = clear.contains(mouseX.toDouble(), mouseY.toDouble())
                val hoverT = hoverAnimator.step("clear_search", hovered, lastDt)
                ModernUiRenderer.drawModernButton(
                    guiGraphics = guiGraphics,
                    font = font,
                    x = clear.x,
                    y = clear.y,
                    w = clear.width,
                    h = clear.height,
                    radius = UiTheme.RADIUS_BUTTON,
                    label = "",
                    hoverT = hoverT,
                    fillNormal = UiTheme.CARD_BG_SOFT,
                    fillHover = UiTheme.CYAN_FILL_SOFT,
                    borderNormal = UiTheme.PANEL_BORDER,
                    borderHover = UiTheme.CYAN_ACCENT,
                    textNormal = if (searchQuery.isNotEmpty()) UiTheme.TEXT_PRIMARY else UiTheme.TEXT_MUTED,
                    textHover = UiTheme.TEXT_PRIMARY,
                    scale = 0.85f
                )
                val crossNormal = if (searchQuery.isNotEmpty()) UiTheme.TEXT_PRIMARY else UiTheme.TEXT_MUTED
                ModernUiRenderer.drawVectorCross(
                    guiGraphics = guiGraphics,
                    cx = clear.x + clear.width * 0.5f,
                    cy = clear.y + clear.height * 0.5f,
                    size = 5.5f,
                    thickness = 1.4f,
                    color = ModernUiRenderer.lerpColor(hoverT, crossNormal, UiTheme.TEXT_PRIMARY)
                )
            }
        }

        // Drag ghost badges following cursor (Z = 350f)
        if (!hasModalOpen) {
            activeDragSource?.let { source ->
                renderDragGhost(guiGraphics, source, mouseX, mouseY)
            }
            activeCardDragBinding?.let { draggedBinding ->
                renderCardDragGhost(guiGraphics, draggedBinding, mouseX, mouseY)
            }
        }

        // Right-click context menu on a key/tab (Z = 400f), Search autocomplete (Z = 410f), Presets modal (Z = 420f), or Themes modal
        if (themeOverlay != null) {
            autocompleteBounds = null
            autocompleteClickRegions.clear()
            themeOverlay?.render(guiGraphics, font, mouseX, mouseY)
        } else if (isPresetsModalOpen) {
            autocompleteBounds = null
            autocompleteClickRegions.clear()
            renderPresetsModal(guiGraphics, mouseX, mouseY, partialTick)
        } else {
            if (keyContextMenu == null && pendingModifierTransfer == null && isSearchAutocompleteVisible()) {
                renderSearchAutocompleteDropdown(guiGraphics, mouseX, mouseY)
            } else {
                autocompleteBounds = null
                autocompleteClickRegions.clear()
            }

            keyContextMenu?.let { menu ->
                renderKeyContextMenu(guiGraphics, menu, mouseX, mouseY)
            } ?: run {
                val transfer = pendingModifierTransfer
                if (transfer != null) {
                    val hoveredTab = filterTabs.firstOrNull { it.contains(mouseX.toDouble(), mouseY.toDouble()) }
                    if (hoveredTab != null) {
                        val resolved = resolveTabFilterAndLabel(hoveredTab)
                        if (resolved != null && !resolved.first.isSameModifier(transfer.sourceFilter)) {
                            renderTransferTargetTooltip(guiGraphics, transfer, resolved.first, resolved.second, mouseX, mouseY)
                        }
                    } else {
                        val hoveredKey = keyRects.firstOrNull { it.contains(mouseX.toDouble(), mouseY.toDouble()) }
                        if (hoveredKey != null) {
                            val isEsc = hoveredKey.keyDef.inputType == KeyInputType.KEYBOARD &&
                                hoveredKey.keyDef.glfwCode == GLFW.GLFW_KEY_ESCAPE
                            val keyCode = KeyboardKeyInfoResolver.toKeyCode(hoveredKey.keyDef)
                            val targetFilter = VirtualKeyboardState.modifierFilterForKey(keyCode)
                            if (!isEsc && !targetFilter.isSameModifier(transfer.sourceFilter)) {
                                renderTransferTargetTooltip(guiGraphics, transfer, targetFilter, hoveredKey.info.displayTitle, mouseX, mouseY)
                            }
                        }
                    }
                } else if (
                    activeDragSource == null &&
                    activeCardDragBinding == null &&
                    !isSearchAutocompleteVisible() &&
                    capturingBindingId == null
                ) {
                    if (globalResetBtnRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true) {
                        renderGlobalResetTooltip(guiGraphics, mouseX, mouseY)
                    } else if (combatToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true) {
                        renderFreeLookTooltip(guiGraphics, mouseX, mouseY)
                    } else if (presetsBtnRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true) {
                        renderPresetsTooltip(guiGraphics, mouseX, mouseY)
                    } else if (themesBtnRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true) {
                        renderThemesTooltip(guiGraphics, mouseX, mouseY)
                    } else if (soloDeferBadgeRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true) {
                        renderSoloDeferTooltip(guiGraphics, mouseX, mouseY)
                    } else {
                        val hoveredTab = filterTabs.firstOrNull { it.contains(mouseX.toDouble(), mouseY.toDouble()) }
                        if (hoveredTab != null) {
                            val resolved = resolveTabFilterAndLabel(hoveredTab)
                            if (resolved != null) {
                                val modCount = allBindings.count { !it.key.isUnknown && it.matchesFilter(resolved.first) }
                                if (modCount > 0) {
                                    renderModifierTabTooltip(guiGraphics, resolved.second, modCount, mouseX, mouseY)
                                }
                            }
                        } else {
                            val hoveredKey = keyRects.firstOrNull { it.contains(mouseX.toDouble(), mouseY.toDouble()) }
                            hoveredKey?.let { kr ->
                                keyboardState.getCellState(kr.keyDef.inputId)?.let { cell ->
                                    if (cell.allBindingsForKeyAndModifier.isNotEmpty() || cell.modifierUsedInBindings.isNotEmpty()) {
                                        renderKeyTooltip(guiGraphics, kr, cell, mouseX, mouseY)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun renderTopBar(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        transferCancelBtnRect = null
        val transfer = pendingModifierTransfer
        if (transfer != null) {
            val accentColor = if (transfer.swap) UiTheme.GOLD_BORDER else UiTheme.CYAN_BORDER
            val fillColor = if (transfer.swap) 0xD8241707.toInt() else 0xD80A1E2F.toInt()
            drawGlassPanel(
                guiGraphics = guiGraphics,
                x = topBarX,
                y = topBarY,
                width = topBarW,
                height = topBarH,
                fillColor = fillColor,
                borderColor = accentColor
            )
            val cancelLabel = Component.translatable("easykeybind.manager.transfer.cancel").string
            val cancelW = (font.width(cancelLabel) * 0.80f).roundToInt().coerceIn(50, 96) + 12
            val cancelH = topBarH - 8
            val cancelX = topBarX + topBarW - cancelW - 6
            val cancelY = topBarY + (topBarH - cancelH) / 2
            val cancelHover = mouseX >= cancelX && mouseX <= cancelX + cancelW &&
                mouseY >= cancelY && mouseY <= cancelY + cancelH
            val cancelT = hoverAnimator.step("transfer_cancel", cancelHover, lastDt)
            ModernUiRenderer.drawModernButton(
                guiGraphics = guiGraphics,
                font = font,
                x = cancelX,
                y = cancelY,
                w = cancelW,
                h = cancelH,
                radius = UiTheme.RADIUS_BUTTON,
                label = cancelLabel,
                hoverT = cancelT,
                fillNormal = UiTheme.CARD_BG_SOFT,
                fillHover = UiTheme.RED_FILL_HOVER,
                borderNormal = UiTheme.PANEL_BORDER,
                borderHover = UiTheme.RED_BORDER,
                textNormal = UiTheme.TEXT_SECONDARY,
                textHover = UiTheme.TEXT_PRIMARY,
                scale = 0.78f
            )
            transferCancelBtnRect = ClickRegion(cancelX, cancelY, cancelW, cancelH) {
                pendingModifierTransfer = null
                searchBox?.visible = true
            }

            val bannerKey = if (transfer.swap) {
                "easykeybind.manager.transfer.banner_swap"
            } else {
                "easykeybind.manager.transfer.banner_move"
            }
            val bannerText = Component.translatable(bannerKey, transfer.sourceLabel).string
            val availBannerW = (cancelX - (topBarX + 10) - 8).coerceAtLeast(60)
            val rawBannerW = font.width(bannerText).coerceAtLeast(1)
            val bannerScale = (availBannerW.toFloat() / rawBannerW.toFloat()).coerceIn(0.62f, 0.92f)
            val clippedBanner = RadialRenderUtils.ellipsize(
                font,
                bannerText,
                (availBannerW / bannerScale).toInt().coerceAtLeast(30)
            )
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate((topBarX + 10).toFloat(), (topBarY + (topBarH - font.lineHeight * bannerScale) * 0.5f), 0f)
            guiGraphics.pose().scale(bannerScale, bannerScale, 1f)
            guiGraphics.drawString(
                font,
                clippedBanner,
                0,
                0,
                if (transfer.swap) UiTheme.GOLD_TEXT else UiTheme.CYAN_TEXT,
                false
            )
            guiGraphics.pose().popPose()
            return
        }

        drawGlassPanel(
            guiGraphics = guiGraphics,
            x = topBarX,
            y = topBarY,
            width = topBarW,
            height = topBarH,
            fillColor = UiTheme.PANEL_BG,
            borderColor = UiTheme.PANEL_BORDER
        )

        val title = Component.translatable("easykeybind.manager.title").withStyle(ChatFormatting.BOLD)
        val maxTitleW = (searchFrameX - topBarX - 16).coerceAtLeast(52)
        val clippedTitle = RadialRenderUtils.ellipsize(font, title.string, maxTitleW)
        guiGraphics.drawString(
            font,
            Component.literal(clippedTitle).withStyle(ChatFormatting.BOLD),
            topBarX + 8,
            topBarY + (topBarH - font.lineHeight) / 2,
            UiTheme.TEXT_PRIMARY,
            false
        )

        // Sleek rounded backing container for borderless search EditBox
        if (!hasModalOpen && searchFrameW > 0) {
            val focused = searchBox?.isFocused == true
            val hoverInput = mouseX in searchFrameX..(searchFrameX + searchFrameW) &&
                mouseY in searchFrameY..(searchFrameY + searchFrameH)
            val inputBorder = when {
                focused -> UiTheme.INPUT_BORDER_FOCUS
                hoverInput -> UiTheme.CARD_BORDER_HOVER
                else -> UiTheme.INPUT_BORDER
            }
            ModernUiRenderer.drawRoundedRect(
                guiGraphics,
                searchFrameX,
                searchFrameY,
                searchFrameW,
                searchFrameH,
                UiTheme.RADIUS_BUTTON,
                UiTheme.INPUT_BG
            )
            ModernUiRenderer.drawRoundedOutline(
                guiGraphics,
                searchFrameX,
                searchFrameY,
                searchFrameW,
                searchFrameH,
                UiTheme.RADIUS_BUTTON,
                1.0f,
                inputBorder
            )
        }

        val btnTextScale = if (width < 540) 0.70f else 0.75f

        themesBtnRect?.let { themesBtn ->
            val hovered = !hasModalOpen && themesBtn.contains(mouseX.toDouble(), mouseY.toDouble())
            val hoverT = hoverAnimator.step("topbar_themes", hovered, lastDt)
            val active = themeOverlay != null
            val label = Component.translatable("easykeybind.manager.btn.themes").string
            val tVal = if (active) 1f else hoverT
            val txtCol = ModernUiRenderer.lerpColor(tVal, UiTheme.CYAN_TEXT, UiTheme.TEXT_PRIMARY)
            ModernUiRenderer.drawModernButton(
                guiGraphics = guiGraphics,
                font = font,
                x = themesBtn.x,
                y = themesBtn.y,
                w = themesBtn.width,
                h = themesBtn.height,
                radius = UiTheme.RADIUS_BUTTON,
                label = "",
                hoverT = tVal,
                fillNormal = UiTheme.CARD_BG_SOFT,
                fillHover = UiTheme.CYAN_FILL_SOFT,
                borderNormal = if (active) UiTheme.CYAN_ACCENT else UiTheme.PANEL_BORDER,
                borderHover = UiTheme.CYAN_BORDER,
                textNormal = UiTheme.CYAN_TEXT,
                textHover = UiTheme.TEXT_PRIMARY,
                scale = btnTextScale
            )
            val iconCx = themesBtn.x + 8.5f
            val iconCy = themesBtn.y + themesBtn.height * 0.5f
            ModernUiIcons.drawTintedIcon(
                guiGraphics = guiGraphics,
                texture = ModernUiIcons.PALETTE,
                centerX = iconCx,
                centerY = iconCy,
                size = 9.5f,
                tintArgb = txtCol
            )
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics = guiGraphics,
                font = font,
                text = label,
                centerX = themesBtn.x + 12 + (themesBtn.width - 12) * 0.5f,
                centerY = themesBtn.y + themesBtn.height * 0.5f + 0.3f,
                scale = btnTextScale,
                color = txtCol,
                shadow = false
            )
        }

        presetsBtnRect?.let { presetsBtn ->
            val hovered = !hasModalOpen && presetsBtn.contains(mouseX.toDouble(), mouseY.toDouble())
            val hoverT = hoverAnimator.step("topbar_presets", hovered, lastDt)
            val active = isPresetsModalOpen
            val label = Component.translatable("easykeybind.manager.btn.presets").string
            ModernUiRenderer.drawModernButton(
                guiGraphics = guiGraphics,
                font = font,
                x = presetsBtn.x,
                y = presetsBtn.y,
                w = presetsBtn.width,
                h = presetsBtn.height,
                radius = UiTheme.RADIUS_BUTTON,
                label = label,
                hoverT = if (active) 1f else hoverT,
                fillNormal = UiTheme.CARD_BG_SOFT,
                fillHover = if (active) UiTheme.TEAL_FILL_HOVER else UiTheme.CYAN_FILL_SOFT,
                borderNormal = if (active) UiTheme.TEAL_BORDER else UiTheme.PANEL_BORDER,
                borderHover = if (active) UiTheme.TEAL_ACCENT else UiTheme.CYAN_BORDER,
                textNormal = if (active) UiTheme.TEAL_TEXT else UiTheme.CYAN_TEXT,
                textHover = UiTheme.TEXT_PRIMARY,
                scale = btnTextScale
            )
        }

        combatToggleRect?.let { combat ->
            val enabled = bridge.isCombatScrollMode()
            val hovered = !hasModalOpen && combat.contains(mouseX.toDouble(), mouseY.toDouble())
            val hoverT = hoverAnimator.step("topbar_freelook", hovered, lastDt)
            val labelKey = if (enabled) "easykeybind.manager.combat_on" else "easykeybind.manager.combat_off"
            val label = Component.translatable(labelKey).string
            ModernUiRenderer.drawModernButton(
                guiGraphics = guiGraphics,
                font = font,
                x = combat.x,
                y = combat.y,
                w = combat.width,
                h = combat.height,
                radius = UiTheme.RADIUS_BUTTON,
                label = label,
                hoverT = hoverT,
                fillNormal = if (enabled) UiTheme.AMBER_FILL_SOFT else UiTheme.CARD_BG_SOFT,
                fillHover = if (enabled) UiTheme.AMBER_FILL_HOVER else UiTheme.CYAN_FILL_SOFT,
                borderNormal = if (enabled) UiTheme.AMBER_BORDER else UiTheme.PANEL_BORDER,
                borderHover = if (enabled) UiTheme.AMBER_ACCENT else UiTheme.CYAN_BORDER,
                textNormal = if (enabled) UiTheme.AMBER_TEXT else UiTheme.TEXT_SECONDARY,
                textHover = UiTheme.TEXT_PRIMARY,
                scale = btnTextScale
            )
        }

        globalResetBtnRect?.let { resetBtn ->
            val hovered = !hasModalOpen && resetBtn.contains(mouseX.toDouble(), mouseY.toDouble())
            val hoverT = hoverAnimator.step("topbar_reset", hovered, lastDt)
            val confirmArmed = isResetConfirmArmed()
            val rawLabel = Component.translatable(
                if (confirmArmed) "easykeybind.manager.btn.reset_confirm" else "easykeybind.manager.btn.reset_global"
            ).string
            ModernUiRenderer.drawModernButton(
                guiGraphics = guiGraphics,
                font = font,
                x = resetBtn.x,
                y = resetBtn.y,
                w = resetBtn.width,
                h = resetBtn.height,
                radius = UiTheme.RADIUS_BUTTON,
                label = rawLabel,
                hoverT = hoverT,
                fillNormal = if (confirmArmed) UiTheme.RED_FILL_SOFT else UiTheme.CARD_BG_SOFT,
                fillHover = if (confirmArmed) UiTheme.RED_FILL_HOVER else UiTheme.AMBER_FILL_SOFT,
                borderNormal = if (confirmArmed) UiTheme.RED_ACCENT else UiTheme.PANEL_BORDER,
                borderHover = if (confirmArmed) UiTheme.RED_BRIGHT else UiTheme.AMBER_BORDER,
                textNormal = if (confirmArmed) UiTheme.RED_TEXT else UiTheme.AMBER_TEXT,
                textHover = UiTheme.TEXT_PRIMARY,
                scale = btnTextScale,
                shadow = false
            )
        }

        closeBtnRect?.let { close ->
            val hovered = !hasModalOpen && close.contains(mouseX.toDouble(), mouseY.toDouble())
            val hoverT = hoverAnimator.step("topbar_close", hovered, lastDt)
            ModernUiRenderer.drawModernButton(
                guiGraphics = guiGraphics,
                font = font,
                x = close.x,
                y = close.y,
                w = close.width,
                h = close.height,
                radius = UiTheme.RADIUS_BUTTON,
                label = Component.translatable("easykeybind.manager.close").string,
                hoverT = hoverT,
                fillNormal = UiTheme.CARD_BG_SOFT,
                fillHover = UiTheme.RED_FILL_HOVER,
                borderNormal = UiTheme.PANEL_BORDER,
                borderHover = UiTheme.RED_BORDER,
                textNormal = UiTheme.TEXT_SECONDARY,
                textHover = UiTheme.TEXT_PRIMARY,
                scale = 0.78f
            )
        }
    }

    private fun renderKeyboardPanel(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        drawGlassPanel(
            guiGraphics = guiGraphics,
            x = kbPanelX,
            y = kbPanelY,
            width = kbPanelW,
            height = kbPanelH,
            fillColor = UiTheme.PANEL_BG,
            borderColor = UiTheme.PANEL_BORDER
        )

        val transfer = pendingModifierTransfer
        val hasCustomMod = keyboardState.modifierFilter.isCustom
        for (tab in filterTabs) {
            val selected = if (tab.isCustomPill) {
                hasCustomMod
            } else {
                !hasCustomMod && tab.modifier == keyboardState.selectedModifier
            }
            val hovered = keyContextMenu == null && !hasModalOpen && tab.contains(mouseX.toDouble(), mouseY.toDouble())
            val hoverT = hoverAnimator.step("modtab_${tab.modifier}_${tab.isCustomPill}", hovered, lastDt)
            val resolvedTab = resolveTabFilterAndLabel(tab)
            val isTransferSourceTab = transfer != null && resolvedTab != null && resolvedTab.first.isSameModifier(transfer.sourceFilter)
            val isTransferTargetTab = transfer != null && resolvedTab != null && !isTransferSourceTab

            val (fillNorm, fillHov, borderNorm, borderHov, textColor) = when {
                isTransferSourceTab -> listOf(
                    UiTheme.PURPLE_FILL_SOFT, UiTheme.PURPLE_FILL_HOVER,
                    UiTheme.PURPLE_BRIGHT, UiTheme.PURPLE_BRIGHT, UiTheme.TEXT_PRIMARY
                )
                isTransferTargetTab -> listOf(
                    UiTheme.CARD_BG_SOFT,
                    if (transfer!!.swap) UiTheme.AMBER_FILL_HOVER else UiTheme.CYAN_FILL_HOVER,
                    if (transfer.swap) UiTheme.GOLD_BORDER else UiTheme.CYAN_BORDER,
                    if (transfer.swap) UiTheme.GOLD_ACCENT else UiTheme.CYAN_ACCENT,
                    if (hovered) UiTheme.TEXT_PRIMARY else UiTheme.TEXT_SECONDARY
                )
                tab.isCustomPill && selected -> listOf(
                    UiTheme.PURPLE_FILL_SOFT, UiTheme.PURPLE_FILL_HOVER,
                    UiTheme.PURPLE_BRIGHT, UiTheme.PURPLE_BRIGHT, UiTheme.TEXT_PRIMARY
                )
                selected -> listOf(
                    UiTheme.CYAN_FILL_SOFT, UiTheme.CYAN_FILL_HOVER,
                    UiTheme.CYAN_ACCENT, UiTheme.CYAN_ACCENT, UiTheme.TEXT_PRIMARY
                )
                else -> listOf(
                    UiTheme.CARD_BG_SOFT, UiTheme.CARD_BG_HOVER,
                    if (tab.conflictCount > 0) UiTheme.RED_BORDER else UiTheme.PANEL_BORDER,
                    if (tab.conflictCount > 0) UiTheme.RED_BRIGHT else UiTheme.CARD_BORDER_HOVER,
                    if (hovered) UiTheme.TEXT_PRIMARY else UiTheme.TEXT_SECONDARY
                )
            }
            val fill = ModernUiRenderer.lerpColor(hoverT, fillNorm, fillHov)
            val border = ModernUiRenderer.lerpColor(hoverT, borderNorm, borderHov)
            ModernUiRenderer.drawRoundedRect(guiGraphics, tab.x, tab.y, tab.width, tab.height, UiTheme.RADIUS_BUTTON, fill)
            ModernUiRenderer.drawRoundedOutline(guiGraphics, tab.x, tab.y, tab.width, tab.height, UiTheme.RADIUS_BUTTON, 1.0f, border)

            val rawTabW = font.width(tab.label).coerceAtLeast(1)
            val fitTabScale = ((tab.width - 4).toFloat() / rawTabW.toFloat()).coerceIn(0.45f, 0.78f)
            if (tab.conflictCount > 0 && !isTransferSourceTab && !(isTransferTargetTab && hovered)) {
                val countSuffix = " [${tab.conflictCount}]"
                val suffixW = font.width(countSuffix)
                val maxBaseUnscaled = (((tab.width - 4) / fitTabScale).toInt() - suffixW).coerceAtLeast(4)
                val clippedBase = RadialRenderUtils.ellipsize(font, tab.baseLabel, maxBaseUnscaled)
                val totalScaledW = (font.width(clippedBase) + suffixW) * fitTabScale
                val startX = tab.x + (tab.width - totalScaledW) * 0.5f
                val textY = tab.y + (tab.height - font.lineHeight * fitTabScale) * 0.5f + 0.5f
                val badgeColor = if (selected) UiTheme.RED_TEXT else UiTheme.RED_BRIGHT
                guiGraphics.pose().pushPose()
                guiGraphics.pose().translate(startX, textY, 0f)
                guiGraphics.pose().scale(fitTabScale, fitTabScale, 1f)
                guiGraphics.drawString(font, clippedBase, 0, 0, textColor, false)
                guiGraphics.drawString(font, countSuffix, font.width(clippedBase), 0, badgeColor, false)
                guiGraphics.pose().popPose()
            } else {
                val clipped = RadialRenderUtils.ellipsize(
                    font,
                    tab.label,
                    ((tab.width - 4) / fitTabScale).toInt().coerceAtLeast(8)
                )
                RadialRenderUtils.drawScaledCenteredText(
                    guiGraphics,
                    font,
                    clipped,
                    tab.x + tab.width * 0.5f,
                    tab.y + tab.height * 0.5f + 0.4f,
                    fitTabScale,
                    textColor,
                    false
                )
            }
        }

        // Quick filter pill bar directly beneath modifier tabs
        for (qfTab in quickFilterTabs) {
            val qSelected = quickFilter == qfTab.filter
            val qHovered = keyContextMenu == null && !hasModalOpen && transfer == null && qfTab.contains(mouseX.toDouble(), mouseY.toDouble())
            val qHoverT = hoverAnimator.step("qfilter_${qfTab.filter}", qHovered, lastDt)
            val (qFillNorm, qFillHov, qBorderNorm, qBorderHov) = when {
                qSelected && qfTab.filter == QuickVisualFilter.CONFLICTS -> listOf(
                    UiTheme.RED_FILL_SOFT, UiTheme.RED_FILL_HOVER, UiTheme.RED_BRIGHT, UiTheme.RED_BRIGHT
                )
                qSelected && qfTab.filter == QuickVisualFilter.CHORDS -> listOf(
                    UiTheme.PURPLE_FILL_SOFT, UiTheme.PURPLE_FILL_HOVER, UiTheme.PURPLE_BRIGHT, UiTheme.PURPLE_BRIGHT
                )
                qSelected && qfTab.filter == QuickVisualFilter.IGNORED -> listOf(
                    UiTheme.AMBER_FILL_SOFT, UiTheme.AMBER_FILL_HOVER, UiTheme.AMBER_ACCENT, UiTheme.AMBER_ACCENT
                )
                qSelected -> listOf(
                    UiTheme.CYAN_FILL_SOFT, UiTheme.CYAN_FILL_HOVER, UiTheme.CYAN_ACCENT, UiTheme.CYAN_ACCENT
                )
                else -> listOf(
                    0x7A090D16, UiTheme.CARD_BG_HOVER, UiTheme.PANEL_BORDER_SUBTLE, UiTheme.CARD_BORDER_HOVER
                )
            }
            val qFill = ModernUiRenderer.lerpColor(qHoverT, qFillNorm, qFillHov)
            val qBorder = ModernUiRenderer.lerpColor(qHoverT, qBorderNorm, qBorderHov)
            val qTextColor = ModernUiRenderer.lerpColor(
                qHoverT,
                if (qSelected) UiTheme.TEXT_PRIMARY else UiTheme.TEXT_MUTED,
                UiTheme.TEXT_PRIMARY
            )
            val pillRadius = min(UiTheme.RADIUS_PILL, qfTab.height * 0.5f)
            ModernUiRenderer.drawRoundedRect(guiGraphics, qfTab.x, qfTab.y, qfTab.width, qfTab.height, pillRadius, qFill)
            ModernUiRenderer.drawRoundedOutline(guiGraphics, qfTab.x, qfTab.y, qfTab.width, qfTab.height, pillRadius, 1.0f, qBorder)

            val qScale = ((qfTab.width - 4).toFloat() / font.width(qfTab.label).coerceAtLeast(1).toFloat())
                .coerceIn(0.50f, 0.72f)
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics,
                font,
                RadialRenderUtils.ellipsize(font, qfTab.label, ((qfTab.width - 4) / qScale).toInt().coerceAtLeast(8)),
                qfTab.x + qfTab.width * 0.5f,
                qfTab.y + qfTab.height * 0.5f + 0.4f,
                qScale,
                qTextColor,
                false
            )
        }

        // Subtle Mouse Block container backdrop
        if (mouseBlockBoxW > 0 && mouseBlockBoxH > 0) {
            ModernUiRenderer.drawSubPanel(
                guiGraphics = guiGraphics,
                x = mouseBlockBoxX,
                y = mouseBlockBoxY,
                w = mouseBlockBoxW,
                h = mouseBlockBoxH
            )
        }

        // Search pulse animation phase
        val pulseAlpha = (140 + (115 * (0.5 + 0.5 * sin(System.currentTimeMillis() / 160.0)))).roundToInt()
            .coerceIn(90, 255)
        val pulseColor = (pulseAlpha shl 24) or 0x38BDF8

        val dragSource = activeDragSource
        val cardDrag = activeCardDragBinding
        val shiftHeld = hasShiftDown()
        val activeCustomMod = keyboardState.customModifierKey

        for (kr in keyRects) {
            val cell = keyboardState.getCellState(kr.keyDef.inputId) ?: continue
            val hovered = keyContextMenu == null && !hasModalOpen && kr.contains(mouseX.toDouble(), mouseY.toDouble())
            val hoverT = hoverAnimator.step("key_${kr.keyDef.inputId}", hovered, lastDt)
            val isSelected = selectedInputId == kr.keyDef.inputId
            val isSearchHit = kr.keyDef.inputId in matchingSearchKeys
            val isDragSource = dragSource?.keyDef?.inputId == kr.keyDef.inputId
            val isCustomModSource = activeCustomMod != null &&
                !activeCustomMod.isUnknown &&
                activeCustomMod.type == kr.keyDef.inputType &&
                activeCustomMod.value == kr.keyDef.glfwCode
            val resolvedKeyCode = if (dragSource != null || cardDrag != null || transfer != null) {
                KeyboardKeyInfoResolver.toKeyCode(kr.keyDef)
            } else {
                null
            }
            val isDragTarget = dragSource != null &&
                !isDragSource &&
                resolvedKeyCode != null &&
                VirtualKeyboardState.isKeyCompatibleWithModifier(resolvedKeyCode, keyboardState.modifierFilter) &&
                hovered
            val isCardDragCompatible = cardDrag != null &&
                resolvedKeyCode != null &&
                VirtualKeyboardState.isKeyCompatibleWithModifier(resolvedKeyCode, keyboardState.modifierFilter)
            val isCardDragHoveredTarget = isCardDragCompatible && hovered

            val transferKeyFilter = if (transfer != null && resolvedKeyCode != null) {
                VirtualKeyboardState.modifierFilterForKey(resolvedKeyCode)
            } else {
                null
            }
            val isEsc = kr.keyDef.inputType == KeyInputType.KEYBOARD && kr.keyDef.glfwCode == GLFW.GLFW_KEY_ESCAPE
            val isTransferSourceKey = transfer != null && transferKeyFilter != null && transferKeyFilter.isSameModifier(transfer.sourceFilter)
            val isTransferTargetKey = transfer != null && !isEsc && !isTransferSourceKey && hovered

            val hasModifierHighlight = cell.isModifierInUse || cell.isActiveModifierFilter || isCustomModSource
            val primaryColors = resolveModernKeyColors(cell, hoverT, isSelected)
            val modFill = ModernUiRenderer.lerpColor(hoverT, UiTheme.KEYCAP_MOD_TOP, UiTheme.KEYCAP_MOD_HOVER)
            val modBorder = ModernUiRenderer.lerpColor(hoverT, UiTheme.KEYCAP_MOD_BORDER, UiTheme.KEYCAP_MOD_BORDER_HOVER)

            val selectedRingColor = when {
                isCardDragHoveredTarget -> UiTheme.CYAN_ACCENT
                isCardDragCompatible -> 0x7038BDF8
                isDragTarget -> if (shiftHeld) UiTheme.GOLD_ACCENT else UiTheme.CYAN_ACCENT
                isTransferTargetKey -> if (transfer!!.swap) UiTheme.GOLD_ACCENT else UiTheme.CYAN_ACCENT
                isTransferSourceKey -> UiTheme.PURPLE_BRIGHT
                isSearchHit -> pulseColor
                isSelected -> UiTheme.KEYCAP_SELECTED_RING
                isCustomModSource || cell.isActiveModifierFilter -> UiTheme.PURPLE_BRIGHT
                else -> 0
            }

            val badgeDotColor = when {
                cell.status == VirtualKeyStatus.CONFLICT -> UiTheme.RED_BRIGHT
                cell.allBindingsForKeyAndModifier.size >= 2 -> UiTheme.TEAL_ACCENT
                else -> null
            }

            val isDualSplit = hasModifierHighlight && cell.status != VirtualKeyStatus.FREE
            val textColor = if (isDualSplit) {
                ModernUiRenderer.drawModernKeycap(
                    guiGraphics = guiGraphics,
                    x = kr.x,
                    y = kr.y,
                    w = kr.width,
                    h = kr.height,
                    radius = UiTheme.RADIUS_KEYCAP,
                    topFill = primaryColors.topFill,
                    skirtFill = primaryColors.skirtFill,
                    borderColor = primaryColors.borderColor,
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
                    topFill = primaryColors.topFill,
                    skirtFill = primaryColors.skirtFill,
                    borderColor = primaryColors.borderColor,
                    selectedRingColor = selectedRingColor,
                    badgeDotColor = badgeDotColor
                )
                primaryColors.textColor
            }

            if (isDragSource) {
                ModernUiRenderer.drawRoundedRect(
                    guiGraphics,
                    kr.x,
                    kr.y,
                    kr.width,
                    kr.height,
                    UiTheme.RADIUS_KEYCAP,
                    0x60000000
                )
            }

            val baseScale = when {
                kr.info.keycapLabel.length >= 4 -> 0.56f
                kr.info.keycapLabel.length == 3 -> 0.64f
                else -> 0.78f
            }
            val rawW = font.width(kr.info.keycapLabel).coerceAtLeast(1)
            val fitScale = ((kr.width - 2).toFloat() / rawW.toFloat()).coerceIn(0.42f, baseScale)
            val clipped = RadialRenderUtils.ellipsize(
                font,
                kr.info.keycapLabel,
                ((kr.width - 2) / fitScale).toInt().coerceAtLeast(4)
            )
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics,
                font,
                clipped,
                kr.x + kr.width * 0.5f,
                kr.y + (kr.height - 2) * 0.5f + 0.5f,
                fitScale,
                textColor,
                false
            )

            val matchesQuickFilter = when (quickFilter) {
                QuickVisualFilter.ALL -> true
                QuickVisualFilter.CONFLICTS -> cell.status == VirtualKeyStatus.CONFLICT
                QuickVisualFilter.CHORDS -> hasModifierHighlight || cell.allBindingsForKeyAndModifier.any {
                    it.hasCustomModifier || it.modifier != KeyModifierType.NONE
                }
                QuickVisualFilter.IGNORED -> cell.allBindingsForKeyAndModifier.any { it.isIgnored }
            }
            if (quickFilter != QuickVisualFilter.ALL &&
                !matchesQuickFilter &&
                transfer == null &&
                !isDragTarget &&
                !isCardDragCompatible &&
                !isSearchHit
            ) {
                ModernUiRenderer.drawRoundedRect(
                    guiGraphics,
                    kr.x,
                    kr.y,
                    kr.width,
                    kr.height,
                    UiTheme.RADIUS_KEYCAP,
                    if (hovered || isSelected) 0x48090D16 else 0x8C090D16.toInt()
                )
            }
        }

        // Legend + highlighted interaction hints inside softly outlined two-row footer box
        val pad = if (kbPanelW < 420) 5 else 8
        val footerLayout = LegendFooterLayout.DEFAULT
        val footerH = footerLayout.totalHeight
        val footerX = kbPanelX + pad
        val footerW = kbPanelW - pad * 2
        val footerY = kbPanelY + kbPanelH - pad - footerH

        ModernUiRenderer.drawSubPanel(
            guiGraphics = guiGraphics,
            x = footerX,
            y = footerY,
            w = footerW,
            h = footerH
        )

        val contentX = footerX + footerLayout.paddingHorizontal
        val contentW = (footerW - footerLayout.paddingHorizontal * 2).coerceAtLeast(60)

        val row1Top = footerLayout.row1Top(footerY)
        val row1CenterY = footerLayout.row1CenterY(footerY)
        drawLegendRow(
            guiGraphics = guiGraphics,
            startX = contentX,
            rowTop = row1Top,
            rowCenterY = row1CenterY,
            swatchSize = footerLayout.swatchSize,
            availWidth = contentW
        )

        val row2CenterY = footerLayout.row2CenterY(footerY)
        val preferredHintScale = if (contentW < 340) 0.66f else 0.72f
        drawHighlightedFooterHints(
            guiGraphics = guiGraphics,
            startX = contentX,
            rowCenterY = row2CenterY,
            availWidth = contentW,
            preferredScale = preferredHintScale
        )
    }

    private fun drawHighlightedFooterHints(
        guiGraphics: GuiGraphics,
        startX: Int,
        rowCenterY: Int,
        availWidth: Int,
        preferredScale: Float
    ) {
        val pairs = listOf(
            Component.translatable("easykeybind.manager.hint.drag_key").string to
                Component.translatable("easykeybind.manager.hint.drag_desc").string,
            Component.translatable("easykeybind.manager.hint.swap_key").string to
                Component.translatable("easykeybind.manager.hint.swap_desc").string,
            Component.translatable("easykeybind.manager.hint.opts_key").string to
                Component.translatable("easykeybind.manager.hint.opts_desc").string
        )
        val pillToLabelGap = LegendFooterLayout.DEFAULT.pillToLabelGap
        val preferredPairGap = LegendFooterLayout.DEFAULT.hintPairGap
        val baseScale = preferredScale.coerceIn(0.56f, 0.72f)

        fun measureTotalWidth(scale: Float, pairGap: Int): Int {
            val pairWidths = pairs.sumOf { (k, d) ->
                val capW = ((font.width(k) * scale).roundToInt() + 12).coerceAtLeast(18)
                val descW = (font.width(d) * scale).roundToInt()
                capW + pillToLabelGap + descW
            }
            return pairWidths + pairGap * (pairs.size - 1)
        }

        var hintScale = baseScale
        var pairGap = preferredPairGap
        if (measureTotalWidth(hintScale, pairGap) > availWidth) {
            pairGap = 18
        }
        if (measureTotalWidth(hintScale, pairGap) > availWidth) {
            val tightPairGap = 12
            val rawTight = measureTotalWidth(baseScale, tightPairGap)
            pairGap = tightPairGap
            if (rawTight > availWidth && rawTight > 0) {
                hintScale = (baseScale * (availWidth.toFloat() / rawTight.toFloat())).coerceIn(0.52f, baseScale)
            }
            if (measureTotalWidth(hintScale, pairGap) > availWidth) {
                pairGap = 8
            }
        }

        var cursorX = startX
        val maxX = startX + availWidth
        val textDrawY = (-font.lineHeight / 2f).roundToInt().toFloat()
        for ((idx, pair) in pairs.withIndex()) {
            val (keyLabel, desc) = pair
            if (cursorX + 20 > maxX) break
            val capW = ModernUiRenderer.drawKeycapHint(
                guiGraphics = guiGraphics,
                font = font,
                keyLabel = keyLabel,
                x = cursorX,
                centerY = rowCenterY,
                scale = hintScale
            )
            cursorX += capW + pillToLabelGap
            val rem = maxX - cursorX
            if (rem <= 8) break
            val clippedDesc = RadialRenderUtils.ellipsize(font, desc, (rem / hintScale).roundToInt())
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate(cursorX.toFloat(), rowCenterY.toFloat(), 0f)
            guiGraphics.pose().scale(hintScale, hintScale, 1f)
            guiGraphics.drawString(font, clippedDesc, 0f, textDrawY, UiTheme.TEXT_SECONDARY, false)
            guiGraphics.pose().popPose()
            cursorX += (font.width(clippedDesc) * hintScale).roundToInt()
            if (idx < pairs.lastIndex) {
                cursorX += pairGap
            }
        }
    }

    private fun renderInspectorPanel(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        inspectorClickRegions.clear()
        inspectorCardRects.clear()
        soloDeferBadgeRect = null
        captureCancelBtnRect = null

        drawGlassPanel(
            guiGraphics = guiGraphics,
            x = inspX,
            y = inspY,
            width = inspW,
            height = inspH,
            fillColor = UiTheme.PANEL_BG,
            borderColor = UiTheme.PANEL_BORDER
        )

        val pad = UiTheme.CARD_PADDING
        val innerW = inspW - pad * 2
        // Search Priority: whenever searchQuery is non-blank, always show Search Results instead of Selected Key
        val selId = if (searchQuery.isNotBlank()) null else selectedInputId

        if (selId == null) {
            renderOverviewInspector(guiGraphics, mouseX, mouseY, pad, innerW)
            return
        }

        val kr = keyRects.firstOrNull { it.keyDef.inputId == selId }
        val cell = keyboardState.getCellState(selId)
        if (kr == null || cell == null) {
            renderOverviewInspector(guiGraphics, mouseX, mouseY, pad, innerW)
            return
        }

        val keyCode = KeyboardKeyInfoResolver.toKeyCode(kr.keyDef)
        val isCustomModSource = keyboardState.modifierFilter.matchesCustomKey(keyCode)
        val isModifierCompatible = VirtualKeyboardState.isKeyCompatibleWithModifier(keyCode, keyboardState.modifierFilter)
        val isModHeaderHighlight = isCustomModSource || !isModifierCompatible

        var curY = inspY + pad
        val backLabel = Component.translatable("easykeybind.manager.btn.overview_back").string
        val backW = ((font.width(backLabel) * 0.74f).roundToInt() + 10).coerceIn(48, 86)
        val backH = 14
        val backX = inspX + pad
        val backY = curY - 2
        val backHover = !hasModalOpen && !isSearchAutocompleteVisible() &&
            mouseX >= backX && mouseX <= backX + backW &&
            mouseY >= backY && mouseY <= backY + backH
        val backT = hoverAnimator.step("insp_back_overview", backHover, lastDt)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = backX,
            y = backY,
            w = backW,
            h = backH,
            radius = UiTheme.RADIUS_BUTTON,
            label = backLabel,
            hoverT = backT,
            fillNormal = UiTheme.CARD_BG_SOFT,
            fillHover = UiTheme.CYAN_FILL_SOFT,
            borderNormal = UiTheme.PANEL_BORDER,
            borderHover = UiTheme.CYAN_BORDER,
            textNormal = UiTheme.TEXT_SECONDARY,
            textHover = UiTheme.TEXT_PRIMARY,
            scale = 0.74f
        )
        inspectorClickRegions += ClickRegion(backX, backY, backW, backH) {
            selectedInputId = null
            isBindPickerOpen = false
            cancelKeyCapture()
            inspectorScroll.jumpTo(0f)
        }

        var rightBtnStartX = inspX + inspW - pad
        // "+ Bind Action" / "Back" toggle button at top-right of inspector header
        if (isModifierCompatible) {
            val btnLabel = if (isBindPickerOpen) {
                Component.translatable("easykeybind.manager.back").string
            } else {
                Component.translatable("easykeybind.manager.bind_new").string
            }
            val btnW = (font.width(btnLabel) * 0.76f).roundToInt().coerceIn(46, 98) + 10
            val btnH = 14
            val btnX = inspX + inspW - pad - btnW
            val btnY = curY - 2
            rightBtnStartX = btnX - 4
            val btnHover = !hasModalOpen && !isSearchAutocompleteVisible() &&
                mouseX >= btnX && mouseX <= btnX + btnW && mouseY >= btnY && mouseY <= btnY + btnH
            val btnT = hoverAnimator.step("insp_bind_toggle", btnHover, lastDt)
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
                fillNormal = if (isBindPickerOpen) UiTheme.CARD_BG_SOFT else UiTheme.CYAN_FILL_SOFT,
                fillHover = if (isBindPickerOpen) UiTheme.CARD_BG_HOVER else UiTheme.CYAN_FILL_HOVER,
                borderNormal = if (isBindPickerOpen) UiTheme.PANEL_BORDER else UiTheme.CYAN_BORDER,
                borderHover = if (isBindPickerOpen) UiTheme.CARD_BORDER_HOVER else UiTheme.CYAN_ACCENT,
                textNormal = if (isBindPickerOpen) UiTheme.TEXT_SECONDARY else UiTheme.CYAN_TEXT,
                textHover = UiTheme.TEXT_PRIMARY,
                scale = 0.74f
            )
            inspectorClickRegions += ClickRegion(btnX, btnY, btnW, btnH) {
                isBindPickerOpen = !isBindPickerOpen
                cancelKeyCapture()
                inspectorScroll.jumpTo(0f)
            }
        } else {
            isBindPickerOpen = false
        }

        val titleX = backX + backW + 6
        val availTitleW = (rightBtnStartX - titleX).coerceAtLeast(18)
        val comboTitle = keyboardState.modifierFilter.formatWithKey(kr.info.displayTitle)
        val clippedTitle = RadialRenderUtils.ellipsize(font, comboTitle, availTitleW)
        guiGraphics.drawString(
            font,
            Component.literal(clippedTitle).withStyle(ChatFormatting.BOLD),
            titleX,
            curY,
            if (isModHeaderHighlight) UiTheme.PURPLE_TEXT else UiTheme.TEXT_PRIMARY,
            false
        )

        curY += 14
        val statusComp = when (cell.status) {
            VirtualKeyStatus.FREE -> Component.translatable("easykeybind.keyboard.status.free")
            VirtualKeyStatus.IN_USE -> Component.translatable("easykeybind.keyboard.status.in_use")
            VirtualKeyStatus.CONFLICT -> Component.translatable(
                "easykeybind.keyboard.status.conflict",
                cell.allBindingsForKeyAndModifier.size
            )
        }
        val statusColor = when (cell.status) {
            VirtualKeyStatus.FREE -> UiTheme.TEXT_MUTED
            VirtualKeyStatus.IN_USE -> UiTheme.TEAL_ACCENT
            VirtualKeyStatus.CONFLICT -> UiTheme.RED_BRIGHT
        }
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate((inspX + pad).toFloat(), curY.toFloat(), 0f)
        guiGraphics.pose().scale(0.80f, 0.80f, 1f)
        guiGraphics.drawString(font, RadialRenderUtils.ellipsize(font, statusComp.string, (innerW / 0.80f).toInt()), 0, 0, statusColor, false)
        guiGraphics.pose().popPose()
        curY += 11

        val activeCustomMod = keyboardState.customModifierKey
        val showSoloDeferNotice = if (activeCustomMod != null && !activeCustomMod.isUnknown) {
            allBindings.count { b ->
                !b.hasCustomModifier &&
                    b.modifier == KeyModifierType.NONE &&
                    !b.isIgnored &&
                    !b.key.isUnknown &&
                    b.key.type == activeCustomMod.type &&
                    b.key.value == activeCustomMod.value
            } == 1
        } else {
            !keyboardState.modifierFilter.isCustom &&
                ConflictDetector.hasSoloActionWithBoundChord(keyCode, allBindings)
        }

        if (showSoloDeferNotice) {
            val badgeH = 13
            val badgeX = inspX + pad
            val badgeHovered = !hasModalOpen && mouseX >= badgeX && mouseX <= badgeX + innerW &&
                mouseY >= curY && mouseY <= curY + badgeH
            val badgeT = hoverAnimator.step("insp_solodefer", badgeHovered, lastDt)
            val badgeFill = ModernUiRenderer.lerpColor(badgeT, UiTheme.PURPLE_FILL_SOFT, UiTheme.PURPLE_FILL_HOVER)
            val badgeBorder = ModernUiRenderer.lerpColor(badgeT, UiTheme.PURPLE_BORDER, UiTheme.GOLD_ACCENT)
            ModernUiRenderer.drawRoundedBox(
                guiGraphics = guiGraphics,
                x = badgeX.toFloat(),
                y = curY.toFloat(),
                w = innerW.toFloat(),
                h = badgeH.toFloat(),
                radius = UiTheme.RADIUS_BUTTON,
                fillColor = badgeFill,
                borderThickness = 1.0f,
                borderColor = badgeBorder
            )
            ModernUiIcons.drawTintedIcon(
                guiGraphics = guiGraphics,
                texture = ModernUiIcons.BOLT,
                centerX = badgeX + 9f,
                centerY = curY + badgeH * 0.5f,
                size = 8.5f,
                tintArgb = UiTheme.GOLD_TEXT
            )
            val badgeText = RadialRenderUtils.ellipsize(
                font,
                Component.translatable("easykeybind.manager.chord_solo_defer_badge").string,
                ((innerW - 22) / 0.72f).toInt().coerceAtLeast(36)
            )
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics,
                font,
                badgeText,
                badgeX + 12 + (innerW - 14) * 0.5f,
                curY + badgeH * 0.5f + 0.3f,
                0.72f,
                UiTheme.GOLD_TEXT,
                false
            )
            soloDeferBadgeRect = ClickRegion(badgeX, curY, innerW, badgeH) {}
            curY += badgeH + 4
        }

        if (capturingBindingId != null && !isBindPickerOpen) {
            curY = renderKeyCaptureBanner(guiGraphics, mouseX, mouseY, pad, innerW, curY)
        }

        ModernUiRenderer.drawDivider(guiGraphics, inspX + pad, curY, innerW)
        curY += 5

        inspListTop = curY
        inspListBottom = inspY + inspH - pad
        if (inspListBottom <= inspListTop + 10) return

        guiGraphics.flush()
        guiGraphics.enableScissor(inspX + 2, inspListTop, inspX + inspW - 2, inspListBottom)

        if (isBindPickerOpen) {
            renderBindPickerList(guiGraphics, mouseX, mouseY, kr, pad, innerW)
        } else {
            renderBoundActionsList(guiGraphics, mouseX, mouseY, cell, pad, innerW)
        }

        guiGraphics.flush()
        guiGraphics.disableScissor()

        drawInspectorScrollbar(guiGraphics, mouseX, mouseY, inspListBottom - inspListTop)
    }

    private fun renderKeyCaptureBanner(
        guiGraphics: GuiGraphics,
        mouseX: Int,
        mouseY: Int,
        pad: Int,
        innerW: Int,
        startY: Int
    ): Int {
        val heldFirst = captureHeldFirstKey
        val holdingCombo = heldFirst != null
        val promptText = if (holdingCombo) {
            val firstLabel = captureHeldFirstStdMod?.shortLabel ?: heldFirst!!.displayLabel
            Component.translatable("easykeybind.manager.capture_holding", firstLabel).string
        } else {
            Component.translatable("easykeybind.manager.capture_prompt").string
        }

        val cancelLabel = Component.translatable("easykeybind.manager.capture_cancel").string
        val cancelW = ((font.width(cancelLabel) * 0.72f).roundToInt() + 10).coerceIn(38, 66)
        val cancelH = 13
        val textAvailW = (innerW - cancelW - 14).coerceAtLeast(60)
        val promptScale = 0.72f
        val wrapped = font.split(Component.literal(promptText), (textAvailW / promptScale).toInt().coerceAtLeast(40))
            .take(2)
        val bannerH = max(18, wrapped.size * 8 + 6)
        val bannerX = inspX + pad
        val pulse = (0.5 + 0.5 * sin(System.currentTimeMillis() / 130.0)).toFloat()
        val fill = if (holdingCombo) UiTheme.AMBER_FILL_SOFT else UiTheme.CYAN_FILL_SOFT
        val border = if (holdingCombo) {
            ModernUiRenderer.lerpColor(pulse, UiTheme.AMBER_BORDER, UiTheme.AMBER_ACCENT)
        } else {
            ModernUiRenderer.lerpColor(pulse, UiTheme.CYAN_BORDER, UiTheme.CYAN_ACCENT)
        }
        val textColor = if (holdingCombo) UiTheme.GOLD_TEXT else UiTheme.CYAN_TEXT

        ModernUiRenderer.drawRoundedRect(guiGraphics, bannerX, startY, innerW, bannerH, UiTheme.RADIUS_BUTTON, fill)
        ModernUiRenderer.drawRoundedOutline(guiGraphics, bannerX, startY, innerW, bannerH, UiTheme.RADIUS_BUTTON, 1.0f, border)

        val totalTextH = wrapped.size * 8
        var ty = startY + (bannerH - totalTextH) / 2 + 1
        for (line in wrapped) {
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate((bannerX + 5).toFloat(), ty.toFloat(), 0f)
            guiGraphics.pose().scale(promptScale, promptScale, 1f)
            guiGraphics.drawString(font, line, 0, 0, textColor, false)
            guiGraphics.pose().popPose()
            ty += 8
        }

        val cancelX = bannerX + innerW - cancelW - 4
        val cancelY = startY + (bannerH - cancelH) / 2
        val cancelHover = mouseX >= cancelX && mouseX <= cancelX + cancelW &&
            mouseY >= cancelY && mouseY <= cancelY + cancelH
        val cancelT = hoverAnimator.step("capture_cancel_btn", cancelHover, lastDt)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = cancelX,
            y = cancelY,
            w = cancelW,
            h = cancelH,
            radius = UiTheme.RADIUS_BUTTON,
            label = cancelLabel,
            hoverT = cancelT,
            fillNormal = UiTheme.CARD_BG_SOFT,
            fillHover = UiTheme.RED_FILL_HOVER,
            borderNormal = UiTheme.PANEL_BORDER,
            borderHover = UiTheme.RED_BORDER,
            textNormal = UiTheme.TEXT_SECONDARY,
            textHover = UiTheme.TEXT_PRIMARY,
            scale = 0.72f
        )
        captureCancelBtnRect = ClickRegion(cancelX, cancelY, cancelW, cancelH) {
            cancelKeyCapture()
        }
        return startY + bannerH + 4
    }

    private fun drawInspectorScrollbar(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, viewH: Int) {
        if (inspectorScroll.maxScroll <= 0 || viewH < 16) return
        inspScrollbarTrackX = inspX + inspW - 5
        inspScrollbarTrackY = inspListTop + 2
        inspScrollbarTrackH = (viewH - 4).coerceAtLeast(16)
        val hover = inspScrollbarDragging || (
            mouseX in (inspScrollbarTrackX - 3)..(inspScrollbarTrackX + 6) &&
                mouseY in inspScrollbarTrackY..(inspScrollbarTrackY + inspScrollbarTrackH)
            )
        val contentRatio = viewH.toFloat() / (viewH + inspectorScroll.maxScroll).toFloat()
        val (thumbY, thumbH) = ModernUiRenderer.drawModernScrollbar(
            guiGraphics = guiGraphics,
            x = inspScrollbarTrackX,
            y = inspScrollbarTrackY,
            h = inspScrollbarTrackH,
            scrollOffset = inspectorScroll.intOffset,
            maxScroll = inspectorScroll.maxScroll,
            contentRatio = contentRatio,
            active = hover
        )
        inspScrollbarThumbY = thumbY
        inspScrollbarThumbH = thumbH
    }

    private fun renderBoundActionsList(
        guiGraphics: GuiGraphics,
        mouseX: Int,
        mouseY: Int,
        cell: VirtualKeyCellState,
        pad: Int,
        innerW: Int
    ) {
        renderInteractiveActionCards(
            guiGraphics = guiGraphics,
            bindings = cell.allBindingsForKeyAndModifier,
            mouseX = mouseX,
            mouseY = mouseY,
            pad = pad,
            innerW = innerW,
            allowKeycapJump = false,
            emptyTranslationKey = "easykeybind.manager.empty_key"
        )
    }

    private fun renderInteractiveActionCards(
        guiGraphics: GuiGraphics,
        bindings: List<KeyBindingSnapshot>,
        mouseX: Int,
        mouseY: Int,
        pad: Int,
        innerW: Int,
        allowKeycapJump: Boolean,
        emptyTranslationKey: String
    ) {
        if (bindings.isEmpty()) {
            inspectorScroll.setMaxScroll(0)
            val emptyMsg = Component.translatable(emptyTranslationKey).string
            val wrapped = font.split(Component.literal(emptyMsg), (innerW / 0.82f).toInt().coerceAtLeast(80))
            var ty = inspListTop + 6
            for (line in wrapped) {
                guiGraphics.pose().pushPose()
                guiGraphics.pose().translate((inspX + pad).toFloat(), ty.toFloat(), 0f)
                guiGraphics.pose().scale(0.82f, 0.82f, 1f)
                guiGraphics.drawString(font, line, 0, 0, UiTheme.TEXT_MUTED, false)
                guiGraphics.pose().popPose()
                ty += 10
            }
            return
        }

        val collapsedH = 29
        val expandBodyH = 62
        val rowGap = UiTheme.CARD_GAP
        val cardLayouts = bindings.map { b ->
            val animT = stepCardExpand(b.id, lastDt)
            val extraH = (expandBodyH.toFloat() * animT).roundToInt().coerceIn(0, expandBodyH)
            Triple(b, animT, collapsedH + extraH)
        }
        val contentH = cardLayouts.sumOf { it.third } + (cardLayouts.size - 1) * rowGap
        val viewH = inspListBottom - inspListTop
        inspectorScroll.setMaxScroll(contentH - viewH)

        var y = inspListTop - inspectorScroll.intOffset
        for ((b, _, cardH) in cardLayouts) {
            if (y + cardH >= inspListTop && y <= inspListBottom) {
                val cardX = inspX + pad
                val isCapturing = capturingBindingId == b.id
                val isExpanded = b.id in expandedCardBindingIds || isCapturing
                val cardHovered = !hasModalOpen && !isSearchAutocompleteVisible() &&
                    mouseX >= cardX && mouseX <= cardX + innerW &&
                    mouseY >= y && mouseY <= y + cardH &&
                    mouseY in inspListTop..inspListBottom
                val hoverT = hoverAnimator.step("actcard_${b.id}", cardHovered, lastDt)
                val cardFill = if (isExpanded) {
                    ModernUiRenderer.lerpColor(hoverT, UiTheme.CARD_BG, UiTheme.CARD_BG_HOVER)
                } else {
                    ModernUiRenderer.lerpColor(hoverT, UiTheme.CARD_BG_SOFT, UiTheme.CARD_BG_HOVER)
                }
                val cardBorder = when {
                    isCapturing -> UiTheme.CYAN_ACCENT
                    isExpanded -> ModernUiRenderer.lerpColor(hoverT, UiTheme.CYAN_BORDER, UiTheme.CYAN_ACCENT)
                    else -> ModernUiRenderer.lerpColor(hoverT, UiTheme.CARD_BORDER, UiTheme.CYAN_BORDER)
                }
                val cardBorderW = if (isCapturing || isExpanded) 1.5f else 1.0f
                ModernUiRenderer.drawRoundedBox(
                    guiGraphics = guiGraphics,
                    x = cardX.toFloat(),
                    y = y.toFloat(),
                    w = innerW.toFloat(),
                    h = cardH.toFloat(),
                    radius = UiTheme.RADIUS_CARD,
                    fillColor = if (isExpanded) ModernUiRenderer.lerpColor(hoverT, UiTheme.CARD_ACTIVE_BG, UiTheme.CARD_BG_HOVER) else cardFill,
                    borderThickness = cardBorderW,
                    borderColor = cardBorder,
                    topHighlightAlpha = 0.08f
                )

                val clipTop = max(y, inspListTop)
                val clipBottom = min(y + cardH, inspListBottom)
                if (clipBottom > clipTop) {
                    inspectorCardRects += CardRect(b, cardX, clipTop, innerW, clipBottom - clipTop)
                }

                val icon = ModIconCache.getIcon(b.modId)
                RadialRenderUtils.drawInscribedModIcon(guiGraphics, icon, cardX + 12, y + 14, 15, 15, 1.0f)

                // Chevron on far right of card header (18x18 clickable pill, ~2x icon scale)
                val chevW = 18
                val chevH = 18
                val chevX = cardX + innerW - chevW - 4
                val chevY = y + (collapsedH - chevH) / 2
                val chevHovered = !hasModalOpen && !isSearchAutocompleteVisible() &&
                    mouseX >= chevX && mouseX <= chevX + chevW &&
                    mouseY >= chevY && mouseY <= chevY + chevH &&
                    mouseY in inspListTop..inspListBottom
                val chevT = hoverAnimator.step("act_chev_${b.id}", chevHovered, lastDt)
                val chevFill = if (isExpanded) {
                    ModernUiRenderer.lerpColor(chevT, UiTheme.CYAN_FILL_SOFT, UiTheme.CYAN_FILL_HOVER)
                } else {
                    ModernUiRenderer.lerpColor(chevT, UiTheme.CARD_BG_SOFT, UiTheme.CYAN_FILL_SOFT)
                }
                val chevBorder = if (isExpanded) {
                    ModernUiRenderer.lerpColor(chevT, UiTheme.CYAN_BORDER, UiTheme.CYAN_ACCENT)
                } else {
                    ModernUiRenderer.lerpColor(chevT, UiTheme.PANEL_BORDER_SUBTLE, UiTheme.CYAN_BORDER)
                }
                ModernUiRenderer.drawRoundedRect(guiGraphics, chevX, chevY, chevW, chevH, UiTheme.RADIUS_BUTTON, chevFill)
                ModernUiRenderer.drawRoundedOutline(guiGraphics, chevX, chevY, chevW, chevH, UiTheme.RADIUS_BUTTON, 1.0f, chevBorder)
                val chevTextColor = if (isExpanded) {
                    ModernUiRenderer.lerpColor(chevT, UiTheme.CYAN_TEXT, UiTheme.TEXT_PRIMARY)
                } else {
                    ModernUiRenderer.lerpColor(chevT, UiTheme.TEXT_SECONDARY, UiTheme.CYAN_TEXT)
                }
                ModernUiRenderer.drawVectorChevron(
                    guiGraphics = guiGraphics,
                    cx = chevX + chevW * 0.5f,
                    cy = chevY + chevH * 0.5f,
                    size = 5.5f,
                    direction = if (isExpanded) {
                        ModernUiRenderer.ChevronDirection.DOWN
                    } else {
                        ModernUiRenderer.ChevronDirection.RIGHT
                    },
                    thickness = 1.4f,
                    color = chevTextColor
                )
                registerScrollClippedClick(chevX, chevY, chevW, chevH) {
                    if (!expandedCardBindingIds.add(b.id)) {
                        expandedCardBindingIds.remove(b.id)
                        if (capturingBindingId == b.id) {
                            cancelKeyCapture()
                        }
                    }
                }

                var headerRightEdge = chevX - 4
                if (allowKeycapJump) {
                    val keyLabel = formatCompactKeycap(b)
                    val capScale = 0.68f
                    val capW = ((font.width(keyLabel) * capScale).roundToInt() + 8).coerceIn(18, (innerW * 0.40f).toInt().coerceAtLeast(24))
                    val capH = 11
                    val capX = headerRightEdge - capW
                    val capY = y + 4
                    headerRightEdge = capX - 4

                    val canJump = !b.key.isUnknown &&
                        (b.key.type == KeyInputType.KEYBOARD || b.key.type == KeyInputType.SCANCODE || b.key.type == KeyInputType.MOUSE)
                    val capHovered = canJump && !hasModalOpen && !isSearchAutocompleteVisible() &&
                        mouseX >= capX && mouseX <= capX + capW &&
                        mouseY >= capY && mouseY <= capY + capH &&
                        mouseY in inspListTop..inspListBottom
                    val capT = hoverAnimator.step("act_jump_${b.id}", capHovered, lastDt)
                    val capBg = when {
                        b.key.isUnknown -> UiTheme.CARD_BG_SOFT
                        else -> ModernUiRenderer.lerpColor(capT, UiTheme.CYAN_FILL_SOFT, UiTheme.CYAN_FILL_HOVER)
                    }
                    val capBorder = when {
                        b.key.isUnknown -> UiTheme.PANEL_BORDER_SUBTLE
                        else -> ModernUiRenderer.lerpColor(capT, UiTheme.CYAN_BORDER, UiTheme.CYAN_ACCENT)
                    }
                    val capText = when {
                        b.key.isUnknown -> UiTheme.TEXT_MUTED
                        else -> ModernUiRenderer.lerpColor(capT, UiTheme.CYAN_TEXT, UiTheme.TEXT_PRIMARY)
                    }
                    ModernUiRenderer.drawPillBadge(
                        guiGraphics = guiGraphics,
                        font = font,
                        text = RadialRenderUtils.ellipsize(font, keyLabel, ((capW - 4) / capScale).toInt().coerceAtLeast(8)),
                        x = capX,
                        y = capY,
                        w = capW,
                        h = capH,
                        bgColor = capBg,
                        borderColor = capBorder,
                        textColor = capText,
                        scale = capScale
                    )
                    if (canJump) {
                        registerScrollClippedClick(capX, capY, capW, capH) {
                            val targetInputId = VirtualInputId(b.key.type, b.key.value)
                            suppressSearchResponder = true
                            searchBox?.value = ""
                            suppressSearchResponder = false
                            searchQuery = ""
                            searchAutocompleteDismissed = true
                            autocompleteSelectedIndex = -1
                            keyboardState.modifierFilter = ModifierFilter(
                                standard = if (b.hasCustomModifier) KeyModifierType.NONE else b.modifier,
                                customKey = b.customModifier
                            )
                            selectedInputId = targetInputId
                            isBindPickerOpen = false
                            cancelKeyCapture()
                            inspectorScroll.jumpTo(0f)
                            refreshData()
                        }
                    }
                }

                val smartReserve = if (b.hasSmartRule) 12 else 0
                val nameAvailW = (headerRightEdge - (cardX + 23) - smartReserve).coerceAtLeast(20)
                val actionText = Component.translatable(b.id).string
                val clippedName = RadialRenderUtils.ellipsize(font, actionText, nameAvailW)
                guiGraphics.drawString(font, clippedName, cardX + 23, y + 5, UiTheme.TEXT_PRIMARY, false)
                if (b.hasSmartRule) {
                    val sparkleX = (cardX + 23 + font.width(clippedName) + 6).toFloat()
                    ModernUiIcons.drawTintedIcon(
                        guiGraphics = guiGraphics,
                        texture = ModernUiIcons.SPARKLE,
                        centerX = sparkleX,
                        centerY = (y + 9).toFloat(),
                        size = 8.5f,
                        tintArgb = UiTheme.PURPLE_BRIGHT
                    )
                }

                val ignoredSuffix = if (b.isIgnored) {
                    " • ${Component.translatable("easykeybind.tag.ignored").string} (${b.ignoreTiming.badgeLabel})"
                } else {
                    ""
                }
                val subAvailW = (chevX - (cardX + 23) - 4).coerceAtLeast(36)
                val sub = RadialRenderUtils.ellipsize(
                    font,
                    "${b.modDisplayName} • ${b.contextLabel}$ignoredSuffix",
                    (subAvailW / 0.74f).toInt()
                )
                val subColor = when {
                    b.isIgnored -> UiTheme.AMBER_TEXT
                    b.hasSmartRule -> UiTheme.PURPLE_TEXT
                    else -> UiTheme.CYAN_TEXT
                }
                guiGraphics.pose().pushPose()
                guiGraphics.pose().translate((cardX + 23).toFloat(), (y + 15).toFloat(), 0f)
                guiGraphics.pose().scale(0.74f, 0.74f, 1f)
                guiGraphics.drawString(font, sub, 0, 0, subColor, false)
                guiGraphics.pose().popPose()

                // Expanding Accordion Body with nested scissor clipping
                val bodyTop = y + collapsedH
                val bodyBottom = y + cardH
                val bodyClipTop = max(bodyTop, inspListTop)
                val bodyClipBottom = min(bodyBottom, inspListBottom)
                if (bodyBottom - bodyTop > 2 && bodyClipBottom > bodyClipTop) {
                    guiGraphics.flush()
                    guiGraphics.enableScissor(inspX + 2, bodyClipTop, inspX + inspW - 2, bodyClipBottom)

                    val btnH = 13
                    val fullRowW = innerW - 10
                    val btnX0 = cardX + 5

                    // Row 1: Set Key | Reset Default | Unbind
                    val btnY1 = bodyTop
                    val setKeyW = ((fullRowW - 6) * 0.36f).roundToInt().coerceAtLeast(34)
                    val resetW = ((fullRowW - 6) * 0.34f).roundToInt().coerceAtLeast(34)
                    val unbindW = (fullRowW - 6 - setKeyW - resetW).coerceAtLeast(30)

                    val setKeyHover = !hasModalOpen && !isSearchAutocompleteVisible() &&
                        mouseX >= btnX0 && mouseX <= btnX0 + setKeyW &&
                        mouseY >= btnY1 && mouseY <= btnY1 + btnH &&
                        mouseY in bodyClipTop..bodyClipBottom
                    val setKeyT = hoverAnimator.step("act_setkey_${b.id}", setKeyHover, lastDt)
                    val setKeyLabel = Component.translatable(
                        if (isCapturing) "easykeybind.manager.btn.listening" else "easykeybind.manager.btn.set_key"
                    ).string
                    ModernUiRenderer.drawModernButton(
                        guiGraphics = guiGraphics,
                        font = font,
                        x = btnX0,
                        y = btnY1,
                        w = setKeyW,
                        h = btnH,
                        radius = UiTheme.RADIUS_BUTTON,
                        label = setKeyLabel,
                        hoverT = if (isCapturing) 1f else setKeyT,
                        fillNormal = if (isCapturing) UiTheme.CYAN_FILL_HOVER else UiTheme.CYAN_FILL_SOFT,
                        fillHover = UiTheme.CYAN_FILL_HOVER,
                        borderNormal = if (isCapturing) UiTheme.CYAN_ACCENT else UiTheme.CYAN_BORDER,
                        borderHover = UiTheme.CYAN_ACCENT,
                        textNormal = if (isCapturing) UiTheme.TEXT_PRIMARY else UiTheme.CYAN_TEXT,
                        textHover = UiTheme.TEXT_PRIMARY,
                        scale = 0.70f
                    )
                    registerClippedButtonClick(btnX0, btnY1, setKeyW, btnH, bodyClipTop, bodyClipBottom) {
                        if (capturingBindingId == b.id) {
                            cancelKeyCapture()
                        } else {
                            capturingBindingId = b.id
                            captureHeldFirstKey = null
                            captureHeldFirstStdMod = null
                            expandedCardBindingIds.add(b.id)
                            searchBox?.isFocused = false
                            searchAutocompleteDismissed = true
                        }
                    }

                    val resetX = btnX0 + setKeyW + 3
                    val resetHover = !hasModalOpen && !isSearchAutocompleteVisible() &&
                        mouseX >= resetX && mouseX <= resetX + resetW &&
                        mouseY >= btnY1 && mouseY <= btnY1 + btnH &&
                        mouseY in bodyClipTop..bodyClipBottom
                    val resetT = hoverAnimator.step("act_reset_${b.id}", resetHover, lastDt)
                    val resetLabel = Component.translatable("easykeybind.manager.btn.reset").string
                    ModernUiRenderer.drawModernButton(
                        guiGraphics = guiGraphics,
                        font = font,
                        x = resetX,
                        y = btnY1,
                        w = resetW,
                        h = btnH,
                        radius = UiTheme.RADIUS_BUTTON,
                        label = resetLabel,
                        hoverT = resetT,
                        fillNormal = UiTheme.CARD_BG_SOFT,
                        fillHover = UiTheme.CYAN_FILL_SOFT,
                        borderNormal = UiTheme.PANEL_BORDER,
                        borderHover = UiTheme.CYAN_BORDER,
                        textNormal = if (b.isDefault) UiTheme.TEXT_MUTED else UiTheme.CYAN_TEXT,
                        textHover = UiTheme.TEXT_PRIMARY,
                        scale = 0.70f
                    )
                    registerClippedButtonClick(resetX, btnY1, resetW, btnH, bodyClipTop, bodyClipBottom) {
                        cancelKeyCapture()
                        bridge.resetToDefault(b.id)
                        refreshData()
                    }

                    val unbindX = resetX + resetW + 3
                    val unbindHover = !hasModalOpen && !isSearchAutocompleteVisible() &&
                        mouseX >= unbindX && mouseX <= unbindX + unbindW &&
                        mouseY >= btnY1 && mouseY <= btnY1 + btnH &&
                        mouseY in bodyClipTop..bodyClipBottom
                    val unbindT = hoverAnimator.step("act_unbind_${b.id}", unbindHover, lastDt)
                    val unbindLabel = Component.translatable("easykeybind.manager.btn.unbind").string
                    ModernUiRenderer.drawModernButton(
                        guiGraphics = guiGraphics,
                        font = font,
                        x = unbindX,
                        y = btnY1,
                        w = unbindW,
                        h = btnH,
                        radius = UiTheme.RADIUS_BUTTON,
                        label = unbindLabel,
                        hoverT = unbindT,
                        fillNormal = UiTheme.RED_FILL_SOFT,
                        fillHover = UiTheme.RED_FILL_HOVER,
                        borderNormal = UiTheme.RED_BORDER,
                        borderHover = UiTheme.RED_BRIGHT,
                        textNormal = UiTheme.RED_TEXT,
                        textHover = UiTheme.TEXT_PRIMARY,
                        scale = 0.70f
                    )
                    registerClippedButtonClick(unbindX, btnY1, unbindW, btnH, bodyClipTop, bodyClipBottom) {
                        cancelKeyCapture()
                        bridge.unbind(b.id)
                        refreshData()
                    }

                    // Row 2: Ignore in Radial | Enable in Radial + Ignore Timing
                    val canIgnore = b.id != KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID
                    val btnY2 = bodyTop + 15
                    val splitIgnoredTiming = b.isIgnored && canIgnore
                    val toggleW = if (splitIgnoredTiming) {
                        ((fullRowW - 4) * 0.52f).roundToInt().coerceAtLeast(44)
                    } else {
                        fullRowW
                    }
                    val toggleHover = canIgnore && !hasModalOpen && !isSearchAutocompleteVisible() &&
                        mouseX >= btnX0 && mouseX <= btnX0 + toggleW &&
                        mouseY >= btnY2 && mouseY <= btnY2 + btnH &&
                        mouseY in bodyClipTop..bodyClipBottom
                    val toggleT = hoverAnimator.step("act_ignore_${b.id}", toggleHover, lastDt)
                    val toggleLabel = Component.translatable(
                        if (b.isIgnored) "easykeybind.manager.btn.enable_radial" else "easykeybind.manager.btn.ignore_radial"
                    ).string
                    ModernUiRenderer.drawModernButton(
                        guiGraphics = guiGraphics,
                        font = font,
                        x = btnX0,
                        y = btnY2,
                        w = toggleW,
                        h = btnH,
                        radius = UiTheme.RADIUS_BUTTON,
                        label = toggleLabel,
                        hoverT = toggleT,
                        fillNormal = when {
                            !canIgnore -> 0x66090D16
                            b.isIgnored -> UiTheme.TEAL_FILL_SOFT
                            else -> UiTheme.AMBER_FILL_SOFT
                        },
                        fillHover = when {
                            !canIgnore -> 0x66090D16
                            b.isIgnored -> UiTheme.TEAL_FILL_HOVER
                            else -> UiTheme.AMBER_FILL_HOVER
                        },
                        borderNormal = when {
                            !canIgnore -> UiTheme.PANEL_BORDER_SUBTLE
                            b.isIgnored -> UiTheme.TEAL_BORDER
                            else -> UiTheme.AMBER_BORDER
                        },
                        borderHover = when {
                            !canIgnore -> UiTheme.PANEL_BORDER_SUBTLE
                            b.isIgnored -> UiTheme.TEAL_ACCENT
                            else -> UiTheme.AMBER_ACCENT
                        },
                        textNormal = when {
                            !canIgnore -> UiTheme.TEXT_DISABLED
                            b.isIgnored -> UiTheme.TEAL_TEXT
                            else -> UiTheme.AMBER_TEXT
                        },
                        textHover = if (canIgnore) UiTheme.TEXT_PRIMARY else UiTheme.TEXT_DISABLED,
                        scale = 0.72f
                    )
                    if (canIgnore) {
                        registerClippedButtonClick(btnX0, btnY2, toggleW, btnH, bodyClipTop, bodyClipBottom) {
                            bridge.setIgnored(b.id, !b.isIgnored)
                            refreshData()
                        }
                    }

                    if (splitIgnoredTiming) {
                        val timingX = btnX0 + toggleW + 4
                        val timingW = (fullRowW - toggleW - 4).coerceAtLeast(40)
                        val timingHover = !hasModalOpen && !isSearchAutocompleteVisible() &&
                            mouseX >= timingX && mouseX <= timingX + timingW &&
                            mouseY >= btnY2 && mouseY <= btnY2 + btnH &&
                            mouseY in bodyClipTop..bodyClipBottom
                        val timingT = hoverAnimator.step("act_timing_${b.id}", timingHover, lastDt)
                        val timingLabel = Component.translatable(
                            "easykeybind.manager.ignore_timing.cycle",
                            b.ignoreTiming.badgeLabel
                        ).string
                        ModernUiRenderer.drawModernButton(
                            guiGraphics = guiGraphics,
                            font = font,
                            x = timingX,
                            y = btnY2,
                            w = timingW,
                            h = btnH,
                            radius = UiTheme.RADIUS_BUTTON,
                            label = timingLabel,
                            hoverT = timingT,
                            fillNormal = UiTheme.PURPLE_FILL_SOFT,
                            fillHover = UiTheme.PURPLE_FILL_HOVER,
                            borderNormal = UiTheme.PURPLE_BORDER,
                            borderHover = UiTheme.PURPLE_BRIGHT,
                            textNormal = UiTheme.PURPLE_TEXT,
                            textHover = UiTheme.TEXT_PRIMARY,
                            scale = 0.70f
                        )
                        registerClippedButtonClick(timingX, btnY2, timingW, btnH, bodyClipTop, bodyClipBottom) {
                            val allTimings = IgnoreExecutionTiming.entries
                            val nextIdx = (allTimings.indexOf(b.ignoreTiming) + 1) % allTimings.size
                            bridge.setIgnoreTiming(b.id, allTimings[nextIdx])
                            refreshData()
                        }
                    }

                    // Row 3: Conflict Context Override cycle pill
                    val btnY3 = bodyTop + 30
                    val hasOverride = b.contextOverride != ContextOverrideMode.DEFAULT
                    val ctxHover = !hasModalOpen && !isSearchAutocompleteVisible() &&
                        mouseX >= btnX0 && mouseX <= btnX0 + fullRowW &&
                        mouseY >= btnY3 && mouseY <= btnY3 + btnH &&
                        mouseY in bodyClipTop..bodyClipBottom
                    val ctxT = hoverAnimator.step("act_ctx_${b.id}", ctxHover, lastDt)
                    val ctxLabel = Component.translatable(
                        "easykeybind.manager.context_override.cycle",
                        b.contextOverride.badgeLabel
                    ).string
                    ModernUiRenderer.drawModernButton(
                        guiGraphics = guiGraphics,
                        font = font,
                        x = btnX0,
                        y = btnY3,
                        w = fullRowW,
                        h = btnH,
                        radius = UiTheme.RADIUS_BUTTON,
                        label = ctxLabel,
                        hoverT = ctxT,
                        fillNormal = if (hasOverride) UiTheme.TEAL_FILL_SOFT else UiTheme.CARD_BG_SOFT,
                        fillHover = if (hasOverride) UiTheme.TEAL_FILL_HOVER else UiTheme.CYAN_FILL_SOFT,
                        borderNormal = if (hasOverride) UiTheme.TEAL_BORDER else UiTheme.PANEL_BORDER,
                        borderHover = if (hasOverride) UiTheme.TEAL_ACCENT else UiTheme.CYAN_BORDER,
                        textNormal = if (hasOverride) UiTheme.TEAL_TEXT else UiTheme.TEXT_MUTED,
                        textHover = UiTheme.TEXT_PRIMARY,
                        scale = 0.72f
                    )
                    registerClippedButtonClick(btnX0, btnY3, fullRowW, btnH, bodyClipTop, bodyClipBottom) {
                        val allModes = ContextOverrideMode.entries
                        val nextIdx = (allModes.indexOf(b.contextOverride) + 1) % allModes.size
                        bridge.setContextOverride(b.id, allModes[nextIdx])
                        refreshData()
                    }

                    // Row 4: Smart Visibility Rules modal launcher
                    val btnY4 = bodyTop + 45
                    val hasSmartRule = b.hasSmartRule
                    val srHover = !hasModalOpen && !isSearchAutocompleteVisible() &&
                        mouseX >= btnX0 && mouseX <= btnX0 + fullRowW &&
                        mouseY >= btnY4 && mouseY <= btnY4 + btnH &&
                        mouseY in bodyClipTop..bodyClipBottom
                    val srT = hoverAnimator.step("act_sr_${b.id}", srHover, lastDt)
                    val srLabel = Component.translatable(
                        "easykeybind.manager.smart_rule.btn",
                        formatSmartRuleSummary(b.smartRule)
                    ).string
                    ModernUiRenderer.drawModernButton(
                        guiGraphics = guiGraphics,
                        font = font,
                        x = btnX0,
                        y = btnY4,
                        w = fullRowW,
                        h = btnH,
                        radius = UiTheme.RADIUS_BUTTON,
                        label = srLabel,
                        hoverT = srT,
                        fillNormal = if (hasSmartRule) UiTheme.PURPLE_FILL_SOFT else UiTheme.CARD_BG_SOFT,
                        fillHover = if (hasSmartRule) UiTheme.PURPLE_FILL_HOVER else UiTheme.CYAN_FILL_SOFT,
                        borderNormal = if (hasSmartRule) UiTheme.PURPLE_BORDER else UiTheme.PANEL_BORDER,
                        borderHover = if (hasSmartRule) UiTheme.PURPLE_BRIGHT else UiTheme.CYAN_BORDER,
                        textNormal = if (hasSmartRule) UiTheme.PURPLE_TEXT else UiTheme.TEXT_MUTED,
                        textHover = UiTheme.TEXT_PRIMARY,
                        scale = 0.72f
                    )
                    registerClippedButtonClick(btnX0, btnY4, fullRowW, btnH, bodyClipTop, bodyClipBottom) {
                        openSmartRuleModal(b)
                    }

                    guiGraphics.flush()
                    guiGraphics.disableScissor()
                }
            }
            y += cardH + rowGap
        }
    }

    private fun renderBindPickerList(
        guiGraphics: GuiGraphics,
        mouseX: Int,
        mouseY: Int,
        targetKey: KeyRect,
        pad: Int,
        innerW: Int
    ) {
        val listSource = if (searchQuery.isNotBlank()) matchingSearchBindings else allBindings
        val sorted = listSource.sortedBy { Component.translatable(it.id).string.lowercase() }

        val rowH = 26
        val rowGap = UiTheme.CARD_GAP
        val contentH = (sorted.size * (rowH + rowGap) - rowGap).coerceAtLeast(0)
        val viewH = inspListBottom - inspListTop
        inspectorScroll.setMaxScroll(contentH - viewH)

        var y = inspListTop - inspectorScroll.intOffset
        for (b in sorted) {
            if (y + rowH >= inspListTop && y <= inspListBottom) {
                val cardX = inspX + pad
                val hovered = !hasModalOpen && mouseX >= cardX && mouseX <= cardX + innerW &&
                    mouseY >= y && mouseY <= y + rowH &&
                    mouseY in inspListTop..inspListBottom
                val hoverT = hoverAnimator.step("picker_${b.id}", hovered, lastDt)
                val fill = ModernUiRenderer.lerpColor(hoverT, UiTheme.CARD_BG_SOFT, UiTheme.CARD_BG_HOVER)
                val border = ModernUiRenderer.lerpColor(hoverT, UiTheme.CARD_BORDER, UiTheme.CYAN_BORDER)
                ModernUiRenderer.drawRoundedRect(guiGraphics, cardX, y, innerW, rowH, UiTheme.RADIUS_CARD, fill)
                ModernUiRenderer.drawRoundedOutline(guiGraphics, cardX, y, innerW, rowH, UiTheme.RADIUS_CARD, 1.0f, border)

                val icon = ModIconCache.getIcon(b.modId)
                RadialRenderUtils.drawInscribedModIcon(guiGraphics, icon, cardX + 11, y + rowH / 2, 14, 14, 1.0f)

                val name = RadialRenderUtils.ellipsize(font, Component.translatable(b.id).string, innerW - 28)
                guiGraphics.drawString(font, name, cardX + 22, y + 4, UiTheme.TEXT_PRIMARY, false)

                val curBind = if (b.key.isUnknown) {
                    KeyboardKeyInfoResolver.safeGetInputKeyDisplayName(com.mojang.blaze3d.platform.InputConstants.UNKNOWN)
                } else {
                    b.formatCombo()
                }
                val sub = RadialRenderUtils.ellipsize(
                    font,
                    "${b.modDisplayName} [$curBind]",
                    ((innerW - 26) / 0.74f).toInt()
                )
                guiGraphics.pose().pushPose()
                guiGraphics.pose().translate((cardX + 22).toFloat(), (y + 14).toFloat(), 0f)
                guiGraphics.pose().scale(0.74f, 0.74f, 1f)
                guiGraphics.drawString(font, sub, 0, 0, UiTheme.TEXT_MUTED, false)
                guiGraphics.pose().popPose()

                registerScrollClippedClick(cardX, y, innerW, rowH) {
                    val keyCode = KeyboardKeyInfoResolver.toKeyCode(targetKey.keyDef)
                    val customMod = keyboardState.customModifierKey
                    val stdMod = if (customMod != null && !customMod.isUnknown) KeyModifierType.NONE else keyboardState.selectedModifier
                    bridge.rebind(b.id, keyCode, stdMod, customMod)
                    isBindPickerOpen = false
                    inspectorScroll.jumpTo(0f)
                    refreshData()
                }
            }
            y += rowH + rowGap
        }
    }

    private fun renderOverviewInspector(
        guiGraphics: GuiGraphics,
        mouseX: Int,
        mouseY: Int,
        pad: Int,
        innerW: Int
    ) {
        var curY = inspY + pad
        val isSearching = searchQuery.isNotBlank()
        val headerTitle = if (isSearching) {
            Component.translatable("easykeybind.manager.search_results", matchingSearchBindings.size).string
        } else {
            Component.translatable("easykeybind.manager.overview_title").string
        }
        guiGraphics.drawString(
            font,
            RadialRenderUtils.ellipsize(font, headerTitle, innerW),
            inspX + pad,
            curY,
            UiTheme.TEXT_PRIMARY,
            false
        )
        curY += 13

        if (isSearching && capturingBindingId != null) {
            curY = renderKeyCaptureBanner(guiGraphics, mouseX, mouseY, pad, innerW, curY)
        }

        ModernUiRenderer.drawDivider(guiGraphics, inspX + pad, curY, innerW)
        curY += 5

        inspListTop = curY
        inspListBottom = inspY + inspH - pad
        if (inspListBottom <= inspListTop + 10) return

        guiGraphics.flush()
        guiGraphics.enableScissor(inspX + 2, inspListTop, inspX + inspW - 2, inspListBottom)

        if (isSearching) {
            renderInteractiveActionCards(
                guiGraphics = guiGraphics,
                bindings = matchingSearchBindings,
                mouseX = mouseX,
                mouseY = mouseY,
                pad = pad,
                innerW = innerW,
                allowKeycapJump = true,
                emptyTranslationKey = "easykeybind.manager.search_empty"
            )
        } else {
            val conflictingCells = keyRects.mapNotNull { kr ->
                val cell = keyboardState.getCellState(kr.keyDef.inputId)
                if (cell != null && cell.status == VirtualKeyStatus.CONFLICT) kr to cell else null
            }

            val rowH = 22
            val rowGap = 4
            val headerOffset = if (conflictingCells.isEmpty()) 28 else 14
            val contentH = headerOffset + conflictingCells.size * (rowH + rowGap)
            inspectorScroll.setMaxScroll(contentH - (inspListBottom - inspListTop))

            var y = inspListTop - inspectorScroll.intOffset
            val summaryKey = if (conflictingCells.isEmpty()) {
                "easykeybind.manager.no_conflicts"
            } else {
                "easykeybind.manager.conflicts_found"
            }
            val summaryColor = if (conflictingCells.isEmpty()) UiTheme.EMERALD_BRIGHT else UiTheme.RED_TEXT
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate((inspX + pad).toFloat(), y.toFloat(), 0f)
            guiGraphics.pose().scale(0.82f, 0.82f, 1f)
            guiGraphics.drawString(
                font,
                Component.translatable(summaryKey, conflictingCells.size).string,
                0,
                0,
                summaryColor,
                false
            )
            guiGraphics.pose().popPose()
            y += 14

            if (conflictingCells.isEmpty()) {
                val guideLines = font.split(
                    Component.translatable("easykeybind.manager.overview_help"),
                    (innerW / 0.80f).toInt().coerceAtLeast(80)
                )
                for (line in guideLines) {
                    guiGraphics.pose().pushPose()
                    guiGraphics.pose().translate((inspX + pad).toFloat(), y.toFloat(), 0f)
                    guiGraphics.pose().scale(0.80f, 0.80f, 1f)
                    guiGraphics.drawString(font, line, 0, 0, UiTheme.TEXT_MUTED, false)
                    guiGraphics.pose().popPose()
                    y += 10
                }
            } else {
                for ((kr, cell) in conflictingCells) {
                    if (y + rowH >= inspListTop && y <= inspListBottom) {
                        val cardX = inspX + pad
                        val hovered = !hasModalOpen && !isSearchAutocompleteVisible() &&
                            mouseX >= cardX && mouseX <= cardX + innerW &&
                            mouseY >= y && mouseY <= y + rowH &&
                            mouseY in inspListTop..inspListBottom
                        val hoverT = hoverAnimator.step("conflict_${kr.keyDef.inputId}", hovered, lastDt)
                        val fill = ModernUiRenderer.lerpColor(hoverT, UiTheme.KEYCAP_CONFLICT_TOP, UiTheme.KEYCAP_CONFLICT_HOVER)
                        val border = ModernUiRenderer.lerpColor(hoverT, UiTheme.RED_BORDER, UiTheme.AMBER_ACCENT)
                        ModernUiRenderer.drawRoundedRect(guiGraphics, cardX, y, innerW, rowH, UiTheme.RADIUS_CARD, fill)
                        ModernUiRenderer.drawRoundedOutline(guiGraphics, cardX, y, innerW, rowH, UiTheme.RADIUS_CARD, 1.0f, border)

                        val countText = cell.allBindingsForKeyAndModifier.size.toString()
                        val badgeW = max(16, (font.width(countText) * 0.68f).roundToInt() + 8)
                        val badgeH = 10
                        val badgeX = cardX + innerW - badgeW - 5
                        val badgeY = y + 3
                        ModernUiRenderer.drawPillBadge(
                            guiGraphics = guiGraphics,
                            font = font,
                            text = countText,
                            x = badgeX,
                            y = badgeY,
                            w = badgeW,
                            h = badgeH,
                            bgColor = UiTheme.RED_FILL_HOVER,
                            borderColor = UiTheme.RED_BRIGHT,
                            textColor = UiTheme.RED_TEXT,
                            scale = 0.66f
                        )

                        val keyLabel = RadialRenderUtils.ellipsize(
                            font,
                            keyboardState.modifierFilter.formatWithKey(kr.info.displayTitle),
                            ((innerW - badgeW - 14) / 0.82f).toInt().coerceAtLeast(16)
                        )
                        guiGraphics.pose().pushPose()
                        guiGraphics.pose().translate((cardX + 6).toFloat(), (y + 3).toFloat(), 0f)
                        guiGraphics.pose().scale(0.82f, 0.82f, 1f)
                        guiGraphics.drawString(font, keyLabel, 0, 0, UiTheme.TEXT_PRIMARY, false)
                        guiGraphics.pose().popPose()

                        val actionSummaryRaw = cell.allBindingsForKeyAndModifier
                            .sortedBy { it.isIgnored }
                            .joinToString(", ") { Component.translatable(it.id).string }
                        val actionSummary = RadialRenderUtils.ellipsize(
                            font,
                            actionSummaryRaw,
                            ((innerW - 12) / 0.68f).toInt().coerceAtLeast(24)
                        )
                        guiGraphics.pose().pushPose()
                        guiGraphics.pose().translate((cardX + 6).toFloat(), (y + 13).toFloat(), 0f)
                        guiGraphics.pose().scale(0.68f, 0.68f, 1f)
                        guiGraphics.drawString(font, actionSummary, 0, 0, UiTheme.TEXT_MUTED, false)
                        guiGraphics.pose().popPose()

                        registerScrollClippedClick(cardX, y, innerW, rowH) {
                            selectedInputId = kr.keyDef.inputId
                            isBindPickerOpen = false
                            cancelKeyCapture()
                            inspectorScroll.jumpTo(0f)
                        }
                    }
                    y += rowH + rowGap
                }
            }
        }

        guiGraphics.flush()
        guiGraphics.disableScissor()

        drawInspectorScrollbar(guiGraphics, mouseX, mouseY, inspListBottom - inspListTop)
    }

    private fun registerScrollClippedClick(x: Int, y: Int, w: Int, h: Int, onClick: () -> Unit) {
        registerClippedButtonClick(x, y, w, h, inspListTop, inspListBottom, onClick)
    }

    private fun registerClippedButtonClick(
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        clipTop: Int,
        clipBottom: Int,
        onClick: () -> Unit
    ) {
        val cTop = max(y, clipTop)
        val cBottom = min(y + h, clipBottom)
        if (cBottom > cTop) {
            inspectorClickRegions += ClickRegion(x, cTop, w, cBottom - cTop, onClick)
        }
    }

    private fun renderCardDragGhost(
        guiGraphics: GuiGraphics,
        binding: KeyBindingSnapshot,
        mouseX: Int,
        mouseY: Int
    ) {
        val actionName = Component.translatable(binding.id).string
        val hoveredTarget = keyRects.firstOrNull { kr ->
            kr.contains(mouseX.toDouble(), mouseY.toDouble()) &&
                VirtualKeyboardState.isKeyCompatibleWithModifier(
                    KeyboardKeyInfoResolver.toKeyCode(kr.keyDef),
                    keyboardState.modifierFilter
                )
        }
        val subText = if (hoveredTarget != null) {
            val preview = keyboardState.modifierFilter.formatWithKey(hoveredTarget.info.keycapLabel)
            Component.translatable("easykeybind.manager.card_drag.bind", preview).string
        } else {
            Component.translatable("easykeybind.manager.card_drag.drop_hint").string
        }

        val nameW = font.width(RadialRenderUtils.ellipsize(font, actionName, 140))
        val subW = (font.width(subText) * 0.74f).roundToInt()
        val pillW = max(nameW, subW).coerceIn(76, 152) + 30
        val pillH = 26
        val gx = (mouseX + 10).coerceIn(4, (width - pillW - 4).coerceAtLeast(4))
        val gy = (mouseY - pillH / 2).coerceIn(4, (height - pillH - 4).coerceAtLeast(4))

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 350f)

        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = gx,
            y = gy,
            w = pillW,
            h = pillH,
            radius = UiTheme.RADIUS_CARD,
            fillColor = 0xEA0B1324.toInt(),
            borderColor = if (hoveredTarget != null) UiTheme.CYAN_ACCENT else UiTheme.CYAN_BORDER,
            shadowSpread = 7f,
            shadowAlpha = 0.40f,
            topHighlight = true
        )

        val icon = ModIconCache.getIcon(binding.modId)
        RadialRenderUtils.drawInscribedModIcon(guiGraphics, icon, gx + 12, gy + pillH / 2, 14, 14, 1.0f)

        val clippedTitle = RadialRenderUtils.ellipsize(font, actionName, pillW - 28)
        guiGraphics.drawString(font, clippedTitle, gx + 23, gy + 4, UiTheme.TEXT_PRIMARY, false)

        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate((gx + 23).toFloat(), (gy + 15).toFloat(), 0f)
        guiGraphics.pose().scale(0.74f, 0.74f, 1f)
        guiGraphics.drawString(
            font,
            RadialRenderUtils.ellipsize(font, subText, ((pillW - 28) / 0.74f).toInt()),
            0,
            0,
            if (hoveredTarget != null) UiTheme.CYAN_TEXT else UiTheme.TEXT_MUTED,
            false
        )
        guiGraphics.pose().popPose()

        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun renderSearchAutocompleteDropdown(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        val suggestions = searchSuggestions
        if (suggestions.isEmpty() || searchFrameW <= 0) {
            autocompleteBounds = null
            autocompleteClickRegions.clear()
            return
        }

        val pad = 5
        val rowH = 22
        val maxVisibleRows = min(suggestions.size, 8)
        val dropW = max(searchFrameW + 96, 224).coerceAtMost((width - 16).coerceAtLeast(140))
        val dropX = searchFrameX.coerceIn(8, (width - dropW - 8).coerceAtLeast(8))
        val dropY = searchFrameY + searchFrameH + 3
        val maxAvailH = (height - dropY - 8).coerceAtLeast(rowH + pad * 2)
        val dropH = min(pad * 2 + maxVisibleRows * rowH, maxAvailH)

        autocompleteBounds = intArrayOf(dropX, dropY, dropW, dropH)
        autocompleteListTop = dropY + pad
        autocompleteListBottom = dropY + dropH - pad
        autocompleteClickRegions.clear()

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
            shadowSpread = 9f,
            shadowAlpha = 0.45f,
            topHighlight = true
        )

        val viewH = (autocompleteListBottom - autocompleteListTop).coerceAtLeast(rowH)
        val totalH = suggestions.size * rowH
        autocompleteScroll.setMaxScroll(totalH - viewH)
        val scrollbarReserve = if (autocompleteScroll.maxScroll > 0) 7 else 0
        val innerRowW = dropW - pad * 2 - scrollbarReserve

        guiGraphics.flush()
        guiGraphics.enableScissor(dropX + 2, autocompleteListTop, dropX + dropW - 2, autocompleteListBottom)

        var ry = autocompleteListTop - autocompleteScroll.intOffset
        for ((idx, sug) in suggestions.withIndex()) {
            if (ry + rowH >= autocompleteListTop && ry <= autocompleteListBottom) {
                val rx = dropX + pad
                val hovered = mouseX >= rx && mouseX <= rx + innerRowW &&
                    mouseY >= ry && mouseY <= ry + rowH &&
                    mouseY in autocompleteListTop..autocompleteListBottom
                val selected = idx == autocompleteSelectedIndex
                val highlightT = hoverAnimator.step("ac_row_$idx", hovered || selected, lastDt)

                if (highlightT > 0.02f) {
                    ModernUiRenderer.drawRoundedRect(
                        guiGraphics,
                        rx,
                        ry + 1,
                        innerRowW,
                        rowH - 2,
                        UiTheme.RADIUS_BUTTON,
                        ModernUiRenderer.lerpColor(highlightT, 0x00000000, UiTheme.CYAN_FILL_SOFT)
                    )
                    ModernUiRenderer.drawRoundedOutline(
                        guiGraphics,
                        rx,
                        ry + 1,
                        innerRowW,
                        rowH - 2,
                        UiTheme.RADIUS_BUTTON,
                        1.0f,
                        ModernUiRenderer.lerpColor(highlightT, 0x00000000, UiTheme.CYAN_BORDER)
                    )
                    ModernUiRenderer.drawRoundedRect(
                        guiGraphics,
                        rx + 1,
                        ry + 3,
                        2,
                        rowH - 6,
                        1.0f,
                        ModernUiRenderer.withAlpha(UiTheme.CYAN_ACCENT, highlightT)
                    )
                }

                when (sug) {
                    is SearchSuggestion.ModSuggestion -> {
                        val icon = ModIconCache.getIcon(sug.modId)
                        RadialRenderUtils.drawInscribedModIcon(guiGraphics, icon, rx + 10, ry + rowH / 2, 12, 12, 1.0f)

                        val badgeLabel = Component.translatable("easykeybind.manager.autocomplete.mod_badge").string
                        val badgeW = ((font.width(badgeLabel) * 0.66f).roundToInt() + 8).coerceIn(22, 38)
                        val badgeX = rx + 20
                        val badgeY = ry + (rowH - 11) / 2
                        ModernUiRenderer.drawPillBadge(
                            guiGraphics = guiGraphics,
                            font = font,
                            text = badgeLabel,
                            x = badgeX,
                            y = badgeY,
                            w = badgeW,
                            h = 11,
                            bgColor = UiTheme.PURPLE_FILL_SOFT,
                            borderColor = UiTheme.PURPLE_BORDER,
                            textColor = UiTheme.PURPLE_TEXT,
                            scale = 0.66f
                        )

                        val countStr = Component.translatable("easykeybind.manager.autocomplete.binds_count", sug.bindCount).string
                        val countScale = 0.70f
                        val countW = (font.width(countStr) * countScale).roundToInt()
                        val countX = rx + innerRowW - countW - 4
                        guiGraphics.pose().pushPose()
                        guiGraphics.pose().translate(countX.toFloat(), (ry + (rowH - font.lineHeight * countScale) * 0.5f), 0f)
                        guiGraphics.pose().scale(countScale, countScale, 1f)
                        guiGraphics.drawString(font, countStr, 0, 0, UiTheme.TEXT_MUTED, false)
                        guiGraphics.pose().popPose()

                        val nameX = badgeX + badgeW + 5
                        val nameMaxW = (countX - nameX - 4).coerceAtLeast(24)
                        guiGraphics.drawString(
                            font,
                            RadialRenderUtils.ellipsize(font, sug.displayName, nameMaxW),
                            nameX,
                            ry + (rowH - font.lineHeight) / 2,
                            UiTheme.TEXT_PRIMARY,
                            false
                        )
                    }
                    is SearchSuggestion.ActionSuggestion -> {
                        val icon = ModIconCache.getIcon(sug.binding.modId)
                        RadialRenderUtils.drawInscribedModIcon(guiGraphics, icon, rx + 10, ry + rowH / 2, 12, 12, 1.0f)

                        val capScale = 0.68f
                        val capW = ((font.width(sug.keycapLabel) * capScale).roundToInt() + 8).coerceIn(18, (innerRowW * 0.36f).toInt().coerceAtLeast(22))
                        val capH = 11
                        val capX = rx + innerRowW - capW - 4
                        val capY = ry + (rowH - capH) / 2
                        ModernUiRenderer.drawPillBadge(
                            guiGraphics = guiGraphics,
                            font = font,
                            text = RadialRenderUtils.ellipsize(font, sug.keycapLabel, ((capW - 4) / capScale).toInt().coerceAtLeast(8)),
                            x = capX,
                            y = capY,
                            w = capW,
                            h = capH,
                            bgColor = if (sug.binding.key.isUnknown) UiTheme.CARD_BG_SOFT else UiTheme.CYAN_FILL_SOFT,
                            borderColor = if (sug.binding.key.isUnknown) UiTheme.PANEL_BORDER_SUBTLE else UiTheme.CYAN_BORDER,
                            textColor = if (sug.binding.key.isUnknown) UiTheme.TEXT_MUTED else UiTheme.CYAN_TEXT,
                            scale = capScale
                        )

                        val textX = rx + 20
                        val textAvailW = (capX - textX - 5).coerceAtLeast(24)
                        guiGraphics.drawString(
                            font,
                            RadialRenderUtils.ellipsize(font, sug.actionName, textAvailW),
                            textX,
                            ry + 3,
                            UiTheme.TEXT_PRIMARY,
                            false
                        )
                        guiGraphics.pose().pushPose()
                        guiGraphics.pose().translate(textX.toFloat(), (ry + 13).toFloat(), 0f)
                        guiGraphics.pose().scale(0.70f, 0.70f, 1f)
                        guiGraphics.drawString(
                            font,
                            RadialRenderUtils.ellipsize(font, sug.binding.modDisplayName, (textAvailW / 0.70f).toInt()),
                            0,
                            0,
                            UiTheme.TEXT_MUTED,
                            false
                        )
                        guiGraphics.pose().popPose()
                    }
                }

                val cTop = max(ry, autocompleteListTop)
                val cBottom = min(ry + rowH, autocompleteListBottom)
                if (cBottom > cTop) {
                    autocompleteClickRegions += ClickRegion(rx, cTop, innerRowW, cBottom - cTop) {
                        commitSearchSuggestion(sug)
                    }
                }
            }
            ry += rowH
        }

        guiGraphics.flush()
        guiGraphics.disableScissor()

        if (autocompleteScroll.maxScroll > 0 && viewH >= 16) {
            val sbX = dropX + dropW - 6
            val sbY = autocompleteListTop + 2
            val sbH = (viewH - 4).coerceAtLeast(12)
            val contentRatio = viewH.toFloat() / totalH.toFloat()
            ModernUiRenderer.drawModernScrollbar(
                guiGraphics = guiGraphics,
                x = sbX,
                y = sbY,
                h = sbH,
                scrollOffset = autocompleteScroll.intOffset,
                maxScroll = autocompleteScroll.maxScroll,
                contentRatio = contentRatio,
                active = mouseX in (sbX - 3)..(sbX + 6) && mouseY in sbY..(sbY + sbH)
            )
        }

        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun commitSearchSuggestion(suggestion: SearchSuggestion) {
        val text = when (suggestion) {
            is SearchSuggestion.ModSuggestion -> suggestion.displayName
            is SearchSuggestion.ActionSuggestion -> suggestion.actionName
        }
        suppressSearchResponder = true
        searchBox?.value = text
        searchBox?.moveCursorToEnd(false)
        suppressSearchResponder = false
        searchQuery = text
        selectedInputId = null
        isBindPickerOpen = false
        cancelKeyCapture()
        searchAutocompleteDismissed = true
        autocompleteSelectedIndex = -1
        inspectorScroll.jumpTo(0f)
        updateSearchMatches()
    }

    private fun ensureAutocompleteIndexVisible(index: Int) {
        if (index !in searchSuggestions.indices) return
        val rowH = 22
        val viewH = (autocompleteListBottom - autocompleteListTop).coerceAtLeast(rowH)
        val itemTop = index * rowH
        val itemBottom = itemTop + rowH
        val cur = autocompleteScroll.targetOffset.toInt()
        if (itemTop < cur) {
            autocompleteScroll.jumpTo(itemTop.toFloat())
        } else if (itemBottom > cur + viewH) {
            autocompleteScroll.jumpTo((itemBottom - viewH).toFloat())
        }
    }

    private fun renderDragGhost(guiGraphics: GuiGraphics, source: KeyRect, mouseX: Int, mouseY: Int) {
        val cell = keyboardState.getCellState(source.keyDef.inputId) ?: return
        val count = cell.allBindingsForKeyAndModifier.size
        val swapMode = hasShiftDown()

        val ghostW = max(source.width, 22)
        val ghostH = max(source.height, 18)
        val gx = (mouseX - ghostW / 2).coerceIn(4, width - ghostW - 4)
        val gy = (mouseY - ghostH / 2).coerceIn(4, height - ghostH - 4)

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 350f)

        val ghostFill = if (swapMode) 0xBF451A03.toInt() else 0xBF0C4A6E.toInt()
        val ghostSkirt = if (swapMode) 0xBF280F02.toInt() else 0xBF082D44.toInt()
        val ghostBorder = if (swapMode) 0xBFF59E0B.toInt() else 0xBF38BDF8.toInt()
        val ghostTextColor = if (swapMode) 0xBFFEF3C7.toInt() else 0xBFF8FAFC.toInt()
        ModernUiRenderer.drawModernKeycap(
            guiGraphics = guiGraphics,
            x = gx,
            y = gy,
            w = ghostW,
            h = ghostH,
            radius = UiTheme.RADIUS_KEYCAP,
            topFill = ghostFill,
            skirtFill = ghostSkirt,
            borderColor = ghostBorder
        )

        val baseScale = when {
            source.info.keycapLabel.length >= 4 -> 0.58f
            source.info.keycapLabel.length == 3 -> 0.66f
            else -> 0.80f
        }
        val rawW = font.width(source.info.keycapLabel).coerceAtLeast(1)
        val fitScale = ((ghostW - 4).toFloat() / rawW.toFloat()).coerceIn(0.45f, baseScale)
        val clippedKey = RadialRenderUtils.ellipsize(
            font,
            source.info.keycapLabel,
            ((ghostW - 4) / fitScale).toInt().coerceAtLeast(4)
        )
        RadialRenderUtils.drawScaledCenteredText(
            guiGraphics,
            font,
            clippedKey,
            gx + ghostW * 0.5f,
            gy + (ghostH - 2) * 0.5f + 0.5f,
            fitScale,
            ghostTextColor,
            false
        )

        // Command count pill badge next to the dragged keycap
        val badgeText = if (swapMode) {
            Component.translatable("easykeybind.manager.drag.swap", count).string
        } else {
            Component.translatable("easykeybind.manager.drag.move", count).string
        }
        val badgeW = (font.width(badgeText) * 0.70f).roundToInt().coerceIn(24, 96) + 10
        val badgeH = 12
        val bx = (gx + ghostW - 4).coerceAtMost(width - badgeW - 4)
        val by = (gy - 6).coerceIn(4, height - badgeH - 4)
        ModernUiRenderer.drawPillBadge(
            guiGraphics = guiGraphics,
            font = font,
            text = badgeText,
            x = bx,
            y = by,
            w = badgeW,
            h = badgeH,
            bgColor = 0xDF0F172A.toInt(),
            borderColor = if (swapMode) UiTheme.GOLD_ACCENT else UiTheme.CYAN_ACCENT,
            textColor = if (swapMode) UiTheme.GOLD_TEXT else UiTheme.CYAN_TEXT,
            scale = 0.70f
        )

        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun renderKeyContextMenu(guiGraphics: GuiGraphics, menu: KeyContextMenu, mouseX: Int, mouseY: Int) {
        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 400f)

        val x = menu.panelX
        val y = menu.panelY
        val w = menu.panelWidth
        val h = menu.panelHeight

        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = x,
            y = y,
            w = w,
            h = h,
            radius = UiTheme.RADIUS_PANEL,
            fillColor = UiTheme.PANEL_BG_POPUP,
            borderColor = UiTheme.CYAN_BORDER,
            shadowSpread = 9f,
            shadowAlpha = 0.42f,
            topHighlight = true
        )

        // Header: Mini-keycap badge on the left + discrete status indicator on the right
        val padX = 8
        val statusScale = 0.74f
        val statusW = (font.width(menu.statusText) * statusScale).roundToInt()
        val maxCapW = (w - padX * 2 - statusW - 10).coerceAtLeast(24)
        val capScale = 0.84f
        val capTitle = RadialRenderUtils.ellipsize(font, menu.title, ((maxCapW - 8) / capScale).toInt().coerceAtLeast(8))
        val capW = max(18, (font.width(capTitle) * capScale).roundToInt() + 10).coerceAtMost(maxCapW)
        val capH = 14
        val capX = x + padX
        val capY = y + 5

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
            guiGraphics = guiGraphics,
            font = font,
            component = Component.literal(capTitle).withStyle(ChatFormatting.BOLD),
            centerX = capX + capW * 0.5f,
            centerY = capY + (capH - 2) * 0.5f + 0.5f,
            scale = capScale,
            color = UiTheme.TEXT_PRIMARY,
            shadow = false
        )

        val statusX = (x + w - padX - statusW).toFloat()
        val statusY = y + (menu.headerHeight - font.lineHeight * statusScale) * 0.5f
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(statusX, statusY, 0f)
        guiGraphics.pose().scale(statusScale, statusScale, 1f)
        guiGraphics.drawString(font, menu.statusText, 0, 0, menu.statusColor, false)
        guiGraphics.pose().popPose()

        // Header bottom divider
        val headerDivY = y + menu.headerHeight - 1
        ModernUiRenderer.drawDivider(guiGraphics, x + 6, headerDivY, w - 12)

        // Logical group dividers
        for (divY in menu.dividerYs) {
            ModernUiRenderer.drawDivider(guiGraphics, x + padX, divY, w - padX * 2)
        }

        // Menu items
        val badgeScale = 0.72f
        val pillH = 11
        for (item in menu.items) {
            val hovered = mouseX >= x + 4 && mouseX <= x + w - 4 &&
                mouseY >= item.y && mouseY < item.y + item.height
            val hoverT = hoverAnimator.step("keyctx_${item.action}", hovered && item.enabled, lastDt)

            if (item.enabled && hoverT > 0.02f) {
                val (hoverFillBase, hoverBorderBase, barColor) = when (item.tone) {
                    KeyMenuTone.MODIFIER -> Triple(UiTheme.PURPLE_FILL_SOFT, UiTheme.PURPLE_BORDER, UiTheme.PURPLE_BRIGHT)
                    KeyMenuTone.DANGER -> Triple(UiTheme.RED_FILL_SOFT, UiTheme.RED_BORDER, UiTheme.RED_BRIGHT)
                    KeyMenuTone.STANDARD -> Triple(UiTheme.CYAN_FILL_SOFT, UiTheme.CYAN_BORDER, UiTheme.CYAN_ACCENT)
                }
                val rx = x + 4
                val ry = item.y
                val rw = w - 8
                val rh = item.height - 1
                ModernUiRenderer.drawRoundedRect(
                    guiGraphics,
                    rx,
                    ry,
                    rw,
                    rh,
                    UiTheme.RADIUS_BUTTON,
                    ModernUiRenderer.lerpColor(hoverT, 0x00000000, hoverFillBase)
                )
                ModernUiRenderer.drawRoundedOutline(
                    guiGraphics,
                    rx,
                    ry,
                    rw,
                    rh,
                    UiTheme.RADIUS_BUTTON,
                    1.0f,
                    ModernUiRenderer.lerpColor(hoverT, 0x00000000, hoverBorderBase)
                )
                ModernUiRenderer.drawRoundedRect(
                    guiGraphics,
                    rx + 1,
                    ry + 2,
                    2,
                    rh - 4,
                    1.0f,
                    ModernUiRenderer.withAlpha(barColor, hoverT)
                )
            }

            val baseTextColor = when {
                !item.enabled -> UiTheme.TEXT_DISABLED
                item.tone == KeyMenuTone.MODIFIER -> UiTheme.PURPLE_BRIGHT
                item.tone == KeyMenuTone.DANGER -> UiTheme.RED_BRIGHT
                else -> UiTheme.TEXT_SECONDARY
            }
            val hoverTextColor = when {
                !item.enabled -> UiTheme.TEXT_DISABLED
                item.tone == KeyMenuTone.MODIFIER -> UiTheme.PURPLE_TEXT
                item.tone == KeyMenuTone.DANGER -> UiTheme.RED_TEXT
                else -> UiTheme.TEXT_PRIMARY
            }
            val textColor = ModernUiRenderer.lerpColor(if (item.enabled) hoverT else 0f, baseTextColor, hoverTextColor)

            val pillW = item.badge?.let { max(16, (font.width(it) * badgeScale).roundToInt() + 10) }
            val badgeReserve = pillW?.let { it + 10 } ?: 0
            val maxLabelW = (w - padX * 2 - badgeReserve).coerceAtLeast(24)
            val clipped = RadialRenderUtils.ellipsize(font, item.label, maxLabelW)
            val textY = item.y + (item.height - font.lineHeight) / 2
            guiGraphics.drawString(font, clipped, x + padX, textY, textColor, false)

            if (item.badge != null && pillW != null) {
                val pillX = x + w - padX - pillW
                val pillY = item.y + (item.height - pillH) / 2
                val (pillFill, pillBorder, pillTxt) = when {
                    !item.enabled -> Triple(UiTheme.CARD_BG_SOFT, UiTheme.PANEL_BORDER_SUBTLE, UiTheme.TEXT_DISABLED)
                    item.tone == KeyMenuTone.MODIFIER -> Triple(UiTheme.PURPLE_FILL_SOFT, UiTheme.PURPLE_BORDER, UiTheme.PURPLE_TEXT)
                    item.tone == KeyMenuTone.DANGER -> Triple(UiTheme.RED_FILL_SOFT, UiTheme.RED_BORDER, UiTheme.RED_TEXT)
                    else -> Triple(UiTheme.CYAN_FILL_SOFT, UiTheme.CYAN_BORDER, UiTheme.CYAN_TEXT)
                }
                ModernUiRenderer.drawPillBadge(
                    guiGraphics = guiGraphics,
                    font = font,
                    text = item.badge,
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
        }

        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun resolveTabFilterAndLabel(tab: FilterTabRect): Pair<ModifierFilter, String>? {
        if (tab.isCustomPill) {
            val custom = keyboardState.customModifierKey?.takeUnless { it.isUnknown } ?: return null
            return ModifierFilter(KeyModifierType.NONE, custom) to custom.displayLabel
        }
        if (tab.modifier != KeyModifierType.NONE) {
            return ModifierFilter(tab.modifier, null) to Component.translatable(tab.modifier.translationKey).string
        }
        return null
    }

    private fun renderModifierTabTooltip(
        guiGraphics: GuiGraphics,
        tabLabel: String,
        modCount: Int,
        mouseX: Int,
        mouseY: Int
    ) {
        val lines = listOf(
            Component.literal(tabLabel).withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD),
            Component.translatable("easykeybind.manager.transfer.tooltip_tab_hint", tabLabel, modCount)
                .withStyle(ChatFormatting.GRAY)
        )
        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 450f)
        guiGraphics.renderComponentTooltip(font, lines, mouseX, mouseY)
        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun renderTransferTargetTooltip(
        guiGraphics: GuiGraphics,
        transfer: PendingModifierTransfer,
        targetFilter: ModifierFilter,
        targetLabel: String,
        mouseX: Int,
        mouseY: Int
    ) {
        val affectedCount = VirtualKeyboardState.planModifierBatchTransfer(
            sourceModifier = transfer.sourceFilter,
            targetModifier = targetFilter,
            swap = transfer.swap,
            allBindings = allBindings
        ).size
        val tooltipKey = if (transfer.swap) {
            "easykeybind.manager.transfer.tooltip_swap"
        } else {
            "easykeybind.manager.transfer.tooltip_move"
        }
        val titleColor = if (transfer.swap) ChatFormatting.GOLD else ChatFormatting.AQUA
        val lines = listOf(
            Component.translatable(tooltipKey, affectedCount, transfer.sourceLabel, targetLabel)
                .withStyle(titleColor, ChatFormatting.BOLD)
        )
        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 450f)
        guiGraphics.renderComponentTooltip(font, lines, mouseX, mouseY)
        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun renderKeyTooltip(
        guiGraphics: GuiGraphics,
        kr: KeyRect,
        cell: VirtualKeyCellState,
        mouseX: Int,
        mouseY: Int
    ) {
        val sortedBindings = cell.allBindingsForKeyAndModifier.sortedBy { it.isIgnored }
        val modBindings = cell.modifierUsedInBindings.sortedBy { Component.translatable(it.id).string.lowercase() }
        if (sortedBindings.isEmpty() && modBindings.isEmpty()) return

        val pad = 6
        val maxCardW = min(225, (width - 12).coerceAtLeast(120))
        val textScale = 0.76f
        val lineH = 9
        val headerScale = 0.85f

        val keyTitle = keyboardState.modifierFilter.formatWithKey(kr.info.displayTitle)
        val statusText: String
        val statusFill: Int
        val statusBorder: Int
        val statusTextColor: Int
        when (cell.status) {
            VirtualKeyStatus.CONFLICT -> {
                statusText = "${sortedBindings.size}"
                statusFill = UiTheme.RED_FILL_SOFT
                statusBorder = UiTheme.RED_BORDER
                statusTextColor = UiTheme.RED_TEXT
            }
            VirtualKeyStatus.IN_USE -> {
                statusText = "${sortedBindings.size}"
                statusFill = UiTheme.CYAN_FILL_SOFT
                statusBorder = UiTheme.CYAN_BORDER
                statusTextColor = UiTheme.CYAN_TEXT
            }
            VirtualKeyStatus.FREE -> {
                statusText = "MOD"
                statusFill = UiTheme.PURPLE_FILL_SOFT
                statusBorder = UiTheme.PURPLE_BORDER
                statusTextColor = UiTheme.PURPLE_TEXT
            }
        }

        val maxActionEntries = 10
        val maxModEntries = 6
        val shownBindings = sortedBindings.take(maxActionEntries)
        val hiddenBindings = (sortedBindings.size - shownBindings.size).coerceAtLeast(0)
        val shownMods = modBindings.take(maxModEntries)
        val hiddenMods = (modBindings.size - shownMods.size).coerceAtLeast(0)

        val ignoredTag = Component.translatable("easykeybind.tag.ignored").string
        val rowStrings = mutableListOf<Triple<String, Int, String?>>()
        for (b in shownBindings) {
            val actionName = Component.translatable(b.id).string
            val color = if (b.isIgnored) UiTheme.TEXT_MUTED else UiTheme.EMERALD_TEXT
            val suffix = if (b.isIgnored) " (${b.modDisplayName}) $ignoredTag" else " (${b.modDisplayName})"
            rowStrings += Triple("• $actionName", color, suffix)
        }
        if (hiddenBindings > 0) {
            rowStrings += Triple(
                Component.translatable("easykeybind.manager.tooltip.more", hiddenBindings).string,
                UiTheme.TEXT_DISABLED,
                null
            )
        }

        val modRowStrings = mutableListOf<Pair<String, String>>()
        for (b in shownMods) {
            val combo = b.formatCombo()
            val actionName = Component.translatable(b.id).string
            modRowStrings += ("• $combo" to " ($actionName)")
        }

        val badgeW = max(16, (font.width(statusText) * 0.66f).roundToInt() + 9)
        val titleNeededW = (font.width(keyTitle) * headerScale).roundToInt() + badgeW + pad * 2 + 8
        var maxRowW = titleNeededW
        for ((main, _, suf) in rowStrings) {
            val full = if (suf != null) "$main$suf" else main
            maxRowW = max(maxRowW, (font.width(full) * textScale).roundToInt() + pad * 2)
        }
        if (modBindings.isNotEmpty()) {
            val modHeader = Component.translatable("easykeybind.keyboard.used_as_modifier_in").string
            maxRowW = max(maxRowW, (font.width(modHeader) * textScale).roundToInt() + pad * 2)
            for ((combo, act) in modRowStrings) {
                maxRowW = max(maxRowW, (font.width("$combo$act") * textScale).roundToInt() + pad * 2)
            }
        }
        val cardW = maxRowW.coerceIn(min(130, maxCardW), maxCardW)

        var contentH = pad + 11 + 4 // header + gap + divider
        if (rowStrings.isNotEmpty()) {
            contentH += rowStrings.size * lineH + 2
        }
        if (modBindings.isNotEmpty()) {
            if (rowStrings.isNotEmpty()) contentH += 3
            contentH += lineH // mod section header
            contentH += modRowStrings.size * lineH
            if (hiddenMods > 0) contentH += lineH
        }
        val cardH = contentH + pad - 1

        var cx = mouseX + 12
        var cy = mouseY + 12
        if (cx + cardW > width - 6) cx = mouseX - cardW - 10
        if (cy + cardH > height - 6) cy = mouseY - cardH - 10
        cx = cx.coerceIn(6, (width - cardW - 6).coerceAtLeast(6))
        cy = cy.coerceIn(6, (height - cardH - 6).coerceAtLeast(6))

        val cardBorder = when (cell.status) {
            VirtualKeyStatus.CONFLICT -> UiTheme.RED_BORDER
            VirtualKeyStatus.IN_USE -> UiTheme.CYAN_BORDER
            VirtualKeyStatus.FREE -> UiTheme.PURPLE_BORDER
        }

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 450f)

        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = cx,
            y = cy,
            w = cardW,
            h = cardH,
            radius = UiTheme.RADIUS_PANEL,
            fillColor = UiTheme.PANEL_BG_POPUP,
            borderColor = cardBorder,
            shadowSpread = 7f,
            shadowAlpha = 0.36f,
            topHighlight = true
        )

        val clippedTitle = RadialRenderUtils.ellipsize(
            font,
            keyTitle,
            ((cardW - pad * 2 - badgeW - 6) / headerScale).toInt().coerceAtLeast(16)
        )
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate((cx + pad).toFloat(), (cy + pad).toFloat(), 0f)
        guiGraphics.pose().scale(headerScale, headerScale, 1f)
        guiGraphics.drawString(font, clippedTitle, 0, 0, UiTheme.TEXT_PRIMARY, false)
        guiGraphics.pose().popPose()

        val badgeX = cx + cardW - pad - badgeW
        val badgeY = cy + pad - 1
        ModernUiRenderer.drawPillBadge(
            guiGraphics = guiGraphics,
            font = font,
            text = statusText,
            x = badgeX,
            y = badgeY,
            w = badgeW,
            h = 10,
            bgColor = statusFill,
            borderColor = statusBorder,
            textColor = statusTextColor,
            scale = 0.66f
        )

        var ry = cy + pad + 11
        ModernUiRenderer.drawDivider(guiGraphics, cx + pad, ry, cardW - pad * 2)
        ry += 4

        val maxUnscaledRowW = ((cardW - pad * 2) / textScale).toInt().coerceAtLeast(20)
        for ((main, mainColor, suf) in rowStrings) {
            if (suf == null) {
                val clipped = RadialRenderUtils.ellipsize(font, main, maxUnscaledRowW)
                guiGraphics.pose().pushPose()
                guiGraphics.pose().translate((cx + pad).toFloat(), ry.toFloat(), 0f)
                guiGraphics.pose().scale(textScale, textScale, 1f)
                guiGraphics.drawString(font, clipped, 0, 0, mainColor, false)
                guiGraphics.pose().popPose()
            } else {
                val mainW = font.width(main)
                val full = "$main$suf"
                if (font.width(full) <= maxUnscaledRowW) {
                    guiGraphics.pose().pushPose()
                    guiGraphics.pose().translate((cx + pad).toFloat(), ry.toFloat(), 0f)
                    guiGraphics.pose().scale(textScale, textScale, 1f)
                    guiGraphics.drawString(font, main, 0, 0, mainColor, false)
                    guiGraphics.drawString(font, suf, mainW, 0, 0xFF64748B.toInt(), false)
                    guiGraphics.pose().popPose()
                } else {
                    val clipped = RadialRenderUtils.ellipsize(font, full, maxUnscaledRowW)
                    guiGraphics.pose().pushPose()
                    guiGraphics.pose().translate((cx + pad).toFloat(), ry.toFloat(), 0f)
                    guiGraphics.pose().scale(textScale, textScale, 1f)
                    guiGraphics.drawString(font, clipped, 0, 0, mainColor, false)
                    guiGraphics.pose().popPose()
                }
            }
            ry += lineH
        }

        if (modBindings.isNotEmpty()) {
            if (rowStrings.isNotEmpty()) ry += 3
            val modHeader = RadialRenderUtils.ellipsize(
                font,
                Component.translatable("easykeybind.keyboard.used_as_modifier_in").string,
                maxUnscaledRowW
            )
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate((cx + pad).toFloat(), ry.toFloat(), 0f)
            guiGraphics.pose().scale(textScale, textScale, 1f)
            guiGraphics.drawString(font, modHeader, 0, 0, 0xFFD8B4FE.toInt(), false)
            guiGraphics.pose().popPose()
            ry += lineH

            for ((combo, act) in modRowStrings) {
                val full = "$combo$act"
                guiGraphics.pose().pushPose()
                guiGraphics.pose().translate((cx + pad).toFloat(), ry.toFloat(), 0f)
                guiGraphics.pose().scale(textScale, textScale, 1f)
                if (font.width(full) <= maxUnscaledRowW) {
                    guiGraphics.drawString(font, combo, 0, 0, 0xFFE9D5FF.toInt(), false)
                    guiGraphics.drawString(font, act, font.width(combo), 0, 0xFF94A3B8.toInt(), false)
                } else {
                    guiGraphics.drawString(font, RadialRenderUtils.ellipsize(font, full, maxUnscaledRowW), 0, 0, 0xFFE9D5FF.toInt(), false)
                }
                guiGraphics.pose().popPose()
                ry += lineH
            }
            if (hiddenMods > 0) {
                val moreText = Component.translatable("easykeybind.manager.tooltip.more", hiddenMods).string
                guiGraphics.pose().pushPose()
                guiGraphics.pose().translate((cx + pad).toFloat(), ry.toFloat(), 0f)
                guiGraphics.pose().scale(textScale, textScale, 1f)
                guiGraphics.drawString(font, moreText, 0, 0, 0xFF64748B.toInt(), false)
                guiGraphics.pose().popPose()
            }
        }

        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun renderSoloDeferTooltip(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        val title = Component.translatable("easykeybind.manager.chord_solo_defer_badge")
            .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD)
        val desc = Component.translatable("easykeybind.manager.chord_solo_defer_tooltip")
            .withStyle(ChatFormatting.GRAY)
        val maxTooltipW = min(230, (width - 20).coerceAtLeast(110))
        val lines = font.split(title, maxTooltipW) + font.split(desc, maxTooltipW)
        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 450f)
        guiGraphics.renderTooltip(font, lines, mouseX, mouseY)
        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun renderGlobalResetTooltip(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        val armed = isResetConfirmArmed()
        val lines = listOf(
            Component.translatable(
                if (armed) "easykeybind.manager.btn.reset_confirm" else "easykeybind.manager.btn.reset_global"
            ).withStyle(if (armed) ChatFormatting.RED else ChatFormatting.GOLD, ChatFormatting.BOLD),
            Component.translatable(
                if (armed) "easykeybind.manager.reset_confirm.tooltip" else "easykeybind.manager.reset_global.tooltip"
            ).withStyle(if (armed) ChatFormatting.YELLOW else ChatFormatting.GRAY)
        )
        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 450f)
        guiGraphics.renderComponentTooltip(font, lines, mouseX, mouseY)
        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun renderFreeLookTooltip(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        val enabled = bridge.isCombatScrollMode()
        val titleKey = if (enabled) "easykeybind.manager.combat_on" else "easykeybind.manager.combat_off"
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

    private fun renderPresetsTooltip(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        val title = Component.translatable("easykeybind.manager.btn.presets")
            .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)
        val desc = Component.translatable("easykeybind.manager.presets.tooltip")
            .withStyle(ChatFormatting.GRAY)
        val maxTooltipW = min(230, (width - 20).coerceAtLeast(110))
        val lines = font.split(title, maxTooltipW) + font.split(desc, maxTooltipW)
        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 450f)
        guiGraphics.renderTooltip(font, lines, mouseX, mouseY)
        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun renderThemesTooltip(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        val title = Component.translatable("easykeybind.manager.btn.themes")
            .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)
        val desc = Component.translatable("easykeybind.manager.themes.tooltip")
            .withStyle(ChatFormatting.GRAY)
        val maxTooltipW = min(230, (width - 20).coerceAtLeast(110))
        val lines = font.split(title, maxTooltipW) + font.split(desc, maxTooltipW)
        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 450f)
        guiGraphics.renderTooltip(font, lines, mouseX, mouseY)
        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }

    private fun renderPresetsModal(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        presetClickRegions.clear()

        val mx = presetModalX
        val my = presetModalY
        val mw = presetModalW
        val mh = presetModalH
        val pad = 12

        fun registerPresetClick(x: Int, y: Int, w: Int, h: Int, onClick: () -> Unit) {
            presetClickRegions += ClickRegion(x, y, w, h, onClick)
        }

        fun registerPresetScrollClick(x: Int, y: Int, w: Int, h: Int, onClick: () -> Unit) {
            val top = max(y, presetListViewTop)
            val bottom = min(y + h, presetListViewBottom)
            if (bottom > top) {
                presetClickRegions += ClickRegion(x, top, w, bottom - top, onClick)
            }
        }

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 420f)

        // Modal scrim + floating dark-glass dialog
        guiGraphics.fill(0, 0, width, height, UiTheme.MODAL_SCRIM)
        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = mx,
            y = my,
            w = mw,
            h = mh,
            radius = UiTheme.RADIUS_PANEL,
            fillColor = UiTheme.PANEL_BG_POPUP,
            borderColor = UiTheme.CYAN_BORDER,
            shadowSpread = 10f,
            shadowAlpha = 0.44f,
            topHighlight = true
        )

        // Header + close button
        val closeSize = 14
        val closeX = mx + mw - pad - closeSize
        val closeY = my + 8
        val closeHover = mouseX in closeX..(closeX + closeSize) && mouseY in closeY..(closeY + closeSize)
        val closeT = hoverAnimator.step("preset_close", closeHover, lastDt)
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
            scale = 0.90f
        )
        ModernUiRenderer.drawVectorCross(
            guiGraphics = guiGraphics,
            cx = closeX + closeSize * 0.5f,
            cy = closeY + closeSize * 0.5f,
            size = 5.5f,
            thickness = 1.4f,
            color = ModernUiRenderer.lerpColor(closeT, UiTheme.TEXT_SECONDARY, UiTheme.TEXT_PRIMARY)
        )
        registerPresetClick(closeX, closeY, closeSize, closeSize) {
            closePresetsModal()
        }

        val titleComp = Component.translatable("easykeybind.manager.presets.title").withStyle(ChatFormatting.BOLD)
        guiGraphics.drawString(
            font,
            RadialRenderUtils.ellipsize(font, titleComp.string, mw - pad * 2 - closeSize - 8),
            mx + pad,
            my + 10,
            UiTheme.TEXT_PRIMARY,
            false
        )

        ModernUiRenderer.drawDivider(guiGraphics, mx + pad, my + 25, mw - pad * 2)

        // Rounded backing container for borderless presetNameBox + Save button
        if (presetFrameW > 0) {
            val boxFocused = presetNameBox?.isFocused == true
            val boxHover = mouseX in presetFrameX..(presetFrameX + presetFrameW) &&
                mouseY in presetFrameY..(presetFrameY + presetFrameH)
            val boxBorder = when {
                boxFocused -> UiTheme.INPUT_BORDER_FOCUS
                boxHover -> UiTheme.CARD_BORDER_HOVER
                else -> UiTheme.INPUT_BORDER
            }
            ModernUiRenderer.drawRoundedRect(
                guiGraphics,
                presetFrameX,
                presetFrameY,
                presetFrameW,
                presetFrameH,
                UiTheme.RADIUS_BUTTON,
                UiTheme.INPUT_BG
            )
            ModernUiRenderer.drawRoundedOutline(
                guiGraphics,
                presetFrameX,
                presetFrameY,
                presetFrameW,
                presetFrameH,
                UiTheme.RADIUS_BUTTON,
                1.0f,
                boxBorder
            )
        }

        val saveBtnW = 54
        val saveBtnH = 16
        val saveBtnX = mx + mw - pad - saveBtnW
        val saveBtnY = my + 31
        val saveHover = mouseX in saveBtnX..(saveBtnX + saveBtnW) && mouseY in saveBtnY..(saveBtnY + saveBtnH)
        val saveT = hoverAnimator.step("preset_save", saveHover, lastDt)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = saveBtnX,
            y = saveBtnY,
            w = saveBtnW,
            h = saveBtnH,
            radius = UiTheme.RADIUS_BUTTON,
            label = Component.translatable("easykeybind.manager.presets.save").string,
            hoverT = saveT,
            fillNormal = UiTheme.CYAN_FILL_SOFT,
            fillHover = UiTheme.CYAN_FILL_HOVER,
            borderNormal = UiTheme.CYAN_BORDER,
            borderHover = UiTheme.CYAN_ACCENT,
            textNormal = UiTheme.CYAN_TEXT,
            textHover = UiTheme.TEXT_PRIMARY,
            scale = 0.78f
        )
        registerPresetClick(saveBtnX, saveBtnY, saveBtnW, saveBtnH) {
            val rawName = presetNameBox?.value?.trim().orEmpty()
            val savedName = bridge.saveCurrentPreset(rawName)
            presetNameBox?.value = ""
            presetSavedNames = bridge.listSavedPresets()
            presetStatusText = Component.translatable("easykeybind.manager.presets.status_saved", savedName).string
            presetStatusColor = UiTheme.EMERALD_BRIGHT
        }

        // Flush backdrop/card before rendering EditBox so it sits cleanly at Z = 420f
        guiGraphics.flush()
        presetNameBox?.render(guiGraphics, mouseX, mouseY, partialTick)

        // Clipboard export / import row
        val clipY = my + 51
        val clipH = 15
        val clipGap = 6
        val clipW = ((mw - pad * 2 - clipGap) / 2).coerceAtLeast(60)
        val copyX = mx + pad
        val importX = copyX + clipW + clipGap

        val copyHover = mouseX in copyX..(copyX + clipW) && mouseY in clipY..(clipY + clipH)
        val copyT = hoverAnimator.step("preset_copy", copyHover, lastDt)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = copyX,
            y = clipY,
            w = clipW,
            h = clipH,
            radius = UiTheme.RADIUS_BUTTON,
            label = Component.translatable("easykeybind.manager.presets.copy_json").string,
            hoverT = copyT,
            fillNormal = UiTheme.CARD_BG_SOFT,
            fillHover = UiTheme.CYAN_FILL_SOFT,
            borderNormal = UiTheme.PANEL_BORDER,
            borderHover = UiTheme.CYAN_BORDER,
            textNormal = UiTheme.CYAN_TEXT,
            textHover = UiTheme.TEXT_PRIMARY,
            scale = 0.74f
        )
        registerPresetClick(copyX, clipY, clipW, clipH) {
            val exportName = presetNameBox?.value?.trim().orEmpty().ifBlank { "Exported Preset" }
            val json = bridge.exportCurrentPresetJson(exportName)
            Minecraft.getInstance().keyboardHandler.clipboard = json
            presetStatusText = Component.translatable("easykeybind.manager.presets.status_copied").string
            presetStatusColor = UiTheme.CYAN_TEXT
        }

        val importHover = mouseX in importX..(importX + clipW) && mouseY in clipY..(clipY + clipH)
        val importT = hoverAnimator.step("preset_import", importHover, lastDt)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = importX,
            y = clipY,
            w = clipW,
            h = clipH,
            radius = UiTheme.RADIUS_BUTTON,
            label = Component.translatable("easykeybind.manager.presets.import_json").string,
            hoverT = importT,
            fillNormal = UiTheme.PURPLE_FILL_SOFT,
            fillHover = UiTheme.PURPLE_FILL_HOVER,
            borderNormal = UiTheme.PURPLE_BORDER,
            borderHover = UiTheme.PURPLE_BRIGHT,
            textNormal = UiTheme.PURPLE_TEXT,
            textHover = UiTheme.TEXT_PRIMARY,
            scale = 0.74f
        )
        registerPresetClick(importX, clipY, clipW, clipH) {
            val clip = Minecraft.getInstance().keyboardHandler.clipboard
            val importedCount = bridge.importPresetFromJson(clip)
            if (importedCount != null) {
                refreshData()
                presetStatusText = Component.translatable("easykeybind.manager.presets.status_imported", importedCount).string
                presetStatusColor = UiTheme.EMERALD_BRIGHT
            } else {
                presetStatusText = Component.translatable("easykeybind.manager.presets.status_invalid_json").string
                presetStatusColor = UiTheme.RED_BRIGHT
            }
        }

        // Auto-Group Same Mod + Default Key toggle
        val autoGroupX = mx + pad
        val autoGroupY = my + 70
        val autoGroupW = mw - pad * 2
        val autoGroupH = 18
        val autoGroupOn = bridge.isAutoGroupSameModDefaultKey()
        val autoGroupHover = mouseX in autoGroupX..(autoGroupX + autoGroupW) &&
            mouseY in autoGroupY..(autoGroupY + autoGroupH)
        val autoGroupT = hoverAnimator.step("preset_auto_group", autoGroupHover, lastDt)
        val autoGroupLabel = Component.translatable(
            if (autoGroupOn) "easykeybind.manager.auto_group.on" else "easykeybind.manager.auto_group.off"
        ).string
        val agFill = ModernUiRenderer.lerpColor(autoGroupT, UiTheme.CARD_BG_SOFT, UiTheme.CARD_BG_HOVER)
        val agBorder = if (autoGroupOn) UiTheme.PURPLE_BORDER else ModernUiRenderer.lerpColor(autoGroupT, UiTheme.PANEL_BORDER, UiTheme.CARD_BORDER_HOVER)
        ModernUiRenderer.drawRoundedBox(
            guiGraphics = guiGraphics,
            x = autoGroupX.toFloat(),
            y = autoGroupY.toFloat(),
            w = autoGroupW.toFloat(),
            h = autoGroupH.toFloat(),
            radius = UiTheme.RADIUS_BUTTON,
            fillColor = agFill,
            borderThickness = 1.0f,
            borderColor = agBorder
        )
        val agSwitchW = 24
        val agSwitchH = 12
        val agSwitchX = autoGroupX + autoGroupW - agSwitchW - 5
        val agSwitchY = autoGroupY + (autoGroupH - agSwitchH) / 2
        val agSwitchAnimT = switchAnimator.step("preset_auto_group_sw", autoGroupOn, lastDt)
        val clippedAg = RadialRenderUtils.ellipsize(font, autoGroupLabel, ((agSwitchX - autoGroupX - 12) / 0.74f).toInt().coerceAtLeast(24))
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate((autoGroupX + 7).toFloat(), (autoGroupY + (autoGroupH - 6) / 2).toFloat(), 0f)
        guiGraphics.pose().scale(0.74f, 0.74f, 1f)
        guiGraphics.drawString(font, clippedAg, 0, 0, if (autoGroupOn) UiTheme.PURPLE_TEXT else UiTheme.TEXT_SECONDARY, false)
        guiGraphics.pose().popPose()
        ModernUiRenderer.drawModernSwitch(
            guiGraphics = guiGraphics,
            x = agSwitchX,
            y = agSwitchY,
            width = agSwitchW,
            height = agSwitchH,
            enabled = autoGroupOn,
            animT = agSwitchAnimT,
            hoverT = autoGroupT,
            onColor = UiTheme.PURPLE_BRIGHT
        )
        registerPresetClick(autoGroupX, autoGroupY, autoGroupW, autoGroupH) {
            bridge.toggleAutoGroupSameModDefaultKey()
        }

        // Pinned Recommended Preset card
        val recX = mx + pad
        val recY = my + 92
        val recW = mw - pad * 2
        val recH = 34
        ModernUiRenderer.drawRoundedRect(guiGraphics, recX, recY, recW, recH, UiTheme.RADIUS_CARD, UiTheme.TEAL_FILL_SOFT)
        ModernUiRenderer.drawRoundedOutline(guiGraphics, recX, recY, recW, recH, UiTheme.RADIUS_CARD, 1.0f, UiTheme.TEAL_BORDER)

        val applyW = 54
        val applyH = 16
        val applyX = recX + recW - applyW - 6
        val applyY = recY + (recH - applyH) / 2
        val applyHover = mouseX in applyX..(applyX + applyW) && mouseY in applyY..(applyY + applyH)
        val applyT = hoverAnimator.step("preset_apply", applyHover, lastDt)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = applyX,
            y = applyY,
            w = applyW,
            h = applyH,
            radius = UiTheme.RADIUS_BUTTON,
            label = Component.translatable("easykeybind.manager.presets.apply").string,
            hoverT = applyT,
            fillNormal = UiTheme.TEAL_FILL_SOFT,
            fillHover = UiTheme.TEAL_FILL_HOVER,
            borderNormal = UiTheme.TEAL_BORDER,
            borderHover = UiTheme.TEAL_ACCENT,
            textNormal = UiTheme.TEAL_TEXT,
            textHover = UiTheme.TEXT_PRIMARY,
            scale = 0.76f
        )
        registerPresetClick(applyX, applyY, applyW, applyH) {
            val applied = bridge.applyRecommendedPreset()
            refreshData()
            presetStatusText = Component.translatable("easykeybind.manager.presets.status_recommended", applied).string
            presetStatusColor = UiTheme.EMERALD_BRIGHT
        }

        val recTextMaxW = (applyX - recX - 12).coerceAtLeast(60)
        val recTitle = RadialRenderUtils.ellipsize(
            font,
            Component.translatable("easykeybind.manager.presets.recommended_title").string,
            recTextMaxW
        )
        guiGraphics.drawString(font, recTitle, recX + 7, recY + 5, UiTheme.TEAL_TEXT, false)

        val recDesc = RadialRenderUtils.ellipsize(
            font,
            Component.translatable("easykeybind.manager.presets.recommended_desc").string,
            (recTextMaxW / 0.72f).toInt()
        )
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate((recX + 7).toFloat(), (recY + 17).toFloat(), 0f)
        guiGraphics.pose().scale(0.72f, 0.72f, 1f)
        guiGraphics.drawString(font, recDesc, 0, 0, UiTheme.TEXT_SECONDARY, false)
        guiGraphics.pose().popPose()

        // Scrollable Saved Presets list
        presetListViewTop = recY + recH + 6
        presetListViewBottom = my + mh - 32
        val fullListW = mw - pad * 2
        if (presetListViewBottom > presetListViewTop + 12) {
            val rowH = 22
            val rowGap = 4
            val viewH = presetListViewBottom - presetListViewTop
            if (presetSavedNames.isNotEmpty()) {
                val contentH = presetSavedNames.size * (rowH + rowGap) - rowGap
                presetListScroll.setMaxScroll(contentH - viewH)
            } else {
                presetListScroll.setMaxScroll(0)
                presetListScroll.jumpTo(0f)
            }
            val hasPresetScroll = presetListScroll.maxScroll > 0
            val listW = if (hasPresetScroll) fullListW - 7 else fullListW

            guiGraphics.flush()
            guiGraphics.enableScissor(mx + pad, presetListViewTop, mx + pad + listW, presetListViewBottom)
            if (presetSavedNames.isEmpty()) {
                val emptyText = Component.translatable("easykeybind.manager.presets.empty").string
                val lines = font.split(Component.literal(emptyText), (listW / 0.80f).toInt().coerceAtLeast(80))
                var ty = presetListViewTop + 10
                for (line in lines) {
                    guiGraphics.pose().pushPose()
                    guiGraphics.pose().translate((mx + pad + 4).toFloat(), ty.toFloat(), 0f)
                    guiGraphics.pose().scale(0.80f, 0.80f, 1f)
                    guiGraphics.drawString(font, line, 0, 0, UiTheme.TEXT_MUTED, false)
                    guiGraphics.pose().popPose()
                    ty += 10
                }
            } else {
                var ry = presetListViewTop - presetListScroll.intOffset
                for (presetName in presetSavedNames) {
                    if (ry + rowH >= presetListViewTop && ry <= presetListViewBottom) {
                        val rowX = mx + pad
                        ModernUiRenderer.drawRoundedRect(
                            guiGraphics,
                            rowX,
                            ry,
                            listW,
                            rowH,
                            UiTheme.RADIUS_CARD,
                            UiTheme.CARD_BG_SOFT
                        )
                        ModernUiRenderer.drawRoundedOutline(
                            guiGraphics,
                            rowX,
                            ry,
                            listW,
                            rowH,
                            UiTheme.RADIUS_CARD,
                            1.0f,
                            UiTheme.PANEL_BORDER_SUBTLE
                        )

                        val delW = 46
                        val loadW = 42
                        val btnH = 14
                        val btnY = ry + (rowH - btnH) / 2
                        val delX = rowX + listW - delW - 4
                        val loadX = delX - loadW - 4

                        val nameMaxW = (loadX - rowX - 10).coerceAtLeast(40)
                        val clippedName = RadialRenderUtils.ellipsize(font, presetName, nameMaxW)
                        guiGraphics.drawString(
                            font,
                            clippedName,
                            rowX + 6,
                            ry + (rowH - font.lineHeight) / 2,
                            UiTheme.TEXT_PRIMARY,
                            false
                        )

                        val loadHover = mouseX in loadX..(loadX + loadW) &&
                            mouseY in btnY..(btnY + btnH) &&
                            mouseY in presetListViewTop..presetListViewBottom
                        val loadT = hoverAnimator.step("preset_load_$presetName", loadHover, lastDt)
                        ModernUiRenderer.drawModernButton(
                            guiGraphics = guiGraphics,
                            font = font,
                            x = loadX,
                            y = btnY,
                            w = loadW,
                            h = btnH,
                            radius = UiTheme.RADIUS_BUTTON,
                            label = Component.translatable("easykeybind.manager.presets.load").string,
                            hoverT = loadT,
                            fillNormal = UiTheme.CARD_BG_SOFT,
                            fillHover = UiTheme.CYAN_FILL_SOFT,
                            borderNormal = UiTheme.PANEL_BORDER,
                            borderHover = UiTheme.CYAN_BORDER,
                            textNormal = UiTheme.CYAN_TEXT,
                            textHover = UiTheme.TEXT_PRIMARY,
                            scale = 0.72f
                        )
                        registerPresetScrollClick(loadX, btnY, loadW, btnH) {
                            val loaded = bridge.loadSavedPreset(presetName)
                            if (loaded != null) {
                                refreshData()
                                presetStatusText = Component.translatable("easykeybind.manager.presets.status_loaded", presetName, loaded).string
                                presetStatusColor = UiTheme.EMERALD_BRIGHT
                            } else {
                                presetStatusText = Component.translatable("easykeybind.manager.presets.status_invalid_json").string
                                presetStatusColor = UiTheme.RED_BRIGHT
                            }
                        }

                        val delHover = mouseX in delX..(delX + delW) &&
                            mouseY in btnY..(btnY + btnH) &&
                            mouseY in presetListViewTop..presetListViewBottom
                        val delT = hoverAnimator.step("preset_del_$presetName", delHover, lastDt)
                        ModernUiRenderer.drawModernButton(
                            guiGraphics = guiGraphics,
                            font = font,
                            x = delX,
                            y = btnY,
                            w = delW,
                            h = btnH,
                            radius = UiTheme.RADIUS_BUTTON,
                            label = Component.translatable("easykeybind.manager.presets.delete").string,
                            hoverT = delT,
                            fillNormal = UiTheme.RED_FILL_SOFT,
                            fillHover = UiTheme.RED_FILL_HOVER,
                            borderNormal = UiTheme.RED_BORDER,
                            borderHover = UiTheme.RED_BRIGHT,
                            textNormal = UiTheme.RED_TEXT,
                            textHover = UiTheme.TEXT_PRIMARY,
                            scale = 0.72f
                        )
                        registerPresetScrollClick(delX, btnY, delW, btnH) {
                            if (bridge.deleteSavedPreset(presetName)) {
                                presetSavedNames = bridge.listSavedPresets()
                                presetStatusText = Component.translatable("easykeybind.manager.presets.status_deleted", presetName).string
                                presetStatusColor = UiTheme.GOLD_TEXT
                            }
                        }
                    }
                    ry += rowH + rowGap
                }
            }
            guiGraphics.flush()
            guiGraphics.disableScissor()

            if (hasPresetScroll) {
                presetScrollbarTrackX = mx + mw - pad - 3
                presetScrollbarTrackY = presetListViewTop + 1
                presetScrollbarTrackH = (viewH - 2).coerceAtLeast(16)
                val scrollHover = presetScrollbarDragging || (
                    mouseX in (presetScrollbarTrackX - 3)..(presetScrollbarTrackX + 6) &&
                        mouseY in presetScrollbarTrackY..(presetScrollbarTrackY + presetScrollbarTrackH)
                    )
                val contentH = presetSavedNames.size * (rowH + rowGap) - rowGap
                val ratio = viewH.toFloat() / contentH.toFloat().coerceAtLeast(1f)
                val (thumbY, thumbH) = ModernUiRenderer.drawModernScrollbar(
                    guiGraphics = guiGraphics,
                    x = presetScrollbarTrackX,
                    y = presetScrollbarTrackY,
                    h = presetScrollbarTrackH,
                    scrollOffset = presetListScroll.intOffset,
                    maxScroll = presetListScroll.maxScroll,
                    contentRatio = ratio,
                    active = scrollHover
                )
                presetScrollbarThumbY = thumbY
                presetScrollbarThumbH = thumbH
            }
        }

        // Footer: status message (left) + Open Presets Folder button (right)
        val openFolderLabel = Component.translatable("easykeybind.manager.presets.open_folder").string
        val openFolderScale = 0.72f
        val openFolderW = ((font.width(openFolderLabel) * openFolderScale).roundToInt() + 14)
            .coerceIn(72, ((mw - pad * 2) * 0.6f).roundToInt().coerceAtLeast(72))
        val openFolderH = 15
        val openFolderX = mx + mw - pad - openFolderW
        val openFolderY = my + mh - 23
        val openFolderHover = mouseX in openFolderX..(openFolderX + openFolderW) &&
            mouseY in openFolderY..(openFolderY + openFolderH)
        val openFolderT = hoverAnimator.step("preset_open_folder", openFolderHover, lastDt)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = openFolderX,
            y = openFolderY,
            w = openFolderW,
            h = openFolderH,
            radius = UiTheme.RADIUS_BUTTON,
            label = openFolderLabel,
            hoverT = openFolderT,
            fillNormal = UiTheme.CARD_BG_SOFT,
            fillHover = UiTheme.CYAN_FILL_SOFT,
            borderNormal = UiTheme.PANEL_BORDER,
            borderHover = UiTheme.CYAN_BORDER,
            textNormal = UiTheme.TEXT_SECONDARY,
            textHover = UiTheme.CYAN_TEXT,
            scale = openFolderScale
        )
        registerPresetClick(openFolderX, openFolderY, openFolderW, openFolderH) {
            val dirFile = File(bridge.getPresetsDirectoryPath())
            if (!dirFile.exists()) {
                dirFile.mkdirs()
            }
            Util.getPlatform().openFile(dirFile)
        }

        val statusMaxScreenW = (openFolderX - (mx + pad) - 8).coerceAtLeast(36)
        presetStatusText?.let { status ->
            val clippedStatus = RadialRenderUtils.ellipsize(font, status, (statusMaxScreenW / 0.74f).toInt())
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate((mx + pad).toFloat(), (openFolderY + 4).toFloat(), 0f)
            guiGraphics.pose().scale(0.74f, 0.74f, 1f)
            guiGraphics.drawString(font, clippedStatus, 0, 0, presetStatusColor, false)
            guiGraphics.pose().popPose()
        }

        guiGraphics.flush()
        guiGraphics.pose().popPose()

        if (autoGroupHover) {
            val title = Component.translatable(
                if (autoGroupOn) "easykeybind.manager.auto_group.on" else "easykeybind.manager.auto_group.off"
            ).withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD)
            val desc = Component.translatable("easykeybind.manager.auto_group.tooltip")
                .withStyle(ChatFormatting.GRAY)
            val maxTooltipW = min(260, (width - 20).coerceAtLeast(120))
            val tooltipLines = font.split(title, maxTooltipW) + font.split(desc, maxTooltipW)
            guiGraphics.flush()
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate(0f, 0f, 450f)
            guiGraphics.renderTooltip(font, tooltipLines, mouseX, mouseY)
            guiGraphics.flush()
            guiGraphics.pose().popPose()
        } else if (openFolderHover) {
            val title = Component.translatable("easykeybind.manager.presets.open_folder")
                .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)
            val pathDesc = Component.literal(bridge.getPresetsDirectoryPath())
                .withStyle(ChatFormatting.GRAY)
            val maxTooltipW = min(280, (width - 20).coerceAtLeast(120))
            val tooltipLines = font.split(title, maxTooltipW) + font.split(pathDesc, maxTooltipW)
            guiGraphics.flush()
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate(0f, 0f, 450f)
            guiGraphics.renderTooltip(font, tooltipLines, mouseX, mouseY)
            guiGraphics.flush()
            guiGraphics.pose().popPose()
        }
    }

    private fun formatSmartRuleSummary(rule: SmartRuleCondition?): String {
        if (rule == null || rule.isEmpty) {
            return Component.translatable("easykeybind.manager.smart_rule.default").string
        }
        val groupCount = rule.groups.count { !it.isEmpty }
        val condCount = rule.totalConditionCount
        return Component.translatable("easykeybind.manager.smart_rule.summary", groupCount, condCount).string
    }

    private fun updateInspectorScrollFromMouse(mouseY: Double) {
        if (inspectorScroll.maxScroll <= 0) return
        val travel = (inspScrollbarTrackH - inspScrollbarThumbH).coerceAtLeast(1)
        val relative = (mouseY - inspScrollbarTrackY - inspScrollbarDragGrabOffset).coerceIn(0.0, travel.toDouble())
        val target = ((relative / travel.toDouble()) * inspectorScroll.maxScroll).toFloat()
        inspectorScroll.jumpTo(target)
    }

    private fun updatePresetScrollFromMouse(mouseY: Double) {
        if (presetListScroll.maxScroll <= 0) return
        val travel = (presetScrollbarTrackH - presetScrollbarThumbH).coerceAtLeast(1)
        val relative = (mouseY - presetScrollbarTrackY - presetScrollbarDragGrabOffset).coerceIn(0.0, travel.toDouble())
        val target = ((relative / travel.toDouble()) * presetListScroll.maxScroll).toFloat()
        presetListScroll.jumpTo(target)
    }

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        val activeThemeModal = themeOverlay
        if (activeThemeModal != null) {
            return activeThemeModal.mouseClicked(mouseX, mouseY, button)
        }
        if (isPresetsModalOpen) {
            val insideModal = mouseX >= presetModalX && mouseX <= presetModalX + presetModalW &&
                mouseY >= presetModalY && mouseY <= presetModalY + presetModalH
            if (!insideModal) {
                closePresetsModal()
                return true
            }
            if (button == 0) {
                if (presetListScroll.maxScroll > 0 &&
                    mouseX >= presetScrollbarTrackX - 4 && mouseX <= presetScrollbarTrackX + 7 &&
                    mouseY >= presetScrollbarTrackY && mouseY <= presetScrollbarTrackY + presetScrollbarTrackH
                ) {
                    presetScrollbarDragging = true
                    presetScrollbarDragGrabOffset = if (mouseY >= presetScrollbarThumbY && mouseY <= presetScrollbarThumbY + presetScrollbarThumbH) {
                        (mouseY - presetScrollbarThumbY).toInt()
                    } else {
                        presetScrollbarThumbH / 2
                    }
                    updatePresetScrollFromMouse(mouseY)
                    return true
                }
                for (region in presetClickRegions) {
                    if (region.contains(mouseX, mouseY)) {
                        region.onClick()
                        return true
                    }
                }
                if (presetFrameW > 0 &&
                    mouseX >= presetFrameX && mouseX <= presetFrameX + presetFrameW &&
                    mouseY >= presetFrameY && mouseY <= presetFrameY + presetFrameH
                ) {
                    presetNameBox?.let { pBox ->
                        pBox.isFocused = true
                        this.focused = pBox
                        pBox.mouseClicked(mouseX, mouseY, button)
                    }
                    return true
                }
                super.mouseClicked(mouseX, mouseY, button)
            }
            return true
        }

        // Direct "Set Key" Input Capture mode intercepts mouse clicks (except [Cancel])
        val activeCaptureId = capturingBindingId
        if (activeCaptureId != null) {
            if (button == 0 && captureCancelBtnRect?.contains(mouseX, mouseY) == true) {
                cancelKeyCapture()
                return true
            }
            val mouseKey = bridge.resolveMouseKey(button)
            if (!mouseKey.isUnknown) {
                val firstMod = captureHeldFirstStdMod
                val firstCustom = captureHeldFirstKey
                val stdMod = firstMod ?: KeyModifierType.NONE
                val customMod = if (firstMod != null) null else firstCustom
                bridge.rebind(activeCaptureId, mouseKey, stdMod, customMod)
                finishKeyCapture(activeCaptureId, mouseKey, stdMod, customMod)
            }
            return true
        }

        val menu = keyContextMenu
        if (menu != null) {
            if (button == 0) {
                val hit = menu.hitTest(mouseX, mouseY)
                if (hit != null) {
                    executeKeyContextAction(menu, hit.action)
                    keyContextMenu = null
                    return true
                }
            }
            if (menu.isMouseOver(mouseX, mouseY)) {
                return true
            }
            keyContextMenu = null
            if (button == 0) {
                return true
            }
        }

        val transfer = pendingModifierTransfer
        if (transfer != null) {
            if (button == 1) {
                pendingModifierTransfer = null
                searchBox?.visible = true
                return true
            }
            if (button == 0) {
                transferCancelBtnRect?.let {
                    if (it.contains(mouseX, mouseY)) {
                        it.onClick()
                        return true
                    }
                }
                for (tab in filterTabs) {
                    if (tab.contains(mouseX, mouseY)) {
                        val resolved = resolveTabFilterAndLabel(tab)
                        if (resolved != null && !resolved.first.isSameModifier(transfer.sourceFilter)) {
                            executeModifierBatchTransfer(transfer, resolved.first)
                            return true
                        }
                    }
                }
                for (kr in keyRects) {
                    if (kr.contains(mouseX, mouseY)) {
                        val isEsc = kr.keyDef.inputType == KeyInputType.KEYBOARD &&
                            kr.keyDef.glfwCode == GLFW.GLFW_KEY_ESCAPE
                        val targetFilter = VirtualKeyboardState.modifierFilterForKey(
                            KeyboardKeyInfoResolver.toKeyCode(kr.keyDef)
                        )
                        if (!isEsc && !targetFilter.isSameModifier(transfer.sourceFilter)) {
                            executeModifierBatchTransfer(transfer, targetFilter)
                            return true
                        }
                    }
                }
            }
            return true
        }

        // Handle clicks on floating Search Autocomplete dropdown before background elements
        if (isSearchAutocompleteVisible()) {
            val bounds = autocompleteBounds
            if (bounds != null &&
                mouseX >= bounds[0] && mouseX <= bounds[0] + bounds[2] &&
                mouseY >= bounds[1] && mouseY <= bounds[1] + bounds[3]
            ) {
                if (button == 0) {
                    for (region in autocompleteClickRegions) {
                        if (region.contains(mouseX, mouseY)) {
                            region.onClick()
                            return true
                        }
                    }
                }
                return true
            }
        }

        if (button == 0) {
            closeBtnRect?.let {
                if (it.contains(mouseX, mouseY)) {
                    it.onClick()
                    return true
                }
            }
            globalResetBtnRect?.let {
                if (it.contains(mouseX, mouseY)) {
                    it.onClick()
                    return true
                }
            }
            combatToggleRect?.let {
                if (it.contains(mouseX, mouseY)) {
                    it.onClick()
                    return true
                }
            }
            presetsBtnRect?.let {
                if (it.contains(mouseX, mouseY)) {
                    it.onClick()
                    return true
                }
            }
            themesBtnRect?.let {
                if (it.contains(mouseX, mouseY)) {
                    it.onClick()
                    return true
                }
            }
            clearSearchRect?.let {
                if (it.contains(mouseX, mouseY)) {
                    it.onClick()
                    return true
                }
            }

            if (searchFrameW > 0 &&
                mouseX >= searchFrameX && mouseX <= searchFrameX + searchFrameW &&
                mouseY >= searchFrameY && mouseY <= searchFrameY + searchFrameH
            ) {
                searchBox?.let { box ->
                    if (box.visible) {
                        box.isFocused = true
                        this.focused = box
                        searchAutocompleteDismissed = false
                        box.mouseClicked(mouseX, mouseY, button)
                        return true
                    }
                }
            } else {
                searchBox?.let { box ->
                    if (box.isFocused) {
                        box.isFocused = false
                        if (this.focused === box) {
                            this.focused = null
                        }
                    }
                }
                searchAutocompleteDismissed = true
            }

            if (super.mouseClicked(mouseX, mouseY, button)) {
                return true
            }

            // Inspector scrollbar thumb/track click
            if (inspectorScroll.maxScroll > 0 &&
                mouseX >= inspScrollbarTrackX - 4 && mouseX <= inspScrollbarTrackX + 7 &&
                mouseY >= inspScrollbarTrackY && mouseY <= inspScrollbarTrackY + inspScrollbarTrackH
            ) {
                inspScrollbarDragging = true
                inspScrollbarDragGrabOffset = if (mouseY >= inspScrollbarThumbY && mouseY <= inspScrollbarThumbY + inspScrollbarThumbH) {
                    (mouseY - inspScrollbarThumbY).toInt()
                } else {
                    inspScrollbarThumbH / 2
                }
                updateInspectorScrollFromMouse(mouseY)
                return true
            }

            // Modifier pill bar (7 standard + optional custom modifier pill)
            for (tab in filterTabs) {
                if (tab.contains(mouseX, mouseY)) {
                    if (tab.isCustomPill) {
                        // Clicking the active custom pill clears it back to No Modifier
                        keyboardState.selectedModifier = KeyModifierType.NONE
                    } else {
                        keyboardState.selectedModifier = tab.modifier
                    }
                    isBindPickerOpen = false
                    cancelKeyCapture()
                    inspectorScroll.jumpTo(0f)
                    refreshData()
                    return true
                }
            }

            // Quick visual filter bar (All / Conflicts / Chords / Ignored)
            for (qfTab in quickFilterTabs) {
                if (qfTab.contains(mouseX, mouseY)) {
                    quickFilter = qfTab.filter
                    return true
                }
            }

            // Inspector clickable items (buttons, chevron, mini-keycap jump, Overview back)
            for (region in inspectorClickRegions) {
                if (region.contains(mouseX, mouseY)) {
                    region.onClick()
                    return true
                }
            }

            // Free area of an Action Card -> arm Card-to-Key Drag
            for (card in inspectorCardRects) {
                if (card.contains(mouseX, mouseY)) {
                    pendingCardDrag = PendingCardDrag(card.binding, mouseX, mouseY)
                    activeCardDragBinding = null
                    return true
                }
            }

            // Keyboard or Mouse Block key press -> arm potential drag or select
            for (kr in keyRects) {
                if (kr.contains(mouseX, mouseY)) {
                    pendingDragKey = kr
                    dragStartX = mouseX
                    dragStartY = mouseY
                    activeDragSource = null
                    return true
                }
            }
        } else if (button == 1) {
            searchBox?.let { box ->
                if (box.isFocused) {
                    box.isFocused = false
                    if (this.focused === box) {
                        this.focused = null
                    }
                }
            }
            searchAutocompleteDismissed = true

            // Right-clicking any Action Card toggles accordion expand/collapse
            for (card in inspectorCardRects) {
                if (card.contains(mouseX, mouseY)) {
                    val id = card.binding.id
                    if (!expandedCardBindingIds.add(id)) {
                        expandedCardBindingIds.remove(id)
                        if (capturingBindingId == id) {
                            cancelKeyCapture()
                        }
                    }
                    return true
                }
            }

            for (tab in filterTabs) {
                if (tab.contains(mouseX, mouseY)) {
                    val resolved = resolveTabFilterAndLabel(tab)
                    if (resolved != null) {
                        val modCount = allBindings.count { !it.key.isUnknown && it.matchesFilter(resolved.first) }
                        if (modCount >= 1) {
                            openTabContextMenu(resolved.first, resolved.second, modCount, mouseX.toInt(), mouseY.toInt())
                            return true
                        }
                    }
                }
            }
            for (kr in keyRects) {
                if (kr.contains(mouseX, mouseY)) {
                    openKeyContextMenu(kr, mouseX.toInt(), mouseY.toInt())
                    return true
                }
            }
        }

        return super.mouseClicked(mouseX, mouseY, button)
    }

    override fun mouseDragged(mouseX: Double, mouseY: Double, button: Int, dragX: Double, dragY: Double): Boolean {
        val activeThemeModal = themeOverlay
        if (activeThemeModal != null) {
            return activeThemeModal.mouseDragged(mouseX, mouseY, button)
        }
        if (isPresetsModalOpen) {
            if (button == 0 && presetScrollbarDragging && presetListScroll.maxScroll > 0) {
                updatePresetScrollFromMouse(mouseY)
                return true
            }
            return super.mouseDragged(mouseX, mouseY, button, dragX, dragY)
        }
        if (hasModalOpen || capturingBindingId != null) return super.mouseDragged(mouseX, mouseY, button, dragX, dragY)
        if (pendingModifierTransfer != null) return true
        if (button == 0 && inspScrollbarDragging && inspectorScroll.maxScroll > 0) {
            updateInspectorScrollFromMouse(mouseY)
            return true
        }
        if (button == 0 && pendingCardDrag != null && activeCardDragBinding == null) {
            val pending = pendingCardDrag!!
            if (hypot(mouseX - pending.startX, mouseY - pending.startY) > 5.0) {
                activeCardDragBinding = pending.binding
            }
        }
        if (button == 0 && pendingDragKey != null && activeDragSource == null) {
            val source = pendingDragKey!!
            if (hypot(mouseX - dragStartX, mouseY - dragStartY) > 5.0) {
                val cell = keyboardState.getCellState(source.keyDef.inputId)
                if (cell != null && cell.allBindingsForKeyAndModifier.isNotEmpty()) {
                    activeDragSource = source
                }
            }
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY)
    }

    override fun mouseReleased(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (themeOverlay?.mouseReleased(button) == true) {
            return true
        }
        if (button == 0) {
            presetScrollbarDragging = false
            inspScrollbarDragging = false
        }
        if (hasModalOpen) return super.mouseReleased(mouseX, mouseY, button)
        if (capturingBindingId != null) return true
        if (pendingModifierTransfer != null) return true
        if (button == 0) {
            val draggedCard = activeCardDragBinding
            val pendingCard = pendingCardDrag
            activeCardDragBinding = null
            pendingCardDrag = null

            if (draggedCard != null) {
                val target = keyRects.firstOrNull { it.contains(mouseX, mouseY) }
                if (target != null) {
                    val dstCode = KeyboardKeyInfoResolver.toKeyCode(target.keyDef)
                    if (VirtualKeyboardState.isKeyCompatibleWithModifier(dstCode, keyboardState.modifierFilter)) {
                        val customMod = keyboardState.customModifierKey
                        val stdMod = if (customMod != null && !customMod.isUnknown) {
                            KeyModifierType.NONE
                        } else {
                            keyboardState.selectedModifier
                        }
                        bridge.rebind(draggedCard.id, dstCode, stdMod, customMod)
                        if (searchQuery.isBlank()) {
                            selectedInputId = target.keyDef.inputId
                            isBindPickerOpen = false
                            inspectorScroll.jumpTo(0f)
                        }
                        refreshData()
                    }
                }
                return true
            } else if (pendingCard != null) {
                return true
            }

            val dragSource = activeDragSource
            val pending = pendingDragKey
            activeDragSource = null
            pendingDragKey = null

            if (dragSource != null) {
                val target = keyRects.firstOrNull { it.contains(mouseX, mouseY) }
                if (target != null && target.keyDef.inputId != dragSource.keyDef.inputId) {
                    val srcCode = KeyboardKeyInfoResolver.toKeyCode(dragSource.keyDef)
                    val dstCode = KeyboardKeyInfoResolver.toKeyCode(target.keyDef)
                    if (VirtualKeyboardState.isKeyCompatibleWithModifier(dstCode, keyboardState.modifierFilter)) {
                        val customMod = keyboardState.customModifierKey
                        val stdMod = if (customMod != null && !customMod.isUnknown) {
                            KeyModifierType.NONE
                        } else {
                            keyboardState.selectedModifier
                        }
                        bridge.moveOrSwapKeyBindings(
                            sourceKey = srcCode,
                            targetKey = dstCode,
                            modifier = stdMod,
                            swap = hasShiftDown(),
                            customModifier = customMod
                        )
                        selectedInputId = target.keyDef.inputId
                        isBindPickerOpen = false
                        inspectorScroll.jumpTo(0f)
                        refreshData()
                    }
                }
                return true
            } else if (pending != null && pending.contains(mouseX, mouseY)) {
                if (searchQuery.isNotBlank()) {
                    suppressSearchResponder = true
                    searchBox?.value = ""
                    suppressSearchResponder = false
                    searchQuery = ""
                    searchAutocompleteDismissed = true
                    autocompleteSelectedIndex = -1
                    updateSearchMatches()
                    selectedInputId = pending.keyDef.inputId
                } else {
                    selectedInputId = if (selectedInputId == pending.keyDef.inputId) {
                        null
                    } else {
                        pending.keyDef.inputId
                    }
                }
                isBindPickerOpen = false
                cancelKeyCapture()
                inspectorScroll.jumpTo(0f)
                return true
            }
        }
        return super.mouseReleased(mouseX, mouseY, button)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        val activeThemeModal = themeOverlay
        if (activeThemeModal != null) {
            return activeThemeModal.mouseScrolled(mouseX, mouseY, scrollY)
        }
        if (isPresetsModalOpen) {
            presetListScroll.scrollBy((-scrollY * 20).toFloat())
            return true
        }
        if (isSearchAutocompleteVisible()) {
            val bounds = autocompleteBounds
            if (bounds != null &&
                mouseX >= bounds[0] && mouseX <= bounds[0] + bounds[2] &&
                mouseY >= bounds[1] && mouseY <= bounds[1] + bounds[3]
            ) {
                autocompleteScroll.scrollBy((-scrollY * 20).toFloat())
                return true
            }
        }
        if (mouseX >= inspX && mouseX <= inspX + inspW && mouseY >= inspY && mouseY <= inspY + inspH) {
            inspectorScroll.scrollBy((-scrollY * 20).toFloat())
            return true
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
    }

    override fun charTyped(codePoint: Char, modifiers: Int): Boolean {
        if (themeOverlay?.charTyped(codePoint) == true) {
            return true
        }
        return super.charTyped(codePoint, modifiers)
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        val activeThemeModal = themeOverlay
        if (activeThemeModal != null) {
            return activeThemeModal.keyPressed(keyCode, modifiers)
        }
        if (isPresetsModalOpen) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                closePresetsModal()
                return true
            }
            return super.keyPressed(keyCode, scanCode, modifiers)
        }

        // Direct "Set Key" Input Capture mode
        val activeCaptureId = capturingBindingId
        if (activeCaptureId != null) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                cancelKeyCapture()
                return true
            }
            val window = Minecraft.getInstance().window?.window ?: 0L
            if (KeyConflictResolver.isSystemOrSuperKeyEvent(window, keyCode, GLFW.GLFW_PRESS, modifiers)) {
                return false
            }
            if (keyCode == GLFW.GLFW_KEY_LEFT_CONTROL && KeyConflictResolver.shouldSuppressLeftControlKeyEvent(window)) {
                return true
            }
            if (keyCode == GLFW.GLFW_KEY_RIGHT_ALT) {
                val held = captureHeldFirstKey
                if (held != null &&
                    held.type == KeyInputType.KEYBOARD &&
                    held.value == GLFW.GLFW_KEY_LEFT_CONTROL &&
                    (System.currentTimeMillis() - captureFirstKeyTimeMs <= 45L || KeyConflictResolver.isSyntheticLeftCtrlActive())
                ) {
                    val rightAltResolved = bridge.resolveKeyboardKey(GLFW.GLFW_KEY_RIGHT_ALT, scanCode)
                    if (!rightAltResolved.isUnknown) {
                        captureHeldFirstKey = rightAltResolved
                        captureHeldFirstStdMod = KeyModifierType.RIGHT_ALT
                        captureFirstKeyTimeMs = System.currentTimeMillis()
                    }
                    return true
                }
            }

            val resolved = bridge.resolveKeyboardKey(keyCode, scanCode)
            if (resolved.isUnknown || QuickBindPlanner.isSystemSuperOrPrintScreenKey(resolved)) {
                return true
            }
            val heldFirst = captureHeldFirstKey
            if (heldFirst == null) {
                captureHeldFirstKey = resolved
                captureHeldFirstStdMod = VirtualKeyboardState.standardModifierForKey(resolved)
                captureFirstKeyTimeMs = System.currentTimeMillis()
                return true
            }
            if (heldFirst.type == resolved.type && heldFirst.value == resolved.value) {
                return true
            }
            val stdMod = captureHeldFirstStdMod ?: KeyModifierType.NONE
            val customMod = if (captureHeldFirstStdMod != null) null else heldFirst
            bridge.rebind(activeCaptureId, resolved, stdMod, customMod)
            finishKeyCapture(activeCaptureId, resolved, stdMod, customMod)
            return true
        }

        if (pendingModifierTransfer != null) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                pendingModifierTransfer = null
                searchBox?.visible = true
            }
            return true
        }

        // Search Bar Autocomplete keyboard navigation
        if (isSearchAutocompleteVisible()) {
            when (keyCode) {
                GLFW.GLFW_KEY_DOWN -> {
                    autocompleteSelectedIndex = if (autocompleteSelectedIndex < searchSuggestions.lastIndex) {
                        autocompleteSelectedIndex + 1
                    } else {
                        0
                    }
                    ensureAutocompleteIndexVisible(autocompleteSelectedIndex)
                    return true
                }
                GLFW.GLFW_KEY_UP -> {
                    autocompleteSelectedIndex = if (autocompleteSelectedIndex > 0) {
                        autocompleteSelectedIndex - 1
                    } else {
                        searchSuggestions.lastIndex
                    }
                    ensureAutocompleteIndexVisible(autocompleteSelectedIndex)
                    return true
                }
                GLFW.GLFW_KEY_TAB, GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                    val targetIdx = if (autocompleteSelectedIndex in searchSuggestions.indices) {
                        autocompleteSelectedIndex
                    } else {
                        0
                    }
                    if (searchSuggestions.isNotEmpty()) {
                        commitSearchSuggestion(searchSuggestions[targetIdx])
                        return true
                    }
                }
                GLFW.GLFW_KEY_ESCAPE -> {
                    searchAutocompleteDismissed = true
                    autocompleteSelectedIndex = -1
                    return true
                }
            }
        }

        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            if (isResetConfirmArmed()) {
                resetConfirmUntilMs = 0L
                return true
            }
            if (keyContextMenu != null) {
                keyContextMenu = null
                return true
            }
            if (isBindPickerOpen) {
                isBindPickerOpen = false
                inspectorScroll.jumpTo(0f)
                return true
            }
            if (searchBox?.isFocused == true && searchQuery.isNotEmpty()) {
                suppressSearchResponder = true
                searchBox?.value = ""
                suppressSearchResponder = false
                searchQuery = ""
                selectedInputId = null
                searchAutocompleteDismissed = true
                autocompleteSelectedIndex = -1
                updateSearchMatches()
                return true
            }
            onClose()
            return true
        }
        return super.keyPressed(keyCode, scanCode, modifiers)
    }

    override fun keyReleased(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        val activeCaptureId = capturingBindingId
        val heldFirst = captureHeldFirstKey
        if (activeCaptureId != null && heldFirst != null) {
            if (keyCode == GLFW.GLFW_KEY_LEFT_CONTROL && captureHeldFirstStdMod == KeyModifierType.RIGHT_ALT) {
                return true
            }
            val released = bridge.resolveKeyboardKey(keyCode, scanCode)
            val matchesFirst = (!released.isUnknown && released.type == heldFirst.type && released.value == heldFirst.value) ||
                (scanCode > 0 && heldFirst.type == KeyInputType.SCANCODE && heldFirst.value == scanCode)
            if (matchesFirst) {
                bridge.rebind(activeCaptureId, heldFirst, KeyModifierType.NONE, null)
                finishKeyCapture(activeCaptureId, heldFirst, KeyModifierType.NONE, null)
                return true
            }
        }
        return super.keyReleased(keyCode, scanCode, modifiers)
    }

    private fun openKeyContextMenu(kr: KeyRect, anchorX: Int, anchorY: Int) {
        val cell = keyboardState.getCellState(kr.keyDef.inputId) ?: return
        val keyCode = KeyboardKeyInfoResolver.toKeyCode(kr.keyDef)
        val defaultCount = allBindings.count {
            !it.defaultKey.isUnknown &&
                it.defaultKey.type == keyCode.type &&
                it.defaultKey.value == keyCode.value
        }
        val boundCount = cell.allBindingsForKeyAndModifier.size
        val isConflict = cell.status == VirtualKeyStatus.CONFLICT
        val isCurrentMod = keyboardState.isModifierActiveForKey(keyCode)

        val modOptionLabel = if (isCurrentMod) {
            Component.translatable("easykeybind.manager.ctx.clear_modifier", kr.info.keycapLabel).string
        } else {
            Component.translatable("easykeybind.manager.ctx.use_as_modifier", kr.info.keycapLabel).string
        }

        // Group 1: Modifier Actions
        val canUseAsModifier = !QuickBindPlanner.isSystemSuperOrPrintScreenKey(keyCode)
        val group1 = mutableListOf<KeyMenuItem>()
        group1 += KeyMenuItem(
            action = KeyMenuAction.USE_AS_MODIFIER,
            label = modOptionLabel,
            badge = null,
            enabled = canUseAsModifier,
            tone = KeyMenuTone.MODIFIER,
            y = 0,
            height = 17
        )
        val modBindCount = cell.modifierUsedInBindings.size
        val sourceModFilter = if (modBindCount > 0) VirtualKeyboardState.modifierFilterForKey(keyCode) else null
        if (sourceModFilter != null) {
            group1 += KeyMenuItem(
                action = KeyMenuAction.MOVE_MODIFIER_BINDS,
                label = Component.translatable("easykeybind.manager.ctx.move_modifier_binds", kr.info.keycapLabel).string,
                badge = "$modBindCount",
                enabled = true,
                tone = KeyMenuTone.MODIFIER,
                y = 0,
                height = 17
            )
            group1 += KeyMenuItem(
                action = KeyMenuAction.SWAP_MODIFIER_BINDS,
                label = Component.translatable("easykeybind.manager.ctx.swap_modifier_binds", kr.info.keycapLabel).string,
                badge = "$modBindCount",
                enabled = true,
                tone = KeyMenuTone.MODIFIER,
                y = 0,
                height = 17
            )
        }

        // Group 2: Key / Conflict Actions
        val group2 = mutableListOf<KeyMenuItem>()
        if (boundCount > 0) {
            val ignoredCount = cell.allBindingsForKeyAndModifier.count { it.isIgnored }
            group2 += KeyMenuItem(
                action = KeyMenuAction.PREVIEW_IN_RADIAL,
                label = Component.translatable("easykeybind.manager.ctx.preview_radial").string,
                badge = "$boundCount",
                enabled = true,
                tone = KeyMenuTone.STANDARD,
                y = 0,
                height = 17
            )
            group2 += KeyMenuItem(
                action = KeyMenuAction.PREVIEW_IGNORED_IN_RADIAL,
                label = Component.translatable("easykeybind.manager.ctx.preview_ignored_radial").string,
                badge = if (ignoredCount > 0) "$ignoredCount" else null,
                enabled = ignoredCount > 0,
                tone = KeyMenuTone.STANDARD,
                y = 0,
                height = 17
            )
            val ignorableBindings = cell.allBindingsForKeyAndModifier.filter {
                it.id != KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID
            }
            if (ignorableBindings.isNotEmpty()) {
                val allIgnoredAlways = ignorableBindings.all {
                    it.isIgnored && it.ignoreTiming == IgnoreExecutionTiming.ALWAYS_ON_PRESS
                }
                if (allIgnoredAlways) {
                    group2 += KeyMenuItem(
                        action = KeyMenuAction.UNIGNORE_ALL_ON_KEY,
                        label = Component.translatable("easykeybind.manager.ctx.unignore_all_on_key").string,
                        badge = "${ignorableBindings.size}",
                        enabled = true,
                        tone = KeyMenuTone.STANDARD,
                        y = 0,
                        height = 17
                    )
                } else {
                    group2 += KeyMenuItem(
                        action = KeyMenuAction.IGNORE_ALL_ALWAYS,
                        label = Component.translatable("easykeybind.manager.ctx.ignore_all_always").string,
                        badge = Component.translatable("easykeybind.manager.ctx.badge_always").string,
                        enabled = true,
                        tone = KeyMenuTone.STANDARD,
                        y = 0,
                        height = 17
                    )
                }
            }
        }
        if (isConflict) {
            group2 += KeyMenuItem(
                action = KeyMenuAction.AUTO_RESOLVE,
                label = Component.translatable("easykeybind.manager.ctx.auto_resolve").string,
                badge = "$boundCount",
                enabled = true,
                tone = KeyMenuTone.STANDARD,
                y = 0,
                height = 17
            )
        }
        group2 += KeyMenuItem(
            action = KeyMenuAction.RESTORE_DEFAULTS,
            label = Component.translatable("easykeybind.manager.ctx.restore_defaults").string,
            badge = if (defaultCount > 0) "$defaultCount" else null,
            enabled = defaultCount > 0,
            tone = KeyMenuTone.STANDARD,
            y = 0,
            height = 17
        )

        // Group 3: Destructive Action (Always Last)
        val group3 = listOf(
            KeyMenuItem(
                action = KeyMenuAction.UNBIND_ALL,
                label = Component.translatable("easykeybind.manager.ctx.unbind_all").string,
                badge = if (boundCount > 0) "$boundCount" else null,
                enabled = boundCount > 0,
                tone = KeyMenuTone.DANGER,
                y = 0,
                height = 17
            )
        )

        val menuTitle = keyboardState.modifierFilter.formatWithKey(kr.info.keycapLabel)
        val (statusText, statusColor) = when {
            isConflict -> Component.translatable("easykeybind.manager.ctx.status_conflicts", boundCount).string to 0xFFFF6B6B.toInt()
            boundCount == 1 -> Component.translatable("easykeybind.manager.ctx.status_single").string to 0xFF7DD3FC.toInt()
            boundCount > 1 -> Component.translatable("easykeybind.manager.ctx.status_multi", boundCount).string to 0xFF5EEAD4.toInt()
            else -> Component.translatable("easykeybind.manager.ctx.status_free").string to 0xFF94A3B8.toInt()
        }

        keyContextMenu = buildGroupedKeyContextMenu(
            title = menuTitle,
            statusText = statusText,
            statusColor = statusColor,
            keyRect = kr,
            sourceModifierFilter = sourceModFilter,
            sourceModifierLabel = kr.info.keycapLabel,
            groups = listOf(group1, group2, group3),
            anchorX = anchorX,
            anchorY = anchorY
        )
    }

    private fun openTabContextMenu(
        tabFilter: ModifierFilter,
        tabLabel: String,
        modBindCount: Int,
        anchorX: Int,
        anchorY: Int
    ) {
        val group1 = listOf(
            KeyMenuItem(
                action = KeyMenuAction.MOVE_MODIFIER_BINDS,
                label = Component.translatable("easykeybind.manager.ctx.move_modifier_binds", tabLabel).string,
                badge = "$modBindCount",
                enabled = true,
                tone = KeyMenuTone.MODIFIER,
                y = 0,
                height = 17
            ),
            KeyMenuItem(
                action = KeyMenuAction.SWAP_MODIFIER_BINDS,
                label = Component.translatable("easykeybind.manager.ctx.swap_modifier_binds", tabLabel).string,
                badge = "$modBindCount",
                enabled = true,
                tone = KeyMenuTone.MODIFIER,
                y = 0,
                height = 17
            )
        )

        val statusText = if (modBindCount == 1) {
            Component.translatable("easykeybind.manager.ctx.status_single").string
        } else {
            Component.translatable("easykeybind.manager.ctx.status_multi", modBindCount).string
        }

        keyContextMenu = buildGroupedKeyContextMenu(
            title = tabLabel,
            statusText = statusText,
            statusColor = 0xFFC49BFF.toInt(),
            keyRect = null,
            sourceModifierFilter = tabFilter,
            sourceModifierLabel = tabLabel,
            groups = listOf(group1),
            anchorX = anchorX,
            anchorY = anchorY
        )
    }

    private fun buildGroupedKeyContextMenu(
        title: String,
        statusText: String,
        statusColor: Int,
        keyRect: KeyRect?,
        sourceModifierFilter: ModifierFilter?,
        sourceModifierLabel: String?,
        groups: List<List<KeyMenuItem>>,
        anchorX: Int,
        anchorY: Int
    ): KeyContextMenu {
        val nonEmptyGroups = groups.filter { it.isNotEmpty() }
        val padX = 8
        val headerH = 24
        val rowH = 17
        val padTop = 4
        val padBottom = 5
        val dividerGap = 7
        val badgeScale = 0.72f
        val capScale = 0.84f
        val statusScale = 0.74f

        val capW = max(18, (font.width(title) * capScale).roundToInt() + 10)
        val statusW = (font.width(statusText) * statusScale).roundToInt()
        val headerNeededW = padX * 2 + capW + 12 + statusW

        val maxRowNeededW = nonEmptyGroups.flatten().maxOfOrNull { item ->
            val pillReserve = item.badge?.let { badge ->
                val pillW = max(16, (font.width(badge) * badgeScale).roundToInt() + 10)
                10 + pillW
            } ?: 0
            padX * 2 + font.width(item.label) + pillReserve
        } ?: 140

        val maxAllowedW = min(310, (width - 12).coerceAtLeast(120))
        val menuW = max(headerNeededW, maxRowNeededW).coerceIn(min(136, maxAllowedW), maxAllowedW)

        val totalRows = nonEmptyGroups.sumOf { it.size }
        val dividerCount = (nonEmptyGroups.size - 1).coerceAtLeast(0)
        val menuH = headerH + padTop + (totalRows * rowH) + (dividerCount * dividerGap) + padBottom

        val px = (anchorX + 8).coerceIn(6, (width - menuW - 6).coerceAtLeast(6))
        val py = (anchorY - 10).coerceIn(6, (height - menuH - 6).coerceAtLeast(6))

        var iy = py + headerH + padTop
        val positionedItems = mutableListOf<KeyMenuItem>()
        val dividerYs = mutableListOf<Int>()

        nonEmptyGroups.forEachIndexed { groupIdx, group ->
            if (groupIdx > 0) {
                dividerYs += iy + (dividerGap / 2)
                iy += dividerGap
            }
            for (item in group) {
                positionedItems += item.copy(y = iy, height = rowH)
                iy += rowH
            }
        }

        return KeyContextMenu(
            title = title,
            statusText = statusText,
            statusColor = statusColor,
            keyRect = keyRect,
            sourceModifierFilter = sourceModifierFilter,
            sourceModifierLabel = sourceModifierLabel,
            items = positionedItems,
            dividerYs = dividerYs,
            headerHeight = headerH,
            panelX = px,
            panelY = py,
            panelWidth = menuW,
            panelHeight = menuH
        )
    }

    private fun executeKeyContextAction(menu: KeyContextMenu, action: KeyMenuAction) {
        when (action) {
            KeyMenuAction.PREVIEW_IN_RADIAL, KeyMenuAction.PREVIEW_IGNORED_IN_RADIAL -> {
                val kr = menu.keyRect ?: return
                val cell = keyboardState.getCellState(kr.keyDef.inputId) ?: return
                val keyCode = KeyboardKeyInfoResolver.toKeyCode(kr.keyDef)
                val customMod = keyboardState.customModifierKey?.takeUnless { it.isUnknown }
                val stdMod = if (customMod != null) KeyModifierType.NONE else keyboardState.selectedModifier
                val latest = bridge.snapshotAllBindings()
                val matchedBindings = latest.filter { b ->
                    !b.key.isUnknown &&
                        b.key.type == keyCode.type &&
                        b.key.value == keyCode.value &&
                        if (customMod != null) {
                            b.customModifier != null &&
                                !b.customModifier.isUnknown &&
                                b.customModifier.type == customMod.type &&
                                b.customModifier.value == customMod.value
                        } else {
                            !b.hasCustomModifier && b.modifier == stdMod
                        }
                }.ifEmpty { cell.allBindingsForKeyAndModifier }
                keyContextMenu = null
                val mc = Minecraft.getInstance()
                val returnParent = if (mc.level != null && mc.player != null) null else this.parentScreen
                val showIgnored = action == KeyMenuAction.PREVIEW_IGNORED_IN_RADIAL
                mc.setScreen(
                    RadialKeybindScreen(
                        conflictResult = ConflictDetectionResult(
                            pressedKey = keyCode,
                            activeModifier = stdMod,
                            conflictingBindings = matchedBindings,
                            activeCustomModifier = customMod
                        ),
                        bridge = bridge,
                        parentScreen = returnParent,
                        isDefaultLookupMode = false,
                        isForcedInspectMode = false,
                        initialShowIgnoredOnly = showIgnored,
                        isPreviewMode = true
                    )
                )
            }
            KeyMenuAction.IGNORE_ALL_ALWAYS -> {
                val kr = menu.keyRect ?: return
                val cell = keyboardState.getCellState(kr.keyDef.inputId) ?: return
                val targetIds = cell.allBindingsForKeyAndModifier
                    .map { it.id }
                    .filter { it != KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID }
                if (targetIds.isNotEmpty()) {
                    bridge.setIgnoredWithTimingBatch(
                        keyIds = targetIds,
                        ignored = true,
                        timing = IgnoreExecutionTiming.ALWAYS_ON_PRESS
                    )
                    selectedInputId = kr.keyDef.inputId
                    refreshData()
                }
            }
            KeyMenuAction.UNIGNORE_ALL_ON_KEY -> {
                val kr = menu.keyRect ?: return
                val cell = keyboardState.getCellState(kr.keyDef.inputId) ?: return
                val targetIds = cell.allBindingsForKeyAndModifier
                    .map { it.id }
                    .filter { it != KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID }
                if (targetIds.isNotEmpty()) {
                    bridge.unignoreAll(targetIds)
                    selectedInputId = kr.keyDef.inputId
                    refreshData()
                }
            }
            KeyMenuAction.USE_AS_MODIFIER -> {
                val kr = menu.keyRect ?: return
                val keyCode = KeyboardKeyInfoResolver.toKeyCode(kr.keyDef)
                if (QuickBindPlanner.isSystemSuperOrPrintScreenKey(keyCode)) return
                keyboardState.toggleModifierForKey(keyCode)
                isBindPickerOpen = false
                inspectorScroll.jumpTo(0f)
                refreshData()
            }
            KeyMenuAction.RESTORE_DEFAULTS -> {
                val kr = menu.keyRect ?: return
                val keyCode = KeyboardKeyInfoResolver.toKeyCode(kr.keyDef)
                bridge.restoreDefaultsForKey(keyCode)
                selectedInputId = kr.keyDef.inputId
                refreshData()
            }
            KeyMenuAction.UNBIND_ALL -> {
                val kr = menu.keyRect ?: return
                val keyCode = KeyboardKeyInfoResolver.toKeyCode(kr.keyDef)
                val customMod = keyboardState.customModifierKey
                val stdMod = if (customMod != null && !customMod.isUnknown) {
                    KeyModifierType.NONE
                } else {
                    keyboardState.selectedModifier
                }
                bridge.unbindAllForKey(keyCode, stdMod, customMod)
                selectedInputId = kr.keyDef.inputId
                refreshData()
            }
            KeyMenuAction.AUTO_RESOLVE -> {
                val kr = menu.keyRect ?: return
                val moves = VirtualKeyboardState.planConflictAutoResolution(
                    inputType = kr.keyDef.inputType,
                    code = kr.keyDef.glfwCode,
                    filter = keyboardState.modifierFilter,
                    allBindings = allBindings,
                    availableInputIds = KeyboardKeyInfoResolver.getAvailableLayoutInputIds()
                )
                if (moves.isNotEmpty()) {
                    val keyLookup = keyRects.associateBy { it.keyDef.inputId }
                    val batch = moves.map { move ->
                        val targetRect = keyLookup[VirtualInputId(move.newInputType, move.newKeyCode)]
                        val targetKeyCode = if (targetRect != null) {
                            KeyboardKeyInfoResolver.toKeyCode(targetRect.keyDef)
                        } else {
                            val fallbackNameKey = if (move.newInputType == KeyInputType.SCANCODE) {
                                "scancode.${move.newKeyCode}"
                            } else {
                                "key.keyboard.${move.newKeyCode}"
                            }
                            KeyCode(move.newInputType, move.newKeyCode, fallbackNameKey, move.newKeyCode.toString())
                        }
                        RebindSpec(
                            keyId = move.bindingId,
                            key = targetKeyCode,
                            modifier = move.newModifier,
                            customModifier = move.newCustomModifier
                        )
                    }
                    bridge.applyBatchRebinds(batch)
                    selectedInputId = kr.keyDef.inputId
                    refreshData()
                }
            }
            KeyMenuAction.MOVE_MODIFIER_BINDS, KeyMenuAction.SWAP_MODIFIER_BINDS -> {
                val srcFilter = menu.sourceModifierFilter ?: return
                val srcLabel = menu.sourceModifierLabel ?: return
                pendingModifierTransfer = PendingModifierTransfer(
                    sourceFilter = srcFilter,
                    sourceLabel = srcLabel,
                    swap = action == KeyMenuAction.SWAP_MODIFIER_BINDS
                )
                keyContextMenu = null
                activeDragSource = null
                pendingDragKey = null
                isBindPickerOpen = false
                searchBox?.visible = false
            }
        }
    }

    private fun executeModifierBatchTransfer(transfer: PendingModifierTransfer, targetFilter: ModifierFilter) {
        val moves = VirtualKeyboardState.planModifierBatchTransfer(
            sourceModifier = transfer.sourceFilter,
            targetModifier = targetFilter,
            swap = transfer.swap,
            allBindings = allBindings
        )
        if (moves.isNotEmpty()) {
            val specs = moves.map { move ->
                RebindSpec(
                    keyId = move.bindingId,
                    key = move.key,
                    modifier = move.newModifier,
                    customModifier = move.newCustomModifier
                )
            }
            bridge.applyBatchRebinds(specs)
        }
        pendingModifierTransfer = null
        searchBox?.visible = true
        keyboardState.modifierFilter = targetFilter
        selectedInputId = null
        isBindPickerOpen = false
        inspectorScroll.jumpTo(0f)
        refreshData()
    }

    private data class KeyVisualColors(
        val topFill: Int,
        val borderColor: Int,
        val skirtFill: Int,
        val textColor: Int
    )

    private fun resolveModernKeyColors(
        cell: VirtualKeyCellState,
        hoverT: Float,
        selected: Boolean
    ): KeyVisualColors {
        val base = when (cell.status) {
            VirtualKeyStatus.FREE -> KeyVisualColors(
                topFill = ModernUiRenderer.lerpColor(hoverT, UiTheme.KEYCAP_FREE_TOP, UiTheme.KEYCAP_FREE_HOVER),
                borderColor = ModernUiRenderer.lerpColor(hoverT, UiTheme.KEYCAP_FREE_BORDER, UiTheme.KEYCAP_FREE_BORDER_HOVER),
                skirtFill = UiTheme.KEYCAP_FREE_SKIRT,
                textColor = ModernUiRenderer.lerpColor(hoverT, UiTheme.TEXT_MUTED, UiTheme.TEXT_PRIMARY)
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
        return if (selected) {
            base.copy(borderColor = UiTheme.KEYCAP_SELECTED_RING, textColor = UiTheme.TEXT_PRIMARY)
        } else {
            base
        }
    }

    private fun drawLegendRow(
        guiGraphics: GuiGraphics,
        startX: Int,
        rowTop: Int,
        rowCenterY: Int,
        swatchSize: Int,
        availWidth: Int
    ): Int {
        val entries = listOf(
            KeyVisualColors(UiTheme.KEYCAP_FREE_TOP, UiTheme.KEYCAP_FREE_BORDER, UiTheme.KEYCAP_FREE_SKIRT, 0) to
                Component.translatable("easykeybind.manager.legend.free").string,
            KeyVisualColors(UiTheme.KEYCAP_IN_USE_TOP, UiTheme.KEYCAP_IN_USE_BORDER, UiTheme.KEYCAP_IN_USE_SKIRT, 0) to
                Component.translatable("easykeybind.manager.legend.in_use").string,
            KeyVisualColors(UiTheme.KEYCAP_CONFLICT_TOP, UiTheme.KEYCAP_CONFLICT_BORDER, UiTheme.KEYCAP_CONFLICT_SKIRT, 0) to
                Component.translatable("easykeybind.manager.legend.conflict").string,
            KeyVisualColors(UiTheme.KEYCAP_MOD_TOP, UiTheme.KEYCAP_MOD_BORDER, UiTheme.KEYCAP_MOD_SKIRT, 0) to
                Component.translatable("easykeybind.manager.legend.modifier").string
        )
        val baseScale = 0.78f
        val swatchToLabelGap = LegendFooterLayout.DEFAULT.swatchToLabelGap
        val preferredGap = LegendFooterLayout.DEFAULT.statusItemGap

        fun measureTotalWidth(scale: Float, gap: Int): Int {
            return entries.sumOf { swatchSize + swatchToLabelGap + (font.width(it.second) * scale).roundToInt() } +
                gap * (entries.size - 1)
        }

        val maxLegendW = availWidth.coerceAtLeast(100)
        var scale = baseScale
        var itemGap = preferredGap
        if (measureTotalWidth(scale, itemGap) > maxLegendW) {
            itemGap = 16
        }
        if (measureTotalWidth(scale, itemGap) > maxLegendW) {
            val tightGap = 10
            val rawTight = measureTotalWidth(baseScale, tightGap)
            itemGap = tightGap
            if (rawTight > maxLegendW && rawTight > 0) {
                scale = (baseScale * (maxLegendW.toFloat() / rawTight.toFloat())).coerceIn(0.54f, baseScale)
            }
            if (measureTotalWidth(scale, itemGap) > maxLegendW) {
                itemGap = 6
            }
        }

        var lx = startX
        for ((colors, label) in entries) {
            drawLegendSwatch(
                guiGraphics = guiGraphics,
                lx = lx,
                swatchTopY = rowTop,
                rowCenterY = rowCenterY,
                swatchSize = swatchSize,
                swatchToLabelGap = swatchToLabelGap,
                colors = colors,
                label = label,
                scale = scale
            )
            lx += swatchSize + swatchToLabelGap + (font.width(label) * scale).roundToInt() + itemGap
        }
        return lx - itemGap
    }

    private fun drawLegendSwatch(
        guiGraphics: GuiGraphics,
        lx: Int,
        swatchTopY: Int,
        rowCenterY: Int,
        swatchSize: Int,
        swatchToLabelGap: Int,
        colors: KeyVisualColors,
        label: String,
        scale: Float = 0.78f
    ) {
        ModernUiRenderer.drawModernKeycap(
            guiGraphics = guiGraphics,
            x = lx,
            y = swatchTopY,
            w = swatchSize,
            h = swatchSize,
            radius = 2.0f,
            topFill = colors.topFill,
            skirtFill = colors.skirtFill,
            borderColor = colors.borderColor
        )
        val textDrawY = (-font.lineHeight / 2f).roundToInt().toFloat()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate((lx + swatchSize + swatchToLabelGap).toFloat(), rowCenterY.toFloat(), 0f)
        guiGraphics.pose().scale(scale, scale, 1f)
        guiGraphics.drawString(font, label, 0f, textDrawY, UiTheme.TEXT_MUTED, false)
        guiGraphics.pose().popPose()
    }
}
