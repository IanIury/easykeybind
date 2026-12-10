package org.ian.easykeybind.platform

import org.ian.easykeybind.core.model.ActionGroupDefinition
import org.ian.easykeybind.core.model.ContextOverrideMode
import org.ian.easykeybind.core.model.FirstRunPresetChoice
import org.ian.easykeybind.core.model.IgnoreExecutionTiming
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyModifierType
import org.ian.easykeybind.core.model.PlayerRuleContext
import org.ian.easykeybind.core.model.RadialEntry
import org.ian.easykeybind.core.model.ScreenDescriptor
import org.ian.easykeybind.core.model.SmartRuleCondition
import org.ian.easykeybind.core.theme.ResolvedUiThemeProfile
import org.ian.easykeybind.core.theme.ThemeCustomizationState
import org.ian.easykeybind.core.theme.UiThemeProfile

data class RebindSpec(
    val keyId: String,
    val key: KeyCode,
    val modifier: KeyModifierType,
    val customModifier: KeyCode? = null
)

/**
 * Version-agnostic platform abstraction separating core/UI workflows from NeoForge/Minecraft APIs
 * to keep future ports (e.g. 1.21.1 -> 26.x) localized to the platform/ package.
 */
interface KeybindPlatformBridge {
    fun snapshotAllBindings(): List<KeyBindingSnapshot>
    fun currentKnownBindingIds(): Set<String>
    fun getDiscoveredMouseButtons(): Set<Int>
    fun unbind(keyId: String)
    fun setExclusive(keepKeyId: String, conflictingKeyIds: List<String>)
    fun rebind(keyId: String, key: KeyCode, modifier: KeyModifierType, customModifier: KeyCode? = null)
    fun resetToDefault(keyId: String)
    fun toggleIgnored(keyId: String): Boolean
    fun setIgnored(keyId: String, ignored: Boolean)
    fun setIgnoredWithTiming(keyId: String, ignored: Boolean, timing: IgnoreExecutionTiming)
    fun setIgnoreTiming(keyId: String, timing: IgnoreExecutionTiming)
    fun getIgnoreTiming(keyId: String): IgnoreExecutionTiming
    fun setIgnoredWithTimingBatch(keyIds: List<String>, ignored: Boolean, timing: IgnoreExecutionTiming)
    fun unignoreAll(keyIds: List<String>)
    fun isIgnored(keyId: String): Boolean
    fun getContextOverride(keyId: String): ContextOverrideMode
    fun setContextOverride(keyId: String, mode: ContextOverrideMode)
    fun getSmartRule(keyId: String): SmartRuleCondition?
    fun getSmartRulesSnapshot(): Map<String, SmartRuleCondition>
    fun setSmartRule(keyId: String, rule: SmartRuleCondition?)
    fun collectHiddenBindingIdsByGroupSmartRules(
        triggerKey: String,
        bindings: List<KeyBindingSnapshot>,
        ruleContext: PlayerRuleContext? = null
    ): Set<String>
    fun getCurrentRuleContext(): PlayerRuleContext
    fun getRecentScreens(): List<ScreenDescriptor>
    fun getSelectedPresetProfile(): FirstRunPresetChoice
    fun setSelectedPresetProfile(choice: FirstRunPresetChoice)
    fun applyRecommendedPreset(): Int
    fun saveCurrentPreset(name: String): String
    fun loadSavedPreset(name: String): Int?
    fun deleteSavedPreset(name: String): Boolean
    fun listSavedPresets(): List<String>
    fun exportCurrentPresetJson(name: String = "Exported Preset"): String
    fun importPresetFromJson(json: String): Int?
    fun getPresetsDirectoryPath(): String
    fun getAvailableThemes(): List<UiThemeProfile>
    fun getThemeCustomizationState(): ThemeCustomizationState
    fun getResolvedActiveTheme(): ResolvedUiThemeProfile
    fun selectTheme(themeId: String): ResolvedUiThemeProfile
    fun updateThemeCustomization(state: ThemeCustomizationState): ResolvedUiThemeProfile
    fun resetThemeOverrides(): ResolvedUiThemeProfile
    fun saveCustomTheme(displayName: String): UiThemeProfile
    fun reloadThemes(): List<UiThemeProfile>
    fun getThemesDirectoryPath(): String
    fun hasCustomThemeAssets(themeId: String): Boolean
    fun isCombatScrollMode(): Boolean
    fun toggleCombatScrollMode(): Boolean
    fun isRememberChoice(): Boolean
    fun toggleRememberChoice(): Boolean
    fun isSmartRulesEnabled(): Boolean
    fun setSmartRulesEnabled(enabled: Boolean)
    fun toggleSmartRulesEnabled(): Boolean
    fun isAutoGroupSameModDefaultKey(): Boolean
    fun toggleAutoGroupSameModDefaultKey(): Boolean
    fun getRememberedSliceIndex(key: KeyCode, sliceCount: Int): Int?
    fun recordRememberedSliceIndex(key: KeyCode, sliceIndex: Int)
    fun getRememberedChoice(triggerKey: String): String?
    fun recordRememberedChoice(
        triggerKey: String,
        choiceId: String,
        legacyKey: KeyCode = KeyCode.UNKNOWN,
        legacySliceIndex: Int = -1
    )
    fun getCustomSliceOrder(triggerKey: String): List<String>
    fun setCustomSliceOrder(triggerKey: String, orderedIds: List<String>)
    fun getActionGroups(triggerKey: String): List<ActionGroupDefinition>
    fun resolveRadialEntries(triggerKey: String, bindings: List<KeyBindingSnapshot>): List<RadialEntry>
    fun mergeRadialEntriesIntoGroup(
        triggerKey: String,
        sourceEntry: RadialEntry,
        targetEntry: RadialEntry,
        visibleEntryIds: List<String> = emptyList()
    ): ActionGroupDefinition?
    fun saveOrUpdateCustomGroup(
        triggerKey: String,
        group: ActionGroupDefinition,
        suppressAutoSignatures: Collection<String> = emptyList()
    )
    fun ungroupRadialEntry(triggerKey: String, entry: RadialEntry)
    fun resetAllModSettings()
    fun moveOrSwapKeyBindings(
        sourceKey: KeyCode,
        targetKey: KeyCode,
        modifier: KeyModifierType,
        swap: Boolean,
        customModifier: KeyCode? = null
    )
    fun restoreDefaultsForKey(key: KeyCode): Int
    fun unbindAllForKey(key: KeyCode, modifier: KeyModifierType, customModifier: KeyCode? = null): Int
    fun applyBatchRebinds(rebinds: List<RebindSpec>)
    fun triggerSingleBinding(
        keyId: String,
        conflictingKeyIds: List<String>,
        physicalKey: KeyCode,
        activeModifier: KeyModifierType = KeyModifierType.NONE,
        activeCustomModifier: KeyCode? = null,
        scanCode: Int = 0,
        modifiers: Int = 0,
        recordGrace: Boolean = true,
        forceSinglePulse: Boolean = false,
        holdPhysicalKey: KeyCode = physicalKey
    )
    fun triggerGroupBinding(
        orderedKeyIds: List<String>,
        conflictingKeyIds: List<String>,
        physicalKey: KeyCode,
        activeModifier: KeyModifierType = KeyModifierType.NONE,
        activeCustomModifier: KeyCode? = null,
        scanCode: Int = 0,
        modifiers: Int = 0,
        recordGrace: Boolean = true,
        forceSinglePulse: Boolean = false,
        holdPhysicalKey: KeyCode = physicalKey
    )
    fun triggerScreenBinding(
        keyId: String,
        conflictingKeyIds: List<String>,
        parentScreen: Any,
        physicalKey: KeyCode,
        scanCode: Int,
        modifiers: Int
    )
    fun triggerGroupScreenBinding(
        orderedKeyIds: List<String>,
        conflictingKeyIds: List<String>,
        parentScreen: Any,
        physicalKey: KeyCode,
        scanCode: Int,
        modifiers: Int
    )
    fun triggerIgnoredBindings(
        bindings: List<KeyBindingSnapshot>,
        physicalKey: KeyCode,
        scanCode: Int = 0,
        modifiers: Int = 0,
        parentScreen: Any? = null,
        allowHold: Boolean = true,
        holdPhysicalKey: KeyCode = physicalKey
    )
    fun isKeyCodePhysicallyDown(key: KeyCode): Boolean
    fun resolveKeyboardKey(glfwKey: Int, scanCode: Int): KeyCode
    fun resolveMouseKey(button: Int): KeyCode
}
