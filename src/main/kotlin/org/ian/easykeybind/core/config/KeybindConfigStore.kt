package org.ian.easykeybind.core.config

import com.google.gson.GsonBuilder
import com.google.gson.JsonSyntaxException
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.core.model.KeyModifierType
import java.nio.file.Files
import java.nio.file.Path

class KeybindConfigStore(private val configDir: Path) {

    private data class IgnoredConfigDto(
        val defaultsSeeded: Boolean = false,
        val ignoredKeyMappings: MutableList<String> = mutableListOf(),
        val manuallyUnignoredTriggers: MutableList<String> = mutableListOf()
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

    private data class SettingsConfigDto(
        val combatScrollMode: Boolean = false,
        val rememberChoice: Boolean = false
    )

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

    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val ignoredFile: Path = configDir.resolve("easykeybind-ignored.json")
    private val rightAltFile: Path = configDir.resolve("easykeybind-right-alt.json")
    private val chordsFile: Path = configDir.resolve("easykeybind-chords.json")
    private val settingsFile: Path = configDir.resolve("easykeybind-settings.json")

    @Volatile
    private var ignoredIds: HashSet<String> = HashSet()

    @Volatile
    private var manuallyUnignoredIds: HashSet<String> = HashSet()

    @Volatile
    private var rightAltIds: HashSet<String> = HashSet()

    @Volatile
    private var rightShiftIds: HashSet<String> = HashSet()

    @Volatile
    private var rightCtrlIds: HashSet<String> = HashSet()

    @Volatile
    private var customChords: HashMap<String, KeyCode> = HashMap()

    @Volatile
    private var defaultsSeeded: Boolean = false

    @Volatile
    private var combatScrollMode: Boolean = false

    @Volatile
    private var rememberChoice: Boolean = false

    @Synchronized
    fun load() {
        Files.createDirectories(configDir)
        loadIgnored()
        loadRightSideModifiers()
        loadCustomChords()
        loadSettings()
    }

    fun isIgnored(keyMappingId: String): Boolean = keyMappingId in ignoredIds

    fun isManuallyUnignored(keyMappingId: String): Boolean = keyMappingId in manuallyUnignoredIds

    fun getIgnoredSnapshot(): Set<String> = ignoredIds.toSet()

    fun getManuallyUnignoredSnapshot(): Set<String> = manuallyUnignoredIds.toSet()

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
            if (keyMappingId in ignoredIds && keyMappingId !in manuallyUnignoredIds) return
            val nextIgnored = HashSet(ignoredIds).apply { add(keyMappingId) }
            val nextManual = HashSet(manuallyUnignoredIds).apply { remove(keyMappingId) }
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
    fun setIgnoredBatch(keyMappingIds: Collection<String>, ignored: Boolean) {
        if (keyMappingIds.isEmpty()) return
        val nextIgnored = HashSet(ignoredIds)
        val nextManual = HashSet(manuallyUnignoredIds)
        var changed = false
        for (id in keyMappingIds) {
            if (ignored && id == MOD_OPEN_MANAGER_KEY_ID) {
                if (nextIgnored.remove(id)) changed = true
                continue
            }
            if (ignored) {
                if (nextIgnored.add(id)) changed = true
                if (nextManual.remove(id)) changed = true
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
            true
        }
        ignoredIds = nextIgnored
        manuallyUnignoredIds = nextManual
        saveIgnored()
        return nowIgnored
    }

    /**
     * Automatically ignores DEFAULT_IGNORED_TRIGGERS and any KeyMapping (including newly added mods) that:
     * 1. Shares the exact same physical (key, modifier, customModifier) combination as a CORE_VANILLA_TRIGGER, OR
     * 2. Uses a combination where BOTH the main key and the modifier belong to the set of physical keys
     *    bound to CORE_VANILLA_TRIGGERS (e.g., Shift + LMB when Sneak=Shift and Attack=LMB),
     * unless explicitly listed in [manuallyUnignoredTriggers].
     */
    @Synchronized
    fun applyAutoIgnoreRules(allBindings: List<KeyBindingSnapshot>, forceSave: Boolean = false) {
        val coreKeys = HashSet<PhysicalKeyId>()
        val coreCombos = HashSet<PhysicalKeyCombo>()
        for (binding in allBindings) {
            if (binding.id in CORE_VANILLA_TRIGGERS && !binding.key.isUnknown) {
                val mainId = PhysicalKeyId(binding.key.type, binding.key.value)
                coreKeys.add(mainId)
                val customId = binding.customModifier?.takeUnless { it.isUnknown }
                    ?.let { PhysicalKeyId(it.type, it.value) }
                coreCombos.add(PhysicalKeyCombo(binding.key.type, binding.key.value, binding.modifier, customId))
            }
        }

        val nextIgnored = HashSet(ignoredIds)
        val manual = manuallyUnignoredIds
        var changed = !defaultsSeeded

        for (defaultId in DEFAULT_IGNORED_TRIGGERS) {
            if (defaultId !in manual && nextIgnored.add(defaultId)) {
                changed = true
            }
        }

        for (binding in allBindings) {
            if (binding.id == MOD_OPEN_MANAGER_KEY_ID || binding.id in manual) continue
            val isDefaultCore = binding.id in DEFAULT_IGNORED_TRIGGERS
            val mainId = if (!binding.key.isUnknown) PhysicalKeyId(binding.key.type, binding.key.value) else null
            val customId = binding.customModifier?.takeUnless { it.isUnknown }
                ?.let { PhysicalKeyId(it.type, it.value) }

            val sharesCoreCombo = mainId != null &&
                PhysicalKeyCombo(binding.key.type, binding.key.value, binding.modifier, customId) in coreCombos

            val bothMainAndModifierAreCoreKeys = mainId != null &&
                mainId in coreKeys &&
                modifierBelongsToCoreKeys(binding, coreKeys)

            if ((isDefaultCore || sharesCoreCombo || bothMainAndModifierAreCoreKeys) && nextIgnored.add(binding.id)) {
                changed = true
            }
        }

        defaultsSeeded = true
        if (changed || forceSave) {
            ignoredIds = nextIgnored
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
    fun resetAllToDefaults(allBindings: List<KeyBindingSnapshot>) {
        ignoredIds = HashSet()
        manuallyUnignoredIds = HashSet()
        rightAltIds = HashSet()
        rightShiftIds = HashSet()
        rightCtrlIds = HashSet()
        customChords = HashMap()
        combatScrollMode = false
        rememberChoice = false
        defaultsSeeded = true
        saveRightSideModifiers()
        saveCustomChords()
        saveSettings()
        applyAutoIgnoreRules(allBindings, forceSave = true)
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

    fun getRightSideModifiersSnapshot(): Map<String, KeyModifierType> {
        val result = HashMap<String, KeyModifierType>(rightAltIds.size + rightShiftIds.size + rightCtrlIds.size)
        for (id in rightAltIds) result[id] = KeyModifierType.RIGHT_ALT
        for (id in rightShiftIds) result[id] = KeyModifierType.RIGHT_SHIFT
        for (id in rightCtrlIds) result[id] = KeyModifierType.RIGHT_CONTROL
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

    fun getAllCustomChordsSnapshot(): Map<String, KeyCode> = customChords.toMap()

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
        val cleanKey = modifierKey?.takeUnless { it.isUnknown }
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

    private fun loadIgnored() {
        val loadedIgnored = HashSet<String>()
        val loadedManual = HashSet<String>()
        defaultsSeeded = false
        if (!Files.exists(ignoredFile)) {
            loadedIgnored.addAll(DEFAULT_IGNORED_TRIGGERS)
            ignoredIds = loadedIgnored
            manuallyUnignoredIds = loadedManual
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
            manuallyUnignoredIds = loadedManual
            if (dto?.defaultsSeeded != true) {
                for (coreId in DEFAULT_IGNORED_TRIGGERS) {
                    if (coreId != MOD_OPEN_MANAGER_KEY_ID && coreId !in loadedManual) loadedIgnored.add(coreId)
                }
                ignoredIds = loadedIgnored
                defaultsSeeded = true
                saveIgnored()
            } else {
                ignoredIds = loadedIgnored
                defaultsSeeded = true
            }
        }.onFailure { err ->
            if (err is JsonSyntaxException) {
                loadedIgnored.addAll(DEFAULT_IGNORED_TRIGGERS)
                ignoredIds = loadedIgnored
                manuallyUnignoredIds = loadedManual
                defaultsSeeded = true
                saveIgnored()
            } else {
                ignoredIds = loadedIgnored
                manuallyUnignoredIds = loadedManual
            }
        }
    }

    private fun saveIgnored() {
        Files.createDirectories(configDir)
        val dto = IgnoredConfigDto(
            defaultsSeeded = defaultsSeeded,
            ignoredKeyMappings = ignoredIds.sorted().toMutableList(),
            manuallyUnignoredTriggers = manuallyUnignoredIds.sorted().toMutableList()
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
        runCatching {
            val content = Files.readString(chordsFile)
            val dto = gson.fromJson(content, CustomChordsConfigDto::class.java)
            dto?.chords?.forEach { entry ->
                if (entry.keyMappingId.isNotBlank() && entry.keyValue >= 0) {
                    val inputType = runCatching { KeyInputType.valueOf(entry.inputType) }
                        .getOrDefault(KeyInputType.KEYBOARD)
                    loaded[entry.keyMappingId] = KeyCode(
                        type = inputType,
                        value = entry.keyValue,
                        nameKey = entry.nameKey.ifBlank { "key.unknown" },
                        displayLabel = entry.displayLabel.ifBlank { entry.keyValue.toString() }
                    )
                }
            }
            customChords = loaded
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

    private fun loadSettings() {
        combatScrollMode = false
        rememberChoice = false
        if (!Files.exists(settingsFile)) {
            saveSettings()
            return
        }
        runCatching {
            val content = Files.readString(settingsFile)
            val dto = gson.fromJson(content, SettingsConfigDto::class.java)
            combatScrollMode = dto?.combatScrollMode ?: false
            rememberChoice = dto?.rememberChoice ?: false
        }.onFailure { err ->
            if (err is JsonSyntaxException) {
                saveSettings()
            }
        }
    }

    private fun saveSettings() {
        Files.createDirectories(configDir)
        val dto = SettingsConfigDto(
            combatScrollMode = combatScrollMode,
            rememberChoice = rememberChoice
        )
        Files.writeString(settingsFile, gson.toJson(dto))
    }

    companion object {
        private const val GLFW_LEFT_SHIFT = 340
        private const val GLFW_LEFT_CONTROL = 341
        private const val GLFW_LEFT_ALT = 342
        private const val GLFW_RIGHT_SHIFT = 344
        private const val GLFW_RIGHT_CONTROL = 345
        private const val GLFW_RIGHT_ALT = 346

        const val MOD_OPEN_MANAGER_KEY_ID = "key.easykeybind.open_manager"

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
