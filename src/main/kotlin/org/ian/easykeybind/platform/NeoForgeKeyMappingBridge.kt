package org.ian.easykeybind.platform

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.options.OptionsScreen
import net.minecraft.client.gui.screens.options.controls.ControlsScreen
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen
import net.minecraft.network.chat.Component
import net.neoforged.fml.ModList
import net.neoforged.neoforge.client.settings.IKeyConflictContext
import net.neoforged.neoforge.client.settings.KeyConflictContext
import net.neoforged.neoforge.client.settings.KeyModifier
import org.ian.easykeybind.client.ui.RadialKeybindScreen
import org.ian.easykeybind.core.config.KeybindConfigStore
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyContextType
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.core.model.KeyModifierType
import org.lwjgl.glfw.GLFW
import java.util.concurrent.ConcurrentHashMap

class NeoForgeKeyMappingBridge(
    private val configStore: KeybindConfigStore
) : KeybindPlatformBridge {

    private data class ModEntry(
        val modId: String,
        val displayName: String,
        val normalizedName: String
    )

    private val modOwnerCache = ConcurrentHashMap<String, Pair<String, String>>()
    private val ignoredGenericTokens = setOf(
        "key", "keys", "keybind", "keybinds", "keybinding", "keybindings",
        "category", "categories", "itemgroup", "gui", "desc", "description",
        "open", "toggle", "action", "misc", "general", "controls"
    )

    private val vanillaCategories = setOf(
        KeyMapping.CATEGORY_MOVEMENT,
        KeyMapping.CATEGORY_MISC,
        KeyMapping.CATEGORY_MULTIPLAYER,
        KeyMapping.CATEGORY_GAMEPLAY,
        KeyMapping.CATEGORY_INVENTORY,
        KeyMapping.CATEGORY_INTERFACE,
        KeyMapping.CATEGORY_CREATIVE
    )

    private val vanillaKeys = setOf(
        "key.forward", "key.back", "key.left", "key.right", "key.jump",
        "key.sneak", "key.sprint", "key.attack", "key.use", "key.drop",
        "key.inventory", "key.chat", "key.playerlist", "key.pickItem",
        "key.command", "key.screenshot", "key.togglePerspective",
        "key.smoothCamera", "key.fullscreen", "key.spectatorOutlines",
        "key.swapOffhand", "key.saveToolbarActivator", "key.loadToolbarActivator",
        "key.advancements", "key.socialInteractions", "key.quickActions"
    )

    private val loadedModsSorted: List<ModEntry> by lazy {
        ModList.get().mods
            .filter { it.modId != "minecraft" && it.modId != "neoforge" }
            .map { info ->
                ModEntry(
                    modId = info.modId.lowercase(),
                    displayName = info.displayName,
                    normalizedName = normalizeAlphaNum(info.displayName)
                )
            }
            .sortedByDescending { it.modId.length }
    }

    override fun snapshotAllBindings(): List<KeyBindingSnapshot> {
        val mc = Minecraft.getInstance()
        val currentScreen = mc.screen
        val mappings = mc.options.keyMappings
        return mappings.map { toSnapshot(it, currentScreen) }
    }

    override fun getDiscoveredMouseButtons(): Set<Int> {
        return KeyConflictResolver.getDiscoveredMouseButtons()
    }

    fun snapshotBindingsForKey(
        inputKey: InputConstants.Key,
        currentScreen: Screen? = Minecraft.getInstance().screen
    ): List<KeyBindingSnapshot> {
        val mappings = KeyBindingIndex.getByKey(inputKey)
        if (mappings.isEmpty()) return emptyList()
        return mappings.map { toSnapshot(it, currentScreen) }
    }

    fun toSnapshot(mapping: KeyMapping, currentScreen: Screen? = Minecraft.getInstance().screen): KeyBindingSnapshot {
        val (modId, modDisplay) = resolveModOwner(mapping)
        val customMod = RightAltRegistry.getCustomModifier(mapping)
        val effectiveModifier = if (customMod != null) KeyModifierType.NONE else resolveEffectiveModifier(mapping)
        val conflictContext = mapping.keyConflictContext
        val contextType = mapContext(conflictContext)
        val contextLabel = mapContextLabel(conflictContext)

        val mc = Minecraft.getInstance()
        val isContainerCloseException = currentScreen is AbstractContainerScreen<*> &&
            currentScreen.focused !is EditBox &&
            mapping === mc.options.keyInventory

        val isActive = if (currentScreen != null) {
            isContainerCloseException || contextType != KeyContextType.IN_GAME
        } else {
            contextType != KeyContextType.GUI
        }

        val defaultKeyCode = toKeyCode(mapping.defaultKey)
        val isAtDefault = mapping.isDefault &&
            RightAltRegistry.getRequiredRightSideModifier(mapping) == null &&
            customMod == null

        return KeyBindingSnapshot(
            id = mapping.name,
            categoryId = mapping.category,
            modId = modId,
            modDisplayName = modDisplay,
            key = toKeyCode(mapping.key),
            modifier = effectiveModifier,
            context = contextType,
            contextLabel = contextLabel,
            isActiveInCurrentState = isActive,
            isIgnored = configStore.isIgnored(mapping.name),
            isDefault = isAtDefault,
            allowWhenScreenOpen = isContainerCloseException,
            defaultKey = defaultKeyCode,
            customModifier = customMod
        )
    }

    fun findKeyMapping(keyId: String): KeyMapping? {
        return KeyBindingIndex.getById(keyId)
            ?: Minecraft.getInstance().options.keyMappings.firstOrNull { it.name == keyId }
    }

    fun findDefaultBindingsForKey(keyCode: KeyCode): List<KeyBindingSnapshot> {
        if (keyCode.isUnknown) return emptyList()
        val mc = Minecraft.getInstance()
        val currentScreen = mc.screen
        return KeyBindingIndex.getByDefaultKey(toInputKey(keyCode))
            .map { toSnapshot(it, currentScreen) }
    }

    override fun unbind(keyId: String) {
        val mapping = findKeyMapping(keyId) ?: return
        mapping.setKeyModifierAndCode(KeyModifier.NONE, InputConstants.UNKNOWN)
        RightAltRegistry.setRightSideModifier(keyId, null)
        RightAltRegistry.setCustomModifier(keyId, null)
        commitOptionsChange()
    }

    override fun setExclusive(keepKeyId: String, conflictingKeyIds: List<String>) {
        var changed = false
        for (otherId in conflictingKeyIds) {
            if (otherId == keepKeyId) continue
            val mapping = findKeyMapping(otherId) ?: continue
            mapping.setKeyModifierAndCode(KeyModifier.NONE, InputConstants.UNKNOWN)
            RightAltRegistry.setRightSideModifier(otherId, null)
            RightAltRegistry.setCustomModifier(otherId, null)
            changed = true
        }
        if (changed) {
            commitOptionsChange()
        }
    }

    override fun rebind(keyId: String, key: KeyCode, modifier: KeyModifierType, customModifier: KeyCode?) {
        val mapping = findKeyMapping(keyId) ?: return
        applyRebindInternal(mapping, key, modifier, customModifier)
        commitOptionsChange()
    }

    override fun moveOrSwapKeyBindings(
        sourceKey: KeyCode,
        targetKey: KeyCode,
        modifier: KeyModifierType,
        swap: Boolean,
        customModifier: KeyCode?
    ) {
        if (sourceKey.isUnknown || targetKey.isUnknown) return
        if (sourceKey.type == targetKey.type && sourceKey.value == targetKey.value) return
        val cleanCustom = customModifier?.takeUnless { it.isUnknown }
        if (cleanCustom != null && cleanCustom.type == targetKey.type && cleanCustom.value == targetKey.value) {
            return
        }

        val srcInputKey = toInputKey(sourceKey)
        val dstInputKey = toInputKey(targetKey)
        val sourceMappings = KeyBindingIndex.getByKey(srcInputKey)
            .filter { matchesModifierFilter(it, modifier, cleanCustom) }
        if (sourceMappings.isEmpty()) return

        val targetMappings = if (swap) {
            KeyBindingIndex.getByKey(dstInputKey)
                .filter { matchesModifierFilter(it, modifier, cleanCustom) }
        } else {
            emptyList()
        }

        for (mapping in sourceMappings) {
            applyRebindInternal(mapping, targetKey, modifier, cleanCustom)
        }
        for (mapping in targetMappings) {
            applyRebindInternal(mapping, sourceKey, modifier, cleanCustom)
        }
        commitOptionsChange()
    }

    override fun restoreDefaultsForKey(key: KeyCode): Int {
        if (key.isUnknown) return 0
        val mcKey = toInputKey(key)
        var restored = 0
        for (mapping in KeyBindingIndex.getByDefaultKey(mcKey)) {
            mapping.setToDefault()
            RightAltRegistry.setRightSideModifier(mapping.name, null)
            RightAltRegistry.setCustomModifier(mapping.name, null)
            restored++
        }
        if (restored > 0) {
            commitOptionsChange()
        }
        return restored
    }

    override fun unbindAllForKey(key: KeyCode, modifier: KeyModifierType, customModifier: KeyCode?): Int {
        if (key.isUnknown) return 0
        val cleanCustom = customModifier?.takeUnless { it.isUnknown }
        val mcKey = toInputKey(key)
        var unbound = 0
        for (mapping in KeyBindingIndex.getByKey(mcKey)) {
            if (matchesModifierFilter(mapping, modifier, cleanCustom)) {
                mapping.setKeyModifierAndCode(KeyModifier.NONE, InputConstants.UNKNOWN)
                RightAltRegistry.setRightSideModifier(mapping.name, null)
                RightAltRegistry.setCustomModifier(mapping.name, null)
                unbound++
            }
        }
        if (unbound > 0) {
            commitOptionsChange()
        }
        return unbound
    }

    override fun applyBatchRebinds(rebinds: List<RebindSpec>) {
        if (rebinds.isEmpty()) return
        var changed = false
        for (spec in rebinds) {
            val mapping = findKeyMapping(spec.keyId) ?: continue
            applyRebindInternal(mapping, spec.key, spec.modifier, spec.customModifier)
            changed = true
        }
        if (changed) {
            commitOptionsChange()
        }
    }

    private fun applyRebindInternal(
        mapping: KeyMapping,
        key: KeyCode,
        modifier: KeyModifierType,
        customModifier: KeyCode? = null
    ) {
        val mcKey = toInputKey(key)
        val cleanCustom = customModifier?.takeUnless {
            it.isUnknown || (it.type == key.type && it.value == key.value)
        }
        if (cleanCustom != null && !key.isUnknown) {
            mapping.setKeyModifierAndCode(KeyModifier.NONE, mcKey)
            RightAltRegistry.setRightSideModifier(mapping.name, null)
            RightAltRegistry.setCustomModifier(mapping.name, cleanCustom)
            return
        }

        val neoModifier = when (modifier) {
            KeyModifierType.NONE -> KeyModifier.NONE
            KeyModifierType.SHIFT, KeyModifierType.RIGHT_SHIFT -> KeyModifier.SHIFT
            KeyModifierType.CONTROL, KeyModifierType.RIGHT_CONTROL -> KeyModifier.CONTROL
            KeyModifierType.ALT, KeyModifierType.RIGHT_ALT -> KeyModifier.ALT
        }
        mapping.setKeyModifierAndCode(neoModifier, mcKey)
        RightAltRegistry.setCustomModifier(mapping.name, null)
        RightAltRegistry.setRightSideModifier(mapping.name, if (key.isUnknown) null else modifier)
    }

    override fun resetToDefault(keyId: String) {
        val mapping = findKeyMapping(keyId) ?: return
        mapping.setToDefault()
        RightAltRegistry.setRightSideModifier(keyId, null)
        RightAltRegistry.setCustomModifier(keyId, null)
        commitOptionsChange()
    }

    override fun toggleIgnored(keyId: String): Boolean {
        DoubleTapGraceTracker.clear()
        KeyConflictResolver.clearRememberedChoices()
        return configStore.toggleIgnored(keyId)
    }

    override fun setIgnored(keyId: String, ignored: Boolean) {
        DoubleTapGraceTracker.clear()
        KeyConflictResolver.clearRememberedChoices()
        configStore.setIgnored(keyId, ignored)
    }

    override fun unignoreAll(keyIds: List<String>) {
        if (keyIds.isEmpty()) return
        DoubleTapGraceTracker.clear()
        KeyConflictResolver.clearRememberedChoices()
        configStore.setIgnoredBatch(keyIds, false)
    }

    override fun isIgnored(keyId: String): Boolean {
        return configStore.isIgnored(keyId)
    }

    override fun isCombatScrollMode(): Boolean {
        return configStore.isCombatScrollMode()
    }

    override fun toggleCombatScrollMode(): Boolean {
        return configStore.toggleCombatScrollMode()
    }

    override fun isRememberChoice(): Boolean {
        return configStore.isRememberChoice()
    }

    override fun toggleRememberChoice(): Boolean {
        val enabled = configStore.toggleRememberChoice()
        if (!enabled) {
            DoubleTapGraceTracker.clear()
        }
        return enabled
    }

    override fun getRememberedSliceIndex(key: KeyCode, sliceCount: Int): Int? {
        return KeyConflictResolver.getRememberedSliceIndex(toInputKey(key), sliceCount)
    }

    override fun recordRememberedSliceIndex(key: KeyCode, sliceIndex: Int) {
        KeyConflictResolver.recordLastSelectedIndex(toInputKey(key), sliceIndex)
    }

    override fun resetAllModSettings() {
        DoubleTapGraceTracker.clear()
        KeyConflictResolver.clearRememberedChoices()
        configStore.resetAllToDefaults(snapshotAllBindings())
    }

    override fun triggerSingleBinding(
        keyId: String,
        conflictingKeyIds: List<String>,
        physicalKey: KeyCode,
        activeModifier: KeyModifierType,
        activeCustomModifier: KeyCode?,
        scanCode: Int,
        modifiers: Int,
        recordGrace: Boolean
    ) {
        val target = findKeyMapping(keyId) ?: return
        val conflictingMappings = conflictingKeyIds.mapNotNull { findKeyMapping(it) }
            .ifEmpty { listOf(target) }

        if (recordGrace) {
            DoubleTapGraceTracker.recordChoice(
                key = physicalKey,
                modifier = activeModifier,
                targetMapping = target,
                conflictingMappings = conflictingMappings,
                customModifier = activeCustomModifier
            )
        }

        SimulatedKeyDispatcher.triggerImmediateIsolated(
            targetMapping = target,
            allConflictingMappings = conflictingMappings,
            physicalKey = physicalKey,
            scanCode = scanCode,
            modifiers = modifiers
        )
    }

    override fun triggerScreenBinding(
        keyId: String,
        conflictingKeyIds: List<String>,
        parentScreen: Any,
        physicalKey: KeyCode,
        scanCode: Int,
        modifiers: Int
    ) {
        val screen = parentScreen as? Screen ?: return
        val target = findKeyMapping(keyId) ?: return
        val conflictingMappings = conflictingKeyIds.mapNotNull { findKeyMapping(it) }
            .ifEmpty { listOf(target) }
        SimulatedKeyDispatcher.triggerInScreen(
            targetMapping = target,
            allConflictingMappings = conflictingMappings,
            parentScreen = screen,
            physicalKey = physicalKey,
            scanCode = scanCode,
            modifiers = modifiers
        )
    }

    fun commitOptionsChange() {
        DoubleTapGraceTracker.clear()
        KeyConflictResolver.clearRememberedChoices()
        KeyMapping.resetMapping()
        Minecraft.getInstance().options.save()
    }

    fun getActiveModifiers(): Set<KeyModifierType> {
        val mc = Minecraft.getInstance()
        val window = mc.window?.window ?: 0L
        val active = mutableSetOf<KeyModifierType>()
        if (window != 0L) {
            if (InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_ALT)) {
                active += KeyModifierType.RIGHT_ALT
            }
            if (InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_ALT)) {
                active += KeyModifierType.ALT
            }
            if (InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_SHIFT)) {
                active += KeyModifierType.RIGHT_SHIFT
            }
            if (InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_SHIFT)) {
                active += KeyModifierType.SHIFT
            }
            if (InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_CONTROL)) {
                active += KeyModifierType.RIGHT_CONTROL
            }
            if (InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_CONTROL) &&
                !KeyConflictResolver.isSyntheticLeftCtrlActive()
            ) {
                active += KeyModifierType.CONTROL
            }
        }
        return active
    }

    fun getActiveModifiersForKey(inputKey: InputConstants.Key): Set<KeyModifierType> {
        val active = getActiveModifiers().toMutableSet()
        val mappings = KeyBindingIndex.getByKey(inputKey)
        if (KeyModifierType.RIGHT_SHIFT in active && KeyModifierType.SHIFT !in active) {
            if (mappings.none {
                    RightAltRegistry.getRequiredRightSideModifier(it) == KeyModifierType.RIGHT_SHIFT &&
                        RightAltRegistry.isCompatibleWithCurrentScreen(it)
                }
            ) {
                active += KeyModifierType.SHIFT
            }
        }
        if (KeyModifierType.RIGHT_CONTROL in active && KeyModifierType.CONTROL !in active) {
            if (mappings.none {
                    RightAltRegistry.getRequiredRightSideModifier(it) == KeyModifierType.RIGHT_CONTROL &&
                        RightAltRegistry.isCompatibleWithCurrentScreen(it)
                }
            ) {
                active += KeyModifierType.CONTROL
            }
        }
        if (KeyModifierType.RIGHT_ALT in active && KeyModifierType.ALT !in active) {
            if (mappings.none {
                    RightAltRegistry.getRequiredRightSideModifier(it) == KeyModifierType.RIGHT_ALT &&
                        RightAltRegistry.isCompatibleWithCurrentScreen(it)
                }
            ) {
                active += KeyModifierType.ALT
            }
        }
        return active
    }

    fun screenAllowsExecution(screen: Screen?): Boolean {
        if (screen == null) return true
        if (screen is RadialKeybindScreen ||
            screen is org.ian.easykeybind.client.ui.VisualKeybindManagerScreen ||
            screen is KeyBindsScreen ||
            screen is OptionsScreen ||
            screen is ControlsScreen
        ) {
            return false
        }
        if (screen.focused is EditBox) return false
        return true
    }

    fun toKeyCode(key: InputConstants.Key): KeyCode {
        if (key == InputConstants.UNKNOWN || key.value < 0) return KeyCode.UNKNOWN
        val type = when (key.type) {
            InputConstants.Type.KEYSYM -> KeyInputType.KEYBOARD
            InputConstants.Type.SCANCODE -> KeyInputType.SCANCODE
            InputConstants.Type.MOUSE -> KeyInputType.MOUSE
        }
        val displayLabel = org.ian.easykeybind.client.ui.KeyboardKeyInfoResolver.safeGetInputKeyDisplayName(key)
        return KeyCode(
            type = type,
            value = key.value,
            nameKey = key.name,
            displayLabel = displayLabel
        )
    }

    fun toInputKey(key: KeyCode): InputConstants.Key {
        if (key.isUnknown) return InputConstants.UNKNOWN
        val type = when (key.type) {
            KeyInputType.KEYBOARD -> InputConstants.Type.KEYSYM
            KeyInputType.SCANCODE -> InputConstants.Type.SCANCODE
            KeyInputType.MOUSE -> InputConstants.Type.MOUSE
        }
        return type.getOrCreate(key.value)
    }

    private fun matchesModifierFilter(
        mapping: KeyMapping,
        modifier: KeyModifierType,
        customModifier: KeyCode?
    ): Boolean {
        val mappingCustom = RightAltRegistry.getCustomModifier(mapping)
        return if (customModifier != null && !customModifier.isUnknown) {
            mappingCustom != null &&
                mappingCustom.type == customModifier.type &&
                mappingCustom.value == customModifier.value
        } else {
            mappingCustom == null && resolveEffectiveModifier(mapping) == modifier
        }
    }

    private fun resolveEffectiveModifier(mapping: KeyMapping): KeyModifierType {
        RightAltRegistry.getRequiredRightSideModifier(mapping)?.let { return it }
        return when (mapping.keyModifier) {
            KeyModifier.NONE -> KeyModifierType.NONE
            KeyModifier.SHIFT -> KeyModifierType.SHIFT
            KeyModifier.CONTROL -> KeyModifierType.CONTROL
            KeyModifier.ALT -> KeyModifierType.ALT
        }
    }

    private fun mapContext(ctx: IKeyConflictContext): KeyContextType {
        return when (ctx) {
            KeyConflictContext.IN_GAME -> KeyContextType.IN_GAME
            KeyConflictContext.GUI -> KeyContextType.GUI
            KeyConflictContext.UNIVERSAL -> KeyContextType.UNIVERSAL
            else -> {
                val conflictsInGame = ctx.conflicts(KeyConflictContext.IN_GAME)
                val conflictsGui = ctx.conflicts(KeyConflictContext.GUI)
                when {
                    conflictsInGame && !conflictsGui -> KeyContextType.IN_GAME
                    conflictsGui && !conflictsInGame -> KeyContextType.GUI
                    else -> KeyContextType.UNIVERSAL
                }
            }
        }
    }

    private fun mapContextLabel(ctx: IKeyConflictContext): String {
        return when (ctx) {
            KeyConflictContext.IN_GAME -> "IN_GAME"
            KeyConflictContext.GUI -> "GUI"
            KeyConflictContext.UNIVERSAL -> "UNIVERSAL"
            else -> ctx::class.java.simpleName.ifBlank { "CUSTOM" }
        }
    }

    private fun resolveModOwner(mapping: KeyMapping): Pair<String, String> {
        return modOwnerCache.computeIfAbsent(mapping.name) {
            detectModOwner(mapping)
        }
    }

    private fun detectModOwner(mapping: KeyMapping): Pair<String, String> {
        val name = mapping.name.lowercase()
        val category = mapping.category.lowercase()

        if (name in vanillaKeys || name.startsWith("key.hotbar.") || category in vanillaCategories) {
            return "minecraft" to "Minecraft"
        }

        val tokens = (name.split('.', ':', '/', '_', '-') + category.split('.', ':', '/', '_', '-'))
            .map { it.trim() }
            .filter { it.length >= 2 && it !in ignoredGenericTokens }

        // 1. Exact modId match on tokens
        for (mod in loadedModsSorted) {
            if (mod.modId in tokens) {
                return mod.modId to mod.displayName
            }
        }

        // 2. Normalized modId or displayName match against category / name
        val normName = normalizeAlphaNum(name)
        val normCat = normalizeAlphaNum(category)
        val translatedCat = normalizeAlphaNum(Component.translatable(mapping.category).string)

        for (mod in loadedModsSorted) {
            val normId = normalizeAlphaNum(mod.modId)
            if (normId.length >= 3 && (normName.contains(normId) || normCat.contains(normId) || translatedCat.contains(normId))) {
                return mod.modId to mod.displayName
            }
            if (mod.normalizedName.length >= 4 && (normCat.contains(mod.normalizedName) || translatedCat.contains(mod.normalizedName))) {
                return mod.modId to mod.displayName
            }
        }

        if (name.startsWith("key.") && category.startsWith("key.categories.")) {
            val guess = category.removePrefix("key.categories.")
            val matched = loadedModsSorted.firstOrNull { it.modId.startsWith(guess) || guess.startsWith(it.modId) }
            if (matched != null) return matched.modId to matched.displayName
        }

        val fallbackLabel = Component.translatable(mapping.category).string
            .ifBlank { "Mod" }
        return "unknown" to fallbackLabel
    }

    private fun normalizeAlphaNum(input: String): String =
        input.lowercase().replace(Regex("[^a-z0-9]"), "")
}
