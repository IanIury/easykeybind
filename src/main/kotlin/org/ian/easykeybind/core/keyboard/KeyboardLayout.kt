package org.ian.easykeybind.core.keyboard

import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.core.model.VirtualInputId

enum class KeyboardBlock {
    MAIN,
    NAVIGATION,
    NUMPAD,
    MOUSE
}

data class VirtualKeyDef(
    val glfwCode: Int,
    val label: String,
    val displayTitle: String,
    val widthUnits: Float = 1.0f,
    val heightRows: Int = 1,
    val xUnits: Float = 0f,
    val rowIndex: Int = 0,
    val block: KeyboardBlock = KeyboardBlock.MAIN,
    val isModifierKey: Boolean = false,
    val inputType: KeyInputType = KeyInputType.KEYBOARD
) {
    val inputId: VirtualInputId
        get() = VirtualInputId(inputType, glfwCode)
}

object KeyboardLayout {
    const val TOTAL_ROWS = 6
    const val MAIN_BLOCK_WIDTH_UNITS = 15.0f
    const val NAV_BLOCK_OFFSET_UNITS = 15.55f
    const val NAV_BLOCK_WIDTH_UNITS = 3.0f
    const val NUMPAD_BLOCK_OFFSET_UNITS = 19.10f
    const val NUMPAD_BLOCK_WIDTH_UNITS = 4.0f
    const val MOUSE_BLOCK_OFFSET_UNITS = 23.65f
    const val MOUSE_BLOCK_WIDTH_UNITS = 2.20f
    const val TOTAL_WIDTH_UNITS = 25.85f

    val baseMouseKeys: List<VirtualKeyDef> = listOf(
        VirtualKeyDef(0, "LMB", "Left Button", 1.10f, 2, MOUSE_BLOCK_OFFSET_UNITS, 0, KeyboardBlock.MOUSE, inputType = KeyInputType.MOUSE),
        VirtualKeyDef(1, "RMB", "Right Button", 1.10f, 2, MOUSE_BLOCK_OFFSET_UNITS + 1.10f, 0, KeyboardBlock.MOUSE, inputType = KeyInputType.MOUSE),
        VirtualKeyDef(2, "MMB", "Middle Button", 2.20f, 1, MOUSE_BLOCK_OFFSET_UNITS, 2, KeyboardBlock.MOUSE, inputType = KeyInputType.MOUSE),
        VirtualKeyDef(3, "M4", "Mouse 4", 1.10f, 1, MOUSE_BLOCK_OFFSET_UNITS, 3, KeyboardBlock.MOUSE, inputType = KeyInputType.MOUSE),
        VirtualKeyDef(4, "M5", "Mouse 5", 1.10f, 1, MOUSE_BLOCK_OFFSET_UNITS + 1.10f, 3, KeyboardBlock.MOUSE, inputType = KeyInputType.MOUSE)
    )

    val extraMouseKeys: List<VirtualKeyDef> = listOf(
        VirtualKeyDef(5, "M6", "Mouse 6", 1.10f, 1, MOUSE_BLOCK_OFFSET_UNITS, 4, KeyboardBlock.MOUSE, inputType = KeyInputType.MOUSE),
        VirtualKeyDef(6, "M7", "Mouse 7", 1.10f, 1, MOUSE_BLOCK_OFFSET_UNITS + 1.10f, 4, KeyboardBlock.MOUSE, inputType = KeyInputType.MOUSE),
        VirtualKeyDef(7, "M8", "Mouse 8", 2.20f, 1, MOUSE_BLOCK_OFFSET_UNITS, 5, KeyboardBlock.MOUSE, inputType = KeyInputType.MOUSE)
    )

    fun mouseKeys(includeExtraButtons: Set<Int> = emptySet()): List<VirtualKeyDef> {
        val hasExtras = includeExtraButtons.any { it in 5..7 }
        return if (hasExtras) baseMouseKeys + extraMouseKeys else baseMouseKeys
    }

    val allMouseKeys: List<VirtualKeyDef> = baseMouseKeys + extraMouseKeys

