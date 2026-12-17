package org.ian.easykeybind.platform

import com.mojang.blaze3d.platform.InputConstants
import com.mojang.blaze3d.vertex.BufferUploader
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.DeathScreen
import net.minecraft.client.gui.screens.DisconnectedScreen
import net.minecraft.client.gui.screens.GenericMessageScreen
import net.minecraft.client.gui.screens.LevelLoadingScreen
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.client.gui.screens.ProgressScreen
import net.minecraft.client.gui.screens.ReceivingLevelScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen
import net.minecraft.client.gui.screens.options.OptionsScreen
import net.minecraft.client.gui.screens.options.controls.ControlsScreen
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen
import net.minecraft.network.chat.Component
import net.neoforged.neoforge.client.ClientHooks
import net.neoforged.neoforge.client.event.ScreenEvent
import net.neoforged.neoforge.client.gui.ModListScreen
import net.neoforged.neoforge.client.settings.IKeyConflictContext
import net.neoforged.neoforge.client.settings.KeyConflictContext
import org.ian.easykeybind.EasyKeybind
import org.ian.easykeybind.client.TextInputFocusDetector
import org.ian.easykeybind.client.ui.FirstRunPresetOverlay
import org.ian.easykeybind.client.ui.KeyboardKeyInfoResolver
import org.ian.easykeybind.client.ui.RadialKeybindScreen
import org.ian.easykeybind.client.ui.SmartVisibilityRulesScreen
import org.ian.easykeybind.client.ui.ThemeTextureCache
import org.ian.easykeybind.client.ui.UiTheme
import org.ian.easykeybind.client.ui.VisualKeybindManagerScreen
import org.ian.easykeybind.core.config.KeybindConfigStore
import org.ian.easykeybind.core.conflict.ConflictDetectionResult
import org.ian.easykeybind.core.conflict.ConflictDetector
import org.ian.easykeybind.core.conflict.QuickBindPlanner
import org.ian.easykeybind.core.conflict.RememberChoiceTracker
import org.ian.easykeybind.core.conflict.SuppressedModScreenMatcher
import org.ian.easykeybind.core.model.ContextOverrideMode
import org.ian.easykeybind.core.model.FirstRunPresetChoice
import org.ian.easykeybind.core.model.IgnoreExecutionTiming
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.core.model.KeyModifierType
import org.ian.easykeybind.core.model.RadialEntry
import org.ian.easykeybind.core.radial.ActionGroupResolver
import org.ian.easykeybind.core.radial.RadialSliceOrderHelper
import org.ian.easykeybind.mixin.KeyMappingAccessor
import org.ian.easykeybind.mixin.MinecraftAccessor
import org.ian.easykeybind.mixin.MouseHandlerAccessor
import org.lwjgl.glfw.GLFW
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates key/mouse HEAD interception, context-aware conflict detection,
 * configurable mod shortcut (default `/`) manager & forced inspection,
 * ABNT2 synthetic Left-Control filtering, and Radial Menu opening while keeping pure detection logic in core/.
 */
object KeyConflictResolver {

    lateinit var configStore: KeybindConfigStore
        private set

    lateinit var bridge: NeoForgeKeyMappingBridge
        private set

    private var initialized = false

    fun isInitialized(): Boolean = initialized

    @Volatile
    private var suppressingInterception = false

    @Volatile
    private var modShortcutHeld = false

    @Volatile
    private var modShortcutTapPending = false

    @Volatile
    private var lastLeftCtrlPressTimeMs = 0L

    @Volatile
    private var syntheticLeftCtrlFromAltGr = false

    private data class PendingSoloReleaseState(
        val modifierKey: InputConstants.Key,
        val modifierKeyCode: KeyCode,
        val soloMappingId: String?,
        val soloMapping: KeyMapping?,
        val siblingIds: List<String>,
        val scanCode: Int,
        val modifiers: Int,
        val isScreenOpen: Boolean,
        val targetScreen: Screen?,
        @Volatile var chordTriggeredWhileHeld: Boolean = false
    )

    @Volatile
    private var pendingPostCloseMovementResync = false

    @Volatile
    private var pendingSoloRelease: PendingSoloReleaseState? = null

    private const val REENTRY_COOLDOWN_MS = 150L

    private val discoveredExtraMouseButtons = ConcurrentHashMap.newKeySet<Int>()
    private val heldInputKeys = ConcurrentHashMap.newKeySet<InputConstants.Key>()
    private val suppressedRepeatsUntilRelease = ConcurrentHashMap.newKeySet<InputConstants.Key>()
    private val suppressedRadialsUntilRelease = ConcurrentHashMap.newKeySet<InputConstants.Key>()
    private val suppressedMappingsUntilRelease = ConcurrentHashMap<KeyMapping, InputConstants.Key>()
    private val suppressedKeyModScopes = ConcurrentHashMap<InputConstants.Key, SuppressedModScreenMatcher.SuppressedModScope>()
    private val reentryCooldownUntilMs = ConcurrentHashMap<InputConstants.Key, Long>()
    val lastSelectedIndexByKey: MutableMap<InputConstants.Key, Int> = ConcurrentHashMap()
    val lastSelectedChoiceByTrigger: MutableMap<String, String> = ConcurrentHashMap()

    @Volatile
    private var activeFreshScreenKeyCode: Int = GLFW.GLFW_KEY_UNKNOWN

    @Volatile
    private var activeFreshScreenScanCode: Int = -1

    @Volatile
    private var activeFreshScreenKeyTimestampNs: Long = 0L

    private data class DeferredScreenKeyPress(
        val screen: Screen,
        val keyCode: Int,
        val scanCode: Int,
        val modifiers: Int
    )

    @Volatile
    private var deferredScreenKeyPress: DeferredScreenKeyPress? = null

    @Volatile
    private var openingRadialScreen: RadialKeybindScreen? = null

    @Volatile
    private var maskedRadialScreen: RadialKeybindScreen? = null

    private val postClosePreHeldMouseButtons = ConcurrentHashMap.newKeySet<Int>()
    private val secondaryRadialHoldKeys = ConcurrentHashMap<InputConstants.Key, List<KeyMapping>>()
    private val secondaryRadialScanCodes = ConcurrentHashMap<InputConstants.Key, Int>()
    private val postCloseSecondaryHeldKeys = ConcurrentHashMap.newKeySet<InputConstants.Key>()

    @Volatile
    private var activeBackgroundSourceHoldKey: KeyCode = KeyCode.UNKNOWN

    @Volatile
    private var closeTransitionSuppressedKeys: Set<InputConstants.Key> = emptySet()

    @Volatile
    private var wasWindowFocused: Boolean = true

    fun isSystemSuperOrPrintScreenGlfwKey(glfwKey: Int): Boolean {
        return QuickBindPlanner.isSystemSuperOrPrintScreenKey(glfwKey)
    }

    fun isSystemSuperOrPrintScreenInputKey(inputKey: InputConstants.Key): Boolean {
        return inputKey.type == InputConstants.Type.KEYSYM &&
            QuickBindPlanner.isSystemSuperOrPrintScreenKey(inputKey.value)
    }

