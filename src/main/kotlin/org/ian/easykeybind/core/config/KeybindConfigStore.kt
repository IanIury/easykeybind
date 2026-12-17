package org.ian.easykeybind.core.config

import com.google.gson.GsonBuilder
import com.google.gson.JsonSyntaxException
import org.ian.easykeybind.core.conflict.QuickBindPlanner
import org.ian.easykeybind.core.model.ActionGroupDefinition
import org.ian.easykeybind.core.model.BlockCheckMode
import org.ian.easykeybind.core.model.ConditionType
import org.ian.easykeybind.core.model.ContextOverrideMode
import org.ian.easykeybind.core.model.EntityCheckMode
import org.ian.easykeybind.core.model.FirstRunPresetChoice
import org.ian.easykeybind.core.model.HandFilter
import org.ian.easykeybind.core.model.IgnoreExecutionTiming
import org.ian.easykeybind.core.model.InventoryScope
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.core.model.KeyModifierType
import org.ian.easykeybind.core.model.RadialEntry
import org.ian.easykeybind.core.model.RuleGroup
import org.ian.easykeybind.core.model.RuleScope
import org.ian.easykeybind.core.model.SmartRuleCondition
import org.ian.easykeybind.core.model.VisibilityCondition
import org.ian.easykeybind.core.theme.BuiltInThemes
import org.ian.easykeybind.core.theme.ResolvedUiThemeProfile
import org.ian.easykeybind.core.theme.ThemeColorUtils
import org.ian.easykeybind.core.theme.ThemeCustomizationState
import org.ian.easykeybind.core.theme.ThemePresetDto
import org.ian.easykeybind.core.theme.ThemeRepository
import org.ian.easykeybind.core.theme.UiThemeProfile
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

data class ActionGroupDto(
    val id: String = "",
    val name: String = "",
    val actionIds: List<String> = emptyList()
) {
    fun toDefinition(): ActionGroupDefinition? {
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return null
        val cleanActions = actionIds.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
        if (cleanActions.size < 2) return null
        return ActionGroupDefinition(
            id = cleanId,
            name = name.trim(),
            actionIds = cleanActions
        )
    }

    companion object {
        fun fromDefinition(def: ActionGroupDefinition): ActionGroupDto? {
            val cleanId = def.id.trim()
            val cleanActions = def.actionIds.asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .toList()
            if (cleanId.isEmpty() || cleanActions.size < 2) return null
            return ActionGroupDto(
                id = cleanId,
                name = def.name.trim(),
                actionIds = cleanActions
            )
        }
    }
}

data class PresetBindDto(
    val inputType: String = KeyInputType.KEYBOARD.name,
    val keyValue: Int = -1,
    val modifier: String = KeyModifierType.NONE.name,
    val customModifierType: String? = null,
    val customModifierValue: Int = -1,
    val customModifierNameKey: String? = null,
    val customModifierLabel: String? = null
)

data class VisibilityConditionDto(
    val type: String = ConditionType.HOLDING_ITEM.name,
    val targets: List<String> = emptyList(),
    val inverted: Boolean = false,
    val handFilter: String? = null,
    val inventoryScope: String? = null,
    val entityMode: String? = null,
    val blockMode: String? = null,
    val nearbyRadius: Double? = null
) {
    fun toCondition(): VisibilityCondition? {
        val parsedType = runCatching { ConditionType.valueOf(type.trim().uppercase()) }.getOrNull() ?: return null
        val parsedHand = handFilter?.let { runCatching { HandFilter.valueOf(it.trim().uppercase()) }.getOrNull() }
            ?: HandFilter.EITHER_HAND
        val parsedInv = inventoryScope?.let { runCatching { InventoryScope.valueOf(it.trim().uppercase()) }.getOrNull() }
            ?: InventoryScope.INVENTORY_AND_CURIOS
        val parsedEntity = entityMode?.let { runCatching { EntityCheckMode.valueOf(it.trim().uppercase()) }.getOrNull() }
            ?: EntityCheckMode.LOOKING_AT
        val parsedBlock = blockMode?.let { runCatching { BlockCheckMode.valueOf(it.trim().uppercase()) }.getOrNull() }
            ?: BlockCheckMode.LOOKING_AT
        val maxRadius = if (parsedType == ConditionType.BLOCK) 16.0 else 32.0
        val parsedRadius = (nearbyRadius ?: 6.0).coerceIn(1.0, maxRadius)
        return VisibilityCondition(
            type = parsedType,
            targets = targets,
            inverted = inverted,
            handFilter = parsedHand,
            inventoryScope = parsedInv,
            entityMode = parsedEntity,
            blockMode = parsedBlock,
            nearbyRadius = parsedRadius
        ).normalized()
    }

    companion object {
        fun fromCondition(cond: VisibilityCondition): VisibilityConditionDto? {
            val clean = cond.normalized() ?: return null
            val hasRadius = (clean.type == ConditionType.ENTITY_TARGET_NEARBY && clean.entityMode == EntityCheckMode.NEARBY) ||
                (clean.type == ConditionType.BLOCK && clean.blockMode == BlockCheckMode.NEARBY)
            return VisibilityConditionDto(
                type = clean.type.name,
                targets = clean.targets,
                inverted = clean.inverted,
                handFilter = if (clean.type == ConditionType.HOLDING_ITEM) clean.handFilter.name else null,
                inventoryScope = if (clean.type == ConditionType.INVENTORY_CURIOS) clean.inventoryScope.name else null,
                entityMode = if (clean.type == ConditionType.ENTITY_TARGET_NEARBY) clean.entityMode.name else null,
                blockMode = if (clean.type == ConditionType.BLOCK) clean.blockMode.name else null,
                nearbyRadius = if (hasRadius) clean.nearbyRadius else null
            )
        }
    }
}

data class RuleGroupDto(
    val scope: String = RuleScope.ANY.name,
    val conditions: List<VisibilityConditionDto> = emptyList()
) {
    fun toRuleGroup(): RuleGroup? {
        val parsedScope = runCatching { RuleScope.valueOf(scope.trim().uppercase()) }.getOrDefault(RuleScope.ANY)
        val parsedConditions = conditions.mapNotNull { it.toCondition() }
        if (parsedConditions.isEmpty()) return null
        return RuleGroup(scope = parsedScope, conditions = parsedConditions).normalized()
    }

    companion object {
        fun fromRuleGroup(group: RuleGroup): RuleGroupDto? {
            val clean = group.normalized() ?: return null
            val dtoConds = clean.conditions.mapNotNull { VisibilityConditionDto.fromCondition(it) }
            if (dtoConds.isEmpty()) return null
            return RuleGroupDto(
                scope = clean.scope.name,
                conditions = dtoConds
            )
        }
    }
}

data class SmartRuleDto(
    val groups: List<RuleGroupDto>? = null,
    // Legacy v1 flat fields (kept for automatic backward-compatible migration on load)
    val heldItemMod: String? = null,
    val heldItemTag: String? = null,
    val ridingEntityMod: String? = null,
    val guiVisibilityMode: String? = null,
    val targetScreenClass: String? = null,
    val hoverItemMod: String? = null
) {
    fun toCondition(): SmartRuleCondition? {
        val explicitGroups = groups?.mapNotNull { it.toRuleGroup() }
        if (!explicitGroups.isNullOrEmpty()) {
            return SmartRuleCondition(groups = explicitGroups).normalized()
        }

        // Legacy migration fallback
        val legacyBase = mutableListOf<VisibilityCondition>()
        heldItemMod?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { mod ->
            legacyBase += VisibilityCondition(
                type = ConditionType.HOLDING_ITEM,
                targets = listOf(if (mod == "minecraft") "#vanilla" else "#$mod"),
                handFilter = HandFilter.EITHER_HAND
            )
        }
        heldItemTag?.trim()?.removePrefix("#")?.lowercase()?.takeIf { it.isNotEmpty() }?.let { tag ->
            legacyBase += VisibilityCondition(
                type = ConditionType.HOLDING_ITEM,
                targets = listOf("#$tag"),
                handFilter = HandFilter.EITHER_HAND
            )
        }
        ridingEntityMod?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { mod ->
            legacyBase += VisibilityCondition(
                type = ConditionType.RIDING_ENTITY,
                targets = listOf(if (mod == "minecraft") "#vanilla" else "#$mod")
            )
        }

        val migratedGroups = mutableListOf<RuleGroup>()
        when (guiVisibilityMode?.trim()?.uppercase()) {
            "ONLY_CURRENT_GUI" -> {
                val cls = targetScreenClass?.trim()?.takeIf { it.isNotEmpty() }
                if (cls != null) {
                    if (legacyBase.isNotEmpty()) {
                        migratedGroups += RuleGroup(RuleScope.IN_GAME, legacyBase)
                    }
                    migratedGroups += RuleGroup(
                        RuleScope.GUI,
                        legacyBase + VisibilityCondition(ConditionType.GUI_SCREEN, listOf(cls), inverted = false)
                    )
                }
            }
            "HIDE_IN_CURRENT_GUI" -> {
                val cls = targetScreenClass?.trim()?.takeIf { it.isNotEmpty() }
                if (cls != null) {
                    migratedGroups += RuleGroup(
                        RuleScope.ANY,
                        legacyBase + VisibilityCondition(ConditionType.GUI_SCREEN, listOf(cls), inverted = true)
                    )
                }
            }
            "ONLY_WHEN_HOVERING_MOD_ITEM" -> {
                val mod = hoverItemMod?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                if (mod != null) {
                    val token = if (mod == "minecraft") "#vanilla" else "#$mod"
                    if (legacyBase.isNotEmpty()) {
                        migratedGroups += RuleGroup(RuleScope.IN_GAME, legacyBase)
                    }
                    migratedGroups += RuleGroup(
                        RuleScope.GUI,
                        legacyBase + VisibilityCondition(
                            type = ConditionType.INVENTORY_CURIOS,
                            targets = listOf(token),
                            inventoryScope = InventoryScope.HOVERED_SLOT_GUI
                        )
                    )
                }
            }
            else -> {
                if (legacyBase.isNotEmpty()) {
                    migratedGroups += RuleGroup(RuleScope.ANY, legacyBase)
                }
            }
        }
        return if (migratedGroups.isEmpty()) null else SmartRuleCondition(migratedGroups).normalized()
    }

    companion object {
        fun fromCondition(rule: SmartRuleCondition): SmartRuleDto? {
            val clean = rule.normalized() ?: return null
            val dtoGroups = clean.groups.mapNotNull { RuleGroupDto.fromRuleGroup(it) }
            if (dtoGroups.isEmpty()) return null
            return SmartRuleDto(groups = dtoGroups)
        }
    }
}

data class PresetDocumentDto(
    val schemaVersion: Int = 1,
    val name: String = "Preset",
    val description: String = "",
    val replaceBinds: Boolean = true,
    val replaceContextOverrides: Boolean = true,
    val replaceIgnored: Boolean = true,
    val replaceSmartRules: Boolean = false,
    val binds: Map<String, PresetBindDto> = emptyMap(),
    val contextOverrides: Map<String, String> = emptyMap(),
    val modContextOverrides: Map<String, String> = emptyMap(),
    val ignoredKeyMappings: List<String> = emptyList(),
    val ignoreTimings: Map<String, String> = emptyMap(),
    val smartRules: Map<String, SmartRuleDto> = emptyMap(),
    val customSliceOrderByTrigger: Map<String, List<String>>? = null,
    val autoGroupSameModDefaultKey: Boolean? = null,
    val actionGroupsByTrigger: Map<String, List<ActionGroupDto>>? = null,
    val suppressedAutoGroups: List<String>? = null,
    val themeConfig: ThemePresetDto? = null
)

