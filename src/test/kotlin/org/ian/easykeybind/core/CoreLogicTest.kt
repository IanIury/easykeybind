package org.ian.easykeybind.core

import org.ian.easykeybind.core.config.KeybindConfigStore
import org.ian.easykeybind.core.conflict.ConflictDetector
import org.ian.easykeybind.core.conflict.QuickBindPlanner
import org.ian.easykeybind.core.conflict.RadialMouseHoldTracker
import org.ian.easykeybind.core.conflict.RememberChoiceTracker
import org.ian.easykeybind.core.keyboard.KeyboardLayout
import org.ian.easykeybind.core.keyboard.VirtualKeyStatus
import org.ian.easykeybind.core.keyboard.VirtualKeyboardState
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyContextType
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.core.model.KeyModifierType
import org.ian.easykeybind.core.model.ModifierFilter
import org.ian.easykeybind.core.model.VirtualInputId
import org.ian.easykeybind.core.radial.RadialGeometry
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoreLogicTest {

    private val keyB = KeyCode(KeyInputType.KEYBOARD, 66, "key.keyboard.b", "B")
    private val keyR = KeyCode(KeyInputType.KEYBOARD, 82, "key.keyboard.r", "R")

    private fun binding(
        id: String,
        key: KeyCode = keyB,
        modifier: KeyModifierType = KeyModifierType.NONE,
        context: KeyContextType = KeyContextType.IN_GAME,
        active: Boolean = true,
        ignored: Boolean = false
    ) = KeyBindingSnapshot(
        id = id,
        categoryId = "key.categories.misc",
        modId = "testmod",
        modDisplayName = "Test Mod",
        key = key,
        modifier = modifier,
        context = context,
        isActiveInCurrentState = active,
        isIgnored = ignored,
        isDefault = true
    )

    @Test
    fun `does not treat different contexts on same key as conflict`() {
        val bindings = listOf(
            binding("key.backpack.open", key = keyB, context = KeyContextType.IN_GAME, active = true),
            binding("key.jei.bookmark", key = keyB, context = KeyContextType.GUI, active = false)
        )

        val result = ConflictDetector.detectRealConflict(
            pressedKey = keyB,
            activeModifiers = emptySet(),
            allBindings = bindings,
            screenAllowsExecution = true
        )

        assertNull(result)
    }

    @Test
    fun `detects conflict when two bindings share key modifier and active context`() {
        val bindings = listOf(
            binding("key.mod1.action", key = keyB, context = KeyContextType.IN_GAME, active = true),
            binding("key.mod2.action", key = keyB, context = KeyContextType.UNIVERSAL, active = true)
        )

        val result = ConflictDetector.detectRealConflict(
            pressedKey = keyB,
            activeModifiers = emptySet(),
            allBindings = bindings,
            screenAllowsExecution = true
        )

        assertNotNull(result)
        assertEquals(2, result.conflictingBindings.size)
        assertEquals(KeyModifierType.NONE, result.activeModifier)
    }

    @Test
    fun `differentiates Right Alt from None and generic Alt`() {
        val bindings = listOf(
            binding("key.mod1.plain", key = keyR, modifier = KeyModifierType.NONE, active = true),
            binding("key.mod2.ralt", key = keyR, modifier = KeyModifierType.RIGHT_ALT, active = true)
        )

        // Pressing Right Alt + R activates ONLY mod2.ralt -> no conflict
        val rightAltResult = ConflictDetector.detectRealConflict(
            pressedKey = keyR,
            activeModifiers = setOf(KeyModifierType.RIGHT_ALT, KeyModifierType.ALT),
            allBindings = bindings,
            screenAllowsExecution = true
        )
        assertNull(rightAltResult)

        // Two bindings on RIGHT_ALT + R -> real conflict
        val twoRightAlt = bindings + binding("key.mod3.ralt", key = keyR, modifier = KeyModifierType.RIGHT_ALT, active = true)
        val conflictResult = ConflictDetector.detectRealConflict(
            pressedKey = keyR,
            activeModifiers = setOf(KeyModifierType.RIGHT_ALT, KeyModifierType.ALT),
            allBindings = twoRightAlt,
            screenAllowsExecution = true
        )
        assertNotNull(conflictResult)
        assertEquals(KeyModifierType.RIGHT_ALT, conflictResult.activeModifier)
        assertEquals(listOf("key.mod2.ralt", "key.mod3.ralt"), conflictResult.conflictingBindings.map { it.id })
    }

    @Test
    fun `ignores conflict when ignored key reduces active set below two`() {
        val bindings = listOf(
            binding("key.mod1.a", key = keyR, active = true, ignored = true),
            binding("key.mod2.b", key = keyR, active = true, ignored = false)
        )

        val result = ConflictDetector.detectRealConflict(
            pressedKey = keyR,
            activeModifiers = emptySet(),
            allBindings = bindings,
            screenAllowsExecution = true
        )

        assertNull(result)
    }

    @Test
    fun `virtual keyboard marks free in-use and conflict keys across all 3 blocks accurately`() {
        val keyKp0 = KeyCode(KeyInputType.KEYBOARD, 320, "key.keyboard.keypad.0", "Numpad 0")
        val keyUp = KeyCode(KeyInputType.KEYBOARD, 265, "key.keyboard.up", "Up")
        val bindings = listOf(
            binding("key.mod1.b", key = keyB, modifier = KeyModifierType.NONE, context = KeyContextType.IN_GAME),
            binding("key.mod1.r", key = keyR, modifier = KeyModifierType.NONE, context = KeyContextType.IN_GAME),
            binding("key.mod2.r", key = keyR, modifier = KeyModifierType.NONE, context = KeyContextType.IN_GAME),
            binding("key.mod1.kp0", key = keyKp0, modifier = KeyModifierType.NONE, context = KeyContextType.IN_GAME)
        )

        val kb = VirtualKeyboardState("key.mod1.r", KeyModifierType.NONE)
        kb.refresh(bindings)

        assertEquals(VirtualKeyStatus.FREE, kb.getCellState(81)?.status) // Q (Main)
        assertEquals(VirtualKeyStatus.IN_USE, kb.getCellState(66)?.status) // B (Main)
        assertEquals(VirtualKeyStatus.CONFLICT, kb.getCellState(82)?.status) // R (Main)
        assertEquals(VirtualKeyStatus.FREE, kb.getCellState(keyUp.value)?.status) // Up Arrow (Navigation)
        assertEquals(VirtualKeyStatus.IN_USE, kb.getCellState(keyKp0.value)?.status) // Numpad 0 (Numpad)
        assertNotNull(kb.getCellState(283)) // PrintScreen (Navigation)
        assertNotNull(kb.getCellState(335)) // Numpad Enter (Numpad)
        assertTrue(kb.getCellState(82)?.isAssignedToTarget == true)
    }

    @Test
    fun `radial geometry hit tests slices clockwise from top`() {
        val slices = RadialGeometry.buildSlices(
            listOf(
                binding("a"),
                binding("b"),
                binding("c"),
                binding("d")
            )
        )
        assertEquals(4, slices.size)
        // Center deadzone -> -1
        assertEquals(-1, RadialGeometry.hitTestSlice(100.0, 100.0, 30.0, 100.0, 4, 100.0, 100.0))
        // Top-right (between 12 and 3 o'clock) -> slice 0
        assertEquals(0, RadialGeometry.hitTestSlice(100.0, 100.0, 30.0, 100.0, 4, 140.0, 60.0))
        // Bottom-right -> slice 1
        assertEquals(1, RadialGeometry.hitTestSlice(100.0, 100.0, 30.0, 100.0, 4, 140.0, 140.0))
    }

    @Test
    fun `config store persists ignored and right-alt lists as json`() {
        val tempDir = Files.createTempDirectory("easykeybind-test")
        try {
            val store = KeybindConfigStore(tempDir)
            store.load()
            assertTrue(store.toggleIgnored("key.test.alpha"))
            store.setRightAlt("key.test.beta", true)

            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            assertTrue(reloaded.isIgnored("key.test.alpha"))
            assertTrue(reloaded.isRightAlt("key.test.beta"))
            assertFalse(reloaded.toggleIgnored("key.test.alpha"))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `filters out IN_GAME bindings when a GUI screen is open`() {
        val keyE = KeyCode(KeyInputType.KEYBOARD, 69, "key.keyboard.e", "E")
        val bindings = listOf(
            binding("key.inventory", key = keyE, context = KeyContextType.UNIVERSAL, active = true)
                .copy(allowWhenScreenOpen = true),
            binding("key.mod.in_game_only", key = keyE, context = KeyContextType.IN_GAME, active = true)
        )

        val result = ConflictDetector.detectRealConflict(
            pressedKey = keyE,
            activeModifiers = emptySet(),
            allBindings = bindings,
            screenAllowsExecution = true,
            isScreenOpen = true
        )

        assertNull(result)
    }

    @Test
    fun `detects conflict in container GUI between inventory close and GUI mod binding`() {
        val keyE = KeyCode(KeyInputType.KEYBOARD, 69, "key.keyboard.e", "E")
        val bindings = listOf(
            binding("key.inventory", key = keyE, context = KeyContextType.IN_GAME, active = true)
                .copy(allowWhenScreenOpen = true),
            binding("key.jei.uses", key = keyE, context = KeyContextType.GUI, active = true),
            binding("key.mod.in_game_only", key = keyE, context = KeyContextType.IN_GAME, active = true)
        )

        val result = ConflictDetector.detectRealConflict(
            pressedKey = keyE,
            activeModifiers = emptySet(),
            allBindings = bindings,
            screenAllowsExecution = true,
            isScreenOpen = true
        )

        assertNotNull(result)
        assertEquals(listOf("key.inventory", "key.jei.uses"), result.conflictingBindings.map { it.id })
    }

    @Test
    fun `keeps event-driven and custom-context mod bindings in normal conflict detection without polling filter`() {
        val bindings = listOf(
            binding("tacz.reload", key = keyR, context = KeyContextType.OTHER, active = true),
            binding("key.othermod.reload_or_action", key = keyR, context = KeyContextType.IN_GAME, active = true)
        )

        val result = ConflictDetector.detectRealConflict(
            pressedKey = keyR,
            activeModifiers = emptySet(),
            allBindings = bindings,
            screenAllowsExecution = true,
            isScreenOpen = false
        )

        assertNotNull(result)
        assertEquals(listOf("tacz.reload", "key.othermod.reload_or_action"), result.conflictingBindings.map { it.id })
    }

    @Test
    fun `hides GUI bindings in-game even when active flag is true, but shows them when screen is open`() {
        val bindings = listOf(
            binding("key.mod1.ingame", key = keyR, context = KeyContextType.IN_GAME, active = true),
            binding("key.mod2.gui", key = keyR, context = KeyContextType.GUI, active = true),
            binding("key.mod3.gui", key = keyR, context = KeyContextType.GUI, active = true)
        )

        // In-game (no screen): strictly GUI bindings must NOT trigger conflict with single IN_GAME binding
        assertNull(
            ConflictDetector.detectRealConflict(
                pressedKey = keyR,
                activeModifiers = emptySet(),
                allBindings = bindings,
                screenAllowsExecution = true,
                isScreenOpen = false
            )
        )

        // Screen open: GUI bindings conflict while strictly IN_GAME binding is hidden
        val screenResult = ConflictDetector.detectRealConflict(
            pressedKey = keyR,
            activeModifiers = emptySet(),
            allBindings = bindings,
            screenAllowsExecution = true,
            isScreenOpen = true
        )
        assertNotNull(screenResult)
        assertEquals(listOf("key.mod2.gui", "key.mod3.gui"), screenResult.conflictingBindings.map { it.id })
    }

    @Test
    fun `includes toolbar activators in default ignored triggers while allowing manual unignore`() {
        assertTrue("key.loadToolbarActivator" in KeybindConfigStore.CORE_VANILLA_TRIGGERS)
        assertTrue("key.saveToolbarActivator" in KeybindConfigStore.CORE_VANILLA_TRIGGERS)

        val tempDir = Files.createTempDirectory("easykeybind-toolbar-test")
        try {
            val store = KeybindConfigStore(tempDir)
            store.load()
            assertTrue(store.isIgnored("key.loadToolbarActivator"))
            assertTrue(store.isIgnored("key.saveToolbarActivator"))

            store.setIgnored("key.loadToolbarActivator", false)
            assertFalse(store.isIgnored("key.loadToolbarActivator"))
            assertTrue(store.isManuallyUnignored("key.loadToolbarActivator"))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `ignores default trigger actions on mouse or modifier keys while allowing radial for two non-ignored mod triggers`() {
        val mouseLeft = KeyCode(KeyInputType.MOUSE, 0, "key.mouse.left", "Left Button")
        val mouseRight = KeyCode(KeyInputType.MOUSE, 1, "key.mouse.right", "Right Button")
        val lShift = KeyCode(KeyInputType.KEYBOARD, 340, "key.keyboard.left.shift", "Left Shift")
        val lCtrl = KeyCode(KeyInputType.KEYBOARD, 341, "key.keyboard.left.control", "Left Control")

        // key.attack is ignored by default -> key.attack + 1 mod trigger on LMB must NOT open radial
        val attackPlusOneMod = listOf(
            binding("key.attack", key = mouseLeft, active = true, ignored = true),
            binding("key.mod1.lmb", key = mouseLeft, active = true, ignored = false)
        )
        assertNull(
            ConflictDetector.detectRealConflict(
                pressedKey = mouseLeft,
                activeModifiers = emptySet(),
                allBindings = attackPlusOneMod,
                screenAllowsExecution = true
            )
        )

        // Two non-ignored mod triggers on LMB, RMB, LShift, or LCtrl SHOULD trigger radial normally
        for (key in listOf(mouseLeft, mouseRight, lShift, lCtrl)) {
            val twoModTriggers = listOf(
                binding("key.mod1.action", key = key, active = true, ignored = false),
                binding("key.mod2.action", key = key, active = true, ignored = false)
            )
            val result = ConflictDetector.detectRealConflict(
                pressedKey = key,
                activeModifiers = emptySet(),
                allBindings = twoModTriggers,
                screenAllowsExecution = true
            )
            assertNotNull(result, "Expected $key with 2 non-ignored mod triggers to trigger radial")
            assertEquals(2, result.conflictingBindings.size)
        }
    }

    @Test
    fun `config store seeds default ignored triggers once, preserves user unignore, and persists combatScrollMode`() {
        val tempDir = Files.createTempDirectory("easykeybind-defaults-test")
        try {
            val store = KeybindConfigStore(tempDir)
            store.load()

            // Default vanilla movement, basic actions, and hotbar triggers must be ignored initially
            for (defaultId in KeybindConfigStore.DEFAULT_IGNORED_TRIGGERS) {
                assertTrue(store.isIgnored(defaultId), "Expected $defaultId to be ignored by default")
            }
            assertFalse(store.isCombatScrollMode())

            // User unignores key.attack & key.jump and enables combatScrollMode
            store.setIgnoredBatch(listOf("key.attack", "key.jump"), false)
            assertTrue(store.toggleCombatScrollMode())

            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            // Because defaultsSeeded=true was saved, unignored defaults must NOT be re-added on reload
            assertFalse(reloaded.isIgnored("key.attack"))
            assertFalse(reloaded.isIgnored("key.jump"))
            assertTrue(reloaded.isIgnored("key.hotbar.1"))
            assertTrue(reloaded.isCombatScrollMode())
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `quick bind planner prioritizes unused single key, falls back to modifiers only when full, and blocks OS shortcuts`() {
        val target = binding("key.mod.target", key = keyR, modifier = KeyModifierType.NONE)

        // Priority 1: picks a single free alphanumeric key with NO modifier
        val p1 = QuickBindPlanner.findQuickAssignment(target, listOf(target))
        assertNotNull(p1)
        assertEquals(KeyModifierType.NONE, p1.modifier)
        assertTrue(QuickBindPlanner.isValidSingleQuickKey(p1.key.value))

        // Priority 2: occupy every valid single key -> falls back to safe Shift/Ctrl/RightAlt combo
        val occupied = KeyboardLayout.allKeys
            .filter { QuickBindPlanner.isValidSingleQuickKey(it.glfwCode) }
            .mapIndexed { idx, def ->
                binding(
                    id = "key.occupied.$idx",
                    key = KeyCode(def.inputType, def.glfwCode, "key.keyboard.${def.glfwCode}", def.displayTitle),
                    modifier = KeyModifierType.NONE
                )
            } + target
        val p2 = QuickBindPlanner.findQuickAssignment(target, occupied)
        assertNotNull(p2)
        assertTrue(p2.modifier in setOf(KeyModifierType.SHIFT, KeyModifierType.CONTROL, KeyModifierType.RIGHT_ALT))
        assertFalse(QuickBindPlanner.isOsReservedShortcut(p2.key.value, p2.modifier))

        // Verify OS-reserved shortcuts are strictly blocked
        assertTrue(QuickBindPlanner.isOsReservedShortcut(258, KeyModifierType.ALT))       // Alt+Tab
        assertTrue(QuickBindPlanner.isOsReservedShortcut(293, KeyModifierType.ALT))       // Alt+F4
        assertTrue(QuickBindPlanner.isOsReservedShortcut(256, KeyModifierType.ALT))       // Alt+Esc
        assertTrue(QuickBindPlanner.isOsReservedShortcut(32, KeyModifierType.ALT))        // Alt+Space
        assertTrue(QuickBindPlanner.isOsReservedShortcut(257, KeyModifierType.ALT))       // Alt+Enter
        assertTrue(QuickBindPlanner.isOsReservedShortcut(256, KeyModifierType.CONTROL))   // Ctrl+Esc
        assertTrue(QuickBindPlanner.isOsReservedShortcut(283, KeyModifierType.NONE))      // PrintScreen
        assertTrue(QuickBindPlanner.isOsReservedShortcut(281, KeyModifierType.NONE))      // ScrollLock
        assertTrue(QuickBindPlanner.isOsReservedShortcut(284, KeyModifierType.NONE))      // Pause
        assertTrue(QuickBindPlanner.isOsReservedShortcut(343, KeyModifierType.NONE))      // Super/Win
    }

    @Test
    fun `plans deterministic conflict auto-resolution moving only conflicting siblings to nearby free keys`() {
        val bindings = listOf(
            binding("key.first.ingame", key = keyR, context = KeyContextType.IN_GAME),
            binding("key.second.gui", key = keyR, context = KeyContextType.GUI),
            binding("key.third.ingame", key = keyR, context = KeyContextType.IN_GAME),
            binding("key.fourth.universal", key = keyR, context = KeyContextType.UNIVERSAL)
        )

        val moves = VirtualKeyboardState.planConflictAutoResolution(
            glfwCode = keyR.value,
            modifier = KeyModifierType.NONE,
            allBindings = bindings
        )

        // key.first.ingame and key.second.gui do not conflict with each other; third & fourth do and must move
        assertEquals(listOf("key.third.ingame", "key.fourth.universal"), moves.map { it.bindingId })
        assertTrue(moves.all { it.newKeyCode != keyR.value })
        assertEquals(2, moves.map { it.newKeyCode to it.newModifier }.distinct().size)
    }

    @Test
    fun `config store serves O(1) in-memory lookups with zero disk IO during gameplay reads or no-op writes`() {
        val tempDir = Files.createTempDirectory("easykeybind-no-io-test")
        try {
            val store = KeybindConfigStore(tempDir)
            store.load()
            store.setIgnored("key.gameplay.test", true)
            store.setRightAlt("key.gameplay.ralt", true)

            val ignoredJson = tempDir.resolve("easykeybind-ignored.json")
            val rightAltJson = tempDir.resolve("easykeybind-right-alt.json")
            assertTrue(Files.exists(ignoredJson))
            assertTrue(Files.exists(rightAltJson))

            // Remove JSON files after load: reads and no-op writes must stay purely in memory without touching disk
            Files.delete(ignoredJson)
            Files.delete(rightAltJson)

            assertTrue(store.isIgnored("key.gameplay.test"))
            assertFalse(store.isIgnored("key.gameplay.not_ignored"))
            assertTrue(store.isRightAlt("key.gameplay.ralt"))

            // No-op option calls must NOT trigger disk I/O
            store.setIgnored("key.gameplay.test", true)
            store.setIgnored("key.gameplay.not_ignored", false)
            store.setRightAlt("key.gameplay.ralt", true)
            store.setCombatScrollMode(false)

            assertFalse(Files.exists(ignoredJson))
            assertFalse(Files.exists(rightAltJson))

            // Actual option mutation DOES persist to JSON
            store.toggleIgnored("key.gameplay.test")
            assertTrue(Files.exists(ignoredJson))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `key-scoped pre-indexed candidate list matches full-list conflict detection`() {
        val all = listOf(
            binding("key.mod1.r", key = keyR, active = true),
            binding("key.mod2.r", key = keyR, active = true),
            binding("key.other.b", key = keyB, active = true)
        ) + (1..200).map { idx ->
            binding("key.filler.$idx", key = KeyCode(KeyInputType.KEYBOARD, 100 + idx, "k.$idx", "K$idx"), active = true)
        }

        val fullResult = ConflictDetector.detectRealConflict(
            pressedKey = keyR,
            activeModifiers = emptySet(),
            allBindings = all,
            screenAllowsExecution = true
        )
        val indexedCandidates = all.filter { it.key == keyR }
        val indexedResult = ConflictDetector.detectRealConflict(
            pressedKey = keyR,
            activeModifiers = emptySet(),
            allBindings = indexedCandidates,
            screenAllowsExecution = true
        )

        assertNotNull(fullResult)
        assertEquals(fullResult, indexedResult)
    }

    @Test
    fun `falls back to NONE bindings when held modifier has zero specific bindings, and strictly isolates when M+K exists`() {
        val bindingsWithZeroMod = listOf(
            binding("key.mod1.r_pure", key = keyR, modifier = KeyModifierType.NONE, active = true),
            binding("key.mod2.r_pure", key = keyR, modifier = KeyModifierType.NONE, active = true)
        )
        // Holding Shift (sneak), Ctrl (sprint), Alt, R-Shift, R-Ctrl, or R-Alt with ZERO M+R bindings
        // MUST fall back to base R (NONE) and open the radial!
        for (mod in listOf(
            KeyModifierType.SHIFT,
            KeyModifierType.CONTROL,
            KeyModifierType.ALT,
            KeyModifierType.RIGHT_SHIFT,
            KeyModifierType.RIGHT_CONTROL,
            KeyModifierType.RIGHT_ALT
        )) {
            val fallbackResult = ConflictDetector.detectRealConflict(
                pressedKey = keyR,
                activeModifiers = setOf(mod),
                allBindings = bindingsWithZeroMod,
                screenAllowsExecution = true
            )
            assertNotNull(fallbackResult, "Expected fallback to base R when holding $mod with zero $mod+R bindings")
            assertEquals(KeyModifierType.NONE, fallbackResult.activeModifier)
            assertEquals(listOf("key.mod1.r_pure", "key.mod2.r_pure"), fallbackResult.conflictingBindings.map { it.id })
        }

        // Holding Left Alt + R with 1 ALT+R binding and 2 NONE+R bindings must NOT open radial (never mixes NONE)
        val bindingsWithOneAlt = bindingsWithZeroMod +
            binding("key.mod3.alt_r", key = keyR, modifier = KeyModifierType.ALT, active = true)
        assertNull(
            ConflictDetector.detectRealConflict(
                pressedKey = keyR,
                activeModifiers = setOf(KeyModifierType.ALT),
                allBindings = bindingsWithOneAlt,
                screenAllowsExecution = true
            )
        )

        // Two ALT+R bindings conflict ONLY with each other, excluding NONE+R
        val bindingsWithTwoAlt = bindingsWithOneAlt +
            binding("key.mod4.alt_r", key = keyR, modifier = KeyModifierType.ALT, active = true)
        val altConflict = ConflictDetector.detectRealConflict(
            pressedKey = keyR,
            activeModifiers = setOf(KeyModifierType.ALT),
            allBindings = bindingsWithTwoAlt,
            screenAllowsExecution = true
        )
        assertNotNull(altConflict)
        assertEquals(KeyModifierType.ALT, altConflict.activeModifier)
        assertEquals(listOf("key.mod3.alt_r", "key.mod4.alt_r"), altConflict.conflictingBindings.map { it.id })
    }

    @Test
    fun `auto-ignores triggers sharing vanilla keys while honoring manuallyUnignoredTriggers and avoiding blanket UNIVERSAL ignore`() {
        val tempDir = Files.createTempDirectory("easykeybind-autoignore-test")
        try {
            val lCtrl = KeyCode(KeyInputType.KEYBOARD, 341, "key.keyboard.left.control", "Left Control")
            val keyG = KeyCode(KeyInputType.KEYBOARD, 71, "key.keyboard.g", "G")
            val store = KeybindConfigStore(tempDir)
            store.load()

            val initialBindings = listOf(
                binding("key.sprint", key = lCtrl, modifier = KeyModifierType.NONE),
                binding("key.mod.crawl", key = lCtrl, modifier = KeyModifierType.NONE),
                binding("key.mod.universal_g", key = keyG, modifier = KeyModifierType.NONE, context = KeyContextType.UNIVERSAL),
                binding("key.mod.sprint_with_shift", key = lCtrl, modifier = KeyModifierType.SHIFT)
            )
            store.applyAutoIgnoreRules(initialBindings)

            // Shares LCtrl+NONE with key.sprint -> auto-ignored
            assertTrue(store.isIgnored("key.mod.crawl"))
            // UNIVERSAL context on non-vanilla key G -> NOT auto-ignored
            assertFalse(store.isIgnored("key.mod.universal_g"))
            // Different modifier (Shift+LCtrl) -> NOT auto-ignored
            assertFalse(store.isIgnored("key.mod.sprint_with_shift"))

            // User explicitly clicks "Ativar no Radial" on key.mod.crawl -> added to manuallyUnignoredTriggers
            store.setIgnored("key.mod.crawl", false)
            assertFalse(store.isIgnored("key.mod.crawl"))
            assertTrue(store.isManuallyUnignored("key.mod.crawl"))

            // Re-running auto-ignore (e.g. client restart with a newly added mod sharing LCtrl) respects manual unignore
            val withNewMod = initialBindings + binding("key.newmod.prone", key = lCtrl, modifier = KeyModifierType.NONE)
            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            reloaded.applyAutoIgnoreRules(withNewMod)

            assertFalse(reloaded.isIgnored("key.mod.crawl"))
            assertTrue(reloaded.isIgnored("key.newmod.prone"))

            // Global reset clears manuallyUnignoredTriggers, right-alt, combatScrollMode and re-applies vanilla-key rules
            reloaded.setRightAlt("key.mod.universal_g", true)
            reloaded.setCombatScrollMode(true)
            reloaded.resetAllToDefaults(withNewMod)

            assertTrue(reloaded.isIgnored("key.mod.crawl"))
            assertFalse(reloaded.isManuallyUnignored("key.mod.crawl"))
            assertFalse(reloaded.isRightAlt("key.mod.universal_g"))
            assertFalse(reloaded.isCombatScrollMode())
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `tracks Mouse Block buttons LMB through M5 and dynamic M6 through M8 in virtual state and conflict detection`() {
        val lmb = KeyCode(KeyInputType.MOUSE, 0, "key.mouse.left", "Left Button")
        val m4 = KeyCode(KeyInputType.MOUSE, 3, "key.mouse.4", "Button 4")
        val m7 = KeyCode(KeyInputType.MOUSE, 6, "key.mouse.7", "Button 7")

        val baseOnlyBindings = listOf(
            binding("key.mod1.m4", key = m4, context = KeyContextType.IN_GAME),
            binding("key.mod2.m4", key = m4, context = KeyContextType.IN_GAME),
            binding("key.mod1.lmb", key = lmb, context = KeyContextType.IN_GAME)
        )
        val kbBase = VirtualKeyboardState("key.mod1.m4", KeyModifierType.NONE)
        kbBase.refresh(baseOnlyBindings)
        assertNull(kbBase.getCellState(KeyInputType.MOUSE, 5))
        assertNull(kbBase.getCellState(KeyInputType.MOUSE, 6))
        assertNull(kbBase.getCellState(KeyInputType.MOUSE, 7))

        val bindings = baseOnlyBindings + binding("key.mod1.m7", key = m7, context = KeyContextType.IN_GAME)
        val kb = VirtualKeyboardState("key.mod1.m4", KeyModifierType.NONE)
        kb.refresh(bindings, extraMouseButtons = setOf(5)) // M6 discovered on hardware, M7 from binding

        assertEquals(VirtualKeyStatus.IN_USE, kb.getCellState(KeyInputType.MOUSE, 0)?.status)
        assertEquals(VirtualKeyStatus.FREE, kb.getCellState(KeyInputType.MOUSE, 1)?.status)
        assertEquals(VirtualKeyStatus.CONFLICT, kb.getCellState(KeyInputType.MOUSE, 3)?.status)
        assertEquals(VirtualKeyStatus.FREE, kb.getCellState(KeyInputType.MOUSE, 5)?.status)
        assertEquals(VirtualKeyStatus.IN_USE, kb.getCellState(KeyInputType.MOUSE, 6)?.status)
        assertEquals(VirtualKeyStatus.FREE, kb.getCellState(KeyInputType.MOUSE, 7)?.status)

        // ConflictDetector on M4 detects both bindings
        val conflict = ConflictDetector.detectRealConflict(
            pressedKey = m4,
            activeModifiers = emptySet(),
            allBindings = bindings,
            screenAllowsExecution = true
        )
        assertNotNull(conflict)
        assertEquals(listOf("key.mod1.m4", "key.mod2.m4"), conflict.conflictingBindings.map { it.id })

        // Auto-resolution on Mouse 4 moves the second conflicting binding to a free keyboard key
        val moves = VirtualKeyboardState.planConflictAutoResolution(
            inputType = KeyInputType.MOUSE,
            code = 3,
            filter = ModifierFilter(standard = KeyModifierType.NONE),
            allBindings = bindings
        )
        assertEquals(listOf("key.mod2.m4"), moves.map { it.bindingId })
        assertTrue(moves.first().newKeyCode > 0)
    }

    @Test
    fun `isolates Right Shift and Right Control from generic Shift, Control, and None`() {
        val bindings = listOf(
            binding("key.plain.r", key = keyR, modifier = KeyModifierType.NONE),
            binding("key.lshift.r", key = keyR, modifier = KeyModifierType.SHIFT),
            binding("key.rshift1.r", key = keyR, modifier = KeyModifierType.RIGHT_SHIFT),
            binding("key.rshift2.r", key = keyR, modifier = KeyModifierType.RIGHT_SHIFT),
            binding("key.lctrl.r", key = keyR, modifier = KeyModifierType.CONTROL),
            binding("key.rctrl1.r", key = keyR, modifier = KeyModifierType.RIGHT_CONTROL),
            binding("key.rctrl2.r", key = keyR, modifier = KeyModifierType.RIGHT_CONTROL)
        )

        // R-Shift held -> ONLY key.rshift1.r and key.rshift2.r conflict
        val rShiftResult = ConflictDetector.detectRealConflict(
            pressedKey = keyR,
            activeModifiers = setOf(KeyModifierType.RIGHT_SHIFT, KeyModifierType.SHIFT),
            allBindings = bindings,
            screenAllowsExecution = true
        )
        assertNotNull(rShiftResult)
        assertEquals(KeyModifierType.RIGHT_SHIFT, rShiftResult.activeModifier)
        assertEquals(listOf("key.rshift1.r", "key.rshift2.r"), rShiftResult.conflictingBindings.map { it.id })

        // R-Ctrl held -> ONLY key.rctrl1.r and key.rctrl2.r conflict
        val rCtrlResult = ConflictDetector.detectRealConflict(
            pressedKey = keyR,
            activeModifiers = setOf(KeyModifierType.RIGHT_CONTROL, KeyModifierType.CONTROL),
            allBindings = bindings,
            screenAllowsExecution = true
        )
        assertNotNull(rCtrlResult)
        assertEquals(KeyModifierType.RIGHT_CONTROL, rCtrlResult.activeModifier)
        assertEquals(listOf("key.rctrl1.r", "key.rctrl2.r"), rCtrlResult.conflictingBindings.map { it.id })

        // Generic L-Shift held -> only 1 generic SHIFT binding -> no conflict
        assertNull(
            ConflictDetector.detectRealConflict(
                pressedKey = keyR,
                activeModifiers = setOf(KeyModifierType.SHIFT),
                allBindings = bindings,
                screenAllowsExecution = true
            )
        )

        // VirtualKeyboardState separates all cells strictly by ModifierFilter
        val kb = VirtualKeyboardState("", KeyModifierType.RIGHT_SHIFT)
        kb.refresh(bindings)
        assertEquals(VirtualKeyStatus.CONFLICT, kb.getCellState(keyR.value)?.status)
        assertEquals(listOf("key.rshift1.r", "key.rshift2.r"), kb.getCellState(keyR.value)?.allBindingsForKeyAndModifier?.map { it.id })

        kb.selectedModifier = KeyModifierType.RIGHT_CONTROL
        kb.refresh(bindings)
        assertEquals(VirtualKeyStatus.CONFLICT, kb.getCellState(keyR.value)?.status)
        assertEquals(listOf("key.rctrl1.r", "key.rctrl2.r"), kb.getCellState(keyR.value)?.allBindingsForKeyAndModifier?.map { it.id })
    }

    @Test
    fun `supports custom key chords like I + U and I + M4 across ConflictDetector, VirtualKeyboardState, and ConfigStore`() {
        val keyI = KeyCode(KeyInputType.KEYBOARD, 73, "key.keyboard.i", "I")
        val keyU = KeyCode(KeyInputType.KEYBOARD, 85, "key.keyboard.u", "U")
        val mouse4 = KeyCode(KeyInputType.MOUSE, 3, "key.mouse.4", "Button 4")

        val bindings = listOf(
            binding("key.plain.u1", key = keyU, modifier = KeyModifierType.NONE),
            binding("key.plain.u2", key = keyU, modifier = KeyModifierType.NONE),
            binding("key.chord.iu1", key = keyU, modifier = KeyModifierType.NONE).copy(customModifier = keyI),
            binding("key.chord.iu2", key = keyU, modifier = KeyModifierType.NONE).copy(customModifier = keyI),
            binding("key.chord.im4", key = mouse4, modifier = KeyModifierType.NONE).copy(customModifier = keyI)
        )

        // 1. Pressing U while I is held -> ONLY chorded bindings (iu1, iu2), NOT plain u1/u2
        val chordConflict = ConflictDetector.detectRealConflict(
            pressedKey = keyU,
            activeModifiers = emptySet(),
            allBindings = bindings,
            screenAllowsExecution = true,
            activeCustomModifiers = setOf(keyI)
        )
        assertNotNull(chordConflict)
        assertEquals(keyI, chordConflict.activeCustomModifier)
        assertEquals(listOf("key.chord.iu1", "key.chord.iu2"), chordConflict.conflictingBindings.map { it.id })

        // 2. Pressing M4 while I is held -> single chord binding (im4) -> no conflict
        assertNull(
            ConflictDetector.detectRealConflict(
                pressedKey = mouse4,
                activeModifiers = emptySet(),
                allBindings = bindings,
                screenAllowsExecution = true,
                activeCustomModifiers = setOf(keyI)
            )
        )

        // 3. Pressing U without I held -> only plain u1/u2 conflict
        val plainConflict = ConflictDetector.detectRealConflict(
            pressedKey = keyU,
            activeModifiers = emptySet(),
            allBindings = bindings,
            screenAllowsExecution = true,
            activeCustomModifiers = emptySet()
        )
        assertNotNull(plainConflict)
        assertNull(plainConflict.activeCustomModifier)
        assertEquals(listOf("key.plain.u1", "key.plain.u2"), plainConflict.conflictingBindings.map { it.id })

        // 4. VirtualKeyboardState filtering by custom modifier I shows U=CONFLICT, M4=IN_USE, B=FREE
        val kb = VirtualKeyboardState("", KeyModifierType.NONE, initialCustomModifier = keyI)
        kb.refresh(bindings)
        assertEquals(VirtualKeyStatus.CONFLICT, kb.getCellState(VirtualInputId(KeyInputType.KEYBOARD, 85))?.status)
        assertEquals(VirtualKeyStatus.IN_USE, kb.getCellState(VirtualInputId(KeyInputType.MOUSE, 3))?.status)
        assertEquals(VirtualKeyStatus.FREE, kb.getCellState(VirtualInputId(KeyInputType.KEYBOARD, 66))?.status)

        // 5. KeybindConfigStore persists right-shift, right-ctrl, and custom chords cleanly
        val tempDir = Files.createTempDirectory("easykeybind-chords-test")
        try {
            val store = KeybindConfigStore(tempDir)
            store.load()
            store.setRightSideModifier("key.mod.rshift", KeyModifierType.RIGHT_SHIFT)
            store.setRightSideModifier("key.mod.rctrl", KeyModifierType.RIGHT_CONTROL)
            store.setCustomModifier("key.chord.iu1", keyI)

            val chordsJson = tempDir.resolve("easykeybind-chords.json")
            assertTrue(Files.exists(chordsJson))

            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            assertEquals(KeyModifierType.RIGHT_SHIFT, reloaded.getRightSideModifier("key.mod.rshift"))
            assertEquals(KeyModifierType.RIGHT_CONTROL, reloaded.getRightSideModifier("key.mod.rctrl"))
            assertEquals(keyI, reloaded.getCustomModifier("key.chord.iu1"))

            // No-IO on identical writes
            Files.delete(chordsJson)
            reloaded.setCustomModifier("key.chord.iu1", keyI)
            assertFalse(Files.exists(chordsJson))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `auto-ignores combinations between core vanilla keys while keeping non-vanilla combos active`() {
        val tempDir = Files.createTempDirectory("easykeybind-vanilla-combo-test")
        try {
            val lShift = KeyCode(KeyInputType.KEYBOARD, 340, "key.keyboard.left.shift", "Left Shift")
            val lCtrl = KeyCode(KeyInputType.KEYBOARD, 341, "key.keyboard.left.control", "Left Control")
            val keyW = KeyCode(KeyInputType.KEYBOARD, 87, "key.keyboard.w", "W")
            val lmb = KeyCode(KeyInputType.MOUSE, 0, "key.mouse.left", "Left Button")
            val keyJ = KeyCode(KeyInputType.KEYBOARD, 74, "key.keyboard.j", "J")

            val bindings = listOf(
                binding("key.sneak", key = lShift, modifier = KeyModifierType.NONE),
                binding("key.sprint", key = lCtrl, modifier = KeyModifierType.NONE),
                binding("key.forward", key = keyW, modifier = KeyModifierType.NONE),
                binding("key.attack", key = lmb, modifier = KeyModifierType.NONE),
                // Combinations between two core vanilla keys -> auto-ignored
                binding("key.mod.shift_lmb", key = lmb, modifier = KeyModifierType.SHIFT),
                binding("key.mod.ctrl_lmb", key = lmb, modifier = KeyModifierType.CONTROL),
                binding("key.mod.w_lmb_chord", key = lmb, modifier = KeyModifierType.NONE).copy(customModifier = keyW),
                // Alt is NOT bound to any CORE_VANILLA_TRIGGER -> NOT auto-ignored
                binding("key.mod.alt_lmb", key = lmb, modifier = KeyModifierType.ALT),
                // Shift + J: J is NOT a core vanilla key -> NOT auto-ignored
                binding("key.mod.shift_j", key = keyJ, modifier = KeyModifierType.SHIFT)
            )

            val store = KeybindConfigStore(tempDir)
            store.load()
            store.applyAutoIgnoreRules(bindings)

            assertFalse(store.isIgnored(KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID))
            assertTrue(store.isIgnored("key.mod.shift_lmb"))
            assertTrue(store.isIgnored("key.mod.ctrl_lmb"))
            assertTrue(store.isIgnored("key.mod.w_lmb_chord"))
            assertFalse(store.isIgnored("key.mod.alt_lmb"))
            assertFalse(store.isIgnored("key.mod.shift_j"))

            // Even if Open Keybind Manager shares a key with a CORE_VANILLA_TRIGGER (e.g. W), it is never auto-ignored
            val openManagerOnW = listOf(
                binding("key.forward", key = keyW, modifier = KeyModifierType.NONE),
                binding(KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID, key = keyW, modifier = KeyModifierType.NONE)
            )
            store.applyAutoIgnoreRules(openManagerOnW)
            assertFalse(store.isIgnored(KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID))

            // Open Keybind Manager sharing a key with key.command triggers a real conflict
            val semicolon = KeyCode(KeyInputType.KEYBOARD, 59, "key.keyboard.semicolon", ";")
            val commandConflict = ConflictDetector.detectRealConflict(
                pressedKey = semicolon,
                activeModifiers = emptySet(),
                allBindings = listOf(
                    binding("key.command", key = semicolon, modifier = KeyModifierType.NONE, ignored = false),
                    binding(KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID, key = semicolon, modifier = KeyModifierType.NONE, ignored = false)
                ),
                screenAllowsExecution = true
            )
            assertNotNull(commandConflict)
            assertEquals(
                setOf("key.command", KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID),
                commandConflict.conflictingBindings.map { it.id }.toSet()
            )

            // Manual unignore on Shift + LMB is honored across future reloads
            store.setIgnored("key.mod.shift_lmb", false)
            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            reloaded.applyAutoIgnoreRules(bindings)
            assertFalse(reloaded.isIgnored("key.mod.shift_lmb"))
            assertTrue(reloaded.isIgnored("key.mod.ctrl_lmb"))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `prioritizes ignored custom chord or modifier combination over conflicting base key bindings`() {
        val keyG = KeyCode(KeyInputType.KEYBOARD, 71, "key.keyboard.g", "G")
        val keyM = KeyCode(KeyInputType.KEYBOARD, 77, "key.keyboard.m", "M")

        // Base key G has 2 conflicting non-ignored actions; ignored key.inventory is bound to M + G
        val basePlusIgnoredChord = listOf(
            binding("key.mod1.g", key = keyG, modifier = KeyModifierType.NONE, ignored = false),
            binding("key.mod2.g", key = keyG, modifier = KeyModifierType.NONE, ignored = false),
            binding("key.inventory", key = keyG, modifier = KeyModifierType.NONE, ignored = true)
                .copy(customModifier = keyM)
        )

        // Pressing M + G must NEVER fall back to G alone -> returns null (executes M + G directly)
        assertNull(
            ConflictDetector.detectRealConflict(
                pressedKey = keyG,
                activeModifiers = emptySet(),
                allBindings = basePlusIgnoredChord,
                screenAllowsExecution = true,
                activeCustomModifiers = setOf(keyM)
            )
        )

        // Adding 1 non-ignored chord on M + G (1 ignored + 1 non-ignored on M + G) -> still 1 non-ignored -> no radial
        val oneNonIgnoredChord = basePlusIgnoredChord +
            binding("key.mod3.mg", key = keyG, modifier = KeyModifierType.NONE, ignored = false)
                .copy(customModifier = keyM)
        assertNull(
            ConflictDetector.detectRealConflict(
                pressedKey = keyG,
                activeModifiers = emptySet(),
                allBindings = oneNonIgnoredChord,
                screenAllowsExecution = true,
                activeCustomModifiers = setOf(keyM)
            )
        )

        // Adding 2nd non-ignored chord on M + G -> opens radial strictly for the 2 non-ignored M + G actions
        val twoNonIgnoredChords = oneNonIgnoredChord +
            binding("key.mod4.mg", key = keyG, modifier = KeyModifierType.NONE, ignored = false)
                .copy(customModifier = keyM)
        val chordRadial = ConflictDetector.detectRealConflict(
            pressedKey = keyG,
            activeModifiers = emptySet(),
            allBindings = twoNonIgnoredChords,
            screenAllowsExecution = true,
            activeCustomModifiers = setOf(keyM)
        )
        assertNotNull(chordRadial)
        assertEquals(keyM, chordRadial.activeCustomModifier)
        assertEquals(listOf("key.mod3.mg", "key.mod4.mg"), chordRadial.conflictingBindings.map { it.id })

        // Standard and right-side modifiers (e.g. Shift + G or R-Shift + G) with ignored key.inventory also never fall back to base G
        val modifiedIgnored = listOf(
            binding("key.mod1.g", key = keyG, modifier = KeyModifierType.NONE, ignored = false),
            binding("key.mod2.g", key = keyG, modifier = KeyModifierType.NONE, ignored = false),
            binding("key.inventory", key = keyG, modifier = KeyModifierType.SHIFT, ignored = true),
            binding("key.backpack", key = keyG, modifier = KeyModifierType.RIGHT_SHIFT, ignored = true)
        )
        assertNull(
            ConflictDetector.detectRealConflict(
                pressedKey = keyG,
                activeModifiers = setOf(KeyModifierType.SHIFT),
                allBindings = modifiedIgnored,
                screenAllowsExecution = true
            )
        )
        assertNull(
            ConflictDetector.detectRealConflict(
                pressedKey = keyG,
                activeModifiers = setOf(KeyModifierType.RIGHT_SHIFT),
                allBindings = modifiedIgnored,
                screenAllowsExecution = true
            )
        )
    }

    @Test
    fun `marks standard, right-side, custom chord, and active filter keys as modifier in VirtualKeyboardState`() {
        val keyG = KeyCode(KeyInputType.KEYBOARD, 71, "key.keyboard.g", "G")
        val keyM = KeyCode(KeyInputType.KEYBOARD, 77, "key.keyboard.m", "M")
        val lShift = KeyCode(KeyInputType.KEYBOARD, 340, "key.keyboard.left.shift", "Left Shift")

        val bindings = listOf(
            // LShift is bound directly (IN_USE) AND used as SHIFT modifier for Shift+R
            binding("key.sneak", key = lShift, modifier = KeyModifierType.NONE),
            binding("key.mod.shift_r", key = keyR, modifier = KeyModifierType.SHIFT),
            // R-Ctrl used as RIGHT_CONTROL modifier for R-Ctrl+B
            binding("key.mod.rctrl_b", key = keyB, modifier = KeyModifierType.RIGHT_CONTROL),
            // M is bound directly AND used as custom chord M+G (dual status: IN_USE + isModifierInUse)
            binding("key.mod.map", key = keyM, modifier = KeyModifierType.NONE),
            binding("key.inventory", key = keyG, modifier = KeyModifierType.NONE).copy(customModifier = keyM),
            // Unbound action with modifier must NOT mark R-Alt as modifier in use
            binding("key.mod.unbound", key = KeyCode.UNKNOWN, modifier = KeyModifierType.RIGHT_ALT)
        )

        val kb = VirtualKeyboardState("", KeyModifierType.NONE)
        kb.refresh(bindings)

        // L-Shift (340): IN_USE + isModifierInUse
        val lShiftCell = kb.getCellState(340)
        assertNotNull(lShiftCell)
        assertEquals(VirtualKeyStatus.IN_USE, lShiftCell.status)
        assertTrue(lShiftCell.isModifierInUse)
        assertEquals(listOf("key.mod.shift_r"), lShiftCell.modifierUsedInBindings.map { it.id })
        assertFalse(lShiftCell.isActiveModifierFilter)

        // R-Ctrl (345): FREE + isModifierInUse
        val rCtrlCell = kb.getCellState(345)
        assertNotNull(rCtrlCell)
        assertEquals(VirtualKeyStatus.FREE, rCtrlCell.status)
        assertTrue(rCtrlCell.isModifierInUse)
        assertEquals(listOf("key.mod.rctrl_b"), rCtrlCell.modifierUsedInBindings.map { it.id })

        // M (77): IN_USE + isModifierInUse (custom chord M+G)
        val mCell = kb.getCellState(77)
        assertNotNull(mCell)
        assertEquals(VirtualKeyStatus.IN_USE, mCell.status)
        assertTrue(mCell.isModifierInUse)
        assertEquals(listOf("key.inventory"), mCell.modifierUsedInBindings.map { it.id })

        // R-Alt (346): unbound action ignored -> not modifier in use
        val rAltCell = kb.getCellState(346)
        assertNotNull(rAltCell)
        assertFalse(rAltCell.isModifierInUse)

        // Selecting ALT filter in top bar marks L-Alt (342) as isActiveModifierFilter
        kb.selectedModifier = KeyModifierType.ALT
        kb.refresh(bindings)
        assertTrue(kb.getCellState(342)?.isActiveModifierFilter == true)
        assertFalse(kb.getCellState(346)?.isActiveModifierFilter == true)

        // Selecting custom modifier M marks M (77) as isActiveModifierFilter while preserving permanent isModifierInUse
        kb.customModifierKey = keyM
        kb.refresh(bindings)
        assertTrue(kb.getCellState(77)?.isActiveModifierFilter == true)
        assertTrue(kb.getCellState(77)?.isModifierInUse == true)
        assertFalse(kb.getCellState(342)?.isActiveModifierFilter == true)
    }

    @Test
    fun `remember choice pre-selects saved slice, executes on double-tap within 280ms, and disables both when OFF`() {
        val tempDir = Files.createTempDirectory("easykeybind-remember-choice-test")
        try {
            val store = KeybindConfigStore(tempDir)
            store.load()
            assertFalse(store.isRememberChoice())

            assertTrue(store.toggleRememberChoice())
            assertTrue(store.isRememberChoice())

            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            assertTrue(reloaded.isRememberChoice())

            reloaded.resetAllToDefaults(emptyList())
            assertFalse(reloaded.isRememberChoice())

            // Pre-selection ON vs OFF
            assertEquals(
                2,
                RememberChoiceTracker.resolveInitialSliceIndex(
                    rememberChoiceEnabled = true,
                    rememberedIndex = 2,
                    sliceCount = 4
                )
            )
            // Out-of-bounds falls back to 0
            assertEquals(
                0,
                RememberChoiceTracker.resolveInitialSliceIndex(
                    rememberChoiceEnabled = true,
                    rememberedIndex = 5,
                    sliceCount = 4
                )
            )
            // OFF always starts at index 0
            assertEquals(
                0,
                RememberChoiceTracker.resolveInitialSliceIndex(
                    rememberChoiceEnabled = false,
                    rememberedIndex = 2,
                    sliceCount = 4
                )
            )

            // Double-tap <= 280 ms when ON executes saved slice
            assertEquals(
                1,
                RememberChoiceTracker.resolveDoubleTapSliceIndex(
                    rememberChoiceEnabled = true,
                    rememberedIndex = 1,
                    sliceCount = 3,
                    openTimestampMs = 1000L,
                    nowMs = 1280L
                )
            )
            // > 280 ms does not auto-execute
            assertNull(
                RememberChoiceTracker.resolveDoubleTapSliceIndex(
                    rememberChoiceEnabled = true,
                    rememberedIndex = 1,
                    sliceCount = 3,
                    openTimestampMs = 1000L,
                    nowMs = 1281L
                )
            )
            // No saved choice yet -> null
            assertNull(
                RememberChoiceTracker.resolveDoubleTapSliceIndex(
                    rememberChoiceEnabled = true,
                    rememberedIndex = null,
                    sliceCount = 3,
                    openTimestampMs = 1000L,
                    nowMs = 1100L
                )
            )
            // Remember Choice OFF disables double-tap completely even at 50ms
            assertNull(
                RememberChoiceTracker.resolveDoubleTapSliceIndex(
                    rememberChoiceEnabled = false,
                    rememberedIndex = 1,
                    sliceCount = 3,
                    openTimestampMs = 1000L,
                    nowMs = 1050L
                )
            )
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `maps ABNT2 slash key to scancode 115 and supports it across VirtualKeyboardState, ConflictDetector, and AutoResolve`() {
        val slashKeyDef = KeyboardLayout.allKeys.firstOrNull {
            it.inputType == KeyInputType.SCANCODE && it.glfwCode == 115
        }
        assertNotNull(slashKeyDef, "Expected ABNT2 / key mapped as SCANCODE 115")
        assertEquals("/", slashKeyDef.label)
        assertEquals(4, slashKeyDef.rowIndex)
        assertEquals(12.25f, slashKeyDef.xUnits)
        // Old World 1 (161) must no longer be mapped as /
        assertNull(KeyboardLayout.allKeys.firstOrNull { it.inputType == KeyInputType.KEYBOARD && it.glfwCode == 161 })

        val scancode115 = KeyCode(KeyInputType.SCANCODE, 115, "scancode.115", "/")
        val bindings = listOf(
            binding(KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID, key = scancode115, context = KeyContextType.UNIVERSAL),
            binding("key.mod.abnt2_slash", key = scancode115, context = KeyContextType.IN_GAME)
        )

        val kb = VirtualKeyboardState(KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID, KeyModifierType.NONE)
        kb.refresh(bindings)
        val cell = kb.getCellState(KeyInputType.SCANCODE, 115)
        assertNotNull(cell)
        assertEquals(VirtualKeyStatus.CONFLICT, cell.status)
        assertTrue(cell.isAssignedToTarget)

        val conflict = ConflictDetector.detectRealConflict(
            pressedKey = scancode115,
            activeModifiers = emptySet(),
            allBindings = bindings,
            screenAllowsExecution = true
        )
        assertNotNull(conflict)
        assertEquals(KeyInputType.SCANCODE, conflict.pressedKey.type)
        assertEquals(115, conflict.pressedKey.value)

        val moves = VirtualKeyboardState.planConflictAutoResolution(
            inputType = KeyInputType.SCANCODE,
            code = 115,
            filter = ModifierFilter(standard = KeyModifierType.NONE),
            allBindings = bindings
        )
        assertEquals(listOf("key.mod.abnt2_slash"), moves.map { it.bindingId })
        assertFalse(moves.first().newInputType == KeyInputType.SCANCODE && moves.first().newKeyCode == 115)
    }

    @Test
    fun `never ignores Open Keybind Manager and prioritizes opening manager directly over ignored siblings`() {
        val tempDir = Files.createTempDirectory("easykeybind-manager-priority-test")
        try {
            val store = KeybindConfigStore(tempDir)
            store.load()

            // Attempting to ignore OPEN_MANAGER_KEY via any mutation API must be rejected
            assertFalse(store.toggleIgnored(KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID))
            assertFalse(store.isIgnored(KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID))

            store.setIgnored(KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID, true)
            assertFalse(store.isIgnored(KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID))

            store.setIgnoredBatch(listOf("key.command", KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID), true)
            assertTrue(store.isIgnored("key.command"))
            assertFalse(store.isIgnored(KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID))

            // Even if manually injected into JSON on disk, load() strips MOD_OPEN_MANAGER_KEY_ID
            val ignoredFile = tempDir.resolve("easykeybind-ignored.json")
            Files.writeString(
                ignoredFile,
                """{"defaultsSeeded":true,"ignoredKeyMappings":["key.command","${KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID}"],"manuallyUnignoredTriggers":[]}"""
            )
            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            assertTrue(reloaded.isIgnored("key.command"))
            assertFalse(reloaded.isIgnored(KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID))

            // Shared key `;` where key.command IS ignored -> no radial conflict, direct manager open = true
            val semicolon = KeyCode(KeyInputType.KEYBOARD, 59, "key.keyboard.semicolon", ";")
            val sharedWithIgnored = listOf(
                binding("key.command", key = semicolon, context = KeyContextType.IN_GAME, ignored = true),
                binding(KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID, key = semicolon, context = KeyContextType.UNIVERSAL, ignored = false)
            )
            assertNull(
                ConflictDetector.detectRealConflict(
                    pressedKey = semicolon,
                    activeModifiers = emptySet(),
                    allBindings = sharedWithIgnored,
                    screenAllowsExecution = true
                )
            )
            assertTrue(
                ConflictDetector.shouldOpenManagerDirectly(
                    pressedKey = semicolon,
                    activeModifiers = emptySet(),
                    allBindings = sharedWithIgnored,
                    screenAllowsExecution = true
                )
            )

            // Shared key `;` where key.command is NOT ignored -> real radial conflict, direct manager open = false
            val sharedWithActive = listOf(
                binding("key.command", key = semicolon, context = KeyContextType.IN_GAME, ignored = false),
                binding(KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID, key = semicolon, context = KeyContextType.UNIVERSAL, ignored = false)
            )
            val radialResult = ConflictDetector.detectRealConflict(
                pressedKey = semicolon,
                activeModifiers = emptySet(),
                allBindings = sharedWithActive,
                screenAllowsExecution = true
            )
            assertNotNull(radialResult)
            assertEquals(2, radialResult.conflictingBindings.size)
            assertFalse(
                ConflictDetector.shouldOpenManagerDirectly(
                    pressedKey = semicolon,
                    activeModifiers = emptySet(),
                    allBindings = sharedWithActive,
                    screenAllowsExecution = true
                )
            )
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `filters QuickBindPlanner and AutoResolve candidates to physically available layout keys`() {
        val slashKey = KeyCode(KeyInputType.KEYBOARD, 47, "key.keyboard.slash", "/")
        val scancode115Id = VirtualInputId(KeyInputType.SCANCODE, 115)
        val world2Id = VirtualInputId(KeyInputType.KEYBOARD, 162)
        val keyHId = VirtualInputId(KeyInputType.KEYBOARD, 72)

        // Simulate an ANSI US / QWERTZ layout where scancode.115 and WORLD_2 (162) do not exist,
        // and only H (72) and R (82) are available on the layout (with H unused).
        val ansiAvailableIds = setOf(
            keyHId,
            VirtualInputId(KeyInputType.KEYBOARD, 82),
            VirtualInputId(KeyInputType.KEYBOARD, 47)
        )

        val target = binding("key.mod.target", key = slashKey, context = KeyContextType.IN_GAME)
        val conflictSibling = binding("key.mod.sibling", key = slashKey, context = KeyContextType.UNIVERSAL)
        val busyR = binding("key.mod.busy_r", key = keyR, context = KeyContextType.IN_GAME)
        val allBindings = listOf(target, conflictSibling, busyR)

        val quickPlan = QuickBindPlanner.findQuickAssignment(
            target = target,
            allBindings = allBindings,
            availableInputIds = ansiAvailableIds
        )
        assertNotNull(quickPlan)
        assertEquals(KeyInputType.KEYBOARD, quickPlan.key.type)
        assertEquals(72, quickPlan.key.value)
        assertEquals(KeyModifierType.NONE, quickPlan.modifier)

        // When only scancode.115 / WORLD_2 are excluded and the single allowed key H is occupied in IN_GAME,
        // QuickBindPlanner must fall back to Shift+H rather than assigning scancode.115 or WORLD_2.
        val busyH = binding("key.mod.busy_h", key = KeyCode(KeyInputType.KEYBOARD, 72, "key.keyboard.h", "H"), context = KeyContextType.IN_GAME)
        val onlyHAndR = listOf(target, conflictSibling, busyR, busyH)
        val modFallbackPlan = QuickBindPlanner.findQuickAssignment(
            target = target,
            allBindings = onlyHAndR,
            availableInputIds = setOf(keyHId, VirtualInputId(KeyInputType.KEYBOARD, 82))
        )
        assertNotNull(modFallbackPlan)
        assertFalse(modFallbackPlan.key.type == KeyInputType.SCANCODE && modFallbackPlan.key.value == 115)
        assertFalse(modFallbackPlan.key.type == KeyInputType.KEYBOARD && modFallbackPlan.key.value == 162)
        assertEquals(KeyModifierType.SHIFT, modFallbackPlan.modifier)

        // Auto-resolve must also never move a conflicting binding to scancode.115 or WORLD_2 on ANSI/QWERTZ
        val autoMoves = VirtualKeyboardState.planConflictAutoResolution(
            inputType = KeyInputType.KEYBOARD,
            code = 47,
            filter = ModifierFilter(standard = KeyModifierType.NONE),
            allBindings = allBindings,
            availableInputIds = ansiAvailableIds
        )
        assertEquals(listOf("key.mod.sibling"), autoMoves.map { it.bindingId })
        val moved = autoMoves.first()
        assertEquals(KeyInputType.KEYBOARD, moved.newInputType)
        assertEquals(72, moved.newKeyCode)
        assertFalse(VirtualInputId(moved.newInputType, moved.newKeyCode) == scancode115Id)
        assertFalse(VirtualInputId(moved.newInputType, moved.newKeyCode) == world2Id)
    }

    @Test
    fun `defers solo modifier action only when key has 1 active solo binding and at least 1 active chord`() {
        val keyI = KeyCode(KeyInputType.KEYBOARD, 73, "key.keyboard.i", "I")

        // 1. Key B has 1 solo IN_GAME binding (Open Backpack) and 1 active chord (B + R -> Reload) -> MUST defer
        val soloPlusChord = listOf(
            binding("key.backpack.open", key = keyB, context = KeyContextType.IN_GAME, active = true),
            binding("key.tacz.reload", key = keyR, context = KeyContextType.IN_GAME, active = true).copy(customModifier = keyB)
        )
        val deferred = ConflictDetector.findDeferrableSoloModifierTarget(
            pressedKey = keyB,
            activeModifiers = emptySet(),
            allBindings = soloPlusChord,
            screenAllowsExecution = true,
            isScreenOpen = false
        )
        assertNotNull(deferred)
        assertEquals("key.backpack.open", deferred.id)
        assertTrue(ConflictDetector.hasSoloActionWithBoundChord(keyB, soloPlusChord))

        // 2. If chord is strictly GUI-only while in-game (isScreenOpen=false), do NOT defer solo IN_GAME key
        val soloPlusGuiOnlyChord = listOf(
            binding("key.backpack.open", key = keyB, context = KeyContextType.IN_GAME, active = true),
            binding("key.jei.recipe", key = keyR, context = KeyContextType.GUI, active = false).copy(customModifier = keyB)
        )
        assertNull(
            ConflictDetector.findDeferrableSoloModifierTarget(
                pressedKey = keyB,
                activeModifiers = emptySet(),
                allBindings = soloPlusGuiOnlyChord,
                screenAllowsExecution = true,
                isScreenOpen = false
            )
        )

        // 3. Key B has 2 active solo bindings (conflict opens radial) -> must NOT defer solo
        val conflictPlusChord = soloPlusChord +
            binding("key.other.b", key = keyB, context = KeyContextType.IN_GAME, active = true)
        assertNull(
            ConflictDetector.findDeferrableSoloModifierTarget(
                pressedKey = keyB,
                activeModifiers = emptySet(),
                allBindings = conflictPlusChord,
                screenAllowsExecution = true,
                isScreenOpen = false
            )
        )
        assertFalse(ConflictDetector.hasSoloActionWithBoundChord(keyB, conflictPlusChord))

        // 4. Key B has 0 active solo bindings (or only ignored solo) -> must NOT defer
        val ignoredSoloPlusChord = listOf(
            binding("key.backpack.open", key = keyB, context = KeyContextType.IN_GAME, active = true, ignored = true),
            binding("key.tacz.reload", key = keyR, context = KeyContextType.IN_GAME, active = true).copy(customModifier = keyB)
        )
        assertNull(
            ConflictDetector.findDeferrableSoloModifierTarget(
                pressedKey = keyB,
                activeModifiers = emptySet(),
                allBindings = ignoredSoloPlusChord,
                screenAllowsExecution = true,
                isScreenOpen = false
            )
        )

        // 5. Key B completes another held chord (I + B) -> must NOT defer B as a modifier
        val completingOtherChord = soloPlusChord +
            binding("key.mod.ib", key = keyB, context = KeyContextType.IN_GAME, active = true).copy(customModifier = keyI)
        assertNull(
            ConflictDetector.findDeferrableSoloModifierTarget(
                pressedKey = keyB,
                activeModifiers = emptySet(),
                allBindings = completingOtherChord,
                screenAllowsExecution = true,
                isScreenOpen = false,
                activeCustomModifiers = setOf(keyI)
            )
        )
    }

    @Test
    fun `collects modifier chords for satellite radial by context and cycles unified main plus satellite index`() {
        val keyG = KeyCode(KeyInputType.KEYBOARD, 71, "key.keyboard.g", "G")
        val all = listOf(
            binding("key.solo.b", key = keyB, context = KeyContextType.IN_GAME, active = true),
            binding("key.chord.br", key = keyR, context = KeyContextType.IN_GAME, active = false).copy(customModifier = keyB),
            binding("key.chord.bg_gui", key = keyG, context = KeyContextType.GUI, active = true).copy(customModifier = keyB),
            binding("key.chord.b_ignored", key = keyG, context = KeyContextType.UNIVERSAL, active = true, ignored = true).copy(customModifier = keyB)
        )

        // In-game normal: excludes GUI-only and ignored chords (even if active flag was stale because RadialScreen is open)
        val inGameSatellite = ConflictDetector.collectModifierChords(
            modifierKey = keyB,
            allBindings = all,
            isScreenOpen = false,
            includeIgnored = false
        )
        assertEquals(listOf("key.chord.br"), inGameSatellite.map { it.id })

        // GUI normal: excludes IN_GAME-only and ignored chords
        val guiSatellite = ConflictDetector.collectModifierChords(
            modifierKey = keyB,
            allBindings = all,
            isScreenOpen = true,
            includeIgnored = false
        )
        assertEquals(listOf("key.chord.bg_gui"), guiSatellite.map { it.id })

        // Forced Inspect mode includes ignored chords too
        val forcedSatellite = ConflictDetector.collectModifierChords(
            modifierKey = keyB,
            allBindings = all,
            isScreenOpen = false,
            includeIgnored = true
        )
        assertEquals(listOf("key.chord.br", "key.chord.bg_gui", "key.chord.b_ignored"), forcedSatellite.map { it.id })

        // Unified scroll stepping across 3 main slices + 2 satellite slices (total = 5)
        assertEquals(1, RadialGeometry.stepUnifiedIndex(0, -1.0, mainCount = 3, satelliteCount = 2))
        assertEquals(3, RadialGeometry.stepUnifiedIndex(2, -1.0, mainCount = 3, satelliteCount = 2)) // jumps into satellite
        assertEquals(4, RadialGeometry.stepUnifiedIndex(3, -1.0, mainCount = 3, satelliteCount = 2))
        assertEquals(0, RadialGeometry.stepUnifiedIndex(4, -1.0, mainCount = 3, satelliteCount = 2)) // wraps to main[0]
        assertEquals(4, RadialGeometry.stepUnifiedIndex(0, 1.0, mainCount = 3, satelliteCount = 2)) // backward wraps to sat[1]
        assertEquals(1, RadialGeometry.stepUnifiedIndex(0, -1.0, mainCount = 0, satelliteCount = 2)) // forced inspect 0 main slices
    }

    @Test
    fun `resolves same-key retrigger with explicit selection regardless of Remember Choice and returns null when unconfirmed`() {
        // 1. Remember Choice ON with saved index -> returns saved index (no time limit)
        assertEquals(
            2,
            RememberChoiceTracker.resolveRetriggerSliceIndex(
                rememberChoiceEnabled = true,
                rememberedIndex = 2,
                explicitlyHighlightedIndex = null,
                sliceCount = 5
            )
        )
        assertEquals(
            2,
            RememberChoiceTracker.resolveInitialRememberedIndex(
                rememberChoiceEnabled = true,
                rememberedIndex = 2,
                sliceCount = 5
            )
        )

        // 2. Remember Choice ON with explicit hover/scroll highlight -> prefers explicit index over saved index
        assertEquals(
            4,
            RememberChoiceTracker.resolveRetriggerSliceIndex(
                rememberChoiceEnabled = true,
                rememberedIndex = 2,
                explicitlyHighlightedIndex = 4,
                sliceCount = 5
            )
        )

        // 3. Remember Choice ON with no saved index and no explicit highlight -> null (closes without guessing 0)
        assertNull(
            RememberChoiceTracker.resolveRetriggerSliceIndex(
                rememberChoiceEnabled = true,
                rememberedIndex = null,
                explicitlyHighlightedIndex = null,
                sliceCount = 5
            )
        )
        assertNull(
            RememberChoiceTracker.resolveInitialRememberedIndex(
                rememberChoiceEnabled = true,
                rememberedIndex = null,
                sliceCount = 5
            )
        )

        // 4. Remember Choice OFF with explicit hover/scroll highlight -> executes explicitly selected slice
        assertEquals(
            4,
            RememberChoiceTracker.resolveRetriggerSliceIndex(
                rememberChoiceEnabled = false,
                rememberedIndex = 2,
                explicitlyHighlightedIndex = 4,
                sliceCount = 5
            )
        )

        // 5. Remember Choice OFF without explicit highlight -> null (closes radial without executing any action)
        assertNull(
            RememberChoiceTracker.resolveRetriggerSliceIndex(
                rememberChoiceEnabled = false,
                rememberedIndex = 2,
                explicitlyHighlightedIndex = null,
                sliceCount = 5
            )
        )
        assertNull(
            RememberChoiceTracker.resolveInitialRememberedIndex(
                rememberChoiceEnabled = false,
                rememberedIndex = 2,
                sliceCount = 5
            )
        )

        // 5. Context compatibility check for held-radial chords
        val inGameChord = binding("key.chord.ingame", key = keyB, context = KeyContextType.IN_GAME, active = true)
        val guiChord = binding("key.chord.gui", key = keyB, context = KeyContextType.GUI, active = true)
        val universalChord = binding("key.chord.univ", key = keyB, context = KeyContextType.UNIVERSAL, active = true)
        assertTrue(ConflictDetector.isBindingCompatibleWithContext(inGameChord, isScreenOpen = false))
        assertFalse(ConflictDetector.isBindingCompatibleWithContext(inGameChord, isScreenOpen = true))
        assertFalse(ConflictDetector.isBindingCompatibleWithContext(guiChord, isScreenOpen = false))
        assertTrue(ConflictDetector.isBindingCompatibleWithContext(guiChord, isScreenOpen = true))
        assertTrue(ConflictDetector.isBindingCompatibleWithContext(universalChord, isScreenOpen = false))
        assertTrue(ConflictDetector.isBindingCompatibleWithContext(universalChord, isScreenOpen = true))
    }

    @Test
    fun `preserves pre-held mouse buttons across radial open and close while requiring fresh press to interact`() {
        // Player holds LMB (0) and RMB (1) when radial opens via Mouse 4 (3)
        val tracker = RadialMouseHoldTracker(initialHeldButtons = setOf(0, 1, 3))

        assertTrue(tracker.isPreHeld(0))
        assertTrue(tracker.isPreHeld(1))
        assertFalse(tracker.isPreHeld(2))

        // Without a fresh press inside radial, mouseClicked / mouseReleased are blocked for pre-held & untouched buttons
        assertFalse(tracker.shouldAllowMouseClicked(0))
        assertFalse(tracker.shouldAllowMouseClicked(1))
        assertFalse(tracker.shouldAllowMouseClicked(2))
        assertFalse(tracker.consumeMouseReleased(0))
        assertFalse(tracker.consumeMouseReleased(1))
        assertFalse(tracker.consumeMouseReleased(2))

        // Releasing pre-held LMB (0) inside radial clears pre-held status (so isDown becomes false)
        // and STILL must NOT allow mouseReleased to trigger radial slice selection
        assertTrue(tracker.onRawRelease(0))
        assertFalse(tracker.isPreHeld(0))
        assertFalse(tracker.onRawRelease(0))
        assertFalse(tracker.consumeMouseReleased(0))

        // Freshly clicking LMB (0) after opening IS allowed for slice/context interaction
        tracker.onRawPress(0)
        assertTrue(tracker.shouldAllowMouseClicked(0))

        // Closing radial while RMB (1) and freshly-clicked LMB (0) + trigger M4 (3) are down:
        // ONLY RMB (1) is preserved (excludes freshly-clicked LMB 0 and radial trigger M4 3)
        assertEquals(
            setOf(1),
            tracker.getPreservedButtonsOnClose(
                physicallyDownButtons = setOf(0, 1, 3),
                excludedTriggerButton = 3
            )
        )

        // Fresh release consumes pressedAfterOpen state once
        assertTrue(tracker.consumeMouseReleased(0))
        assertFalse(tracker.consumeMouseReleased(0))

        // Polling prune removes pre-held buttons that were released silently (e.g. window unfocused)
        tracker.pruneReleasedButtons(emptySet())
        assertTrue(tracker.getPreHeldSnapshot().isEmpty())
    }

    @Test
    fun `blocks UI-consumed mouse press from leaking to gameplay until GLFW_RELEASE is discarded while preserving other pre-held buttons`() {
        // Player holds RMB (1) before opening radial with Free Look OFF, then clicks Free Look OFF -> ON with LMB (0)
        val tracker = RadialMouseHoldTracker(initialHeldButtons = setOf(1))

        assertTrue(tracker.isPreHeld(1))
        assertFalse(tracker.isUiConsumedButton(0))

        // LMB (0) is pressed after opening and handled by UI ("Free Look: OFF" pill)
        tracker.onRawPress(0)
        assertTrue(tracker.shouldAllowMouseClicked(0))
        tracker.markUiConsumedPress(0)

        assertTrue(tracker.isUiConsumedButton(0))
        assertFalse(tracker.isPreHeld(0))
        assertFalse(tracker.shouldAllowMouseClicked(0))
        assertFalse(tracker.consumeMouseReleased(0))

        // While LMB (0) is still held and RMB (1) is pre-held, pruning while window is active keeps 0 UI-consumed
        tracker.pruneReleasedButtons(setOf(0, 1))
        assertTrue(tracker.isUiConsumedButton(0))
        assertTrue(tracker.isPreHeld(1))

        // Closing radial preserves ONLY RMB (1), never UI-consumed LMB (0)
        assertEquals(
            setOf(1),
            tracker.getPreservedButtonsOnClose(physicallyDownButtons = setOf(0, 1))
        )

        // Even if GLFW polling flips before onPress(RELEASE) arrives while RMB (1) is down,
        // 0 stays UI-consumed until consumeUiConsumedRelease(0) explicitly discards the GLFW_RELEASE
        tracker.pruneReleasedButtons(setOf(1))
        assertTrue(tracker.isUiConsumedButton(0))

        assertTrue(tracker.consumeUiConsumedRelease(0))
        assertFalse(tracker.isUiConsumedButton(0))
        assertFalse(tracker.hasPressedAfterOpen(0))
        assertFalse(tracker.consumeUiConsumedRelease(0))

        // Window focus loss (empty physicallyDownButtons) clears any remaining UI-consumed buttons
        tracker.onRawPress(2)
        tracker.markUiConsumedPress(2)
        assertTrue(tracker.isUiConsumedButton(2))
        tracker.pruneReleasedButtons(emptySet())
        assertFalse(tracker.isUiConsumedButton(2))
    }

    @Test
    fun `defers solo modifier action when hasActiveModifierBindings is true for native modifier keys`() {
        val lAlt = KeyCode(KeyInputType.KEYBOARD, 342, "key.keyboard.left.alt", "Left Alt")
        val keyT = KeyCode(KeyInputType.KEYBOARD, 84, "key.keyboard.t", "T")
        val bindings = listOf(
            binding("key.solo.alt_action", key = lAlt, modifier = KeyModifierType.NONE),
            binding("key.combo.alt_t", key = keyT, modifier = KeyModifierType.ALT)
        )

        // Without custom chords and with hasActiveModifierBindings = false -> does NOT defer
        assertNull(
            ConflictDetector.findDeferrableSoloModifierTarget(
                pressedKey = lAlt,
                activeModifiers = emptySet(),
                allBindings = bindings,
                screenAllowsExecution = true,
                isScreenOpen = false,
                hasActiveModifierBindings = false
            )
        )

        // With hasActiveModifierBindings = true (native Alt + T exists) -> defers solo action on press
        val deferred = ConflictDetector.findDeferrableSoloModifierTarget(
            pressedKey = lAlt,
            activeModifiers = emptySet(),
            allBindings = bindings,
            screenAllowsExecution = true,
            isScreenOpen = false,
            hasActiveModifierBindings = true
        )
        assertNotNull(deferred)
        assertEquals("key.solo.alt_action", deferred.id)
    }

    @Test
    fun `unifies standard modifier keys with native top tabs and validates key compatibility`() {
        val lShift = KeyCode(KeyInputType.KEYBOARD, 340, "key.keyboard.left.shift", "Left Shift")
        val lCtrl = KeyCode(KeyInputType.KEYBOARD, 341, "key.keyboard.left.control", "Left Control")
        val lAlt = KeyCode(KeyInputType.KEYBOARD, 342, "key.keyboard.left.alt", "Left Alt")
        val rShift = KeyCode(KeyInputType.KEYBOARD, 344, "key.keyboard.right.shift", "Right Shift")
        val rCtrl = KeyCode(KeyInputType.KEYBOARD, 345, "key.keyboard.right.control", "Right Control")
        val rAlt = KeyCode(KeyInputType.KEYBOARD, 346, "key.keyboard.right.alt", "Right Alt")
        val keyM = KeyCode(KeyInputType.KEYBOARD, 77, "key.keyboard.m", "M")

        assertEquals(KeyModifierType.SHIFT, VirtualKeyboardState.standardModifierForKey(lShift))
        assertEquals(KeyModifierType.RIGHT_SHIFT, VirtualKeyboardState.standardModifierForKey(rShift))
        assertEquals(KeyModifierType.CONTROL, VirtualKeyboardState.standardModifierForKey(lCtrl))
        assertEquals(KeyModifierType.RIGHT_CONTROL, VirtualKeyboardState.standardModifierForKey(rCtrl))
        assertEquals(KeyModifierType.ALT, VirtualKeyboardState.standardModifierForKey(lAlt))
        assertEquals(KeyModifierType.RIGHT_ALT, VirtualKeyboardState.standardModifierForKey(rAlt))
        assertNull(VirtualKeyboardState.standardModifierForKey(keyM))

        val state = VirtualKeyboardState("key.test")
        // Assigning L.ALT as customModifierKey switches cleanly to native ALT tab (no custom pill)
        state.customModifierKey = lAlt
        assertEquals(KeyModifierType.ALT, state.selectedModifier)
        assertNull(state.customModifierKey)
        assertTrue(state.isModifierActiveForKey(lAlt))
        assertFalse(state.isModifierActiveForKey(rAlt))

        // Toggling L.ALT again clears back to NONE; toggling M activates custom pill
        state.toggleModifierForKey(lAlt)
        assertEquals(KeyModifierType.NONE, state.selectedModifier)
        state.toggleModifierForKey(keyM)
        assertEquals(keyM, state.customModifierKey)
        assertTrue(state.isModifierActiveForKey(keyM))

        // Key compatibility checks (NeoForge strips same modifier family on Shift/Ctrl/Alt keys)
        assertTrue(VirtualKeyboardState.isKeyCompatibleWithModifier(lAlt, ModifierFilter(KeyModifierType.NONE)))
        assertTrue(VirtualKeyboardState.isKeyCompatibleWithModifier(lAlt, ModifierFilter(KeyModifierType.SHIFT)))
        assertFalse(VirtualKeyboardState.isKeyCompatibleWithModifier(lAlt, ModifierFilter(KeyModifierType.ALT)))
        assertFalse(VirtualKeyboardState.isKeyCompatibleWithModifier(rAlt, ModifierFilter(KeyModifierType.ALT)))
        assertFalse(VirtualKeyboardState.isKeyCompatibleWithModifier(lAlt, ModifierFilter(KeyModifierType.RIGHT_ALT)))
        assertFalse(VirtualKeyboardState.isKeyCompatibleWithModifier(keyM, ModifierFilter(customKey = keyM)))
        assertTrue(VirtualKeyboardState.isKeyCompatibleWithModifier(lAlt, ModifierFilter(customKey = keyM)))
    }

    @Test
    fun `plans batch move and swap across native modifiers and custom chords while skipping incompatible keys`() {
        val lAlt = KeyCode(KeyInputType.KEYBOARD, 342, "key.keyboard.left.alt", "Left Alt")
        val keyM = KeyCode(KeyInputType.KEYBOARD, 77, "key.keyboard.m", "M")
        val keyT = KeyCode(KeyInputType.KEYBOARD, 84, "key.keyboard.t", "T")
        val keyG = KeyCode(KeyInputType.KEYBOARD, 71, "key.keyboard.g", "G")

        val allBindings = listOf(
            binding("key.alt.t", key = keyT, modifier = KeyModifierType.ALT),
            binding("key.ralt.g", key = keyG, modifier = KeyModifierType.RIGHT_ALT),
            binding("key.none.r", key = keyR, modifier = KeyModifierType.NONE),
            KeyBindingSnapshot(
                id = "key.m.r",
                categoryId = "key.categories.misc",
                modId = "testmod",
                modDisplayName = "Test Mod",
                key = keyR,
                modifier = KeyModifierType.NONE,
                context = KeyContextType.IN_GAME,
                isActiveInCurrentState = true,
                isIgnored = false,
                isDefault = true,
                customModifier = keyM
            ),
            KeyBindingSnapshot(
                id = "key.m.lalt",
                categoryId = "key.categories.misc",
                modId = "testmod",
                modDisplayName = "Test Mod",
                key = lAlt,
                modifier = KeyModifierType.NONE,
                context = KeyContextType.IN_GAME,
                isActiveInCurrentState = true,
                isIgnored = false,
                isDefault = true,
                customModifier = keyM
            )
        )

        // Move ALT -> RIGHT_ALT: moves only key.alt.t
        val altToRAlt = VirtualKeyboardState.planModifierBatchTransfer(
            sourceModifier = ModifierFilter(KeyModifierType.ALT),
            targetModifier = ModifierFilter(KeyModifierType.RIGHT_ALT),
            swap = false,
            allBindings = allBindings
        )
        assertEquals(1, altToRAlt.size)
        assertEquals("key.alt.t", altToRAlt[0].bindingId)
        assertEquals(KeyModifierType.RIGHT_ALT, altToRAlt[0].newModifier)
        assertNull(altToRAlt[0].newCustomModifier)

        // Swap ALT <-> Custom M: swaps key.alt.t -> M+T and key.m.r -> ALT+R, skipping key.m.lalt (L.ALT incompatible with ALT) and NONE+R
        val swapAltAndM = VirtualKeyboardState.planModifierBatchTransfer(
            sourceModifier = ModifierFilter(KeyModifierType.ALT),
            targetModifier = ModifierFilter(KeyModifierType.NONE, customKey = keyM),
            swap = true,
            allBindings = allBindings
        )
        assertEquals(2, swapAltAndM.size)
        val movedAlt = swapAltAndM.first { it.bindingId == "key.alt.t" }
        assertEquals(KeyModifierType.NONE, movedAlt.newModifier)
        assertEquals(keyM, movedAlt.newCustomModifier)

        val movedM = swapAltAndM.first { it.bindingId == "key.m.r" }
        assertEquals(KeyModifierType.ALT, movedM.newModifier)
        assertNull(movedM.newCustomModifier)
    }

    @Test
    fun `countConflictingKeys counts only real context conflicts per modifier filter`() {
        val keyT = KeyCode(KeyInputType.KEYBOARD, 84, "key.keyboard.t", "T")
        val keyM = KeyCode(KeyInputType.KEYBOARD, 77, "key.keyboard.m", "M")
        val allBindings = listOf(
            // NONE + R: 2 IN_GAME bindings -> 1 conflict on R
            binding("key.none.r1", key = keyR, modifier = KeyModifierType.NONE, context = KeyContextType.IN_GAME),
            binding("key.none.r2", key = keyR, modifier = KeyModifierType.NONE, context = KeyContextType.UNIVERSAL),
            // NONE + B: IN_GAME vs GUI -> NOT a conflict
            binding("key.none.b1", key = keyB, modifier = KeyModifierType.NONE, context = KeyContextType.IN_GAME),
            binding("key.none.b2", key = keyB, modifier = KeyModifierType.NONE, context = KeyContextType.GUI),
            // ALT + T and ALT + R -> 2 conflicting keys on ALT
            binding("key.alt.t1", key = keyT, modifier = KeyModifierType.ALT, context = KeyContextType.IN_GAME),
            binding("key.alt.t2", key = keyT, modifier = KeyModifierType.ALT, context = KeyContextType.IN_GAME),
            binding("key.alt.r1", key = keyR, modifier = KeyModifierType.ALT, context = KeyContextType.IN_GAME),
            binding("key.alt.r2", key = keyR, modifier = KeyModifierType.ALT, context = KeyContextType.OTHER),
            // Custom Chord M + B -> 1 conflict on M chord
            binding("key.m.b1", key = keyB, modifier = KeyModifierType.NONE, context = KeyContextType.IN_GAME)
                .copy(customModifier = keyM),
            binding("key.m.b2", key = keyB, modifier = KeyModifierType.NONE, context = KeyContextType.IN_GAME)
                .copy(customModifier = keyM)
        )

        assertEquals(1, VirtualKeyboardState.countConflictingKeys(ModifierFilter(KeyModifierType.NONE), allBindings))
        assertEquals(2, VirtualKeyboardState.countConflictingKeys(ModifierFilter(KeyModifierType.ALT), allBindings))
        assertEquals(0, VirtualKeyboardState.countConflictingKeys(ModifierFilter(KeyModifierType.SHIFT), allBindings))
        assertEquals(1, VirtualKeyboardState.countConflictingKeys(ModifierFilter(KeyModifierType.NONE, customKey = keyM), allBindings))
    }
}