    fun isAnySuperKeyPhysicallyDown(window: Long): Boolean {
        if (window == 0L) return false
        return InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_SUPER) ||
            InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_SUPER)
    }

    fun isSystemOrSuperKeyEvent(window: Long, glfwKey: Int, action: Int, modifiers: Int): Boolean {
        if (isSystemSuperOrPrintScreenGlfwKey(glfwKey)) return true
        if ((modifiers and GLFW.GLFW_MOD_SUPER) != 0) return true
        if (action != GLFW.GLFW_RELEASE && isAnySuperKeyPhysicallyDown(window)) return true
        return false
    }

    fun isWindowActiveAndFocused(mc: Minecraft = Minecraft.getInstance()): Boolean {
        if (!mc.isWindowActive) return false
        val window = mc.window?.window ?: return false
        if (window == 0L) return false
        return GLFW.glfwGetWindowAttrib(window, GLFW.GLFW_FOCUSED) != GLFW.GLFW_FALSE
    }

    fun onWindowFocusGained() {
        wasWindowFocused = true
    }

    fun onWindowFocusLostIfNeeded() {
        val mc = Minecraft.getInstance()
        val hasTrackedState = wasWindowFocused ||
            pendingSoloRelease != null ||
            pendingPostCloseMovementResync ||
            modShortcutHeld ||
            modShortcutTapPending ||
            syntheticLeftCtrlFromAltGr ||
            heldInputKeys.isNotEmpty() ||
            suppressedRepeatsUntilRelease.isNotEmpty() ||
            suppressedRadialsUntilRelease.isNotEmpty() ||
            suppressedMappingsUntilRelease.isNotEmpty() ||
            suppressedKeyModScopes.isNotEmpty() ||
            postClosePreHeldMouseButtons.isNotEmpty() ||
            secondaryRadialHoldKeys.isNotEmpty() ||
            postCloseSecondaryHeldKeys.isNotEmpty() ||
            SimulatedKeyDispatcher.hasAnyActiveSession() ||
            (mc.options?.keyMappings?.any { it.isDown } == true)
        if (hasTrackedState) {
            onWindowFocusLost(forceReleaseAll = true)
        }
    }

    fun onWindowFocusLost(forceReleaseAll: Boolean = true) {
        wasWindowFocused = false
        val mc = Minecraft.getInstance()

        // 1. Clear dispatchers and hold trackers FIRST so KeyMappingMixin never cancels release() or re-sets isDown
        SimulatedKeyDispatcher.clearAll(includeIgnored = true)
        DoubleTapGraceTracker.clear()

        val pending = pendingSoloRelease
        pendingSoloRelease = null
        pendingPostCloseMovementResync = false
        modShortcutHeld = false
        modShortcutTapPending = false
        lastLeftCtrlPressTimeMs = 0L
        syntheticLeftCtrlFromAltGr = false
        activeBackgroundSourceHoldKey = KeyCode.UNKNOWN
        closeTransitionSuppressedKeys = emptySet()

        heldInputKeys.clear()
        suppressedRepeatsUntilRelease.clear()
        suppressedRadialsUntilRelease.clear()
        suppressedMappingsUntilRelease.clear()
        suppressedKeyModScopes.clear()
        reentryCooldownUntilMs.clear()
        postClosePreHeldMouseButtons.clear()
        secondaryRadialHoldKeys.clear()
        secondaryRadialScanCodes.clear()
        postCloseSecondaryHeldKeys.clear()
        deferredScreenKeyPress = null
        TextInputFocusDetector.clearCharTypedFallback()
        clearFreshScreenKeyPress()

        (mc.screen as? RadialKeybindScreen)?.onWindowFocusLost()
        openingRadialScreen?.takeIf { it !== mc.screen }?.onWindowFocusLost()
        maskedRadialScreen?.takeIf { it !== mc.screen }?.onWindowFocusLost()

        if (pending != null) {
            clearKeyMappingDownState(pending.modifierKey)
        }

        (mc.mouseHandler as? MouseHandlerAccessor)?.let { mhAccessor ->
            mhAccessor.`easykeybind$setLeftPressed`(false)
            mhAccessor.`easykeybind$setRightPressed`(false)
            mhAccessor.`easykeybind$setMiddlePressed`(false)
        }

        if (forceReleaseAll && mc.options != null) {
            KeyMapping.releaseAll()
        }
    }

    private fun isEssentialSystemScreen(screen: Screen): Boolean {
        return screen is PauseScreen ||
            screen is DeathScreen ||
            screen is TitleScreen ||
            screen is DisconnectedScreen ||
            screen is ReceivingLevelScreen ||
            screen is LevelLoadingScreen ||
            screen is GenericMessageScreen ||
            screen is ProgressScreen ||
            screen is ChatScreen
    }

    private fun collectMappingModIdentity(
        mapping: KeyMapping,
        outModIds: MutableSet<String>,
        outTokens: MutableSet<String>
    ) {
        val modId = bridge.resolveMappingModId(mapping).trim().lowercase()
        if (modId.isNotEmpty() && modId != "unknown") {
            outModIds.add(modId)
            val norm = SuppressedModScreenMatcher.normalizeToken(modId)
            if (norm.isNotEmpty()) outModIds.add(norm)
        }
        val translatedCategory = runCatching { Component.translatable(mapping.category).string }.getOrDefault("")
        val className = if (mapping.javaClass != KeyMapping::class.java) mapping.javaClass.name else null
        outTokens.addAll(
            SuppressedModScreenMatcher.extractDistinctiveTokens(
                mapping.name,
                mapping.category,
                translatedCategory,
                className
            )
        )
    }

    fun suppressOtherMappingsOnKeyUntilRelease(
        triggerKey: KeyCode,
        allowedMappingIds: Set<String> = emptySet()
    ) {
        if (!initialized || triggerKey.isUnknown) return
        val inputKey = bridge.toInputKey(triggerKey)
        if (inputKey == InputConstants.UNKNOWN) return
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        val physicallyDown = window != 0L && isWindowActiveAndFocused(mc) && isInputKeyPhysicallyDown(window, inputKey)

        clearSuppressedMappingsForInputKey(inputKey)

        val suppressedMappingsForKey = ArrayList<KeyMapping>()
        for (mapping in getAllRegisteredMappingsForKey(inputKey)) {
            if (mapping === EasyKeybind.OPEN_MANAGER_KEY) continue
            if (mapping.name in allowedMappingIds) continue
            if (configStore.isIgnored(mapping.name) || SimulatedKeyDispatcher.isActiveIgnoredMapping(mapping)) continue
            val accessor = mapping as KeyMappingAccessor
            accessor.`easykeybind$setIsDown`(false)
            accessor.`easykeybind$setClickCount`(0)
            if (physicallyDown) {
                suppressedMappingsUntilRelease[mapping] = inputKey
                suppressedMappingsForKey.add(mapping)
            }
        }

        if (!physicallyDown) return

        val allowedModIds = LinkedHashSet<String>()
        val allowedTokens = LinkedHashSet<String>()
        for (allowedId in allowedMappingIds) {
            val allowedMapping = bridge.findKeyMapping(allowedId)
            if (allowedMapping != null) {
                collectMappingModIdentity(allowedMapping, allowedModIds, allowedTokens)
            } else {
                val ext = ExternalBindRegistry.getById(allowedId)
                if (ext != null) {
                    val modId = ext.modId.trim().lowercase()
                    if (modId.isNotEmpty() && modId != "unknown") {
                        allowedModIds.add(modId)
                        val norm = SuppressedModScreenMatcher.normalizeToken(modId)
                        if (norm.isNotEmpty()) allowedModIds.add(norm)
                    }
                    allowedTokens.addAll(
                        SuppressedModScreenMatcher.extractDistinctiveTokens(ext.id, ext.categoryId, ext.modDisplayName)
                    )
                } else {
                    allowedTokens.addAll(SuppressedModScreenMatcher.extractDistinctiveTokens(allowedId))
                }
            }
        }

        val suppressedModIds = LinkedHashSet<String>()
        val suppressedTokens = LinkedHashSet<String>()
        for (suppressedMapping in suppressedMappingsForKey) {
            collectMappingModIdentity(suppressedMapping, suppressedModIds, suppressedTokens)
        }
        for (ext in ExternalBindRegistry.getByKey(inputKey)) {
            if (ext.id in allowedMappingIds || configStore.isIgnored(ext.id)) continue
            val modId = ext.modId.trim().lowercase()
            if (modId.isNotEmpty() && modId != "unknown") {
                suppressedModIds.add(modId)
                val norm = SuppressedModScreenMatcher.normalizeToken(modId)
                if (norm.isNotEmpty()) suppressedModIds.add(norm)
            }
            suppressedTokens.addAll(
                SuppressedModScreenMatcher.extractDistinctiveTokens(ext.id, ext.categoryId, ext.modDisplayName)
            )
        }

        if (suppressedModIds.isNotEmpty() || suppressedTokens.isNotEmpty()) {
            suppressedKeyModScopes[inputKey] = SuppressedModScreenMatcher.SuppressedModScope(
                allowedModIds = allowedModIds,
                allowedTokens = allowedTokens,
                suppressedModIds = suppressedModIds,
                suppressedTokens = suppressedTokens
            )
        }
    }

    fun tryBlockSuppressedModScreenOpening(newScreen: Screen?): Boolean {
        if (newScreen == null || !initialized) return false
        if (suppressedMappingsUntilRelease.isEmpty() || suppressedKeyModScopes.isEmpty()) return false
        if (isOwnModScreen(newScreen) || isEssentialSystemScreen(newScreen)) return false

        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window == 0L || !isWindowActiveAndFocused(mc)) {
            suppressedMappingsUntilRelease.clear()
            suppressedKeyModScopes.clear()
            return false
        }

        val activeScopes = ArrayList<SuppressedModScreenMatcher.SuppressedModScope>()
        val activeKeys = suppressedMappingsUntilRelease.values.toSet()
        for (triggerInputKey in activeKeys) {
            if (!isInputKeyPhysicallyDown(window, triggerInputKey)) {
                clearSuppressedMappingsForInputKey(triggerInputKey)
                continue
            }
            suppressedKeyModScopes[triggerInputKey]?.let(activeScopes::add)
        }
        if (activeScopes.isEmpty()) return false

        val screenDesc = bridge.describeScreen(newScreen) ?: return false
        return SuppressedModScreenMatcher.shouldBlockScreenOpening(screenDesc, activeScopes)
    }

    fun isMappingSuppressedUntilPhysicalRelease(mapping: KeyMapping): Boolean {
        if (suppressedMappingsUntilRelease.isEmpty()) return false
        val triggerInputKey = suppressedMappingsUntilRelease[mapping] ?: return false
        if (SimulatedKeyDispatcher.isActiveIgnoredMapping(mapping)) {
            suppressedMappingsUntilRelease.remove(mapping, triggerInputKey)
            return false
        }
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window == 0L || !isWindowActiveAndFocused(mc) || !isInputKeyPhysicallyDown(window, triggerInputKey)) {
            clearSuppressedMappingsForInputKey(triggerInputKey)
            return false
        }
        return true
    }

    private fun clearSuppressedMappingsForInputKey(inputKey: InputConstants.Key) {
        if (inputKey == InputConstants.UNKNOWN) return
        suppressedKeyModScopes.remove(inputKey)
        if (suppressedMappingsUntilRelease.isEmpty()) return
        val iter = suppressedMappingsUntilRelease.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (entry.value == inputKey) {
                val mapping = entry.key
                iter.remove()
                if (!SimulatedKeyDispatcher.isActiveIgnoredMapping(mapping)) {
                    val accessor = mapping as KeyMappingAccessor
                    accessor.`easykeybind$setIsDown`(false)
                    accessor.`easykeybind$setClickCount`(0)
                }
            }
        }
    }

    fun runWithCloseTransitionSuppression(keys: Collection<KeyCode>, block: () -> Unit) {
        if (keys.isEmpty()) {
            block()
            return
        }
        val previous = closeTransitionSuppressedKeys
        val next = HashSet(previous)
        for (key in keys) {
            if (!key.isUnknown) {
                val inputKey = bridge.toInputKey(key)
                if (inputKey != InputConstants.UNKNOWN) {
                    next.add(inputKey)
                }
            }
        }
        closeTransitionSuppressedKeys = next
        try {
            block()
        } finally {
            closeTransitionSuppressedKeys = previous
        }
    }

    fun isKeySuppressedDuringCloseTransition(inputKey: InputConstants.Key): Boolean {
        if (inputKey == InputConstants.UNKNOWN) return false
        return inputKey in closeTransitionSuppressedKeys
    }

    fun setMaskedRadialScreen(radial: RadialKeybindScreen?) {
        maskedRadialScreen = radial
    }

    fun getMaskedRadialScreenOrNull(): RadialKeybindScreen? = maskedRadialScreen

    fun isScreenMaskedForRadial(): Boolean = maskedRadialScreen != null

    fun getActiveOrOpeningRadialScreen(): RadialKeybindScreen? {
        return (Minecraft.getInstance().screen as? RadialKeybindScreen)
            ?: openingRadialScreen
            ?: maskedRadialScreen
    }

    fun isOwnModScreen(screen: Screen?): Boolean {
        return screen is RadialKeybindScreen ||
            screen is VisualKeybindManagerScreen ||
            screen is SmartVisibilityRulesScreen ||
            screen is FirstRunPresetOverlay
    }

    private fun resolveBackgroundSourceHoldKey(radial: RadialKeybindScreen): KeyCode {
        val explicit = activeBackgroundSourceHoldKey
        if (!explicit.isUnknown) return explicit
        val ignoredHold = SimulatedKeyDispatcher.getMostRecentActiveIgnoredHoldKey()
        if (!ignoredHold.isUnknown) return ignoredHold
        return radial.getTriggerKeyCode()
    }

    fun tryInterceptSetScreenDuringRadial(currentScreen: Screen?, newScreen: Screen?): Boolean {
        val radial = (currentScreen as? RadialKeybindScreen)
            ?: getActiveOrOpeningRadialScreen()
            ?: return false
        if (radial.isClosingForExternal()) return false
        if (newScreen != null && tryBlockSuppressedModScreenOpening(newScreen)) {
            return true
        }

        if (radial.isUpdatingBackgroundModScreen()) {
            if (newScreen == null || newScreen === radial || newScreen === radial.getParentScreenOrNull()) {
                radial.detachAndRemoveBackgroundModScreen()
                return true
            }
            if (!isOwnModScreen(newScreen)) {
                radial.attachBackgroundModScreen(newScreen, resolveBackgroundSourceHoldKey(radial))
                return true
            }
            return false
        }

        if (newScreen == null) {
            return currentScreen === radial
        }
        if (isOwnModScreen(newScreen) || newScreen === radial.getParentScreenOrNull()) {
            return false
        }
        radial.attachBackgroundModScreen(newScreen, resolveBackgroundSourceHoldKey(radial))
        return true
    }

    fun tryInterceptScreenOpeningDuringRadial(event: ScreenEvent.Opening): Boolean {
        val mc = Minecraft.getInstance()
        val radial = (mc.screen as? RadialKeybindScreen)
            ?: getActiveOrOpeningRadialScreen()
            ?: return false
        if (radial.isClosingForExternal()) return false
        val newScreen = event.newScreen
        if (radial.isUpdatingBackgroundModScreen()) {
            if (newScreen == null || newScreen === radial || newScreen === radial.getParentScreenOrNull()) {
                radial.detachAndRemoveBackgroundModScreen()
                return true
            }
            if (!isOwnModScreen(newScreen)) {
                radial.attachBackgroundModScreen(newScreen, resolveBackgroundSourceHoldKey(radial))
                return true
            }
            return false
        }
        if (newScreen == null) {
            return mc.screen === radial
        }
        if (isOwnModScreen(newScreen) || newScreen === radial.getParentScreenOrNull()) {
            return false
        }
        radial.attachBackgroundModScreen(newScreen, resolveBackgroundSourceHoldKey(radial))
        return true
    }

    fun clearSecondaryRadialHoldKeys() {
        secondaryRadialHoldKeys.clear()
        secondaryRadialScanCodes.clear()
    }

    fun onRadialScreenRemoved(radialScreen: RadialKeybindScreen) {
        val active = getActiveOrOpeningRadialScreen()
        if (active == null || active === radialScreen) {
            clearSecondaryRadialHoldKeys()
        }
    }

    fun init(configDir: Path) {
        if (initialized) return
        val modConfigDir = configDir.toAbsolutePath().normalize().resolve("easykeybind")
        configStore = KeybindConfigStore(modConfigDir).apply { load() }
        ThemeTextureCache.attachThemesDirectory(configStore.getThemesDirectory())
        configStore.reloadThemes(
            runCatching {
                ThemeTextureCache.discoverResourcePackThemes(configStore.themeRepository)
            }.getOrDefault(emptyList())
        )
        UiTheme.applyTheme(configStore.getResolvedActiveTheme())
        ExternalBindRegistry.invalidateAndRebuild()
        RightAltRegistry.attachStore(configStore)
        bridge = NeoForgeKeyMappingBridge(configStore)
        val mc = Minecraft.getInstance()
        if (!KeyBindingIndex.isPopulated()) {
            KeyBindingIndex.rebuild(mc.options.keyMappings.toList())
        }
        RightAltRegistry.invalidateCaches()
        configStore.applyAutoIgnoreRules(bridge.snapshotAllBindings())
        initialized = true
    }

    fun getOverriddenConflictContext(mapping: KeyMapping): IKeyConflictContext? {
        if (!initialized) return null
        return when (configStore.getContextOverride(mapping.name)) {
            ContextOverrideMode.DEFAULT -> null
            ContextOverrideMode.UNIVERSAL -> KeyConflictContext.UNIVERSAL
            ContextOverrideMode.IN_GAME -> KeyConflictContext.IN_GAME
            ContextOverrideMode.GUI -> KeyConflictContext.GUI
        }
    }

    fun runWithoutInterception(block: () -> Unit) {
        suppressingInterception = true
        try {
            block()
        } finally {
            suppressingInterception = false
        }
    }

    fun recordMouseButton(button: Int) {
        if (button in 5..7) {
            discoveredExtraMouseButtons.add(button)
        }
    }

    fun getDiscoveredMouseButtons(): Set<Int> {
        return discoveredExtraMouseButtons.toSet()
    }

    fun resolveKeyboardInputKey(glfwKey: Int, scanCode: Int): InputConstants.Key {
        if (glfwKey == GLFW.GLFW_KEY_UNKNOWN && scanCode <= 0) {
            return InputConstants.UNKNOWN
        }
        return InputConstants.getKey(glfwKey, scanCode)
    }

    fun markFreshScreenKeyPress(glfwKey: Int, scanCode: Int) {
        activeFreshScreenKeyCode = glfwKey
        activeFreshScreenScanCode = scanCode
        activeFreshScreenKeyTimestampNs = System.nanoTime()
    }

    fun clearFreshScreenKeyPress() {
        activeFreshScreenKeyCode = GLFW.GLFW_KEY_UNKNOWN
        activeFreshScreenScanCode = -1
        activeFreshScreenKeyTimestampNs = 0L
    }

    fun consumeFreshScreenKeyPress(glfwKey: Int, scanCode: Int): Boolean {
        val matches = activeFreshScreenKeyCode == glfwKey &&
            activeFreshScreenScanCode == scanCode &&
            (System.nanoTime() - activeFreshScreenKeyTimestampNs) <= 50_000_000L
        clearFreshScreenKeyPress()
        return matches
    }

    fun onPhysicalKeyPress(window: Long, glfwKey: Int, scanCode: Int) {
        if (isSystemSuperOrPrintScreenGlfwKey(glfwKey) || isAnySuperKeyPhysicallyDown(window)) return
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window == mcWindow && mcWindow != 0L && isWindowActiveAndFocused(mc)) {
            val inputKey = resolveKeyboardInputKey(glfwKey, scanCode)
            if (inputKey != InputConstants.UNKNOWN && !isSystemSuperOrPrintScreenInputKey(inputKey)) {
                heldInputKeys.add(inputKey)
            }
        }
    }

    fun onPhysicalKeyRelease(window: Long, glfwKey: Int, scanCode: Int) {
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window == mcWindow && mcWindow != 0L) {
            val inputKey = resolveKeyboardInputKey(glfwKey, scanCode)
            if (inputKey != InputConstants.UNKNOWN) {
                heldInputKeys.remove(inputKey)
                suppressedRepeatsUntilRelease.remove(inputKey)
                suppressedRadialsUntilRelease.remove(inputKey)
                clearSuppressedMappingsForInputKey(inputKey)
            }
            if (scanCode > 0) {
                val scancodeKey = InputConstants.Type.SCANCODE.getOrCreate(scanCode)
                heldInputKeys.remove(scancodeKey)
                suppressedRepeatsUntilRelease.remove(scancodeKey)
                suppressedRadialsUntilRelease.remove(scancodeKey)
                clearSuppressedMappingsForInputKey(scancodeKey)
            }
        }
    }

    fun onPhysicalMouseRelease(window: Long, button: Int) {
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window == mcWindow && mcWindow != 0L && button >= 0) {
            val mouseKey = InputConstants.Type.MOUSE.getOrCreate(button)
            suppressedRepeatsUntilRelease.remove(mouseKey)
            suppressedRadialsUntilRelease.remove(mouseKey)
            clearSuppressedMappingsForInputKey(mouseKey)
            postClosePreHeldMouseButtons.remove(button)
        }
    }

    fun isScancodePhysicallyDown(window: Long, scanCode: Int): Boolean {
        if (scanCode <= 0 || window == 0L) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || !isWindowActiveAndFocused(mc)) return false
        return InputConstants.Type.SCANCODE.getOrCreate(scanCode) in heldInputKeys
    }

    fun isInputKeyPhysicallyDown(window: Long, inputKey: InputConstants.Key): Boolean {
        if (window == 0L || inputKey == InputConstants.UNKNOWN) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || !isWindowActiveAndFocused(mc)) return false
        return when (inputKey.type) {
            InputConstants.Type.KEYSYM -> {
                if (inputKey.value == GLFW.GLFW_KEY_LEFT_CONTROL && isSyntheticLeftCtrlActive()) {
                    false
                } else {
                    InputConstants.isKeyDown(window, inputKey.value)
                }
            }
            InputConstants.Type.MOUSE -> GLFW.glfwGetMouseButton(window, inputKey.value) == GLFW.GLFW_PRESS
            InputConstants.Type.SCANCODE -> isScancodePhysicallyDown(window, inputKey.value)
        }
    }

    fun markKeyTriggeredCooldownAndSuppressRepeat(
        keyCode: KeyCode,
        suppressRepeat: Boolean = true,
        applyCooldown: Boolean = true
    ) {
        if (!initialized || keyCode.isUnknown) return
        val inputKey = bridge.toInputKey(keyCode)
        val window = Minecraft.getInstance().window?.window ?: 0L
        markInputKeyCooldownAndSuppressRepeat(
            inputKey = inputKey,
            suppressRepeat = suppressRepeat,
            applyCooldown = applyCooldown,
            window = window
        )
    }

    fun markInputKeyCooldownAndSuppressRepeat(
        inputKey: InputConstants.Key,
        suppressRepeat: Boolean = true,
        applyCooldown: Boolean = true,
        window: Long = Minecraft.getInstance().window?.window ?: 0L
    ) {
        if (inputKey == InputConstants.UNKNOWN) return
        if (applyCooldown) {
            reentryCooldownUntilMs[inputKey] = System.currentTimeMillis() + REENTRY_COOLDOWN_MS
        }
        if (suppressRepeat && window != 0L && isInputKeyPhysicallyDown(window, inputKey)) {
            suppressedRepeatsUntilRelease.add(inputKey)
        }
    }

    fun shouldSuppressRepeatOnKey(window: Long, glfwKey: Int, scanCode: Int): Boolean {
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        val inputKey = resolveKeyboardInputKey(glfwKey, scanCode)
        if (inputKey == InputConstants.UNKNOWN) return false
        return inputKey in suppressedRepeatsUntilRelease
    }

    fun isInputKeyInReentryCooldown(inputKey: InputConstants.Key): Boolean {
        if (inputKey == InputConstants.UNKNOWN) return false
        val until = reentryCooldownUntilMs[inputKey] ?: return false
        if (System.currentTimeMillis() < until) {
            return true
        }
        reentryCooldownUntilMs.remove(inputKey, until)
        return false
    }

    fun markSuppressRadialUntilRelease(keyCode: KeyCode) {
        if (!initialized || keyCode.isUnknown) return
        markSuppressRadialUntilRelease(bridge.toInputKey(keyCode))
    }

    fun markSuppressRadialUntilRelease(inputKey: InputConstants.Key) {
        if (inputKey == InputConstants.UNKNOWN) return
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window != 0L && isWindowActiveAndFocused(mc) && isInputKeyPhysicallyDown(window, inputKey)) {
            suppressedRadialsUntilRelease.add(inputKey)
        }
    }

    fun isRadialSuppressedUntilRelease(inputKey: InputConstants.Key): Boolean {
        if (inputKey == InputConstants.UNKNOWN) return false
        if (inputKey !in suppressedRadialsUntilRelease) return false
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window == 0L || !isWindowActiveAndFocused(mc) || !isInputKeyPhysicallyDown(window, inputKey)) {
            suppressedRadialsUntilRelease.remove(inputKey)
            return false
        }
        return true
    }

    fun getModShortcutDisplayLabel(): String {
        if (!initialized) {
            return KeyboardKeyInfoResolver.safeGetInputKeyDisplayName(EasyKeybind.OPEN_MANAGER_KEY.key)
        }
        val mapping = EasyKeybind.OPEN_MANAGER_KEY
        if (mapping.isUnbound) {
            return KeyboardKeyInfoResolver.safeGetInputKeyDisplayName(InputConstants.UNKNOWN)
        }
        val customFormatted = RightAltRegistry.formatTranslatedMessage(mapping)?.string?.trim()
        if (!customFormatted.isNullOrEmpty()) {
            return customFormatted
        }
        return mapping.translatedKeyMessage.string.ifBlank {
            KeyboardKeyInfoResolver.safeGetInputKeyDisplayName(mapping.key)
        }
    }

    fun onLeftControlPressed(window: Long) {
        val now = System.currentTimeMillis()
        lastLeftCtrlPressTimeMs = now
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window == mcWindow && mcWindow != 0L &&
            GLFW.glfwGetKey(window, GLFW.GLFW_KEY_RIGHT_ALT) == GLFW.GLFW_PRESS
        ) {
            syntheticLeftCtrlFromAltGr = true
        }
    }

    fun onLeftControlReleased(window: Long) {
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return
        if (GLFW.glfwGetKey(window, GLFW.GLFW_KEY_RIGHT_ALT) != GLFW.GLFW_PRESS) {
            syntheticLeftCtrlFromAltGr = false
        }
    }

    fun onRightAltPressedForAbnt2(window: Long) {
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return
        val now = System.currentTimeMillis()
        val leftCtrlDown = InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_CONTROL)
        val isAbnt2SyntheticCtrl = leftCtrlDown && (now - lastLeftCtrlPressTimeMs) <= 35L
        if (isAbnt2SyntheticCtrl) {
            syntheticLeftCtrlFromAltGr = true
            val leftCtrlInputKey = InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_LEFT_CONTROL)
            for (mapping in KeyBindingIndex.getByKey(leftCtrlInputKey)) {
                val accessor = mapping as KeyMappingAccessor
                accessor.`easykeybind$setIsDown`(false)
                accessor.`easykeybind$setClickCount`(0)
            }
        } else if (leftCtrlDown) {
            syntheticLeftCtrlFromAltGr = false
        }
    }

    fun onRightAltReleasedForAbnt2(window: Long) {
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return
        syntheticLeftCtrlFromAltGr = false
    }

    fun isSyntheticLeftCtrlActive(): Boolean {
        val window = Minecraft.getInstance().window?.window ?: 0L
        val rightAltDown = window != 0L && GLFW.glfwGetKey(window, GLFW.GLFW_KEY_RIGHT_ALT) == GLFW.GLFW_PRESS
        if (!rightAltDown) {
            syntheticLeftCtrlFromAltGr = false
            return false
        }
        if (syntheticLeftCtrlFromAltGr) return true
        return (System.currentTimeMillis() - lastLeftCtrlPressTimeMs) <= 35L
    }

    fun shouldSuppressLeftControlKeyEvent(window: Long): Boolean {
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        return syntheticLeftCtrlFromAltGr ||
            GLFW.glfwGetKey(window, GLFW.GLFW_KEY_RIGHT_ALT) == GLFW.GLFW_PRESS
    }

    fun cancelModShortcutTap() {
        modShortcutTapPending = false
    }

    fun resetModShortcutState(clearPhysicalKeys: Boolean = false) {
        modShortcutHeld = false
        modShortcutTapPending = false
        pendingSoloRelease = null
        clearFreshScreenKeyPress()
        if (clearPhysicalKeys) {
            heldInputKeys.clear()
            suppressedRepeatsUntilRelease.clear()
            suppressedRadialsUntilRelease.clear()
            suppressedMappingsUntilRelease.clear()
            suppressedKeyModScopes.clear()
            reentryCooldownUntilMs.clear()
            postClosePreHeldMouseButtons.clear()
            secondaryRadialHoldKeys.clear()
            secondaryRadialScanCodes.clear()
            postCloseSecondaryHeldKeys.clear()
        }
    }

    fun isModShortcutHeld(): Boolean {
        if (!modShortcutHeld || !initialized || suppressingInterception) return false
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (mcWindow == 0L || !isModShortcutPhysicallyDown(mcWindow)) {
            modShortcutHeld = false
            modShortcutTapPending = false
            return false
        }
        return true
    }

    private fun isForceInspectComboHeld(window: Long): Boolean {
        if (!initialized || suppressingInterception || window == 0L) return false
        val shortcut = EasyKeybind.OPEN_MANAGER_KEY
        if (shortcut.isUnbound) return false
        if (!isShortcutModifierSatisfied(shortcut)) return false
        return isModShortcutHeld() || isModShortcutPhysicallyDown(window)
    }

    fun trackModShortcutKeyPressIfMatched(window: Long, glfwKey: Int, scanCode: Int) {
        if (!initialized || suppressingInterception) return
        if (isSystemSuperOrPrintScreenGlfwKey(glfwKey) || isAnySuperKeyPhysicallyDown(window)) return
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L || !isWindowActiveAndFocused(mc)) return
        if (!bridge.screenAllowsExecution(mc.screen) || mc.overlay != null) return

        val shortcut = EasyKeybind.OPEN_MANAGER_KEY
        if (!matchesShortcutKeyboard(shortcut, glfwKey, scanCode)) return
        if (!isShortcutModifierSatisfied(shortcut)) return

        modShortcutHeld = true
        modShortcutTapPending = (mc.screen == null)
        forceClearBindingsForKey(shortcut.key)
    }

    fun shouldSuppressModShortcutRepeat(window: Long, glfwKey: Int, scanCode: Int): Boolean {
        if (!isModShortcutHeld()) return false
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        return matchesShortcutKeyboard(EasyKeybind.OPEN_MANAGER_KEY, glfwKey, scanCode)
    }

    fun onModShortcutKeyReleased(window: Long, glfwKey: Int, scanCode: Int) {
        if (!initialized) return
        val shortcut = EasyKeybind.OPEN_MANAGER_KEY
        if (!matchesShortcutKeyboard(shortcut, glfwKey, scanCode)) return

        val wasTapPending = modShortcutTapPending
        modShortcutHeld = false
        modShortcutTapPending = false

        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return
        forceClearBindingsForKey(shortcut.key)
        if (wasTapPending &&
            !suppressingInterception &&
            isWindowActiveAndFocused(mc) &&
            mc.screen == null &&
            mc.overlay == null &&
            isInWorldGameplayContext(mc, null)
        ) {
            SimulatedKeyDispatcher.clearAll()
            mc.setScreen(VisualKeybindManagerScreen(bridge))
        }
    }

    fun trackModShortcutMousePressIfMatched(window: Long, button: Int) {
        if (!initialized || suppressingInterception) return
        if (isAnySuperKeyPhysicallyDown(window)) return
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L || !isWindowActiveAndFocused(mc)) return
        if (!bridge.screenAllowsExecution(mc.screen) || mc.overlay != null) return

        val shortcut = EasyKeybind.OPEN_MANAGER_KEY
        if (!matchesShortcutMouse(shortcut, button)) return
        if (!isShortcutModifierSatisfied(shortcut)) return

        modShortcutHeld = true
        modShortcutTapPending = (mc.screen == null)
        forceClearBindingsForKey(shortcut.key)
    }

    fun onModShortcutMouseReleased(window: Long, button: Int) {
        if (!initialized) return
        val shortcut = EasyKeybind.OPEN_MANAGER_KEY
        if (!matchesShortcutMouse(shortcut, button)) return

        val wasTapPending = modShortcutTapPending
        modShortcutHeld = false
        modShortcutTapPending = false

        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return
        forceClearBindingsForKey(shortcut.key)
        if (wasTapPending &&
            !suppressingInterception &&
            isWindowActiveAndFocused(mc) &&
            mc.screen == null &&
            mc.overlay == null &&
            isInWorldGameplayContext(mc, null)
        ) {
            SimulatedKeyDispatcher.clearAll()
            mc.setScreen(VisualKeybindManagerScreen(bridge))
        }
    }

    fun consumeOpenManagerShortcutClicks() {
        if (!initialized || suppressingInterception) return
        if (isModShortcutHeld()) return
        val mc = Minecraft.getInstance()
        if (!isWindowActiveAndFocused(mc) || mc.screen != null || mc.overlay != null) return

        var opened = false
        while (EasyKeybind.OPEN_MANAGER_KEY.consumeClick()) {
            if (!opened) {
                opened = true
                SimulatedKeyDispatcher.clearAll()
                mc.setScreen(VisualKeybindManagerScreen(bridge))
            }
        }
    }

    fun isBlockedMenuScreen(screen: Screen?): Boolean {
        if (screen == null) return false
        return screen is TitleScreen ||
            screen is SelectWorldScreen ||
            screen is JoinMultiplayerScreen ||
            screen is OptionsScreen ||
            screen is ControlsScreen ||
            screen is KeyBindsScreen ||
            screen is ModListScreen
    }

    fun isInWorldGameplayContext(mc: Minecraft, screen: Screen?): Boolean {
        return mc.level != null && mc.player != null && !isBlockedMenuScreen(screen)
    }

    private fun canOpenManagerOnMenuScreen(screen: Screen?): Boolean {
        if (screen is RadialKeybindScreen ||
            screen is SmartVisibilityRulesScreen ||
            screen is VisualKeybindManagerScreen ||
            screen is FirstRunPresetOverlay ||
            screen is OptionsScreen ||
            screen is ControlsScreen ||
            screen is KeyBindsScreen
        ) {
            return false
        }
        if (TextInputFocusDetector.isTextInputFocused(screen)) return false
        return true
    }

    fun tryHandleOpenManagerOutsideWorld(window: Long, glfwKey: Int, scanCode: Int): Boolean {
        if (!initialized || suppressingInterception) return false
        if (isSystemSuperOrPrintScreenGlfwKey(glfwKey) || isAnySuperKeyPhysicallyDown(window)) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L || !isWindowActiveAndFocused(mc) || mc.overlay != null) return false
        val currentScreen = mc.screen
        if (isInWorldGameplayContext(mc, currentScreen)) return false
        if (!canOpenManagerOnMenuScreen(currentScreen)) return false

        val shortcut = EasyKeybind.OPEN_MANAGER_KEY
        if (!matchesShortcutKeyboard(shortcut, glfwKey, scanCode)) return false
        if (!isShortcutModifierSatisfied(shortcut)) return false

        forceClearBindingsForKey(shortcut.key)
        resetModShortcutState()
        SimulatedKeyDispatcher.clearAll()
        mc.setScreen(VisualKeybindManagerScreen(bridge, currentScreen))
        return true
    }

    fun tryHandleOpenManagerMouseOutsideWorld(window: Long, button: Int): Boolean {
        if (!initialized || suppressingInterception) return false
        if (isAnySuperKeyPhysicallyDown(window)) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L || !isWindowActiveAndFocused(mc) || mc.overlay != null) return false
        val currentScreen = mc.screen
        if (isInWorldGameplayContext(mc, currentScreen)) return false
        if (!canOpenManagerOnMenuScreen(currentScreen)) return false

        val shortcut = EasyKeybind.OPEN_MANAGER_KEY
        if (!matchesShortcutMouse(shortcut, button)) return false
        if (!isShortcutModifierSatisfied(shortcut)) return false

        forceClearBindingsForKey(shortcut.key)
        resetModShortcutState()
        SimulatedKeyDispatcher.clearAll()
        mc.setScreen(VisualKeybindManagerScreen(bridge, currentScreen))
        return true
    }

    private fun matchesShortcutKeyboard(shortcut: KeyMapping, glfwKey: Int, scanCode: Int): Boolean {
        if (shortcut.isUnbound) return false
        val inputKey = resolveKeyboardInputKey(glfwKey, scanCode)
        if (inputKey == InputConstants.UNKNOWN) return false
        return shortcut.key == inputKey
    }

    private fun matchesShortcutMouse(shortcut: KeyMapping, button: Int): Boolean {
        if (shortcut.isUnbound) return false
        return shortcut.key.type == InputConstants.Type.MOUSE && shortcut.key.value == button
    }

    private fun isShortcutModifierSatisfied(shortcut: KeyMapping): Boolean {
        if (!RightAltRegistry.isModifierAndChordSatisfied(shortcut)) return false
        return shortcut.keyModifier.isActive(KeyConflictContext.UNIVERSAL)
    }

    private fun isModShortcutPhysicallyDown(window: Long): Boolean {
        val shortcut = EasyKeybind.OPEN_MANAGER_KEY
        if (shortcut.isUnbound) return false
        return when (shortcut.key.type) {
            InputConstants.Type.KEYSYM -> InputConstants.isKeyDown(window, shortcut.key.value)
            InputConstants.Type.MOUSE -> GLFW.glfwGetMouseButton(window, shortcut.key.value) == GLFW.GLFW_PRESS
            InputConstants.Type.SCANCODE -> isScancodePhysicallyDown(window, shortcut.key.value)
        }
    }

    fun isMovementKey(keyCode: Int, scanCode: Int): Boolean {
        val options = Minecraft.getInstance().options
        return options.keyUp.matches(keyCode, scanCode) ||
            options.keyDown.matches(keyCode, scanCode) ||
            options.keyLeft.matches(keyCode, scanCode) ||
            options.keyRight.matches(keyCode, scanCode) ||
            options.keyJump.matches(keyCode, scanCode) ||
            options.keyShift.matches(keyCode, scanCode) ||
            options.keySprint.matches(keyCode, scanCode)
    }

    fun isAllowedMovementInputKey(inputKey: InputConstants.Key): Boolean {
        if (inputKey == InputConstants.UNKNOWN) return false
        val options = Minecraft.getInstance().options
        return options.keyUp.key == inputKey ||
            options.keyDown.key == inputKey ||
            options.keyLeft.key == inputKey ||
            options.keyRight.key == inputKey ||
            options.keyJump.key == inputKey ||
            options.keyShift.key == inputKey ||
            options.keySprint.key == inputKey
    }

    fun schedulePostCloseMovementResync() {
        pendingPostCloseMovementResync = true
    }

    fun schedulePostCloseHeldMouseResync(buttons: Collection<Int>) {
        postClosePreHeldMouseButtons.clear()
        if (buttons.isNotEmpty()) {
            postClosePreHeldMouseButtons.addAll(buttons)
        }
    }

    fun clearPostCloseHeldMouseResync() {
        postClosePreHeldMouseButtons.clear()
    }

    fun restorePostCloseHeldMouseButtonsIfAny() {
        if (postClosePreHeldMouseButtons.isEmpty()) return
        restoreHeldMouseButtons(postClosePreHeldMouseButtons, allowWhenScreenOpen = true)
    }

    fun shouldPreservePostCloseHeldMouseMapping(mapping: KeyMapping): Boolean {
        if (postClosePreHeldMouseButtons.isEmpty() || mapping.isUnbound) return false
        val key = mapping.key
        if (key.type != InputConstants.Type.MOUSE) return false
        val button = key.value
        if (button !in postClosePreHeldMouseButtons) return false
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window == 0L || !isWindowActiveAndFocused(mc) ||
            GLFW.glfwGetMouseButton(window, button) != GLFW.GLFW_PRESS
        ) {
            postClosePreHeldMouseButtons.remove(button)
            return false
        }
        if (SimulatedKeyDispatcher.isManagedSessionInputKey(key)) return false
        if (SimulatedKeyDispatcher.isSuppressedConflicting(mapping)) return false
        if (!RightAltRegistry.isModifierAndChordSatisfied(mapping)) return false
        if (RightAltRegistry.isSuppressedByActiveChordOrRightSide(mapping)) return false
        if (mapping.keyModifier != net.neoforged.neoforge.client.settings.KeyModifier.NONE &&
            !mapping.keyModifier.isActive(KeyConflictContext.UNIVERSAL)
        ) {
            return false
        }
        val activeRadial = getActiveOrOpeningRadialScreen()
        val effectiveScreen = if (activeRadial != null) {
            activeRadial.getParentScreenOrNull()
        } else {
            mc.screen
        }
        return RightAltRegistry.isCompatibleWithScreen(mapping, effectiveScreen)
    }

    fun getGameplayMouseButtons(): Set<Int> {
        val mc = Minecraft.getInstance()
        val result = LinkedHashSet<Int>(2)
        val attackKey = mc.options.keyAttack.key
        if (attackKey.type == InputConstants.Type.MOUSE && attackKey.value >= 0) {
            result.add(attackKey.value)
        }
        val useKey = mc.options.keyUse.key
        if (useKey.type == InputConstants.Type.MOUSE && useKey.value >= 0) {
            result.add(useKey.value)
        }
        return result
    }

    fun getAllRegisteredMappingsForKey(inputKey: InputConstants.Key): List<KeyMapping> {
        if (inputKey == InputConstants.UNKNOWN) return emptyList()
        val mc = Minecraft.getInstance()
        val indexed = KeyBindingIndex.getByKey(inputKey)
        val result = ArrayList<KeyMapping>(indexed.size + 2)
        val seen = HashSet<KeyMapping>(indexed.size + 4)
        for (mapping in indexed) {
            if (mapping.key == inputKey && seen.add(mapping)) {
                result.add(mapping)
            }
        }
        for (mapping in mc.options.keyMappings) {
            if (mapping.key == inputKey && seen.add(mapping)) {
                result.add(mapping)
            }
        }
        return result
    }

    private fun isMappingEligibleForMouseHold(
        mapping: KeyMapping,
        effectiveScreen: Screen?,
        activeRadial: RadialKeybindScreen?
    ): Boolean {
        if (mapping.isUnbound) return false
        if (activeRadial?.isTriggeredByMapping(mapping) == true) return false
        if (SimulatedKeyDispatcher.isSuppressedConflicting(mapping)) return false
        if (!RightAltRegistry.isModifierAndChordSatisfied(mapping)) return false
        if (RightAltRegistry.isSuppressedByActiveChordOrRightSide(mapping)) return false
        if (mapping.keyModifier != net.neoforged.neoforge.client.settings.KeyModifier.NONE &&
            !mapping.keyModifier.isActive(KeyConflictContext.UNIVERSAL)
        ) {
            return false
        }
        return RightAltRegistry.isCompatibleWithScreen(mapping, effectiveScreen)
    }

    fun applyCombatGameplayMouseState(
        inputKey: InputConstants.Key,
        pressed: Boolean,
        incrementClick: Boolean
    ) {
        if (inputKey == InputConstants.UNKNOWN || inputKey.type != InputConstants.Type.MOUSE) return
        val activeRadial = getActiveOrOpeningRadialScreen()
        val effectiveScreen = if (activeRadial != null) {
            activeRadial.getParentScreenOrNull()
        } else {
            Minecraft.getInstance().screen
        }
        val mappings = getAllRegisteredMappingsForKey(inputKey)
        for (mapping in mappings) {
            val accessor = mapping as KeyMappingAccessor
            if (!pressed) {
                if (activeRadial?.isTriggeredByMapping(mapping) != true) {
                    accessor.`easykeybind$setIsDown`(false)
                }
                continue
            }
            if (!isMappingEligibleForMouseHold(mapping, effectiveScreen, activeRadial)) {
                continue
            }
            accessor.`easykeybind$setIsDown`(true)
            if (incrementClick) {
                accessor.`easykeybind$setClickCount`(accessor.`easykeybind$getClickCount`() + 1)
            }
        }
    }

    fun restoreHeldMouseButtons(
        buttons: Collection<Int>,
        allowWhenScreenOpen: Boolean = false
    ) {
        if (buttons.isEmpty()) return
        val mc = Minecraft.getInstance()
        if (!isWindowActiveAndFocused(mc)) return
        if (!allowWhenScreenOpen && mc.screen != null) return
        val window = mc.window?.window ?: 0L
        if (window == 0L) return

        val activeRadial = getActiveOrOpeningRadialScreen()
        val effectiveScreen = if (activeRadial != null) {
            activeRadial.getParentScreenOrNull()
        } else {
            mc.screen
        }

        for (button in buttons) {
            if (button < 0 || GLFW.glfwGetMouseButton(window, button) != GLFW.GLFW_PRESS) {
                postClosePreHeldMouseButtons.remove(button)
                continue
            }
            val inputKey = InputConstants.Type.MOUSE.getOrCreate(button)
            if (activeRadial?.isTriggeredByInputKey(inputKey) == true) continue
            if (activeRadial?.isUiConsumedMouseButton(button) == true) continue
            if (SimulatedKeyDispatcher.isManagedSessionInputKey(inputKey)) continue
            if (activeRadial == null && effectiveScreen == null) {
                val mhAccessor = mc.mouseHandler as? MouseHandlerAccessor
                if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                    mhAccessor?.`easykeybind$setLeftPressed`(true)
                } else if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                    mhAccessor?.`easykeybind$setRightPressed`(true)
                }
            }
            val mappings = getAllRegisteredMappingsForKey(inputKey)
            for (mapping in mappings) {
                if (!isMappingEligibleForMouseHold(mapping, effectiveScreen, activeRadial)) continue
                (mapping as KeyMappingAccessor).`easykeybind$setIsDown`(true)
            }
        }
    }

    fun isMovementMappingAllowedDuringRadial(
        mapping: KeyMapping,
        radial: RadialKeybindScreen? = getActiveOrOpeningRadialScreen()
    ): Boolean {
        if (mapping.isUnbound || !initialized) return false
        if (radial != null && radial.isTriggeredByMapping(mapping)) return false
        return configStore.isIgnored(mapping.name) &&
            configStore.getIgnoreTiming(mapping.name) == IgnoreExecutionTiming.ALWAYS_ON_PRESS
    }

    fun onClientTickPre() {
        val mc = Minecraft.getInstance()
        if (!isWindowActiveAndFocused(mc)) {
            onWindowFocusLostIfNeeded()
            return
        }
        wasWindowFocused = true
        syncSecondaryHeldKeysForRadialIfOpen()
        if (!pendingPostCloseMovementResync) return
        if (mc.screen != null) return
        pendingPostCloseMovementResync = false
        resyncMovementKeys()
        resyncSecondaryHeldKeysAfterClose()
        if (postClosePreHeldMouseButtons.isNotEmpty()) {
            restoreHeldMouseButtons(postClosePreHeldMouseButtons)
            postClosePreHeldMouseButtons.clear()
        }
    }

    fun isSecondaryRadialHoldMapping(mapping: KeyMapping): Boolean {
        if (mapping.isUnbound || !initialized || suppressingInterception) return false
        val radial = getActiveOrOpeningRadialScreen() ?: return false
        if (!radial.allowsSecondaryKeyPassThrough()) return false
        if (radial.isTriggeredByMapping(mapping)) return false
        val tracked = secondaryRadialHoldKeys[mapping.key] ?: return false
        if (tracked.none { it === mapping }) return false
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        return window != 0L && isWindowActiveAndFocused(mc) && isInputKeyPhysicallyDown(window, mapping.key)
    }

    fun hasActiveSecondaryRadialHoldKeys(radialScreen: RadialKeybindScreen): Boolean {
        if (!initialized || !radialScreen.allowsSecondaryKeyPassThrough()) return false
        if (secondaryRadialHoldKeys.isEmpty()) return false
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window == 0L || !isWindowActiveAndFocused(mc)) return false
        for (inputKey in secondaryRadialHoldKeys.keys) {
            if (isInputKeyPhysicallyDown(window, inputKey)) return true
        }
        return false
    }

    fun syncSecondaryHeldKeysForRadialIfOpen() {
        val radial = getActiveOrOpeningRadialScreen() ?: return
        syncSecondaryHeldKeysForRadial(radial, discoverPreHeld = false)
    }

    fun resyncSecondaryHeldKeysIfRadialOpen() {
        val radial = getActiveOrOpeningRadialScreen() ?: return
        if (!radial.allowsSecondaryKeyPassThrough()) return
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window == 0L || !isWindowActiveAndFocused(mc)) return
        for ((inputKey, mappings) in secondaryRadialHoldKeys) {
            if (radial.isTriggeredByInputKey(inputKey)) continue
            if (!isInputKeyPhysicallyDown(window, inputKey)) continue
            for (mapping in mappings) {
                if (SimulatedKeyDispatcher.isSuppressedConflicting(mapping)) continue
                (mapping as KeyMappingAccessor).`easykeybind$setIsDown`(true)
            }
        }
    }

    fun syncSecondaryHeldKeysForRadial(
        radialScreen: RadialKeybindScreen,
        discoverPreHeld: Boolean = false
    ) {
        if (!initialized) return
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window == 0L || !isWindowActiveAndFocused(mc) || !radialScreen.allowsSecondaryKeyPassThrough()) {
            secondaryRadialHoldKeys.clear()
            secondaryRadialScanCodes.clear()
            return
        }

        // Strict Radial Secondary Key Filter:
        // Never hold or auto-fire normal (non-ignored) secondary bindings while RadialKeybindScreen is open.
        // Only bindings explicitly configured as Ignore in Radial + ALWAYS_ON_PRESS may run.
        secondaryRadialHoldKeys.clear()
        secondaryRadialScanCodes.clear()

        if (!discoverPreHeld) return

        val candidates = LinkedHashSet<InputConstants.Key>()
        candidates.addAll(heldInputKeys)
        for (mapping in mc.options.keyMappings) {
            val key = mapping.key
            if (key == InputConstants.UNKNOWN) continue
            if (key.type == InputConstants.Type.MOUSE && key.value < 3) continue
            candidates.add(key)
        }

        for (inputKey in candidates) {
            if (inputKey == InputConstants.UNKNOWN) continue
            if (inputKey.type == InputConstants.Type.MOUSE && inputKey.value < 3) continue
            if (inputKey.type == InputConstants.Type.KEYSYM && inputKey.value == GLFW.GLFW_KEY_ESCAPE) continue
            if (inputKey.type == InputConstants.Type.KEYSYM &&
                inputKey.value == GLFW.GLFW_KEY_LEFT_CONTROL &&
                shouldSuppressLeftControlKeyEvent(window)
            ) {
                continue
            }
            if (radialScreen.isTriggeredByInputKey(inputKey)) continue
            if (!isInputKeyPhysicallyDown(window, inputKey)) continue

            val keyCode = bridge.toKeyCode(inputKey)
            if (keyCode.isUnknown) continue
            val parentScreen = radialScreen.getParentScreenOrNull()
            val snapshots = bridge.snapshotBindingsForKey(inputKey, parentScreen)
            if (snapshots.isEmpty()) continue
            val activeMods = bridge.getActiveModifiersForKey(inputKey)
            val activeCustomMods = RightAltRegistry.getActiveCustomModifiersForKey(inputKey)
            val decision = ConflictDetector.evaluateRadialSecondaryIgnoredBindings(
                pressedKey = keyCode,
                activeModifiers = activeMods,
                allBindings = snapshots,
                isScreenOpen = parentScreen != null,
                activeCustomModifiers = activeCustomMods
            )
            val alwaysOnPress = decision.alwaysOnPressBindings.filter { snap ->
                bridge.findKeyMapping(snap.id)?.let { SimulatedKeyDispatcher.isActiveIgnoredMapping(it) } != true
            }
            if (alwaysOnPress.isEmpty()) continue
            val scanCode = when (inputKey.type) {
                InputConstants.Type.KEYSYM -> GLFW.glfwGetKeyScancode(inputKey.value).coerceAtLeast(0)
                InputConstants.Type.SCANCODE -> inputKey.value
                InputConstants.Type.MOUSE -> 0
            }
            val previousHoldKey = activeBackgroundSourceHoldKey
            activeBackgroundSourceHoldKey = keyCode
            try {
                dispatchIgnoredGroup(
                    bindings = alwaysOnPress,
                    physicalKey = keyCode,
                    scanCode = scanCode,
                    modifiers = 0,
                    parentScreen = parentScreen,
                    allowHold = true,
                    maskOpenRadialAsNull = (parentScreen == null)
                )
            } finally {
                activeBackgroundSourceHoldKey = previousHoldKey
            }
        }
    }

    fun resyncSecondaryHeldKeysAfterClose(excludedKeys: Collection<KeyCode> = emptyList()) {
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        val keysToCheck = LinkedHashSet<InputConstants.Key>()
        keysToCheck.addAll(secondaryRadialHoldKeys.keys)
        keysToCheck.addAll(postCloseSecondaryHeldKeys)
        secondaryRadialHoldKeys.clear()
        secondaryRadialScanCodes.clear()
        postCloseSecondaryHeldKeys.clear()
        if (window == 0L || !isWindowActiveAndFocused(mc) || keysToCheck.isEmpty()) return

        val excludedInputKeys = HashSet<InputConstants.Key>(excludedKeys.size)
        for (k in excludedKeys) {
            if (!k.isUnknown) {
                val ik = bridge.toInputKey(k)
                if (ik != InputConstants.UNKNOWN) excludedInputKeys.add(ik)
            }
        }

        val currentScreen = mc.screen
        for (inputKey in keysToCheck) {
            if (inputKey in excludedInputKeys) continue
            if (isPendingSoloReleaseKey(inputKey)) continue
            if (!isInputKeyPhysicallyDown(window, inputKey)) continue
            postCloseSecondaryHeldKeys.add(inputKey)
            for (mapping in getAllRegisteredMappingsForKey(inputKey)) {
                if (mapping.isUnbound || mapping === EasyKeybind.OPEN_MANAGER_KEY) continue
                if (SimulatedKeyDispatcher.isSuppressedConflicting(mapping)) continue
                if (isMappingSuppressedUntilPhysicalRelease(mapping)) continue
                if (configStore.isIgnored(mapping.name) && !isAllowedMovementInputKey(inputKey)) continue
                if (!RightAltRegistry.isModifierAndChordSatisfied(mapping)) continue
                if (RightAltRegistry.isSuppressedByActiveChordOrRightSide(mapping)) continue
                if (mapping.keyModifier != net.neoforged.neoforge.client.settings.KeyModifier.NONE &&
                    !mapping.keyModifier.isActive(KeyConflictContext.UNIVERSAL)
                ) {
                    continue
                }
                if (!RightAltRegistry.isCompatibleWithScreen(mapping, currentScreen)) continue
                (mapping as KeyMappingAccessor).`easykeybind$setIsDown`(true)
            }
        }
    }

    private fun collectEligibleSecondaryMappingsForKey(
        inputKey: InputConstants.Key,
        radialScreen: RadialKeybindScreen
    ): List<KeyMapping> {
        // Strict Radial Secondary Key Filter: normal/non-ignored secondary mappings are never triggered while radial is open.
        return emptyList()
    }

    fun isRadialSecondaryHoldKey(
        window: Long,
        radialScreen: RadialKeybindScreen,
        glfwKey: Int,
        scanCode: Int
    ): Boolean {
        if (!initialized) return false
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        if (glfwKey == GLFW.GLFW_KEY_ESCAPE || radialScreen.isModalTextInputActive()) return false
        if (radialScreen.isTriggeredByKey(glfwKey, scanCode)) return false
        if (!radialScreen.allowsSecondaryKeyPassThrough()) return false
        val inputKey = resolveKeyboardInputKey(glfwKey, scanCode)
        if (inputKey == InputConstants.UNKNOWN) return false
        return secondaryRadialHoldKeys.containsKey(inputKey) ||
            SimulatedKeyDispatcher.isActiveIgnoredHoldKey(inputKey)
    }

    private fun handleRadialSecondaryIgnoredInput(
        inputKey: InputConstants.Key,
        radialScreen: RadialKeybindScreen,
        scanCode: Int,
        modifiers: Int
    ): Boolean {
        if (!initialized || inputKey == InputConstants.UNKNOWN) return false
        val keyCode = bridge.toKeyCode(inputKey)
        if (keyCode.isUnknown) return false
        val parentScreen = radialScreen.getParentScreenOrNull()
        val snapshots = bridge.snapshotBindingsForKey(inputKey, parentScreen)
        if (snapshots.isEmpty()) return false

        val activeMods = bridge.getActiveModifiersForKey(inputKey)
        val activeCustomMods = RightAltRegistry.getActiveCustomModifiersForKey(inputKey)
        val decision = ConflictDetector.evaluateRadialSecondaryIgnoredBindings(
            pressedKey = keyCode,
            activeModifiers = activeMods,
            allBindings = snapshots,
            isScreenOpen = parentScreen != null,
            activeCustomModifiers = activeCustomMods
        )

        var handled = false
        if (decision.alwaysOnPressBindings.isNotEmpty()) {
            val previousHoldKey = activeBackgroundSourceHoldKey
            activeBackgroundSourceHoldKey = keyCode
            try {
                dispatchIgnoredGroup(
                    bindings = decision.alwaysOnPressBindings,
                    physicalKey = keyCode,
                    scanCode = scanCode,
                    modifiers = modifiers,
                    parentScreen = parentScreen,
                    allowHold = true,
                    maskOpenRadialAsNull = (parentScreen == null)
                )
            } finally {
                activeBackgroundSourceHoldKey = previousHoldKey
            }
            handled = true
        }
        if (decision.onCloseBindings.isNotEmpty()) {
            radialScreen.enqueuePendingOnCloseIgnoredActions(
                bindings = decision.onCloseBindings,
                physicalKey = keyCode,
                scanCode = scanCode,
                modifiers = modifiers
            )
            handled = true
        }
        return handled
    }

    private fun dispatchAlwaysOnPressIgnoredForKey(
        inputKey: InputConstants.Key,
        activeModifier: KeyModifierType,
        activeCustomModifier: KeyCode?,
        parentScreen: Screen?,
        scanCode: Int,
        modifiers: Int,
        maskOpenRadialAsNull: Boolean,
        allowHold: Boolean = true,
        skipAlreadyActive: Boolean = false
    ): Boolean {
        if (!initialized || inputKey == InputConstants.UNKNOWN) return false
        val keyCode = bridge.toKeyCode(inputKey)
        if (keyCode.isUnknown) return false
        val snapshots = bridge.snapshotBindingsForKey(inputKey, parentScreen)
        val eligibleIgnored = ConflictDetector.collectEligibleIgnoredBindings(
            pressedKey = keyCode,
            activeModifier = activeModifier,
            allBindings = snapshots,
            isScreenOpen = parentScreen != null,
            activeCustomModifier = activeCustomModifier
        )
        val alwaysOnPress = eligibleIgnored.filter { snap ->
            snap.ignoreTiming == IgnoreExecutionTiming.ALWAYS_ON_PRESS &&
                (!skipAlreadyActive || bridge.findKeyMapping(snap.id)?.let { SimulatedKeyDispatcher.isActiveIgnoredMapping(it) } != true)
        }
        if (alwaysOnPress.isEmpty()) return false
        val previousHoldKey = activeBackgroundSourceHoldKey
        activeBackgroundSourceHoldKey = keyCode
        try {
            dispatchIgnoredGroup(
                bindings = alwaysOnPress,
                physicalKey = keyCode,
                scanCode = scanCode,
                modifiers = modifiers,
                parentScreen = parentScreen,
                allowHold = allowHold,
                maskOpenRadialAsNull = maskOpenRadialAsNull
            )
        } finally {
            activeBackgroundSourceHoldKey = previousHoldKey
        }
        return true
    }

    fun handleRadialSameKeyRetriggerWithAlwaysOnPress(
        window: Long,
        radialScreen: RadialKeybindScreen,
        glfwKey: Int,
        scanCode: Int,
        modifiers: Int
    ): Boolean {
        if (!initialized) return radialScreen.tryHandleSameKeyRetrigger()
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return radialScreen.tryHandleSameKeyRetrigger()

        val parentScreen = radialScreen.getParentScreenOrNull()
        val triggerKeyCode = radialScreen.getTriggerKeyCode()
        val triggerInputKey = if (triggerKeyCode.isUnknown) {
            resolveKeyboardInputKey(glfwKey, scanCode)
        } else {
            bridge.toInputKey(triggerKeyCode)
        }
        val activeMod = radialScreen.getConflictedModifier()
        val activeCustomMod = radialScreen.getConflictedCustomModifier()
        val wasEditMode = radialScreen.isInLayoutEditMode()

        val handledSlice = radialScreen.tryHandleSameKeyRetrigger()
        val triggeredCenter = radialScreen.consumeRetriggerTriggeredCenter()
        if (!wasEditMode && !triggeredCenter && triggerInputKey != InputConstants.UNKNOWN) {
            val currentScreen = mc.screen
            if (currentScreen === parentScreen || currentScreen === radialScreen) {
                dispatchAlwaysOnPressIgnoredForKey(
                    inputKey = triggerInputKey,
                    activeModifier = activeMod,
                    activeCustomModifier = activeCustomMod,
                    parentScreen = parentScreen,
                    scanCode = scanCode,
                    modifiers = modifiers,
                    maskOpenRadialAsNull = (currentScreen === radialScreen && parentScreen == null),
                    allowHold = true
                )
            }
        }
        return handledSlice
    }

    fun handleRadialSameMouseRetriggerWithAlwaysOnPress(
        window: Long,
        radialScreen: RadialKeybindScreen,
        button: Int,
        modifiers: Int
    ): Boolean {
        if (!initialized) return radialScreen.tryHandleSameKeyRetrigger()
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return radialScreen.tryHandleSameKeyRetrigger()

        val parentScreen = radialScreen.getParentScreenOrNull()
        val triggerKeyCode = radialScreen.getTriggerKeyCode()
        val triggerInputKey = if (triggerKeyCode.isUnknown) {
            InputConstants.Type.MOUSE.getOrCreate(button)
        } else {
            bridge.toInputKey(triggerKeyCode)
        }
        val activeMod = radialScreen.getConflictedModifier()
        val activeCustomMod = radialScreen.getConflictedCustomModifier()
        val wasEditMode = radialScreen.isInLayoutEditMode()

        val handledSlice = radialScreen.tryHandleSameKeyRetrigger()
        val triggeredCenter = radialScreen.consumeRetriggerTriggeredCenter()
        if (!wasEditMode && !triggeredCenter && triggerInputKey != InputConstants.UNKNOWN) {
            val currentScreen = mc.screen
            if (currentScreen === parentScreen || currentScreen === radialScreen) {
                dispatchAlwaysOnPressIgnoredForKey(
                    inputKey = triggerInputKey,
                    activeModifier = activeMod,
                    activeCustomModifier = activeCustomMod,
                    parentScreen = parentScreen,
                    scanCode = 0,
                    modifiers = modifiers,
                    maskOpenRadialAsNull = (currentScreen === radialScreen && parentScreen == null),
                    allowHold = true
                )
            }
        }
        return handledSlice
    }

    fun tryHandleRadialSecondaryKeyPress(
        window: Long,
        radialScreen: RadialKeybindScreen,
        glfwKey: Int,
        scanCode: Int,
        modifiers: Int
    ): Boolean {
        if (!initialized || suppressingInterception) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L || !isWindowActiveAndFocused(mc) || mc.overlay != null) return false
        if (isSystemOrSuperKeyEvent(window, glfwKey, GLFW.GLFW_PRESS, modifiers)) return false
        if (glfwKey == GLFW.GLFW_KEY_ESCAPE || (glfwKey == GLFW.GLFW_KEY_UNKNOWN && scanCode <= 0)) return false
        if (radialScreen.isModalTextInputActive() || !radialScreen.allowsSecondaryKeyPassThrough()) return false
        if (radialScreen.isTriggeredByKey(glfwKey, scanCode)) return false
        if (glfwKey == GLFW.GLFW_KEY_LEFT_CONTROL && shouldSuppressLeftControlKeyEvent(window)) {
            return true
        }

        val inputKey = resolveKeyboardInputKey(glfwKey, scanCode)
        if (inputKey == InputConstants.UNKNOWN || isSystemSuperOrPrintScreenInputKey(inputKey)) return false
        return handleRadialSecondaryIgnoredInput(
            inputKey = inputKey,
            radialScreen = radialScreen,
            scanCode = scanCode,
            modifiers = modifiers
        )
    }

    fun onRadialSecondaryKeyReleased(
        window: Long,
        radialScreen: RadialKeybindScreen,
        glfwKey: Int,
        scanCode: Int,
        modifiers: Int
    ): Boolean {
        if (!initialized) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        if (glfwKey == GLFW.GLFW_KEY_ESCAPE || radialScreen.isModalTextInputActive()) return false
        if (radialScreen.isTriggeredByKey(glfwKey, scanCode)) return false

        val inputKey = resolveKeyboardInputKey(glfwKey, scanCode)
        if (inputKey == InputConstants.UNKNOWN) return false
        val tracked = secondaryRadialHoldKeys.remove(inputKey)
        secondaryRadialScanCodes.remove(inputKey)
        if (tracked == null && !isAllowedMovementInputKey(inputKey)) {
            return false
        }

        val mappingsToClear = tracked ?: getAllRegisteredMappingsForKey(inputKey)
        for (mapping in mappingsToClear) {
            if (!SimulatedKeyDispatcher.isActiveIgnoredMapping(mapping)) {
                val accessor = mapping as KeyMappingAccessor
                accessor.`easykeybind$setIsDown`(false)
                accessor.`easykeybind$setClickCount`(0)
            }
        }
        return true
    }

    fun tryHandleRadialSecondaryMousePress(
        window: Long,
        radialScreen: RadialKeybindScreen,
        button: Int,
        modifiers: Int
    ): Boolean {
        if (!initialized || suppressingInterception || button < 2) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L || !isWindowActiveAndFocused(mc) || mc.overlay != null) return false
        if ((modifiers and GLFW.GLFW_MOD_SUPER) != 0 || isAnySuperKeyPhysicallyDown(mcWindow)) return false
        if (radialScreen.isModalTextInputActive() || !radialScreen.allowsSecondaryKeyPassThrough()) return false
        if (radialScreen.isTriggeredByMouseButton(button)) return false

        val inputKey = InputConstants.Type.MOUSE.getOrCreate(button)
        return handleRadialSecondaryIgnoredInput(
            inputKey = inputKey,
            radialScreen = radialScreen,
            scanCode = 0,
            modifiers = modifiers
        )
    }

    fun onRadialSecondaryMouseReleased(
        window: Long,
        radialScreen: RadialKeybindScreen,
        button: Int,
        modifiers: Int
    ): Boolean {
        if (!initialized || button < 2) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        if (radialScreen.isTriggeredByMouseButton(button)) return false

        val inputKey = InputConstants.Type.MOUSE.getOrCreate(button)
        val tracked = secondaryRadialHoldKeys.remove(inputKey) ?: return false
        for (mapping in tracked) {
            if (!SimulatedKeyDispatcher.isActiveIgnoredMapping(mapping)) {
                val accessor = mapping as KeyMappingAccessor
                accessor.`easykeybind$setIsDown`(false)
                accessor.`easykeybind$setClickCount`(0)
            }
        }
        return true
    }

    fun resyncMovementKeys() {
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: return
        if (window == 0L || !isWindowActiveAndFocused(mc)) return

        val activeRadial = getActiveOrOpeningRadialScreen()
        val options = mc.options
        val movementMappings = arrayOf(
            options.keyUp,
            options.keyDown,
            options.keyLeft,
            options.keyRight,
            options.keyJump,
            options.keyShift,
            options.keySprint
        )

        for (mapping in movementMappings) {
            if (mapping.isUnbound) continue
            if (activeRadial != null && !isMovementMappingAllowedDuringRadial(mapping, activeRadial)) continue
            if (isPendingSoloReleaseKey(mapping.key)) continue
            if (SimulatedKeyDispatcher.isSuppressedConflicting(mapping)) continue
            if (isMappingSuppressedUntilPhysicalRelease(mapping)) continue
            if (!RightAltRegistry.isModifierAndChordSatisfied(mapping)) continue

            val key = mapping.key
            val physicallyDown = when (key.type) {
                InputConstants.Type.KEYSYM -> {
                    if (key.value == GLFW.GLFW_KEY_LEFT_CONTROL && isSyntheticLeftCtrlActive()) {
                        false
                    } else {
                        InputConstants.isKeyDown(window, key.value)
                    }
                }
                InputConstants.Type.MOUSE -> GLFW.glfwGetMouseButton(window, key.value) == GLFW.GLFW_PRESS
                InputConstants.Type.SCANCODE -> isScancodePhysicallyDown(window, key.value)
            }

            if (physicallyDown) {
                (mapping as KeyMappingAccessor).`easykeybind$setIsDown`(true)
            }
        }
    }

    fun clearKeyMappingDownState(inputKey: InputConstants.Key) {
        if (inputKey == InputConstants.UNKNOWN) return
        val mappings = getAllRegisteredMappingsForKey(inputKey)
        if (mappings.isEmpty()) return
        for (mapping in mappings) {
            if (SimulatedKeyDispatcher.isActiveIgnoredMapping(mapping)) continue
            if (!SimulatedKeyDispatcher.isForcedDown(mapping)) {
                SimulatedKeyDispatcher.resetMappingDownState(mapping)
            } else {
                val accessor = mapping as KeyMappingAccessor
                accessor.`easykeybind$setIsDown`(false)
                accessor.`easykeybind$setClickCount`(0)
            }
        }
    }

    fun clearNonTargetMappingsForKey(inputKey: InputConstants.Key, targetMapping: KeyMapping) {
        clearNonTargetMappingsForKey(inputKey, listOf(targetMapping))
    }

    fun clearNonTargetMappingsForKey(inputKey: InputConstants.Key, targetMappings: Collection<KeyMapping>) {
        if (inputKey == InputConstants.UNKNOWN) return
        val mappings = getAllRegisteredMappingsForKey(inputKey)
        if (mappings.isEmpty()) return
        for (mapping in mappings) {
            if (targetMappings.any { it === mapping }) continue
            if (SimulatedKeyDispatcher.isActiveIgnoredMapping(mapping)) continue
            if (!SimulatedKeyDispatcher.isForcedDown(mapping)) {
                SimulatedKeyDispatcher.resetMappingDownState(mapping)
            } else {
                val accessor = mapping as KeyMappingAccessor
                accessor.`easykeybind$setIsDown`(false)
                accessor.`easykeybind$setClickCount`(0)
            }
        }
    }

    fun forceClearBindingsForKey(inputKey: InputConstants.Key) {
        SimulatedKeyDispatcher.clearAll()
        clearKeyMappingDownState(inputKey)
    }

    fun isPendingSoloReleaseKey(inputKey: InputConstants.Key): Boolean {
        val pending = pendingSoloRelease ?: return false
        return inputKey != InputConstants.UNKNOWN && pending.modifierKey == inputKey
    }

    fun isPendingSoloHoldMapping(mapping: KeyMapping): Boolean {
        val pending = pendingSoloRelease ?: return false
        if (pending.chordTriggeredWhileHeld) return false
        val solo = pending.soloMapping ?: return false
        if (solo !== mapping) return false
        if (mapping === EasyKeybind.OPEN_MANAGER_KEY || mapping.isUnbound) return false
        if (!initialized || suppressingInterception) return false

        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        if (window == 0L || !isWindowActiveAndFocused(mc) || mc.overlay != null) {
            pendingSoloRelease = null
            clearKeyMappingDownState(pending.modifierKey)
            return false
        }
        if (!isInputKeyPhysicallyDown(window, pending.modifierKey)) {
            pendingSoloRelease = null
            clearKeyMappingDownState(pending.modifierKey)
            return false
        }
        if (getActiveOrOpeningRadialScreen() != null) return false
        val screenMatches = if (pending.isScreenOpen) {
            mc.screen === pending.targetScreen
        } else {
            mc.screen == null
        }
        if (!screenMatches) return false
        if (SimulatedKeyDispatcher.isSuppressedConflicting(mapping)) return false
        if (!RightAltRegistry.isModifierAndChordSatisfied(mapping)) return false
        if (RightAltRegistry.isSuppressedByActiveChordOrRightSide(mapping)) return false
        if (mapping.keyModifier != net.neoforged.neoforge.client.settings.KeyModifier.NONE &&
            !mapping.keyModifier.isActive(KeyConflictContext.UNIVERSAL)
        ) {
            return false
        }
        return RightAltRegistry.isCompatibleWithScreen(mapping, pending.targetScreen)
    }

    fun restorePendingSoloHoldIfAny() {
        val pending = pendingSoloRelease ?: return
        val solo = pending.soloMapping ?: return
        if (isPendingSoloHoldMapping(solo)) {
            (solo as KeyMappingAccessor).`easykeybind$setIsDown`(true)
        }
    }

    fun shouldSuppressPendingSoloRepeat(window: Long, glfwKey: Int, scanCode: Int): Boolean {
        val pending = pendingSoloRelease ?: return false
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        if (pending.modifierKey.type == InputConstants.Type.MOUSE) return false
        val repeated = resolveKeyboardInputKey(glfwKey, scanCode)
        return repeated != InputConstants.UNKNOWN && repeated == pending.modifierKey
    }

    fun tryHandlePendingSoloRelease(window: Long, glfwKey: Int, scanCode: Int, modifiers: Int): Boolean {
        val pending = pendingSoloRelease ?: return false
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        if (pending.modifierKey.type == InputConstants.Type.MOUSE) return false
        val released = resolveKeyboardInputKey(glfwKey, scanCode)
        if (released == InputConstants.UNKNOWN || released != pending.modifierKey) return false

        pendingSoloRelease = null
        clearKeyMappingDownState(released)
        if (pending.chordTriggeredWhileHeld) {
            return true
        }
        executeDeferredSoloRelease(pending, modifiers)
        return true
    }

    fun tryHandlePendingSoloMouseRelease(window: Long, button: Int, modifiers: Int): Boolean {
        val pending = pendingSoloRelease ?: return false
        val mcWindow = Minecraft.getInstance().window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L) return false
        if (pending.modifierKey.type != InputConstants.Type.MOUSE || pending.modifierKey.value != button) {
            return false
        }

        pendingSoloRelease = null
        clearKeyMappingDownState(pending.modifierKey)
        if (pending.chordTriggeredWhileHeld) {
            return true
        }
        executeDeferredSoloRelease(pending, modifiers)
        return true
    }

    private fun executeDeferredSoloRelease(pending: PendingSoloReleaseState, releaseModifiers: Int) {
        if (!initialized || suppressingInterception) return
        val soloMappingId = pending.soloMappingId ?: return
        val mc = Minecraft.getInstance()
        if (!isWindowActiveAndFocused(mc) || mc.overlay != null) return

        if (pending.isScreenOpen) {
            val targetScreen = pending.targetScreen ?: return
            if (mc.screen !== targetScreen) return
            bridge.triggerScreenBinding(
                keyId = soloMappingId,
                conflictingKeyIds = pending.siblingIds,
                parentScreen = targetScreen,
                physicalKey = pending.modifierKeyCode,
                scanCode = pending.scanCode,
                modifiers = releaseModifiers
            )
        } else {
            if (mc.screen != null) return
            if (soloMappingId == KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID) {
                SimulatedKeyDispatcher.clearAll()
                mc.setScreen(VisualKeybindManagerScreen(bridge))
                return
            }
            bridge.triggerSingleBinding(
                keyId = soloMappingId,
                conflictingKeyIds = pending.siblingIds,
                physicalKey = pending.modifierKeyCode,
                activeModifier = KeyModifierType.NONE,
                activeCustomModifier = null,
                scanCode = pending.scanCode,
                modifiers = releaseModifiers,
                recordGrace = false
            )
        }
    }

    /**
     * Force-Inspect Any Key is triggered by holding [OPEN_MANAGER_KEY] + pressing target key K.
     */
    fun tryHandleModShortcutForceOpen(window: Long, glfwKey: Int, scanCode: Int, modifiers: Int): Boolean {
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L || !isWindowActiveAndFocused(mc)) return false
        if (isSystemOrSuperKeyEvent(window, glfwKey, GLFW.GLFW_PRESS, modifiers)) return false
        if (!isForceInspectComboHeld(mcWindow)) return false
        if (mc.overlay != null) return false
        if ((glfwKey == GLFW.GLFW_KEY_UNKNOWN && scanCode <= 0) ||
            glfwKey == GLFW.GLFW_KEY_ESCAPE ||
            (glfwKey != GLFW.GLFW_KEY_UNKNOWN && QuickBindPlanner.isOsReservedShortcut(glfwKey, KeyModifierType.NONE))
        ) {
            return false
        }
        if (matchesShortcutKeyboard(EasyKeybind.OPEN_MANAGER_KEY, glfwKey, scanCode)) {
            return false
        }

        val currentScreen = mc.screen
        if (!isInWorldGameplayContext(mc, currentScreen) || !bridge.screenAllowsExecution(currentScreen)) return false

        val inputKey = resolveKeyboardInputKey(glfwKey, scanCode)
        if (inputKey == InputConstants.UNKNOWN || isSystemSuperOrPrintScreenInputKey(inputKey)) return false
        if (isRadialSuppressedUntilRelease(inputKey)) {
            markInputKeyCooldownAndSuppressRepeat(inputKey, suppressRepeat = true, applyCooldown = false, window = window)
            clearKeyMappingDownState(inputKey)
            return true
        }
        val keyCode = bridge.toKeyCode(inputKey)
        if (keyCode.isUnknown) return false

        pendingSoloRelease?.let { pending ->
            if (pending.modifierKey == EasyKeybind.OPEN_MANAGER_KEY.key ||
                pending.modifierKey.value == GLFW.GLFW_KEY_RIGHT_ALT
            ) {
                pending.chordTriggeredWhileHeld = true
            }
        }
        modShortcutTapPending = false
        val allMatching = bridge.snapshotBindingsForKey(inputKey, currentScreen)
        val parentScreen = currentScreen?.takeUnless { it is RadialKeybindScreen }

        SimulatedKeyDispatcher.capturePreOpenIgnoredHolds(
            excludeTriggerKey = inputKey,
            parentScreen = parentScreen
        )
        forceClearBindingsForKey(inputKey)
        forceClearBindingsForKey(EasyKeybind.OPEN_MANAGER_KEY.key)
        openRadialScreen(
            mc = mc,
            radialScreen = RadialKeybindScreen(
                conflictResult = ConflictDetectionResult(
                    pressedKey = keyCode,
                    activeModifier = KeyModifierType.NONE,
                    conflictingBindings = allMatching
                ),
                bridge = bridge,
                parentScreen = parentScreen,
                pressedScanCode = scanCode,
                pressedModifiers = modifiers,
                isDefaultLookupMode = false,
                isForcedInspectMode = true
            ),
            parentScreen = parentScreen
        )
        return true
    }

    fun tryHandleModShortcutMouseForceOpen(window: Long, button: Int, modifiers: Int): Boolean {
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L || !isWindowActiveAndFocused(mc)) return false
        if ((modifiers and GLFW.GLFW_MOD_SUPER) != 0 || isAnySuperKeyPhysicallyDown(mcWindow)) return false
        if (!isForceInspectComboHeld(mcWindow)) return false
        if (!isInWorldGameplayContext(mc, mc.screen) || mc.screen != null || mc.overlay != null) return false
        if (button < 0) return false
        if (matchesShortcutMouse(EasyKeybind.OPEN_MANAGER_KEY, button)) {
            return false
        }

        val inputKey = InputConstants.Type.MOUSE.getOrCreate(button)
        if (isRadialSuppressedUntilRelease(inputKey)) {
            markInputKeyCooldownAndSuppressRepeat(inputKey, suppressRepeat = true, applyCooldown = false, window = window)
            clearKeyMappingDownState(inputKey)
            return true
        }
        val keyCode = bridge.toKeyCode(inputKey)
        if (keyCode.isUnknown) return false

        pendingSoloRelease?.let { pending ->
            if (pending.modifierKey == EasyKeybind.OPEN_MANAGER_KEY.key ||
                pending.modifierKey.value == GLFW.GLFW_KEY_RIGHT_ALT
            ) {
                pending.chordTriggeredWhileHeld = true
            }
        }
        modShortcutTapPending = false
        val allMatching = bridge.snapshotBindingsForKey(inputKey, null)

        SimulatedKeyDispatcher.capturePreOpenIgnoredHolds(
            excludeTriggerKey = inputKey,
            parentScreen = null
        )
        forceClearBindingsForKey(inputKey)
        forceClearBindingsForKey(EasyKeybind.OPEN_MANAGER_KEY.key)
        openRadialScreen(
            mc = mc,
            radialScreen = RadialKeybindScreen(
                conflictResult = ConflictDetectionResult(
                    pressedKey = keyCode,
                    activeModifier = KeyModifierType.NONE,
                    conflictingBindings = allMatching
                ),
                bridge = bridge,
                parentScreen = null,
                pressedScanCode = 0,
                pressedModifiers = modifiers,
                isDefaultLookupMode = false,
                isForcedInspectMode = true
            ),
            parentScreen = null
        )
        return true
    }

    /**
     * Called at KeyboardHandler.keyPress @At("HEAD") before hardcoded checks
     * like keyScreenshot, keyFullscreen, debug keys, screen.keyPressed, or KeyMapping.click.
     */
    fun tryHandleKeyPressHead(window: Long, glfwKey: Int, scanCode: Int, modifiers: Int): Boolean {
        if (!initialized || suppressingInterception) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L || !isWindowActiveAndFocused(mc)) return false
        if (isSystemOrSuperKeyEvent(window, glfwKey, GLFW.GLFW_PRESS, modifiers)) return false
        if (mc.overlay != null) return false
        if (glfwKey == GLFW.GLFW_KEY_ESCAPE || (glfwKey == GLFW.GLFW_KEY_UNKNOWN && scanCode <= 0)) return false
        if (glfwKey != GLFW.GLFW_KEY_F3 && InputConstants.isKeyDown(mcWindow, GLFW.GLFW_KEY_F3)) {
            return false
        }

        val currentScreen = mc.screen
        if (!isInWorldGameplayContext(mc, currentScreen) || !bridge.screenAllowsExecution(currentScreen)) return false

        val inputKey = resolveKeyboardInputKey(glfwKey, scanCode)
        if (inputKey == InputConstants.UNKNOWN || isSystemSuperOrPrintScreenInputKey(inputKey)) return false
        return detectAndOpenRadial(
            inputKey = inputKey,
            previousScreen = currentScreen,
            pressedScanCode = scanCode,
            pressedModifiers = modifiers,
            window = window,
            glfwKey = glfwKey
        )
    }

    fun tryHandleMouseButtonHead(window: Long, button: Int, modifiers: Int): Boolean {
        if (!initialized || suppressingInterception) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L || !isWindowActiveAndFocused(mc)) return false
        if ((modifiers and GLFW.GLFW_MOD_SUPER) != 0 || isAnySuperKeyPhysicallyDown(mcWindow)) return false
        if (mc.overlay != null) return false
        val currentScreen = mc.screen
        if (!isInWorldGameplayContext(mc, currentScreen)) return false
        if (currentScreen != null && (button < 3 || !bridge.screenAllowsExecution(currentScreen))) {
            return false
        }

        val inputKey = InputConstants.Type.MOUSE.getOrCreate(button)
        return detectAndOpenRadial(
            inputKey = inputKey,
            previousScreen = currentScreen,
            pressedScanCode = 0,
            pressedModifiers = modifiers,
            window = window,
            glfwKey = GLFW.GLFW_KEY_UNKNOWN,
            mouseButton = button
        )
    }

    fun beginDeferredScreenKeyPress(screen: Screen, glfwKey: Int, scanCode: Int, modifiers: Int) {
        deferredScreenKeyPress = DeferredScreenKeyPress(screen, glfwKey, scanCode, modifiers)
    }

    fun finishDeferredScreenKeyPress(glfwKey: Int, scanCode: Int) {
        val pending = deferredScreenKeyPress ?: return
        if (pending.keyCode == glfwKey && pending.scanCode == scanCode) {
            deferredScreenKeyPress = null
            // ScreenEvent.KeyPressed.Pre or Screen.keyPressed consumed the key before Post ran
            cancelModShortcutTap()
        }
    }

    fun tryHandleDeferredScreenKeyPressedPost(
        screen: Screen,
        glfwKey: Int,
        scanCode: Int,
        modifiers: Int = 0
    ): Boolean {
        val pending = deferredScreenKeyPress ?: return false
        if (pending.screen !== screen || pending.keyCode != glfwKey || pending.scanCode != scanCode) {
            return false
        }
        deferredScreenKeyPress = null

        if (!initialized || suppressingInterception) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (mcWindow == 0L || !isWindowActiveAndFocused(mc)) return false
        if (TextInputFocusDetector.isTextInputFocused(screen)) {
            cancelModShortcutTap()
            return false
        }
        if (tryHandleModShortcutForceOpen(mcWindow, glfwKey, scanCode, modifiers)) {
            return true
        }
        cancelModShortcutTap()
        if (tryHandleKeyPressHead(mcWindow, glfwKey, scanCode, modifiers)) {
            return true
        }
        trackModShortcutKeyPressIfMatched(mcWindow, glfwKey, scanCode)
        return false
    }

    fun tryHandleScreenKeyPressedPre(screen: Screen, glfwKey: Int, scanCode: Int, modifiers: Int = 0): Boolean {
        if (!initialized || suppressingInterception) return false
        if (glfwKey == GLFW.GLFW_KEY_ESCAPE || (glfwKey == GLFW.GLFW_KEY_UNKNOWN && scanCode <= 0)) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (mcWindow == 0L || !isWindowActiveAndFocused(mc)) return false
        if (isSystemOrSuperKeyEvent(mcWindow, glfwKey, GLFW.GLFW_PRESS, modifiers)) return false
        if (glfwKey != GLFW.GLFW_KEY_F3 && InputConstants.isKeyDown(mcWindow, GLFW.GLFW_KEY_F3)) {
            return false
        }
        if (!isInWorldGameplayContext(mc, screen) || !bridge.screenAllowsExecution(screen)) return false

        val inputKey = resolveKeyboardInputKey(glfwKey, scanCode)
        if (inputKey == InputConstants.UNKNOWN || isSystemSuperOrPrintScreenInputKey(inputKey)) return false
        return detectAndOpenRadial(
            inputKey = inputKey,
            previousScreen = screen,
            pressedScanCode = scanCode,
            pressedModifiers = modifiers,
            window = mcWindow,
            glfwKey = glfwKey
        )
    }

    fun getRememberedSliceIndex(inputKey: InputConstants.Key, sliceCount: Int): Int? {
        if (inputKey == InputConstants.UNKNOWN || sliceCount <= 0) return null
        val saved = lastSelectedIndexByKey[inputKey] ?: return null
        return saved.takeIf { it in 0 until sliceCount }
    }

    fun recordLastSelectedIndex(inputKey: InputConstants.Key, sliceIndex: Int) {
        if (inputKey == InputConstants.UNKNOWN || sliceIndex < 0) return
        lastSelectedIndexByKey[inputKey] = sliceIndex
        if (initialized) {
            val triggerKey = RadialSliceOrderHelper.mainTriggerKey(bridge.toKeyCode(inputKey), KeyModifierType.NONE)
            lastSelectedChoiceByTrigger[triggerKey] = RememberChoiceTracker.sliceChoiceId(sliceIndex)
        }
    }

    fun getRememberedChoice(triggerKey: String): String? {
        if (triggerKey.isBlank()) return null
        return lastSelectedChoiceByTrigger[triggerKey]
    }

    fun recordRememberedChoice(
        triggerKey: String,
        choiceId: String,
        legacyKey: InputConstants.Key = InputConstants.UNKNOWN,
        legacySliceIndex: Int = -1
    ) {
        if (triggerKey.isBlank() || choiceId.isBlank()) return
        lastSelectedChoiceByTrigger[triggerKey] = choiceId
        if (legacyKey != InputConstants.UNKNOWN) {
            if (legacySliceIndex >= 0) {
                lastSelectedIndexByKey[legacyKey] = legacySliceIndex
            } else {
                lastSelectedIndexByKey.remove(legacyKey)
            }
        }
    }

    fun clearRememberedChoices() {
        lastSelectedIndexByKey.clear()
        lastSelectedChoiceByTrigger.clear()
    }

    fun onMappingsReset() {
        DoubleTapGraceTracker.clear()
        lastSelectedIndexByKey.clear()
        lastSelectedChoiceByTrigger.clear()
        reentryCooldownUntilMs.clear()
        suppressedRepeatsUntilRelease.clear()
        suppressedRadialsUntilRelease.clear()
        suppressedMappingsUntilRelease.clear()
        suppressedKeyModScopes.clear()
        postClosePreHeldMouseButtons.clear()
        val pending = pendingSoloRelease
        pendingSoloRelease = null
        if (pending != null) {
            clearKeyMappingDownState(pending.modifierKey)
        }
        if (getActiveOrOpeningRadialScreen() == null) {
            SimulatedKeyDispatcher.clearAll()
        }
        if (initialized) {
            ExternalBindRegistry.invalidateAndRebuild()
        }
    }

    fun invalidateBindingCaches(rebuildIndexAndMapping: Boolean = false) {
        ExternalBindRegistry.invalidateAndRebuild()
        onMappingsReset()
        RightAltRegistry.invalidateCaches()
        if (rebuildIndexAndMapping) {
            KeyMapping.resetMapping()
            KeyMapping.releaseAll()
        }
    }

    fun tryHandleRadialOpenManagerKeyContextMenu(
        window: Long,
        radialScreen: RadialKeybindScreen,
        glfwKey: Int,
        scanCode: Int
    ): Boolean {
        if (!initialized || suppressingInterception) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L || !isWindowActiveAndFocused(mc) || mc.overlay != null) return false
        if (isSystemOrSuperKeyEvent(window, glfwKey, GLFW.GLFW_PRESS, 0)) return false
        val shortcut = EasyKeybind.OPEN_MANAGER_KEY
        if (!matchesShortcutKeyboard(shortcut, glfwKey, scanCode)) return false
        if (!isShortcutModifierSatisfied(shortcut)) return false

        if (radialScreen.isCombatMouseGrabActive()) {
            forceClearBindingsForKey(shortcut.key)
            clearFreshScreenKeyPress()
            cancelModShortcutTap()
            radialScreen.openContextMenuForActiveCombatSlice()
            return true
        }
        if (radialScreen.isContextMenuOpenInCombatMode()) {
            forceClearBindingsForKey(shortcut.key)
            clearFreshScreenKeyPress()
            cancelModShortcutTap()
            radialScreen.closeContextMenuFromShortcut()
            return true
        }
        return false
    }

    fun tryHandleRadialOpenManagerMouseContextMenu(
        window: Long,
        radialScreen: RadialKeybindScreen,
        button: Int
    ): Boolean {
        if (!initialized || suppressingInterception || button < 3) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L || !isWindowActiveAndFocused(mc) || mc.overlay != null) return false
        if (isAnySuperKeyPhysicallyDown(mcWindow)) return false
        val shortcut = EasyKeybind.OPEN_MANAGER_KEY
        if (!matchesShortcutMouse(shortcut, button)) return false
        if (!isShortcutModifierSatisfied(shortcut)) return false

        if (radialScreen.isCombatMouseGrabActive()) {
            forceClearBindingsForKey(shortcut.key)
            clearFreshScreenKeyPress()
            cancelModShortcutTap()
            radialScreen.openContextMenuForActiveCombatSlice()
            return true
        }
        if (radialScreen.isContextMenuOpenInCombatMode()) {
            forceClearBindingsForKey(shortcut.key)
            clearFreshScreenKeyPress()
            cancelModShortcutTap()
            radialScreen.closeContextMenuFromShortcut()
            return true
        }
        return false
    }

    fun tryHandleHeldRadialChordPress(
        window: Long,
        radialScreen: RadialKeybindScreen,
        glfwKey: Int,
        scanCode: Int,
        modifiers: Int
    ): Boolean {
        if (!initialized || suppressingInterception) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L || !isWindowActiveAndFocused(mc) || mc.overlay != null) return false
        if (isSystemOrSuperKeyEvent(window, glfwKey, GLFW.GLFW_PRESS, modifiers)) return false
        if (glfwKey == GLFW.GLFW_KEY_ESCAPE || (glfwKey == GLFW.GLFW_KEY_UNKNOWN && scanCode <= 0)) return false
        if (glfwKey != GLFW.GLFW_KEY_F3 && InputConstants.isKeyDown(mcWindow, GLFW.GLFW_KEY_F3)) return false
        val pressedInputKey = resolveKeyboardInputKey(glfwKey, scanCode)
        if (pressedInputKey == InputConstants.UNKNOWN || isSystemSuperOrPrintScreenInputKey(pressedInputKey)) return false
        return tryExecuteHeldRadialChord(
            window = window,
            radialScreen = radialScreen,
            pressedInputKey = pressedInputKey,
            scanCode = scanCode,
            modifiers = modifiers
        )
    }

    fun tryHandleHeldRadialChordMousePress(
        window: Long,
        radialScreen: RadialKeybindScreen,
        button: Int,
        modifiers: Int
    ): Boolean {
        if (!initialized || suppressingInterception) return false
        val mc = Minecraft.getInstance()
        val mcWindow = mc.window?.window ?: 0L
        if (window != mcWindow || mcWindow == 0L || !isWindowActiveAndFocused(mc) || mc.overlay != null) return false
        if ((modifiers and GLFW.GLFW_MOD_SUPER) != 0 || isAnySuperKeyPhysicallyDown(mcWindow)) return false
        if (button < 3) return false
        val pressedInputKey = InputConstants.Type.MOUSE.getOrCreate(button)
        return tryExecuteHeldRadialChord(
            window = window,
            radialScreen = radialScreen,
            pressedInputKey = pressedInputKey,
            scanCode = 0,
            modifiers = modifiers
        )
    }

    private fun tryExecuteHeldRadialChord(
        window: Long,
        radialScreen: RadialKeybindScreen,
        pressedInputKey: InputConstants.Key,
        scanCode: Int,
        modifiers: Int
    ): Boolean {
        if (!radialScreen.canHandleHeldChord()) return false
        if (!radialScreen.isTriggerKeyPhysicallyHeld(window)) return false

        val triggerKeyCode = radialScreen.getTriggerKeyCode()
        if (triggerKeyCode.isUnknown) return false
        val triggerInputKey = bridge.toInputKey(triggerKeyCode)
        if (pressedInputKey == triggerInputKey) return false

        val candidates = KeyBindingIndex.getByKey(pressedInputKey)
        val externalCandidates = ExternalBindRegistry.getByKey(pressedInputKey)
        if (candidates.isEmpty() && externalCandidates.isEmpty()) return false

        val parentScreen = radialScreen.getParentScreenOrNull()
        val isScreenOpen = parentScreen != null
        val ruleContext = bridge.computeRuleContextForIds(
            candidates.map { it.name } + externalCandidates.map { it.id },
            parentScreen,
            includeGroupRules = true
        )
        val customNonIgnored = ArrayList<KeyBindingSnapshot>()
        val customIgnored = ArrayList<KeyBindingSnapshot>()
        val nativeNonIgnored = ArrayList<KeyBindingSnapshot>()
        val nativeIgnored = ArrayList<KeyBindingSnapshot>()

        for (mapping in candidates) {
            val customMod = RightAltRegistry.getCustomModifier(mapping)
            if (customMod != null) {
                if (customMod.type == triggerKeyCode.type && customMod.value == triggerKeyCode.value) {
                    val snapshot = bridge.toSnapshot(mapping, parentScreen, ruleContext)
                    if (ConflictDetector.isBindingCompatibleWithContext(snapshot, isScreenOpen)) {
                        if (snapshot.isIgnored) customIgnored.add(snapshot) else customNonIgnored.add(snapshot)
                    }
                }
            } else if (RightAltRegistry.mappingMatchesPhysicalModifier(mapping, triggerInputKey)) {
                val snapshot = bridge.toSnapshot(mapping, parentScreen, ruleContext)
                if (ConflictDetector.isBindingCompatibleWithContext(snapshot, isScreenOpen)) {
                    if (snapshot.isIgnored) nativeIgnored.add(snapshot) else nativeNonIgnored.add(snapshot)
                }
            }
        }
        for (ext in externalCandidates) {
            val customMod = RightAltRegistry.getCustomModifier(ext)
            if (customMod != null) {
                if (customMod.type == triggerKeyCode.type && customMod.value == triggerKeyCode.value) {
                    val snapshot = bridge.toSnapshot(ext, parentScreen, ruleContext)
                    if (ConflictDetector.isBindingCompatibleWithContext(snapshot, isScreenOpen)) {
                        if (snapshot.isIgnored) customIgnored.add(snapshot) else customNonIgnored.add(snapshot)
                    }
                }
            } else if (RightAltRegistry.externalEntryMatchesPhysicalModifier(ext, triggerInputKey)) {
                val snapshot = bridge.toSnapshot(ext, parentScreen, ruleContext)
                if (ConflictDetector.isBindingCompatibleWithContext(snapshot, isScreenOpen)) {
                    if (snapshot.isIgnored) nativeIgnored.add(snapshot) else nativeNonIgnored.add(snapshot)
                }
            }
        }

        val pressedKeyCode = bridge.toKeyCode(pressedInputKey)
        val useCustomGroup = customNonIgnored.isNotEmpty() || customIgnored.isNotEmpty()
        val rawMatchingChords = if (useCustomGroup) customNonIgnored else nativeNonIgnored
        val matchingChords = applyGroupSmartRulesToSnapshots(pressedKeyCode, rawMatchingChords, parentScreen)
            .filter { it.matchesSmartRuleInCurrentState }
        val matchingIgnored = if (useCustomGroup) customIgnored else nativeIgnored
        if (matchingChords.isEmpty() && matchingIgnored.isEmpty()) return false

        if (isInputKeyInReentryCooldown(pressedInputKey)) {
            markInputKeyCooldownAndSuppressRepeat(pressedInputKey, suppressRepeat = true, applyCooldown = false, window = window)
            clearKeyMappingDownState(pressedInputKey)
            return true
        }

        val mc = Minecraft.getInstance()
        val (beforeOpenIgnored, onOpenIgnored, onCloseIgnored) = partitionIgnoredByTiming(matchingIgnored)
        SimulatedKeyDispatcher.capturePreOpenIgnoredHolds(
            excludeTriggerKey = pressedInputKey,
            parentScreen = parentScreen,
            radialScreen = radialScreen
        )

        if (matchingChords.size >= 2) {
            val firstMatch = matchingChords.first()
            val collapsedGroup = resolveSingleCollapsedGroup(
                triggerKeyCode = pressedKeyCode,
                modifier = firstMatch.modifier,
                customModifier = firstMatch.customModifier,
                bindings = matchingChords
            )
            if (collapsedGroup != null) {
                markInputKeyCooldownAndSuppressRepeat(pressedInputKey, suppressRepeat = true, applyCooldown = true, window = window)
                markInputKeyCooldownAndSuppressRepeat(triggerInputKey, suppressRepeat = true, applyCooldown = true, window = window)
                clearKeyMappingDownState(pressedInputKey)
                clearKeyMappingDownState(triggerInputKey)
                runWithCloseTransitionSuppression(listOf(triggerKeyCode, pressedKeyCode)) {
                    radialScreen.closeForExternalDispatch()
                }
                val effectiveParent = if (parentScreen != null) {
                    mc.screen?.takeUnless { it is RadialKeybindScreen }
                } else {
                    null
                }
                val conflictingIds = bridge.snapshotBindingsForKey(pressedInputKey, effectiveParent)
                    .map { it.id }
                    .let { ids ->
                        val memberIds = collapsedGroup.members.map { it.id }
                        (memberIds + ids).distinct()
                    }
                executeCollapsedGroupDirectly(
                    mc = mc,
                    groupEntry = collapsedGroup,
                    allConflictingIds = conflictingIds,
                    eligibleIgnored = matchingIgnored,
                    inputKey = pressedInputKey,
                    physicalKeyCode = pressedKeyCode,
                    activeModifier = firstMatch.modifier,
                    activeCustomModifier = firstMatch.customModifier,
                    parentScreen = effectiveParent,
                    pressedScanCode = scanCode,
                    pressedModifiers = modifiers,
                    recordGrace = false,
                    forceSinglePulse = false
                )
                return true
            }

            markInputKeyCooldownAndSuppressRepeat(pressedInputKey, suppressRepeat = true, applyCooldown = false, window = window)
            clearKeyMappingDownState(pressedInputKey)
            clearKeyMappingDownState(triggerInputKey)
            runWithCloseTransitionSuppression(listOf(triggerKeyCode, pressedKeyCode)) {
                radialScreen.closeForExternalDispatch()
            }
            val initialChordParent = if (parentScreen != null) {
                mc.screen?.takeUnless { it is RadialKeybindScreen }
            } else {
                null
            }
            val prevHoldKey = activeBackgroundSourceHoldKey
            activeBackgroundSourceHoldKey = pressedKeyCode
            var capturedChordBgScreen: Screen? = null
            val effectiveParent: Screen?
            try {
                // Chord Safety Rule: BEFORE_OPEN & ALWAYS_ON_PRESS ignored bindings on R + L promote to the transition phase
                // right after closing R's radial and immediately before opening R + L's radial.
                dispatchIgnoredGroup(
                    bindings = beforeOpenIgnored,
                    physicalKey = pressedKeyCode,
                    scanCode = scanCode,
                    modifiers = modifiers,
                    parentScreen = initialChordParent,
                    allowHold = true
                )
                val postBeforeScreen = mc.screen
                if (postBeforeScreen !== initialChordParent && postBeforeScreen != null && !isOwnModScreen(postBeforeScreen)) {
                    capturedChordBgScreen = postBeforeScreen
                    effectiveParent = initialChordParent
                    (mc as MinecraftAccessor).`easykeybind$setScreenField`(initialChordParent)
                } else {
                    effectiveParent = postBeforeScreen?.takeUnless { it is RadialKeybindScreen }
                }
                openRadialScreen(
                    mc = mc,
                    radialScreen = RadialKeybindScreen(
                        conflictResult = ConflictDetectionResult(
                            pressedKey = pressedKeyCode,
                            activeModifier = firstMatch.modifier,
                            conflictingBindings = matchingChords,
                            activeCustomModifier = firstMatch.customModifier
                        ),
                        bridge = bridge,
                        parentScreen = effectiveParent,
                        pressedScanCode = scanCode,
                        pressedModifiers = modifiers,
                        onCloseIgnoredBindings = onCloseIgnored,
                        initialBackgroundModScreen = capturedChordBgScreen,
                        initialBackgroundModScreenHoldKey = if (capturedChordBgScreen != null) pressedKeyCode else KeyCode.UNKNOWN
                    ),
                    parentScreen = effectiveParent
                )
                dispatchIgnoredGroup(
                    bindings = onOpenIgnored,
                    physicalKey = pressedKeyCode,
                    scanCode = scanCode,
                    modifiers = modifiers,
                    parentScreen = effectiveParent,
                    allowHold = true,
                    maskOpenRadialAsNull = (effectiveParent == null)
                )
            } finally {
                activeBackgroundSourceHoldKey = prevHoldKey
            }
            return true
        }

        markInputKeyCooldownAndSuppressRepeat(pressedInputKey, suppressRepeat = true, applyCooldown = true, window = window)
        markInputKeyCooldownAndSuppressRepeat(triggerInputKey, suppressRepeat = true, applyCooldown = true, window = window)
        clearKeyMappingDownState(pressedInputKey)
        clearKeyMappingDownState(triggerInputKey)

        runWithCloseTransitionSuppression(listOf(triggerKeyCode, pressedKeyCode)) {
            radialScreen.closeForExternalDispatch()
        }

        // Transition phase: promote BEFORE_OPEN ignored commands of R + L cleanly after closing R's radial
        dispatchIgnoredGroup(
            bindings = beforeOpenIgnored,
            physicalKey = pressedKeyCode,
            scanCode = scanCode,
            modifiers = modifiers,
            parentScreen = parentScreen,
            allowHold = true
        )
        dispatchIgnoredGroup(
            bindings = onOpenIgnored,
            physicalKey = pressedKeyCode,
            scanCode = scanCode,
            modifiers = modifiers,
            parentScreen = parentScreen,
            allowHold = true
        )

        if (matchingChords.size == 1) {
            val target = matchingChords.first()
            suppressOtherMappingsOnKeyUntilRelease(
                triggerKey = pressedKeyCode,
                allowedMappingIds = setOf(target.id) + matchingIgnored.map { it.id }
            )
            val conflictingIds = bridge.snapshotBindingsForKey(pressedInputKey, parentScreen)
                .map { it.id }
                .let { ids -> if (target.id in ids) ids else listOf(target.id) + ids }

            if (parentScreen != null) {
                bridge.triggerScreenBinding(
                    keyId = target.id,
                    conflictingKeyIds = conflictingIds,
                    parentScreen = parentScreen,
                    physicalKey = pressedKeyCode,
                    scanCode = scanCode,
                    modifiers = modifiers
                )
            } else {
                if (target.id == KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID) {
                    SimulatedKeyDispatcher.clearAll()
                    mc.setScreen(VisualKeybindManagerScreen(bridge))
                    return true
                }
                bridge.triggerSingleBinding(
                    keyId = target.id,
                    conflictingKeyIds = conflictingIds,
                    physicalKey = pressedKeyCode,
                    activeModifier = target.modifier,
                    activeCustomModifier = target.customModifier,
                    scanCode = scanCode,
                    modifiers = modifiers,
                    recordGrace = false,
                    forceSinglePulse = false
                )
                resyncMovementKeys()
            }
        } else {
            suppressOtherMappingsOnKeyUntilRelease(
                triggerKey = pressedKeyCode,
                allowedMappingIds = matchingIgnored.map { it.id }.toSet()
            )
        }

        dispatchIgnoredGroup(
            bindings = onCloseIgnored,
            physicalKey = pressedKeyCode,
            scanCode = scanCode,
            modifiers = modifiers,
            parentScreen = parentScreen,
            allowHold = true
        )
        return true
    }

    private fun applyGroupSmartRulesToSnapshots(
        pressedKey: KeyCode,
        snapshots: List<KeyBindingSnapshot>,
        currentScreen: Screen?
    ): List<KeyBindingSnapshot> {
        if (snapshots.size < 2 || !configStore.isSmartRulesEnabled() || !configStore.hasAnyGroupSmartRule()) {
            return snapshots
        }
        val groupRules = configStore.getGroupSmartRulesSnapshot()
        if (groupRules.isEmpty()) return snapshots
        val effectiveScreen = when (currentScreen) {
            is RadialKeybindScreen -> currentScreen.getParentScreenOrNull()
            else -> currentScreen
        }
        val isScreenOpen = effectiveScreen != null
        val knownIds = bridge.currentKnownBindingIds()
        val suppressedAuto = configStore.getSuppressedAutoGroupsSnapshot()
        val autoGroup = configStore.isAutoGroupSameModDefaultKey()

        val byTrigger = LinkedHashMap<String, MutableList<KeyBindingSnapshot>>()
        for (snap in snapshots) {
            if (snap.isIgnored || !snap.isActiveInCurrentState) continue
            if (!ConflictDetector.isContextCompatibleWithScreenState(snap, isScreenOpen)) continue
            val triggerKey = RadialSliceOrderHelper.mainTriggerKey(pressedKey, snap.modifier, snap.customModifier)
            byTrigger.getOrPut(triggerKey) { ArrayList() }.add(snap)
        }
        if (byTrigger.values.none { it.size >= 2 }) return snapshots
        val ruleContext = bridge.computeRuleContextForGroupRules(groupRules.values, effectiveScreen)

        val hiddenIds = HashSet<String>()
        for ((triggerKey, groupPool) in byTrigger) {
            if (groupPool.size < 2) continue
            val hidden = ActionGroupResolver.collectHiddenBindingIdsByGroupSmartRules(
                triggerKey = triggerKey,
                bindings = groupPool,
                savedCustomGroups = configStore.getActionGroups(triggerKey, knownIds),
                suppressedAutoGroups = suppressedAuto,
                autoGroupSameModDefaultKey = autoGroup,
                groupSmartRules = groupRules,
                ruleContext = ruleContext
            )
            hiddenIds.addAll(hidden)
        }
        if (hiddenIds.isEmpty()) return snapshots
        return snapshots.map { snap ->
            if (snap.id in hiddenIds) snap.copy(matchesSmartRuleInCurrentState = false) else snap
        }
    }

    private fun resolveSingleCollapsedGroup(
        triggerKeyCode: KeyCode,
        modifier: KeyModifierType,
        customModifier: KeyCode?,
        bindings: List<KeyBindingSnapshot>
    ): RadialEntry? {
        if (bindings.size < 2) return null
        val triggerKey = RadialSliceOrderHelper.mainTriggerKey(triggerKeyCode, modifier, customModifier)
        val entries = bridge.resolveRadialEntries(triggerKey, bindings)
        return if (entries.size == 1 && entries[0].isGroup) entries[0] else null
    }

    private fun executeCollapsedGroupDirectly(
        mc: Minecraft,
        groupEntry: RadialEntry,
        allConflictingIds: List<String>,
        eligibleIgnored: List<KeyBindingSnapshot>,
        inputKey: InputConstants.Key,
        physicalKeyCode: KeyCode,
        activeModifier: KeyModifierType,
        activeCustomModifier: KeyCode?,
        parentScreen: Screen?,
        pressedScanCode: Int,
        pressedModifiers: Int,
        recordGrace: Boolean = false,
        forceSinglePulse: Boolean = false
    ) {
        val (beforeOpenIgnored, onOpenIgnored, onCloseIgnored) = partitionIgnoredByTiming(eligibleIgnored)
        forceClearBindingsForKey(inputKey)
        dispatchIgnoredGroup(
            bindings = beforeOpenIgnored,
            physicalKey = physicalKeyCode,
            scanCode = pressedScanCode,
            modifiers = pressedModifiers,
            parentScreen = parentScreen,
            allowHold = !forceSinglePulse
        )
        dispatchIgnoredGroup(
            bindings = onOpenIgnored,
            physicalKey = physicalKeyCode,
            scanCode = pressedScanCode,
            modifiers = pressedModifiers,
            parentScreen = parentScreen,
            allowHold = !forceSinglePulse
        )
        val orderedIds = groupEntry.members.map { it.id }
        val excludedIds = orderedIds.toSet() + onCloseIgnored.map { it.id }
        suppressOtherMappingsOnKeyUntilRelease(physicalKeyCode, excludedIds)
        if (parentScreen != null) {
            bridge.triggerGroupScreenBinding(
                orderedKeyIds = orderedIds,
                conflictingKeyIds = allConflictingIds,
                parentScreen = parentScreen,
                physicalKey = physicalKeyCode,
                scanCode = pressedScanCode,
                modifiers = pressedModifiers
            )
        } else {
            bridge.triggerGroupBinding(
                orderedKeyIds = orderedIds,
                conflictingKeyIds = allConflictingIds,
                physicalKey = physicalKeyCode,
                activeModifier = activeModifier,
                activeCustomModifier = activeCustomModifier,
                scanCode = pressedScanCode,
                modifiers = pressedModifiers,
                recordGrace = recordGrace,
                forceSinglePulse = forceSinglePulse
            )
            resyncMovementKeys()
        }
        dispatchIgnoredGroup(
            bindings = onCloseIgnored,
            physicalKey = physicalKeyCode,
            scanCode = pressedScanCode,
            modifiers = pressedModifiers,
            parentScreen = parentScreen,
            allowHold = !forceSinglePulse
        )
    }

    private fun openRadialScreen(
        mc: Minecraft,
        radialScreen: RadialKeybindScreen,
        parentScreen: Screen?
    ) {
        val triggerKeyCode = radialScreen.getTriggerKeyCode()
        if (!triggerKeyCode.isUnknown) {
            markKeyTriggeredCooldownAndSuppressRepeat(
                keyCode = triggerKeyCode,
                suppressRepeat = true,
                applyCooldown = false
            )
        }
        openingRadialScreen = radialScreen
        try {
            val triggerInputKey = if (triggerKeyCode.isUnknown) {
                InputConstants.UNKNOWN
            } else {
                bridge.toInputKey(triggerKeyCode)
            }
            SimulatedKeyDispatcher.capturePreOpenIgnoredHolds(
                excludeTriggerKey = triggerInputKey,
                parentScreen = parentScreen,
                radialScreen = radialScreen
            )
            if (parentScreen == null) {
                mc.setScreen(radialScreen)
            } else {
                // Preserve parentScreen intact without triggering Screen.removed() or Menu.removed()
                BufferUploader.reset()
                mc.mouseHandler.releaseMouse()
                KeyMapping.releaseAll()
                (mc as MinecraftAccessor).`easykeybind$setScreenField`(radialScreen)
                radialScreen.added()
                val win = mc.window
                radialScreen.init(mc, win.guiScaledWidth, win.guiScaledHeight)
            }
            resyncMovementKeys()
            syncSecondaryHeldKeysForRadial(radialScreen, discoverPreHeld = true)
            radialScreen.restorePreHeldMouseMappings()
            if (radialScreen.shouldMaskScreenForGameplayTick()) {
                radialScreen.syncMaskedGameplayMouseMappings()
            }
            if (parentScreen == null) {
                ClientEventBridge.syncRadialSprintState()
            }
        } finally {
            openingRadialScreen = null
        }
    }

    private fun partitionIgnoredByTiming(
        bindings: List<KeyBindingSnapshot>
    ): Triple<List<KeyBindingSnapshot>, List<KeyBindingSnapshot>, List<KeyBindingSnapshot>> {
        if (bindings.isEmpty()) return Triple(emptyList(), emptyList(), emptyList())
        val beforeOpen = ArrayList<KeyBindingSnapshot>()
        val onOpen = ArrayList<KeyBindingSnapshot>()
        val onClose = ArrayList<KeyBindingSnapshot>()
        for (b in bindings) {
            when (b.ignoreTiming) {
                IgnoreExecutionTiming.ALWAYS_ON_PRESS,
                IgnoreExecutionTiming.BEFORE_OPEN -> beforeOpen.add(b)
                IgnoreExecutionTiming.ON_OPEN -> onOpen.add(b)
                IgnoreExecutionTiming.ON_CLOSE -> onClose.add(b)
            }
        }
        return Triple(beforeOpen, onOpen, onClose)
    }

    private fun dispatchIgnoredGroup(
        bindings: List<KeyBindingSnapshot>,
        physicalKey: KeyCode,
        scanCode: Int,
        modifiers: Int,
        parentScreen: Screen?,
        allowHold: Boolean,
        maskOpenRadialAsNull: Boolean = false
    ) {
        if (bindings.isEmpty()) return
        SimulatedKeyDispatcher.triggerIgnoredBindings(
            ignoredBindings = bindings,
            physicalKey = physicalKey,
            scanCode = scanCode,
            modifiers = modifiers,
            parentScreen = parentScreen,
            allowHold = allowHold,
            maskOpenRadialAsNull = maskOpenRadialAsNull
        )
    }

    private fun openRadialWithIgnoredTimings(
        mc: Minecraft,
        result: ConflictDetectionResult,
        eligibleIgnored: List<KeyBindingSnapshot>,
        inputKey: InputConstants.Key,
        parentScreen: Screen?,
        pressedScanCode: Int,
        pressedModifiers: Int
    ) {
        val (beforeOpen, onOpen, onClose) = partitionIgnoredByTiming(eligibleIgnored)
        val initialParent = parentScreen?.takeUnless { it is RadialKeybindScreen }
        val prevHoldKey = activeBackgroundSourceHoldKey
        activeBackgroundSourceHoldKey = result.pressedKey
        var capturedBgScreen: Screen? = null
        val effectiveParent: Screen?
        try {
            SimulatedKeyDispatcher.capturePreOpenIgnoredHolds(
                excludeTriggerKey = inputKey,
                parentScreen = initialParent
            )
            forceClearBindingsForKey(inputKey)
            dispatchIgnoredGroup(
                bindings = beforeOpen,
                physicalKey = result.pressedKey,
                scanCode = pressedScanCode,
                modifiers = pressedModifiers,
                parentScreen = initialParent,
                allowHold = true
            )
            val postBeforeScreen = mc.screen
            if (postBeforeScreen !== initialParent && postBeforeScreen != null && !isOwnModScreen(postBeforeScreen)) {
                capturedBgScreen = postBeforeScreen
                effectiveParent = initialParent
                (mc as MinecraftAccessor).`easykeybind$setScreenField`(initialParent)
            } else {
                effectiveParent = postBeforeScreen?.takeUnless { it is RadialKeybindScreen }
            }
            openRadialScreen(
                mc = mc,
                radialScreen = RadialKeybindScreen(
                    conflictResult = result,
                    bridge = bridge,
                    parentScreen = effectiveParent,
                    pressedScanCode = pressedScanCode,
                    pressedModifiers = pressedModifiers,
                    onCloseIgnoredBindings = onClose,
                    initialBackgroundModScreen = capturedBgScreen,
                    initialBackgroundModScreenHoldKey = if (capturedBgScreen != null) result.pressedKey else KeyCode.UNKNOWN
                ),
                parentScreen = effectiveParent
            )
            dispatchIgnoredGroup(
                bindings = onOpen,
                physicalKey = result.pressedKey,
                scanCode = pressedScanCode,
                modifiers = pressedModifiers,
                parentScreen = effectiveParent,
                allowHold = true,
                maskOpenRadialAsNull = (effectiveParent == null)
            )
        } finally {
            activeBackgroundSourceHoldKey = prevHoldKey
        }
    }

    private fun findSingleActiveWinningBinding(
        pressedKey: KeyCode,
        activeModifiers: Set<KeyModifierType>,
        activeCustomModifiers: Set<KeyCode>,
        snapshots: List<KeyBindingSnapshot>
    ): KeyBindingSnapshot? {
        val activeNonIgnored = snapshots.filter {
            !it.isIgnored &&
                it.isActiveInCurrentState &&
                it.matchesSmartRuleInCurrentState &&
                !it.key.isUnknown &&
                it.key.type == pressedKey.type &&
                it.key.value == pressedKey.value
        }
        if (activeNonIgnored.isEmpty()) return null

        if (activeCustomModifiers.isNotEmpty()) {
            val customMatch = activeNonIgnored.firstOrNull { b ->
                val cm = b.customModifier
                cm != null && !cm.isUnknown &&
                    activeCustomModifiers.any { it.type == cm.type && it.value == cm.value }
            }
            if (customMatch != null) return customMatch
        }

        for (heldMod in KeyModifierType.orderedActive(activeModifiers)) {
            val specific = activeNonIgnored.firstOrNull { !it.hasCustomModifier && it.modifier == heldMod }
            if (specific != null) return specific
        }

        return activeNonIgnored.firstOrNull { !it.hasCustomModifier && it.modifier == KeyModifierType.NONE }
    }

    private fun presentFirstRunPresetOverlay(
        mc: Minecraft,
        initialResult: ConflictDetectionResult,
        inputKey: InputConstants.Key,
        pressedScanCode: Int,
        pressedModifiers: Int
    ) {
        val keyCode = initialResult.pressedKey
        forceClearBindingsForKey(inputKey)
        val overlay = FirstRunPresetOverlay(
            bridge = bridge,
            keyLabel = keyCode.displayLabel,
            conflictCount = initialResult.conflictingBindings.size
        ) { _ ->
            val latestSnapshots = applyGroupSmartRulesToSnapshots(
                pressedKey = keyCode,
                snapshots = bridge.snapshotBindingsForKey(inputKey, null),
                currentScreen = null
            )
            val latestActiveMods = bridge.getActiveModifiersForKey(inputKey)
            val latestCustomMods = RightAltRegistry.getActiveCustomModifiersForKey(inputKey)

            val updatedChord = if (latestCustomMods.isNotEmpty()) {
                ConflictDetector.findCustomChordPriorityMatch(
                    pressedKey = keyCode,
                    allBindings = latestSnapshots,
                    screenAllowsExecution = true,
                    isScreenOpen = false,
                    activeCustomModifiers = latestCustomMods
                )
            } else {
                null
            }

            if (updatedChord != null) {
                if (updatedChord.nonIgnoredBindings.size >= 2) {
                    val firstChord = updatedChord.nonIgnoredBindings.first()
                    val collapsedChordGroup = resolveSingleCollapsedGroup(
                        triggerKeyCode = keyCode,
                        modifier = KeyModifierType.NONE,
                        customModifier = updatedChord.customModifier,
                        bindings = updatedChord.nonIgnoredBindings
                    )
                    if (collapsedChordGroup != null) {
                        executeCollapsedGroupDirectly(
                            mc = mc,
                            groupEntry = collapsedChordGroup,
                            allConflictingIds = latestSnapshots.map { it.id },
                            eligibleIgnored = updatedChord.ignoredBindings,
                            inputKey = inputKey,
                            physicalKeyCode = keyCode,
                            activeModifier = KeyModifierType.NONE,
                            activeCustomModifier = updatedChord.customModifier,
                            parentScreen = null,
                            pressedScanCode = pressedScanCode,
                            pressedModifiers = pressedModifiers,
                            recordGrace = false,
                            forceSinglePulse = true
                        )
                    } else {
                        openRadialWithIgnoredTimings(
                            mc = mc,
                            result = ConflictDetectionResult(
                                pressedKey = keyCode,
                                activeModifier = firstChord.modifier,
                                conflictingBindings = updatedChord.nonIgnoredBindings,
                                activeCustomModifier = updatedChord.customModifier
                            ),
                            eligibleIgnored = updatedChord.ignoredBindings,
                            inputKey = inputKey,
                            parentScreen = null,
                            pressedScanCode = pressedScanCode,
                            pressedModifiers = pressedModifiers
                        )
                    }
                } else {
                    dispatchIgnoredGroup(
                        bindings = updatedChord.ignoredBindings,
                        physicalKey = keyCode,
                        scanCode = pressedScanCode,
                        modifiers = pressedModifiers,
                        parentScreen = null,
                        allowHold = false
                    )
                    val single = updatedChord.nonIgnoredBindings.firstOrNull()
                    if (single != null) {
                        if (single.id == KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID) {
                            SimulatedKeyDispatcher.clearAll()
                            mc.setScreen(VisualKeybindManagerScreen(bridge))
                        } else {
                            bridge.triggerSingleBinding(
                                keyId = single.id,
                                conflictingKeyIds = latestSnapshots.map { it.id },
                                physicalKey = keyCode,
                                activeModifier = single.modifier,
                                activeCustomModifier = single.customModifier,
                                scanCode = pressedScanCode,
                                modifiers = pressedModifiers,
                                recordGrace = false,
                                forceSinglePulse = true
                            )
                        }
                    }
                }
                return@FirstRunPresetOverlay
            }

            val updatedResult = ConflictDetector.detectRealConflict(
                pressedKey = keyCode,
                activeModifiers = latestActiveMods,
                allBindings = latestSnapshots,
                screenAllowsExecution = true,
                isScreenOpen = false,
                activeCustomModifiers = latestCustomMods
            )
            if (updatedResult != null) {
                val eligibleIgnored = ConflictDetector.collectEligibleIgnoredBindings(
                    pressedKey = updatedResult.pressedKey,
                    activeModifier = updatedResult.activeModifier,
                    allBindings = latestSnapshots,
                    isScreenOpen = false,
                    activeCustomModifier = updatedResult.activeCustomModifier
                )
                val collapsedGroup = resolveSingleCollapsedGroup(
                    triggerKeyCode = updatedResult.pressedKey,
                    modifier = updatedResult.activeModifier,
                    customModifier = updatedResult.activeCustomModifier,
                    bindings = updatedResult.conflictingBindings
                )
                if (collapsedGroup != null) {
                    executeCollapsedGroupDirectly(
                        mc = mc,
                        groupEntry = collapsedGroup,
                        allConflictingIds = latestSnapshots.map { it.id },
                        eligibleIgnored = eligibleIgnored,
                        inputKey = inputKey,
                        physicalKeyCode = updatedResult.pressedKey,
                        activeModifier = updatedResult.activeModifier,
                        activeCustomModifier = updatedResult.activeCustomModifier,
                        parentScreen = null,
                        pressedScanCode = pressedScanCode,
                        pressedModifiers = pressedModifiers,
                        recordGrace = false,
                        forceSinglePulse = true
                    )
                } else {
                    openRadialWithIgnoredTimings(
                        mc = mc,
                        result = updatedResult,
                        eligibleIgnored = eligibleIgnored,
                        inputKey = inputKey,
                        parentScreen = null,
                        pressedScanCode = pressedScanCode,
                        pressedModifiers = pressedModifiers
                    )
                }
            } else {
                val single = findSingleActiveWinningBinding(
                    pressedKey = keyCode,
                    activeModifiers = latestActiveMods,
                    activeCustomModifiers = latestCustomMods,
                    snapshots = latestSnapshots
                )
                val eligibleIgnored = ConflictDetector.collectEligibleIgnoredBindings(
                    pressedKey = keyCode,
                    activeModifier = single?.modifier ?: KeyModifierType.resolveActive(latestActiveMods),
                    allBindings = latestSnapshots,
                    isScreenOpen = false,
                    activeCustomModifier = single?.customModifier
                )
                dispatchIgnoredGroup(
                    bindings = eligibleIgnored,
                    physicalKey = keyCode,
                    scanCode = pressedScanCode,
                    modifiers = pressedModifiers,
                    parentScreen = null,
                    allowHold = false
                )
                if (single != null) {
                    if (single.id == KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID) {
                        SimulatedKeyDispatcher.clearAll()
                        mc.setScreen(VisualKeybindManagerScreen(bridge))
                    } else {
                        bridge.triggerSingleBinding(
                            keyId = single.id,
                            conflictingKeyIds = latestSnapshots.map { it.id },
                            physicalKey = keyCode,
                            activeModifier = single.modifier,
                            activeCustomModifier = single.customModifier,
                            scanCode = pressedScanCode,
                            modifiers = pressedModifiers,
                            recordGrace = false,
                            forceSinglePulse = true
                        )
                    }
                }
            }
        }
        mc.setScreen(overlay)
    }

    private fun detectAndOpenRadial(
        inputKey: InputConstants.Key,
        previousScreen: Screen?,
        pressedScanCode: Int,
        pressedModifiers: Int,
        window: Long = 0L,
        glfwKey: Int = GLFW.GLFW_KEY_UNKNOWN,
        mouseButton: Int = -1
    ): Boolean {
        val mc = Minecraft.getInstance()
        if (!isWindowActiveAndFocused(mc)) return false
        if (isSystemSuperOrPrintScreenInputKey(inputKey) || isSystemSuperOrPrintScreenGlfwKey(glfwKey)) return false
        if ((pressedModifiers and GLFW.GLFW_MOD_SUPER) != 0) return false
        if (window != 0L && isAnySuperKeyPhysicallyDown(window)) return false
        if (!isInWorldGameplayContext(mc, previousScreen) || !bridge.screenAllowsExecution(previousScreen)) return false

        if (isRadialSuppressedUntilRelease(inputKey) || isInputKeyInReentryCooldown(inputKey)) {
            markInputKeyCooldownAndSuppressRepeat(
                inputKey = inputKey,
                suppressRepeat = true,
                applyCooldown = false,
                window = window
            )
            clearKeyMappingDownState(inputKey)
            return true
        }

        val openManagerShortcut = EasyKeybind.OPEN_MANAGER_KEY
        val isOpenManagerKey = !openManagerShortcut.isUnbound && openManagerShortcut.key == inputKey

        // O(1) index lookup: avoid scanning all game KeyMappings on every key press
        val keyCandidates = KeyBindingIndex.getByKey(inputKey)
        val externalCandidates = ExternalBindRegistry.getByKey(inputKey)
        val hasAnyCandidates = keyCandidates.isNotEmpty() || externalCandidates.isNotEmpty()
        val activeCustomMods = if (hasAnyCandidates) {
            RightAltRegistry.getActiveCustomModifiersForKey(inputKey)
        } else {
            emptySet()
        }
        markPendingSoloChordTriggeredIfMatched(keyCandidates, externalCandidates, activeCustomMods)

        val parentScreen = previousScreen?.takeUnless { it is RadialKeybindScreen }
        val isScreenOpen = parentScreen != null

        // Priority Check for Custom Key Chords (R + L):
        // Check FIRST before ignoring/solo fallback so pressing L while modifier R is held
        // fires or opens R + L directly even if L has an ignored solo action.
        if (activeCustomMods.isNotEmpty() && hasAnyCandidates) {
            val keyCode = bridge.toKeyCode(inputKey)
            val snapshots = applyGroupSmartRulesToSnapshots(
                pressedKey = keyCode,
                snapshots = bridge.snapshotBindingsForKey(inputKey, previousScreen),
                currentScreen = previousScreen
            )
            val chordPriority = ConflictDetector.findCustomChordPriorityMatch(
                pressedKey = keyCode,
                allBindings = snapshots,
                screenAllowsExecution = true,
                isScreenOpen = isScreenOpen,
                activeCustomModifiers = activeCustomMods
            )
            if (chordPriority != null) {
                pendingSoloRelease?.let { pending ->
                    if (pending.modifierKeyCode.type == chordPriority.customModifier.type &&
                        pending.modifierKeyCode.value == chordPriority.customModifier.value
                    ) {
                        pending.chordTriggeredWhileHeld = true
                        clearKeyMappingDownState(pending.modifierKey)
                    }
                }

                if (chordPriority.nonIgnoredBindings.size >= 2) {
                    val collapsedChordGroup = resolveSingleCollapsedGroup(
                        triggerKeyCode = keyCode,
                        modifier = KeyModifierType.NONE,
                        customModifier = chordPriority.customModifier,
                        bindings = chordPriority.nonIgnoredBindings
                    )
                    if (collapsedChordGroup != null) {
                        executeCollapsedGroupDirectly(
                            mc = mc,
                            groupEntry = collapsedChordGroup,
                            allConflictingIds = snapshots.map { it.id },
                            eligibleIgnored = chordPriority.ignoredBindings,
                            inputKey = inputKey,
                            physicalKeyCode = keyCode,
                            activeModifier = KeyModifierType.NONE,
                            activeCustomModifier = chordPriority.customModifier,
                            parentScreen = parentScreen,
                            pressedScanCode = pressedScanCode,
                            pressedModifiers = pressedModifiers,
                            recordGrace = false,
                            forceSinglePulse = false
                        )
                        return true
                    }

                    val chordResult = ConflictDetectionResult(
                        pressedKey = keyCode,
                        activeModifier = KeyModifierType.NONE,
                        conflictingBindings = chordPriority.nonIgnoredBindings,
                        activeCustomModifier = chordPriority.customModifier
                    )
                    if (parentScreen == null && configStore.getSelectedPresetProfile() == FirstRunPresetChoice.NONE) {
                        presentFirstRunPresetOverlay(
                            mc = mc,
                            initialResult = chordResult,
                            inputKey = inputKey,
                            pressedScanCode = pressedScanCode,
                            pressedModifiers = pressedModifiers
                        )
                        return true
                    }
                    openRadialWithIgnoredTimings(
                        mc = mc,
                        result = chordResult,
                        eligibleIgnored = chordPriority.ignoredBindings,
                        inputKey = inputKey,
                        parentScreen = parentScreen,
                        pressedScanCode = pressedScanCode,
                        pressedModifiers = pressedModifiers
                    )
                    return true
                }

                // Single custom chord (or ignored-only chord): suppress L solo/ignored binds & execute R + L directly
                forceClearBindingsForKey(inputKey)
                val (beforeOpenIgnored, onOpenIgnored, onCloseIgnored) =
                    partitionIgnoredByTiming(chordPriority.ignoredBindings)

                dispatchIgnoredGroup(
                    bindings = beforeOpenIgnored,
                    physicalKey = keyCode,
                    scanCode = pressedScanCode,
                    modifiers = pressedModifiers,
                    parentScreen = parentScreen,
                    allowHold = true
                )
                dispatchIgnoredGroup(
                    bindings = onOpenIgnored,
                    physicalKey = keyCode,
                    scanCode = pressedScanCode,
                    modifiers = pressedModifiers,
                    parentScreen = parentScreen,
                    allowHold = true
                )

                val singleTarget = chordPriority.nonIgnoredBindings.firstOrNull()
                suppressOtherMappingsOnKeyUntilRelease(
                    triggerKey = keyCode,
                    allowedMappingIds = (singleTarget?.let { setOf(it.id) } ?: emptySet()) +
                        chordPriority.ignoredBindings.map { it.id }
                )
                if (singleTarget != null) {
                    val conflictingIds = snapshots.map { it.id }
                        .let { ids -> if (singleTarget.id in ids) ids else listOf(singleTarget.id) + ids }
                    if (parentScreen != null) {
                        bridge.triggerScreenBinding(
                            keyId = singleTarget.id,
                            conflictingKeyIds = conflictingIds,
                            parentScreen = parentScreen,
                            physicalKey = keyCode,
                            scanCode = pressedScanCode,
                            modifiers = pressedModifiers
                        )
                    } else if (singleTarget.id == KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID) {
                        SimulatedKeyDispatcher.clearAll()
                        mc.setScreen(VisualKeybindManagerScreen(bridge))
                        return true
                    } else {
                        bridge.triggerSingleBinding(
                            keyId = singleTarget.id,
                            conflictingKeyIds = conflictingIds,
                            physicalKey = keyCode,
                            activeModifier = KeyModifierType.NONE,
                            activeCustomModifier = chordPriority.customModifier,
                            scanCode = pressedScanCode,
                            modifiers = pressedModifiers,
                            recordGrace = false,
                            forceSinglePulse = false
                        )
                        resyncMovementKeys()
                    }
                }

                dispatchIgnoredGroup(
                    bindings = onCloseIgnored,
                    physicalKey = keyCode,
                    scanCode = pressedScanCode,
                    modifiers = pressedModifiers,
                    parentScreen = parentScreen,
                    allowHold = true
                )
                return true
            }
        }

        val smartRulesActive = configStore.isSmartRulesEnabled()
        val hasIndividualSmartRuleOnKey = smartRulesActive && (
            keyCandidates.any { configStore.getSmartRule(it.name) != null } ||
                externalCandidates.any { configStore.getSmartRule(it.id) != null }
            )
        val totalCandidateCount = keyCandidates.size + externalCandidates.size

        if (!isOpenManagerKey && totalCandidateCount < 2 && !hasIndividualSmartRuleOnKey) {
            if (tryArmPendingSoloModifierRelease(
                    inputKey = inputKey,
                    previousScreen = previousScreen,
                    pressedScanCode = pressedScanCode,
                    pressedModifiers = pressedModifiers,
                    activeCustomMods = activeCustomMods,
                    existingCandidates = keyCandidates,
                    existingExternalCandidates = externalCandidates
                )
            ) {
                return true
            }
            if (handleBlockedExternalScreenInput(
                    inputKey = inputKey,
                    parentScreen = parentScreen,
                    keyCandidates = keyCandidates,
                    externalCandidates = externalCandidates,
                    activeCustomMods = activeCustomMods,
                    pressedScanCode = pressedScanCode,
                    pressedModifiers = pressedModifiers
                )
            ) {
                return true
            }
            return false
        }

        // O(1) HashSet ignore check before allocating snapshots or querying modifiers
        if (!isOpenManagerKey && !hasIndividualSmartRuleOnKey) {
            var nonIgnoredCount = 0
            for (mapping in keyCandidates) {
                if (!configStore.isIgnored(mapping.name)) {
                    nonIgnoredCount++
                    if (nonIgnoredCount >= 2) break
                }
            }
            if (nonIgnoredCount < 2) {
                for (ext in externalCandidates) {
                    if (!configStore.isIgnored(ext.id)) {
                        nonIgnoredCount++
                        if (nonIgnoredCount >= 2) break
                    }
                }
            }
            if (nonIgnoredCount < 2) {
                if (activeCustomMods.isNotEmpty()) {
                    clearNonChordMappings(keyCandidates, activeCustomMods)
                    if (handleBlockedExternalScreenInput(
                            inputKey = inputKey,
                            parentScreen = parentScreen,
                            keyCandidates = keyCandidates,
                            externalCandidates = externalCandidates,
                            activeCustomMods = activeCustomMods,
                            pressedScanCode = pressedScanCode,
                            pressedModifiers = pressedModifiers
                        )
                    ) {
                        return true
                    }
                    return false
                }
                if (tryArmPendingSoloModifierRelease(
                        inputKey = inputKey,
                        previousScreen = previousScreen,
                        pressedScanCode = pressedScanCode,
                        pressedModifiers = pressedModifiers,
                        activeCustomMods = activeCustomMods,
                        existingCandidates = keyCandidates,
                        existingExternalCandidates = externalCandidates
                    )
                ) {
                    return true
                }
                if (handleBlockedExternalScreenInput(
                        inputKey = inputKey,
                        parentScreen = parentScreen,
                        keyCandidates = keyCandidates,
                        externalCandidates = externalCandidates,
                        activeCustomMods = activeCustomMods,
                        pressedScanCode = pressedScanCode,
                        pressedModifiers = pressedModifiers
                    )
                ) {
                    return true
                }
                return false
            }
        }

        val keyCode = bridge.toKeyCode(inputKey)
        val activeModifiers = bridge.getActiveModifiersForKey(inputKey)
        val snapshots = applyGroupSmartRulesToSnapshots(
            pressedKey = keyCode,
            snapshots = bridge.snapshotBindingsForKey(inputKey, previousScreen),
            currentScreen = previousScreen
        )

        val result = ConflictDetector.detectRealConflict(
            pressedKey = keyCode,
            activeModifiers = activeModifiers,
            allBindings = snapshots,
            screenAllowsExecution = true,
            isScreenOpen = isScreenOpen,
            activeCustomModifiers = activeCustomMods
        )
        if (result == null) {
            if (activeCustomMods.isEmpty() &&
                tryArmPendingSoloModifierRelease(
                    inputKey = inputKey,
                    previousScreen = previousScreen,
                    pressedScanCode = pressedScanCode,
                    pressedModifiers = pressedModifiers,
                    activeCustomMods = activeCustomMods,
                    existingCandidates = keyCandidates,
                    existingExternalCandidates = externalCandidates,
                    precomputedKeyCode = keyCode,
                    precomputedActiveModifiers = activeModifiers,
                    precomputedSnapshots = snapshots
                )
            ) {
                return true
            }

            // Priority protection: if OPEN_MANAGER_KEY shares a key ONLY with ignored triggers (e.g. key.command),
            // cancel native input so ignored triggers do not swallow the key, and arm the mod shortcut so either
            // tapping opens VisualKeybindManagerScreen on release or holding + [Any Key] triggers Force-Inspect.
            if (isOpenManagerKey &&
                ConflictDetector.shouldOpenManagerDirectly(
                    pressedKey = keyCode,
                    activeModifiers = activeModifiers,
                    allBindings = snapshots,
                    screenAllowsExecution = true,
                    isScreenOpen = isScreenOpen,
                    activeCustomModifiers = activeCustomMods,
                    openManagerBindingId = KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID
                )
            ) {
                forceClearBindingsForKey(inputKey)
                if (window != 0L) {
                    if (inputKey.type == InputConstants.Type.MOUSE && mouseButton >= 0) {
                        trackModShortcutMousePressIfMatched(window, mouseButton)
                    } else {
                        trackModShortcutKeyPressIfMatched(window, glfwKey, pressedScanCode)
                    }
                }
                return true
            }

            val smartOutcome = if (smartRulesActive) {
                ConflictDetector.findSmartRuleFilterOutcome(
                    pressedKey = keyCode,
                    activeModifiers = activeModifiers,
                    allBindings = snapshots,
                    screenAllowsExecution = true,
                    isScreenOpen = isScreenOpen,
                    activeCustomModifiers = activeCustomMods
                )
            } else {
                null
            }
            if (smartOutcome != null) {
                forceClearBindingsForKey(inputKey)
                val eligibleIgnored = ConflictDetector.collectEligibleIgnoredBindings(
                    pressedKey = keyCode,
                    activeModifier = smartOutcome.activeModifier,
                    allBindings = snapshots,
                    isScreenOpen = isScreenOpen,
                    activeCustomModifier = smartOutcome.activeCustomModifier
                )
                val (beforeOpenIgnored, onOpenIgnored, onCloseIgnored) =
                    partitionIgnoredByTiming(eligibleIgnored)

                val survivor = smartOutcome.survivingBinding
                suppressOtherMappingsOnKeyUntilRelease(
                    triggerKey = keyCode,
                    allowedMappingIds = (survivor?.let { setOf(it.id) } ?: emptySet()) +
                        onCloseIgnored.map { it.id }
                )
                dispatchIgnoredGroup(
                    bindings = beforeOpenIgnored,
                    physicalKey = keyCode,
                    scanCode = pressedScanCode,
                    modifiers = pressedModifiers,
                    parentScreen = parentScreen,
                    allowHold = true
                )
                dispatchIgnoredGroup(
                    bindings = onOpenIgnored,
                    physicalKey = keyCode,
                    scanCode = pressedScanCode,
                    modifiers = pressedModifiers,
                    parentScreen = parentScreen,
                    allowHold = true
                )

                if (survivor != null) {
                    val effectiveParent = if (parentScreen != null) {
                        mc.screen?.takeUnless { it is RadialKeybindScreen }
                    } else {
                        null
                    }
                    if (effectiveParent != null) {
                        bridge.triggerScreenBinding(
                            keyId = survivor.id,
                            conflictingKeyIds = smartOutcome.allGroupBindingIds,
                            parentScreen = effectiveParent,
                            physicalKey = keyCode,
                            scanCode = pressedScanCode,
                            modifiers = pressedModifiers
                        )
                    } else if (survivor.id == KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID) {
                        SimulatedKeyDispatcher.clearAll()
                        mc.setScreen(VisualKeybindManagerScreen(bridge))
                        return true
                    } else if (mc.screen == null) {
                        bridge.triggerSingleBinding(
                            keyId = survivor.id,
                            conflictingKeyIds = smartOutcome.allGroupBindingIds,
                            physicalKey = keyCode,
                            activeModifier = smartOutcome.activeModifier,
                            activeCustomModifier = smartOutcome.activeCustomModifier,
                            scanCode = pressedScanCode,
                            modifiers = pressedModifiers,
                            recordGrace = false,
                            forceSinglePulse = false
                        )
                        resyncMovementKeys()
                    }
                }

                dispatchIgnoredGroup(
                    bindings = onCloseIgnored,
                    physicalKey = keyCode,
                    scanCode = pressedScanCode,
                    modifiers = pressedModifiers,
                    parentScreen = parentScreen,
                    allowHold = true
                )
                return true
            }

            if (activeCustomMods.isNotEmpty()) {
                clearNonChordMappings(keyCandidates, activeCustomMods)
            }
            if (handleBlockedExternalScreenInput(
                    inputKey = inputKey,
                    parentScreen = parentScreen,
                    keyCandidates = keyCandidates,
                    externalCandidates = externalCandidates,
                    activeCustomMods = activeCustomMods,
                    pressedScanCode = pressedScanCode,
                    pressedModifiers = pressedModifiers,
                    precomputedSnapshots = snapshots,
                    precomputedActiveModifiers = activeModifiers,
                    precomputedKeyCode = keyCode
                )
            ) {
                return true
            }
            return false
        }

        val collapsedGroup = resolveSingleCollapsedGroup(
            triggerKeyCode = result.pressedKey,
            modifier = result.activeModifier,
            customModifier = result.activeCustomModifier,
            bindings = result.conflictingBindings
        )
        if (collapsedGroup != null) {
            val eligibleIgnored = ConflictDetector.collectEligibleIgnoredBindings(
                pressedKey = result.pressedKey,
                activeModifier = result.activeModifier,
                allBindings = snapshots,
                isScreenOpen = isScreenOpen,
                activeCustomModifier = result.activeCustomModifier
            )
            executeCollapsedGroupDirectly(
                mc = mc,
                groupEntry = collapsedGroup,
                allConflictingIds = snapshots.map { it.id },
                eligibleIgnored = eligibleIgnored,
                inputKey = inputKey,
                physicalKeyCode = result.pressedKey,
                activeModifier = result.activeModifier,
                activeCustomModifier = result.activeCustomModifier,
                parentScreen = parentScreen,
                pressedScanCode = pressedScanCode,
                pressedModifiers = pressedModifiers,
                recordGrace = false,
                forceSinglePulse = false
            )
            return true
        }

        if (parentScreen == null && configStore.getSelectedPresetProfile() == FirstRunPresetChoice.NONE) {
            presentFirstRunPresetOverlay(
                mc = mc,
                initialResult = result,
                inputKey = inputKey,
                pressedScanCode = pressedScanCode,
                pressedModifiers = pressedModifiers
            )
            return true
        }

        val eligibleIgnored = ConflictDetector.collectEligibleIgnoredBindings(
            pressedKey = result.pressedKey,
            activeModifier = result.activeModifier,
            allBindings = snapshots,
            isScreenOpen = isScreenOpen,
            activeCustomModifier = result.activeCustomModifier
        )
        openRadialWithIgnoredTimings(
            mc = mc,
            result = result,
            eligibleIgnored = eligibleIgnored,
            inputKey = inputKey,
            parentScreen = parentScreen,
            pressedScanCode = pressedScanCode,
            pressedModifiers = pressedModifiers
        )
        return true
    }

    private fun isExternalEntryNativelyTriggered(entry: ExternalBindEntry): Boolean {
        if (entry.isUnbound) return false
        val shiftDown = RightAltRegistry.isLeftShiftDown() || RightAltRegistry.isRightShiftDown()
        val ctrlDown = RightAltRegistry.isLeftCtrlDown() || RightAltRegistry.isRightCtrlDown()
        val altDown = RightAltRegistry.isLeftAltDown() || RightAltRegistry.isRightAltDown()
        return when (entry.standardModifier) {
            KeyModifierType.NONE -> !shiftDown && !ctrlDown && !altDown
            KeyModifierType.SHIFT -> shiftDown && !ctrlDown && !altDown
            KeyModifierType.CONTROL -> ctrlDown && !shiftDown && !altDown
            KeyModifierType.ALT -> altDown && !shiftDown && !ctrlDown
            else -> false
        }
    }

    private fun handleBlockedExternalScreenInput(
        inputKey: InputConstants.Key,
        parentScreen: Screen?,
        keyCandidates: List<KeyMapping>,
        externalCandidates: List<ExternalBindEntry>,
        activeCustomMods: Set<KeyCode>,
        pressedScanCode: Int,
        pressedModifiers: Int,
        precomputedSnapshots: List<KeyBindingSnapshot>? = null,
        precomputedActiveModifiers: Set<KeyModifierType>? = null,
        precomputedKeyCode: KeyCode? = null
    ): Boolean {
        if (parentScreen == null || externalCandidates.isEmpty()) return false
        val snapshots = precomputedSnapshots ?: bridge.snapshotBindingsForKey(inputKey, parentScreen)
        val anyNativelyActiveButBlocked = externalCandidates.any { ext ->
            if (!isExternalEntryNativelyTriggered(ext)) return@any false
            val snap = snapshots.firstOrNull { it.id == ext.id } ?: return@any false
            if (snap.isIgnored) return@any false
            val blockedByContext = !snap.isActiveInCurrentState
            val blockedBySmartRule = !snap.matchesSmartRuleInCurrentState
            val blockedByCustomChord = snap.hasCustomModifier && activeCustomMods.none {
                it.type == snap.customModifier!!.type && it.value == snap.customModifier!!.value
            }
            val blockedByRightSide = !RightAltRegistry.isModifierAndChordSatisfied(ext)
            val suppressedBySiblingMod = activeCustomMods.isNotEmpty() && !snap.hasCustomModifier
            blockedByContext || blockedBySmartRule || blockedByCustomChord || blockedByRightSide || suppressedBySiblingMod
        }
        if (!anyNativelyActiveButBlocked) return false

        val keyCode = precomputedKeyCode ?: bridge.toKeyCode(inputKey)
        val activeModifiers = precomputedActiveModifiers ?: bridge.getActiveModifiersForKey(inputKey)
        val survivor = findSingleActiveWinningBinding(
            pressedKey = keyCode,
            activeModifiers = activeModifiers,
            activeCustomModifiers = activeCustomMods,
            snapshots = snapshots
        )
        forceClearBindingsForKey(inputKey)
        dispatchAlwaysOnPressIgnoredForKey(
            inputKey = inputKey,
            activeModifier = survivor?.modifier ?: KeyModifierType.resolveActive(activeModifiers),
            activeCustomModifier = survivor?.customModifier,
            parentScreen = parentScreen,
            scanCode = pressedScanCode,
            modifiers = pressedModifiers,
            maskOpenRadialAsNull = false,
            allowHold = true
        )
        if (survivor != null) {
            bridge.triggerScreenBinding(
                keyId = survivor.id,
                conflictingKeyIds = snapshots.map { it.id },
                parentScreen = parentScreen,
                physicalKey = keyCode,
                scanCode = pressedScanCode,
                modifiers = pressedModifiers
            )
        }
        return true
    }

    private fun markPendingSoloChordTriggeredIfMatched(
        keyCandidates: List<KeyMapping>,
        externalCandidates: List<ExternalBindEntry>,
        activeCustomMods: Set<KeyCode>
    ) {
        val pending = pendingSoloRelease ?: return
        if (keyCandidates.isEmpty() && externalCandidates.isEmpty()) return

        val currentScreen = Minecraft.getInstance().screen
        val smartRulesActive = configStore.isSmartRulesEnabled()
        val hasSmartRules = smartRulesActive && (
            keyCandidates.any { configStore.getSmartRule(it.name) != null } ||
                externalCandidates.any { configStore.getSmartRule(it.id) != null }
            )
        val ruleCtx = if (hasSmartRules) {
            bridge.computeRuleContextForIds(
                keyCandidates.map { it.name } + externalCandidates.map { it.id },
                currentScreen,
                includeGroupRules = false
            )
        } else {
            null
        }

        val hasActiveCustomChord = activeCustomMods.any {
            it.type == pending.modifierKeyCode.type && it.value == pending.modifierKeyCode.value
        } && (
            keyCandidates.any { mapping ->
                RightAltRegistry.getCustomModifier(mapping)?.let { cm ->
                    cm.type == pending.modifierKeyCode.type && cm.value == pending.modifierKeyCode.value
                } == true &&
                    RightAltRegistry.isCompatibleWithCurrentScreen(mapping) &&
                    (!hasSmartRules || bridge.toSnapshot(mapping, currentScreen, ruleCtx).matchesSmartRuleInCurrentState)
            } || externalCandidates.any { ext ->
                RightAltRegistry.getCustomModifier(ext)?.let { cm ->
                    cm.type == pending.modifierKeyCode.type && cm.value == pending.modifierKeyCode.value
                } == true &&
                    RightAltRegistry.isCompatibleWithCurrentScreen(ext) &&
                    (!hasSmartRules || bridge.toSnapshot(ext, currentScreen, ruleCtx).matchesSmartRuleInCurrentState)
            }
            )

        val hasActiveNativeModifierBinding = keyCandidates.any { mapping ->
            !configStore.isIgnored(mapping.name) &&
                RightAltRegistry.getCustomModifier(mapping) == null &&
                RightAltRegistry.mappingMatchesPhysicalModifier(mapping, pending.modifierKey) &&
                RightAltRegistry.isCompatibleWithCurrentScreen(mapping) &&
                (!hasSmartRules || bridge.toSnapshot(mapping, currentScreen, ruleCtx).matchesSmartRuleInCurrentState)
        } || externalCandidates.any { ext ->
            !configStore.isIgnored(ext.id) &&
                RightAltRegistry.getCustomModifier(ext) == null &&
                RightAltRegistry.externalEntryMatchesPhysicalModifier(ext, pending.modifierKey) &&
                RightAltRegistry.isCompatibleWithCurrentScreen(ext) &&
                (!hasSmartRules || bridge.toSnapshot(ext, currentScreen, ruleCtx).matchesSmartRuleInCurrentState)
        }

        if (hasActiveCustomChord || hasActiveNativeModifierBinding) {
            pending.chordTriggeredWhileHeld = true
            clearKeyMappingDownState(pending.modifierKey)
        }
    }

    private fun tryArmPendingSoloModifierRelease(
        inputKey: InputConstants.Key,
        previousScreen: Screen?,
        pressedScanCode: Int,
        pressedModifiers: Int,
        activeCustomMods: Set<KeyCode>,
        existingCandidates: List<KeyMapping>,
        existingExternalCandidates: List<ExternalBindEntry> = emptyList(),
        precomputedKeyCode: KeyCode? = null,
        precomputedActiveModifiers: Set<KeyModifierType>? = null,
        precomputedSnapshots: List<org.ian.easykeybind.core.model.KeyBindingSnapshot>? = null
    ): Boolean {
        if (existingCandidates.isEmpty() && existingExternalCandidates.isEmpty()) return false
        if (isAllowedMovementInputKey(inputKey)) return false
        if (pendingSoloRelease?.modifierKey == inputKey) return false

        val keyCode = precomputedKeyCode ?: bridge.toKeyCode(inputKey)
        val hasCustomChords = RightAltRegistry.hasActiveCustomChordsForModifier(keyCode)
        val hasNativeModTargets = RightAltRegistry.hasActiveBindingsUsingPhysicalModifier(inputKey, previousScreen)
        if (!hasCustomChords && !hasNativeModTargets) return false

        val chordIds = if (hasCustomChords) RightAltRegistry.getActiveBindingIdsUsingCustomModifier(keyCode) else emptyList()
        if (!hasNativeModTargets && chordIds.isEmpty()) return false

        val parentScreen = previousScreen?.takeUnless { it is RadialKeybindScreen }
        val isScreenOpen = parentScreen != null
        val snapshots = precomputedSnapshots ?: applyGroupSmartRulesToSnapshots(
            pressedKey = keyCode,
            snapshots = bridge.snapshotBindingsForKey(inputKey, previousScreen),
            currentScreen = previousScreen
        )
        val smartRulesActive = configStore.isSmartRulesEnabled()
        val hasChordSmartRules = smartRulesActive && chordIds.any { configStore.getSmartRule(it) != null }
        val ruleCtx = if (hasChordSmartRules) {
            bridge.computeRuleContextForIds(chordIds, previousScreen, includeGroupRules = false)
        } else {
            null
        }
        val chordSnapshots = chordIds.mapNotNull { id ->
            KeyBindingIndex.getById(id)?.let { mapping -> bridge.toSnapshot(mapping, previousScreen, ruleCtx) }
                ?: ExternalBindRegistry.getById(id)?.let { ext -> bridge.toSnapshot(ext, previousScreen, ruleCtx) }
        }
        val activeModifiers = precomputedActiveModifiers ?: bridge.getActiveModifiersForKey(inputKey)

        val soloTarget = ConflictDetector.findDeferrableSoloModifierTarget(
            pressedKey = keyCode,
            activeModifiers = activeModifiers,
            allBindings = snapshots + chordSnapshots,
            screenAllowsExecution = true,
            isScreenOpen = isScreenOpen,
            activeCustomModifiers = activeCustomMods,
            hasActiveModifierBindings = hasCustomChords || hasNativeModTargets
        ) ?: return false

        val resolvedSolo = KeyBindingIndex.getById(soloTarget.id) ?: bridge.findKeyMapping(soloTarget.id)
        pendingSoloRelease = PendingSoloReleaseState(
            modifierKey = inputKey,
            modifierKeyCode = keyCode,
            soloMappingId = soloTarget.id,
            soloMapping = resolvedSolo,
            siblingIds = snapshots.map { it.id },
            scanCode = pressedScanCode,
            modifiers = pressedModifiers,
            isScreenOpen = isScreenOpen,
            targetScreen = parentScreen,
            chordTriggeredWhileHeld = false
        )
        clearKeyMappingDownState(inputKey)
        if (resolvedSolo != null &&
            resolvedSolo !== EasyKeybind.OPEN_MANAGER_KEY &&
            isPendingSoloHoldMapping(resolvedSolo)
        ) {
            (resolvedSolo as KeyMappingAccessor).`easykeybind$setIsDown`(true)
        }
        dispatchAlwaysOnPressIgnoredForKey(
            inputKey = inputKey,
            activeModifier = KeyModifierType.resolveActive(activeModifiers),
            activeCustomModifier = null,
            parentScreen = parentScreen,
            scanCode = pressedScanCode,
            modifiers = pressedModifiers,
            maskOpenRadialAsNull = false,
            allowHold = true
        )
        if (Minecraft.getInstance().screen !== previousScreen) {
            pendingSoloRelease = null
        }
        return true
    }

    private fun clearNonChordMappings(candidates: List<KeyMapping>, activeCustomMods: Set<KeyCode>) {
        for (mapping in candidates) {
            val cm = RightAltRegistry.getCustomModifier(mapping)
            val isActiveChord = cm != null && activeCustomMods.any { it.type == cm.type && it.value == cm.value }
            if (!isActiveChord) {
                val accessor = mapping as KeyMappingAccessor
                accessor.`easykeybind$setIsDown`(false)
                accessor.`easykeybind$setClickCount`(0)
            }
        }
    }
}