class KeybindConfigStore(private val configDir: Path) {

    private data class IgnoredConfigDto(
        val defaultsSeeded: Boolean = false,
        val ignoredKeyMappings: MutableList<String> = mutableListOf(),
        val manuallyUnignoredTriggers: MutableList<String> = mutableListOf(),
        val ignoreTimings: MutableMap<String, String> = mutableMapOf()
    )

    private data class RightAltConfigDto(
        val rightAltKeyMappings: MutableList<String> = mutableListOf(),
        val rightShiftKeyMappings: MutableList<String> = mutableListOf(),
        val rightCtrlKeyMappings: MutableList<String> = mutableListOf()
    )

    private data class CustomChordEntryDto(
        val keyMappingId: String = "",
        val inputType: String = KeyInputType.KEYBOARD.name,
        val keyValue: Int = -1,
        val nameKey: String = "",
        val displayLabel: String = ""
    )

    private data class CustomChordsConfigDto(
        val chords: MutableList<CustomChordEntryDto> = mutableListOf()
    )

    private data class ContextOverrideConfigDto(
        val overrides: MutableMap<String, String> = mutableMapOf()
    )

    private data class SmartRulesConfigDto(
        val rules: MutableMap<String, SmartRuleDto> = mutableMapOf()
    )

    private data class SettingsConfigDto(
        val combatScrollMode: Boolean = false,
        val rememberChoice: Boolean = true,
        val smartRulesEnabled: Boolean? = true,
        val autoGroupSameModDefaultKey: Boolean? = true,
        val selectedPresetProfile: String = FirstRunPresetChoice.NONE.name,
        val customSliceOrderByTrigger: Map<String, List<String>>? = null,
        val actionGroupsByTrigger: Map<String, List<ActionGroupDto>>? = null,
        val suppressedAutoGroups: List<String>? = null
    )

    private data class ThemeSelectionConfigDto(
        val activeThemeId: String = BuiltInThemes.MODERN_DARK_ID,
        val overrideOpacity: Float? = null,
        val overrideAccentColor: String? = null,
        val overridePanelBgColor: String? = null,
        val overridePulseAnimation: Boolean? = null,
        val overrideParticlesEnabled: Boolean? = null,
        val overrideBorderStyle: String? = null,
        val overrideParticleDensity: String? = null
    ) {
        fun toState(): ThemeCustomizationState {
            return ThemeCustomizationState(
                activeThemeId = activeThemeId.trim().ifEmpty { BuiltInThemes.MODERN_DARK_ID },
                overrideOpacity = overrideOpacity?.coerceIn(UiThemeProfile.MIN_OPACITY, UiThemeProfile.MAX_OPACITY),
                overrideAccentColor = overrideAccentColor?.takeIf { ThemeColorUtils.isValidHexColor(it) }
                    ?.let { ThemeColorUtils.parseColor(it, BuiltInThemes.MODERN_DARK.accentColor) },
                overridePanelBgColor = overridePanelBgColor?.takeIf { ThemeColorUtils.isValidHexColor(it) }
                    ?.let { ThemeColorUtils.parseColor(it, BuiltInThemes.MODERN_DARK.panelBgColor) },
                overridePulseAnimation = overridePulseAnimation,
                overrideParticlesEnabled = overrideParticlesEnabled,
                overrideBorderStyle = overrideBorderStyle?.trim()?.uppercase()
                    ?.let { runCatching { org.ian.easykeybind.core.theme.ThemeBorderStyle.valueOf(it) }.getOrNull() },
                overrideParticleDensity = overrideParticleDensity?.trim()?.uppercase()
                    ?.let { runCatching { org.ian.easykeybind.core.theme.ThemeParticleDensity.valueOf(it) }.getOrNull() }
            )
        }

        companion object {
            fun fromState(state: ThemeCustomizationState): ThemeSelectionConfigDto {
                return ThemeSelectionConfigDto(
                    activeThemeId = state.activeThemeId,
                    overrideOpacity = state.overrideOpacity,
                    overrideAccentColor = state.overrideAccentColor?.let { ThemeColorUtils.formatHexRgb(it) },
                    overridePanelBgColor = state.overridePanelBgColor?.let { ThemeColorUtils.formatHexRgb(it) },
                    overridePulseAnimation = state.overridePulseAnimation,
                    overrideParticlesEnabled = state.overrideParticlesEnabled,
                    overrideBorderStyle = state.overrideBorderStyle?.name,
                    overrideParticleDensity = state.overrideParticleDensity?.name
                )
            }
        }
    }

    private data class PhysicalKeyId(
        val type: KeyInputType,
        val value: Int
    )

    private data class PhysicalKeyCombo(
        val type: KeyInputType,
        val value: Int,
        val modifier: KeyModifierType,
        val customMod: PhysicalKeyId?
    )

    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
    private val ignoredFile: Path = configDir.resolve("easykeybind-ignored.json")
    private val rightAltFile: Path = configDir.resolve("easykeybind-right-alt.json")
    private val chordsFile: Path = configDir.resolve("easykeybind-chords.json")
    private val contextOverridesFile: Path = configDir.resolve("easykeybind-context-overrides.json")
    private val smartRulesFile: Path = configDir.resolve("easykeybind-smart-rules.json")
    private val settingsFile: Path = configDir.resolve("easykeybind-settings.json")
    private val themeFile: Path = configDir.resolve("easykeybind-theme.json")
    private val presetsDir: Path = configDir.resolve("presets")
    val themeRepository: ThemeRepository = ThemeRepository(configDir)

    @Volatile
    private var ignoredIds: HashSet<String> = HashSet()

    @Volatile
    private var manuallyUnignoredIds: HashSet<String> = HashSet()

    @Volatile
    private var ignoreTimings: HashMap<String, IgnoreExecutionTiming> = HashMap()

    @Volatile
    private var rightAltIds: HashSet<String> = HashSet()

    @Volatile
    private var rightShiftIds: HashSet<String> = HashSet()

    @Volatile
    private var rightCtrlIds: HashSet<String> = HashSet()

    @Volatile
    private var customChords: HashMap<String, KeyCode> = HashMap()

    @Volatile
    private var contextOverrides: HashMap<String, ContextOverrideMode> = HashMap()

    @Volatile
    private var smartRules: HashMap<String, SmartRuleCondition> = HashMap()

    @Volatile
    private var defaultsSeeded: Boolean = false

    @Volatile
    private var combatScrollMode: Boolean = false

    @Volatile
    private var rememberChoice: Boolean = true

    @Volatile
    private var smartRulesEnabled: Boolean = true

    @Volatile
    private var autoGroupSameModDefaultKey: Boolean = true

    @Volatile
    private var selectedPresetProfile: FirstRunPresetChoice = FirstRunPresetChoice.NONE

    @Volatile
    private var customSliceOrderByTrigger: HashMap<String, List<String>> = HashMap()

    @Volatile
    private var actionGroupsByTrigger: HashMap<String, List<ActionGroupDefinition>> = HashMap()

    @Volatile
    private var suppressedAutoGroups: HashSet<String> = HashSet()

    @Volatile
    private var themeCustomizationState: ThemeCustomizationState = ThemeCustomizationState()

    @Synchronized
    fun load() {
        Files.createDirectories(configDir)
        Files.createDirectories(presetsDir)
        themeRepository.reload()
        loadIgnored()
        loadRightSideModifiers()
        loadCustomChords()
        loadContextOverrides()
        loadSmartRules()
        loadSettings()
        loadThemeSelection()
    }

    fun isIgnored(keyMappingId: String): Boolean = keyMappingId in ignoredIds

    fun isManuallyUnignored(keyMappingId: String): Boolean = keyMappingId in manuallyUnignoredIds

    fun getIgnoredSnapshot(knownIds: Set<String> = emptySet()): Set<String> {
        return if (knownIds.isEmpty()) {
            ignoredIds.toSet()
        } else {
            ignoredIds.filterTo(HashSet()) { it in knownIds }
        }
    }

    fun getManuallyUnignoredSnapshot(): Set<String> = manuallyUnignoredIds.toSet()

    fun getIgnoreTiming(keyMappingId: String): IgnoreExecutionTiming =
        ignoreTimings[keyMappingId]
            ?: defaultIgnoreTimingFor(keyMappingId, isIgnored = keyMappingId in ignoredIds)

    fun getIgnoreTimingsSnapshot(knownIds: Set<String> = emptySet()): Map<String, IgnoreExecutionTiming> {
        return if (knownIds.isEmpty()) {
            ignoreTimings.toMap()
        } else {
            ignoreTimings.filterKeys { it in knownIds }
        }
    }

    fun getContextOverride(keyMappingId: String): ContextOverrideMode =
        contextOverrides[keyMappingId] ?: ContextOverrideMode.DEFAULT

    fun getContextOverridesSnapshot(knownIds: Set<String> = emptySet()): Map<String, ContextOverrideMode> {
        return if (knownIds.isEmpty()) {
            contextOverrides.toMap()
        } else {
            contextOverrides.filterKeys { it in knownIds }
        }
    }

    fun getSmartRule(keyMappingId: String): SmartRuleCondition? = smartRules[keyMappingId]

    fun getSmartRulesSnapshot(knownIds: Set<String> = emptySet()): Map<String, SmartRuleCondition> {
        return if (knownIds.isEmpty()) {
            smartRules.toMap()
        } else {
            smartRules.filterKeys { it in knownIds || isGroupSmartRuleKey(it) }
        }
    }

    fun getGroupSmartRulesSnapshot(): Map<String, SmartRuleCondition> {
        if (smartRules.isEmpty()) return emptyMap()
        return smartRules.filterKeys { isGroupSmartRuleKey(it) }
    }

    fun hasAnyGroupSmartRule(): Boolean =
        smartRules.keys.any { isGroupSmartRuleKey(it) }

    fun getSelectedPresetProfile(): FirstRunPresetChoice = selectedPresetProfile

    fun getPresetsDirectory(): Path = presetsDir

    @Synchronized
    fun setIgnored(keyMappingId: String, ignored: Boolean) {
        if (ignored && keyMappingId == MOD_OPEN_MANAGER_KEY_ID) {
            if (keyMappingId in ignoredIds) {
                ignoredIds = HashSet(ignoredIds).apply { remove(keyMappingId) }
                saveIgnored()
            }
            return
        }
        if (ignored) {
            val needsTimingSeed = keyMappingId !in ignoreTimings
            if (keyMappingId in ignoredIds && keyMappingId !in manuallyUnignoredIds && !needsTimingSeed) return
            val nextIgnored = HashSet(ignoredIds).apply { add(keyMappingId) }
            val nextManual = HashSet(manuallyUnignoredIds).apply { remove(keyMappingId) }
            if (needsTimingSeed) {
                ignoreTimings = HashMap(ignoreTimings).apply {
                    put(keyMappingId, IgnoreExecutionTiming.ALWAYS_ON_PRESS)
                }
            }
            ignoredIds = nextIgnored
            manuallyUnignoredIds = nextManual
            saveIgnored()
        } else {
            if (keyMappingId !in ignoredIds) return
            val nextIgnored = HashSet(ignoredIds).apply { remove(keyMappingId) }
            val nextManual = HashSet(manuallyUnignoredIds).apply { add(keyMappingId) }
            ignoredIds = nextIgnored
            manuallyUnignoredIds = nextManual
            saveIgnored()
        }
    }

