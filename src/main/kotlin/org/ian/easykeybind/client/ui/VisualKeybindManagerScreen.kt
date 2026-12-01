package org.ian.easykeybind.client.ui

import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import org.ian.easykeybind.core.config.KeybindConfigStore
import org.ian.easykeybind.core.conflict.ConflictDetector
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
import org.ian.easykeybind.core.model.VirtualInputId
import org.ian.easykeybind.platform.KeybindPlatformBridge
import org.ian.easykeybind.platform.ModIconCache
import org.ian.easykeybind.platform.RebindSpec
import org.lwjgl.glfw.GLFW
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Dedicated full-screen Interactive Visual Keybind Manager opened by tapping the mod shortcut (default `/`).
 * Supports full-size 100% keyboard + Mouse Block visualization, GUI Scale responsiveness, search highlighting,
 * lateral/bottom Inspector Panel, Drag & Drop Move/Swap, Right-Click Context Menu, and Custom Key Chords.
 */
class VisualKeybindManagerScreen(
    private val bridge: KeybindPlatformBridge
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

    private val keyboardState = VirtualKeyboardState("", KeyModifierType.NONE)
    private var allBindings: List<KeyBindingSnapshot> = emptyList()

    private var selectedInputId: VirtualInputId? = null
    private var quickFilter: QuickVisualFilter = QuickVisualFilter.ALL
    private var searchQuery: String = ""
    private var matchingSearchKeys: Set<VirtualInputId> = emptySet()
    private var matchingSearchBindings: List<KeyBindingSnapshot> = emptyList()
    private var isBindPickerOpen: Boolean = false

    private var inspectorScrollOffset: Int = 0
    private var inspectorMaxScroll: Int = 0

    // Top bar widgets & rects
    private var searchBox: EditBox? = null
    private var clearSearchRect: ClickRegion? = null
    private var combatToggleRect: ClickRegion? = null
    private var globalResetBtnRect: ClickRegion? = null
    private var closeBtnRect: ClickRegion? = null
    private var soloDeferBadgeRect: ClickRegion? = null
    private var transferCancelBtnRect: ClickRegion? = null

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

    private fun isResetConfirmArmed(): Boolean = System.currentTimeMillis() <= resetConfirmUntilMs

    override fun isPauseScreen(): Boolean = false

    override fun init() {
        super.init()
        pendingModifierTransfer = null
        keyContextMenu = null
        resetConfirmUntilMs = 0L
        val previousQuery = searchQuery
        val searchBoxW = computeSearchBoxWidth()

        val box = EditBox(
            font,
            0,
            0,
            searchBoxW,
            16,
            Component.translatable("easykeybind.manager.search_hint")
        )
        box.setMaxLength(80)
        box.setHint(Component.translatable("easykeybind.manager.search_hint").withStyle(ChatFormatting.DARK_GRAY))
        box.setTextColor(0xFFF1F5F9.toInt())
        box.value = previousQuery
        box.visible = true
        box.setResponder { query ->
            searchQuery = query
            inspectorScrollOffset = 0
            updateSearchMatches()
        }
        searchBox = addRenderableWidget(box)

        refreshData()
        computeLayout()
    }

    override fun onClose() {
        pendingModifierTransfer = null
        keyContextMenu = null
        resetConfirmUntilMs = 0L
        searchBox?.visible = true
        super.onClose()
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
        val titleZoneW = if (width < 540) 72 else 132
        val combatW = computeCombatToggleWidth()
        val resetW = computeGlobalResetWidth()
        val closeW = if (width < 540) 38 else 48
        return (width - outerMargin * 2 - titleZoneW - combatW - resetW - closeW - 42).coerceIn(56, 200)
    }

    private fun refreshData() {
        allBindings = bridge.snapshotAllBindings()
        keyboardState.refresh(allBindings, bridge.getDiscoveredMouseButtons())
        updateSearchMatches()
        if (kbPanelW > 0) {
            layoutKeyboardInPanel(kbPanelX, kbPanelY, kbPanelW, kbMaxH, kbFillPanelH)
        }
    }

    private fun updateSearchMatches() {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) {
            matchingSearchKeys = emptySet()
            matchingSearchBindings = emptyList()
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
    }

    private fun computeLayout() {
        val outerMargin = if (width < 520) 6 else 12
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
            if (isResetConfirmArmed()) {
                bridge.resetAllModSettings()
                resetConfirmUntilMs = 0L
                keyboardState.selectedModifier = KeyModifierType.NONE
                quickFilter = QuickVisualFilter.ALL
                selectedInputId = null
                isBindPickerOpen = false
                inspectorScrollOffset = 0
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

        val clearSize = 14
        val clearX = combatX - clearSize - 5
        val clearY = topBarY + (topBarH - clearSize) / 2
        clearSearchRect = ClickRegion(clearX, clearY, clearSize, clearSize) {
            searchBox?.value = ""
            searchQuery = ""
            inspectorScrollOffset = 0
            updateSearchMatches()
        }

        val searchW = computeSearchBoxWidth()
        searchBox?.let { box ->
            box.x = clearX - searchW - 4
            box.y = topBarY + (topBarH - 16) / 2
            box.width = searchW
            box.height = 16
        }

        val bodyGap = if (height < 300) 5 else 8
        val bodyTop = topBarY + topBarH + bodyGap
        val bodyH = (height - outerMargin - bodyTop).coerceAtLeast(120)

        val stackedMode = width < 620
        if (!stackedMode) {
            val colGap = if (width < 740) 6 else 10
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
            val maxKbH = (bodyH * 0.56f).roundToInt().coerceIn(104, 174)
            layoutKeyboardInPanel(kbPanelX, kbPanelY, kbPanelW, maxKbH, fillPanelHeight = null)

            inspX = outerMargin
            inspY = kbPanelY + kbPanelH + 5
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
        val footerH = if (panelW < 580) 24 else 16
        val rowGap = if (panelW < 450 || height < 310) 2 else 3
        val keyGap = if (panelW < 450) 1 else 2

        val usableKeyW = panelW - pad * 2
        val unitPx = usableKeyW / KeyboardLayout.TOTAL_WIDTH_UNITS

        val overhead = pad * 2 + filterH + 4 + quickFilterH + 5 + footerH + 5
        val maxKeyH = ((maxH - overhead - (KeyboardLayout.TOTAL_ROWS - 1) * rowGap) / KeyboardLayout.TOTAL_ROWS)
            .coerceAtLeast(11)
        val keyH = (unitPx * 1.02f).roundToInt().coerceIn(11, min(30, maxKeyH))

        val gridH = KeyboardLayout.TOTAL_ROWS * keyH + (KeyboardLayout.TOTAL_ROWS - 1) * rowGap
        val naturalHeight = overhead + gridH
        kbPanelH = fillPanelHeight ?: naturalHeight

        val filterTop = panelY + pad
        val quickFilterTop = filterTop + filterH + 4
        val keyGridTopMin = quickFilterTop + quickFilterH + 5
        val keyGridBottomMax = panelY + kbPanelH - pad - footerH - 5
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
        guiGraphics.fill(0, 0, width, height, 0x90070B14.toInt())
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        renderBackground(guiGraphics, mouseX, mouseY, partialTick)

        renderTopBar(guiGraphics, mouseX, mouseY)
        renderKeyboardPanel(guiGraphics, mouseX, mouseY)
        renderInspectorPanel(guiGraphics, mouseX, mouseY)

        // Render EditBox widget inside top bar
        super.render(guiGraphics, mouseX, mouseY, partialTick)

        // Render clear button ('x') on top/next to search box
        if (pendingModifierTransfer == null) {
            clearSearchRect?.let { clear ->
                val hovered = clear.contains(mouseX.toDouble(), mouseY.toDouble())
                RadialRenderUtils.drawPanel(
                    guiGraphics,
                    clear.x,
                    clear.y,
                    clear.width,
                    clear.height,
                    if (hovered) 0xFF334155.toInt() else 0xFF1E293B.toInt(),
                    if (hovered) 0xFF94A3B8.toInt() else 0xFF334155.toInt()
                )
                RadialRenderUtils.drawScaledCenteredText(
                    guiGraphics,
                    font,
                    "×",
                    clear.x + clear.width * 0.5f,
                    clear.y + clear.height * 0.5f,
                    0.85f,
                    if (searchQuery.isNotEmpty()) 0xFFF8FAFC.toInt() else 0xFF64748B.toInt(),
                    false
                )
            }
        }

        // Drag ghost badge following cursor (Z = 350f)
        activeDragSource?.let { source ->
            renderDragGhost(guiGraphics, source, mouseX, mouseY)
        }

        // Right-click context menu on a key/tab (Z = 400f)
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
            } else if (activeDragSource == null) {
                if (globalResetBtnRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true) {
                    renderGlobalResetTooltip(guiGraphics, mouseX, mouseY)
                } else if (combatToggleRect?.contains(mouseX.toDouble(), mouseY.toDouble()) == true) {
                    renderFreeLookTooltip(guiGraphics, mouseX, mouseY)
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

    private fun renderTopBar(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        transferCancelBtnRect = null
        val transfer = pendingModifierTransfer
        if (transfer != null) {
            val accentColor = if (transfer.swap) 0xFFF59E0B.toInt() else 0xFF38BDF8.toInt()
            val fillColor = if (transfer.swap) 0xEA2B1906.toInt() else 0xEA0B2239.toInt()
            RadialRenderUtils.drawSoftCard(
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
            RadialRenderUtils.drawPanel(
                guiGraphics,
                cancelX,
                cancelY,
                cancelW,
                cancelH,
                if (cancelHover) 0xCC991B1B.toInt() else 0xAA334155.toInt(),
                if (cancelHover) 0xFFF87171.toInt() else 0xFF64748B.toInt()
            )
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics,
                font,
                cancelLabel,
                cancelX + cancelW * 0.5f,
                cancelY + cancelH * 0.5f,
                0.78f,
                0xFFFFFFFF.toInt(),
                false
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
                if (transfer.swap) 0xFFFDE68A.toInt() else 0xFFBAE6FD.toInt(),
                true
            )
            guiGraphics.pose().popPose()
            return
        }

        RadialRenderUtils.drawSoftCard(
            guiGraphics = guiGraphics,
            x = topBarX,
            y = topBarY,
            width = topBarW,
            height = topBarH,
            fillColor = 0xEA0F1624.toInt(),
            borderColor = 0xCC334155.toInt()
        )

        val title = Component.translatable("easykeybind.manager.title").withStyle(ChatFormatting.BOLD)
        val maxTitleW = ((searchBox?.x ?: (topBarX + topBarW)) - topBarX - 16).coerceAtLeast(52)
        val clippedTitle = RadialRenderUtils.ellipsize(font, title.string, maxTitleW)
        guiGraphics.drawString(
            font,
            Component.literal(clippedTitle).withStyle(ChatFormatting.BOLD),
            topBarX + 8,
            topBarY + (topBarH - font.lineHeight) / 2,
            0xFFF8FAFC.toInt(),
            true
        )

        combatToggleRect?.let { combat ->
            val enabled = bridge.isCombatScrollMode()
            val hovered = combat.contains(mouseX.toDouble(), mouseY.toDouble())
            val labelKey = if (enabled) "easykeybind.manager.combat_on" else "easykeybind.manager.combat_off"
            val label = RadialRenderUtils.ellipsize(
                font,
                Component.translatable(labelKey).string,
                ((combat.width - 8) / 0.74f).toInt().coerceAtLeast(30)
            )
            val fill = when {
                enabled -> if (hovered) 0xDD9A3412.toInt() else 0xCC7C2D12.toInt()
                hovered -> 0xDD1E3A5F.toInt()
                else -> 0xAA1E293B.toInt()
            }
            val border = when {
                enabled -> 0xFFFB923C.toInt()
                hovered -> 0xFF38BDF8.toInt()
                else -> 0xFF475569.toInt()
            }
            RadialRenderUtils.drawPanel(guiGraphics, combat.x, combat.y, combat.width, combat.height, fill, border)
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics,
                font,
                label,
                combat.x + combat.width * 0.5f,
                combat.y + combat.height * 0.5f,
                if (width < 540) 0.70f else 0.75f,
                if (enabled) 0xFFFED7AA.toInt() else 0xFFCBD5E1.toInt(),
                false
            )
        }

        globalResetBtnRect?.let { resetBtn ->
            val hovered = resetBtn.contains(mouseX.toDouble(), mouseY.toDouble())
            val confirmArmed = isResetConfirmArmed()
            val rawLabel = Component.translatable(
                if (confirmArmed) "easykeybind.manager.btn.reset_confirm" else "easykeybind.manager.btn.reset_global"
            ).string
            val resetLabel = RadialRenderUtils.ellipsize(
                font,
                rawLabel,
                ((resetBtn.width - 6) / 0.72f).toInt().coerceAtLeast(30)
            )
            val fillColor = when {
                confirmArmed && hovered -> 0xFFDC2626.toInt()
                confirmArmed -> 0xFFB91C1C.toInt()
                hovered -> 0xCC7C2D12.toInt()
                else -> 0xAA291A18.toInt()
            }
            val borderColor = when {
                confirmArmed && hovered -> 0xFFFCA5A5.toInt()
                confirmArmed -> 0xFFEF4444.toInt()
                hovered -> 0xFFF97316.toInt()
                else -> 0xFF7C2D12.toInt()
            }
            val textColor = when {
                confirmArmed -> 0xFFFFFFFF.toInt()
                hovered -> 0xFFFED7AA.toInt()
                else -> 0xFFFDBA74.toInt()
            }
            RadialRenderUtils.drawPanel(
                guiGraphics,
                resetBtn.x,
                resetBtn.y,
                resetBtn.width,
                resetBtn.height,
                fillColor,
                borderColor
            )
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics,
                font,
                resetLabel,
                resetBtn.x + resetBtn.width * 0.5f,
                resetBtn.y + resetBtn.height * 0.5f,
                if (width < 540) 0.70f else 0.75f,
                textColor,
                confirmArmed
            )
        }

        closeBtnRect?.let { close ->
            val hovered = close.contains(mouseX.toDouble(), mouseY.toDouble())
            RadialRenderUtils.drawPanel(
                guiGraphics,
                close.x,
                close.y,
                close.width,
                close.height,
                if (hovered) 0xCC991B1B.toInt() else 0xAA1E293B.toInt(),
                if (hovered) 0xFFF87171.toInt() else 0xFF475569.toInt()
            )
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics,
                font,
                Component.translatable("easykeybind.manager.close").string,
                close.x + close.width * 0.5f,
                close.y + close.height * 0.5f,
                0.80f,
                0xFFFFFFFF.toInt(),
                false
            )
        }
    }

    private fun renderKeyboardPanel(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        RadialRenderUtils.drawSoftCard(
            guiGraphics = guiGraphics,
            x = kbPanelX,
            y = kbPanelY,
            width = kbPanelW,
            height = kbPanelH,
            fillColor = 0xE60D1320.toInt(),
            borderColor = 0xFF334155.toInt()
        )

        val transfer = pendingModifierTransfer
        val hasCustomMod = keyboardState.modifierFilter.isCustom
        for (tab in filterTabs) {
            val selected = if (tab.isCustomPill) {
                hasCustomMod
            } else {
                !hasCustomMod && tab.modifier == keyboardState.selectedModifier
            }
            val hovered = keyContextMenu == null && tab.contains(mouseX.toDouble(), mouseY.toDouble())
            val resolvedTab = resolveTabFilterAndLabel(tab)
            val isTransferSourceTab = transfer != null && resolvedTab != null && resolvedTab.first.isSameModifier(transfer.sourceFilter)
            val isTransferTargetTab = transfer != null && resolvedTab != null && !isTransferSourceTab

            val fill = when {
                isTransferSourceTab -> 0xFF581C87.toInt()
                isTransferTargetTab && hovered -> if (transfer!!.swap) 0xFF78350F.toInt() else 0xFF0C4A6E.toInt()
                isTransferTargetTab -> 0xFF1E293B.toInt()
                tab.isCustomPill && selected -> 0xFF6D28D9.toInt()
                selected -> 0xFF1D4ED8.toInt()
                hovered -> 0xFF283548.toInt()
                else -> 0xFF192130.toInt()
            }
            val border = when {
                isTransferSourceTab -> 0xFFC084FC.toInt()
                isTransferTargetTab && hovered -> if (transfer!!.swap) 0xFFFBBF24.toInt() else 0xFF38BDF8.toInt()
                isTransferTargetTab -> if (transfer!!.swap) 0x99F59E0B.toInt() else 0x9938BDF8.toInt()
                tab.isCustomPill && selected -> 0xFFC084FC.toInt()
                selected -> 0xFF60A5FA.toInt()
                tab.conflictCount > 0 -> if (hovered) 0xCCEF4444.toInt() else 0x88EF4444.toInt()
                hovered -> 0xFF64748B.toInt()
                else -> 0xFF334155.toInt()
            }
            RadialRenderUtils.drawPanel(guiGraphics, tab.x, tab.y, tab.width, tab.height, fill, border)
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
                val baseColor = if (selected) 0xFFFFFFFF.toInt() else 0xFFCBD5E1.toInt()
                val badgeColor = if (selected) 0xFFFEE2E2.toInt() else 0xFFFCA5A5.toInt()
                guiGraphics.pose().pushPose()
                guiGraphics.pose().translate(startX, textY, 0f)
                guiGraphics.pose().scale(fitTabScale, fitTabScale, 1f)
                guiGraphics.drawString(font, clippedBase, 0, 0, baseColor, false)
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
                    tab.y + tab.height * 0.5f + 0.5f,
                    fitTabScale,
                    if (selected || isTransferSourceTab || (isTransferTargetTab && hovered)) 0xFFFFFFFF.toInt() else 0xFFCBD5E1.toInt(),
                    false
                )
            }
        }

        // Quick filter bar directly beneath modifier tabs
        for (qfTab in quickFilterTabs) {
            val qSelected = quickFilter == qfTab.filter
            val qHovered = keyContextMenu == null && transfer == null && qfTab.contains(mouseX.toDouble(), mouseY.toDouble())
            val qFill = when {
                qSelected && qfTab.filter == QuickVisualFilter.CONFLICTS -> 0xFF7F1D1D.toInt()
                qSelected && qfTab.filter == QuickVisualFilter.CHORDS -> 0xFF581C87.toInt()
                qSelected && qfTab.filter == QuickVisualFilter.IGNORED -> 0xFF78350F.toInt()
                qSelected -> 0xFF1E3A8A.toInt()
                qHovered -> 0xFF233044.toInt()
                else -> 0xFF141B29.toInt()
            }
            val qBorder = when {
                qSelected && qfTab.filter == QuickVisualFilter.CONFLICTS -> 0xFFF87171.toInt()
                qSelected && qfTab.filter == QuickVisualFilter.CHORDS -> 0xFFC084FC.toInt()
                qSelected && qfTab.filter == QuickVisualFilter.IGNORED -> 0xFFFBBF24.toInt()
                qSelected -> 0xFF60A5FA.toInt()
                qHovered -> 0xFF64748B.toInt()
                else -> 0xFF283548.toInt()
            }
            RadialRenderUtils.drawPanel(guiGraphics, qfTab.x, qfTab.y, qfTab.width, qfTab.height, qFill, qBorder)
            val qScale = ((qfTab.width - 4).toFloat() / font.width(qfTab.label).coerceAtLeast(1).toFloat())
                .coerceIn(0.50f, 0.72f)
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics,
                font,
                RadialRenderUtils.ellipsize(font, qfTab.label, ((qfTab.width - 4) / qScale).toInt().coerceAtLeast(8)),
                qfTab.x + qfTab.width * 0.5f,
                qfTab.y + qfTab.height * 0.5f + 0.5f,
                qScale,
                if (qSelected) 0xFFFFFFFF.toInt() else 0xFF94A3B8.toInt(),
                false
            )
        }

        // Subtle Mouse Block container backdrop
        if (mouseBlockBoxW > 0 && mouseBlockBoxH > 0) {
            RadialRenderUtils.drawPanel(
                guiGraphics,
                mouseBlockBoxX,
                mouseBlockBoxY,
                mouseBlockBoxW,
                mouseBlockBoxH,
                0x55141C2E.toInt(),
                0x66334155.toInt()
            )
        }

        // Search pulse animation phase
        val pulseAlpha = (140 + (115 * (0.5 + 0.5 * sin(System.currentTimeMillis() / 160.0)))).roundToInt()
            .coerceIn(90, 255)
        val pulseColor = (pulseAlpha shl 24) or 0x38BDF8

        val dragSource = activeDragSource
        val shiftHeld = hasShiftDown()
        val activeCustomMod = keyboardState.customModifierKey

        for (kr in keyRects) {
            val cell = keyboardState.getCellState(kr.keyDef.inputId) ?: continue
            val hovered = keyContextMenu == null && kr.contains(mouseX.toDouble(), mouseY.toDouble())
            val isSelected = selectedInputId == kr.keyDef.inputId
            val isSearchHit = kr.keyDef.inputId in matchingSearchKeys
            val isDragSource = dragSource?.keyDef?.inputId == kr.keyDef.inputId
            val isCustomModSource = activeCustomMod != null &&
                !activeCustomMod.isUnknown &&
                activeCustomMod.type == kr.keyDef.inputType &&
                activeCustomMod.value == kr.keyDef.glfwCode
            val isDragTarget = dragSource != null &&
                !isDragSource &&
                VirtualKeyboardState.isKeyCompatibleWithModifier(
                    KeyboardKeyInfoResolver.toKeyCode(kr.keyDef),
                    keyboardState.modifierFilter
                ) &&
                hovered

            val keyCodeForTransfer = if (transfer != null) KeyboardKeyInfoResolver.toKeyCode(kr.keyDef) else null
            val transferKeyFilter = if (keyCodeForTransfer != null) VirtualKeyboardState.modifierFilterForKey(keyCodeForTransfer) else null
            val isEsc = kr.keyDef.inputType == KeyInputType.KEYBOARD && kr.keyDef.glfwCode == GLFW.GLFW_KEY_ESCAPE
            val isTransferSourceKey = transfer != null && transferKeyFilter != null && transferKeyFilter.isSameModifier(transfer.sourceFilter)
            val isTransferTargetKey = transfer != null && !isEsc && !isTransferSourceKey && hovered

            val hasModifierHighlight = cell.isModifierInUse || cell.isActiveModifierFilter || isCustomModSource
            val (primaryFill, primaryBorder, baseTextColor) = resolveKeyColors(cell, hovered, isSelected)
            val modFill = if (hovered) RadialRenderUtils.KEY_MODIFIER_FILL_HOVER else RadialRenderUtils.KEY_MODIFIER_FILL
            val modBorder = if (isSelected) {
                RadialRenderUtils.KEY_SELECTED_BORDER
            } else if (hovered) {
                RadialRenderUtils.KEY_MODIFIER_BORDER_HOVER
            } else {
                RadialRenderUtils.KEY_MODIFIER_BORDER
            }

            val isDualSplit = hasModifierHighlight && cell.status != VirtualKeyStatus.FREE
            val textColor = if (isDualSplit) {
                RadialRenderUtils.drawDiagonalSplitPanel(
                    guiGraphics = guiGraphics,
                    x = kr.x,
                    y = kr.y,
                    width = kr.width,
                    height = kr.height,
                    topLeftFill = primaryFill,
                    bottomRightFill = modFill,
                    topLeftBorder = primaryBorder,
                    bottomRightBorder = modBorder
                )
                0xFFFFFFFF.toInt()
            } else if (hasModifierHighlight) {
                val pureModFill = if (hovered) RadialRenderUtils.KEY_MODIFIER_FILL_HOVER else RadialRenderUtils.KEY_MODIFIER_PURE_FILL
                val pureModBorder = if (isSelected) RadialRenderUtils.KEY_SELECTED_BORDER else modBorder
                RadialRenderUtils.drawPanel(guiGraphics, kr.x, kr.y, kr.width, kr.height, pureModFill, pureModBorder)
                RadialRenderUtils.KEY_MODIFIER_PURE_TEXT
            } else {
                RadialRenderUtils.drawPanel(guiGraphics, kr.x, kr.y, kr.width, kr.height, primaryFill, primaryBorder)
                baseTextColor
            }

            if (isSelected) {
                guiGraphics.renderOutline(kr.x + 1, kr.y + 1, kr.width - 2, kr.height - 2, RadialRenderUtils.KEY_SELECTED_BORDER)
            } else if (isCustomModSource || cell.isActiveModifierFilter) {
                guiGraphics.renderOutline(kr.x, kr.y, kr.width, kr.height, RadialRenderUtils.KEY_MODIFIER_BORDER_HOVER)
            }
            if (isSearchHit) {
                guiGraphics.renderOutline(kr.x, kr.y, kr.width, kr.height, pulseColor)
                if (kr.width > 8 && kr.height > 8) {
                    guiGraphics.renderOutline(kr.x + 1, kr.y + 1, kr.width - 2, kr.height - 2, pulseColor)
                }
            }
            if (isTransferSourceKey) {
                guiGraphics.renderOutline(kr.x, kr.y, kr.width, kr.height, 0xFFC084FC.toInt())
            } else if (isTransferTargetKey) {
                val targetBorder = if (transfer!!.swap) 0xFFF59E0B.toInt() else 0xFF38BDF8.toInt()
                guiGraphics.renderOutline(kr.x, kr.y, kr.width, kr.height, targetBorder)
                if (kr.width > 4 && kr.height > 4) {
                    guiGraphics.renderOutline(kr.x + 1, kr.y + 1, kr.width - 2, kr.height - 2, targetBorder)
                }
            }
            if (isDragTarget) {
                val targetBorder = if (shiftHeld) 0xFFF59E0B.toInt() else 0xFF38BDF8.toInt()
                guiGraphics.renderOutline(kr.x, kr.y, kr.width, kr.height, targetBorder)
                guiGraphics.renderOutline(kr.x + 1, kr.y + 1, kr.width - 2, kr.height - 2, targetBorder)
            } else if (isDragSource) {
                guiGraphics.fill(kr.x, kr.y, kr.x + kr.width, kr.y + kr.height, 0x60000000)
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
                kr.y + kr.height * 0.5f + 0.5f,
                fitScale,
                textColor,
                isDualSplit
            )

            // Small binding count indicator for multi-bound keys
            val count = cell.allBindingsForKeyAndModifier.size
            if (count >= 2 && kr.width >= 14 && kr.height >= 13) {
                val badgeColor = if (cell.status == VirtualKeyStatus.CONFLICT) 0xFFFCA5A5.toInt() else 0xFF99F6E4.toInt()
                RadialRenderUtils.drawScaledCenteredText(
                    guiGraphics,
                    font,
                    count.toString(),
                    kr.x + kr.width - 3.5f,
                    kr.y + 3.5f,
                    0.50f,
                    badgeColor,
                    false
                )
            }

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
                !isSearchHit
            ) {
                guiGraphics.fill(
                    kr.x,
                    kr.y,
                    kr.x + kr.width,
                    kr.y + kr.height,
                    if (hovered || isSelected) 0x48090D16 else 0x8C090D16.toInt()
                )
            }
        }

        // Legend + highlighted interaction hints inside softly outlined footer box
        val pad = if (kbPanelW < 420) 5 else 8
        val stackedFooter = kbPanelW < 580
        val footerH = if (stackedFooter) 24 else 16
        val footerX = kbPanelX + pad
        val footerW = kbPanelW - pad * 2
        val footerY = kbPanelY + kbPanelH - pad - footerH

        RadialRenderUtils.drawPanel(
            guiGraphics = guiGraphics,
            x = footerX,
            y = footerY,
            width = footerW,
            height = footerH,
            fillColor = 0xCC111A2B.toInt(),
            borderColor = 0x9938BDF8.toInt()
        )

        val legendY = footerY + (if (stackedFooter) 2 else 3)
        val legendEndX = drawLegendRow(guiGraphics, footerX + 5, legendY, footerW - 10)

        val hintScale = if (footerW < 420) 0.68f else 0.75f
        val hintStartX = if (stackedFooter) footerX + 5 else legendEndX + 8
        val hintY = if (stackedFooter) footerY + 13 else footerY + 4
        val availHintW = (footerX + footerW - 5 - hintStartX).coerceAtLeast(0)
        if (availHintW >= 60) {
            drawHighlightedFooterHints(guiGraphics, hintStartX, hintY, availHintW, hintScale, !stackedFooter)
        }
    }

    private fun drawHighlightedFooterHints(
        guiGraphics: GuiGraphics,
        startX: Int,
        y: Int,
        availWidth: Int,
        scale: Float,
        rightAlign: Boolean
    ) {
        val segments = listOf(
            Component.translatable("easykeybind.manager.hint.drag_key").string to 0xFF38BDF8.toInt(),
            ": ${Component.translatable("easykeybind.manager.hint.drag_desc").string}" to 0xFFE2E8F0.toInt(),
            "  |  " to 0xFF64748B.toInt(),
            Component.translatable("easykeybind.manager.hint.swap_key").string to 0xFFFBBF24.toInt(),
            ": ${Component.translatable("easykeybind.manager.hint.swap_desc").string}" to 0xFFE2E8F0.toInt(),
            "  |  " to 0xFF64748B.toInt(),
            Component.translatable("easykeybind.manager.hint.opts_key").string to 0xFF38BDF8.toInt(),
            ": ${Component.translatable("easykeybind.manager.hint.opts_desc").string}" to 0xFFE2E8F0.toInt()
        )
        val totalScaledW = segments.sumOf { font.width(it.first) } * scale
        val drawScale = if (totalScaledW > availWidth) {
            (scale * (availWidth / totalScaledW)).coerceAtLeast(0.54f)
        } else {
            scale
        }
        val finalW = segments.sumOf { font.width(it.first) } * drawScale
        val drawX = if (rightAlign && finalW < availWidth) {
            startX + (availWidth - finalW)
        } else {
            startX.toFloat()
        }

        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(drawX, y.toFloat(), 0f)
        guiGraphics.pose().scale(drawScale, drawScale, 1f)
        var cursorX = 0
        val maxRawX = (availWidth / drawScale).toInt()
        for ((text, color) in segments) {
            val remaining = maxRawX - cursorX
            if (remaining <= 4) break
            val clipped = RadialRenderUtils.ellipsize(font, text, remaining)
            guiGraphics.drawString(font, clipped, cursorX, 0, color, true)
            cursorX += font.width(clipped)
        }
        guiGraphics.pose().popPose()
    }

    private fun renderInspectorPanel(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        inspectorClickRegions.clear()
        soloDeferBadgeRect = null

        RadialRenderUtils.drawSoftCard(
            guiGraphics = guiGraphics,
            x = inspX,
            y = inspY,
            width = inspW,
            height = inspH,
            fillColor = 0xE60D1320.toInt(),
            borderColor = 0xFF334155.toInt()
        )

        val pad = 8
        val innerW = inspW - pad * 2
        val selId = selectedInputId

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
        val comboTitle = keyboardState.modifierFilter.formatWithKey(kr.info.displayTitle)
        val clippedTitle = RadialRenderUtils.ellipsize(
            font,
            comboTitle,
            if (isModHeaderHighlight) innerW else innerW - 76
        )
        guiGraphics.drawString(
            font,
            Component.literal(clippedTitle).withStyle(ChatFormatting.BOLD),
            inspX + pad,
            curY,
            if (isModHeaderHighlight) 0xFFD8B4FE.toInt() else 0xFFF8FAFC.toInt(),
            true
        )

        // "+ Vincular Ação" / "Voltar" toggle button at top-right of inspector header (hidden when key itself is incompatible with active modifier)
        if (isModifierCompatible) {
            val btnLabel = if (isBindPickerOpen) {
                Component.translatable("easykeybind.manager.back").string
            } else {
                Component.translatable("easykeybind.manager.bind_new").string
            }
            val btnW = (font.width(btnLabel) * 0.80f).roundToInt().coerceIn(50, 110) + 10
            val btnH = 14
            val btnX = inspX + inspW - pad - btnW
            val btnY = curY - 2
            val btnHover = mouseX >= btnX && mouseX <= btnX + btnW && mouseY >= btnY && mouseY <= btnY + btnH
            RadialRenderUtils.drawPanel(
                guiGraphics,
                btnX,
                btnY,
                btnW,
                btnH,
                if (isBindPickerOpen) (if (btnHover) 0xFF334155.toInt() else 0xFF1E293B.toInt())
                else (if (btnHover) 0xFF0284C7.toInt() else 0xFF0369A1.toInt()),
                if (isBindPickerOpen) 0xFF64748B.toInt() else 0xFF38BDF8.toInt()
            )
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics,
                font,
                btnLabel,
                btnX + btnW * 0.5f,
                btnY + btnH * 0.5f,
                0.78f,
                0xFFFFFFFF.toInt(),
                false
            )
            inspectorClickRegions += ClickRegion(btnX, btnY, btnW, btnH) {
                isBindPickerOpen = !isBindPickerOpen
                inspectorScrollOffset = 0
            }
        } else {
            isBindPickerOpen = false
        }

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
            VirtualKeyStatus.FREE -> 0xFF94A3B8.toInt()
            VirtualKeyStatus.IN_USE -> 0xFF2DD4BF.toInt()
            VirtualKeyStatus.CONFLICT -> 0xFFF87171.toInt()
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
            val badgeHovered = mouseX >= badgeX && mouseX <= badgeX + innerW &&
                mouseY >= curY && mouseY <= curY + badgeH
            RadialRenderUtils.drawPanel(
                guiGraphics,
                badgeX,
                curY,
                innerW,
                badgeH,
                if (badgeHovered) 0xCC4C1D95.toInt() else 0xAA3B1554.toInt(),
                if (badgeHovered) 0xFFFBBF24.toInt() else 0xFFA855F7.toInt()
            )
            val badgeText = RadialRenderUtils.ellipsize(
                font,
                "⚡ ${Component.translatable("easykeybind.manager.chord_solo_defer_badge").string}",
                ((innerW - 8) / 0.72f).toInt().coerceAtLeast(40)
            )
            RadialRenderUtils.drawScaledCenteredText(
                guiGraphics,
                font,
                badgeText,
                badgeX + innerW * 0.5f,
                curY + badgeH * 0.5f,
                0.72f,
                0xFFFDE68A.toInt(),
                false
            )
            soloDeferBadgeRect = ClickRegion(badgeX, curY, innerW, badgeH) {}
            curY += badgeH + 3
        }

        guiGraphics.fill(inspX + pad, curY, inspX + inspW - pad, curY + 1, 0xFF243044.toInt())
        curY += 5

        inspListTop = curY
        inspListBottom = inspY + inspH - pad
        if (inspListBottom <= inspListTop + 10) return

        guiGraphics.enableScissor(inspX + 2, inspListTop, inspX + inspW - 2, inspListBottom)

        if (isBindPickerOpen) {
            renderBindPickerList(guiGraphics, mouseX, mouseY, kr, pad, innerW)
        } else {
            renderBoundActionsList(guiGraphics, mouseX, mouseY, cell, pad, innerW)
        }

        guiGraphics.disableScissor()
    }

    private fun renderBoundActionsList(
        guiGraphics: GuiGraphics,
        mouseX: Int,
        mouseY: Int,
        cell: VirtualKeyCellState,
        pad: Int,
        innerW: Int
    ) {
        val bindings = cell.allBindingsForKeyAndModifier
        if (bindings.isEmpty()) {
            inspectorMaxScroll = 0
            inspectorScrollOffset = 0
            val emptyMsg = Component.translatable("easykeybind.manager.empty_key").string
            val wrapped = font.split(Component.literal(emptyMsg), (innerW / 0.82f).toInt().coerceAtLeast(80))
            var ty = inspListTop + 6
            for (line in wrapped) {
                guiGraphics.pose().pushPose()
                guiGraphics.pose().translate((inspX + pad).toFloat(), ty.toFloat(), 0f)
                guiGraphics.pose().scale(0.82f, 0.82f, 1f)
                guiGraphics.drawString(font, line, 0, 0, 0xFF94A3B8.toInt(), false)
                guiGraphics.pose().popPose()
                ty += 10
            }
            return
        }

        val rowH = 54
        val rowGap = 4
        val contentH = bindings.size * (rowH + rowGap) - rowGap
        val viewH = inspListBottom - inspListTop
        inspectorMaxScroll = (contentH - viewH).coerceAtLeast(0)
        inspectorScrollOffset = inspectorScrollOffset.coerceIn(0, inspectorMaxScroll)

        var y = inspListTop - inspectorScrollOffset
        for (b in bindings) {
            if (y + rowH >= inspListTop && y <= inspListBottom) {
                val cardX = inspX + pad
                RadialRenderUtils.drawPanel(
                    guiGraphics,
                    cardX,
                    y,
                    innerW,
                    rowH,
                    0xCC141E30.toInt(),
                    0xFF283548.toInt()
                )

                val icon = ModIconCache.getIcon(b.modId)
                RadialRenderUtils.drawInscribedModIcon(guiGraphics, icon, cardX + 12, y + 12, 16, 16, 1.0f)

                val actionText = Component.translatable(b.id).string
                val clippedName = RadialRenderUtils.ellipsize(font, actionText, innerW - 30)
                guiGraphics.drawString(font, clippedName, cardX + 24, y + 4, 0xFFF1F5F9.toInt(), false)

                val ignoredSuffix = if (b.isIgnored) " • ${Component.translatable("easykeybind.tag.ignored").string}" else ""
                val sub = RadialRenderUtils.ellipsize(
                    font,
                    "${b.modDisplayName} • ${b.contextLabel}$ignoredSuffix",
                    ((innerW - 30) / 0.76f).toInt()
                )
                guiGraphics.pose().pushPose()
                guiGraphics.pose().translate((cardX + 24).toFloat(), (y + 14).toFloat(), 0f)
                guiGraphics.pose().scale(0.76f, 0.76f, 1f)
                guiGraphics.drawString(
                    font,
                    sub,
                    0,
                    0,
                    if (b.isIgnored) 0xFFFBBF24.toInt() else 0xFF7DD3FC.toInt(),
                    false
                )
                guiGraphics.pose().popPose()

                // Row 1 buttons: Unbind | Reset Default
                val btnH = 12
                val btnY1 = y + 25
                val unbindLabel = Component.translatable("easykeybind.manager.btn.unbind").string
                val resetLabel = Component.translatable("easykeybind.manager.btn.reset").string
                val btnW = ((innerW - 12) / 2).coerceIn(50, 140)

                val unbindX = cardX + 4
                val unbindHover = mouseX >= unbindX && mouseX <= unbindX + btnW &&
                    mouseY >= btnY1 && mouseY <= btnY1 + btnH &&
                    mouseY in inspListTop..inspListBottom
                RadialRenderUtils.drawPanel(
                    guiGraphics,
                    unbindX,
                    btnY1,
                    btnW,
                    btnH,
                    if (unbindHover) 0xFF7F1D1D.toInt() else 0xFF3F1D24.toInt(),
                    if (unbindHover) 0xFFF87171.toInt() else 0xFF7F1D1D.toInt()
                )
                RadialRenderUtils.drawScaledCenteredText(
                    guiGraphics,
                    font,
                    RadialRenderUtils.ellipsize(font, unbindLabel, ((btnW - 4) / 0.72f).toInt()),
                    unbindX + btnW * 0.5f,
                    btnY1 + btnH * 0.5f,
                    0.72f,
                    0xFFFCA5A5.toInt(),
                    false
                )
                registerScrollClippedClick(unbindX, btnY1, btnW, btnH) {
                    bridge.unbind(b.id)
                    refreshData()
                }

                val resetX = unbindX + btnW + 4
                val resetHover = mouseX >= resetX && mouseX <= resetX + btnW &&
                    mouseY >= btnY1 && mouseY <= btnY1 + btnH &&
                    mouseY in inspListTop..inspListBottom
                RadialRenderUtils.drawPanel(
                    guiGraphics,
                    resetX,
                    btnY1,
                    btnW,
                    btnH,
                    if (resetHover) 0xFF1E3A5F.toInt() else 0xFF162235.toInt(),
                    if (resetHover) 0xFF38BDF8.toInt() else 0xFF334155.toInt()
                )
                RadialRenderUtils.drawScaledCenteredText(
                    guiGraphics,
                    font,
                    RadialRenderUtils.ellipsize(font, resetLabel, ((btnW - 4) / 0.72f).toInt()),
                    resetX + btnW * 0.5f,
                    btnY1 + btnH * 0.5f,
                    0.72f,
                    if (b.isDefault) 0xFF94A3B8.toInt() else 0xFF7DD3FC.toInt(),
                    false
                )
                registerScrollClippedClick(resetX, btnY1, btnW, btnH) {
                    bridge.resetToDefault(b.id)
                    refreshData()
                }

                // Row 2 button: Ignorar no Radial / Ativar no Radial (disabled for OPEN_MANAGER_KEY)
                val canIgnore = b.id != KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID
                val btnY2 = y + 39
                val toggleX = cardX + 4
                val toggleW = innerW - 8
                val toggleHover = canIgnore && mouseX >= toggleX && mouseX <= toggleX + toggleW &&
                    mouseY >= btnY2 && mouseY <= btnY2 + btnH &&
                    mouseY in inspListTop..inspListBottom
                val toggleLabel = Component.translatable(
                    if (b.isIgnored) "easykeybind.manager.btn.enable_radial" else "easykeybind.manager.btn.ignore_radial"
                ).string
                val toggleFill = when {
                    !canIgnore -> 0xFF1A2230.toInt()
                    b.isIgnored -> if (toggleHover) 0xFF115E59.toInt() else 0xFF0F3D34.toInt()
                    else -> if (toggleHover) 0xFF78350F.toInt() else 0xFF45270E.toInt()
                }
                val toggleBorder = when {
                    !canIgnore -> 0xFF334155.toInt()
                    b.isIgnored -> if (toggleHover) 0xFF5EEAD4.toInt() else 0xFF2DD4BF.toInt()
                    else -> if (toggleHover) 0xFFFBBF24.toInt() else 0xFFD97706.toInt()
                }
                val toggleTextColor = when {
                    !canIgnore -> 0xFF64748B.toInt()
                    b.isIgnored -> 0xFFCCFBF1.toInt()
                    else -> 0xFFFDE68A.toInt()
                }
                RadialRenderUtils.drawPanel(guiGraphics, toggleX, btnY2, toggleW, btnH, toggleFill, toggleBorder)
                RadialRenderUtils.drawScaledCenteredText(
                    guiGraphics,
                    font,
                    RadialRenderUtils.ellipsize(font, toggleLabel, ((toggleW - 6) / 0.74f).toInt()),
                    toggleX + toggleW * 0.5f,
                    btnY2 + btnH * 0.5f,
                    0.74f,
                    toggleTextColor,
                    false
                )
                if (canIgnore) {
                    registerScrollClippedClick(toggleX, btnY2, toggleW, btnH) {
                        bridge.setIgnored(b.id, !b.isIgnored)
                        refreshData()
                    }
                }
            }
            y += rowH + rowGap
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

        val rowH = 24
        val rowGap = 3
        val contentH = sorted.size * (rowH + rowGap)
        val viewH = inspListBottom - inspListTop
        inspectorMaxScroll = (contentH - viewH).coerceAtLeast(0)
        inspectorScrollOffset = inspectorScrollOffset.coerceIn(0, inspectorMaxScroll)

        var y = inspListTop - inspectorScrollOffset
        for (b in sorted) {
            if (y + rowH >= inspListTop && y <= inspListBottom) {
                val cardX = inspX + pad
                val hovered = mouseX >= cardX && mouseX <= cardX + innerW &&
                    mouseY >= y && mouseY <= y + rowH &&
                    mouseY in inspListTop..inspListBottom
                RadialRenderUtils.drawPanel(
                    guiGraphics,
                    cardX,
                    y,
                    innerW,
                    rowH,
                    if (hovered) 0xDD1E3A5F.toInt() else 0xBB141E30.toInt(),
                    if (hovered) 0xFF38BDF8.toInt() else 0xFF283548.toInt()
                )

                val icon = ModIconCache.getIcon(b.modId)
                RadialRenderUtils.drawInscribedModIcon(guiGraphics, icon, cardX + 10, y + rowH / 2, 14, 14, 1.0f)

                val name = RadialRenderUtils.ellipsize(font, Component.translatable(b.id).string, innerW - 26)
                guiGraphics.drawString(font, name, cardX + 20, y + 3, 0xFFF1F5F9.toInt(), false)

                val curBind = if (b.key.isUnknown) {
                    KeyboardKeyInfoResolver.safeGetInputKeyDisplayName(com.mojang.blaze3d.platform.InputConstants.UNKNOWN)
                } else {
                    b.formatCombo()
                }
                val sub = RadialRenderUtils.ellipsize(
                    font,
                    "${b.modDisplayName} [$curBind]",
                    ((innerW - 24) / 0.74f).toInt()
                )
                guiGraphics.pose().pushPose()
                guiGraphics.pose().translate((cardX + 20).toFloat(), (y + 13).toFloat(), 0f)
                guiGraphics.pose().scale(0.74f, 0.74f, 1f)
                guiGraphics.drawString(font, sub, 0, 0, 0xFF94A3B8.toInt(), false)
                guiGraphics.pose().popPose()

                registerScrollClippedClick(cardX, y, innerW, rowH) {
                    val keyCode = KeyboardKeyInfoResolver.toKeyCode(targetKey.keyDef)
                    val customMod = keyboardState.customModifierKey
                    val stdMod = if (customMod != null && !customMod.isUnknown) KeyModifierType.NONE else keyboardState.selectedModifier
                    bridge.rebind(b.id, keyCode, stdMod, customMod)
                    isBindPickerOpen = false
                    inspectorScrollOffset = 0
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
        val headerTitle = if (searchQuery.isNotBlank()) {
            Component.translatable("easykeybind.manager.search_results", matchingSearchBindings.size).string
        } else {
            Component.translatable("easykeybind.manager.overview_title").string
        }
        guiGraphics.drawString(
            font,
            RadialRenderUtils.ellipsize(font, headerTitle, innerW),
            inspX + pad,
            curY,
            0xFFF8FAFC.toInt(),
            true
        )
        curY += 13
        guiGraphics.fill(inspX + pad, curY, inspX + inspW - pad, curY + 1, 0xFF243044.toInt())
        curY += 5

        inspListTop = curY
        inspListBottom = inspY + inspH - pad
        if (inspListBottom <= inspListTop + 10) return

        guiGraphics.enableScissor(inspX + 2, inspListTop, inspX + inspW - 2, inspListBottom)

        if (searchQuery.isNotBlank()) {
            val rowH = 24
            val rowGap = 3
            val contentH = matchingSearchBindings.size * (rowH + rowGap)
            inspectorMaxScroll = (contentH - (inspListBottom - inspListTop)).coerceAtLeast(0)
            inspectorScrollOffset = inspectorScrollOffset.coerceIn(0, inspectorMaxScroll)

            var y = inspListTop - inspectorScrollOffset
            for (b in matchingSearchBindings) {
                if (y + rowH >= inspListTop && y <= inspListBottom) {
                    val cardX = inspX + pad
                    val hovered = mouseX >= cardX && mouseX <= cardX + innerW &&
                        mouseY >= y && mouseY <= y + rowH &&
                        mouseY in inspListTop..inspListBottom
                    RadialRenderUtils.drawPanel(
                        guiGraphics,
                        cardX,
                        y,
                        innerW,
                        rowH,
                        if (hovered) 0xDD1E3A5F.toInt() else 0xBB141E30.toInt(),
                        if (hovered) 0xFF38BDF8.toInt() else 0xFF283548.toInt()
                    )
                    val icon = ModIconCache.getIcon(b.modId)
                    RadialRenderUtils.drawInscribedModIcon(guiGraphics, icon, cardX + 10, y + rowH / 2, 14, 14, 1.0f)

                    val name = RadialRenderUtils.ellipsize(font, Component.translatable(b.id).string, innerW - 26)
                    guiGraphics.drawString(font, name, cardX + 20, y + 3, 0xFFF1F5F9.toInt(), false)

                    val bindLabel = if (b.key.isUnknown) {
                        KeyboardKeyInfoResolver.safeGetInputKeyDisplayName(com.mojang.blaze3d.platform.InputConstants.UNKNOWN)
                    } else {
                        b.formatCombo()
                    }
                    val sub = RadialRenderUtils.ellipsize(font, "${b.modDisplayName} • $bindLabel", ((innerW - 24) / 0.74f).toInt())
                    guiGraphics.pose().pushPose()
                    guiGraphics.pose().translate((cardX + 20).toFloat(), (y + 13).toFloat(), 0f)
                    guiGraphics.pose().scale(0.74f, 0.74f, 1f)
                    guiGraphics.drawString(font, sub, 0, 0, 0xFF7DD3FC.toInt(), false)
                    guiGraphics.pose().popPose()

                    if (!b.key.isUnknown && (b.key.type == KeyInputType.KEYBOARD || b.key.type == KeyInputType.SCANCODE || b.key.type == KeyInputType.MOUSE)) {
                        registerScrollClippedClick(cardX, y, innerW, rowH) {
                            keyboardState.modifierFilter = ModifierFilter(
                                standard = if (b.hasCustomModifier) KeyModifierType.NONE else b.modifier,
                                customKey = b.customModifier
                            )
                            selectedInputId = VirtualInputId(b.key.type, b.key.value)
                            isBindPickerOpen = false
                            inspectorScrollOffset = 0
                            refreshData()
                        }
                    }
                }
                y += rowH + rowGap
            }
        } else {
            val conflictingCells = keyRects.mapNotNull { kr ->
                val cell = keyboardState.getCellState(kr.keyDef.inputId)
                if (cell != null && cell.status == VirtualKeyStatus.CONFLICT) kr to cell else null
            }

            val rowH = 19
            val rowGap = 2
            val headerOffset = if (conflictingCells.isEmpty()) 28 else 14
            val contentH = headerOffset + conflictingCells.size * (rowH + rowGap)
            inspectorMaxScroll = (contentH - (inspListBottom - inspListTop)).coerceAtLeast(0)
            inspectorScrollOffset = inspectorScrollOffset.coerceIn(0, inspectorMaxScroll)

            var y = inspListTop - inspectorScrollOffset
            val summaryKey = if (conflictingCells.isEmpty()) {
                "easykeybind.manager.no_conflicts"
            } else {
                "easykeybind.manager.conflicts_found"
            }
            val summaryColor = if (conflictingCells.isEmpty()) 0xFF34D399.toInt() else 0xFFFCA5A5.toInt()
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
                    guiGraphics.drawString(font, line, 0, 0, 0xFF94A3B8.toInt(), false)
                    guiGraphics.pose().popPose()
                    y += 10
                }
            } else {
                for ((kr, cell) in conflictingCells) {
                    if (y + rowH >= inspListTop && y <= inspListBottom) {
                        val cardX = inspX + pad
                        val hovered = mouseX >= cardX && mouseX <= cardX + innerW &&
                            mouseY >= y && mouseY <= y + rowH &&
                            mouseY in inspListTop..inspListBottom
                        RadialRenderUtils.drawPanel(
                            guiGraphics,
                            cardX,
                            y,
                            innerW,
                            rowH,
                            if (hovered) 0xCC7F1D1D.toInt() else 0xAA3F1519.toInt(),
                            if (hovered) 0xFFFB923C.toInt() else 0xFF991B1B.toInt()
                        )

                        val countText = cell.allBindingsForKeyAndModifier.size.toString()
                        val badgeW = max(14, (font.width(countText) * 0.68f).roundToInt() + 7)
                        val badgeH = 9
                        val badgeX = cardX + innerW - badgeW - 4
                        val badgeY = y + 2
                        RadialRenderUtils.drawPanel(
                            guiGraphics,
                            badgeX,
                            badgeY,
                            badgeW,
                            badgeH,
                            0xFF991B1B.toInt(),
                            0xFFEF4444.toInt()
                        )
                        RadialRenderUtils.drawScaledCenteredText(
                            guiGraphics,
                            font,
                            countText,
                            badgeX + badgeW * 0.5f,
                            badgeY + badgeH * 0.5f + 0.5f,
                            0.68f,
                            0xFFFFE4E6.toInt(),
                            false
                        )

                        val keyLabel = RadialRenderUtils.ellipsize(
                            font,
                            keyboardState.modifierFilter.formatWithKey(kr.info.displayTitle),
                            ((innerW - badgeW - 12) / 0.82f).toInt().coerceAtLeast(16)
                        )
                        guiGraphics.pose().pushPose()
                        guiGraphics.pose().translate((cardX + 5).toFloat(), (y + 2).toFloat(), 0f)
                        guiGraphics.pose().scale(0.82f, 0.82f, 1f)
                        guiGraphics.drawString(font, keyLabel, 0, 0, 0xFFFFF1F2.toInt(), false)
                        guiGraphics.pose().popPose()

                        val actionSummaryRaw = cell.allBindingsForKeyAndModifier
                            .sortedBy { it.isIgnored }
                            .joinToString(", ") { Component.translatable(it.id).string }
                        val actionSummary = RadialRenderUtils.ellipsize(
                            font,
                            actionSummaryRaw,
                            ((innerW - 10) / 0.68f).toInt().coerceAtLeast(24)
                        )
                        guiGraphics.pose().pushPose()
                        guiGraphics.pose().translate((cardX + 5).toFloat(), (y + 11).toFloat(), 0f)
                        guiGraphics.pose().scale(0.68f, 0.68f, 1f)
                        guiGraphics.drawString(font, actionSummary, 0, 0, 0xFF94A3B8.toInt(), false)
                        guiGraphics.pose().popPose()

                        registerScrollClippedClick(cardX, y, innerW, rowH) {
                            selectedInputId = kr.keyDef.inputId
                            isBindPickerOpen = false
                            inspectorScrollOffset = 0
                        }
                    }
                    y += rowH + rowGap
                }
            }
        }

        guiGraphics.disableScissor()
    }

    private fun registerScrollClippedClick(x: Int, y: Int, w: Int, h: Int, onClick: () -> Unit) {
        val clippedTop = max(y, inspListTop)
        val clippedBottom = min(y + h, inspListBottom)
        if (clippedBottom > clippedTop) {
            inspectorClickRegions += ClickRegion(x, clippedTop, w, clippedBottom - clippedTop, onClick)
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

        // ~75% alpha (0xBF) keycap copy following the cursor
        val ghostFill = if (swapMode) 0xBF451A03.toInt() else 0xBF0C4A6E.toInt()
        val ghostBorder = if (swapMode) 0xBFF59E0B.toInt() else 0xBF38BDF8.toInt()
        val ghostTextColor = if (swapMode) 0xBFFEF3C7.toInt() else 0xBFF8FAFC.toInt()
        RadialRenderUtils.drawPanel(guiGraphics, gx, gy, ghostW, ghostH, ghostFill, ghostBorder)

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
            gy + ghostH * 0.5f + 0.5f,
            fitScale,
            ghostTextColor,
            true
        )

        // Command count badge next to the dragged keycap
        val badgeText = if (swapMode) {
            Component.translatable("easykeybind.manager.drag.swap", count).string
        } else {
            Component.translatable("easykeybind.manager.drag.move", count).string
        }
        val badgeW = (font.width(badgeText) * 0.72f).roundToInt().coerceIn(24, 96) + 8
        val badgeH = 12
        val bx = (gx + ghostW - 4).coerceAtMost(width - badgeW - 4)
        val by = (gy - 6).coerceIn(4, height - badgeH - 4)
        RadialRenderUtils.drawPanel(
            guiGraphics,
            bx,
            by,
            badgeW,
            badgeH,
            0xDF0F172A.toInt(),
            if (swapMode) 0xFFF59E0B.toInt() else 0xFF38BDF8.toInt()
        )
        RadialRenderUtils.drawScaledCenteredText(
            guiGraphics,
            font,
            badgeText,
            bx + badgeW * 0.5f,
            by + badgeH * 0.5f,
            0.70f,
            if (swapMode) 0xFFFCD34D.toInt() else 0xFFBAE6FD.toInt(),
            false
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

        // Soft layered external drop shadow so the popup cleanly floats over the virtual keyboard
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

        // Mini-keycap bevel (skirt + face + specular top edge + border)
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
            component = Component.literal(capTitle).withStyle(ChatFormatting.BOLD),
            centerX = capX + capW * 0.5f,
            centerY = capY + capH * 0.5f - 0.5f,
            scale = capScale,
            color = 0xFFF8FAFC.toInt(),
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
        guiGraphics.fill(x + 6, headerDivY, x + w - 6, headerDivY + 1, 0x33FFFFFF)

        // Logical group dividers
        for (divY in menu.dividerYs) {
            guiGraphics.fill(x + padX, divY, x + w - padX, divY + 1, 0x33FFFFFF)
        }

        // Menu items
        val badgeScale = 0.72f
        val pillH = 11
        for (item in menu.items) {
            val hovered = mouseX >= x + 4 && mouseX <= x + w - 4 &&
                mouseY >= item.y && mouseY < item.y + item.height

            if (hovered && item.enabled) {
                val (hoverFill, hoverBorder, barColor) = when (item.tone) {
                    KeyMenuTone.MODIFIER -> Triple(0x34A855F7, 0x66C49BFF.toInt(), 0xFFC49BFF.toInt())
                    KeyMenuTone.DANGER -> Triple(0x34EF4444, 0x66FF6B6B.toInt(), 0xFFFF6B6B.toInt())
                    KeyMenuTone.STANDARD -> Triple(0x3438BDF8, 0x6660A5FA.toInt(), 0xFF38BDF8.toInt())
                }
                val rx = x + 4
                val ry = item.y
                val rw = w - 8
                val rh = item.height - 1
                guiGraphics.fill(rx, ry, rx + rw, ry + rh, hoverFill)
                guiGraphics.renderOutline(rx, ry, rw, rh, hoverBorder)
                guiGraphics.fill(rx, ry + 1, rx + 2, ry + rh - 1, barColor)
            }

            val textColor = when {
                !item.enabled -> 0xFF5A6577.toInt()
                item.tone == KeyMenuTone.MODIFIER -> if (hovered) 0xFFDEC7FF.toInt() else 0xFFC49BFF.toInt()
                item.tone == KeyMenuTone.DANGER -> if (hovered) 0xFFFF9494.toInt() else 0xFFFF6B6B.toInt()
                else -> if (hovered) 0xFFFFFFFF.toInt() else 0xFFE6EDF3.toInt()
            }

            val pillW = item.badge?.let { max(16, (font.width(it) * badgeScale).roundToInt() + 10) }
            val badgeReserve = pillW?.let { it + 10 } ?: 0
            val maxLabelW = (w - padX * 2 - badgeReserve).coerceAtLeast(24)
            val clipped = RadialRenderUtils.ellipsize(font, item.label, maxLabelW)
            val textY = item.y + (item.height - font.lineHeight) / 2
            guiGraphics.drawString(font, clipped, x + padX, textY, textColor, hovered && item.enabled)

            if (item.badge != null && pillW != null) {
                val pillX = x + w - padX - pillW
                val pillY = item.y + (item.height - pillH) / 2
                val (pillFill, pillBorder, pillTxt) = when {
                    !item.enabled -> Triple(0xFF0E1524.toInt(), 0xFF233044.toInt(), 0xFF5A6577.toInt())
                    item.tone == KeyMenuTone.MODIFIER -> Triple(0xCC1E1433.toInt(), 0x88C49BFF.toInt(), 0xFFDCC2FF.toInt())
                    item.tone == KeyMenuTone.DANGER -> Triple(0xCC2C1116.toInt(), 0x88FF6B6B.toInt(), 0xFFFF9494.toInt())
                    else -> Triple(0xCC0F192B.toInt(), 0x883B6199.toInt(), 0xFFBAE6FD.toInt())
                }
                // Chamfered dark pill badge
                guiGraphics.fill(pillX + 1, pillY, pillX + pillW - 1, pillY + pillH, pillFill)
                guiGraphics.fill(pillX, pillY + 1, pillX + pillW, pillY + pillH - 1, pillFill)
                guiGraphics.fill(pillX + 1, pillY, pillX + pillW - 1, pillY + 1, pillBorder)
                guiGraphics.fill(pillX + 1, pillY + pillH - 1, pillX + pillW - 1, pillY + pillH, pillBorder)
                guiGraphics.fill(pillX, pillY + 1, pillX + 1, pillY + pillH - 1, pillBorder)
                guiGraphics.fill(pillX + pillW - 1, pillY + 1, pillX + pillW, pillY + pillH - 1, pillBorder)

                RadialRenderUtils.drawScaledCenteredText(
                    guiGraphics = guiGraphics,
                    font = font,
                    text = item.badge,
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
                statusFill = 0xFF991B1B.toInt()
                statusBorder = 0xFFEF4444.toInt()
                statusTextColor = 0xFFFFE4E6.toInt()
            }
            VirtualKeyStatus.IN_USE -> {
                statusText = "${sortedBindings.size}"
                statusFill = 0xFF0E7490.toInt()
                statusBorder = 0xFF22D3EE.toInt()
                statusTextColor = 0xFFE0F2FE.toInt()
            }
            VirtualKeyStatus.FREE -> {
                statusText = "MOD"
                statusFill = 0xFF581C87.toInt()
                statusBorder = 0xFFC084FC.toInt()
                statusTextColor = 0xFFF3E8FF.toInt()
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
            val color = if (b.isIgnored) 0xFF94A3B8.toInt() else 0xFF86EFAC.toInt()
            val suffix = if (b.isIgnored) " (${b.modDisplayName}) $ignoredTag" else " (${b.modDisplayName})"
            rowStrings += Triple("• $actionName", color, suffix)
        }
        if (hiddenBindings > 0) {
            rowStrings += Triple(
                Component.translatable("easykeybind.manager.tooltip.more", hiddenBindings).string,
                0xFF64748B.toInt(),
                null
            )
        }

        val modRowStrings = mutableListOf<Pair<String, String>>()
        for (b in shownMods) {
            val combo = b.formatCombo()
            val actionName = Component.translatable(b.id).string
            modRowStrings += ("• $combo" to " ($actionName)")
        }

        val badgeW = max(14, (font.width(statusText) * 0.68f).roundToInt() + 7)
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
            VirtualKeyStatus.CONFLICT -> 0xFFEF4444.toInt()
            VirtualKeyStatus.IN_USE -> 0xFF38BDF8.toInt()
            VirtualKeyStatus.FREE -> 0xFFC084FC.toInt()
        }

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 450f)

        RadialRenderUtils.drawSoftCard(
            guiGraphics = guiGraphics,
            x = cx,
            y = cy,
            width = cardW,
            height = cardH,
            fillColor = 0xF20B111E.toInt(),
            borderColor = cardBorder
        )

        val clippedTitle = RadialRenderUtils.ellipsize(
            font,
            keyTitle,
            ((cardW - pad * 2 - badgeW - 6) / headerScale).toInt().coerceAtLeast(16)
        )
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate((cx + pad).toFloat(), (cy + pad).toFloat(), 0f)
        guiGraphics.pose().scale(headerScale, headerScale, 1f)
        guiGraphics.drawString(font, clippedTitle, 0, 0, 0xFFF8FAFC.toInt(), false)
        guiGraphics.pose().popPose()

        val badgeX = cx + cardW - pad - badgeW
        val badgeY = cy + pad - 1
        RadialRenderUtils.drawPanel(guiGraphics, badgeX, badgeY, badgeW, 9, statusFill, statusBorder)
        RadialRenderUtils.drawScaledCenteredText(
            guiGraphics,
            font,
            statusText,
            badgeX + badgeW * 0.5f,
            badgeY + 5f,
            0.66f,
            statusTextColor,
            false
        )

        var ry = cy + pad + 11
        guiGraphics.fill(cx + pad, ry, cx + cardW - pad, ry + 1, 0xFF283548.toInt())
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

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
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
            clearSearchRect?.let {
                if (it.contains(mouseX, mouseY)) {
                    it.onClick()
                    return true
                }
            }

            if (super.mouseClicked(mouseX, mouseY, button)) {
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
                    inspectorScrollOffset = 0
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

            // Inspector clickable items
            for (region in inspectorClickRegions) {
                if (region.contains(mouseX, mouseY)) {
                    region.onClick()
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
        if (pendingModifierTransfer != null) return true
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
        if (pendingModifierTransfer != null) return true
        if (button == 0) {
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
                        inspectorScrollOffset = 0
                        refreshData()
                    }
                }
                return true
            } else if (pending != null && pending.contains(mouseX, mouseY)) {
                selectedInputId = pending.keyDef.inputId
                isBindPickerOpen = false
                inspectorScrollOffset = 0
                return true
            }
        }
        return super.mouseReleased(mouseX, mouseY, button)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        if (mouseX >= inspX && mouseX <= inspX + inspW && mouseY >= inspY && mouseY <= inspY + inspH) {
            val delta = (-scrollY * 18).roundToInt()
            inspectorScrollOffset = (inspectorScrollOffset + delta).coerceIn(0, inspectorMaxScroll)
            return true
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (pendingModifierTransfer != null) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                pendingModifierTransfer = null
                searchBox?.visible = true
            }
            return true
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
                inspectorScrollOffset = 0
                return true
            }
            if (searchBox?.isFocused == true && searchQuery.isNotEmpty()) {
                searchBox?.value = ""
                searchQuery = ""
                updateSearchMatches()
                return true
            }
            onClose()
            return true
        }
        return super.keyPressed(keyCode, scanCode, modifiers)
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
        val group1 = mutableListOf<KeyMenuItem>()
        group1 += KeyMenuItem(
            action = KeyMenuAction.USE_AS_MODIFIER,
            label = modOptionLabel,
            badge = null,
            enabled = true,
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
            KeyMenuAction.USE_AS_MODIFIER -> {
                val kr = menu.keyRect ?: return
                val keyCode = KeyboardKeyInfoResolver.toKeyCode(kr.keyDef)
                keyboardState.toggleModifierForKey(keyCode)
                isBindPickerOpen = false
                inspectorScrollOffset = 0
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
        inspectorScrollOffset = 0
        refreshData()
    }

    private fun resolveKeyColors(
        cell: VirtualKeyCellState,
        hovered: Boolean,
        selected: Boolean
    ): Triple<Int, Int, Int> {
        val base = when (cell.status) {
            VirtualKeyStatus.FREE -> Triple(
                if (hovered) RadialRenderUtils.KEY_FREE_FILL_HOVER else RadialRenderUtils.KEY_FREE_FILL,
                if (hovered) RadialRenderUtils.KEY_FREE_BORDER_HOVER else RadialRenderUtils.KEY_FREE_BORDER,
                if (hovered) RadialRenderUtils.KEY_FREE_TEXT_HOVER else RadialRenderUtils.KEY_FREE_TEXT
            )
            VirtualKeyStatus.IN_USE -> Triple(
                if (hovered) RadialRenderUtils.KEY_IN_USE_FILL_HOVER else RadialRenderUtils.KEY_IN_USE_FILL,
                if (hovered) RadialRenderUtils.KEY_IN_USE_BORDER_HOVER else RadialRenderUtils.KEY_IN_USE_BORDER,
                RadialRenderUtils.KEY_IN_USE_TEXT
            )
            VirtualKeyStatus.CONFLICT -> Triple(
                if (hovered) RadialRenderUtils.KEY_CONFLICT_FILL_HOVER else RadialRenderUtils.KEY_CONFLICT_FILL,
                if (hovered) RadialRenderUtils.KEY_CONFLICT_BORDER_HOVER else RadialRenderUtils.KEY_CONFLICT_BORDER,
                RadialRenderUtils.KEY_CONFLICT_TEXT
            )
        }
        return if (selected) {
            Triple(base.first, RadialRenderUtils.KEY_SELECTED_BORDER, RadialRenderUtils.KEY_FREE_TEXT_HOVER)
        } else {
            base
        }
    }

    private fun drawLegendRow(
        guiGraphics: GuiGraphics,
        startX: Int,
        ly: Int,
        availWidth: Int
    ): Int {
        val entries = listOf(
            Triple(RadialRenderUtils.KEY_FREE_FILL, RadialRenderUtils.KEY_FREE_BORDER, Component.translatable("easykeybind.manager.legend.free").string),
            Triple(RadialRenderUtils.KEY_IN_USE_FILL, RadialRenderUtils.KEY_IN_USE_BORDER, Component.translatable("easykeybind.manager.legend.in_use").string),
            Triple(RadialRenderUtils.KEY_CONFLICT_FILL, RadialRenderUtils.KEY_CONFLICT_BORDER, Component.translatable("easykeybind.manager.legend.conflict").string),
            Triple(RadialRenderUtils.KEY_MODIFIER_PURE_FILL, RadialRenderUtils.KEY_MODIFIER_BORDER, Component.translatable("easykeybind.manager.legend.modifier").string)
        )
        val baseScale = 0.78f
        val gap = 8
        val totalRawW = entries.sumOf { 11 + (font.width(it.third) * baseScale).roundToInt() } + gap * (entries.size - 1)
        val maxLegendW = availWidth.coerceAtLeast(120)
        val scale = if (totalRawW > maxLegendW) {
            (baseScale * (maxLegendW.toFloat() / totalRawW.toFloat())).coerceAtLeast(0.54f)
        } else {
            baseScale
        }
        val itemGap = if (totalRawW > maxLegendW) 4 else gap
        var lx = startX
        for ((fill, border, label) in entries) {
            drawLegendSwatch(guiGraphics, lx, ly, fill, border, label, scale)
            lx += 11 + (font.width(label) * scale).roundToInt() + itemGap
        }
        return lx - itemGap
    }

    private fun drawLegendSwatch(
        guiGraphics: GuiGraphics,
        lx: Int,
        ly: Int,
        fill: Int,
        border: Int,
        label: String,
        scale: Float = 0.78f
    ) {
        RadialRenderUtils.drawPanel(guiGraphics, lx, ly + 1, 8, 8, fill, border)
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate((lx + 11).toFloat(), (ly + 1).toFloat(), 0f)
        guiGraphics.pose().scale(scale, scale, 1f)
        guiGraphics.drawString(font, label, 0, 0, 0xFF94A3B8.toInt(), false)
        guiGraphics.pose().popPose()
    }
}
