package org.ian.easykeybind.platform

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.screens.Screen
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyContextType
import org.ian.easykeybind.core.model.KeyModifierType
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

data class ExternalBindEntry(
    val id: String,
    val categoryId: String,
    val modId: String,
    val modDisplayName: String,
    val key: InputConstants.Key,
    val standardModifier: KeyModifierType,
    val defaultKey: InputConstants.Key,
    val defaultStandardModifier: KeyModifierType,
    val defaultContext: KeyContextType,
    val adapterId: String
) {
    val isUnbound: Boolean
        get() = key == InputConstants.UNKNOWN || key.value < 0

    val isAtDefaultRaw: Boolean
        get() = key == defaultKey && standardModifier == defaultStandardModifier
}

interface ExternalBindAdapter {
    val adapterId: String
    fun isAvailable(): Boolean
    fun readAllBinds(): List<ExternalBindEntry>
    fun rebind(id: String, key: InputConstants.Key, modifier: KeyModifierType): Boolean
    fun unbind(id: String, clearAllSlots: Boolean = true): Boolean
    fun resetToDefault(id: String): Boolean
    fun saveConfig(): Boolean
    fun dispatchInScreen(
        id: String,
        targetScreen: Screen,
        scaledMouseX: Double,
        scaledMouseY: Double,
        physicalKey: KeyCode,
        scanCode: Int,
        modifiers: Int
    ): Boolean
}

object ExternalBindRegistry {
    private val adapters: List<ExternalBindAdapter> = listOf(EmiBindAdapter)
    private val dirtyAdapters = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var allEntries: List<ExternalBindEntry> = emptyList()

    @Volatile
    private var byId: Map<String, ExternalBindEntry> = emptyMap()

    @Volatile
    private var byKey: Map<InputConstants.Key, List<ExternalBindEntry>> = emptyMap()

    @Volatile
    private var byDefaultKey: Map<InputConstants.Key, List<ExternalBindEntry>> = emptyMap()

    @Volatile
    private var populated: Boolean = false

    @Synchronized
    fun invalidateAndRebuild() {
        val collected = ArrayList<ExternalBindEntry>()
        val idMap = HashMap<String, ExternalBindEntry>()
        val keyGroups = HashMap<InputConstants.Key, MutableList<ExternalBindEntry>>()
        val defaultKeyGroups = HashMap<InputConstants.Key, MutableList<ExternalBindEntry>>()

        for (adapter in adapters) {
            if (!adapter.isAvailable()) continue
            val entries = runCatching { adapter.readAllBinds() }.getOrDefault(emptyList())
            for (entry in entries) {
                if (entry.id in idMap) continue
                collected.add(entry)
                idMap[entry.id] = entry
                if (!entry.isUnbound) {
                    keyGroups.getOrPut(entry.key) { ArrayList(2) }.add(entry)
                }
                if (entry.defaultKey != InputConstants.UNKNOWN && entry.defaultKey.value >= 0) {
                    defaultKeyGroups.getOrPut(entry.defaultKey) { ArrayList(2) }.add(entry)
                }
            }
        }

        val frozenByKey = HashMap<InputConstants.Key, List<ExternalBindEntry>>(keyGroups.size)
        for ((k, list) in keyGroups) {
            frozenByKey[k] = Collections.unmodifiableList(list)
        }
        val frozenByDefault = HashMap<InputConstants.Key, List<ExternalBindEntry>>(defaultKeyGroups.size)
        for ((k, list) in defaultKeyGroups) {
            frozenByDefault[k] = Collections.unmodifiableList(list)
        }

        allEntries = Collections.unmodifiableList(collected)
        byId = Collections.unmodifiableMap(idMap)
        byKey = Collections.unmodifiableMap(frozenByKey)
        byDefaultKey = Collections.unmodifiableMap(frozenByDefault)
        populated = true
    }

    fun isPopulated(): Boolean = populated

    fun getAll(): List<ExternalBindEntry> = allEntries

    fun getById(id: String): ExternalBindEntry? = byId[id]

    fun getByKey(key: InputConstants.Key): List<ExternalBindEntry> {
        if (key == InputConstants.UNKNOWN) return emptyList()
        return byKey[key] ?: emptyList()
    }

    fun getByDefaultKey(key: InputConstants.Key): List<ExternalBindEntry> {
        if (key == InputConstants.UNKNOWN) return emptyList()
        return byDefaultKey[key] ?: emptyList()
    }

    fun isExternalId(id: String): Boolean = id in byId

    fun rebind(id: String, key: InputConstants.Key, modifier: KeyModifierType): Boolean {
        val entry = byId[id] ?: return false
        val adapter = findAdapter(entry.adapterId) ?: return false
        val changed = adapter.rebind(id, key, modifier)
        if (changed) {
            dirtyAdapters.add(adapter.adapterId)
            invalidateAndRebuild()
        }
        return changed
    }

    fun unbind(id: String, clearAllSlots: Boolean = true): Boolean {
        val entry = byId[id] ?: return false
        val adapter = findAdapter(entry.adapterId) ?: return false
        val changed = adapter.unbind(id, clearAllSlots)
        if (changed) {
            dirtyAdapters.add(adapter.adapterId)
            invalidateAndRebuild()
        }
        return changed
    }

    fun resetToDefault(id: String): Boolean {
        val entry = byId[id] ?: return false
        val adapter = findAdapter(entry.adapterId) ?: return false
        val changed = adapter.resetToDefault(id)
        if (changed) {
            dirtyAdapters.add(adapter.adapterId)
            invalidateAndRebuild()
        }
        return changed
    }

    fun saveAllConfigs(): Boolean {
        if (dirtyAdapters.isEmpty()) return false
        var anySaved = false
        for (adapter in adapters) {
            if (dirtyAdapters.remove(adapter.adapterId) && adapter.isAvailable()) {
                if (runCatching { adapter.saveConfig() }.getOrDefault(false)) {
                    anySaved = true
                }
            }
        }
        return anySaved
    }

    fun dispatchInScreen(
        id: String,
        targetScreen: Screen,
        scaledMouseX: Double,
        scaledMouseY: Double,
        physicalKey: KeyCode,
        scanCode: Int,
        modifiers: Int
    ): Boolean {
        val entry = byId[id] ?: return false
        val adapter = findAdapter(entry.adapterId) ?: return false
        return adapter.dispatchInScreen(
            id = id,
            targetScreen = targetScreen,
            scaledMouseX = scaledMouseX,
            scaledMouseY = scaledMouseY,
            physicalKey = physicalKey,
            scanCode = scanCode,
            modifiers = modifiers
        )
    }

    private fun findAdapter(adapterId: String): ExternalBindAdapter? {
        return adapters.firstOrNull { it.adapterId == adapterId }
    }
}