    @Synchronized
    fun setIgnoredWithTiming(keyMappingId: String, ignored: Boolean, timing: IgnoreExecutionTiming) {
        if (ignored && keyMappingId == MOD_OPEN_MANAGER_KEY_ID) {
            if (keyMappingId in ignoredIds) {
                ignoredIds = HashSet(ignoredIds).apply { remove(keyMappingId) }
                saveIgnored()
            }
            return
        }
        val nextIgnored = HashSet(ignoredIds)
        val nextManual = HashSet(manuallyUnignoredIds)
        val nextTimings = HashMap(ignoreTimings)
        var changed = false
        if (ignored) {
            if (nextIgnored.add(keyMappingId)) changed = true
            if (nextManual.remove(keyMappingId)) changed = true
        } else {
            if (nextIgnored.remove(keyMappingId)) changed = true
            if (nextManual.add(keyMappingId)) changed = true
        }
        val mustPersistTiming = ignored || keyMappingId in DEFAULT_ALWAYS_ON_PRESS_TRIGGERS
        val existingTiming = nextTimings[keyMappingId] ?: defaultIgnoreTimingFor(keyMappingId, isIgnored = ignored)
        if (existingTiming != timing || (mustPersistTiming && keyMappingId !in nextTimings)) {
            if (timing == IgnoreExecutionTiming.BEFORE_OPEN && !mustPersistTiming) {
                if (nextTimings.remove(keyMappingId) != null) changed = true
            } else {
                if (nextTimings.put(keyMappingId, timing) != timing) changed = true
            }
        }
        if (changed) {
            ignoredIds = nextIgnored
            manuallyUnignoredIds = nextManual
            ignoreTimings = nextTimings
            saveIgnored()
        }
    }

    @Synchronized
    fun setIgnoreTiming(keyMappingId: String, timing: IgnoreExecutionTiming) {
        if (keyMappingId == MOD_OPEN_MANAGER_KEY_ID) return
        val isCurrentlyIgnored = keyMappingId in ignoredIds
        val mustPersistTiming = isCurrentlyIgnored || keyMappingId in DEFAULT_ALWAYS_ON_PRESS_TRIGGERS
        val existing = ignoreTimings[keyMappingId] ?: defaultIgnoreTimingFor(keyMappingId, isIgnored = isCurrentlyIgnored)
        if (existing == timing && (!mustPersistTiming || keyMappingId in ignoreTimings)) return
        val next = HashMap(ignoreTimings)
        if (timing == IgnoreExecutionTiming.BEFORE_OPEN && !mustPersistTiming) {
            next.remove(keyMappingId)
        } else {
            next[keyMappingId] = timing
        }
        ignoreTimings = next
        saveIgnored()
    }

    @Synchronized
    fun setContextOverride(keyMappingId: String, mode: ContextOverrideMode) {
        val existing = contextOverrides[keyMappingId] ?: ContextOverrideMode.DEFAULT
        if (existing == mode) return
        val next = HashMap(contextOverrides)
        if (mode == ContextOverrideMode.DEFAULT) {
            next.remove(keyMappingId)
        } else {
            next[keyMappingId] = mode
        }
        contextOverrides = next
        saveContextOverrides()
    }

    @Synchronized
    fun applyContextOverridesBatch(
        overrides: Map<String, ContextOverrideMode>,
        replaceExisting: Boolean,
        knownIds: Set<String> = emptySet()
    ) {
        val next = if (replaceExisting) HashMap() else HashMap(contextOverrides)
        var changed = replaceExisting && contextOverrides.isNotEmpty()
        for ((id, mode) in overrides) {
            if (id.isBlank()) continue
            if (knownIds.isNotEmpty() && id !in knownIds) continue
            if (mode == ContextOverrideMode.DEFAULT) {
                if (next.remove(id) != null) changed = true
            } else {
                if (next.put(id, mode) != mode) changed = true
            }
        }
        if (changed) {
            contextOverrides = next
            saveContextOverrides()
        }
    }

    @Synchronized
    fun setSmartRule(keyMappingId: String, rule: SmartRuleCondition?) {
        if (keyMappingId.isBlank()) return
        val cleanRule = rule?.normalized()
        val existing = smartRules[keyMappingId]
        if (existing == cleanRule) return
        val next = HashMap(smartRules)
        if (cleanRule == null) {
            next.remove(keyMappingId)
        } else {
            next[keyMappingId] = cleanRule
        }
        smartRules = next
        saveSmartRules()
    }

    @Synchronized
    fun applySmartRulesBatch(
        rulesFromPreset: Map<String, SmartRuleCondition?>,
        replaceExisting: Boolean,
        knownIds: Set<String> = emptySet()
    ) {
        val next = if (replaceExisting) HashMap() else HashMap(smartRules)
        var changed = replaceExisting && smartRules.isNotEmpty()
        for ((id, rawRule) in rulesFromPreset) {
            if (id.isBlank()) continue
            if (knownIds.isNotEmpty() && !isGroupSmartRuleKey(id) && id !in knownIds) continue
            val clean = rawRule?.normalized()
            if (clean == null) {
                if (next.remove(id) != null) changed = true
            } else {
                if (next.put(id, clean) != clean) changed = true
            }
        }
        if (changed) {
            smartRules = next
            saveSmartRules()
        }
    }

    @Synchronized
    fun applyIgnoreConfigBatch(
        ignoredFromPreset: Collection<String>,
        timingsFromPreset: Map<String, IgnoreExecutionTiming>,
        replaceExisting: Boolean,
        knownIds: Set<String> = emptySet()
    ) {
        val filteredPresetIgnored = ignoredFromPreset
            .asSequence()
            .filter { it.isNotBlank() && it != MOD_OPEN_MANAGER_KEY_ID && (knownIds.isEmpty() || it in knownIds) }
            .toSet()

        val nextIgnored = if (replaceExisting) HashSet(filteredPresetIgnored) else HashSet(ignoredIds).apply {
            addAll(filteredPresetIgnored)
        }
        val nextManual = if (replaceExisting) HashSet() else HashSet(manuallyUnignoredIds).apply {
            removeAll(filteredPresetIgnored)
        }
        if (replaceExisting) {
            for (defaultId in DEFAULT_IGNORED_TRIGGERS) {
                if (defaultId !in nextIgnored) {
                    nextManual.add(defaultId)
                }
            }
        }

        val nextTimings = if (replaceExisting) HashMap() else HashMap(ignoreTimings)
        for ((id, timing) in timingsFromPreset) {
            if (id.isBlank() || id == MOD_OPEN_MANAGER_KEY_ID) continue
            if (knownIds.isNotEmpty() && id !in knownIds) continue
            val mustPersistTiming = id in nextIgnored || id in DEFAULT_ALWAYS_ON_PRESS_TRIGGERS
            if (timing == IgnoreExecutionTiming.BEFORE_OPEN && !mustPersistTiming) {
                nextTimings.remove(id)
            } else {
                nextTimings[id] = timing
            }
        }
        for (ignoredId in nextIgnored) {
            if (ignoredId !in nextTimings) {
                nextTimings[ignoredId] = IgnoreExecutionTiming.ALWAYS_ON_PRESS
            }
        }
        for (alwaysId in DEFAULT_ALWAYS_ON_PRESS_TRIGGERS) {
            if (alwaysId in nextIgnored && alwaysId !in nextTimings) {
                nextTimings[alwaysId] = IgnoreExecutionTiming.ALWAYS_ON_PRESS
            }
        }

        ignoredIds = nextIgnored
        manuallyUnignoredIds = nextManual
        ignoreTimings = nextTimings
        defaultsSeeded = true
        saveIgnored()
    }

    @Synchronized
    fun setSelectedPresetProfile(choice: FirstRunPresetChoice) {
        if (selectedPresetProfile != choice) {
            selectedPresetProfile = choice
            saveSettings()
        }
    }

    @Synchronized
    fun setIgnoredBatch(keyMappingIds: Collection<String>, ignored: Boolean) {
        if (keyMappingIds.isEmpty()) return
        val nextIgnored = HashSet(ignoredIds)
        val nextManual = HashSet(manuallyUnignoredIds)
        val nextTimings = HashMap(ignoreTimings)
        var changed = false
        for (id in keyMappingIds) {
            if (ignored && id == MOD_OPEN_MANAGER_KEY_ID) {
                if (nextIgnored.remove(id)) changed = true
                continue
            }
            if (ignored) {
                if (nextIgnored.add(id)) changed = true
                if (nextManual.remove(id)) changed = true
                if (id.isNotBlank() && id !in nextTimings) {
                    nextTimings[id] = IgnoreExecutionTiming.ALWAYS_ON_PRESS
                    changed = true
                }
            } else {
                if (nextIgnored.remove(id)) {
                    changed = true
                    if (nextManual.add(id)) changed = true
                }
            }
        }
        if (changed) {
            ignoredIds = nextIgnored
            manuallyUnignoredIds = nextManual
            ignoreTimings = nextTimings
            saveIgnored()
        }
    }

    @Synchronized
    fun setIgnoredWithTimingBatch(
        keyMappingIds: Collection<String>,
        ignored: Boolean,
        timing: IgnoreExecutionTiming
    ) {
        if (keyMappingIds.isEmpty()) return
        val nextIgnored = HashSet(ignoredIds)
        val nextManual = HashSet(manuallyUnignoredIds)
        val nextTimings = HashMap(ignoreTimings)
        var changed = false
        for (id in keyMappingIds) {
            if (id.isBlank()) continue
            if (id == MOD_OPEN_MANAGER_KEY_ID) {
                if (ignored && nextIgnored.remove(id)) changed = true
                continue
            }
            if (ignored) {
                if (nextIgnored.add(id)) changed = true
                if (nextManual.remove(id)) changed = true
            } else {
                if (nextIgnored.remove(id)) changed = true
                if (nextManual.add(id)) changed = true
            }
            val mustPersistTiming = ignored || id in DEFAULT_ALWAYS_ON_PRESS_TRIGGERS
            val existingTiming = nextTimings[id] ?: defaultIgnoreTimingFor(id, isIgnored = ignored)
            if (existingTiming != timing || (mustPersistTiming && id !in nextTimings)) {
                if (timing == IgnoreExecutionTiming.BEFORE_OPEN && !mustPersistTiming) {
                    if (nextTimings.remove(id) != null) changed = true
                } else {
                    if (nextTimings.put(id, timing) != timing) changed = true
                }
            }
        }
        if (changed) {
            ignoredIds = nextIgnored
            manuallyUnignoredIds = nextManual
            ignoreTimings = nextTimings
            saveIgnored()
        }
    }

    @Synchronized
    fun toggleIgnored(keyMappingId: String): Boolean {
        if (keyMappingId == MOD_OPEN_MANAGER_KEY_ID) {
            if (keyMappingId in ignoredIds) {
                ignoredIds = HashSet(ignoredIds).apply { remove(keyMappingId) }
                saveIgnored()
            }
            return false
        }
        val nextIgnored = HashSet(ignoredIds)
        val nextManual = HashSet(manuallyUnignoredIds)
        val nowIgnored = if (keyMappingId in nextIgnored) {
            nextIgnored.remove(keyMappingId)
            nextManual.add(keyMappingId)
            false
        } else {
            nextIgnored.add(keyMappingId)
            nextManual.remove(keyMappingId)
            if (keyMappingId !in ignoreTimings) {
                ignoreTimings = HashMap(ignoreTimings).apply {
                    put(keyMappingId, IgnoreExecutionTiming.ALWAYS_ON_PRESS)
                }
            }
            true
        }
        ignoredIds = nextIgnored
        manuallyUnignoredIds = nextManual
        saveIgnored()
        return nowIgnored
    }

