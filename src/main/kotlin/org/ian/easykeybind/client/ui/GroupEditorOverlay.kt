package org.ian.easykeybind.client.ui

import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.RadialEntry
import org.ian.easykeybind.platform.ModIconCache
import org.lwjgl.glfw.GLFW
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Floating Z-415 compact Action Group Editor mini-panel.
 * Allows reordering execution sequence (1st -> 2nd -> 3rd...), adding sibling actions on the same key,
 * removing members, setting a custom group name, or ungrouping all.
 */
class GroupEditorOverlay(
    private val entry: RadialEntry,
    availableSiblings: List<KeyBindingSnapshot>,
    private val keyLabel: String,
    private val screenWidth: Int,
    private val screenHeight: Int,
    private val onSave: (
        groupId: String,
        groupName: String,
        orderedMemberIds: List<String>,
        suppressedAutoSignatures: List<String>
    ) -> Unit,
    private val onUngroupAll: (suppressedAutoSignatures: List<String>) -> Unit,
    private val onClose: () -> Unit,
    private val font: Font = Minecraft.getInstance().font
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

    private data class Rect(
        val x: Int = 0,
        val y: Int = 0,
        val width: Int = 0,
        val height: Int = 0
    ) {
        fun contains(mx: Double, my: Double): Boolean =
            mx >= x && mx <= x + width && my >= y && my <= y + height
    }

    private val frameTimer = ModernUiRenderer.FrameTimer()
    private val hoverAnimator = ModernUiRenderer.HoverAnimator()
    private val scrollState = ModernUiRenderer.SmoothScrollState()
    private val clickRegions = mutableListOf<ClickRegion>()

    private val members: MutableList<KeyBindingSnapshot> = entry.members.toMutableList()
    private val allPoolById: Map<String, KeyBindingSnapshot> = buildMap {
        for (m in entry.members) put(m.id, m)
        for (s in availableSiblings) putIfAbsent(s.id, s)
    }
    private val poolOrderIds: List<String> = buildList {
        for (s in availableSiblings) add(s.id)
        for (m in entry.members) {
            if (m.id !in this) add(m.id)
        }
    }

    private var nameText: String = entry.customName
    private var nameCursorPos: Int = nameText.length
    private var nameFocused: Boolean = false
    private var nameBoxRect: Rect = Rect()

    private val panelWidth = min(344, (screenWidth - 20).coerceAtLeast(236))
    private var panelHeight = 220
    private var panelX = 0
    private var panelY = 0
    private var listTop = 0
    private var listBottom = 0
    private var contentHeight = 0

    init {
        recomputeBounds()
    }

    private fun availableList(): List<KeyBindingSnapshot> {
        val activeIds = members.mapTo(HashSet()) { it.id }
        return poolOrderIds.mapNotNull { id ->
            if (id in activeIds) null else allPoolById[id]
        }
    }

    private fun recomputeBounds() {
        val headerH = 28
        val nameBarH = 28
        val footerH = 30
        val avail = availableList()
        val memberRowH = 28
        val availRowH = 25
        val rowGap = 3
        val sectionHeaderH = 14

        val membersH = if (members.isEmpty()) 22 else members.size * (memberRowH + rowGap) - rowGap
        val availH = if (avail.isEmpty()) 22 else avail.size * (availRowH + rowGap) - rowGap
        val hintH = if (members.size < 2) 14 else 0

        contentHeight = sectionHeaderH + 4 + membersH + hintH + 10 + sectionHeaderH + 4 + availH + 6
        val desiredH = headerH + nameBarH + 8 + contentHeight + 8 + footerH
        val maxH = (screenHeight - 24).coerceAtLeast(156)
        panelHeight = min(desiredH, maxH)
        panelX = (screenWidth - panelWidth) / 2
        panelY = (screenHeight - panelHeight) / 2
        listTop = panelY + headerH + nameBarH + 4
        listBottom = panelY + panelHeight - footerH - 4
        val viewH = (listBottom - listTop).coerceAtLeast(1)
        scrollState.setMaxScroll((contentHeight - viewH).coerceAtLeast(0))
    }

    fun isMouseOver(mouseX: Double, mouseY: Double): Boolean =
        mouseX >= panelX && mouseX <= panelX + panelWidth &&
            mouseY >= panelY && mouseY <= panelY + panelHeight

    fun handleClick(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (button != 0) return isMouseOver(mouseX, mouseY)

        if (nameBoxRect.contains(mouseX, mouseY)) {
            nameFocused = true
            nameCursorPos = nameText.length
            return true
        } else {
            nameFocused = false
        }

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

    fun handleCharTyped(codePoint: Char, modifiers: Int): Boolean {
        if (!nameFocused) return false
        if (codePoint.code < 32 || Character.isISOControl(codePoint)) return false
        if (nameText.length >= 40) return true
        val pos = nameCursorPos.coerceIn(0, nameText.length)
        nameText = nameText.substring(0, pos) + codePoint + nameText.substring(pos)
        nameCursorPos = pos + 1
        return true
    }

    fun handleKeyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            if (nameFocused) {
                nameFocused = false
                return true
            }
            onClose()
            return true
        }
        if (!nameFocused) return false

        val ctrlDown = (modifiers and GLFW.GLFW_MOD_CONTROL) != 0
        when (keyCode) {
            GLFW.GLFW_KEY_BACKSPACE -> {
                if (nameCursorPos > 0 && nameText.isNotEmpty()) {
                    val pos = nameCursorPos.coerceIn(1, nameText.length)
                    nameText = nameText.removeRange(pos - 1, pos)
                    nameCursorPos = pos - 1
                }
                return true
            }
            GLFW.GLFW_KEY_DELETE -> {
                if (nameCursorPos < nameText.length) {
                    val pos = nameCursorPos.coerceIn(0, nameText.length - 1)
                    nameText = nameText.removeRange(pos, pos + 1)
                }
                return true
            }
            GLFW.GLFW_KEY_LEFT -> {
                nameCursorPos = (nameCursorPos - 1).coerceAtLeast(0)
                return true
            }
            GLFW.GLFW_KEY_RIGHT -> {
                nameCursorPos = (nameCursorPos + 1).coerceAtMost(nameText.length)
                return true
            }
            GLFW.GLFW_KEY_HOME -> {
                nameCursorPos = 0
                return true
            }
            GLFW.GLFW_KEY_END -> {
                nameCursorPos = nameText.length
                return true
            }
            GLFW.GLFW_KEY_V -> {
                if (ctrlDown) {
                    val paste = Minecraft.getInstance().keyboardHandler.clipboard
                        .filter { it.code >= 32 && !Character.isISOControl(it) }
                    if (paste.isNotEmpty()) {
                        val remaining = (40 - nameText.length).coerceAtLeast(0)
                        val slice = paste.take(remaining)
                        val pos = nameCursorPos.coerceIn(0, nameText.length)
                        nameText = nameText.substring(0, pos) + slice + nameText.substring(pos)
                        nameCursorPos = pos + slice.length
                    }
                    return true
                }
            }
            GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                nameFocused = false
                return true
            }
        }
        return true
    }

    private fun saveChanges() {
        val suppressedSigs = if (entry.isAutoGroup && !entry.autoSignature.isNullOrBlank()) {
            listOf(entry.autoSignature)
        } else {
            emptyList()
        }
        if (members.size < 2) {
            if (entry.isGroup) {
                onUngroupAll(suppressedSigs)
            } else {
                onClose()
            }
            return
        }
        val groupId = if (entry.isGroup && !entry.isAutoGroup && entry.entryId.startsWith("GRP:")) {
            entry.entryId
        } else {
            "GRP:${UUID.randomUUID().toString().substring(0, 8)}"
        }
        onSave(groupId, nameText.trim(), members.map { it.id }, suppressedSigs)
    }

    fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        val dt = frameTimer.nextDeltaSeconds()
        val currentScroll = scrollState.update(dt)
        clickRegions.clear()

        guiGraphics.flush()
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 415f)

        // Subtle backdrop scrim behind the modal
        guiGraphics.fill(0, 0, screenWidth, screenHeight, UiTheme.MODAL_SCRIM)

        ModernUiRenderer.drawFloatingPanel(
            guiGraphics = guiGraphics,
            x = panelX,
            y = panelY,
            w = panelWidth,
            h = panelHeight,
            radius = UiTheme.RADIUS_PANEL,
            fillColor = UiTheme.PANEL_BG_POPUP,
            borderColor = UiTheme.PURPLE_BORDER,
            shadowSpread = 12f,
            shadowAlpha = 0.50f,
            topHighlight = true
        )

        val pad = 10
        // Header
        val titleKey = if (entry.isGroup) "easykeybind.group_editor.title" else "easykeybind.group_editor.create_title"
        val titleStr = Component.translatable(titleKey).string

        val closeSize = 15
        val closeX = panelX + panelWidth - closeSize - 8
        val closeY = panelY + 6
        val closeHover = mouseX in closeX..(closeX + closeSize) && mouseY in closeY..(closeY + closeSize)
        val closeT = hoverAnimator.step("grp_close", closeHover, dt)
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

        // Key pill next to close button
        val keyPillScale = 0.72f
        val keyPillW = max(20, (font.width(keyLabel) * keyPillScale).roundToInt() + 10).coerceAtMost(84)
        val keyPillH = 14
        val keyPillX = closeX - keyPillW - 5
        val keyPillY = panelY + 7
        ModernUiRenderer.drawPillBadge(
            guiGraphics = guiGraphics,
            font = font,
            text = RadialRenderUtils.ellipsize(font, keyLabel, ((keyPillW - 6) / keyPillScale).toInt().coerceAtLeast(10)),
            x = keyPillX,
            y = keyPillY,
            w = keyPillW,
            h = keyPillH,
            bgColor = UiTheme.CYAN_FILL_SOFT,
            borderColor = UiTheme.CYAN_BORDER,
            textColor = UiTheme.CYAN_TEXT,
            scale = keyPillScale
        )

        val maxTitleW = (keyPillX - (panelX + pad) - 6).coerceAtLeast(60)
        guiGraphics.drawString(
            font,
            Component.literal(RadialRenderUtils.ellipsize(font, titleStr, maxTitleW)).withStyle(ChatFormatting.BOLD),
            panelX + pad,
            panelY + 9,
            UiTheme.TEXT_PRIMARY,
            false
        )

        ModernUiRenderer.drawDivider(guiGraphics, panelX + 8, panelY + 26, panelWidth - 16)

        // Group Name input row
        val nameLabelStr = Component.translatable("easykeybind.group_editor.name_label").string
        val nameLabelScale = 0.78f
        val nameLabelW = (font.width(nameLabelStr) * nameLabelScale).roundToInt()
        val nameRowY = panelY + 32
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate((panelX + pad).toFloat(), (nameRowY + 5).toFloat(), 0f)
        guiGraphics.pose().scale(nameLabelScale, nameLabelScale, 1f)
        guiGraphics.drawString(font, nameLabelStr, 0, 0, UiTheme.TEXT_SECONDARY, false)
        guiGraphics.pose().popPose()

        val boxX = panelX + pad + nameLabelW + 6
        val boxW = (panelX + panelWidth - pad - boxX).coerceAtLeast(80)
        val boxH = 18
        nameBoxRect = Rect(boxX, nameRowY, boxW, boxH)
        val boxHovered = nameBoxRect.contains(mouseX.toDouble(), mouseY.toDouble())
        val boxBorder = when {
            nameFocused -> UiTheme.INPUT_BORDER_FOCUS
            boxHovered -> UiTheme.CARD_BORDER_HOVER
            else -> UiTheme.INPUT_BORDER
        }
        ModernUiRenderer.drawRoundedRect(guiGraphics, boxX, nameRowY, boxW, boxH, UiTheme.RADIUS_BUTTON, UiTheme.INPUT_BG)
        ModernUiRenderer.drawRoundedOutline(guiGraphics, boxX, nameRowY, boxW, boxH, UiTheme.RADIUS_BUTTON, 1.0f, boxBorder)

        val inputInnerMaxW = (boxW - 10).coerceAtLeast(30)
        val inputScale = 0.80f
        val rawDisplay = if (nameText.isEmpty() && !nameFocused) {
            Component.translatable("easykeybind.group_editor.name_hint").string
        } else {
            nameText
        }
        val textCol = if (nameText.isEmpty() && !nameFocused) UiTheme.TEXT_MUTED else UiTheme.TEXT_PRIMARY
        val clippedInput = RadialRenderUtils.ellipsize(font, rawDisplay, (inputInnerMaxW / inputScale).toInt())
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate((boxX + 6).toFloat(), (nameRowY + 5).toFloat(), 0f)
        guiGraphics.pose().scale(inputScale, inputScale, 1f)
        guiGraphics.drawString(font, clippedInput, 0, 0, textCol, false)
        if (nameFocused && (System.currentTimeMillis() / 500L) % 2L == 0L) {
            val beforeCursor = nameText.substring(0, nameCursorPos.coerceIn(0, nameText.length))
            val cursorPx = min(
                (inputInnerMaxW / inputScale).toInt(),
                font.width(beforeCursor)
            )
            ModernUiRenderer.drawRoundedRect(guiGraphics, cursorPx, -1, 1, font.lineHeight + 1, 0f, UiTheme.CYAN_ACCENT)
        }
        guiGraphics.pose().popPose()

        ModernUiRenderer.drawDivider(guiGraphics, panelX + 8, panelY + 55, panelWidth - 16)

        // Scrollable content area
        val avail = availableList()
        val hasScroll = scrollState.maxScroll > 0
        val innerX = panelX + pad
        val innerW = panelWidth - pad * 2 - (if (hasScroll) 7 else 0)
        val memberRowH = 28
        val availRowH = 25
        val rowGap = 3

        fun registerScrollClick(x: Int, y: Int, w: Int, h: Int, onClick: () -> Unit) {
            val top = max(y, listTop)
            val bottom = min(y + h, listBottom)
            if (bottom > top) {
                clickRegions += ClickRegion(x, top, w, bottom - top, onClick)
            }
        }

        guiGraphics.flush()
        guiGraphics.enableScissor(panelX + 2, listTop, panelX + panelWidth - 2, listBottom)

        var y = listTop - currentScroll

        // Section 1: Members in Execution Order
        val membersTitle = Component.translatable("easykeybind.group_editor.members_title", members.size).string
        if (y + 12 >= listTop && y <= listBottom) {
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate(innerX.toFloat(), y.toFloat(), 0f)
            guiGraphics.pose().scale(0.76f, 0.76f, 1f)
            guiGraphics.drawString(font, membersTitle, 0, 0, UiTheme.PURPLE_TEXT, false)
            guiGraphics.pose().popPose()
        }
        y += 14

        if (members.isEmpty()) {
            y += 22
        } else {
            for (idx in members.indices) {
                val member = members[idx]
                if (y + memberRowH >= listTop && y <= listBottom) {
                    val rowHovered = mouseX in innerX until (innerX + innerW) &&
                        mouseY in max(y, listTop)..min(y + memberRowH, listBottom)
                    val rowT = hoverAnimator.step("m_row_${member.id}", rowHovered, dt)
                    val rowBg = ModernUiRenderer.lerpColor(rowT, UiTheme.CARD_BG_SOFT, UiTheme.CARD_BG_HOVER)
                    val rowBorder = ModernUiRenderer.lerpColor(rowT, UiTheme.CARD_BORDER, UiTheme.PURPLE_BORDER)

                    ModernUiRenderer.drawRoundedRect(guiGraphics, innerX, y, innerW, memberRowH, UiTheme.RADIUS_CARD, rowBg)
                    ModernUiRenderer.drawRoundedOutline(guiGraphics, innerX, y, innerW, memberRowH, UiTheme.RADIUS_CARD, 1.0f, rowBorder)

                    // Order pill (#1, #2, ...)
                    val orderLabel = Component.translatable("easykeybind.group_editor.order_badge", idx + 1).string
                    val orderW = 20
                    val orderH = 14
                    val orderX = innerX + 5
                    val orderY = y + (memberRowH - orderH) / 2
                    ModernUiRenderer.drawPillBadge(
                        guiGraphics = guiGraphics,
                        font = font,
                        text = orderLabel,
                        x = orderX,
                        y = orderY,
                        w = orderW,
                        h = orderH,
                        bgColor = UiTheme.PURPLE_FILL_SOFT,
                        borderColor = UiTheme.PURPLE_BORDER,
                        textColor = UiTheme.PURPLE_TEXT,
                        scale = 0.70f
                    )

                    val iconCenterX = orderX + orderW + 10
                    RadialRenderUtils.drawInscribedModIcon(
                        guiGraphics = guiGraphics,
                        icon = ModIconCache.getIcon(member.modId),
                        centerX = iconCenterX,
                        centerY = y + memberRowH / 2,
                        maxBoxW = 14,
                        maxBoxH = 14,
                        alpha = 1.0f
                    )

                    val btnSize = 15
                    val btnGap = 2
                    val btnY = y + (memberRowH - btnSize) / 2
                    val removeX = innerX + innerW - 5 - btnSize
                    val downX = removeX - btnGap - btnSize
                    val upX = downX - btnGap - btnSize

                    val textX = iconCenterX + 11
                    val maxTextW = (upX - textX - 6).coerceAtLeast(36)
                    val actionLabel = RadialRenderUtils.ellipsize(font, Component.translatable(member.id).string, maxTextW)
                    guiGraphics.drawString(font, actionLabel, textX, y + 5, UiTheme.TEXT_PRIMARY, false)

                    val subLabel = RadialRenderUtils.ellipsize(font, member.modDisplayName, (maxTextW / 0.72f).toInt())
                    guiGraphics.pose().pushPose()
                    guiGraphics.pose().translate(textX.toFloat(), (y + 16).toFloat(), 0f)
                    guiGraphics.pose().scale(0.72f, 0.72f, 1f)
                    guiGraphics.drawString(font, subLabel, 0, 0, UiTheme.TEXT_MUTED, false)
                    guiGraphics.pose().popPose()

                    // Move Up button
                    val canUp = idx > 0
                    val upHover = canUp && mouseX in upX..(upX + btnSize) && mouseY in btnY..(btnY + btnSize) &&
                        mouseY in listTop..listBottom
                    val upT = hoverAnimator.step("up_${member.id}", upHover, dt)
                    ModernUiRenderer.drawModernButton(
                        guiGraphics = guiGraphics,
                        font = font,
                        x = upX,
                        y = btnY,
                        w = btnSize,
                        h = btnSize,
                        radius = UiTheme.RADIUS_BUTTON,
                        label = "",
                        hoverT = upT,
                        fillNormal = UiTheme.CARD_BG_SOFT,
                        fillHover = UiTheme.CYAN_FILL_SOFT,
                        borderNormal = if (canUp) UiTheme.PANEL_BORDER else UiTheme.PANEL_BORDER_SUBTLE,
                        borderHover = UiTheme.CYAN_BORDER,
                        textNormal = if (canUp) UiTheme.TEXT_SECONDARY else UiTheme.TEXT_DISABLED,
                        textHover = UiTheme.CYAN_TEXT,
                        scale = 0.78f
                    )
                    ModernUiRenderer.drawVectorArrow(
                        guiGraphics = guiGraphics,
                        cx = upX + btnSize * 0.5f,
                        cy = btnY + btnSize * 0.5f,
                        size = 5.5f,
                        pointUp = true,
                        thickness = 1.4f,
                        color = ModernUiRenderer.lerpColor(upT, if (canUp) UiTheme.TEXT_SECONDARY else UiTheme.TEXT_DISABLED, UiTheme.CYAN_TEXT)
                    )
                    if (canUp) {
                        registerScrollClick(upX, btnY, btnSize, btnSize) {
                            val swapped = members[idx - 1]
                            members[idx - 1] = members[idx]
                            members[idx] = swapped
                        }
                    }

                    // Move Down button
                    val canDown = idx < members.lastIndex
                    val downHover = canDown && mouseX in downX..(downX + btnSize) && mouseY in btnY..(btnY + btnSize) &&
                        mouseY in listTop..listBottom
                    val downT = hoverAnimator.step("down_${member.id}", downHover, dt)
                    ModernUiRenderer.drawModernButton(
                        guiGraphics = guiGraphics,
                        font = font,
                        x = downX,
                        y = btnY,
                        w = btnSize,
                        h = btnSize,
                        radius = UiTheme.RADIUS_BUTTON,
                        label = "",
                        hoverT = downT,
                        fillNormal = UiTheme.CARD_BG_SOFT,
                        fillHover = UiTheme.CYAN_FILL_SOFT,
                        borderNormal = if (canDown) UiTheme.PANEL_BORDER else UiTheme.PANEL_BORDER_SUBTLE,
                        borderHover = UiTheme.CYAN_BORDER,
                        textNormal = if (canDown) UiTheme.TEXT_SECONDARY else UiTheme.TEXT_DISABLED,
                        textHover = UiTheme.CYAN_TEXT,
                        scale = 0.78f
                    )
                    ModernUiRenderer.drawVectorArrow(
                        guiGraphics = guiGraphics,
                        cx = downX + btnSize * 0.5f,
                        cy = btnY + btnSize * 0.5f,
                        size = 5.5f,
                        pointUp = false,
                        thickness = 1.4f,
                        color = ModernUiRenderer.lerpColor(downT, if (canDown) UiTheme.TEXT_SECONDARY else UiTheme.TEXT_DISABLED, UiTheme.CYAN_TEXT)
                    )
                    if (canDown) {
                        registerScrollClick(downX, btnY, btnSize, btnSize) {
                            val swapped = members[idx + 1]
                            members[idx + 1] = members[idx]
                            members[idx] = swapped
                        }
                    }

                    // Remove (-) button
                    val canRemove = members.size > 1
                    val remHover = canRemove && mouseX in removeX..(removeX + btnSize) && mouseY in btnY..(btnY + btnSize) &&
                        mouseY in listTop..listBottom
                    val remT = hoverAnimator.step("rem_${member.id}", remHover, dt)
                    ModernUiRenderer.drawModernButton(
                        guiGraphics = guiGraphics,
                        font = font,
                        x = removeX,
                        y = btnY,
                        w = btnSize,
                        h = btnSize,
                        radius = UiTheme.RADIUS_BUTTON,
                        label = "",
                        hoverT = remT,
                        fillNormal = UiTheme.CARD_BG_SOFT,
                        fillHover = UiTheme.RED_FILL_HOVER,
                        borderNormal = if (canRemove) UiTheme.PANEL_BORDER else UiTheme.PANEL_BORDER_SUBTLE,
                        borderHover = UiTheme.RED_BORDER,
                        textNormal = if (canRemove) UiTheme.RED_TEXT else UiTheme.TEXT_DISABLED,
                        textHover = UiTheme.TEXT_PRIMARY,
                        scale = 0.82f
                    )
                    ModernUiRenderer.drawVectorPlusMinus(
                        guiGraphics = guiGraphics,
                        cx = removeX + btnSize * 0.5f,
                        cy = btnY + btnSize * 0.5f,
                        size = 5.5f,
                        isPlus = false,
                        thickness = 1.45f,
                        color = ModernUiRenderer.lerpColor(remT, if (canRemove) UiTheme.RED_TEXT else UiTheme.TEXT_DISABLED, UiTheme.TEXT_PRIMARY)
                    )
                    if (canRemove) {
                        registerScrollClick(removeX, btnY, btnSize, btnSize) {
                            members.removeAt(idx)
                            recomputeBounds()
                        }
                    }
                }
                y += memberRowH + rowGap
            }
        }

        if (members.size < 2) {
            y += 2
            if (y + 10 >= listTop && y <= listBottom) {
                val warnHint = Component.translatable("easykeybind.group_editor.min_members_hint").string
                guiGraphics.pose().pushPose()
                guiGraphics.pose().translate(innerX.toFloat(), y.toFloat(), 0f)
                guiGraphics.pose().scale(0.72f, 0.72f, 1f)
                guiGraphics.drawString(
                    font,
                    RadialRenderUtils.ellipsize(font, warnHint, (innerW / 0.72f).toInt()),
                    0,
                    0,
                    UiTheme.GOLD_TEXT,
                    false
                )
                guiGraphics.pose().popPose()
            }
            y += 12
        }

        y += 6

        // Section 2: Available Ungrouped Actions on Same Key
        val availTitle = Component.translatable("easykeybind.group_editor.available_title", avail.size).string
        if (y + 12 >= listTop && y <= listBottom) {
            guiGraphics.pose().pushPose()
            guiGraphics.pose().translate(innerX.toFloat(), y.toFloat(), 0f)
            guiGraphics.pose().scale(0.76f, 0.76f, 1f)
            guiGraphics.drawString(font, availTitle, 0, 0, UiTheme.CYAN_TEXT, false)
            guiGraphics.pose().popPose()
        }
        y += 14

        if (avail.isEmpty()) {
            if (y + 14 >= listTop && y <= listBottom) {
                val emptyText = Component.translatable("easykeybind.group_editor.available_empty").string
                guiGraphics.pose().pushPose()
                guiGraphics.pose().translate(innerX.toFloat(), (y + 3).toFloat(), 0f)
                guiGraphics.pose().scale(0.74f, 0.74f, 1f)
                guiGraphics.drawString(
                    font,
                    RadialRenderUtils.ellipsize(font, emptyText, (innerW / 0.74f).toInt()),
                    0,
                    0,
                    UiTheme.TEXT_MUTED,
                    false
                )
                guiGraphics.pose().popPose()
            }
        } else {
            for (sibling in avail) {
                if (y + availRowH >= listTop && y <= listBottom) {
                    val rowHovered = mouseX in innerX until (innerX + innerW) &&
                        mouseY in max(y, listTop)..min(y + availRowH, listBottom)
                    val rowT = hoverAnimator.step("a_row_${sibling.id}", rowHovered, dt)
                    val rowBg = ModernUiRenderer.lerpColor(rowT, UiTheme.CARD_BG_SOFT, UiTheme.CARD_BG_HOVER)
                    val rowBorder = ModernUiRenderer.lerpColor(rowT, UiTheme.PANEL_BORDER_SUBTLE, UiTheme.CYAN_BORDER)

                    ModernUiRenderer.drawRoundedRect(guiGraphics, innerX, y, innerW, availRowH, UiTheme.RADIUS_CARD, rowBg)
                    ModernUiRenderer.drawRoundedOutline(guiGraphics, innerX, y, innerW, availRowH, UiTheme.RADIUS_CARD, 1.0f, rowBorder)

                    RadialRenderUtils.drawInscribedModIcon(
                        guiGraphics = guiGraphics,
                        icon = ModIconCache.getIcon(sibling.modId),
                        centerX = innerX + 12,
                        centerY = y + availRowH / 2,
                        maxBoxW = 13,
                        maxBoxH = 13,
                        alpha = 0.92f
                    )

                    val addW = 17
                    val addH = 15
                    val addX = innerX + innerW - 5 - addW
                    val addY = y + (availRowH - addH) / 2

                    val textX = innerX + 23
                    val maxTextW = (addX - textX - 6).coerceAtLeast(36)
                    val actionLabel = RadialRenderUtils.ellipsize(font, Component.translatable(sibling.id).string, maxTextW)
                    guiGraphics.drawString(font, actionLabel, textX, y + 4, UiTheme.TEXT_SECONDARY, false)

                    val subLabel = RadialRenderUtils.ellipsize(font, sibling.modDisplayName, (maxTextW / 0.70f).toInt())
                    guiGraphics.pose().pushPose()
                    guiGraphics.pose().translate(textX.toFloat(), (y + 14).toFloat(), 0f)
                    guiGraphics.pose().scale(0.70f, 0.70f, 1f)
                    guiGraphics.drawString(font, subLabel, 0, 0, UiTheme.TEXT_MUTED, false)
                    guiGraphics.pose().popPose()

                    val addHover = mouseX in addX..(addX + addW) && mouseY in addY..(addY + addH) &&
                        mouseY in listTop..listBottom
                    val addT = hoverAnimator.step("add_${sibling.id}", addHover, dt)
                    ModernUiRenderer.drawModernButton(
                        guiGraphics = guiGraphics,
                        font = font,
                        x = addX,
                        y = addY,
                        w = addW,
                        h = addH,
                        radius = UiTheme.RADIUS_BUTTON,
                        label = "+",
                        hoverT = addT,
                        fillNormal = UiTheme.EMERALD_FILL_SOFT,
                        fillHover = UiTheme.EMERALD_FILL_HOVER,
                        borderNormal = UiTheme.EMERALD_BORDER,
                        borderHover = UiTheme.EMERALD_BRIGHT,
                        textNormal = UiTheme.EMERALD_TEXT,
                        textHover = UiTheme.TEXT_PRIMARY,
                        scale = 0.85f
                    )
                    registerScrollClick(addX, addY, addW, addH) {
                        members.add(sibling)
                        recomputeBounds()
                    }
                }
                y += availRowH + rowGap
            }
        }

        guiGraphics.flush()
        guiGraphics.disableScissor()

        if (hasScroll) {
            val viewH = (listBottom - listTop).coerceAtLeast(1)
            val trackX = panelX + panelWidth - 9
            val trackY = listTop + 2
            val trackH = (viewH - 4).coerceAtLeast(16)
            val ratio = viewH.toFloat() / contentHeight.toFloat().coerceAtLeast(1f)
            val scrollHovered = mouseX in (trackX - 3)..(trackX + 6) && mouseY in trackY..(trackY + trackH)
            ModernUiRenderer.drawModernScrollbar(
                guiGraphics = guiGraphics,
                x = trackX,
                y = trackY,
                h = trackH,
                scrollOffset = scrollState.intOffset,
                maxScroll = scrollState.maxScroll,
                contentRatio = ratio,
                active = scrollHovered
            )
        }

        // Footer
        val footerTop = panelY + panelHeight - 28
        ModernUiRenderer.drawDivider(guiGraphics, panelX + 8, footerTop - 2, panelWidth - 16)

        val btnH = 18
        val btnY = footerTop + 4
        val btnScale = 0.78f

        // Done button (right)
        val doneLabel = Component.translatable("easykeybind.group_editor.done").string
        val doneW = (font.width(doneLabel) * btnScale).roundToInt().coerceAtLeast(42) + 14
        val doneX = panelX + panelWidth - pad - doneW
        val doneHover = mouseX in doneX..(doneX + doneW) && mouseY in btnY..(btnY + btnH)
        val doneT = hoverAnimator.step("grp_done", doneHover, dt)
        ModernUiRenderer.drawModernButton(
            guiGraphics = guiGraphics,
            font = font,
            x = doneX,
            y = btnY,
            w = doneW,
            h = btnH,
            radius = UiTheme.RADIUS_BUTTON,
            label = doneLabel,
            hoverT = doneT,
            fillNormal = UiTheme.CYAN_FILL_SOFT,
            fillHover = UiTheme.CYAN_FILL_HOVER,
            borderNormal = UiTheme.CYAN_BORDER,
            borderHover = UiTheme.CYAN_ACCENT,
            textNormal = UiTheme.CYAN_TEXT,
            textHover = UiTheme.TEXT_PRIMARY,
            scale = btnScale
        )
        clickRegions += ClickRegion(doneX, btnY, doneW, btnH) { saveChanges() }

        // Cancel button (left of Done)
        val cancelLabel = Component.translatable("easykeybind.group_editor.cancel").string
        val cancelW = (font.width(cancelLabel) * btnScale).roundToInt().coerceAtLeast(44) + 12
        val cancelX = doneX - 5 - cancelW
        val cancelHover = mouseX in cancelX..(cancelX + cancelW) && mouseY in btnY..(btnY + btnH)
        val cancelT = hoverAnimator.step("grp_cancel", cancelHover, dt)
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
            scale = btnScale
        )
        clickRegions += ClickRegion(cancelX, btnY, cancelW, btnH, onClose)

        // Ungroup All button (left) when editing an existing group
        if (entry.isGroup) {
            val ungroupLabel = Component.translatable("easykeybind.group_editor.ungroup_all").string
            val maxUngroupW = (cancelX - (panelX + pad) - 6).coerceAtLeast(44)
            val ungroupW = ((font.width(ungroupLabel) * btnScale).roundToInt() + 12).coerceAtMost(maxUngroupW)
            val ungroupX = panelX + pad
            val ungroupHover = mouseX in ungroupX..(ungroupX + ungroupW) && mouseY in btnY..(btnY + btnH)
            val ungroupT = hoverAnimator.step("grp_ungroup", ungroupHover, dt)
            ModernUiRenderer.drawModernButton(
                guiGraphics = guiGraphics,
                font = font,
                x = ungroupX,
                y = btnY,
                w = ungroupW,
                h = btnH,
                radius = UiTheme.RADIUS_BUTTON,
                label = RadialRenderUtils.ellipsize(font, ungroupLabel, ((ungroupW - 8) / btnScale).toInt()),
                hoverT = ungroupT,
                fillNormal = UiTheme.RED_FILL_SOFT,
                fillHover = UiTheme.RED_FILL_HOVER,
                borderNormal = UiTheme.RED_BORDER,
                borderHover = UiTheme.RED_BRIGHT,
                textNormal = UiTheme.RED_TEXT,
                textHover = UiTheme.TEXT_PRIMARY,
                scale = btnScale
            )
            clickRegions += ClickRegion(ungroupX, btnY, ungroupW, btnH) {
                val suppressed = if (entry.isAutoGroup && !entry.autoSignature.isNullOrBlank()) {
                    listOf(entry.autoSignature)
                } else {
                    emptyList()
                }
                onUngroupAll(suppressed)
            }
        }

        guiGraphics.flush()
        guiGraphics.pose().popPose()
    }
}