    val allKeys: List<VirtualKeyDef> = buildList {
        // ============================================================
        // 1. MAIN BLOCK (15.0 units wide, rows 0..5)
        // ============================================================
        // Row 0: Esc + F1-F4 + F5-F8 + F9-F12 (15.0 units)
        add(VirtualKeyDef(256, "ESC", "Escape", 1.0f, 1, 0.0f, 0, KeyboardBlock.MAIN))
        addAll(
            listOf(290 to "F1", 291 to "F2", 292 to "F3", 293 to "F4").mapIndexed { idx, (code, name) ->
                VirtualKeyDef(code, name, name, 1.0f, 1, 1.5f + idx * 1.0f, 0, KeyboardBlock.MAIN)
            }
        )
        addAll(
            listOf(294 to "F5", 295 to "F6", 296 to "F7", 297 to "F8").mapIndexed { idx, (code, name) ->
                VirtualKeyDef(code, name, name, 1.0f, 1, 6.25f + idx * 1.0f, 0, KeyboardBlock.MAIN)
            }
        )
        addAll(
            listOf(298 to "F9", 299 to "F10", 300 to "F11", 301 to "F12").mapIndexed { idx, (code, name) ->
                VirtualKeyDef(code, name, name, 1.0f, 1, 11.0f + idx * 1.0f, 0, KeyboardBlock.MAIN)
            }
        )

        // Row 1: Numbers + Backspace (15.0 units)
        addRow(
            row = 1,
            block = KeyboardBlock.MAIN,
            startX = 0.0f,
            defs = listOf(
                Triple(96, "'", "Grave (')") to 1.0f,
                Triple(49, "1", "1") to 1.0f,
                Triple(50, "2", "2") to 1.0f,
                Triple(51, "3", "3") to 1.0f,
                Triple(52, "4", "4") to 1.0f,
                Triple(53, "5", "5") to 1.0f,
                Triple(54, "6", "6") to 1.0f,
                Triple(55, "7", "7") to 1.0f,
                Triple(56, "8", "8") to 1.0f,
                Triple(57, "9", "9") to 1.0f,
                Triple(48, "0", "0") to 1.0f,
                Triple(45, "-", "Minus (-)") to 1.0f,
                Triple(61, "=", "Equal (=)") to 1.0f,
                Triple(259, "BKSP", "Backspace") to 2.0f
            )
        )

        // Row 2: Tab + QWERTY + accents/brackets + backslash (15.0 units)
        addRow(
            row = 2,
            block = KeyboardBlock.MAIN,
            startX = 0.0f,
            defs = listOf(
                Triple(258, "TAB", "Tab") to 1.5f,
                Triple(81, "Q", "Q") to 1.0f,
                Triple(87, "W", "W") to 1.0f,
                Triple(69, "E", "E") to 1.0f,
                Triple(82, "R", "R") to 1.0f,
                Triple(84, "T", "T") to 1.0f,
                Triple(89, "Y", "Y") to 1.0f,
                Triple(85, "U", "U") to 1.0f,
                Triple(73, "I", "I") to 1.0f,
                Triple(79, "O", "O") to 1.0f,
                Triple(80, "P", "P") to 1.0f,
                Triple(91, "[", "Left Bracket ([)") to 1.0f,
                Triple(93, "]", "Right Bracket (])") to 1.0f,
                Triple(92, "\\", "Backslash (\\)") to 1.5f
            )
        )

        // Row 3: Caps + Home row + Semicolon + Apostrophe + Enter (15.0 units)
        addRow(
            row = 3,
            block = KeyboardBlock.MAIN,
            startX = 0.0f,
            defs = listOf(
                Triple(280, "CAPS", "Caps Lock") to 1.75f,
                Triple(65, "A", "A") to 1.0f,
                Triple(83, "S", "S") to 1.0f,
                Triple(68, "D", "D") to 1.0f,
                Triple(70, "F", "F") to 1.0f,
                Triple(71, "G", "G") to 1.0f,
                Triple(72, "H", "H") to 1.0f,
                Triple(74, "J", "J") to 1.0f,
                Triple(75, "K", "K") to 1.0f,
                Triple(76, "L", "L") to 1.0f,
                Triple(59, ";", "Semicolon (;)") to 1.0f,
                Triple(39, "'", "Apostrophe (')") to 1.0f,
                Triple(257, "ENTER", "Enter") to 2.25f
            )
        )

        // Row 4: Shift + ISO \ + Z..M + , . / + ABNT2 / + RShift (15.0 units)
        add(VirtualKeyDef(340, "SHIFT", "Left Shift", 1.25f, 1, 0.0f, 4, KeyboardBlock.MAIN, isModifierKey = true))
        addRow(
            row = 4,
            block = KeyboardBlock.MAIN,
            startX = 1.25f,
            defs = listOf(
                Triple(162, "\\", "ISO Backslash (\\)") to 1.0f,
                Triple(90, "Z", "Z") to 1.0f,
                Triple(88, "X", "X") to 1.0f,
                Triple(67, "C", "C") to 1.0f,
                Triple(86, "V", "V") to 1.0f,
                Triple(66, "B", "B") to 1.0f,
                Triple(78, "N", "N") to 1.0f,
                Triple(77, "M", "M") to 1.0f,
                Triple(44, ",", "Comma (,)") to 1.0f,
                Triple(46, ".", "Period (.)") to 1.0f,
                Triple(47, "/", "Slash (/)") to 1.0f
            )
        )
        add(
            VirtualKeyDef(
                glfwCode = 115,
                label = "/",
                displayTitle = "Slash (/)",
                widthUnits = 1.0f,
                heightRows = 1,
                xUnits = 12.25f,
                rowIndex = 4,
                block = KeyboardBlock.MAIN,
                inputType = KeyInputType.SCANCODE
            )
        )
        add(VirtualKeyDef(344, "RSHFT", "Right Shift", 1.75f, 1, 13.25f, 4, KeyboardBlock.MAIN, isModifierKey = true))

        // Row 5: Bottom modifiers + Space (15.0 units)
        add(VirtualKeyDef(341, "CTRL", "Left Ctrl", 1.75f, 1, 0.0f, 5, KeyboardBlock.MAIN, isModifierKey = true))
        add(VirtualKeyDef(342, "ALT", "Left Alt", 1.75f, 1, 1.75f, 5, KeyboardBlock.MAIN, isModifierKey = true))
        add(VirtualKeyDef(32, "SPACE", "Space", 8.0f, 1, 3.5f, 5, KeyboardBlock.MAIN))
        add(VirtualKeyDef(346, "RALT", "Right Alt", 1.75f, 1, 11.5f, 5, KeyboardBlock.MAIN, isModifierKey = true))
        add(VirtualKeyDef(345, "RCTRL", "Right Ctrl", 1.75f, 1, 13.25f, 5, KeyboardBlock.MAIN, isModifierKey = true))

        // ============================================================
        // 2. NAVIGATION BLOCK (3.0 units wide, rows 0..5)
        // ============================================================
        // Row 0: PrtSc / ScrLk / Pause
        addRow(
            row = 0,
            block = KeyboardBlock.NAVIGATION,
            startX = NAV_BLOCK_OFFSET_UNITS,
            defs = listOf(
                Triple(283, "PRTSC", "Print Screen") to 1.0f,
                Triple(281, "SCRLK", "Scroll Lock") to 1.0f,
                Triple(284, "PAUSE", "Pause / Break") to 1.0f
            )
        )
        // Row 1: Ins / Home / PgUp
        addRow(
            row = 1,
            block = KeyboardBlock.NAVIGATION,
            startX = NAV_BLOCK_OFFSET_UNITS,
            defs = listOf(
                Triple(260, "INS", "Insert") to 1.0f,
                Triple(268, "HOME", "Home") to 1.0f,
                Triple(266, "PGUP", "Page Up") to 1.0f
            )
        )
        // Row 2: Del / End / PgDn
        addRow(
            row = 2,
            block = KeyboardBlock.NAVIGATION,
            startX = NAV_BLOCK_OFFSET_UNITS,
            defs = listOf(
                Triple(261, "DEL", "Delete") to 1.0f,
                Triple(269, "END", "End") to 1.0f,
                Triple(267, "PGDN", "Page Down") to 1.0f
            )
        )
        // Row 4: Up Arrow centered
        add(VirtualKeyDef(265, "↑", "Up Arrow", 1.0f, 1, NAV_BLOCK_OFFSET_UNITS + 1.0f, 4, KeyboardBlock.NAVIGATION))
        // Row 5: Left / Down / Right Arrows
        addRow(
            row = 5,
            block = KeyboardBlock.NAVIGATION,
            startX = NAV_BLOCK_OFFSET_UNITS,
            defs = listOf(
                Triple(263, "←", "Left Arrow") to 1.0f,
                Triple(264, "↓", "Down Arrow") to 1.0f,
                Triple(262, "→", "Right Arrow") to 1.0f
            )
        )

        // ============================================================
        // 3. NUMPAD BLOCK (4.0 units wide, rows 1..5)
        // ============================================================
        // Row 1: Num Lock / KP / * -
        addRow(
            row = 1,
            block = KeyboardBlock.NUMPAD,
            startX = NUMPAD_BLOCK_OFFSET_UNITS,
            defs = listOf(
                Triple(282, "NUM", "Num Lock") to 1.0f,
                Triple(331, "/", "Numpad /") to 1.0f,
                Triple(332, "*", "Numpad *") to 1.0f,
                Triple(333, "-", "Numpad -") to 1.0f
            )
        )
        // Row 2: KP 7 8 9 + (tall 2-row +)
        addRow(
            row = 2,
            block = KeyboardBlock.NUMPAD,
            startX = NUMPAD_BLOCK_OFFSET_UNITS,
            defs = listOf(
                Triple(327, "7", "Numpad 7") to 1.0f,
                Triple(328, "8", "Numpad 8") to 1.0f,
                Triple(329, "9", "Numpad 9") to 1.0f
            )
        )
        add(VirtualKeyDef(334, "+", "Numpad +", 1.0f, 2, NUMPAD_BLOCK_OFFSET_UNITS + 3.0f, 2, KeyboardBlock.NUMPAD))

        // Row 3: KP 4 5 6
        addRow(
            row = 3,
            block = KeyboardBlock.NUMPAD,
            startX = NUMPAD_BLOCK_OFFSET_UNITS,
            defs = listOf(
                Triple(324, "4", "Numpad 4") to 1.0f,
                Triple(325, "5", "Numpad 5") to 1.0f,
                Triple(326, "6", "Numpad 6") to 1.0f
            )
        )

        // Row 4: KP 1 2 3 + Enter (tall 2-row Enter)
        addRow(
            row = 4,
            block = KeyboardBlock.NUMPAD,
            startX = NUMPAD_BLOCK_OFFSET_UNITS,
            defs = listOf(
                Triple(321, "1", "Numpad 1") to 1.0f,
                Triple(322, "2", "Numpad 2") to 1.0f,
                Triple(323, "3", "Numpad 3") to 1.0f
            )
        )
        add(VirtualKeyDef(335, "ENT", "Numpad Enter", 1.0f, 2, NUMPAD_BLOCK_OFFSET_UNITS + 3.0f, 4, KeyboardBlock.NUMPAD))

        // Row 5: KP 0 (2u) + KP . (1u)
        add(VirtualKeyDef(320, "0", "Numpad 0", 2.0f, 1, NUMPAD_BLOCK_OFFSET_UNITS, 5, KeyboardBlock.NUMPAD))
        add(VirtualKeyDef(330, ".", "Numpad .", 1.0f, 1, NUMPAD_BLOCK_OFFSET_UNITS + 2.0f, 5, KeyboardBlock.NUMPAD))
    }

    val rows: List<List<VirtualKeyDef>> = (0 until TOTAL_ROWS).map { r ->
        allKeys.filter { it.rowIndex == r }
    }

    private fun MutableList<VirtualKeyDef>.addRow(
        row: Int,
        block: KeyboardBlock,
        startX: Float,
        defs: List<Pair<Triple<Int, String, String>, Float>>
    ) {
        var curX = startX
        for ((meta, width) in defs) {
            val (code, label, title) = meta
            add(
                VirtualKeyDef(
                    glfwCode = code,
                    label = label,
                    displayTitle = title,
                    widthUnits = width,
                    heightRows = 1,
                    xUnits = curX,
                    rowIndex = row,
                    block = block
                )
            )
            curX += width
        }
    }
}