    /**
     * Automatically ignores DEFAULT_IGNORED_TRIGGERS (individually) and any KeyMapping (including newly added mods) that:
     * 1. Shares the exact same physical (key, modifier, customModifier) combination as an essential movement or core
     *    mouse action trigger (`PROPAGATED_ALWAYS_ON_PRESS_TRIGGERS`: 7 movement keys + `key.attack` + `key.use`), OR
     * 2. Uses a combination where BOTH the main key and the modifier belong to the set of physical keys
     *    bound to `MOVEMENT_ALWAYS_ON_PRESS_TRIGGERS` (e.g., Shift + W or Ctrl + W),
     * unless explicitly listed in [manuallyUnignoredTriggers].
     */
    @Synchronized
    fun applyAutoIgnoreRules(allBindings: List<KeyBindingSnapshot>, forceSave: Boolean = false) {
        val movementKeys = HashSet<PhysicalKeyId>()
        val propagatedCombos = HashSet<PhysicalKeyCombo>()
        for (binding in allBindings) {
            if (binding.id in PROPAGATED_ALWAYS_ON_PRESS_TRIGGERS && !binding.key.isUnknown) {
                val mainId = PhysicalKeyId(binding.key.type, binding.key.value)
                if (binding.id in MOVEMENT_ALWAYS_ON_PRESS_TRIGGERS) {
                    movementKeys.add(mainId)
                }
                val customId = binding.customModifier?.takeUnless { it.isUnknown }
                    ?.let { PhysicalKeyId(it.type, it.value) }
                propagatedCombos.add(PhysicalKeyCombo(binding.key.type, binding.key.value, binding.modifier, customId))
            }
        }

        val nextIgnored = HashSet(ignoredIds)
        val nextTimings = HashMap(ignoreTimings)
        val manual = manuallyUnignoredIds
        var changed = !defaultsSeeded

        for (defaultId in DEFAULT_IGNORED_TRIGGERS) {
            if (defaultId !in manual) {
                if (nextIgnored.add(defaultId)) {
                    changed = true
                }
                if (defaultId !in nextTimings) {
                    nextTimings[defaultId] = IgnoreExecutionTiming.ALWAYS_ON_PRESS
                    changed = true
                }
            }
        }

        for (binding in allBindings) {
            if (binding.id == MOD_OPEN_MANAGER_KEY_ID || binding.id in manual) continue
            val isDefaultCore = binding.id in DEFAULT_IGNORED_TRIGGERS
            val isDefaultAlwaysOnPress = binding.id in DEFAULT_ALWAYS_ON_PRESS_TRIGGERS
            val mainId = if (!binding.key.isUnknown) PhysicalKeyId(binding.key.type, binding.key.value) else null
            val customId = binding.customModifier?.takeUnless { it.isUnknown }
                ?.let { PhysicalKeyId(it.type, it.value) }
            val bindingCombo = if (mainId != null) {
                PhysicalKeyCombo(binding.key.type, binding.key.value, binding.modifier, customId)
            } else {
                null
            }

            val sharesPropagatedCombo = bindingCombo != null && bindingCombo in propagatedCombos
            val bothMainAndModifierAreMovementKeys = mainId != null &&
                mainId in movementKeys &&
                modifierBelongsToCoreKeys(binding, movementKeys)

            if (isDefaultCore || sharesPropagatedCombo || bothMainAndModifierAreMovementKeys) {
                val newlyAdded = nextIgnored.add(binding.id)
                if (newlyAdded) {
                    changed = true
                }
                if ((isDefaultCore || isDefaultAlwaysOnPress || ((sharesPropagatedCombo || bothMainAndModifierAreMovementKeys) && newlyAdded)) &&
                    binding.id !in nextTimings
                ) {
                    nextTimings[binding.id] = IgnoreExecutionTiming.ALWAYS_ON_PRESS
                    changed = true
                }
            }
        }

        for (ignoredId in nextIgnored) {
            if (ignoredId != MOD_OPEN_MANAGER_KEY_ID && ignoredId !in nextTimings) {
                nextTimings[ignoredId] = IgnoreExecutionTiming.ALWAYS_ON_PRESS
                changed = true
            }
        }

        defaultsSeeded = true
        if (changed || forceSave) {
            ignoredIds = nextIgnored
            ignoreTimings = nextTimings
            saveIgnored()
        }
    }

    private fun modifierBelongsToCoreKeys(
        binding: KeyBindingSnapshot,
        coreKeys: Set<PhysicalKeyId>
    ): Boolean {
        val custom = binding.customModifier
        if (custom != null && !custom.isUnknown) {
            return PhysicalKeyId(custom.type, custom.value) in coreKeys
        }
        return when (binding.modifier) {
            KeyModifierType.NONE -> false
            KeyModifierType.SHIFT -> {
                PhysicalKeyId(KeyInputType.KEYBOARD, GLFW_LEFT_SHIFT) in coreKeys ||
                    PhysicalKeyId(KeyInputType.KEYBOARD, GLFW_RIGHT_SHIFT) in coreKeys
            }
            KeyModifierType.RIGHT_SHIFT -> {
                PhysicalKeyId(KeyInputType.KEYBOARD, GLFW_RIGHT_SHIFT) in coreKeys
            }
            KeyModifierType.CONTROL -> {
                PhysicalKeyId(KeyInputType.KEYBOARD, GLFW_LEFT_CONTROL) in coreKeys ||
                    PhysicalKeyId(KeyInputType.KEYBOARD, GLFW_RIGHT_CONTROL) in coreKeys
            }
            KeyModifierType.RIGHT_CONTROL -> {
                PhysicalKeyId(KeyInputType.KEYBOARD, GLFW_RIGHT_CONTROL) in coreKeys
            }
            KeyModifierType.ALT -> {
                PhysicalKeyId(KeyInputType.KEYBOARD, GLFW_LEFT_ALT) in coreKeys ||
                    PhysicalKeyId(KeyInputType.KEYBOARD, GLFW_RIGHT_ALT) in coreKeys
            }
            KeyModifierType.RIGHT_ALT -> {
                PhysicalKeyId(KeyInputType.KEYBOARD, GLFW_RIGHT_ALT) in coreKeys
            }
        }
    }

    @Synchronized
    fun getCustomSliceOrder(triggerKey: String): List<String> {
        if (triggerKey.isBlank()) return emptyList()
        return customSliceOrderByTrigger[triggerKey]?.toList() ?: emptyList()
    }

    @Synchronized
    fun setCustomSliceOrder(triggerKey: String, orderedIds: List<String>) {
        if (triggerKey.isBlank()) return
        val sanitized = orderedIds.asSequence().filter { it.isNotBlank() }.distinct().toList()
        val next = HashMap(customSliceOrderByTrigger)
        if (sanitized.isEmpty()) {
            if (next.remove(triggerKey) != null) {
                customSliceOrderByTrigger = next
                saveSettings()
            }
        } else if (next[triggerKey] != sanitized) {
            next[triggerKey] = sanitized
            customSliceOrderByTrigger = next
            saveSettings()
        }
    }

    @Synchronized
    fun getCustomSliceOrdersSnapshot(knownIds: Set<String> = emptySet()): Map<String, List<String>> {
        if (customSliceOrderByTrigger.isEmpty()) return emptyMap()
        val copy = LinkedHashMap<String, List<String>>(customSliceOrderByTrigger.size)
        for ((trigger, ids) in customSliceOrderByTrigger.entries.sortedBy { it.key }) {
            if (trigger.isBlank() || ids.isEmpty()) continue
            val filtered = if (knownIds.isEmpty()) {
                ids.toList()
            } else {
                ids.filter { it in knownIds || it.startsWith("GRP:") || it.startsWith("AUTO:") }
            }
            if (filtered.isNotEmpty()) {
                copy[trigger] = filtered
            }
        }
        return copy
    }

    @Synchronized
    fun applyCustomSliceOrdersBatch(
        orders: Map<String, List<String>>,
        replaceExisting: Boolean,
        knownIds: Set<String> = emptySet()
    ) {
        val next = if (replaceExisting) HashMap() else HashMap(customSliceOrderByTrigger)
        var changed = replaceExisting && customSliceOrderByTrigger.isNotEmpty()
        for ((trigger, ids) in orders) {
            if (trigger.isBlank()) continue
            val sanitized = ids.asSequence()
                .filter {
                    it.isNotBlank() &&
                        (knownIds.isEmpty() || it in knownIds || it.startsWith("GRP:") || it.startsWith("AUTO:"))
                }
                .distinct()
                .toList()
            if (sanitized.isEmpty()) {
                if (next.remove(trigger) != null) changed = true
            } else if (next.put(trigger, sanitized) != sanitized) {
                changed = true
            }
        }
        if (changed) {
            customSliceOrderByTrigger = next
            saveSettings()
        }
    }

    fun isAutoGroupSameModDefaultKey(): Boolean = autoGroupSameModDefaultKey

    @Synchronized
    fun setAutoGroupSameModDefaultKey(enabled: Boolean) {
        if (autoGroupSameModDefaultKey != enabled) {
            autoGroupSameModDefaultKey = enabled
            saveSettings()
        }
    }

    @Synchronized
    fun toggleAutoGroupSameModDefaultKey(): Boolean {
        autoGroupSameModDefaultKey = !autoGroupSameModDefaultKey
        saveSettings()
        return autoGroupSameModDefaultKey
    }

    @Synchronized
    fun getActionGroups(triggerKey: String, knownIds: Set<String> = emptySet()): List<ActionGroupDefinition> {
        if (triggerKey.isBlank()) return emptyList()
        val raw = actionGroupsByTrigger[triggerKey] ?: return emptyList()
        if (knownIds.isEmpty()) return raw.toList()
        return raw.mapNotNull { group ->
            val filteredIds = group.actionIds.filter { it in knownIds }
            if (filteredIds.size >= 2) group.copy(actionIds = filteredIds) else null
        }
    }

    @Synchronized
    fun getAllActionGroupsSnapshot(knownIds: Set<String> = emptySet()): Map<String, List<ActionGroupDefinition>> {
        if (actionGroupsByTrigger.isEmpty()) return emptyMap()
        val copy = LinkedHashMap<String, List<ActionGroupDefinition>>(actionGroupsByTrigger.size)
        for ((trigger, groups) in actionGroupsByTrigger.entries.sortedBy { it.key }) {
            if (trigger.isBlank() || groups.isEmpty()) continue
            val filtered = if (knownIds.isEmpty()) {
                groups.toList()
            } else {
                groups.mapNotNull { group ->
                    val filteredIds = group.actionIds.filter { it in knownIds }
                    if (filteredIds.size >= 2) group.copy(actionIds = filteredIds) else null
                }
            }
            if (filtered.isNotEmpty()) {
                copy[trigger] = filtered
            }
        }
        return copy
    }

    @Synchronized
    fun getSuppressedAutoGroupsSnapshot(): Set<String> = suppressedAutoGroups.toSet()

