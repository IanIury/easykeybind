package org.ian.easykeybind.core

import org.ian.easykeybind.core.config.KeybindConfigStore
import org.ian.easykeybind.core.conflict.ConflictDetector
import org.ian.easykeybind.core.conflict.QuickBindPlanner
import org.ian.easykeybind.core.conflict.RadialMouseHoldTracker
import org.ian.easykeybind.core.conflict.RememberChoiceTracker
import org.ian.easykeybind.core.conflict.SmartRuleEvaluator
import org.ian.easykeybind.core.conflict.SuppressedModScreenMatcher
import org.ian.easykeybind.core.conflict.TargetMatcher
import org.ian.easykeybind.core.keyboard.KeyboardLayout
import org.ian.easykeybind.core.keyboard.VirtualKeyStatus
import org.ian.easykeybind.core.keyboard.VirtualKeyboardState
import org.ian.easykeybind.core.model.ActionGroupDefinition
import org.ian.easykeybind.core.model.BlockCheckMode
import org.ian.easykeybind.core.model.BlockDescriptor
import org.ian.easykeybind.core.model.ConditionType
import org.ian.easykeybind.core.model.ContextOverrideMode
import org.ian.easykeybind.core.model.EffectDescriptor
import org.ian.easykeybind.core.model.EntityCheckMode
import org.ian.easykeybind.core.model.EntityDescriptor
import org.ian.easykeybind.core.model.FirstRunPresetChoice
import org.ian.easykeybind.core.model.HandFilter
import org.ian.easykeybind.core.model.IgnoreExecutionTiming
import org.ian.easykeybind.core.model.InventoryScope
import org.ian.easykeybind.core.model.ItemDescriptor
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyContextType
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.core.model.KeyModifierType
import org.ian.easykeybind.core.model.ModifierFilter
import org.ian.easykeybind.core.model.PlayerRuleContext
import org.ian.easykeybind.core.model.PlayerStateSnapshot
import org.ian.easykeybind.core.model.RadialEntry
import org.ian.easykeybind.core.model.RuleGroup
import org.ian.easykeybind.core.model.RuleScope
import org.ian.easykeybind.core.model.ScreenDescriptor
import org.ian.easykeybind.core.model.SmartRuleCondition
import org.ian.easykeybind.core.model.VirtualInputId
import org.ian.easykeybind.core.model.VisibilityCondition
import org.ian.easykeybind.core.radial.ActionGroupResolver
import org.ian.easykeybind.core.radial.RadialGeometry
import org.ian.easykeybind.core.radial.RadialScrollTarget
import org.ian.easykeybind.core.radial.RadialScrollTargetKind
import org.ian.easykeybind.core.radial.RadialSliceOrderHelper
import org.ian.easykeybind.core.theme.BuiltInThemes
import org.ian.easykeybind.core.theme.ThemeBorderStyle
import org.ian.easykeybind.core.theme.ThemeColorUtils
import org.ian.easykeybind.core.theme.ThemeCustomizationState
import org.ian.easykeybind.core.theme.ThemeParticleDensity
import org.ian.easykeybind.core.theme.ThemeParticleEffect
import org.ian.easykeybind.core.theme.ThemeRepository
import org.ian.easykeybind.core.theme.ThemeTemplateGenerator
import org.ian.easykeybind.core.theme.UiThemeDto
import org.ian.easykeybind.core.theme.UiThemeProfile
import java.nio.ByteBuffer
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
    fun `auto-ignores combinations exclusively for essential movement keys while keeping non-movement and toolbar binds active`() {
        val tempDir = Files.createTempDirectory("easykeybind-vanilla-combo-test")
        try {
            val lShift = KeyCode(KeyInputType.KEYBOARD, 340, "key.keyboard.left.shift", "Left Shift")
            val lCtrl = KeyCode(KeyInputType.KEYBOARD, 341, "key.keyboard.left.control", "Left Control")
            val keyW = KeyCode(KeyInputType.KEYBOARD, 87, "key.keyboard.w", "W")
            val keySpace = KeyCode(KeyInputType.KEYBOARD, 32, "key.keyboard.space", "Space")
            val keyC = KeyCode(KeyInputType.KEYBOARD, 67, "key.keyboard.c", "C")
            val keyX = KeyCode(KeyInputType.KEYBOARD, 88, "key.keyboard.x", "X")
            val lmb = KeyCode(KeyInputType.MOUSE, 0, "key.mouse.left", "Left Button")
            val keyJ = KeyCode(KeyInputType.KEYBOARD, 74, "key.keyboard.j", "J")

            val bindings = listOf(
                binding("key.sneak", key = lShift, modifier = KeyModifierType.NONE),
                binding("key.sprint", key = lCtrl, modifier = KeyModifierType.NONE),
                binding("key.forward", key = keyW, modifier = KeyModifierType.NONE),
                binding("key.jump", key = keySpace, modifier = KeyModifierType.NONE),
                binding("key.attack", key = lmb, modifier = KeyModifierType.NONE),
                binding("key.saveToolbarActivator", key = keyC, modifier = KeyModifierType.NONE),
                binding("key.loadToolbarActivator", key = keyX, modifier = KeyModifierType.NONE),
                // Combinations between two essential movement keys -> auto-ignored with ALWAYS_ON_PRESS
                binding("key.mod.shift_w", key = keyW, modifier = KeyModifierType.SHIFT),
                binding("key.mod.ctrl_w", key = keyW, modifier = KeyModifierType.CONTROL),
                binding("key.mod.space_w_chord", key = keyW, modifier = KeyModifierType.NONE).copy(customModifier = keySpace),
                // Non-movement vanilla keys (LMB, C, X) -> NOT propagated to mod binds
                binding("key.mod.shift_lmb", key = lmb, modifier = KeyModifierType.SHIFT),
                binding("key.mod.c_action", key = keyC, modifier = KeyModifierType.NONE),
                binding("key.mod.x_action", key = keyX, modifier = KeyModifierType.NONE),
                // Alt is NOT bound to any movement trigger -> NOT auto-ignored
                binding("key.mod.alt_w", key = keyW, modifier = KeyModifierType.ALT),
                // Shift + J: J is NOT a movement key -> NOT auto-ignored
                binding("key.mod.shift_j", key = keyJ, modifier = KeyModifierType.SHIFT)
            )

            val store = KeybindConfigStore(tempDir)
            store.load()
            store.applyAutoIgnoreRules(bindings)

            assertFalse(store.isIgnored(KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID))
            assertTrue(store.isIgnored("key.mod.shift_w"))
            assertTrue(store.isIgnored("key.mod.ctrl_w"))
            assertTrue(store.isIgnored("key.mod.space_w_chord"))
            assertFalse(store.isIgnored("key.mod.shift_lmb"))
            assertFalse(store.isIgnored("key.mod.c_action"))
            assertFalse(store.isIgnored("key.mod.x_action"))
            assertFalse(store.isIgnored("key.mod.alt_w"))
            assertFalse(store.isIgnored("key.mod.shift_j"))

            // Even if Open Keybind Manager shares a key with a movement trigger (e.g. W), it is never auto-ignored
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

            // Manual unignore on Shift + W is honored across future reloads
            store.setIgnored("key.mod.shift_w", false)
            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            reloaded.applyAutoIgnoreRules(bindings)
            assertFalse(reloaded.isIgnored("key.mod.shift_w"))
            assertTrue(reloaded.isIgnored("key.mod.ctrl_w"))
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
    fun `remember choice defaults ON, pre-selects saved slice or center, executes on double-tap within 280ms, and disables both when OFF`() {
        val tempDir = Files.createTempDirectory("easykeybind-remember-choice-test")
        try {
            val store = KeybindConfigStore(tempDir)
            store.load()
            assertTrue(store.isRememberChoice())

            assertFalse(store.toggleRememberChoice())
            assertFalse(store.isRememberChoice())

            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            assertFalse(reloaded.isRememberChoice())

            reloaded.resetAllToDefaults(emptyList())
            assertTrue(reloaded.isRememberChoice())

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

            // Unified targets with Main Center (__CENTER_IGNORED__) and Satellite Center (__SATELLITE_CENTER_IGNORED__)
            val targets = RadialGeometry.buildUnifiedScrollTargets(
                mainCount = 3,
                includeMainCenter = true,
                satelliteCount = 2,
                includeSatelliteCenter = true
            )
            // Index 3 = MAIN_CENTER, Index 6 = SATELLITE_CENTER
            assertEquals(
                3,
                RememberChoiceTracker.resolveRememberedTargetIndex(
                    rememberChoiceEnabled = true,
                    rememberedChoiceId = RememberChoiceTracker.CENTER_IGNORED_CHOICE_ID,
                    targets = targets
                )
            )
            assertEquals(
                6,
                RememberChoiceTracker.resolveRememberedTargetIndex(
                    rememberChoiceEnabled = true,
                    rememberedChoiceId = RememberChoiceTracker.SATELLITE_CENTER_IGNORED_CHOICE_ID,
                    targets = targets
                )
            )
            assertEquals(
                RadialScrollTarget(RadialScrollTargetKind.MAIN_CENTER),
                RememberChoiceTracker.resolveDoubleTapTarget(
                    rememberChoiceEnabled = true,
                    rememberedChoiceId = RememberChoiceTracker.CENTER_IGNORED_CHOICE_ID,
                    targets = targets,
                    openTimestampMs = 1000L,
                    nowMs = 1200L
                )
            )
            assertEquals(
                RadialScrollTarget(RadialScrollTargetKind.SATELLITE_CENTER),
                RememberChoiceTracker.resolveRetriggerTarget(
                    rememberChoiceEnabled = true,
                    rememberedChoiceId = RememberChoiceTracker.SATELLITE_CENTER_IGNORED_CHOICE_ID,
                    explicitTarget = null,
                    targets = targets
                )
            )
            // Disabled or no center target available -> null
            assertNull(
                RememberChoiceTracker.resolveRememberedTargetIndex(
                    rememberChoiceEnabled = false,
                    rememberedChoiceId = RememberChoiceTracker.CENTER_IGNORED_CHOICE_ID,
                    targets = targets
                )
            )
            val targetsNoCenter = RadialGeometry.buildUnifiedScrollTargets(
                mainCount = 3,
                includeMainCenter = false,
                satelliteCount = 2,
                includeSatelliteCenter = false
            )
            assertNull(
                RememberChoiceTracker.resolveRememberedTargetIndex(
                    rememberChoiceEnabled = true,
                    rememberedChoiceId = RememberChoiceTracker.CENTER_IGNORED_CHOICE_ID,
                    targets = targetsNoCenter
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

    @Test
    fun `prioritizes custom key chord R+L over ignored or solo actions on L and collects ignored triggers`() {
        val keyL = KeyCode(KeyInputType.KEYBOARD, 76, "key.keyboard.l", "L")
        val allBindings = listOf(
            // L has an ignored solo action + a regular solo action
            binding("key.solo.l_ignored", key = keyL, modifier = KeyModifierType.NONE, ignored = true)
                .copy(ignoreTiming = IgnoreExecutionTiming.ON_OPEN),
            binding("key.solo.l_active", key = keyL, modifier = KeyModifierType.NONE, ignored = false),
            // R + L has 1 active custom chord
            binding("key.chord.rl_action", key = keyL, modifier = KeyModifierType.NONE, ignored = false)
                .copy(customModifier = keyR),
            // Plus a GUI-only R + L chord (incompatible in-game)
            binding("key.chord.rl_gui", key = keyL, modifier = KeyModifierType.NONE, context = KeyContextType.GUI, ignored = false)
                .copy(customModifier = keyR)
        )

        val match = ConflictDetector.findCustomChordPriorityMatch(
            pressedKey = keyL,
            allBindings = allBindings,
            screenAllowsExecution = true,
            isScreenOpen = false,
            activeCustomModifiers = setOf(keyR)
        )
        assertNotNull(match)
        assertEquals(keyR, match.customModifier)
        assertEquals(listOf("key.chord.rl_action"), match.nonIgnoredBindings.map { it.id })
        assertTrue(match.ignoredBindings.isEmpty())

        // If R + L also has 2 conflicting chords + 1 ignored chord on R+L, both non-ignored and ignored are partitioned accurately
        val multiChordBindings = allBindings + listOf(
            binding("key.chord.rl_action2", key = keyL, modifier = KeyModifierType.NONE, ignored = false)
                .copy(customModifier = keyR),
            binding("key.chord.rl_ignored", key = keyL, modifier = KeyModifierType.NONE, ignored = true)
                .copy(customModifier = keyR, ignoreTiming = IgnoreExecutionTiming.ON_CLOSE)
        )
        val multiMatch = ConflictDetector.findCustomChordPriorityMatch(
            pressedKey = keyL,
            allBindings = multiChordBindings,
            screenAllowsExecution = true,
            isScreenOpen = false,
            activeCustomModifiers = setOf(keyR)
        )
        assertNotNull(multiMatch)
        assertEquals(listOf("key.chord.rl_action", "key.chord.rl_action2"), multiMatch.nonIgnoredBindings.map { it.id })
        assertEquals(listOf("key.chord.rl_ignored"), multiMatch.ignoredBindings.map { it.id })

        // collectEligibleIgnoredBindings on plain L collects ONLY plain ignored bindings, never chorded ones
        val eligiblePlain = ConflictDetector.collectEligibleIgnoredBindings(
            pressedKey = keyL,
            activeModifier = KeyModifierType.NONE,
            allBindings = multiChordBindings,
            isScreenOpen = false,
            activeCustomModifier = null
        )
        assertEquals(listOf("key.solo.l_ignored"), eligiblePlain.map { it.id })

        // collectEligibleIgnoredBindings on R + L collects ONLY R+L ignored bindings
        val eligibleChord = ConflictDetector.collectEligibleIgnoredBindings(
            pressedKey = keyL,
            activeModifier = KeyModifierType.NONE,
            allBindings = multiChordBindings,
            isScreenOpen = false,
            activeCustomModifier = keyR
        )
        assertEquals(listOf("key.chord.rl_ignored"), eligibleChord.map { it.id })
    }

    @Test
    fun `persists ignore timings, context overrides, selected preset profile, and preset files safely`() {
        val tempDir = Files.createTempDirectory("easykeybind-presets-test")
        try {
            val store = KeybindConfigStore(tempDir)
            store.load()

            // Default state checks
            assertEquals(FirstRunPresetChoice.NONE, store.getSelectedPresetProfile())
            assertEquals(IgnoreExecutionTiming.BEFORE_OPEN, store.getIgnoreTiming("key.mod.test"))
            assertEquals(ContextOverrideMode.DEFAULT, store.getContextOverride("key.mod.test"))

            // Ignore timings & context overrides & first-run choice
            store.setIgnoredWithTiming("key.mod.test", ignored = true, timing = IgnoreExecutionTiming.ON_OPEN)
            store.setContextOverride("key.mod.test", ContextOverrideMode.IN_GAME)
            store.setSelectedPresetProfile(FirstRunPresetChoice.RECOMMENDED)

            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            assertTrue(reloaded.isIgnored("key.mod.test"))
            assertEquals(IgnoreExecutionTiming.ON_OPEN, reloaded.getIgnoreTiming("key.mod.test"))
            assertEquals(ContextOverrideMode.IN_GAME, reloaded.getContextOverride("key.mod.test"))
            assertEquals(FirstRunPresetChoice.RECOMMENDED, reloaded.getSelectedPresetProfile())

            // Save, list, export, parse, and delete preset files
            val snapshotList = listOf(
                binding("key.mod.test", key = keyR, modifier = KeyModifierType.NONE, ignored = true)
                    .copy(contextOverride = ContextOverrideMode.IN_GAME, ignoreTiming = IgnoreExecutionTiming.ON_OPEN)
            )
            val doc = reloaded.buildPresetDocument("My Combat Setup", snapshotList, "Test preset")
            val savedName = reloaded.savePresetFile("My Combat Setup", doc)
            assertTrue(savedName in reloaded.listPresetNames())

            val loadedDoc = reloaded.loadPresetFile(savedName)
            assertNotNull(loadedDoc)
            assertEquals("My Combat Setup", loadedDoc.name)
            assertEquals("IN_GAME", loadedDoc.contextOverrides["key.mod.test"])
            assertEquals("ON_OPEN", loadedDoc.ignoreTimings["key.mod.test"])

            val json = reloaded.exportPresetToJson(loadedDoc)
            val parsedJson = reloaded.parsePresetFromJson(json)
            assertNotNull(parsedJson)
            assertEquals(loadedDoc.contextOverrides, parsedJson.contextOverrides)

            assertTrue(reloaded.deletePresetFile(savedName))
            assertFalse(savedName in reloaded.listPresetNames())

            // Unknown mod IDs in preset contextOverrides / ignores are safely skipped when knownIds is provided
            reloaded.applyContextOverridesBatch(
                overrides = mapOf(
                    "key.known.one" to ContextOverrideMode.GUI,
                    "key.uninstalled_mod.missing" to ContextOverrideMode.UNIVERSAL
                ),
                replaceExisting = false,
                knownIds = setOf("key.known.one")
            )
            assertEquals(ContextOverrideMode.GUI, reloaded.getContextOverride("key.known.one"))
            assertEquals(ContextOverrideMode.DEFAULT, reloaded.getContextOverride("key.uninstalled_mod.missing"))

            // Built-in recommended_preset.json parses cleanly
            val recStream = KeybindConfigStore::class.java.getResourceAsStream("/assets/easykeybind/presets/recommended_preset.json")
            assertNotNull(recStream, "recommended_preset.json resource must exist on classpath")
            val recDoc = recStream.bufferedReader().use { reloaded.parsePresetFromJson(it.readText()) }
            assertNotNull(recDoc)
            assertEquals("Recommended Preset", recDoc.name)
            assertFalse(recDoc.replaceBinds)
            assertTrue(recDoc.replaceContextOverrides)
            assertTrue(recDoc.replaceIgnored)
            assertTrue(recDoc.replaceSmartRules)
            assertEquals(true, recDoc.autoGroupSameModDefaultKey)
            assertTrue(recDoc.contextOverrides.isNotEmpty())
            assertTrue(recDoc.modContextOverrides.isEmpty())
            assertEquals("IN_GAME", recDoc.contextOverrides["key.punchy.inspect"])
            assertEquals("IN_GAME", recDoc.contextOverrides["keybinds.combat_roll.roll"])
            assertEquals("IN_GAME", recDoc.contextOverrides["iris.keybind.toggleShaders"])
            assertEquals("GUI", recDoc.contextOverrides["key.emi.view_recipes"])
            assertTrue("key.tacz.reload.desc" in recDoc.smartRules)
            assertTrue("group:AUTO:MAIN:NONE:KEYBOARD:86|tacz|KEYBOARD:86:NONE" in recDoc.smartRules)
            assertTrue("key.toms_storage.open_terminal" in recDoc.smartRules)

            val dismountRule = recDoc.smartRules["key.immersive_aircraft.dismount"]?.toCondition()
            assertNotNull(dismountRule)
            assertEquals(1, dismountRule.groups.size)
            assertEquals(RuleScope.IN_GAME, dismountRule.groups[0].scope)
            assertEquals(ConditionType.RIDING_ENTITY, dismountRule.groups[0].conditions[0].type)
            assertEquals(listOf("#immersive_aircraft"), dismountRule.groups[0].conditions[0].targets)

            val backpackRule = recDoc.smartRules["key.sophisticatedbackpacks.open_backpack"]?.toCondition()
            assertNotNull(backpackRule)
            assertEquals(3, backpackRule.groups.size)
            // Group 1 (IN_GAME): player has backpack in inventory or Curios
            assertTrue(
                SmartRuleEvaluator.evaluate(
                    backpackRule,
                    PlayerRuleContext(
                        isScreenOpen = false,
                        curiosItems = listOf(ItemDescriptor("sophisticatedbackpacks:backpack", "sophisticatedbackpacks"))
                    )
                )
            )
            assertFalse(
                SmartRuleEvaluator.evaluate(
                    backpackRule,
                    PlayerRuleContext(isScreenOpen = false)
                )
            )
            // Group 2 (GUI): inside a Sophisticated Backpacks GUI screen
            assertTrue(
                SmartRuleEvaluator.evaluate(
                    backpackRule,
                    PlayerRuleContext(
                        isScreenOpen = true,
                        currentScreen = ScreenDescriptor(
                            "net.p3pp3rf1y.sophisticatedbackpacks.client.gui.BackpackScreen",
                            "BackpackScreen",
                            "sophisticatedbackpacks"
                        )
                    )
                )
            )
            // Group 3 (GUI): hovering a Sophisticated Backpacks item in another inventory GUI
            assertTrue(
                SmartRuleEvaluator.evaluate(
                    backpackRule,
                    PlayerRuleContext(
                        isScreenOpen = true,
                        currentScreen = ScreenDescriptor(
                            "net.minecraft.client.gui.screens.inventory.InventoryScreen",
                            "InventoryScreen",
                            "minecraft"
                        ),
                        hoveredSlotItem = ItemDescriptor("sophisticatedbackpacks:iron_backpack", "sophisticatedbackpacks")
                    )
                )
            )
            // GUI without backpack screen and not hovering a backpack item -> hidden
            assertFalse(
                SmartRuleEvaluator.evaluate(
                    backpackRule,
                    PlayerRuleContext(
                        isScreenOpen = true,
                        currentScreen = ScreenDescriptor(
                            "net.minecraft.client.gui.screens.inventory.InventoryScreen",
                            "InventoryScreen",
                            "minecraft"
                        ),
                        hoveredSlotItem = ItemDescriptor("minecraft:stone", "minecraft")
                    )
                )
            )
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `target matcher supports vanilla, modid, tags, exact ids, and screen classes`() {
        val vanillaSword = ItemDescriptor("minecraft:diamond_sword", "minecraft", setOf("minecraft:swords", "c:tools"))
        val taczGun = ItemDescriptor("tacz:modern_kinetic_gun", "tacz", setOf("tacz:guns"))

        assertTrue(TargetMatcher.matchesItemToken(vanillaSword, "#vanilla"))
        assertFalse(TargetMatcher.matchesItemToken(taczGun, "#vanilla"))
        assertTrue(TargetMatcher.matchesItemToken(taczGun, "#tacz"))
        assertTrue(TargetMatcher.matchesItemToken(vanillaSword, "#minecraft:swords"))
        assertTrue(TargetMatcher.matchesItemToken(vanillaSword, "minecraft:diamond_sword"))
        assertTrue(TargetMatcher.matchesItemToken(vanillaSword, "diamond_sword"))
        assertFalse(TargetMatcher.matchesItemToken(vanillaSword, "#tacz"))

        val aircraft = EntityDescriptor("immersive_aircraft:biplane", "immersive_aircraft", setOf("c:vehicles"), distance = 3.5)
        assertTrue(TargetMatcher.matchesEntityToken(aircraft, "#immersive_aircraft"))
        assertTrue(TargetMatcher.matchesEntityToken(aircraft, "#c:vehicles"))
        assertTrue(TargetMatcher.matchesEntityToken(aircraft, "immersive_aircraft:biplane"))
        assertFalse(TargetMatcher.matchesEntityToken(aircraft, "#vanilla"))

        val effect = EffectDescriptor("minecraft:speed", "minecraft")
        assertTrue(TargetMatcher.matchesEffectToken(effect, "#vanilla"))
        assertTrue(TargetMatcher.matchesEffectToken(effect, "minecraft:speed"))
        assertTrue(TargetMatcher.matchesEffectToken(effect, "speed"))
        assertFalse(TargetMatcher.matchesEffectToken(effect, "#irons_spellbooks"))

        val screen = ScreenDescriptor(
            "net.minecraft.client.gui.screens.inventory.InventoryScreen",
            "InventoryScreen",
            "minecraft"
        )
        assertTrue(TargetMatcher.matchesScreenToken(screen, "#vanilla"))
        assertTrue(TargetMatcher.matchesScreenToken(screen, "InventoryScreen"))
        assertTrue(TargetMatcher.matchesScreenToken(screen, "net.minecraft.client.gui.screens.inventory.InventoryScreen"))
        assertFalse(TargetMatcher.matchesScreenToken(screen, "CraftingScreen"))
    }

    @Test
    fun `smart rule evaluator handles all 6 condition types, scopes, AND-OR groups, and inverted toggle`() {
        assertTrue(SmartRuleEvaluator.evaluate(null, PlayerRuleContext()))
        assertTrue(SmartRuleEvaluator.evaluate(SmartRuleCondition(), PlayerRuleContext()))

        val sword = ItemDescriptor("minecraft:diamond_sword", "minecraft", setOf("minecraft:swords"))
        val shield = ItemDescriptor("minecraft:shield", "minecraft", setOf("c:tools/shield"))
        val backpack = ItemDescriptor("sophisticatedbackpacks:backpack", "sophisticatedbackpacks")
        val gun = ItemDescriptor("tacz:modern_kinetic_gun", "tacz")

        // 1. HOLDING_ITEM (MAIN_HAND, OFF_HAND, EITHER_HAND)
        val mainSwordRule = SmartRuleCondition(
            listOf(
                RuleGroup(
                    scope = RuleScope.IN_GAME,
                    conditions = listOf(
                        VisibilityCondition(
                            type = ConditionType.HOLDING_ITEM,
                            targets = listOf("#minecraft:swords"),
                            handFilter = HandFilter.MAIN_HAND
                        )
                    )
                )
            )
        )
        assertTrue(SmartRuleEvaluator.evaluate(mainSwordRule, PlayerRuleContext(mainHandItem = sword)))
        assertFalse(SmartRuleEvaluator.evaluate(mainSwordRule, PlayerRuleContext(offHandItem = sword)))
        assertFalse(SmartRuleEvaluator.evaluate(mainSwordRule, PlayerRuleContext(isScreenOpen = true, mainHandItem = sword)))

        val offShieldRule = SmartRuleCondition(
            listOf(
                RuleGroup(
                    scope = RuleScope.ANY,
                    conditions = listOf(
                        VisibilityCondition(
                            type = ConditionType.HOLDING_ITEM,
                            targets = listOf("minecraft:shield"),
                            handFilter = HandFilter.OFF_HAND
                        )
                    )
                )
            )
        )
        assertTrue(SmartRuleEvaluator.evaluate(offShieldRule, PlayerRuleContext(offHandItem = shield)))
        assertFalse(SmartRuleEvaluator.evaluate(offShieldRule, PlayerRuleContext(mainHandItem = shield)))

        // 2. INVENTORY_CURIOS (ANY_INVENTORY, CURIOS_EQUIPPED, INVENTORY_AND_CURIOS, HOVERED_SLOT_GUI)
        val curiosOnlyRule = SmartRuleCondition(
            listOf(
                RuleGroup(
                    scope = RuleScope.ANY,
                    conditions = listOf(
                        VisibilityCondition(
                            type = ConditionType.INVENTORY_CURIOS,
                            targets = listOf("#sophisticatedbackpacks"),
                            inventoryScope = InventoryScope.CURIOS_EQUIPPED
                        )
                    )
                )
            )
        )
        assertTrue(SmartRuleEvaluator.evaluate(curiosOnlyRule, PlayerRuleContext(curiosItems = listOf(backpack))))
        assertFalse(SmartRuleEvaluator.evaluate(curiosOnlyRule, PlayerRuleContext(inventoryItems = listOf(backpack))))

        val hoveredRule = SmartRuleCondition(
            listOf(
                RuleGroup(
                    scope = RuleScope.GUI,
                    conditions = listOf(
                        VisibilityCondition(
                            type = ConditionType.INVENTORY_CURIOS,
                            targets = listOf("#sophisticatedbackpacks"),
                            inventoryScope = InventoryScope.HOVERED_SLOT_GUI
                        )
                    )
                )
            )
        )
        assertTrue(SmartRuleEvaluator.evaluate(hoveredRule, PlayerRuleContext(isScreenOpen = true, hoveredSlotItem = backpack)))
        assertFalse(SmartRuleEvaluator.evaluate(hoveredRule, PlayerRuleContext(isScreenOpen = false, hoveredSlotItem = backpack)))

        // 3. RIDING_ENTITY
        val mountRule = SmartRuleCondition(
            listOf(
                RuleGroup(
                    scope = RuleScope.IN_GAME,
                    conditions = listOf(
                        VisibilityCondition(
                            type = ConditionType.RIDING_ENTITY,
                            targets = listOf("#immersive_aircraft")
                        )
                    )
                )
            )
        )
        assertTrue(
            SmartRuleEvaluator.evaluate(
                mountRule,
                PlayerRuleContext(ridingEntity = EntityDescriptor("immersive_aircraft:airship", "immersive_aircraft"))
            )
        )
        assertFalse(
            SmartRuleEvaluator.evaluate(
                mountRule,
                PlayerRuleContext(ridingEntity = EntityDescriptor("minecraft:horse", "minecraft"))
            )
        )

        // 4. GUI_SCREEN with inverted = true (BLOCK / HIDE)
        val hideInCrafting = SmartRuleCondition(
            listOf(
                RuleGroup(
                    scope = RuleScope.ANY,
                    conditions = listOf(
                        VisibilityCondition(
                            type = ConditionType.GUI_SCREEN,
                            targets = listOf("CraftingScreen"),
                            inverted = true
                        )
                    )
                )
            )
        )
        assertTrue(SmartRuleEvaluator.evaluate(hideInCrafting, PlayerRuleContext(isScreenOpen = false)))
        assertFalse(
            SmartRuleEvaluator.evaluate(
                hideInCrafting,
                PlayerRuleContext(
                    isScreenOpen = true,
                    currentScreen = ScreenDescriptor(
                        "net.minecraft.client.gui.screens.inventory.CraftingScreen",
                        "CraftingScreen",
                        "minecraft"
                    )
                )
            )
        )
        assertTrue(
            SmartRuleEvaluator.evaluate(
                hideInCrafting,
                PlayerRuleContext(
                    isScreenOpen = true,
                    currentScreen = ScreenDescriptor(
                        "net.minecraft.client.gui.screens.inventory.InventoryScreen",
                        "InventoryScreen",
                        "minecraft"
                    )
                )
            )
        )

        // 5. EFFECTS
        val effectRule = SmartRuleCondition(
            listOf(
                RuleGroup(
                    scope = RuleScope.ANY,
                    conditions = listOf(
                        VisibilityCondition(
                            type = ConditionType.EFFECTS,
                            targets = listOf("minecraft:invisibility")
                        )
                    )
                )
            )
        )
        assertTrue(
            SmartRuleEvaluator.evaluate(
                effectRule,
                PlayerRuleContext(activeEffects = listOf(EffectDescriptor("minecraft:invisibility", "minecraft")))
            )
        )
        assertFalse(SmartRuleEvaluator.evaluate(effectRule, PlayerRuleContext()))

        // 6. ENTITY_TARGET_NEARBY (LOOKING_AT & NEARBY with radius)
        val lookingRule = SmartRuleCondition(
            listOf(
                RuleGroup(
                    scope = RuleScope.IN_GAME,
                    conditions = listOf(
                        VisibilityCondition(
                            type = ConditionType.ENTITY_TARGET_NEARBY,
                            targets = listOf("minecraft:villager"),
                            entityMode = EntityCheckMode.LOOKING_AT
                        )
                    )
                )
            )
        )
        assertTrue(
            SmartRuleEvaluator.evaluate(
                lookingRule,
                PlayerRuleContext(lookedAtEntity = EntityDescriptor("minecraft:villager", "minecraft", distance = 3.0))
            )
        )
        assertFalse(
            SmartRuleEvaluator.evaluate(
                lookingRule,
                PlayerRuleContext(lookedAtEntity = EntityDescriptor("minecraft:zombie", "minecraft", distance = 3.0))
            )
        )

        val nearbyRule = SmartRuleCondition(
            listOf(
                RuleGroup(
                    scope = RuleScope.IN_GAME,
                    conditions = listOf(
                        VisibilityCondition(
                            type = ConditionType.ENTITY_TARGET_NEARBY,
                            targets = listOf("minecraft:creeper"),
                            entityMode = EntityCheckMode.NEARBY,
                            nearbyRadius = 8.0
                        )
                    )
                )
            )
        )
        assertTrue(
            SmartRuleEvaluator.evaluate(
                nearbyRule,
                PlayerRuleContext(nearbyEntities = listOf(EntityDescriptor("minecraft:creeper", "minecraft", distance = 7.5)))
            )
        )
        assertFalse(
            SmartRuleEvaluator.evaluate(
                nearbyRule,
                PlayerRuleContext(nearbyEntities = listOf(EntityDescriptor("minecraft:creeper", "minecraft", distance = 12.0)))
            )
        )

        // Multi-group OR + intra-group AND:
        // Group 1 (IN_GAME): holding #tacz AND NOT affected by minecraft:blindness
        // OR Group 2 (GUI): inside InventoryScreen
        val comboRule = SmartRuleCondition(
            listOf(
                RuleGroup(
                    scope = RuleScope.IN_GAME,
                    conditions = listOf(
                        VisibilityCondition(ConditionType.HOLDING_ITEM, listOf("#tacz"), handFilter = HandFilter.EITHER_HAND),
                        VisibilityCondition(ConditionType.EFFECTS, listOf("minecraft:blindness"), inverted = true)
                    )
                ),
                RuleGroup(
                    scope = RuleScope.GUI,
                    conditions = listOf(
                        VisibilityCondition(ConditionType.GUI_SCREEN, listOf("InventoryScreen"))
                    )
                )
            )
        )
        assertTrue(SmartRuleEvaluator.evaluate(comboRule, PlayerRuleContext(isScreenOpen = false, mainHandItem = gun)))
        assertFalse(
            SmartRuleEvaluator.evaluate(
                comboRule,
                PlayerRuleContext(
                    isScreenOpen = false,
                    mainHandItem = gun,
                    activeEffects = listOf(EffectDescriptor("minecraft:blindness", "minecraft"))
                )
            )
        )
        assertTrue(
            SmartRuleEvaluator.evaluate(
                comboRule,
                PlayerRuleContext(
                    isScreenOpen = true,
                    currentScreen = ScreenDescriptor("net.minecraft.client.gui.screens.inventory.InventoryScreen", "InventoryScreen", "minecraft")
                )
            )
        )
    }

    @Test
    fun `smart rules resolve conflicts cleanly by isolating single survivor or suppressing when none match`() {
        val dismountRule = SmartRuleCondition(
            listOf(RuleGroup(RuleScope.IN_GAME, listOf(VisibilityCondition(ConditionType.RIDING_ENTITY, listOf("#immersive_aircraft")))))
        )
        val reloadRule = SmartRuleCondition(
            listOf(RuleGroup(RuleScope.IN_GAME, listOf(VisibilityCondition(ConditionType.HOLDING_ITEM, listOf("#tacz")))))
        )

        // Case 1: Only "key.tacz.reload" satisfies its Smart Rule -> no conflict, 1 survivor isolated
        val oneSurvivor = listOf(
            binding("key.immersive_aircraft.dismount", key = keyR, context = KeyContextType.IN_GAME, active = true)
                .copy(smartRule = dismountRule, matchesSmartRuleInCurrentState = false),
            binding("key.tacz.reload", key = keyR, context = KeyContextType.IN_GAME, active = true)
                .copy(smartRule = reloadRule, matchesSmartRuleInCurrentState = true)
        )
        assertNull(
            ConflictDetector.detectRealConflict(
                pressedKey = keyR,
                activeModifiers = emptySet(),
                allBindings = oneSurvivor,
                screenAllowsExecution = true
            )
        )
        val singleOutcome = ConflictDetector.findSmartRuleFilterOutcome(
            pressedKey = keyR,
            activeModifiers = emptySet(),
            allBindings = oneSurvivor,
            screenAllowsExecution = true
        )
        assertNotNull(singleOutcome)
        assertTrue(singleOutcome.hadSmartRuleExclusions)
        assertEquals("key.tacz.reload", singleOutcome.survivingBinding?.id)
        assertEquals(
            setOf("key.immersive_aircraft.dismount", "key.tacz.reload"),
            singleOutcome.allGroupBindingIds.toSet()
        )

        // Case 2: Both bindings fail their Smart Rules -> 0 survivors -> suppress all
        val zeroSurvivors = oneSurvivor.map { it.copy(matchesSmartRuleInCurrentState = false) }
        val suppressOutcome = ConflictDetector.findSmartRuleFilterOutcome(
            pressedKey = keyR,
            activeModifiers = emptySet(),
            allBindings = zeroSurvivors,
            screenAllowsExecution = true
        )
        assertNotNull(suppressOutcome)
        assertTrue(suppressOutcome.hadSmartRuleExclusions)
        assertNull(suppressOutcome.survivingBinding)

        // Case 3: Both bindings match -> real conflict -> Radial opens normally & smart outcome is null
        val bothMatch = oneSurvivor.map { it.copy(matchesSmartRuleInCurrentState = true) }
        val realConflict = ConflictDetector.detectRealConflict(
            pressedKey = keyR,
            activeModifiers = emptySet(),
            allBindings = bothMatch,
            screenAllowsExecution = true
        )
        assertNotNull(realConflict)
        assertEquals(2, realConflict.conflictingBindings.size)
        assertNull(
            ConflictDetector.findSmartRuleFilterOutcome(
                pressedKey = keyR,
                activeModifiers = emptySet(),
                allBindings = bothMatch,
                screenAllowsExecution = true
            )
        )
    }

    @Test
    fun `config store persists multi-group smart rules, roundtrips presets, and migrates legacy v1 json`() {
        val tempDir = Files.createTempDirectory("easykeybind-smart-rules-test")
        try {
            val store = KeybindConfigStore(tempDir)
            store.load()

            val backpackRule = SmartRuleCondition(
                listOf(
                    RuleGroup(
                        scope = RuleScope.IN_GAME,
                        conditions = listOf(
                            VisibilityCondition(
                                type = ConditionType.INVENTORY_CURIOS,
                                targets = listOf("#sophisticatedbackpacks"),
                                inventoryScope = InventoryScope.INVENTORY_AND_CURIOS
                            )
                        )
                    ),
                    RuleGroup(
                        scope = RuleScope.GUI,
                        conditions = listOf(
                            VisibilityCondition(
                                type = ConditionType.INVENTORY_CURIOS,
                                targets = listOf("#sophisticatedbackpacks"),
                                inventoryScope = InventoryScope.HOVERED_SLOT_GUI
                            )
                        )
                    )
                )
            )
            val combatRule = SmartRuleCondition(
                listOf(
                    RuleGroup(
                        scope = RuleScope.IN_GAME,
                        conditions = listOf(
                            VisibilityCondition(
                                type = ConditionType.HOLDING_ITEM,
                                targets = listOf("#minecraft:swords"),
                                handFilter = HandFilter.MAIN_HAND
                            ),
                            VisibilityCondition(
                                type = ConditionType.ENTITY_TARGET_NEARBY,
                                targets = listOf("minecraft:zombie"),
                                entityMode = EntityCheckMode.NEARBY,
                                nearbyRadius = 10.0
                            )
                        )
                    )
                )
            )
            store.setSmartRule("key.sophisticatedbackpacks.open_backpack", backpackRule)
            store.setSmartRule("key.combat.parry", combatRule)

            assertTrue(Files.exists(tempDir.resolve("easykeybind-smart-rules.json")))

            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            assertEquals(backpackRule.normalized(), reloaded.getSmartRule("key.sophisticatedbackpacks.open_backpack"))
            assertEquals(combatRule.normalized(), reloaded.getSmartRule("key.combat.parry"))

            val doc = reloaded.buildPresetDocument(
                name = "Smart Rule Test",
                allBindings = listOf(
                    binding("key.sophisticatedbackpacks.open_backpack", key = keyB)
                        .copy(smartRule = reloaded.getSmartRule("key.sophisticatedbackpacks.open_backpack")),
                    binding("key.combat.parry", key = keyR)
                        .copy(smartRule = reloaded.getSmartRule("key.combat.parry"))
                ),
                description = "Roundtrip test"
            )
            val json = reloaded.exportPresetToJson(doc)
            val parsed = reloaded.parsePresetFromJson(json)
            assertNotNull(parsed)
            assertEquals(2, parsed.smartRules.size)
            assertEquals(backpackRule.normalized(), parsed.smartRules["key.sophisticatedbackpacks.open_backpack"]?.toCondition())
            assertEquals(combatRule.normalized(), parsed.smartRules["key.combat.parry"]?.toCondition())

            // Legacy v1 flat SmartRuleDto JSON automatically migrates to multi-group format on load
            val legacyJson = """
                {
                  "rules": {
                    "key.legacy.hover": {
                      "guiVisibilityMode": "ONLY_WHEN_HOVERING_MOD_ITEM",
                      "hoverItemMod": "sophisticatedbackpacks"
                    },
                    "key.legacy.held_mount": {
                      "heldItemMod": "tacz",
                      "heldItemTag": "#minecraft:swords",
                      "ridingEntityMod": "immersive_aircraft"
                    },
                    "key.legacy.hide_gui": {
                      "guiVisibilityMode": "HIDE_IN_CURRENT_GUI",
                      "targetScreenClass": "CraftingScreen"
                    }
                  }
                }
            """.trimIndent()
            Files.writeString(tempDir.resolve("easykeybind-smart-rules.json"), legacyJson)
            val migrated = KeybindConfigStore(tempDir)
            migrated.load()

            val migratedHover = migrated.getSmartRule("key.legacy.hover")
            assertNotNull(migratedHover)
            assertEquals(1, migratedHover.groups.size)
            assertEquals(RuleScope.GUI, migratedHover.groups[0].scope)
            assertEquals(InventoryScope.HOVERED_SLOT_GUI, migratedHover.groups[0].conditions[0].inventoryScope)
            assertEquals(listOf("#sophisticatedbackpacks"), migratedHover.groups[0].conditions[0].targets)

            val migratedHeldMount = migrated.getSmartRule("key.legacy.held_mount")
            assertNotNull(migratedHeldMount)
            assertEquals(1, migratedHeldMount.groups.size)
            assertEquals(3, migratedHeldMount.groups[0].conditions.size)

            val migratedHideGui = migrated.getSmartRule("key.legacy.hide_gui")
            assertNotNull(migratedHideGui)
            assertTrue(migratedHideGui.groups[0].conditions[0].inverted)
            assertEquals(ConditionType.GUI_SCREEN, migratedHideGui.groups[0].conditions[0].type)

            migrated.resetAllToDefaults(emptyList())
            assertNull(migrated.getSmartRule("key.legacy.hover"))
            assertNull(migrated.getSmartRule("key.legacy.held_mount"))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `smart rule evaluator supports BLOCK condition modes and clamps block radius to 16`() {
        val chest = BlockDescriptor(
            blockId = "minecraft:chest",
            modId = "minecraft",
            tags = setOf("c:chests", "minecraft:guarded_by_piglins"),
            isAir = false,
            isInteractable = true,
            distance = 3.0
        )
        val magma = BlockDescriptor(
            blockId = "minecraft:magma_block",
            modId = "minecraft",
            tags = setOf("minecraft:infiniburn_overworld"),
            isAir = false,
            isInteractable = false,
            distance = 1.0
        )
        val modMachine = BlockDescriptor(
            blockId = "create:mechanical_press",
            modId = "create",
            tags = setOf("create:presses"),
            isAir = false,
            isInteractable = true,
            distance = 14.0
        )
        val farMachine = modMachine.copy(distance = 22.0)
        val airBlock = BlockDescriptor("minecraft:air", "minecraft", isAir = true, isInteractable = false)

        // 1. LOOKING_AT by exact ID, #vanilla, #tag
        val lookingChest = SmartRuleCondition(
            listOf(
                RuleGroup(
                    scope = RuleScope.IN_GAME,
                    conditions = listOf(
                        VisibilityCondition(
                            type = ConditionType.BLOCK,
                            targets = listOf("minecraft:chest"),
                            blockMode = BlockCheckMode.LOOKING_AT
                        )
                    )
                )
            )
        )
        assertTrue(SmartRuleEvaluator.evaluate(lookingChest, PlayerRuleContext(lookedAtBlock = chest)))
        assertFalse(SmartRuleEvaluator.evaluate(lookingChest, PlayerRuleContext(lookedAtBlock = magma)))
        assertFalse(SmartRuleEvaluator.evaluate(lookingChest, PlayerRuleContext(lookedAtBlock = airBlock)))

        // 2. STANDING_ON by #tag and #vanilla
        val standingMagma = SmartRuleCondition(
            listOf(
                RuleGroup(
                    scope = RuleScope.IN_GAME,
                    conditions = listOf(
                        VisibilityCondition(
                            type = ConditionType.BLOCK,
                            targets = listOf("#minecraft:infiniburn_overworld"),
                            blockMode = BlockCheckMode.STANDING_ON
                        )
                    )
                )
            )
        )
        assertTrue(SmartRuleEvaluator.evaluate(standingMagma, PlayerRuleContext(standingOnBlock = magma)))
        assertFalse(SmartRuleEvaluator.evaluate(standingMagma, PlayerRuleContext(standingOnBlock = chest)))

        // 3. NEARBY clamps radius to 1..16 (even if condition had 28.0, blocks at 22.0 are excluded)
        val nearbyCreate = SmartRuleCondition(
            listOf(
                RuleGroup(
                    scope = RuleScope.IN_GAME,
                    conditions = listOf(
                        VisibilityCondition(
                            type = ConditionType.BLOCK,
                            targets = listOf("#create"),
                            blockMode = BlockCheckMode.NEARBY,
                            nearbyRadius = 28.0
                        )
                    )
                )
            )
        )
        assertEquals(16.0, nearbyCreate.normalized()!!.groups[0].conditions[0].nearbyRadius)
        assertTrue(SmartRuleEvaluator.evaluate(nearbyCreate, PlayerRuleContext(nearbyBlocks = listOf(modMachine))))
        assertFalse(SmartRuleEvaluator.evaluate(nearbyCreate, PlayerRuleContext(nearbyBlocks = listOf(farMachine))))
        assertFalse(SmartRuleEvaluator.evaluate(nearbyCreate, PlayerRuleContext(nearbyBlocks = listOf(airBlock))))
    }

    @Test
    fun `smart rule evaluator supports #any and #empty across all 7 condition types plus #interactable`() {
        val sword = ItemDescriptor("minecraft:diamond_sword", "minecraft")
        val mount = EntityDescriptor("minecraft:horse", "minecraft", isInteractable = true)
        val zombie = EntityDescriptor("minecraft:zombie", "minecraft", distance = 4.0, isInteractable = false)
        val villager = EntityDescriptor("minecraft:villager", "minecraft", distance = 4.0, isInteractable = true)
        val screen = ScreenDescriptor("net.minecraft.client.gui.screens.inventory.InventoryScreen", "InventoryScreen", "minecraft")
        val effect = EffectDescriptor("minecraft:speed", "minecraft")
        val stone = BlockDescriptor("minecraft:stone", "minecraft", isAir = false, isInteractable = false, distance = 2.0)
        val chest = BlockDescriptor("minecraft:chest", "minecraft", isAir = false, isInteractable = true, distance = 2.0)
        val air = BlockDescriptor("minecraft:air", "minecraft", isAir = true, isInteractable = false)

        fun ruleFor(cond: VisibilityCondition) = SmartRuleCondition(listOf(RuleGroup(RuleScope.ANY, listOf(cond))))

        // 1. HOLDING_ITEM (#any / #empty)
        val holdAny = ruleFor(VisibilityCondition(ConditionType.HOLDING_ITEM, listOf("#any"), handFilter = HandFilter.MAIN_HAND))
        val holdEmpty = ruleFor(VisibilityCondition(ConditionType.HOLDING_ITEM, listOf("#empty"), handFilter = HandFilter.MAIN_HAND))
        assertTrue(SmartRuleEvaluator.evaluate(holdAny, PlayerRuleContext(mainHandItem = sword)))
        assertFalse(SmartRuleEvaluator.evaluate(holdAny, PlayerRuleContext()))
        assertTrue(SmartRuleEvaluator.evaluate(holdEmpty, PlayerRuleContext()))
        assertFalse(SmartRuleEvaluator.evaluate(holdEmpty, PlayerRuleContext(mainHandItem = sword)))

        // 2. INVENTORY_CURIOS (#any / #empty)
        val invAny = ruleFor(VisibilityCondition(ConditionType.INVENTORY_CURIOS, listOf("#any"), inventoryScope = InventoryScope.CURIOS_EQUIPPED))
        val invEmpty = ruleFor(VisibilityCondition(ConditionType.INVENTORY_CURIOS, listOf("#empty"), inventoryScope = InventoryScope.CURIOS_EQUIPPED))
        assertTrue(SmartRuleEvaluator.evaluate(invAny, PlayerRuleContext(curiosItems = listOf(sword))))
        assertFalse(SmartRuleEvaluator.evaluate(invAny, PlayerRuleContext()))
        assertTrue(SmartRuleEvaluator.evaluate(invEmpty, PlayerRuleContext()))
        assertFalse(SmartRuleEvaluator.evaluate(invEmpty, PlayerRuleContext(curiosItems = listOf(sword))))

        // 3. RIDING_ENTITY (#any / #empty)
        val rideAny = ruleFor(VisibilityCondition(ConditionType.RIDING_ENTITY, listOf("#any")))
        val rideEmpty = ruleFor(VisibilityCondition(ConditionType.RIDING_ENTITY, listOf("#empty")))
        assertTrue(SmartRuleEvaluator.evaluate(rideAny, PlayerRuleContext(ridingEntity = mount)))
        assertFalse(SmartRuleEvaluator.evaluate(rideAny, PlayerRuleContext()))
        assertTrue(SmartRuleEvaluator.evaluate(rideEmpty, PlayerRuleContext()))
        assertFalse(SmartRuleEvaluator.evaluate(rideEmpty, PlayerRuleContext(ridingEntity = mount)))

        // 4. GUI_SCREEN (#any / #empty)
        val guiAny = ruleFor(VisibilityCondition(ConditionType.GUI_SCREEN, listOf("#any")))
        val guiEmpty = ruleFor(VisibilityCondition(ConditionType.GUI_SCREEN, listOf("#empty")))
        assertTrue(SmartRuleEvaluator.evaluate(guiAny, PlayerRuleContext(isScreenOpen = true, currentScreen = screen)))
        assertFalse(SmartRuleEvaluator.evaluate(guiAny, PlayerRuleContext(isScreenOpen = false)))
        assertTrue(SmartRuleEvaluator.evaluate(guiEmpty, PlayerRuleContext(isScreenOpen = false)))
        assertFalse(SmartRuleEvaluator.evaluate(guiEmpty, PlayerRuleContext(isScreenOpen = true, currentScreen = screen)))

        // 5. EFFECTS (#any / #empty)
        val effAny = ruleFor(VisibilityCondition(ConditionType.EFFECTS, listOf("#any")))
        val effEmpty = ruleFor(VisibilityCondition(ConditionType.EFFECTS, listOf("#empty")))
        assertTrue(SmartRuleEvaluator.evaluate(effAny, PlayerRuleContext(activeEffects = listOf(effect))))
        assertFalse(SmartRuleEvaluator.evaluate(effAny, PlayerRuleContext()))
        assertTrue(SmartRuleEvaluator.evaluate(effEmpty, PlayerRuleContext()))
        assertFalse(SmartRuleEvaluator.evaluate(effEmpty, PlayerRuleContext(activeEffects = listOf(effect))))

        // 6. ENTITY_TARGET_NEARBY (#any / #empty / #interactable)
        val entAny = ruleFor(VisibilityCondition(ConditionType.ENTITY_TARGET_NEARBY, listOf("#any"), entityMode = EntityCheckMode.LOOKING_AT))
        val entEmpty = ruleFor(VisibilityCondition(ConditionType.ENTITY_TARGET_NEARBY, listOf("#empty"), entityMode = EntityCheckMode.LOOKING_AT))
        val entInter = ruleFor(VisibilityCondition(ConditionType.ENTITY_TARGET_NEARBY, listOf("#interactable"), entityMode = EntityCheckMode.LOOKING_AT))
        val entInterNearby = ruleFor(VisibilityCondition(ConditionType.ENTITY_TARGET_NEARBY, listOf("#interactable"), entityMode = EntityCheckMode.NEARBY, nearbyRadius = 6.0))
        assertTrue(SmartRuleEvaluator.evaluate(entAny, PlayerRuleContext(lookedAtEntity = zombie)))
        assertFalse(SmartRuleEvaluator.evaluate(entAny, PlayerRuleContext()))
        assertTrue(SmartRuleEvaluator.evaluate(entEmpty, PlayerRuleContext()))
        assertFalse(SmartRuleEvaluator.evaluate(entEmpty, PlayerRuleContext(lookedAtEntity = zombie)))
        assertFalse(SmartRuleEvaluator.evaluate(entInter, PlayerRuleContext(lookedAtEntity = zombie)))
        assertTrue(SmartRuleEvaluator.evaluate(entInter, PlayerRuleContext(lookedAtEntity = villager)))
        assertFalse(SmartRuleEvaluator.evaluate(entInterNearby, PlayerRuleContext(nearbyEntities = listOf(zombie))))
        assertTrue(SmartRuleEvaluator.evaluate(entInterNearby, PlayerRuleContext(nearbyEntities = listOf(zombie, villager))))

        // 7. BLOCK (#any / #empty / #interactable across LOOKING_AT, STANDING_ON, NEARBY)
        val blkAny = ruleFor(VisibilityCondition(ConditionType.BLOCK, listOf("#any"), blockMode = BlockCheckMode.LOOKING_AT))
        val blkEmpty = ruleFor(VisibilityCondition(ConditionType.BLOCK, listOf("#empty"), blockMode = BlockCheckMode.LOOKING_AT))
        val blkInterLook = ruleFor(VisibilityCondition(ConditionType.BLOCK, listOf("#interactable"), blockMode = BlockCheckMode.LOOKING_AT))
        val blkInterStand = ruleFor(VisibilityCondition(ConditionType.BLOCK, listOf("#interactable"), blockMode = BlockCheckMode.STANDING_ON))
        val blkInterNearby = ruleFor(VisibilityCondition(ConditionType.BLOCK, listOf("#interactable"), blockMode = BlockCheckMode.NEARBY, nearbyRadius = 6.0))
        assertTrue(SmartRuleEvaluator.evaluate(blkAny, PlayerRuleContext(lookedAtBlock = stone)))
        assertFalse(SmartRuleEvaluator.evaluate(blkAny, PlayerRuleContext(lookedAtBlock = air)))
        assertTrue(SmartRuleEvaluator.evaluate(blkEmpty, PlayerRuleContext(lookedAtBlock = air)))
        assertFalse(SmartRuleEvaluator.evaluate(blkEmpty, PlayerRuleContext(lookedAtBlock = stone)))
        assertFalse(SmartRuleEvaluator.evaluate(blkInterLook, PlayerRuleContext(lookedAtBlock = stone)))
        assertTrue(SmartRuleEvaluator.evaluate(blkInterLook, PlayerRuleContext(lookedAtBlock = chest)))
        assertFalse(SmartRuleEvaluator.evaluate(blkInterStand, PlayerRuleContext(standingOnBlock = stone)))
        assertTrue(SmartRuleEvaluator.evaluate(blkInterStand, PlayerRuleContext(standingOnBlock = chest)))
        assertFalse(SmartRuleEvaluator.evaluate(blkInterNearby, PlayerRuleContext(nearbyBlocks = listOf(stone))))
        assertTrue(SmartRuleEvaluator.evaluate(blkInterNearby, PlayerRuleContext(nearbyBlocks = listOf(stone, chest))))
    }

    @Test
    fun `config store persists smartRulesEnabled toggle, handles legacy settings json, and roundtrips BLOCK rules`() {
        val tempDir = Files.createTempDirectory("easykeybind-smart-toggle-test")
        try {
            val store = KeybindConfigStore(tempDir)
            store.load()

            // Default is true
            assertTrue(store.isSmartRulesEnabled())

            // Toggle OFF and reload from disk
            assertFalse(store.toggleSmartRulesEnabled())
            assertFalse(store.isSmartRulesEnabled())

            val blockRule = SmartRuleCondition(
                listOf(
                    RuleGroup(
                        scope = RuleScope.IN_GAME,
                        conditions = listOf(
                            VisibilityCondition(
                                type = ConditionType.BLOCK,
                                targets = listOf("#interactable", "minecraft:crafting_table"),
                                blockMode = BlockCheckMode.NEARBY,
                                nearbyRadius = 12.0
                            )
                        )
                    )
                )
            )
            store.setSmartRule("key.mod.craft_helper", blockRule)

            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            assertFalse(reloaded.isSmartRulesEnabled())
            val loadedBlockRule = reloaded.getSmartRule("key.mod.craft_helper")
            assertNotNull(loadedBlockRule)
            assertEquals(ConditionType.BLOCK, loadedBlockRule.groups[0].conditions[0].type)
            assertEquals(BlockCheckMode.NEARBY, loadedBlockRule.groups[0].conditions[0].blockMode)
            assertEquals(12.0, loadedBlockRule.groups[0].conditions[0].nearbyRadius)

            // Reset restores smartRulesEnabled back to true
            reloaded.resetAllToDefaults(emptyList())
            assertTrue(reloaded.isSmartRulesEnabled())
            assertNull(reloaded.getSmartRule("key.mod.craft_helper"))

            // Legacy easykeybind-settings.json without smartRulesEnabled defaults cleanly to true
            Files.writeString(
                tempDir.resolve("easykeybind-settings.json"),
                """{"combatScrollMode":true,"rememberChoice":true,"firstRunPresetChoice":"NONE"}"""
            )
            val legacySettingsStore = KeybindConfigStore(tempDir)
            legacySettingsStore.load()
            assertTrue(legacySettingsStore.isCombatScrollMode())
            assertTrue(legacySettingsStore.isRememberChoice())
            assertTrue(legacySettingsStore.isSmartRulesEnabled())
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `radial slice order helper builds trigger keys, sorts saved entries, and swaps while preserving hidden bindings`() {
        val mainKey = RadialSliceOrderHelper.mainTriggerKey(keyB, KeyModifierType.SHIFT, null)
        assertEquals("MAIN:SHIFT:KEYBOARD:66", mainKey)

        val chordKey = RadialSliceOrderHelper.mainTriggerKey(keyR, KeyModifierType.NONE, keyB)
        assertEquals("CHORD:KEYBOARD:66->KEYBOARD:82", chordKey)

        val satKey = RadialSliceOrderHelper.satelliteTriggerKey(keyB)
        assertEquals("SATELLITE:KEYBOARD:66", satKey)

        val a = binding("key.mod.alpha", key = keyB)
        val b = binding("key.mod.beta", key = keyB)
        val c = binding("key.mod.gamma", key = keyB)
        val d = binding("key.mod.delta", key = keyB)

        // Saved order places gamma first, alpha second; unseen beta/delta stay appended in original relative order
        val sorted = RadialSliceOrderHelper.sortBindings(
            bindings = listOf(a, b, c, d),
            savedOrder = listOf("key.mod.gamma", "key.mod.alpha")
        )
        assertEquals(
            listOf("key.mod.gamma", "key.mod.alpha", "key.mod.beta", "key.mod.delta"),
            sorted.map { it.id }
        )

        // Swapping alpha and delta while beta is hidden keeps beta in its existing relative slot
        val swapped = RadialSliceOrderHelper.swapInOrder(
            existingOrder = listOf("key.mod.gamma", "key.mod.alpha", "key.mod.beta", "key.mod.delta"),
            visibleIds = listOf("key.mod.gamma", "key.mod.alpha", "key.mod.delta"),
            idA = "key.mod.alpha",
            idB = "key.mod.delta"
        )
        assertEquals(
            listOf("key.mod.gamma", "key.mod.delta", "key.mod.beta", "key.mod.alpha"),
            swapped
        )
    }

    @Test
    fun `config store persists custom slice order across reload, preset round-trip, batch apply, and reset`() {
        val tempDir = Files.createTempDirectory("easykeybind-slice-order-test")
        try {
            val store = KeybindConfigStore(tempDir)
            store.load()

            val mainTrigger = RadialSliceOrderHelper.mainTriggerKey(keyB, KeyModifierType.NONE, null)
            val satTrigger = RadialSliceOrderHelper.satelliteTriggerKey(keyB)
            store.setCustomSliceOrder(mainTrigger, listOf("key.a", "key.b", "key.c"))
            store.setCustomSliceOrder(satTrigger, listOf("key.chord1", "key.chord2"))

            // Reload from disk verifies persistence in easykeybind-settings.json
            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            assertEquals(listOf("key.a", "key.b", "key.c"), reloaded.getCustomSliceOrder(mainTrigger))
            assertEquals(listOf("key.chord1", "key.chord2"), reloaded.getCustomSliceOrder(satTrigger))

            // Preset export & parse preserves customSliceOrderByTrigger
            val snapshots = listOf(
                binding("key.a", key = keyB),
                binding("key.b", key = keyB),
                binding("key.c", key = keyB)
            )
            val presetDoc = reloaded.buildPresetDocument("Layout Test", snapshots)
            val presetJson = reloaded.exportPresetToJson(presetDoc)
            val parsedPreset = reloaded.parsePresetFromJson(presetJson)
            assertNotNull(parsedPreset)
            assertEquals(
                listOf("key.a", "key.b", "key.c"),
                parsedPreset.customSliceOrderByTrigger?.get(mainTrigger)
            )

            // Batch apply filters unknown IDs when knownIds provided
            reloaded.applyCustomSliceOrdersBatch(
                orders = mapOf(mainTrigger to listOf("key.c", "key.unknown", "key.a")),
                replaceExisting = true,
                knownIds = setOf("key.a", "key.b", "key.c")
            )
            assertEquals(listOf("key.c", "key.a"), reloaded.getCustomSliceOrder(mainTrigger))
            assertEquals(emptyList(), reloaded.getCustomSliceOrder(satTrigger))

            // Reset clears all custom slice orders
            reloaded.resetAllToDefaults(snapshots)
            assertTrue(reloaded.getCustomSliceOrdersSnapshot().isEmpty())
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `action group resolver auto-groups same mod and default key, applies custom groups, and handles added or removed mods`() {
        val triggerKey = RadialSliceOrderHelper.mainTriggerKey(keyR, KeyModifierType.NONE, null)
        val keyZ = KeyCode(KeyInputType.KEYBOARD, 90, "key.keyboard.z", "Z")

        val parcoolA = binding("key.parcool.vault", key = keyR).copy(
            modId = "parcool",
            modDisplayName = "ParCool",
            defaultKey = keyR,
            defaultModifier = KeyModifierType.NONE
        )
        val parcoolB = binding("key.parcool.climb", key = keyR).copy(
            modId = "parcool",
            modDisplayName = "ParCool",
            defaultKey = keyR,
            defaultModifier = KeyModifierType.NONE
        )
        val parcoolOtherDefault = binding("key.parcool.roll", key = keyR).copy(
            modId = "parcool",
            modDisplayName = "ParCool",
            defaultKey = keyZ,
            defaultModifier = KeyModifierType.NONE
        )
        val otherMod = binding("key.combat.dash", key = keyR).copy(
            modId = "combatmod",
            modDisplayName = "Combat Mod",
            defaultKey = keyR,
            defaultModifier = KeyModifierType.NONE
        )
        val openManager = binding(KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID, key = keyR).copy(
            modId = "parcool",
            modDisplayName = "Easy Keybind",
            defaultKey = keyR,
            defaultModifier = KeyModifierType.NONE
        )

        // 1. Auto-grouping groups parcoolA + parcoolB, keeps parcoolOtherDefault, otherMod, and openManager separate
        val autoEntries = ActionGroupResolver.resolveEntries(
            triggerKey = triggerKey,
            bindings = listOf(parcoolA, parcoolB, parcoolOtherDefault, otherMod, openManager),
            savedCustomGroups = emptyList(),
            suppressedAutoGroups = emptySet(),
            autoGroupSameModDefaultKey = true
        )
        assertEquals(4, autoEntries.size)
        val autoEntry = autoEntries.first { it.isGroup }
        assertTrue(autoEntry.isAutoGroup)
        assertNotNull(autoEntry.autoSignature)
        assertEquals(listOf("key.parcool.vault", "key.parcool.climb"), autoEntry.members.map { it.id })

        // 2. Suppressed auto-group signature expands back into individual entries
        val unsuppressedOff = ActionGroupResolver.resolveEntries(
            triggerKey = triggerKey,
            bindings = listOf(parcoolA, parcoolB, otherMod),
            savedCustomGroups = emptyList(),
            suppressedAutoGroups = setOf(autoEntry.autoSignature!!),
            autoGroupSameModDefaultKey = true
        )
        assertEquals(3, unsuppressedOff.size)
        assertTrue(unsuppressedOff.none { it.isGroup })

        // 3. Disabling autoGroupSameModDefaultKey leaves them ungrouped unless in a custom group
        val disabledAuto = ActionGroupResolver.resolveEntries(
            triggerKey = triggerKey,
            bindings = listOf(parcoolA, parcoolB, otherMod),
            savedCustomGroups = emptyList(),
            suppressedAutoGroups = emptySet(),
            autoGroupSameModDefaultKey = false
        )
        assertEquals(3, disabledAuto.size)
        assertTrue(disabledAuto.none { it.isGroup })

        // 4. Custom group preserves ordered members and filters out uninstalled/removed mod action IDs dynamically
        val customGroupWithRemovedMod = ActionGroupDefinition(
            id = "GRP:combo1",
            name = "Parkour Dash",
            actionIds = listOf("key.combat.dash", "key.removed_mod.missing", "key.parcool.vault")
        )
        val customEntries = ActionGroupResolver.resolveEntries(
            triggerKey = triggerKey,
            bindings = listOf(parcoolA, parcoolB, otherMod),
            savedCustomGroups = listOf(customGroupWithRemovedMod),
            suppressedAutoGroups = emptySet(),
            autoGroupSameModDefaultKey = false,
            savedOrder = listOf("key.parcool.climb", "GRP:combo1")
        )
        assertEquals(listOf("key.parcool.climb", "GRP:combo1"), customEntries.map { it.entryId })
        val grp = customEntries[1]
        assertTrue(grp.isGroup)
        assertFalse(grp.isAutoGroup)
        assertEquals("Parkour Dash", grp.customName)
        assertEquals(listOf("key.combat.dash", "key.parcool.vault"), grp.members.map { it.id })

        // 5. RadialGeometry.buildGroupedSlices carries group metadata cleanly
        val slices = RadialGeometry.buildGroupedSlices(customEntries)
        assertEquals(2, slices.size)
        assertFalse(slices[0].isGroup)
        assertTrue(slices[1].isGroup)
        assertEquals("GRP:combo1", slices[1].entryId)
        assertEquals("Parkour Dash", slices[1].customGroupName)
        assertEquals(listOf("key.combat.dash", "key.parcool.vault"), slices[1].members.map { it.id })

        // 6. When removing another mod reduces custom group below 2 live members, it dissolves cleanly to single entry
        val singleSurvivor = ActionGroupResolver.resolveEntries(
            triggerKey = triggerKey,
            bindings = listOf(parcoolA, parcoolB),
            savedCustomGroups = listOf(customGroupWithRemovedMod),
            suppressedAutoGroups = emptySet(),
            autoGroupSameModDefaultKey = false
        )
        assertEquals(listOf("key.parcool.vault", "key.parcool.climb"), singleSurvivor.map { it.entryId })
        assertTrue(singleSurvivor.none { it.isGroup })

        // 7. Newly installed mod binding on the same mod + default key joins seamlessly
        val parcoolC = binding("key.parcool.slide", key = keyR).copy(
            modId = "parcool",
            modDisplayName = "ParCool",
            defaultKey = keyR,
            defaultModifier = KeyModifierType.NONE
        )
        val afterModAdded = ActionGroupResolver.resolveEntries(
            triggerKey = triggerKey,
            bindings = listOf(parcoolA, parcoolB, parcoolC, otherMod),
            savedCustomGroups = emptyList(),
            suppressedAutoGroups = emptySet(),
            autoGroupSameModDefaultKey = true
        )
        assertEquals(2, afterModAdded.size)
        assertEquals(
            listOf("key.parcool.vault", "key.parcool.climb", "key.parcool.slide"),
            afterModAdded.first { it.isGroup }.members.map { it.id }
        )
    }

    @Test
    fun `config store persists action groups, mergeEntriesIntoGroup, ungroupEntry, dynamic sanitization, auto-group toggle, and reset`() {
        val tempDir = Files.createTempDirectory("easykeybind-action-groups-test")
        try {
            val triggerKey = RadialSliceOrderHelper.mainTriggerKey(keyR, KeyModifierType.NONE, null)
            val a = binding("key.mod1.alpha", key = keyR).copy(modId = "mod1", defaultKey = keyR)
            val b = binding("key.mod1.beta", key = keyR).copy(modId = "mod1", defaultKey = keyR)
            val c = binding("key.mod2.gamma", key = keyR).copy(modId = "mod2", defaultKey = keyR)

            val store = KeybindConfigStore(tempDir)
            store.load()
            assertTrue(store.isAutoGroupSameModDefaultKey())

            // Toggle auto-group OFF and back ON
            assertFalse(store.toggleAutoGroupSameModDefaultKey())
            assertFalse(store.isAutoGroupSameModDefaultKey())
            assertTrue(store.toggleAutoGroupSameModDefaultKey())
            assertTrue(store.isAutoGroupSameModDefaultKey())

            // Merge an auto-group (a+b) with ungrouped c at target slot
            val autoSig = ActionGroupResolver.autoGroupSignature(triggerKey, a)!!
            val autoEntry = RadialEntry(
                entryId = "AUTO:$autoSig",
                primaryBinding = a,
                members = listOf(a, b),
                isAutoGroup = true,
                autoSignature = autoSig
            )
            val singleEntry = RadialEntry(
                entryId = c.id,
                primaryBinding = c,
                members = listOf(c)
            )
            val merged = store.mergeEntriesIntoGroup(
                triggerKey = triggerKey,
                sourceEntry = singleEntry,
                targetEntry = autoEntry,
                visibleEntryIds = listOf(autoEntry.entryId, singleEntry.entryId)
            )
            assertNotNull(merged)
            assertTrue(merged.id.startsWith("GRP:"))
            assertEquals(listOf(a.id, b.id, c.id), merged.actionIds)
            assertTrue(autoSig in store.getSuppressedAutoGroupsSnapshot())
            assertEquals(listOf(merged.id), store.getCustomSliceOrder(triggerKey))

            // Reload from disk verifies persistence & knownIds dynamic filtering
            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            val liveTwoOnly = reloaded.getActionGroups(triggerKey, knownIds = setOf(a.id, c.id))
            assertEquals(1, liveTwoOnly.size)
            assertEquals(listOf(a.id, c.id), liveTwoOnly[0].actionIds)
            // If only 1 member remains installed, custom group is filtered out dynamically
            val oneLeft = reloaded.getActionGroups(triggerKey, knownIds = setOf(a.id))
            assertTrue(oneLeft.isEmpty())

            // Preset export & parse round-trip preserves actionGroupsByTrigger, suppressedAutoGroups, autoGroupSameModDefaultKey
            reloaded.toggleAutoGroupSameModDefaultKey() // false
            val doc = reloaded.buildPresetDocument("Grouped Preset", listOf(a, b, c))
            val parsed = reloaded.parsePresetFromJson(reloaded.exportPresetToJson(doc))
            assertNotNull(parsed)
            assertEquals(false, parsed.autoGroupSameModDefaultKey)
            assertEquals(1, parsed.actionGroupsByTrigger?.get(triggerKey)?.size)
            assertTrue(parsed.suppressedAutoGroups?.contains(autoSig) == true)

            // applyActionGroupsBatch sanitizes uninstalled IDs
            reloaded.applyActionGroupsBatch(
                groupsByTrigger = mapOf(
                    triggerKey to listOf(
                        ActionGroupDefinition("GRP:valid", "Valid", listOf(a.id, "key.ghost.mod", b.id)),
                        ActionGroupDefinition("GRP:too_small", "Gone", listOf("key.ghost.only", c.id))
                    )
                ),
                suppressed = listOf(autoSig),
                replaceExisting = true,
                knownIds = setOf(a.id, b.id, c.id)
            )
            val sanitizedGroups = reloaded.getActionGroups(triggerKey, setOf(a.id, b.id, c.id))
            assertEquals(1, sanitizedGroups.size)
            assertEquals("GRP:valid", sanitizedGroups[0].id)
            assertEquals(listOf(a.id, b.id), sanitizedGroups[0].actionIds)

            // ungroupEntry removes custom group
            reloaded.ungroupEntry(
                triggerKey,
                RadialEntry(
                    entryId = "GRP:valid",
                    primaryBinding = a,
                    members = listOf(a, b),
                    customName = "Valid"
                )
            )
            assertTrue(reloaded.getActionGroups(triggerKey, setOf(a.id, b.id, c.id)).isEmpty())

            // Reset restores autoGroupSameModDefaultKey=true and clears groups/suppressions
            reloaded.resetAllToDefaults(listOf(a, b, c))
            assertTrue(reloaded.isAutoGroupSameModDefaultKey())
            assertTrue(reloaded.getSuppressedAutoGroupsSnapshot().isEmpty())
            assertTrue(reloaded.getAllActionGroupsSnapshot().isEmpty())

            // Legacy easykeybind-settings.json without autoGroupSameModDefaultKey defaults to true
            Files.writeString(
                tempDir.resolve("easykeybind-settings.json"),
                """{"combatScrollMode":false,"rememberChoice":false,"firstRunPresetChoice":"NONE"}"""
            )
            val legacyStore = KeybindConfigStore(tempDir)
            legacyStore.load()
            assertTrue(legacyStore.isAutoGroupSameModDefaultKey())
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `always on press ignore timing is listed first, collected for ignored binds, and persisted across reload and presets`() {
        assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, IgnoreExecutionTiming.entries.first())
        assertEquals("ALWAYS", IgnoreExecutionTiming.ALWAYS_ON_PRESS.badgeLabel)

        val lCtrl = KeyCode(KeyInputType.KEYBOARD, 341, "key.keyboard.left.control", "Left Control")
        val ignoredAlways = binding("key.parcool.fast_run", key = lCtrl, ignored = true)
            .copy(ignoreTiming = IgnoreExecutionTiming.ALWAYS_ON_PRESS)
        val regularBind = binding("key.mod.other", key = lCtrl, ignored = false)
        val eligibleIgnored = ConflictDetector.collectEligibleIgnoredBindings(
            pressedKey = lCtrl,
            activeModifier = KeyModifierType.NONE,
            allBindings = listOf(ignoredAlways, regularBind),
            isScreenOpen = false
        )
        assertEquals(listOf("key.parcool.fast_run"), eligibleIgnored.map { it.id })
        assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, eligibleIgnored.first().ignoreTiming)

        val tempDir = Files.createTempDirectory("easykeybind-always-on-press-test")
        try {
            val store = KeybindConfigStore(tempDir)
            store.load()
            store.setIgnored("key.parcool.fast_run", true)
            store.setIgnoreTiming("key.parcool.fast_run", IgnoreExecutionTiming.ALWAYS_ON_PRESS)

            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, reloaded.getIgnoreTiming("key.parcool.fast_run"))

            val presetDoc = reloaded.buildPresetDocument("AlwaysOnPress Preset", listOf(ignoredAlways))
            val parsed = reloaded.parsePresetFromJson(reloaded.exportPresetToJson(presetDoc))
            assertNotNull(parsed)
            assertEquals(
                IgnoreExecutionTiming.ALWAYS_ON_PRESS.name,
                parsed.ignoreTimings?.get("key.parcool.fast_run")
            )

            reloaded.setIgnoreTiming("key.parcool.fast_run", IgnoreExecutionTiming.ON_CLOSE)
            val parsedTimings = parsed.ignoreTimings.orEmpty().mapNotNull { (id, raw) ->
                runCatching { IgnoreExecutionTiming.valueOf(raw) }.getOrNull()?.let { id to it }
            }.toMap()
            reloaded.applyIgnoreConfigBatch(
                ignoredFromPreset = parsed.ignoredKeyMappings.orEmpty(),
                timingsFromPreset = parsedTimings,
                replaceExisting = true,
                knownIds = setOf("key.parcool.fast_run")
            )
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, reloaded.getIgnoreTiming("key.parcool.fast_run"))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `vanilla movement triggers default to ALWAYS_ON_PRESS across first run, auto-ignore, reset, override persistence, and recommended preset`() {
        val movementIds = listOf(
            "key.forward",
            "key.back",
            "key.left",
            "key.right",
            "key.jump",
            "key.sneak",
            "key.sprint"
        )
        val lCtrl = KeyCode(KeyInputType.KEYBOARD, 341, "key.keyboard.left.control", "Left Control")
        val keyW = KeyCode(KeyInputType.KEYBOARD, 87, "key.keyboard.w", "W")
        val sprintBind = binding("key.sprint", key = lCtrl).copy(defaultKey = lCtrl)
        val forwardBind = binding("key.forward", key = keyW).copy(defaultKey = keyW)
        val parcoolFastRun = binding("key.parcool.fast_run", key = lCtrl).copy(modId = "parcool")
        val otherRBind = binding("key.other.inspect", key = keyR).copy(modId = "other")
        val allBinds = listOf(sprintBind, forwardBind, parcoolFastRun, otherRBind)

        val tempDir = Files.createTempDirectory("easykeybind-movement-timing-test")
        try {
            val store = KeybindConfigStore(tempDir)
            store.load()

            // First run defaults all 7 movement keys to ALWAYS_ON_PRESS
            for (id in movementIds) {
                assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, store.getIgnoreTiming(id), "Expected ALWAYS_ON_PRESS for $id")
            }
            assertEquals(IgnoreExecutionTiming.BEFORE_OPEN, store.getIgnoreTiming("key.other.inspect"))

            // Auto-ignore sharing a physical key/combo with a movement key assigns ALWAYS_ON_PRESS
            store.applyAutoIgnoreRules(allBinds)
            assertTrue(store.isIgnored("key.parcool.fast_run"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, store.getIgnoreTiming("key.parcool.fast_run"))

            // Explicit user override of a movement key to BEFORE_OPEN persists across reload
            store.setIgnoredWithTiming("key.sprint", ignored = false, timing = IgnoreExecutionTiming.BEFORE_OPEN)
            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            assertEquals(IgnoreExecutionTiming.BEFORE_OPEN, reloaded.getIgnoreTiming("key.sprint"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, reloaded.getIgnoreTiming("key.parcool.fast_run"))

            // Reset restores ALWAYS_ON_PRESS for movement keys
            reloaded.resetAllToDefaults(allBinds)
            for (id in movementIds) {
                assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, reloaded.getIgnoreTiming(id), "Expected reset ALWAYS_ON_PRESS for $id")
            }

            // Built-in recommended_preset.json includes the 7 movement keys with ALWAYS_ON_PRESS
            val presetJson = requireNotNull(
                this::class.java.classLoader.getResourceAsStream("assets/easykeybind/presets/recommended_preset.json")
            ) { "recommended_preset.json resource must exist" }.bufferedReader().use { it.readText() }
            val parsedPreset = reloaded.parsePresetFromJson(presetJson)
            assertNotNull(parsedPreset)
            for (id in movementIds) {
                assertTrue(id in parsedPreset.ignoredKeyMappings.orEmpty(), "Preset should include $id in ignoredKeyMappings")
                assertEquals(
                    IgnoreExecutionTiming.ALWAYS_ON_PRESS.name,
                    parsedPreset.ignoreTimings?.get(id),
                    "Preset should map $id to ALWAYS_ON_PRESS"
                )
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `group smart visibility rules persist across presets, migrate on merge, clean up on delete, and hide entire group without leaking members`() {
        val swordRule = SmartRuleCondition(
            groups = listOf(
                RuleGroup(
                    scope = RuleScope.IN_GAME,
                    conditions = listOf(
                        VisibilityCondition(
                            type = ConditionType.HOLDING_ITEM,
                            targets = listOf("minecraft:diamond_sword")
                        )
                    )
                )
            )
        )
        val axeRule = SmartRuleCondition(
            groups = listOf(
                RuleGroup(
                    scope = RuleScope.IN_GAME,
                    conditions = listOf(
                        VisibilityCondition(
                            type = ConditionType.HOLDING_ITEM,
                            targets = listOf("minecraft:iron_axe")
                        )
                    )
                )
            )
        )
        val ctxSword = PlayerRuleContext(
            isScreenOpen = false,
            mainHandItem = ItemDescriptor("minecraft:diamond_sword", "minecraft", emptySet())
        )
        val ctxEmpty = PlayerRuleContext(isScreenOpen = false)

        val a1 = binding("key.mod.combo1", key = keyR).copy(modId = "combatmod", defaultKey = keyR)
        val a2 = binding("key.mod.combo2", key = keyR).copy(modId = "combatmod", defaultKey = keyR)
        val standalone = binding("key.mod.standalone", key = keyR).copy(modId = "othermod", defaultKey = keyR)
        val triggerKey = RadialSliceOrderHelper.mainTriggerKey(keyR, KeyModifierType.NONE)

        val tempDir = Files.createTempDirectory("easykeybind-group-smart-rules-test")
        try {
            val store = KeybindConfigStore(tempDir)
            store.load()

            // Discover auto-group entryId for (a1, a2)
            val initialEntries = ActionGroupResolver.resolveEntries(
                triggerKey = triggerKey,
                bindings = listOf(a1, a2, standalone),
                savedCustomGroups = emptyList(),
                suppressedAutoGroups = emptySet(),
                autoGroupSameModDefaultKey = true
            )
            val autoEntry = initialEntries.first { it.isGroup }
            val autoRuleKey = KeybindConfigStore.groupSmartRuleKey(autoEntry.entryId)
            assertTrue(KeybindConfigStore.isGroupSmartRuleKey(autoRuleKey))

            // Save group rule on auto-group and verify knownIds snapshot + preset round-trip keeps group: key
            store.setSmartRule(autoRuleKey, swordRule)
            assertTrue(store.hasAnyGroupSmartRule())
            val knownIds = setOf(a1.id, a2.id, standalone.id)
            assertTrue(autoRuleKey in store.getSmartRulesSnapshot(knownIds))
            assertTrue(autoRuleKey in store.getGroupSmartRulesSnapshot())

            val presetDoc = store.buildPresetDocument("Group Smart Rules", listOf(a1, a2, standalone))
            val parsed = store.parsePresetFromJson(store.exportPresetToJson(presetDoc))
            assertNotNull(parsed)
            assertTrue(autoRuleKey in parsed.smartRules.orEmpty())

            // applySmartRulesBatch preserves group: keys even when not present in knownIds
            store.setSmartRule(autoRuleKey, null)
            assertFalse(store.hasAnyGroupSmartRule())
            store.applySmartRulesBatch(
                rulesFromPreset = parsed.smartRules.orEmpty().mapValues { it.value.toCondition() },
                replaceExisting = true,
                knownIds = knownIds
            )
            assertEquals(swordRule, store.getSmartRule(autoRuleKey))

            // Merging/promoting auto-group into custom GRP: migrates group:AUTO:... -> group:GRP:...
            val singleEntry = initialEntries.first { !it.isGroup }
            val merged = store.mergeEntriesIntoGroup(
                triggerKey = triggerKey,
                sourceEntry = singleEntry,
                targetEntry = autoEntry,
                visibleEntryIds = initialEntries.map { it.entryId }
            )
            assertNotNull(merged)
            val mergedRuleKey = KeybindConfigStore.groupSmartRuleKey(merged.id)
            assertNull(store.getSmartRule(autoRuleKey))
            assertEquals(swordRule, store.getSmartRule(mergedRuleKey))

            // Reload from disk preserves group smart rules
            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            assertEquals(swordRule, reloaded.getSmartRule(mergedRuleKey))

            // removeCustomGroup cleans up group:GRP:... smart rule
            reloaded.removeCustomGroup(triggerKey, merged.id)
            assertNull(reloaded.getSmartRule(mergedRuleKey))

            // Hierarchical evaluation:
            // 1) Group rule fails (holding nothing) -> ALL group members hidden (zero leak to ungrouped)
            val customGroup = ActionGroupDefinition("GRP:sword_skills", "Sword Skills", listOf(a1.id, a2.id))
            val groupRuleKey = KeybindConfigStore.groupSmartRuleKey(customGroup.id)
            val a1PassingOwn = a1.copy(matchesSmartRuleInCurrentState = true)
            val a2FailingOwn = a2.copy(matchesSmartRuleInCurrentState = false)
            val pool = listOf(a1PassingOwn, a2FailingOwn, standalone)

            val hiddenWhenEmpty = ActionGroupResolver.collectHiddenBindingIdsByGroupSmartRules(
                triggerKey = triggerKey,
                bindings = pool,
                savedCustomGroups = listOf(customGroup),
                suppressedAutoGroups = emptySet(),
                autoGroupSameModDefaultKey = true,
                groupSmartRules = mapOf(groupRuleKey to swordRule),
                ruleContext = ctxEmpty
            )
            assertEquals(setOf(a1.id, a2.id), hiddenWhenEmpty)

            // Apply group smart rules -> member smart rules -> ConflictDetector should execute standalone directly!
            val effectivePoolWhenEmpty = pool.map { b ->
                val matches = b.id !in hiddenWhenEmpty && b.matchesSmartRuleInCurrentState
                b.copy(matchesSmartRuleInCurrentState = matches)
            }
            assertNull(
                ConflictDetector.detectRealConflict(
                    pressedKey = keyR,
                    activeModifiers = emptySet(),
                    allBindings = effectivePoolWhenEmpty,
                    screenAllowsExecution = true,
                    isScreenOpen = false
                )
            )
            val outcome = ConflictDetector.findSmartRuleFilterOutcome(
                pressedKey = keyR,
                activeModifiers = emptySet(),
                allBindings = effectivePoolWhenEmpty,
                screenAllowsExecution = true,
                isScreenOpen = false
            )
            assertNotNull(outcome)
            assertEquals(standalone.id, outcome.survivingBinding?.id)

            // 2) Group rule passes (holding diamond_sword) -> only individual member rules filter members
            val hiddenWhenSword = ActionGroupResolver.collectHiddenBindingIdsByGroupSmartRules(
                triggerKey = triggerKey,
                bindings = pool,
                savedCustomGroups = listOf(customGroup),
                suppressedAutoGroups = emptySet(),
                autoGroupSameModDefaultKey = true,
                groupSmartRules = mapOf(groupRuleKey to swordRule),
                ruleContext = ctxSword
            )
            assertTrue(hiddenWhenSword.isEmpty())

            // With individual rule on a2 evaluated against ctxSword, a2 (axeRule) is excluded while a1 & standalone remain
            val poolEvaluated = listOf(
                a1.copy(matchesSmartRuleInCurrentState = SmartRuleEvaluator.evaluate(swordRule, ctxSword)),
                a2.copy(matchesSmartRuleInCurrentState = SmartRuleEvaluator.evaluate(axeRule, ctxSword)),
                standalone.copy(matchesSmartRuleInCurrentState = true)
            )
            val conflictWhenSword = ConflictDetector.detectRealConflict(
                pressedKey = keyR,
                activeModifiers = emptySet(),
                allBindings = poolEvaluated,
                screenAllowsExecution = true,
                isScreenOpen = false
            )
            assertNotNull(conflictWhenSword)
            assertEquals(listOf(a1.id, standalone.id), conflictWhenSword.conflictingBindings.map { it.id })
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `toolbar activators C and X default to ignored IN_GAME ALWAYS_ON_PRESS without auto-ignoring mod binds on C or X`() {
        val tempDir = Files.createTempDirectory("easykeybind-toolbar-cx-test")
        try {
            val keyC = KeyCode(KeyInputType.KEYBOARD, 67, "key.keyboard.c", "C")
            val keyX = KeyCode(KeyInputType.KEYBOARD, 88, "key.keyboard.x", "X")
            val lmb = KeyCode(KeyInputType.MOUSE, 0, "key.mouse.left", "Left Button")
            val key1 = KeyCode(KeyInputType.KEYBOARD, 49, "key.keyboard.1", "1")

            val store = KeybindConfigStore(tempDir)
            store.load()

            // Fresh config defaults: only key.saveToolbarActivator & key.loadToolbarActivator are ignored with IN_GAME + ALWAYS_ON_PRESS
            assertTrue(store.isIgnored("key.saveToolbarActivator"))
            assertTrue(store.isIgnored("key.loadToolbarActivator"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, store.getIgnoreTiming("key.saveToolbarActivator"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, store.getIgnoreTiming("key.loadToolbarActivator"))
            assertEquals(ContextOverrideMode.IN_GAME, store.getContextOverride("key.saveToolbarActivator"))
            assertEquals(ContextOverrideMode.IN_GAME, store.getContextOverride("key.loadToolbarActivator"))

            val modC1 = binding("key.mod.c_zoom", key = keyC, modifier = KeyModifierType.NONE)
            val modC2 = binding("key.mod.c_crawl", key = keyC, modifier = KeyModifierType.NONE)
            val modX1 = binding("key.mod.x_radial", key = keyX, modifier = KeyModifierType.NONE)
            val modX2 = binding("key.mod.x_spell", key = keyX, modifier = KeyModifierType.NONE)
            val mmb = KeyCode(KeyInputType.MOUSE, 2, "key.mouse.middle", "Middle Button")
            val modLmb = binding("key.mod.lmb_skill", key = lmb, modifier = KeyModifierType.NONE)
            val modMmb = binding("key.mod.mmb_ping", key = mmb, modifier = KeyModifierType.NONE)
            val mod1 = binding("key.mod.one_slot", key = key1, modifier = KeyModifierType.NONE)

            val allBindings = listOf(
                binding("key.saveToolbarActivator", key = keyC, modifier = KeyModifierType.NONE),
                binding("key.loadToolbarActivator", key = keyX, modifier = KeyModifierType.NONE),
                binding("key.attack", key = lmb, modifier = KeyModifierType.NONE),
                binding("key.pickItem", key = mmb, modifier = KeyModifierType.NONE),
                binding("key.hotbar.1", key = key1, modifier = KeyModifierType.NONE),
                modC1,
                modC2,
                modX1,
                modX2,
                modLmb,
                modMmb,
                mod1
            )

            store.applyAutoIgnoreRules(allBindings)

            // Mod binds sharing C, X, MMB, or 1 MUST NOT be auto-ignored; LMB (key.attack) propagates ALWAYS_ON_PRESS
            assertFalse(store.isIgnored("key.mod.c_zoom"))
            assertFalse(store.isIgnored("key.mod.c_crawl"))
            assertFalse(store.isIgnored("key.mod.x_radial"))
            assertFalse(store.isIgnored("key.mod.x_spell"))
            assertFalse(store.isIgnored("key.mod.mmb_ping"))
            assertFalse(store.isIgnored("key.mod.one_slot"))
            assertTrue(store.isIgnored("key.mod.lmb_skill"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, store.getIgnoreTiming("key.mod.lmb_skill"))

            // Two mod binds sharing C or X still open the Radial Menu normally while toolbar activator stays ignored
            val effectivePool = allBindings.map {
                it.copy(
                    isIgnored = store.isIgnored(it.id),
                    ignoreTiming = store.getIgnoreTiming(it.id),
                    contextOverride = store.getContextOverride(it.id)
                )
            }
            val conflictOnC = ConflictDetector.detectRealConflict(
                pressedKey = keyC,
                activeModifiers = emptySet(),
                allBindings = effectivePool,
                screenAllowsExecution = true,
                isScreenOpen = false
            )
            assertNotNull(conflictOnC)
            assertEquals(listOf("key.mod.c_zoom", "key.mod.c_crawl"), conflictOnC.conflictingBindings.map { it.id })

            val conflictOnX = ConflictDetector.detectRealConflict(
                pressedKey = keyX,
                activeModifiers = emptySet(),
                allBindings = effectivePool,
                screenAllowsExecution = true,
                isScreenOpen = false
            )
            assertNotNull(conflictOnX)
            assertEquals(listOf("key.mod.x_radial", "key.mod.x_spell"), conflictOnX.conflictingBindings.map { it.id })

            // User customization persists across reload
            store.setContextOverride("key.saveToolbarActivator", ContextOverrideMode.DEFAULT)
            store.setIgnoredWithTiming("key.saveToolbarActivator", ignored = false, timing = IgnoreExecutionTiming.BEFORE_OPEN)
            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            assertFalse(reloaded.isIgnored("key.saveToolbarActivator"))
            assertEquals(ContextOverrideMode.DEFAULT, reloaded.getContextOverride("key.saveToolbarActivator"))
            assertEquals(IgnoreExecutionTiming.BEFORE_OPEN, reloaded.getIgnoreTiming("key.saveToolbarActivator"))

            // Reset Mod restores default IN_GAME + ignored + ALWAYS_ON_PRESS for C & X
            reloaded.resetAllToDefaults(allBindings)
            assertTrue(reloaded.isIgnored("key.saveToolbarActivator"))
            assertTrue(reloaded.isIgnored("key.loadToolbarActivator"))
            assertEquals(ContextOverrideMode.IN_GAME, reloaded.getContextOverride("key.saveToolbarActivator"))
            assertEquals(ContextOverrideMode.IN_GAME, reloaded.getContextOverride("key.loadToolbarActivator"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, reloaded.getIgnoreTiming("key.saveToolbarActivator"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, reloaded.getIgnoreTiming("key.loadToolbarActivator"))

            // Verify recommended_preset.json resource seeds C & X toolbar activators cleanly
            val presetJson = javaClass.classLoader
                .getResourceAsStream("assets/easykeybind/presets/recommended_preset.json")
                ?.bufferedReader()
                ?.use { it.readText() }
            assertNotNull(presetJson)
            val parsedPreset = store.parsePresetFromJson(presetJson)
            assertNotNull(parsedPreset)
            assertEquals("IN_GAME", parsedPreset.contextOverrides["key.saveToolbarActivator"])
            assertEquals("IN_GAME", parsedPreset.contextOverrides["key.loadToolbarActivator"])
            assertTrue("key.saveToolbarActivator" in parsedPreset.ignoredKeyMappings)
            assertTrue("key.loadToolbarActivator" in parsedPreset.ignoredKeyMappings)
            assertEquals("ALWAYS_ON_PRESS", parsedPreset.ignoreTimings["key.saveToolbarActivator"])
            assertEquals("ALWAYS_ON_PRESS", parsedPreset.ignoreTimings["key.loadToolbarActivator"])
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `evaluates all player state conditions, aliases, inverted mode, wildcards, and JSON round-trip`() {
        val tempDir = Files.createTempDirectory("easykeybind-player-state-rule-test")
        try {
            fun evalState(
                token: String,
                state: PlayerStateSnapshot?,
                inverted: Boolean = false
            ): Boolean {
                val rule = SmartRuleCondition(
                    groups = listOf(
                        RuleGroup(
                            scope = RuleScope.IN_GAME,
                            conditions = listOf(
                                VisibilityCondition(
                                    type = ConditionType.PLAYER_STATE,
                                    targets = listOf(token),
                                    inverted = inverted
                                )
                            )
                        )
                    )
                )
                return SmartRuleEvaluator.evaluate(
                    rule = rule,
                    context = PlayerRuleContext(isScreenOpen = false, playerState = state)
                )
            }

            // standing / normal & walking
            val standingIdle = PlayerStateSnapshot(onGround = true, isMoving = false)
            val walking = PlayerStateSnapshot(onGround = true, isMoving = true)
            assertTrue(evalState("standing", standingIdle))
            assertTrue(evalState("normal", standingIdle))
            assertFalse(evalState("walking", standingIdle))
            assertTrue(evalState("walking", walking))
            assertTrue(evalState("standing", walking))
            assertTrue(evalState("on_ground", standingIdle))
            assertFalse(evalState("airborne", standingIdle))

            // sprinting, sneaking / crouching, swimming, in_water, in_lava
            val sprinting = PlayerStateSnapshot(onGround = true, isMoving = true, isSprinting = true)
            assertTrue(evalState("sprinting", sprinting))
            assertFalse(evalState("standing", sprinting))
            assertFalse(evalState("walking", sprinting))

            val sneaking = PlayerStateSnapshot(onGround = true, isCrouching = true)
            assertTrue(evalState("sneaking", sneaking))
            assertTrue(evalState("crouching", sneaking))
            assertFalse(evalState("standing", sneaking))

            val swimming = PlayerStateSnapshot(onGround = false, isSwimming = true, isInWater = true)
            assertTrue(evalState("swimming", swimming))
            assertTrue(evalState("in_water", swimming))
            assertTrue(evalState("airborne", swimming))
            assertFalse(evalState("crawling", swimming))

            val inLava = PlayerStateSnapshot(onGround = false, isInLava = true)
            assertTrue(evalState("in_lava", inLava))

            // airborne / jumping, elytra_flying / gliding, climbing, blocking, using_item, riding, crawling
            val airborne = PlayerStateSnapshot(onGround = false)
            assertTrue(evalState("airborne", airborne))
            assertTrue(evalState("jumping", airborne))
            assertFalse(evalState("on_ground", airborne))

            val gliding = PlayerStateSnapshot(onGround = false, isFallFlying = true)
            assertTrue(evalState("elytra_flying", gliding))
            assertTrue(evalState("gliding", gliding))

            val climbing = PlayerStateSnapshot(onGround = false, onClimbable = true)
            assertTrue(evalState("climbing", climbing))

            val blocking = PlayerStateSnapshot(onGround = true, isBlocking = true)
            assertTrue(evalState("blocking", blocking))

            val usingItem = PlayerStateSnapshot(onGround = true, isUsingItem = true)
            assertTrue(evalState("using_item", usingItem))

            val riding = PlayerStateSnapshot(onGround = false, isPassenger = true)
            assertTrue(evalState("riding", riding))

            val crawling = PlayerStateSnapshot(onGround = true, isCrawling = true)
            assertTrue(evalState("crawling", crawling))
            assertFalse(evalState("standing", crawling))
            assertFalse(evalState("swimming", crawling))

            // Wildcards #any, #empty, null playerState, and inverted mode (BLOCK / HIDE)
            assertTrue(evalState("#any", standingIdle))
            assertFalse(evalState("#any", null))
            assertTrue(evalState("#empty", null))
            assertFalse(evalState("#empty", standingIdle))

            assertFalse(evalState("sprinting", sprinting, inverted = true))
            assertTrue(evalState("sprinting", standingIdle, inverted = true))
            assertFalse(evalState("#empty", null, inverted = true))

            // Validation helpers reject unsupported tokens for PLAYER_STATE
            assertTrue(TargetMatcher.isValidPlayerStateToken("sprinting"))
            assertTrue(TargetMatcher.isValidPlayerStateToken("elytra_flying"))
            assertTrue(TargetMatcher.isValidPlayerStateToken("#any"))
            assertTrue(TargetMatcher.isValidPlayerStateToken("#empty"))
            assertFalse(TargetMatcher.isValidPlayerStateToken("#vanilla"))
            assertFalse(TargetMatcher.isValidPlayerStateToken("#minecraft"))
            assertFalse(TargetMatcher.isValidPlayerStateToken("unknown_state"))

            // Persistence & preset round-trip in KeybindConfigStore
            val store = KeybindConfigStore(tempDir)
            store.load()
            val rule = SmartRuleCondition(
                groups = listOf(
                    RuleGroup(
                        scope = RuleScope.IN_GAME,
                        conditions = listOf(
                            VisibilityCondition(
                                type = ConditionType.PLAYER_STATE,
                                targets = listOf("sprinting", "elytra_flying"),
                                inverted = false
                            )
                        )
                    )
                )
            )
            store.setSmartRule("key.mod.dash", rule)
            val presetDoc = store.buildPresetDocument(
                name = "PlayerStateTest",
                allBindings = listOf(binding("key.mod.dash")),
                description = "Tests PLAYER_STATE persistence"
            )
            val presetJson = store.exportPresetToJson(presetDoc)

            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            val savedRule = reloaded.getSmartRule("key.mod.dash")
            assertNotNull(savedRule)
            assertEquals(ConditionType.PLAYER_STATE, savedRule.groups.single().conditions.single().type)
            assertEquals(listOf("sprinting", "elytra_flying"), savedRule.groups.single().conditions.single().targets)

            val parsedPreset = reloaded.parsePresetFromJson(presetJson)
            assertNotNull(parsedPreset)
            assertEquals(
                "PLAYER_STATE",
                parsedPreset.smartRules["key.mod.dash"]?.groups?.single()?.conditions?.single()?.type
            )
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `attack LMB and use RMB default to ignored ALWAYS_ON_PRESS and propagate across first run, auto-ignore, reset, manual unignore, and recommended preset`() {
        val tempDir = Files.createTempDirectory("easykeybind-attack-use-test")
        try {
            val lmb = KeyCode(KeyInputType.MOUSE, 0, "key.mouse.left", "Left Button")
            val rmb = KeyCode(KeyInputType.MOUSE, 1, "key.mouse.right", "Right Button")
            val modLmb = binding("key.mod.parcool.left_action", key = lmb, modifier = KeyModifierType.NONE).copy(modId = "parcool")
            val modRmb = binding("key.mod.parcool.right_action", key = rmb, modifier = KeyModifierType.NONE).copy(modId = "parcool")
            val modShiftLmb = binding("key.mod.special_shift_lmb", key = lmb, modifier = KeyModifierType.SHIFT)
            val allBindings = listOf(
                binding("key.attack", key = lmb, modifier = KeyModifierType.NONE),
                binding("key.use", key = rmb, modifier = KeyModifierType.NONE),
                modLmb,
                modRmb,
                modShiftLmb
            )

            val store = KeybindConfigStore(tempDir)
            store.load()

            // First-run defaults
            assertTrue(store.isIgnored("key.attack"))
            assertTrue(store.isIgnored("key.use"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, store.getIgnoreTiming("key.attack"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, store.getIgnoreTiming("key.use"))

            // Auto-ignore propagates ALWAYS_ON_PRESS to binds sharing exact LMB/RMB combo, but NOT Shift+LMB
            store.applyAutoIgnoreRules(allBindings)
            assertTrue(store.isIgnored("key.mod.parcool.left_action"))
            assertTrue(store.isIgnored("key.mod.parcool.right_action"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, store.getIgnoreTiming("key.mod.parcool.left_action"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, store.getIgnoreTiming("key.mod.parcool.right_action"))
            assertFalse(store.isIgnored("key.mod.special_shift_lmb"))

            // Manual unignore on a propagated LMB mod bind persists and is not overwritten by applyAutoIgnoreRules
            store.setIgnored("key.mod.parcool.left_action", false)
            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            reloaded.applyAutoIgnoreRules(allBindings)
            assertFalse(reloaded.isIgnored("key.mod.parcool.left_action"))
            assertTrue(reloaded.isIgnored("key.mod.parcool.right_action"))

            // Reset Mod clears manual override and restores ALWAYS_ON_PRESS for attack/use + propagated binds
            reloaded.resetAllToDefaults(allBindings)
            assertTrue(reloaded.isIgnored("key.attack"))
            assertTrue(reloaded.isIgnored("key.use"))
            assertTrue(reloaded.isIgnored("key.mod.parcool.left_action"))
            assertTrue(reloaded.isIgnored("key.mod.parcool.right_action"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, reloaded.getIgnoreTiming("key.attack"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, reloaded.getIgnoreTiming("key.use"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, reloaded.getIgnoreTiming("key.mod.parcool.left_action"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, reloaded.getIgnoreTiming("key.mod.parcool.right_action"))

            // Recommended preset includes key.attack & key.use with ALWAYS_ON_PRESS
            val presetJson = requireNotNull(
                javaClass.classLoader.getResourceAsStream("assets/easykeybind/presets/recommended_preset.json")
            ) { "recommended_preset.json resource must exist" }.bufferedReader().use { it.readText() }
            val parsedPreset = reloaded.parsePresetFromJson(presetJson)
            assertNotNull(parsedPreset)
            assertTrue("key.attack" in parsedPreset.ignoredKeyMappings.orEmpty())
            assertTrue("key.use" in parsedPreset.ignoredKeyMappings.orEmpty())
            assertEquals("ALWAYS_ON_PRESS", parsedPreset.ignoreTimings?.get("key.attack"))
            assertEquals("ALWAYS_ON_PRESS", parsedPreset.ignoreTimings?.get("key.use"))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `setIgnoredWithTimingBatch atomically ignores all binds on a key with ALWAYS_ON_PRESS and unignores cleanly`() {
        val tempDir = Files.createTempDirectory("easykeybind-batch-ignore-always-test")
        try {
            val store = KeybindConfigStore(tempDir)
            store.load()

            val targetIds = listOf(
                "key.mod.skill_a",
                "key.mod.skill_b",
                "key.mod.skill_c",
                KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID
            )

            // Batch ignore all binds on the key with ALWAYS_ON_PRESS
            store.setIgnoredWithTimingBatch(
                keyMappingIds = targetIds,
                ignored = true,
                timing = IgnoreExecutionTiming.ALWAYS_ON_PRESS
            )

            assertTrue(store.isIgnored("key.mod.skill_a"))
            assertTrue(store.isIgnored("key.mod.skill_b"))
            assertTrue(store.isIgnored("key.mod.skill_c"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, store.getIgnoreTiming("key.mod.skill_a"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, store.getIgnoreTiming("key.mod.skill_b"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, store.getIgnoreTiming("key.mod.skill_c"))
            // MOD_OPEN_MANAGER_KEY_ID must never be ignored
            assertFalse(store.isIgnored(KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID))

            // Reload persistence check
            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            assertTrue(reloaded.isIgnored("key.mod.skill_a"))
            assertTrue(reloaded.isIgnored("key.mod.skill_b"))
            assertTrue(reloaded.isIgnored("key.mod.skill_c"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, reloaded.getIgnoreTiming("key.mod.skill_a"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, reloaded.getIgnoreTiming("key.mod.skill_b"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, reloaded.getIgnoreTiming("key.mod.skill_c"))

            // Batch unignore restores all binds in one call
            reloaded.setIgnoredBatch(listOf("key.mod.skill_a", "key.mod.skill_b", "key.mod.skill_c"), ignored = false)
            val afterUnignore = KeybindConfigStore(tempDir)
            afterUnignore.load()
            assertFalse(afterUnignore.isIgnored("key.mod.skill_a"))
            assertFalse(afterUnignore.isIgnored("key.mod.skill_b"))
            assertFalse(afterUnignore.isIgnored("key.mod.skill_c"))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `ThemeColorUtils parses validates formats and transforms colors accurately`() {
        assertTrue(ThemeColorUtils.isValidHexColor("#38BDF8"))
        assertTrue(ThemeColorUtils.isValidHexColor("0x80102030"))
        assertFalse(ThemeColorUtils.isValidHexColor("#GGGGGG"))
        assertFalse(ThemeColorUtils.isValidHexColor("#12345"))

        val (rgb, alphaHintNone) = ThemeColorUtils.parseColorWithAlphaHint("#38BDF8", 0)
        assertEquals(0xFF38BDF8.toInt(), rgb)
        assertNull(alphaHintNone)
        assertEquals("#38BDF8", ThemeColorUtils.formatHexRgb(rgb))

        val (rgbFromArgb, alphaHintHalf) = ThemeColorUtils.parseColorWithAlphaHint("#80123456", 0)
        assertEquals(0xFF123456.toInt(), rgbFromArgb)
        assertNotNull(alphaHintHalf)
        assertEquals(128f / 255f, alphaHintHalf, 0.01f)

        val darkened = ThemeColorUtils.darken(0xFFFFFFFF.toInt(), 0.5f)
        assertEquals(0xFF808080.toInt(), darkened)
        val lightened = ThemeColorUtils.lighten(0xFF000000.toInt(), 0.5f)
        assertEquals(0xFF808080.toInt(), lightened)
        assertEquals("my_cool_theme", ThemeColorUtils.sanitizeThemeId(" My Cool Theme! "))
        assertEquals("custom_template", ThemeColorUtils.sanitizeThemeId("template"))
    }

    @Test
    fun `BuiltInThemes contains 6 valid themes and ThemeCustomizationState resolves overrides cleanly`() {
        assertEquals(6, BuiltInThemes.ALL.size)
        assertEquals(6, BuiltInThemes.ALL.map { it.id }.distinct().size)
        assertEquals(0xFF111622.toInt(), BuiltInThemes.MODERN_DARK.panelBgColor)
        assertEquals(0.90f, BuiltInThemes.MODERN_DARK.panelOpacity, 0.0001f)
        assertEquals(0xFF94A3B8.toInt(), BuiltInThemes.MODERN_DARK.mutedTextColor)
        for (theme in BuiltInThemes.ALL) {
            assertTrue(theme.isBuiltIn)
            assertTrue(theme.radialQualitySegments in UiThemeProfile.MIN_RADIAL_SEGMENTS..UiThemeProfile.MAX_RADIAL_SEGMENTS)
            assertTrue(theme.particleCount in 0..UiThemeProfile.MAX_PARTICLE_COUNT)
            assertTrue(theme.panelOpacity in UiThemeProfile.MIN_OPACITY..UiThemeProfile.MAX_OPACITY)
        }

        val state = ThemeCustomizationState(
            activeThemeId = BuiltInThemes.MODERN_DARK_ID,
            overrideOpacity = 0.05f, // should clamp to 0.15f
            overrideAccentColor = 0x00FF5722, // should become opaque
            overridePanelBgColor = 0x00112233,
            overridePulseAnimation = false,
            overrideParticlesEnabled = true
        )
        val resolved = state.resolve(BuiltInThemes.MODERN_DARK)
        assertTrue(resolved.isCustomized)
        assertTrue(resolved.particlesEnabled)
        assertEquals(UiThemeProfile.MIN_OPACITY, resolved.profile.panelOpacity, 0.0001f)
        assertEquals(0xFFFF5722.toInt(), resolved.profile.accentColor)
        assertEquals(0xFF112233.toInt(), resolved.profile.panelBgColor)
        assertFalse(resolved.profile.pulseAnimation)
        assertEquals(ThemeParticleEffect.FLOATING_RUNES, resolved.profile.particleEffect)
        assertTrue(resolved.profile.particleCount in 1..UiThemeProfile.MAX_PARTICLE_COUNT)
    }

    @Test
    fun `ThemeTemplateGenerator creates valid PNG templates and ThemeRepository loads custom themes`() {
        val tempDir = Files.createTempDirectory("easykeybind-theme-repo-test")
        try {
            val repo = ThemeRepository(tempDir)
            val initial = repo.reload()
            assertEquals(6, initial.size)

            val templateDir = tempDir.resolve("themes").resolve("_template")
            assertTrue(Files.isDirectory(templateDir))
            val radialPng = Files.readAllBytes(templateDir.resolve("radial_overlay_template.png"))
            val centerPng = Files.readAllBytes(templateDir.resolve("center_frame_template.png"))
            val particlePng = Files.readAllBytes(templateDir.resolve("particle_template.png"))
            val exampleJson = Files.readString(templateDir.resolve("theme_example.json"))

            fun readPngDimensions(bytes: ByteArray): Pair<Int, Int> {
                val expectedSig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
                assertTrue(bytes.size >= 24)
                for (i in expectedSig.indices) {
                    assertEquals(expectedSig[i], bytes[i])
                }
                val buf = ByteBuffer.wrap(bytes, 16, 8)
                return buf.int to buf.int
            }

            assertEquals(512 to 512, readPngDimensions(radialPng))
            assertEquals(128 to 128, readPngDimensions(centerPng))
            assertEquals(32 to 32, readPngDimensions(particlePng))
            assertNotNull(repo.parseThemeJson(exampleJson, "my_custom_theme", "config"))

            // Saving custom theme with colliding built-in id appends _custom
            val savedCustom = repo.saveCustomTheme(
                BuiltInThemes.CHERRY_GROVE.copy(
                    id = BuiltInThemes.CHERRY_GROVE_ID,
                    displayName = "Cherry Custom",
                    panelOpacity = 0.65f
                )
            )
            assertEquals("cherry_grove_custom", savedCustom.id)
            assertFalse(savedCustom.isBuiltIn)
            assertFalse(repo.hasCustomPngFiles(savedCustom.id))

            // Resource pack theme merges properly without touching _template
            val rpTheme = BuiltInThemes.THE_END.copy(
                id = "pack_violet",
                displayName = "Pack Violet",
                isBuiltIn = false,
                sourceLabel = "resource_pack"
            )
            val reloaded = repo.reload(listOf(rpTheme))
            assertEquals(8, reloaded.size)
            assertNotNull(repo.findById("pack_violet"))
            assertNotNull(repo.findById("cherry_grove_custom"))
            assertNull(repo.findById("_template"))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `KeybindConfigStore persists themes exports and imports themeConfig in presets and resets cleanly`() {
        val tempDir = Files.createTempDirectory("easykeybind-theme-store-test")
        try {
            val store = KeybindConfigStore(tempDir)
            store.load()
            assertEquals(BuiltInThemes.MODERN_DARK_ID, store.getResolvedActiveTheme().baseThemeId)

            store.selectTheme(BuiltInThemes.ANCIENT_CITY_ID)
            store.updateThemeCustomization(
                store.getThemeCustomizationState().copy(
                    overrideOpacity = 0.55f,
                    overrideAccentColor = 0xFF10B981.toInt(),
                    overrideParticlesEnabled = false
                )
            )

            // Reload from disk preserves easykeybind-theme.json
            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            val resolvedReloaded = reloaded.getResolvedActiveTheme()
            assertEquals(BuiltInThemes.ANCIENT_CITY_ID, resolvedReloaded.baseThemeId)
            assertEquals(0.55f, resolvedReloaded.profile.panelOpacity, 0.001f)
            assertEquals(0xFF10B981.toInt(), resolvedReloaded.profile.accentColor)
            assertFalse(resolvedReloaded.particlesEnabled)

            // Save custom theme & export preset JSON containing themeConfig + fallbackTheme
            val custom = reloaded.saveCurrentAsCustomTheme("Sculk Emerald")
            assertEquals("sculk_emerald", custom.id)
            val snapshot = listOf(
                binding(
                    id = "key.jump",
                    key = KeyCode(KeyInputType.KEYBOARD, 32, "key.keyboard.space", "Space")
                )
            )
            val presetDoc = reloaded.buildPresetDocument("Themed Export", snapshot)
            val presetJson = reloaded.exportPresetToJson(presetDoc)
            val parsedDoc = reloaded.parsePresetFromJson(presetJson)
            assertNotNull(parsedDoc)
            assertNotNull(parsedDoc.themeConfig)
            assertEquals("sculk_emerald", parsedDoc.themeConfig?.activeThemeId)
            assertNotNull(parsedDoc.themeConfig?.fallbackTheme)

            // Import into a brand new config dir without custom themes recreates fallbackTheme automatically
            val tempDir2 = Files.createTempDirectory("easykeybind-theme-import-test")
            try {
                val store2 = KeybindConfigStore(tempDir2)
                store2.load()
                store2.applyThemePreset(parsedDoc.themeConfig)
                val importedResolved = store2.getResolvedActiveTheme()
                assertEquals("sculk_emerald", importedResolved.baseThemeId)
                assertEquals(0xFF10B981.toInt(), importedResolved.profile.accentColor)

                // Reset Mod restores Modern Dark default
                store2.resetAllToDefaults(snapshot)
                val afterReset = store2.getResolvedActiveTheme()
                assertEquals(BuiltInThemes.MODERN_DARK_ID, afterReset.baseThemeId)
                assertFalse(afterReset.isCustomized)
            } finally {
                tempDir2.toFile().deleteRecursively()
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `KeybindConfigStore creates and reads all files directly in easykeybind dir without migrating parent config or themes`() {
        val baseConfigDir = Files.createTempDirectory("easykeybind-direct-dir-test")
        try {
            // Simulate another mod's config/themes/ and stale root files that must NEVER be touched/moved
            val otherModThemesDir = baseConfigDir.resolve("themes/other_mod")
            Files.createDirectories(otherModThemesDir)
            Files.writeString(otherModThemesDir.resolve("theme.json"), "{\"otherMod\":true}")
            Files.writeString(baseConfigDir.resolve("easykeybind-settings.json"), "{\"legacy\":true}")

            val modConfigDir = baseConfigDir.toAbsolutePath().normalize().resolve("easykeybind")
            val store = KeybindConfigStore(modConfigDir)
            store.load()
            store.applyAutoIgnoreRules(emptyList(), forceSave = true)
            store.setCustomModifier("key.mod.test", KeyCode(KeyInputType.KEYBOARD, 82, "key.keyboard.r", "R"))
            store.setContextOverride("key.mod.test", ContextOverrideMode.IN_GAME)
            store.setRightAlt("key.mod.test", true)
            store.setSmartRule(
                "key.mod.test",
                SmartRuleCondition(
                    groups = listOf(
                        RuleGroup(
                            scope = RuleScope.IN_GAME,
                            conditions = listOf(
                                VisibilityCondition(
                                    type = ConditionType.HOLDING_ITEM,
                                    targets = listOf("minecraft:diamond_sword")
                                )
                            )
                        )
                    )
                )
            )
            store.selectTheme(BuiltInThemes.ANCIENT_CITY_ID)

            val expectedFiles = listOf(
                "easykeybind-chords.json",
                "easykeybind-context-overrides.json",
                "easykeybind-ignored.json",
                "easykeybind-right-alt.json",
                "easykeybind-settings.json",
                "easykeybind-smart-rules.json",
                "easykeybind-theme.json"
            )
            for (fileName in expectedFiles) {
                assertTrue(Files.isRegularFile(modConfigDir.resolve(fileName)), "Expected $fileName inside config/easykeybind/")
            }
            assertTrue(Files.isDirectory(modConfigDir.resolve("presets")))
            assertTrue(Files.isDirectory(modConfigDir.resolve("themes")))
            assertTrue(Files.isRegularFile(modConfigDir.resolve("themes/_template/theme_example.json")))

            // Parent config/themes and root files must remain untouched (no migration)
            assertEquals("{\"otherMod\":true}", Files.readString(otherModThemesDir.resolve("theme.json")))
            assertEquals("{\"legacy\":true}", Files.readString(baseConfigDir.resolve("easykeybind-settings.json")))
            assertFalse(Files.exists(modConfigDir.resolve("themes/other_mod")))
        } finally {
            baseConfigDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `SuppressedModScreenMatcher blocks screens from suppressed sibling mods without blocking chosen or unrelated mods`() {
        val leftAltScope = SuppressedModScreenMatcher.SuppressedModScope(
            allowedModIds = setOf("irons_spellbooks", "ironsspellbooks"),
            allowedTokens = SuppressedModScreenMatcher.extractDistinctiveTokens(
                "key.irons_spellbooks.spell_bar_scroll",
                "Iron's Spells 'n Spellbooks"
            ),
            suppressedModIds = setOf("effortlessbuilding"),
            suppressedTokens = SuppressedModScreenMatcher.extractDistinctiveTokens(
                "key.effortlessbuilding.radial_menu",
                "Effortless Building"
            )
        )

        // Suppressed mod screen matching modId/package -> BLOCKED
        assertTrue(
            SuppressedModScreenMatcher.shouldBlockScreenOpening(
                ScreenDescriptor(
                    className = "nl.requios.effortlessbuilding.gui.RadialMenu",
                    simpleName = "RadialMenu",
                    modId = "effortlessbuilding"
                ),
                listOf(leftAltScope)
            )
        )

        // Suppressed mod screen even if modId resolved as "unknown" -> still matched by package/category tokens -> BLOCKED
        assertTrue(
            SuppressedModScreenMatcher.shouldBlockScreenOpening(
                ScreenDescriptor(
                    className = "nl.requios.effortlessbuilding.gui.RadialMenu",
                    simpleName = "RadialMenu",
                    modId = "unknown"
                ),
                listOf(leftAltScope)
            )
        )

        // Screen belonging to the CHOSEN action's mod -> ALLOWED
        assertFalse(
            SuppressedModScreenMatcher.shouldBlockScreenOpening(
                ScreenDescriptor(
                    className = "io.redspace.ironsspellbooks.gui.SpellSelectScreen",
                    simpleName = "SpellSelectScreen",
                    modId = "irons_spellbooks"
                ),
                listOf(leftAltScope)
            )
        )

        // Unrelated mod screen -> ALLOWED
        assertFalse(
            SuppressedModScreenMatcher.shouldBlockScreenOpening(
                ScreenDescriptor(
                    className = "mezz.jei.gui.recipes.RecipesGui",
                    simpleName = "RecipesGui",
                    modId = "jei"
                ),
                listOf(leftAltScope)
            )
        )
    }

    @Test
    fun `rejects OS Super and PrintScreen keys as custom modifiers and resets mouse hold tracker on focus loss`() {
        val keyW = KeyCode(KeyInputType.KEYBOARD, 87, "key.keyboard.w", "W")
        val keyLSuper = KeyCode(KeyInputType.KEYBOARD, QuickBindPlanner.GLFW_KEY_LEFT_SUPER, "key.keyboard.left.win", "Left Win")
        val keyRSuper = KeyCode(KeyInputType.KEYBOARD, QuickBindPlanner.GLFW_KEY_RIGHT_SUPER, "key.keyboard.right.win", "Right Win")
        val keyPrtSc = KeyCode(KeyInputType.KEYBOARD, QuickBindPlanner.GLFW_KEY_PRINT_SCREEN, "key.keyboard.print.screen", "Print Screen")
        val mouseLeft = KeyCode(KeyInputType.MOUSE, 0, "key.mouse.left", "Left Button")

        assertTrue(QuickBindPlanner.isSystemSuperOrPrintScreenKey(343))
        assertTrue(QuickBindPlanner.isSystemSuperOrPrintScreenKey(347))
        assertTrue(QuickBindPlanner.isSystemSuperOrPrintScreenKey(283))
        assertTrue(QuickBindPlanner.isSystemSuperOrPrintScreenKey(keyLSuper))
        assertTrue(QuickBindPlanner.isSystemSuperOrPrintScreenKey(keyRSuper))
        assertTrue(QuickBindPlanner.isSystemSuperOrPrintScreenKey(keyPrtSc))
        assertFalse(QuickBindPlanner.isSystemSuperOrPrintScreenKey(keyW))
        assertFalse(QuickBindPlanner.isSystemSuperOrPrintScreenKey(mouseLeft))
        assertFalse(QuickBindPlanner.isSystemSuperOrPrintScreenKey(null))

        val kbState = VirtualKeyboardState(targetBindingId = "key.forward")
        kbState.toggleModifierForKey(keyLSuper)
        assertNull(kbState.customModifierKey)
        kbState.toggleModifierForKey(keyRSuper)
        assertNull(kbState.customModifierKey)
        kbState.toggleModifierForKey(keyPrtSc)
        assertNull(kbState.customModifierKey)

        kbState.customModifierKey = keyLSuper
        assertNull(kbState.customModifierKey)
        assertEquals(ModifierFilter(KeyModifierType.NONE, null), VirtualKeyboardState.modifierFilterForKey(keyLSuper))
        assertEquals(ModifierFilter(KeyModifierType.NONE, null), VirtualKeyboardState.modifierFilterForKey(keyPrtSc))
        assertFalse(
            VirtualKeyboardState.isKeyCompatibleWithModifier(
                keyLSuper,
                ModifierFilter(KeyModifierType.NONE, null)
            )
        )
        assertFalse(
            VirtualKeyboardState.isKeyCompatibleWithModifier(
                keyPrtSc,
                ModifierFilter(KeyModifierType.NONE, null)
            )
        )

        val tempDir = Files.createTempDirectory("easykeybind-super-guard-test")
        try {
            val chordsFile = tempDir.resolve("easykeybind-chords.json")
            Files.writeString(
                chordsFile,
                """
                {
                  "chords": [
                    {
                      "keyMappingId": "key.mod.super_bad",
                      "inputType": "KEYBOARD",
                      "keyValue": 343,
                      "nameKey": "key.keyboard.left.win",
                      "displayLabel": "Left Win"
                    },
                    {
                      "keyMappingId": "key.mod.prtsc_bad",
                      "inputType": "KEYBOARD",
                      "keyValue": 283,
                      "nameKey": "key.keyboard.print.screen",
                      "displayLabel": "Print Screen"
                    },
                    {
                      "keyMappingId": "key.mod.valid_w",
                      "inputType": "KEYBOARD",
                      "keyValue": 87,
                      "nameKey": "key.keyboard.w",
                      "displayLabel": "W"
                    }
                  ]
                }
                """.trimIndent()
            )
            val store = KeybindConfigStore(tempDir)
            store.load()
            assertNull(store.getCustomModifier("key.mod.super_bad"))
            assertNull(store.getCustomModifier("key.mod.prtsc_bad"))
            assertEquals(keyW, store.getCustomModifier("key.mod.valid_w"))
            val savedJson = Files.readString(chordsFile)
            assertFalse(savedJson.contains("key.mod.super_bad"))
            assertFalse(savedJson.contains("key.mod.prtsc_bad"))
            assertTrue(savedJson.contains("key.mod.valid_w"))

            store.setCustomModifier("key.mod.attempt_rsuper", keyRSuper)
            assertNull(store.getCustomModifier("key.mod.attempt_rsuper"))

            val preset = store.buildPresetDocument(
                name = "super-guard-preset",
                allBindings = listOf(
                    binding("key.mod.super_bad", key = keyW).copy(customModifier = keyLSuper),
                    binding("key.mod.prtsc_bad", key = keyW).copy(customModifier = keyPrtSc)
                )
            )
            assertTrue(preset.binds.values.all { it.customModifierType == null && it.customModifierValue == -1 })
        } finally {
            tempDir.toFile().deleteRecursively()
        }

        val tracker = RadialMouseHoldTracker(setOf(0, 1))
        assertTrue(tracker.isPreHeld(0))
        assertTrue(tracker.isPreHeld(1))
        tracker.clearAll()
        assertFalse(tracker.isPreHeld(0))
        assertFalse(tracker.isPreHeld(1))
        assertTrue(tracker.getPreHeldSnapshot().isEmpty())
    }

    @Test
    fun `radial center hub hit test detects interior and boundary only`() {
        assertTrue(RadialGeometry.isPointInCenterHub(100.0, 100.0, 30.0, 100.0, 100.0))
        assertTrue(RadialGeometry.isPointInCenterHub(100.0, 100.0, 30.0, 130.0, 100.0))
        assertTrue(RadialGeometry.isPointInCenterHub(100.0, 100.0, 30.0, 120.0, 120.0)) // dist ~28.28 <= 30
        assertFalse(RadialGeometry.isPointInCenterHub(100.0, 100.0, 30.0, 131.0, 100.0))
        assertFalse(RadialGeometry.isPointInCenterHub(100.0, 100.0, 0.0, 100.0, 100.0))
    }

    @Test
    fun `filterCenterTriggerableIgnored keeps only ALWAYS_ON_PRESS and ON_CLOSE and deduplicates`() {
        val list = listOf(
            binding("key.always", key = keyR, ignored = true).copy(ignoreTiming = IgnoreExecutionTiming.ALWAYS_ON_PRESS),
            binding("key.before", key = keyR, ignored = true).copy(ignoreTiming = IgnoreExecutionTiming.BEFORE_OPEN),
            binding("key.on_open", key = keyR, ignored = true).copy(ignoreTiming = IgnoreExecutionTiming.ON_OPEN),
            binding("key.on_close", key = keyR, ignored = true).copy(ignoreTiming = IgnoreExecutionTiming.ON_CLOSE),
            binding("key.always", key = keyR, ignored = true).copy(ignoreTiming = IgnoreExecutionTiming.ALWAYS_ON_PRESS),
            binding("key.not_ignored", key = keyR, ignored = false).copy(ignoreTiming = IgnoreExecutionTiming.ALWAYS_ON_PRESS)
        )

        val filtered = RadialGeometry.filterCenterTriggerableIgnored(list)
        assertEquals(listOf("key.always", "key.on_close"), filtered.map { it.id })
    }

    @Test
    fun `collectEligibleIgnoredModifierChords respects customModifier context smart rule and ignored flag`() {
        val keyG = KeyCode(KeyInputType.KEYBOARD, 71, "key.keyboard.g", "G")
        val keyH = KeyCode(KeyInputType.KEYBOARD, 72, "key.keyboard.h", "H")
        val keyF = KeyCode(KeyInputType.KEYBOARD, 70, "key.keyboard.f", "F")

        val all = listOf(
            binding("chord.ingame.ok", key = keyG, context = KeyContextType.IN_GAME, active = true, ignored = true)
                .copy(customModifier = keyR, ignoreTiming = IgnoreExecutionTiming.ALWAYS_ON_PRESS),
            binding("chord.universal.ok", key = keyH, context = KeyContextType.UNIVERSAL, active = true, ignored = true)
                .copy(customModifier = keyR, ignoreTiming = IgnoreExecutionTiming.ON_CLOSE),
            binding("chord.gui.only", key = keyF, context = KeyContextType.GUI, active = true, ignored = true)
                .copy(customModifier = keyR, ignoreTiming = IgnoreExecutionTiming.ALWAYS_ON_PRESS),
            binding("chord.smart.hidden", key = keyG, context = KeyContextType.IN_GAME, active = true, ignored = true)
                .copy(customModifier = keyR, matchesSmartRuleInCurrentState = false),
            binding("chord.not.ignored", key = keyG, context = KeyContextType.IN_GAME, active = true, ignored = false)
                .copy(customModifier = keyR),
            binding("chord.other.mod", key = keyG, context = KeyContextType.IN_GAME, active = true, ignored = true)
                .copy(customModifier = keyB)
        )

        val inGame = ConflictDetector.collectEligibleIgnoredModifierChords(keyR, all, isScreenOpen = false)
        assertEquals(listOf("chord.ingame.ok", "chord.universal.ok"), inGame.map { it.id })

        val inGui = ConflictDetector.collectEligibleIgnoredModifierChords(keyR, all, isScreenOpen = true)
        assertEquals(listOf("chord.universal.ok", "chord.gui.only"), inGui.map { it.id })
    }

    @Test
    fun `buildUnifiedScrollTargets preserves main slice indices and cycles with center buttons`() {
        val targets = RadialGeometry.buildUnifiedScrollTargets(
            mainCount = 3,
            includeMainCenter = true,
            satelliteCount = 2,
            includeSatelliteCenter = true
        )
        assertEquals(
            listOf(
                RadialScrollTarget(RadialScrollTargetKind.MAIN_SLICE, 0),
                RadialScrollTarget(RadialScrollTargetKind.MAIN_SLICE, 1),
                RadialScrollTarget(RadialScrollTargetKind.MAIN_SLICE, 2),
                RadialScrollTarget(RadialScrollTargetKind.MAIN_CENTER, -1),
                RadialScrollTarget(RadialScrollTargetKind.SATELLITE_SLICE, 0),
                RadialScrollTarget(RadialScrollTargetKind.SATELLITE_SLICE, 1),
                RadialScrollTarget(RadialScrollTargetKind.SATELLITE_CENTER, -1)
            ),
            targets
        )

        // RememberChoiceTracker compatibility: main indices stay 0..mainCount-1
        val remembered = RememberChoiceTracker.resolveInitialRememberedIndex(
            rememberChoiceEnabled = true,
            rememberedIndex = 2,
            sliceCount = 3
        )
        assertEquals(2, remembered)
        assertEquals(RadialScrollTarget(RadialScrollTargetKind.MAIN_SLICE, 2), targets[remembered!!])

        // Scroll forward from last main slice -> main center -> satellite slice -> satellite center -> wrap to 0
        var idx = 2
        idx = RadialGeometry.stepUnifiedTargetIndex(idx, -1.0, targets)
        assertEquals(3, idx)
        assertEquals(RadialScrollTargetKind.MAIN_CENTER, targets[idx].kind)

        idx = RadialGeometry.stepUnifiedTargetIndex(idx, -1.0, targets)
        assertEquals(4, idx)
        assertEquals(RadialScrollTargetKind.SATELLITE_SLICE, targets[idx].kind)

        idx = RadialGeometry.stepUnifiedTargetIndex(idx, -1.0, targets)
        assertEquals(5, idx)

        idx = RadialGeometry.stepUnifiedTargetIndex(idx, -1.0, targets)
        assertEquals(6, idx)
        assertEquals(RadialScrollTargetKind.SATELLITE_CENTER, targets[idx].kind)

        idx = RadialGeometry.stepUnifiedTargetIndex(idx, -1.0, targets)
        assertEquals(0, idx)

        // Scroll backward from 0 -> wraps to satellite center
        idx = RadialGeometry.stepUnifiedTargetIndex(0, 1.0, targets)
        assertEquals(6, idx)
        assertEquals(RadialScrollTargetKind.SATELLITE_CENTER, targets[idx].kind)
    }

    @Test
    fun `evaluateRadialSecondaryIgnoredBindings enforces all 4 timing rules and blocks non-ignored`() {
        val keyW = KeyCode(KeyInputType.KEYBOARD, 87, "key.keyboard.w", "W")
        val keySpace = KeyCode(KeyInputType.KEYBOARD, 32, "key.keyboard.space", "Space")
        val keyG = KeyCode(KeyInputType.KEYBOARD, 71, "key.keyboard.g", "G")
        val keyF = KeyCode(KeyInputType.KEYBOARD, 70, "key.keyboard.f", "F")
        val keyK = KeyCode(KeyInputType.KEYBOARD, 75, "key.keyboard.k", "K")

        val all = listOf(
            // Non-ignored on W must be blocked completely while radial is open
            binding("key.non_ignored_w", key = keyW, ignored = false)
                .copy(ignoreTiming = IgnoreExecutionTiming.ALWAYS_ON_PRESS),
            // ALWAYS_ON_PRESS on W must run immediately
            binding("key.forward", key = keyW, ignored = true)
                .copy(ignoreTiming = IgnoreExecutionTiming.ALWAYS_ON_PRESS),
            // BEFORE_OPEN on Space must NOT run while radial is already open
            binding("key.before_open", key = keySpace, ignored = true)
                .copy(ignoreTiming = IgnoreExecutionTiming.BEFORE_OPEN),
            // ON_OPEN on G must NOT run while radial is already open
            binding("key.on_open", key = keyG, ignored = true)
                .copy(ignoreTiming = IgnoreExecutionTiming.ON_OPEN),
            // ON_CLOSE on F must be queued for radial close
            binding("key.on_close", key = keyF, ignored = true)
                .copy(ignoreTiming = IgnoreExecutionTiming.ON_CLOSE),
            // Explicit CONTROL + K overrides NONE + K when Ctrl is held
            binding("key.plain_k_always", key = keyK, modifier = KeyModifierType.NONE, ignored = true)
                .copy(ignoreTiming = IgnoreExecutionTiming.ALWAYS_ON_PRESS),
            binding("key.ctrl_k_on_close", key = keyK, modifier = KeyModifierType.CONTROL, ignored = true)
                .copy(ignoreTiming = IgnoreExecutionTiming.ON_CLOSE),
            // GUI-only ON_CLOSE must respect isScreenOpen
            binding("key.gui_only_f", key = keyF, context = KeyContextType.GUI, ignored = true)
                .copy(ignoreTiming = IgnoreExecutionTiming.ON_CLOSE)
        )

        // Holding Left Ctrl while pressing secondary W (NONE) falls back to NONE ignored bindings
        val wDecision = ConflictDetector.evaluateRadialSecondaryIgnoredBindings(
            pressedKey = keyW,
            activeModifiers = setOf(KeyModifierType.CONTROL),
            allBindings = all,
            isScreenOpen = false
        )
        assertEquals(listOf("key.forward"), wDecision.alwaysOnPressBindings.map { it.id })
        assertTrue(wDecision.onCloseBindings.isEmpty())

        // BEFORE_OPEN and ON_OPEN are strictly excluded while radial is open
        val spaceDecision = ConflictDetector.evaluateRadialSecondaryIgnoredBindings(
            pressedKey = keySpace,
            activeModifiers = emptySet(),
            allBindings = all,
            isScreenOpen = false
        )
        assertTrue(spaceDecision.alwaysOnPressBindings.isEmpty())
        assertTrue(spaceDecision.onCloseBindings.isEmpty())

        val gDecision = ConflictDetector.evaluateRadialSecondaryIgnoredBindings(
            pressedKey = keyG,
            activeModifiers = emptySet(),
            allBindings = all,
            isScreenOpen = false
        )
        assertTrue(gDecision.alwaysOnPressBindings.isEmpty())
        assertTrue(gDecision.onCloseBindings.isEmpty())

        // ON_CLOSE on F is queued when in-game, and GUI-only is filtered by isScreenOpen
        val fInGame = ConflictDetector.evaluateRadialSecondaryIgnoredBindings(
            pressedKey = keyF,
            activeModifiers = emptySet(),
            allBindings = all,
            isScreenOpen = false
        )
        assertTrue(fInGame.alwaysOnPressBindings.isEmpty())
        assertEquals(listOf("key.on_close"), fInGame.onCloseBindings.map { it.id })

        val fInGui = ConflictDetector.evaluateRadialSecondaryIgnoredBindings(
            pressedKey = keyF,
            activeModifiers = emptySet(),
            allBindings = all,
            isScreenOpen = true
        )
        assertEquals(listOf("key.gui_only_f"), fInGui.onCloseBindings.map { it.id })

        // Explicit CONTROL + K wins over NONE + K when Ctrl is held
        val kWithCtrl = ConflictDetector.evaluateRadialSecondaryIgnoredBindings(
            pressedKey = keyK,
            activeModifiers = setOf(KeyModifierType.CONTROL),
            allBindings = all,
            isScreenOpen = false
        )
        assertTrue(kWithCtrl.alwaysOnPressBindings.isEmpty())
        assertEquals(listOf("key.ctrl_k_on_close"), kWithCtrl.onCloseBindings.map { it.id })
    }

    @Test
    fun `ThemeCustomizationState and KeybindConfigStore handle borderStyle and particleDensity overrides and persistence`() {
        assertEquals(0, ThemeParticleDensity.OFF.count)
        assertEquals(10, ThemeParticleDensity.LOW.count)
        assertEquals(20, ThemeParticleDensity.NORMAL.count)
        assertEquals(ThemeParticleDensity.OFF, ThemeParticleDensity.fromCount(14, enabled = false))
        assertEquals(ThemeParticleDensity.LOW, ThemeParticleDensity.fromCount(10, enabled = true))
        assertEquals(ThemeParticleDensity.NORMAL, ThemeParticleDensity.fromCount(20, enabled = true))

        // Modern Dark defaults: THIN border and particles OFF
        val baseState = ThemeCustomizationState(activeThemeId = BuiltInThemes.MODERN_DARK_ID)
        assertFalse(baseState.hasOverrides())
        val baseResolved = baseState.resolve(BuiltInThemes.MODERN_DARK)
        assertEquals(ThemeBorderStyle.THIN, baseResolved.profile.borderStyle)
        assertEquals(ThemeParticleDensity.OFF, baseResolved.particleDensity)
        assertFalse(baseResolved.particlesEnabled)

        // Enabling particleDensity LOW on Modern Dark activates FLOATING_RUNES with 10 particles and GLOW border
        val customized = baseState.copy(
            overrideBorderStyle = ThemeBorderStyle.GLOW,
            overrideParticleDensity = ThemeParticleDensity.LOW
        )
        assertTrue(customized.hasOverrides())
        val customResolved = customized.resolve(BuiltInThemes.MODERN_DARK)
        assertEquals(ThemeBorderStyle.GLOW, customResolved.profile.borderStyle)
        assertEquals(ThemeParticleDensity.LOW, customResolved.particleDensity)
        assertEquals(10, customResolved.profile.particleCount)
        assertEquals(ThemeParticleEffect.FLOATING_RUNES, customResolved.profile.particleEffect)
        assertTrue(customResolved.particlesEnabled)
        assertTrue(customResolved.isCustomized)

        // UiThemeDto parses borderStyle cleanly and falls back safely on invalid input
        val dtoValid = UiThemeDto(id = "test_glow", borderStyle = "glow").toProfile("test_glow")
        assertEquals(ThemeBorderStyle.GLOW, dtoValid.borderStyle)
        val dtoInvalid = UiThemeDto(id = "test_fallback", borderStyle = "invalid_style").toProfile("test_fallback")
        assertEquals(ThemeBorderStyle.MEDIUM, dtoInvalid.borderStyle)

        // Store disk persistence + preset export/import round-trip for borderStyle and particleDensity
        val tempDir = Files.createTempDirectory("easykeybind-theme-polish-test")
        try {
            val store = KeybindConfigStore(tempDir)
            store.load()
            store.selectTheme(BuiltInThemes.MODERN_DARK_ID)
            store.updateThemeCustomization(
                store.getThemeCustomizationState().copy(
                    overrideBorderStyle = ThemeBorderStyle.GLOW,
                    overrideParticleDensity = ThemeParticleDensity.NORMAL,
                    overrideParticlesEnabled = true
                )
            )

            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            val resolvedReloaded = reloaded.getResolvedActiveTheme()
            assertEquals(ThemeBorderStyle.GLOW, resolvedReloaded.profile.borderStyle)
            assertEquals(ThemeParticleDensity.NORMAL, resolvedReloaded.particleDensity)
            assertEquals(20, resolvedReloaded.profile.particleCount)
            assertTrue(resolvedReloaded.particlesEnabled)

            val presetDoc = reloaded.buildPresetDocument("Polish Export", emptyList())
            val parsed = reloaded.parsePresetFromJson(reloaded.exportPresetToJson(presetDoc))
            assertNotNull(parsed)
            assertEquals("GLOW", parsed.themeConfig?.overrideBorderStyle)
            assertEquals("NORMAL", parsed.themeConfig?.overrideParticleDensity)

            reloaded.selectTheme(BuiltInThemes.MODERN_DARK_ID)
            val resetResolved = reloaded.getResolvedActiveTheme()
            assertEquals(BuiltInThemes.MODERN_DARK_ID, resetResolved.baseThemeId)
            assertEquals(ThemeBorderStyle.THIN, resetResolved.profile.borderStyle)
            assertEquals(ThemeParticleDensity.OFF, resetResolved.particleDensity)
            assertFalse(resetResolved.isCustomized)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `ignoredKeyMappings without explicit ignoreTimings fall back and normalize to ALWAYS_ON_PRESS while preserving explicit BEFORE_OPEN`() {
        val tempDir = Files.createTempDirectory("easykeybind-drop-timing-fallback-test")
        try {
            // Legacy easykeybind-ignored.json with key.drop and custom ignored binds omitting ignoreTimings
            Files.writeString(
                tempDir.resolve("easykeybind-ignored.json"),
                """
                {
                  "defaultsSeeded": true,
                  "ignoredKeyMappings": ["key.drop", "key.inventory", "key.mod.custom_ignored"],
                  "manuallyUnignoredTriggers": [],
                  "ignoreTimings": {}
                }
                """.trimIndent()
            )
            val store = KeybindConfigStore(tempDir)
            store.load()

            assertTrue(store.isIgnored("key.drop"))
            assertTrue(store.isIgnored("key.inventory"))
            assertTrue(store.isIgnored("key.mod.custom_ignored"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, store.getIgnoreTiming("key.drop"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, store.getIgnoreTiming("key.inventory"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, store.getIgnoreTiming("key.mod.custom_ignored"))
            // Non-ignored key still defaults to BEFORE_OPEN
            assertEquals(IgnoreExecutionTiming.BEFORE_OPEN, store.getIgnoreTiming("key.mod.not_ignored"))

            // Normalization persisted ALWAYS_ON_PRESS to disk for those ignored entries
            val savedJson = Files.readString(tempDir.resolve("easykeybind-ignored.json"))
            assertTrue(savedJson.contains("\"key.drop\": \"ALWAYS_ON_PRESS\""))
            assertTrue(savedJson.contains("\"key.mod.custom_ignored\": \"ALWAYS_ON_PRESS\""))

            // Explicit BEFORE_OPEN on an ignored key survives save & reload (is not overwritten by ALWAYS_ON_PRESS fallback)
            store.setIgnoredWithTiming("key.mod.custom_ignored", ignored = true, timing = IgnoreExecutionTiming.BEFORE_OPEN)
            val reloaded = KeybindConfigStore(tempDir)
            reloaded.load()
            assertTrue(reloaded.isIgnored("key.mod.custom_ignored"))
            assertEquals(IgnoreExecutionTiming.BEFORE_OPEN, reloaded.getIgnoreTiming("key.mod.custom_ignored"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, reloaded.getIgnoreTiming("key.drop"))

            // Parsing & applying a Preset 1-style JSON omitting ignoreTimings for key.drop normalizes to ALWAYS_ON_PRESS
            val legacyPresetJson = """
                {
                  "schemaVersion": 1,
                  "name": "Preset 1",
                  "replaceIgnored": true,
                  "ignoredKeyMappings": ["key.drop", "key.hotbar.1", "key.mod.explicit_before"],
                  "ignoreTimings": {
                    "key.mod.explicit_before": "BEFORE_OPEN"
                  }
                }
            """.trimIndent()
            val parsedLegacyPreset = reloaded.parsePresetFromJson(legacyPresetJson)
            assertNotNull(parsedLegacyPreset)
            assertEquals("ALWAYS_ON_PRESS", parsedLegacyPreset.ignoreTimings["key.drop"])
            assertEquals("ALWAYS_ON_PRESS", parsedLegacyPreset.ignoreTimings["key.hotbar.1"])
            assertEquals("BEFORE_OPEN", parsedLegacyPreset.ignoreTimings["key.mod.explicit_before"])

            val parsedTimings = parsedLegacyPreset.ignoreTimings.mapNotNull { (id, raw) ->
                runCatching { IgnoreExecutionTiming.valueOf(raw) }.getOrNull()?.let { id to it }
            }.toMap()
            reloaded.applyIgnoreConfigBatch(
                ignoredFromPreset = parsedLegacyPreset.ignoredKeyMappings,
                timingsFromPreset = parsedTimings,
                replaceExisting = true,
                knownIds = setOf("key.drop", "key.hotbar.1", "key.mod.explicit_before")
            )
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, reloaded.getIgnoreTiming("key.drop"))
            assertEquals(IgnoreExecutionTiming.ALWAYS_ON_PRESS, reloaded.getIgnoreTiming("key.hotbar.1"))
            assertEquals(IgnoreExecutionTiming.BEFORE_OPEN, reloaded.getIgnoreTiming("key.mod.explicit_before"))

            // Built-in recommended_preset.json also resolves key.drop and all ignoredKeyMappings to ALWAYS_ON_PRESS
            val recStream = KeybindConfigStore::class.java.getResourceAsStream("/assets/easykeybind/presets/recommended_preset.json")
            assertNotNull(recStream)
            val recPreset = recStream.bufferedReader().use { reloaded.parsePresetFromJson(it.readText()) }
            assertNotNull(recPreset)
            assertTrue("key.drop" in recPreset.ignoredKeyMappings)
            assertEquals("ALWAYS_ON_PRESS", recPreset.ignoreTimings["key.drop"])
            for (ignoredId in recPreset.ignoredKeyMappings) {
                assertEquals(
                    "ALWAYS_ON_PRESS",
                    recPreset.ignoreTimings[ignoredId],
                    "Expected $ignoredId in recommended_preset.json to resolve to ALWAYS_ON_PRESS"
                )
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `key_drop Q and Ctrl_Q never trigger radial conflicts alone and follow ALWAYS_ON_PRESS when sharing Q`() {
        val keyQ = KeyCode(KeyInputType.KEYBOARD, 81, "key.keyboard.q", "Q")
        val dropIgnored = binding("key.drop", key = keyQ, ignored = true)
            .copy(ignoreTiming = IgnoreExecutionTiming.ALWAYS_ON_PRESS)
        val dropUnignored = binding("key.drop", key = keyQ, ignored = false)

        // Single key.drop (ignored or unignored) on Q with NONE or CONTROL modifier has zero conflict/interception
        for (dropSnap in listOf(dropIgnored, dropUnignored)) {
            for (mods in listOf(emptySet(), setOf(KeyModifierType.CONTROL))) {
                assertNull(
                    ConflictDetector.detectRealConflict(
                        pressedKey = keyQ,
                        activeModifiers = mods,
                        allBindings = listOf(dropSnap),
                        screenAllowsExecution = true,
                        isScreenOpen = false
                    )
                )
                assertFalse(
                    ConflictDetector.shouldOpenManagerDirectly(
                        pressedKey = keyQ,
                        activeModifiers = mods,
                        allBindings = listOf(dropSnap),
                        screenAllowsExecution = true,
                        isScreenOpen = false
                    )
                )
                assertNull(
                    ConflictDetector.findSmartRuleFilterOutcome(
                        pressedKey = keyQ,
                        activeModifiers = mods,
                        allBindings = listOf(dropSnap),
                        screenAllowsExecution = true,
                        isScreenOpen = false
                    )
                )
            }
        }

        // If Q becomes a conflicted radial key while key.drop is ignored (ALWAYS_ON_PRESS), key.drop executes immediately
        val secondaryEval = ConflictDetector.evaluateRadialSecondaryIgnoredBindings(
            pressedKey = keyQ,
            activeModifiers = emptySet(),
            allBindings = listOf(dropIgnored),
            isScreenOpen = false
        )
        assertEquals(listOf("key.drop"), secondaryEval.alwaysOnPressBindings.map { it.id })
        assertTrue(secondaryEval.onCloseBindings.isEmpty())
    }
}