    @Synchronized
    fun setActionGroups(triggerKey: String, groups: List<ActionGroupDefinition>) {
        if (triggerKey.isBlank()) return
        val sanitized = sanitizeGroupList(groups)
        val next = HashMap(actionGroupsByTrigger)
        if (sanitized.isEmpty()) {
            if (next.remove(triggerKey) != null) {
                actionGroupsByTrigger = next
                saveSettings()
            }
        } else if (next[triggerKey] != sanitized) {
            next[triggerKey] = sanitized
            actionGroupsByTrigger = next
            saveSettings()
        }
    }

    @Synchronized
    fun suppressAutoGroup(signature: String) {
        if (signature.isBlank()) return
        val next = HashSet(suppressedAutoGroups)
        if (next.add(signature)) {
            suppressedAutoGroups = next
            saveSettings()
        }
    }

    @Synchronized
    fun unsuppressAutoGroup(signature: String) {
        if (signature.isBlank()) return
        if (signature in suppressedAutoGroups) {
            suppressedAutoGroups = HashSet(suppressedAutoGroups).apply { remove(signature) }
            saveSettings()
        }
    }

    @Synchronized
    fun saveOrUpdateCustomGroup(
        triggerKey: String,
        group: ActionGroupDefinition,
        suppressAutoSignatures: Collection<String> = emptyList()
    ) {
        if (triggerKey.isBlank() || group.id.isBlank()) return
        val cleanActions = group.actionIds.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
        if (cleanActions.size < 2) {
            removeCustomGroup(triggerKey, group.id, suppressAutoSignatures.firstOrNull())
            return
        }
        val cleanGroup = ActionGroupDefinition(
            id = group.id.trim(),
            name = group.name.trim(),
            actionIds = cleanActions
        )
        val claimedIds = cleanActions.toHashSet()
        val existingList = actionGroupsByTrigger[triggerKey].orEmpty()
        val nextList = ArrayList<ActionGroupDefinition>(existingList.size + 1)
        var inserted = false
        for (existing in existingList) {
            if (existing.id == cleanGroup.id) {
                nextList.add(cleanGroup)
                inserted = true
            } else {
                val remaining = existing.actionIds.filter { it !in claimedIds }
                if (remaining.size >= 2) {
                    nextList.add(existing.copy(actionIds = remaining))
                }
            }
        }
        if (!inserted) {
            nextList.add(cleanGroup)
        }
        val nextMap = HashMap(actionGroupsByTrigger)
        nextMap[triggerKey] = nextList
        actionGroupsByTrigger = nextMap

        if (suppressAutoSignatures.isNotEmpty()) {
            val nextSuppressed = HashSet(suppressedAutoGroups)
            nextSuppressed.addAll(suppressAutoSignatures.filter { it.isNotBlank() })
            suppressedAutoGroups = nextSuppressed
        }
        saveSettings()
    }

    @Synchronized
    fun removeCustomGroup(
        triggerKey: String,
        groupId: String,
        suppressAutoSignature: String? = null
    ) {
        var changed = false
        if (triggerKey.isNotBlank() && groupId.isNotBlank()) {
            val existingList = actionGroupsByTrigger[triggerKey]
            if (existingList != null) {
                val nextList = existingList.filter { it.id != groupId }
                if (nextList.size != existingList.size) {
                    val nextMap = HashMap(actionGroupsByTrigger)
                    if (nextList.isEmpty()) {
                        nextMap.remove(triggerKey)
                    } else {
                        nextMap[triggerKey] = nextList
                    }
                    actionGroupsByTrigger = nextMap
                    changed = true
                }
            }
        }
        if (!suppressAutoSignature.isNullOrBlank()) {
            val nextSuppressed = HashSet(suppressedAutoGroups)
            if (nextSuppressed.add(suppressAutoSignature)) {
                suppressedAutoGroups = nextSuppressed
                changed = true
            }
        }
        if (changed) {
            saveSettings()
        }
        if (groupId.startsWith("GRP:")) {
            val groupRuleKey = groupSmartRuleKey(groupId)
            if (groupRuleKey in smartRules) {
                setSmartRule(groupRuleKey, null)
            }
        }
    }

    @Synchronized
    fun ungroupEntry(triggerKey: String, entry: RadialEntry) {
        if (!entry.isGroup) return
        if (entry.isAutoGroup) {
            val sig = entry.autoSignature
            if (!sig.isNullOrBlank()) {
                suppressAutoGroup(sig)
            }
        } else {
            removeCustomGroup(triggerKey, entry.entryId, entry.autoSignature)
        }
    }

    @Synchronized
    fun mergeEntriesIntoGroup(
        triggerKey: String,
        sourceEntry: RadialEntry,
        targetEntry: RadialEntry,
        visibleEntryIds: List<String> = emptyList()
    ): ActionGroupDefinition? {
        if (triggerKey.isBlank() || sourceEntry.entryId == targetEntry.entryId) return null
        val combinedIds = LinkedHashSet<String>()
        for (m in targetEntry.members) {
            if (m.id.isNotBlank()) combinedIds.add(m.id)
        }
        for (m in sourceEntry.members) {
            if (m.id.isNotBlank()) combinedIds.add(m.id)
        }
        if (combinedIds.size < 2) return null

        val newGroupId = if (!targetEntry.isAutoGroup && targetEntry.isGroup && targetEntry.entryId.startsWith("GRP:")) {
            targetEntry.entryId
        } else if (!sourceEntry.isAutoGroup && sourceEntry.isGroup && sourceEntry.entryId.startsWith("GRP:")) {
            sourceEntry.entryId
        } else {
            "GRP:${UUID.randomUUID().toString().substring(0, 8)}"
        }
        val groupName = targetEntry.customName.ifBlank { sourceEntry.customName }
        val newGroup = ActionGroupDefinition(
            id = newGroupId,
            name = groupName,
            actionIds = combinedIds.toList()
        )
        val suppressedSigs = listOfNotNull(
            targetEntry.autoSignature?.takeIf { targetEntry.isAutoGroup },
            sourceEntry.autoSignature?.takeIf { sourceEntry.isAutoGroup }
        )
        saveOrUpdateCustomGroup(triggerKey, newGroup, suppressedSigs)
        val newRuleKey = groupSmartRuleKey(newGroupId)
        for (sourceOrTarget in listOf(targetEntry, sourceEntry)) {
            if (sourceOrTarget.isGroup && sourceOrTarget.entryId != newGroupId) {
                val oldRuleKey = groupSmartRuleKey(sourceOrTarget.entryId)
                val migratedRule = smartRules[oldRuleKey]
                if (migratedRule != null) {
                    if (newRuleKey !in smartRules) {
                        setSmartRule(newRuleKey, migratedRule)
                    }
                    setSmartRule(oldRuleKey, null)
                }
            }
        }

        // Preserve target slot position in customSliceOrderByTrigger
        val existingOrder = customSliceOrderByTrigger[triggerKey].orEmpty()
        val baseOrder = ArrayList<String>(existingOrder.size + visibleEntryIds.size)
        val seenOrder = HashSet<String>()
        for (id in existingOrder) {
            if (id.isNotBlank() && seenOrder.add(id)) baseOrder.add(id)
        }
        for (id in visibleEntryIds) {
            if (id.isNotBlank() && seenOrder.add(id)) baseOrder.add(id)
        }
        val updatedOrder = ArrayList<String>(baseOrder.size)
        var replacedTarget = false
        for (id in baseOrder) {
            if (id == sourceEntry.entryId) continue
            if (id == targetEntry.entryId) {
                if (newGroupId !in updatedOrder) {
                    updatedOrder.add(newGroupId)
                }
                replacedTarget = true
            } else if (id !in combinedIds) {
                updatedOrder.add(id)
            }
        }
        if (!replacedTarget && newGroupId !in updatedOrder) {
            updatedOrder.add(newGroupId)
        }
        setCustomSliceOrder(triggerKey, updatedOrder)
        return newGroup
    }

    @Synchronized
    fun applyActionGroupsBatch(
        groupsByTrigger: Map<String, List<ActionGroupDefinition>>,
        suppressed: Collection<String>?,
        replaceExisting: Boolean,
        knownIds: Set<String> = emptySet()
    ) {
        val nextGroups = if (replaceExisting) HashMap() else HashMap(actionGroupsByTrigger)
        var changed = replaceExisting && actionGroupsByTrigger.isNotEmpty()
        for ((trigger, defs) in groupsByTrigger) {
            if (trigger.isBlank()) continue
            val filtered = defs.mapNotNull { def ->
                val cleanIds = def.actionIds.filter { it.isNotBlank() && (knownIds.isEmpty() || it in knownIds) }
                if (cleanIds.size >= 2) def.copy(actionIds = cleanIds) else null
            }
            val sanitized = sanitizeGroupList(filtered)
            if (sanitized.isEmpty()) {
                if (nextGroups.remove(trigger) != null) changed = true
            } else if (nextGroups.put(trigger, sanitized) != sanitized) {
                changed = true
            }
        }
        val nextSuppressed = if (replaceExisting) HashSet() else HashSet(suppressedAutoGroups)
        if (replaceExisting && suppressedAutoGroups.isNotEmpty()) changed = true
        if (suppressed != null) {
            for (sig in suppressed) {
                if (sig.isNotBlank() && nextSuppressed.add(sig)) {
                    changed = true
                }
            }
        }
        if (changed) {
            actionGroupsByTrigger = nextGroups
            suppressedAutoGroups = nextSuppressed
            saveSettings()
        }
    }

    private fun sanitizeGroupList(groups: List<ActionGroupDefinition>): List<ActionGroupDefinition> {
        if (groups.isEmpty()) return emptyList()
        val seenGroupIds = HashSet<String>()
        val seenActionIds = HashSet<String>()
        val result = ArrayList<ActionGroupDefinition>(groups.size)
        for (group in groups) {
            val gid = group.id.trim()
            if (gid.isEmpty() || !seenGroupIds.add(gid)) continue
            val members = group.actionIds.asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && seenActionIds.add(it) }
                .toList()
            if (members.size >= 2) {
                result.add(ActionGroupDefinition(id = gid, name = group.name.trim(), actionIds = members))
            }
        }
        return result
    }

    @Synchronized
    fun resetAllToDefaults(allBindings: List<KeyBindingSnapshot>) {
        ignoredIds = HashSet()
        manuallyUnignoredIds = HashSet()
        ignoreTimings = HashMap()
        rightAltIds = HashSet()
        rightShiftIds = HashSet()
        rightCtrlIds = HashSet()
        customChords = HashMap()
        contextOverrides = HashMap(DEFAULT_CONTEXT_OVERRIDES)
        smartRules = HashMap()
        customSliceOrderByTrigger = HashMap()
        actionGroupsByTrigger = HashMap()
        suppressedAutoGroups = HashSet()
        combatScrollMode = false
        rememberChoice = true
        smartRulesEnabled = true
        autoGroupSameModDefaultKey = true
        selectedPresetProfile = FirstRunPresetChoice.NONE
        themeCustomizationState = ThemeCustomizationState()
        defaultsSeeded = true
        saveRightSideModifiers()
        saveCustomChords()
        saveContextOverrides()
        saveSmartRules()
        saveSettings()
        saveThemeSelection()
        applyAutoIgnoreRules(allBindings, forceSave = true)
    }

    fun buildPresetDocument(
        name: String,
        allBindings: List<KeyBindingSnapshot>,
        description: String = ""
    ): PresetDocumentDto {
        val bindMap = LinkedHashMap<String, PresetBindDto>(allBindings.size)
        for (snapshot in allBindings.sortedBy { it.id }) {
            val custom = snapshot.customModifier?.takeUnless {
                it.isUnknown || QuickBindPlanner.isSystemSuperOrPrintScreenKey(it)
            }
            bindMap[snapshot.id] = PresetBindDto(
                inputType = snapshot.key.type.name,
                keyValue = snapshot.key.value,
                modifier = snapshot.modifier.name,
                customModifierType = custom?.type?.name,
                customModifierValue = custom?.value ?: -1,
                customModifierNameKey = custom?.nameKey,
                customModifierLabel = custom?.displayLabel
            )
        }
        val overrideMap = contextOverrides.entries
            .sortedBy { it.key }
            .associate { it.key to it.value.name }
        val timingMap = ignoredIds.asSequence()
            .filter { it != MOD_OPEN_MANAGER_KEY_ID }
            .map { id -> id to getIgnoreTiming(id).name }
            .sortedBy { it.first }
            .toMap()
        val smartRulesMap = LinkedHashMap<String, SmartRuleDto>()
        for ((id, condition) in smartRules.entries.sortedBy { it.key }) {
            val dto = SmartRuleDto.fromCondition(condition) ?: continue
            smartRulesMap[id] = dto
        }
        val groupsDtoMap = LinkedHashMap<String, List<ActionGroupDto>>()
        for ((trigger, defs) in getAllActionGroupsSnapshot().entries.sortedBy { it.key }) {
            val dtos = defs.mapNotNull { ActionGroupDto.fromDefinition(it) }
            if (dtos.isNotEmpty()) {
                groupsDtoMap[trigger] = dtos
            }
        }
        val currentState = themeCustomizationState
        val baseProfile = themeRepository.findById(currentState.activeThemeId) ?: BuiltInThemes.MODERN_DARK
        return PresetDocumentDto(
            schemaVersion = 1,
            name = name.ifBlank { "Custom Preset" },
            description = description,
            replaceBinds = true,
            replaceContextOverrides = true,
            replaceIgnored = true,
            replaceSmartRules = true,
            binds = bindMap,
            contextOverrides = overrideMap,
            modContextOverrides = emptyMap(),
            ignoredKeyMappings = ignoredIds.sorted(),
            ignoreTimings = timingMap,
            smartRules = smartRulesMap,
            customSliceOrderByTrigger = getCustomSliceOrdersSnapshot(),
            autoGroupSameModDefaultKey = autoGroupSameModDefaultKey,
            actionGroupsByTrigger = groupsDtoMap,
            suppressedAutoGroups = suppressedAutoGroups.sorted(),
            themeConfig = ThemePresetDto.fromState(currentState, baseProfile)
        )
    }

    fun exportPresetToJson(doc: PresetDocumentDto): String = gson.toJson(doc)

    fun parsePresetFromJson(json: String): PresetDocumentDto? {
        if (json.isBlank()) return null
        return runCatching {
            val parsed = gson.fromJson(json, PresetDocumentDto::class.java) ?: return null
            if (parsed.schemaVersion <= 0) return null
            normalizePresetDocument(parsed)
        }.getOrNull()
    }

    private fun normalizePresetDocument(doc: PresetDocumentDto): PresetDocumentDto {
        val ignoredList: List<String> = doc.ignoredKeyMappings ?: emptyList()
        val rawTimings: Map<String, String> = doc.ignoreTimings ?: emptyMap()
        if (ignoredList.isEmpty() && rawTimings.isEmpty()) return doc
        val normalizedTimings = LinkedHashMap<String, String>(rawTimings.size + ignoredList.size)
        for ((id, rawTiming) in rawTimings) {
            if (id.isBlank() || id == MOD_OPEN_MANAGER_KEY_ID) continue
            val valid = runCatching { IgnoreExecutionTiming.valueOf(rawTiming.trim().uppercase()) }.getOrNull()
            if (valid != null) {
                normalizedTimings[id] = valid.name
            }
        }
        for (id in ignoredList) {
            if (id.isBlank() || id == MOD_OPEN_MANAGER_KEY_ID) continue
            if (id !in normalizedTimings) {
                normalizedTimings[id] = IgnoreExecutionTiming.ALWAYS_ON_PRESS.name
            }
        }
        return if (normalizedTimings == rawTimings) doc else doc.copy(ignoreTimings = normalizedTimings)
    }

    fun sanitizePresetFileName(rawName: String): String {
        val cleaned = rawName
            .trim()
            .replace(Regex("[^a-zA-Z0-9._\\- ]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim('.', ' ')
        return cleaned.ifBlank { "preset" }
    }

    fun listPresetNames(): List<String> {
        Files.createDirectories(presetsDir)
        return runCatching {
            Files.list(presetsDir).use { stream ->
                stream
                    .filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json", ignoreCase = true) }
                    .map { it.fileName.toString().removeSuffix(".json").removeSuffix(".JSON") }
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .toList()
            }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun savePresetFile(rawName: String, doc: PresetDocumentDto): String {
        Files.createDirectories(presetsDir)
        val safeName = sanitizePresetFileName(rawName)
        val normalizedDoc = if (doc.name.isBlank()) doc.copy(name = safeName) else doc
        val targetFile = presetsDir.resolve("$safeName.json")
        Files.writeString(targetFile, gson.toJson(normalizedDoc))
        return safeName
    }

    fun loadPresetFile(name: String): PresetDocumentDto? {
        val safeName = sanitizePresetFileName(name)
        val targetFile = presetsDir.resolve("$safeName.json")
        if (!Files.exists(targetFile)) return null
        return runCatching {
            parsePresetFromJson(Files.readString(targetFile))
        }.getOrNull()
    }

    @Synchronized
    fun deletePresetFile(name: String): Boolean {
        val safeName = sanitizePresetFileName(name)
        val targetFile = presetsDir.resolve("$safeName.json")
        return runCatching { Files.deleteIfExists(targetFile) }.getOrDefault(false)
    }

    fun isRightAlt(keyMappingId: String): Boolean = keyMappingId in rightAltIds
    fun isRightShift(keyMappingId: String): Boolean = keyMappingId in rightShiftIds
    fun isRightCtrl(keyMappingId: String): Boolean = keyMappingId in rightCtrlIds

    fun getRightSideModifier(keyMappingId: String): KeyModifierType? = when {
        keyMappingId in rightAltIds -> KeyModifierType.RIGHT_ALT
        keyMappingId in rightShiftIds -> KeyModifierType.RIGHT_SHIFT
        keyMappingId in rightCtrlIds -> KeyModifierType.RIGHT_CONTROL
        else -> null
    }

    fun getRightSideModifiersSnapshot(knownIds: Set<String> = emptySet()): Map<String, KeyModifierType> {
        val result = HashMap<String, KeyModifierType>(rightAltIds.size + rightShiftIds.size + rightCtrlIds.size)
        for (id in rightAltIds) {
            if (knownIds.isEmpty() || id in knownIds) result[id] = KeyModifierType.RIGHT_ALT
        }
        for (id in rightShiftIds) {
            if (knownIds.isEmpty() || id in knownIds) result[id] = KeyModifierType.RIGHT_SHIFT
        }
        for (id in rightCtrlIds) {
            if (knownIds.isEmpty() || id in knownIds) result[id] = KeyModifierType.RIGHT_CONTROL
        }
        return result
    }

    @Synchronized
    fun setRightAlt(keyMappingId: String, enabled: Boolean) {
        if ((keyMappingId in rightAltIds) == enabled) return
        val nextAlt = HashSet(rightAltIds)
        val nextShift = HashSet(rightShiftIds)
        val nextCtrl = HashSet(rightCtrlIds)
        if (enabled) {
            nextAlt.add(keyMappingId)
            nextShift.remove(keyMappingId)
            nextCtrl.remove(keyMappingId)
        } else {
            nextAlt.remove(keyMappingId)
        }
        rightAltIds = nextAlt
        rightShiftIds = nextShift
        rightCtrlIds = nextCtrl
        saveRightSideModifiers()
    }

    @Synchronized
    fun setRightSideModifier(keyMappingId: String, modifier: KeyModifierType?) {
        val target = when (modifier) {
            KeyModifierType.RIGHT_ALT,
            KeyModifierType.RIGHT_SHIFT,
            KeyModifierType.RIGHT_CONTROL -> modifier
            else -> null
        }
        if (getRightSideModifier(keyMappingId) == target) return
        val nextAlt = HashSet(rightAltIds).apply { remove(keyMappingId) }
        val nextShift = HashSet(rightShiftIds).apply { remove(keyMappingId) }
        val nextCtrl = HashSet(rightCtrlIds).apply { remove(keyMappingId) }
        when (target) {
            KeyModifierType.RIGHT_ALT -> nextAlt.add(keyMappingId)
            KeyModifierType.RIGHT_SHIFT -> nextShift.add(keyMappingId)
            KeyModifierType.RIGHT_CONTROL -> nextCtrl.add(keyMappingId)
            else -> {}
        }
        rightAltIds = nextAlt
        rightShiftIds = nextShift
        rightCtrlIds = nextCtrl
        saveRightSideModifiers()
    }

    fun getCustomModifier(keyMappingId: String): KeyCode? = customChords[keyMappingId]

    fun getAllCustomChordsSnapshot(knownIds: Set<String> = emptySet()): Map<String, KeyCode> {
        if (knownIds.isEmpty()) return customChords.toMap()
        val result = LinkedHashMap<String, KeyCode>()
        for ((id, key) in customChords) {
            if (id in knownIds) {
                result[id] = key
            }
        }
        return result
    }

    fun hasCustomChordsForModifier(modifierKey: KeyCode): Boolean {
        if (modifierKey.isUnknown) return false
        val current = customChords
        if (current.isEmpty()) return false
        return current.values.any { !it.isUnknown && it.type == modifierKey.type && it.value == modifierKey.value }
    }

    fun getBindingIdsUsingCustomModifier(modifierKey: KeyCode): List<String> {
        if (modifierKey.isUnknown) return emptyList()
        val current = customChords
        if (current.isEmpty()) return emptyList()
        return current.entries
            .filter { (_, modKey) -> !modKey.isUnknown && modKey.type == modifierKey.type && modKey.value == modifierKey.value }
            .map { it.key }
    }

    @Synchronized
    fun setCustomModifier(keyMappingId: String, modifierKey: KeyCode?) {
        val cleanKey = modifierKey?.takeUnless {
            it.isUnknown || QuickBindPlanner.isSystemSuperOrPrintScreenKey(it)
        }
        val existing = customChords[keyMappingId]
        if (existing == cleanKey) return
        val next = HashMap(customChords)
        if (cleanKey == null) {
            next.remove(keyMappingId)
        } else {
            next[keyMappingId] = cleanKey
        }
        customChords = next
        saveCustomChords()
    }

    fun isCombatScrollMode(): Boolean = combatScrollMode

    @Synchronized
    fun setCombatScrollMode(enabled: Boolean) {
        if (combatScrollMode != enabled) {
            combatScrollMode = enabled
            saveSettings()
        }
    }

    @Synchronized
    fun toggleCombatScrollMode(): Boolean {
        combatScrollMode = !combatScrollMode
        saveSettings()
        return combatScrollMode
    }

    fun isRememberChoice(): Boolean = rememberChoice

    @Synchronized
    fun setRememberChoice(enabled: Boolean) {
        if (rememberChoice != enabled) {
            rememberChoice = enabled
            saveSettings()
        }
    }

    @Synchronized
    fun toggleRememberChoice(): Boolean {
        rememberChoice = !rememberChoice
        saveSettings()
        return rememberChoice
    }

    fun isSmartRulesEnabled(): Boolean = smartRulesEnabled

    @Synchronized
    fun setSmartRulesEnabled(enabled: Boolean) {
        if (smartRulesEnabled != enabled) {
            smartRulesEnabled = enabled
            saveSettings()
        }
    }

    @Synchronized
    fun toggleSmartRulesEnabled(): Boolean {
        smartRulesEnabled = !smartRulesEnabled
        saveSettings()
        return smartRulesEnabled
    }

    private fun loadIgnored() {
        val loadedIgnored = HashSet<String>()
        val loadedManual = HashSet<String>()
        val loadedTimings = HashMap<String, IgnoreExecutionTiming>()
        defaultsSeeded = false
        if (!Files.exists(ignoredFile)) {
            loadedIgnored.addAll(DEFAULT_IGNORED_TRIGGERS)
            for (ignoredId in loadedIgnored) {
                loadedTimings[ignoredId] = IgnoreExecutionTiming.ALWAYS_ON_PRESS
            }
            ignoredIds = loadedIgnored
            manuallyUnignoredIds = loadedManual
            ignoreTimings = loadedTimings
            defaultsSeeded = true
            saveIgnored()
            return
        }
        runCatching {
            val content = Files.readString(ignoredFile)
            val dto = gson.fromJson(content, IgnoredConfigDto::class.java)
            if (dto?.manuallyUnignoredTriggers != null) {
                for (id in dto.manuallyUnignoredTriggers) {
                    if (id.isNotBlank()) loadedManual.add(id)
                }
            }
            if (dto?.ignoredKeyMappings != null) {
                for (id in dto.ignoredKeyMappings) {
                    if (id.isNotBlank() && id != MOD_OPEN_MANAGER_KEY_ID && id !in loadedManual) {
                        loadedIgnored.add(id)
                    }
                }
            }
            if (dto?.ignoreTimings != null) {
                for ((id, timingName) in dto.ignoreTimings) {
                    if (id.isBlank() || id == MOD_OPEN_MANAGER_KEY_ID) continue
                    val parsedTiming = runCatching { IgnoreExecutionTiming.valueOf(timingName) }.getOrNull()
                    val mustKeepBeforeOpen = id in loadedIgnored || id in DEFAULT_ALWAYS_ON_PRESS_TRIGGERS
                    if (parsedTiming != null && (parsedTiming != IgnoreExecutionTiming.BEFORE_OPEN || mustKeepBeforeOpen)) {
                        loadedTimings[id] = parsedTiming
                    }
                }
            }
            var shouldSave = false
            if (dto?.defaultsSeeded != true) {
                for (coreId in DEFAULT_IGNORED_TRIGGERS) {
                    if (coreId != MOD_OPEN_MANAGER_KEY_ID && coreId !in loadedManual) loadedIgnored.add(coreId)
                }
                shouldSave = true
            }
            for (ignoredId in loadedIgnored) {
                if (ignoredId !in loadedTimings) {
                    loadedTimings[ignoredId] = IgnoreExecutionTiming.ALWAYS_ON_PRESS
                    shouldSave = true
                }
            }
            for (alwaysId in DEFAULT_ALWAYS_ON_PRESS_TRIGGERS) {
                if (alwaysId !in loadedManual && alwaysId !in loadedTimings) {
                    loadedTimings[alwaysId] = IgnoreExecutionTiming.ALWAYS_ON_PRESS
                    shouldSave = true
                }
            }
            manuallyUnignoredIds = loadedManual
            ignoredIds = loadedIgnored
            ignoreTimings = loadedTimings
            defaultsSeeded = true
            if (shouldSave) {
                saveIgnored()
            }
        }.onFailure { err ->
            if (err is JsonSyntaxException) {
                loadedIgnored.addAll(DEFAULT_IGNORED_TRIGGERS)
                for (ignoredId in loadedIgnored) {
                    loadedTimings[ignoredId] = IgnoreExecutionTiming.ALWAYS_ON_PRESS
                }
                ignoredIds = loadedIgnored
                manuallyUnignoredIds = loadedManual
                ignoreTimings = loadedTimings
                defaultsSeeded = true
                saveIgnored()
            } else {
                ignoredIds = loadedIgnored
                manuallyUnignoredIds = loadedManual
                ignoreTimings = loadedTimings
            }
        }
    }

    private fun saveIgnored() {
        Files.createDirectories(configDir)
        val timingDtoMap = ignoreTimings.entries
            .filter { (id, timing) ->
                timing != IgnoreExecutionTiming.BEFORE_OPEN ||
                    id in ignoredIds ||
                    id in DEFAULT_ALWAYS_ON_PRESS_TRIGGERS
            }
            .sortedBy { it.key }
            .associateTo(LinkedHashMap()) { it.key to it.value.name }
        val dto = IgnoredConfigDto(
            defaultsSeeded = defaultsSeeded,
            ignoredKeyMappings = ignoredIds.sorted().toMutableList(),
            manuallyUnignoredTriggers = manuallyUnignoredIds.sorted().toMutableList(),
            ignoreTimings = timingDtoMap
        )
        Files.writeString(ignoredFile, gson.toJson(dto))
    }

    private fun loadRightSideModifiers() {
        val loadedAlt = HashSet<String>()
        val loadedShift = HashSet<String>()
        val loadedCtrl = HashSet<String>()
        if (!Files.exists(rightAltFile)) {
            rightAltIds = loadedAlt
            rightShiftIds = loadedShift
            rightCtrlIds = loadedCtrl
            saveRightSideModifiers()
            return
        }
        runCatching {
            val content = Files.readString(rightAltFile)
            val dto = gson.fromJson(content, RightAltConfigDto::class.java)
            dto?.rightAltKeyMappings?.forEach { if (it.isNotBlank()) loadedAlt.add(it) }
            dto?.rightShiftKeyMappings?.forEach { if (it.isNotBlank()) loadedShift.add(it) }
            dto?.rightCtrlKeyMappings?.forEach { if (it.isNotBlank()) loadedCtrl.add(it) }
            rightAltIds = loadedAlt
            rightShiftIds = loadedShift
            rightCtrlIds = loadedCtrl
        }.onFailure { err ->
            rightAltIds = loadedAlt
            rightShiftIds = loadedShift
            rightCtrlIds = loadedCtrl
            if (err is JsonSyntaxException) {
                saveRightSideModifiers()
            }
        }
    }

    private fun saveRightSideModifiers() {
        Files.createDirectories(configDir)
        val dto = RightAltConfigDto(
            rightAltKeyMappings = rightAltIds.sorted().toMutableList(),
            rightShiftKeyMappings = rightShiftIds.sorted().toMutableList(),
            rightCtrlKeyMappings = rightCtrlIds.sorted().toMutableList()
        )
        Files.writeString(rightAltFile, gson.toJson(dto))
    }

    private fun loadCustomChords() {
        val loaded = HashMap<String, KeyCode>()
        if (!Files.exists(chordsFile)) {
            customChords = loaded
            saveCustomChords()
            return
        }
        var sanitizedSystemKey = false
        runCatching {
            val content = Files.readString(chordsFile)
            val dto = gson.fromJson(content, CustomChordsConfigDto::class.java)
            dto?.chords?.forEach { entry ->
                if (entry.keyMappingId.isNotBlank() && entry.keyValue >= 0) {
                    val inputType = runCatching { KeyInputType.valueOf(entry.inputType) }
                        .getOrDefault(KeyInputType.KEYBOARD)
                    val parsedKey = KeyCode(
                        type = inputType,
                        value = entry.keyValue,
                        nameKey = entry.nameKey.ifBlank { "key.unknown" },
                        displayLabel = entry.displayLabel.ifBlank { entry.keyValue.toString() }
                    )
                    if (QuickBindPlanner.isSystemSuperOrPrintScreenKey(parsedKey)) {
                        sanitizedSystemKey = true
                    } else {
                        loaded[entry.keyMappingId] = parsedKey
                    }
                }
            }
            customChords = loaded
            if (sanitizedSystemKey) {
                saveCustomChords()
            }
        }.onFailure { err ->
            customChords = loaded
            if (err is JsonSyntaxException) {
                saveCustomChords()
            }
        }
    }

    private fun saveCustomChords() {
        Files.createDirectories(configDir)
        val entries = customChords.entries
            .sortedBy { it.key }
            .map { (id, key) ->
                CustomChordEntryDto(
                    keyMappingId = id,
                    inputType = key.type.name,
                    keyValue = key.value,
                    nameKey = key.nameKey,
                    displayLabel = key.displayLabel
                )
            }
            .toMutableList()
        Files.writeString(chordsFile, gson.toJson(CustomChordsConfigDto(entries)))
    }

    private fun loadContextOverrides() {
        val loaded = HashMap<String, ContextOverrideMode>()
        if (!Files.exists(contextOverridesFile)) {
            loaded.putAll(DEFAULT_CONTEXT_OVERRIDES)
            contextOverrides = loaded
            saveContextOverrides()
            return
        }
        runCatching {
            val content = Files.readString(contextOverridesFile)
            val dto = gson.fromJson(content, ContextOverrideConfigDto::class.java)
            dto?.overrides?.forEach { (id, modeName) ->
                if (id.isNotBlank()) {
                    val mode = runCatching { ContextOverrideMode.valueOf(modeName) }.getOrNull()
                    if (mode != null && mode != ContextOverrideMode.DEFAULT) {
                        loaded[id] = mode
                    }
                }
            }
            contextOverrides = loaded
        }.onFailure { err ->
            if (err is JsonSyntaxException) {
                loaded.putAll(DEFAULT_CONTEXT_OVERRIDES)
                contextOverrides = loaded
                saveContextOverrides()
            } else {
                contextOverrides = loaded
            }
        }
    }

    private fun saveContextOverrides() {
        Files.createDirectories(configDir)
        val dto = ContextOverrideConfigDto(
            overrides = contextOverrides.entries
                .filter { it.value != ContextOverrideMode.DEFAULT }
                .sortedBy { it.key }
                .associateTo(LinkedHashMap()) { it.key to it.value.name }
        )
        Files.writeString(contextOverridesFile, gson.toJson(dto))
    }

    private fun loadSmartRules() {
        val loaded = HashMap<String, SmartRuleCondition>()
        if (!Files.exists(smartRulesFile)) {
            smartRules = loaded
            saveSmartRules()
            return
        }
        runCatching {
            val content = Files.readString(smartRulesFile)
            val dto = gson.fromJson(content, SmartRulesConfigDto::class.java)
            dto?.rules?.forEach { (id, ruleDto) ->
                if (id.isNotBlank()) {
                    val condition = ruleDto.toCondition()
                    if (condition != null) {
                        loaded[id] = condition
                    }
                }
            }
            smartRules = loaded
        }.onFailure { err ->
            smartRules = loaded
            if (err is JsonSyntaxException) {
                saveSmartRules()
            }
        }
    }

    private fun saveSmartRules() {
        Files.createDirectories(configDir)
        val dtoMap = LinkedHashMap<String, SmartRuleDto>()
        for ((id, rule) in smartRules.entries.sortedBy { it.key }) {
            val serialized = SmartRuleDto.fromCondition(rule) ?: continue
            dtoMap[id] = serialized
        }
        Files.writeString(smartRulesFile, gson.toJson(SmartRulesConfigDto(dtoMap)))
    }

    private fun loadSettings() {
        combatScrollMode = false
        rememberChoice = true
        smartRulesEnabled = true
        autoGroupSameModDefaultKey = true
        selectedPresetProfile = FirstRunPresetChoice.NONE
        customSliceOrderByTrigger = HashMap()
        actionGroupsByTrigger = HashMap()
        suppressedAutoGroups = HashSet()
        if (!Files.exists(settingsFile)) {
            saveSettings()
            return
        }
        runCatching {
            val content = Files.readString(settingsFile)
            val dto = gson.fromJson(content, SettingsConfigDto::class.java)
            combatScrollMode = dto?.combatScrollMode ?: false
            rememberChoice = dto?.rememberChoice ?: true
            smartRulesEnabled = dto?.smartRulesEnabled ?: true
            autoGroupSameModDefaultKey = dto?.autoGroupSameModDefaultKey ?: true
            selectedPresetProfile = dto?.selectedPresetProfile
                ?.let { runCatching { FirstRunPresetChoice.valueOf(it) }.getOrNull() }
                ?: FirstRunPresetChoice.NONE
            val loadedOrders = HashMap<String, List<String>>()
            dto?.customSliceOrderByTrigger?.forEach { (trigger, ids) ->
                if (!trigger.isNullOrBlank() && ids != null) {
                    val sanitized = ids.asSequence().filter { !it.isNullOrBlank() }.distinct().toList()
                    if (sanitized.isNotEmpty()) {
                        loadedOrders[trigger] = sanitized
                    }
                }
            }
            customSliceOrderByTrigger = loadedOrders

            val loadedGroups = HashMap<String, List<ActionGroupDefinition>>()
            dto?.actionGroupsByTrigger?.forEach { (trigger, groupDtos) ->
                if (!trigger.isNullOrBlank() && groupDtos != null) {
                    val defs = groupDtos.mapNotNull { it.toDefinition() }
                    val sanitized = sanitizeGroupList(defs)
                    if (sanitized.isNotEmpty()) {
                        loadedGroups[trigger] = sanitized
                    }
                }
            }
            actionGroupsByTrigger = loadedGroups

            val loadedSuppressed = HashSet<String>()
            dto?.suppressedAutoGroups?.forEach { sig ->
                if (!sig.isNullOrBlank()) {
                    loadedSuppressed.add(sig.trim())
                }
            }
            suppressedAutoGroups = loadedSuppressed
        }.onFailure { err ->
            if (err is JsonSyntaxException) {
                saveSettings()
            }
        }
    }

    private fun saveSettings() {
        Files.createDirectories(configDir)
        val groupDtosMap = LinkedHashMap<String, List<ActionGroupDto>>()
        for ((trigger, defs) in actionGroupsByTrigger.entries.sortedBy { it.key }) {
            val dtos = defs.mapNotNull { ActionGroupDto.fromDefinition(it) }
            if (dtos.isNotEmpty()) {
                groupDtosMap[trigger] = dtos
            }
        }
        val dto = SettingsConfigDto(
            combatScrollMode = combatScrollMode,
            rememberChoice = rememberChoice,
            smartRulesEnabled = smartRulesEnabled,
            autoGroupSameModDefaultKey = autoGroupSameModDefaultKey,
            selectedPresetProfile = selectedPresetProfile.name,
            customSliceOrderByTrigger = getCustomSliceOrdersSnapshot(),
            actionGroupsByTrigger = groupDtosMap,
            suppressedAutoGroups = suppressedAutoGroups.sorted()
        )
        Files.writeString(settingsFile, gson.toJson(dto))
    }

    fun getAvailableThemes(): List<UiThemeProfile> = themeRepository.getThemes()

    fun getThemesDirectory(): Path = themeRepository.themesDir

    fun getThemeCustomizationState(): ThemeCustomizationState = themeCustomizationState

    fun getResolvedActiveTheme(): ResolvedUiThemeProfile {
        val state = themeCustomizationState
        val base = themeRepository.findById(state.activeThemeId) ?: BuiltInThemes.MODERN_DARK
        return state.resolve(base)
    }

    @Synchronized
    fun selectTheme(themeId: String): ResolvedUiThemeProfile {
        val target = themeRepository.findById(themeId) ?: BuiltInThemes.MODERN_DARK
        themeCustomizationState = ThemeCustomizationState(activeThemeId = target.id)
        saveThemeSelection()
        return themeCustomizationState.resolve(target)
    }

    @Synchronized
    fun updateThemeCustomization(state: ThemeCustomizationState): ResolvedUiThemeProfile {
        val target = themeRepository.findById(state.activeThemeId) ?: BuiltInThemes.MODERN_DARK
        val sanitized = state.copy(
            activeThemeId = target.id,
            overrideOpacity = state.overrideOpacity?.coerceIn(UiThemeProfile.MIN_OPACITY, UiThemeProfile.MAX_OPACITY),
            overrideAccentColor = state.overrideAccentColor?.let { ThemeColorUtils.opaque(it) },
            overridePanelBgColor = state.overridePanelBgColor?.let { ThemeColorUtils.opaque(it) }
        )
        themeCustomizationState = sanitized
        saveThemeSelection()
        return sanitized.resolve(target)
    }

    @Synchronized
    fun resetThemeOverrides(): ResolvedUiThemeProfile {
        val currentId = themeCustomizationState.activeThemeId
        return selectTheme(currentId)
    }

    @Synchronized
    fun saveCurrentAsCustomTheme(displayName: String): UiThemeProfile {
        val resolved = getResolvedActiveTheme()
        val cleanName = displayName.trim().ifEmpty { "${resolved.profile.displayName} Custom" }
        val customId = ThemeColorUtils.sanitizeThemeId(cleanName)
        val newProfile = resolved.profile.copy(
            id = customId,
            displayName = cleanName,
            isBuiltIn = false,
            sourceLabel = "config"
        )
        val saved = themeRepository.saveCustomTheme(newProfile)
        themeCustomizationState = ThemeCustomizationState(activeThemeId = saved.id)
        saveThemeSelection()
        return saved
    }

    @Synchronized
    fun reloadThemes(resourcePackThemes: List<UiThemeProfile> = emptyList()): List<UiThemeProfile> {
        return themeRepository.reload(resourcePackThemes)
    }

    @Synchronized
    fun applyThemePreset(preset: ThemePresetDto?): ResolvedUiThemeProfile {
        if (preset == null) return getResolvedActiveTheme()
        val requestedId = ThemeColorUtils.sanitizeThemeId(preset.activeThemeId)
        if (themeRepository.findById(requestedId) == null && preset.fallbackTheme != null) {
            val fallbackProfile = preset.fallbackTheme.toProfile(fallbackId = requestedId, sourceLabel = "config")
            themeRepository.saveCustomTheme(fallbackProfile)
        }
        val state = preset.toCustomizationState()
        val target = themeRepository.findById(state.activeThemeId) ?: BuiltInThemes.MODERN_DARK
        val finalState = state.copy(activeThemeId = target.id)
        themeCustomizationState = finalState
        saveThemeSelection()
        return finalState.resolve(target)
    }

    private fun loadThemeSelection() {
        themeCustomizationState = ThemeCustomizationState()
        if (!Files.exists(themeFile)) {
            saveThemeSelection()
            return
        }
        runCatching {
            val content = Files.readString(themeFile)
            val dto = gson.fromJson(content, ThemeSelectionConfigDto::class.java)
            if (dto != null) {
                themeCustomizationState = dto.toState()
            }
        }.onFailure { err ->
            if (err is JsonSyntaxException) {
                saveThemeSelection()
            }
        }
    }

    private fun saveThemeSelection() {
        Files.createDirectories(configDir)
        val dto = ThemeSelectionConfigDto.fromState(themeCustomizationState)
        Files.writeString(themeFile, gson.toJson(dto))
    }

    companion object {
        private const val GLFW_LEFT_SHIFT = 340
        private const val GLFW_LEFT_CONTROL = 341
        private const val GLFW_LEFT_ALT = 342
        private const val GLFW_RIGHT_SHIFT = 344
        private const val GLFW_RIGHT_CONTROL = 345
        private const val GLFW_RIGHT_ALT = 346

        const val MOD_OPEN_MANAGER_KEY_ID = "key.easykeybind.open_manager"
        const val GROUP_SMART_RULE_PREFIX = "group:"

        fun groupSmartRuleKey(entryId: String): String =
            if (entryId.startsWith(GROUP_SMART_RULE_PREFIX)) entryId else "$GROUP_SMART_RULE_PREFIX$entryId"

        fun isGroupSmartRuleKey(ruleKey: String): Boolean =
            ruleKey.startsWith(GROUP_SMART_RULE_PREFIX)

        val MOVEMENT_ALWAYS_ON_PRESS_TRIGGERS: Set<String> = setOf(
            "key.jump",
            "key.sneak",
            "key.sprint",
            "key.left",
            "key.right",
            "key.back",
            "key.forward"
        )

        val CORE_GAMEPLAY_ACTION_TRIGGERS: Set<String> = setOf(
            "key.attack",
            "key.use"
        )

        val PROPAGATED_ALWAYS_ON_PRESS_TRIGGERS: Set<String> =
            MOVEMENT_ALWAYS_ON_PRESS_TRIGGERS + CORE_GAMEPLAY_ACTION_TRIGGERS

        val TOOLBAR_ACTIVATOR_TRIGGERS: Set<String> = setOf(
            "key.saveToolbarActivator",
            "key.loadToolbarActivator"
        )

        val DEFAULT_ALWAYS_ON_PRESS_TRIGGERS: Set<String> =
            PROPAGATED_ALWAYS_ON_PRESS_TRIGGERS + TOOLBAR_ACTIVATOR_TRIGGERS

        val DEFAULT_CONTEXT_OVERRIDES: Map<String, ContextOverrideMode> = mapOf(
            "key.saveToolbarActivator" to ContextOverrideMode.IN_GAME,
            "key.loadToolbarActivator" to ContextOverrideMode.IN_GAME
        )

        fun defaultIgnoreTimingFor(
            keyMappingId: String,
            isIgnored: Boolean = false
        ): IgnoreExecutionTiming =
            if (isIgnored || keyMappingId in DEFAULT_ALWAYS_ON_PRESS_TRIGGERS) {
                IgnoreExecutionTiming.ALWAYS_ON_PRESS
            } else {
                IgnoreExecutionTiming.BEFORE_OPEN
            }

        val CORE_VANILLA_TRIGGERS: Set<String> = setOf(
            // Movement
            "key.jump",
            "key.sneak",
            "key.sprint",
            "key.left",
            "key.right",
            "key.back",
            "key.forward",
            // Basic actions
            "key.attack",
            "key.pickItem",
            "key.use",
            "key.inventory",
            "key.swapOffhand",
            "key.drop",
            "key.loadToolbarActivator",
            "key.saveToolbarActivator",
            // Hotbar 1..9
            "key.hotbar.1",
            "key.hotbar.2",
            "key.hotbar.3",
            "key.hotbar.4",
            "key.hotbar.5",
            "key.hotbar.6",
            "key.hotbar.7",
            "key.hotbar.8",
            "key.hotbar.9"
        )

        val DEFAULT_IGNORED_TRIGGERS: Set<String> = CORE_VANILLA_TRIGGERS
    }
}
