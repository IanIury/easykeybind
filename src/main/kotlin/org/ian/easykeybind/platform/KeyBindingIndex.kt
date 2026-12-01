package org.ian.easykeybind.platform

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.KeyMapping
import java.util.Collections

/**
 * Pre-computed O(1) in-memory index mapping InputConstants.Key -> List<KeyMapping>.
 * Updated exclusively inside the Mixin on KeyMapping.resetMapping() so key presses
 * never scan Minecraft's full KeyMapping array.
 */
object KeyBindingIndex {

    @Volatile
    private var byKey: Map<InputConstants.Key, List<KeyMapping>> = emptyMap()

    @Volatile
    private var byDefaultKey: Map<InputConstants.Key, List<KeyMapping>> = emptyMap()

    @Volatile
    private var byId: Map<String, KeyMapping> = emptyMap()

    @Volatile
    private var populated: Boolean = false

    @JvmStatic
    fun rebuild(allMappings: Collection<KeyMapping>) {
        val unique = Collections.newSetFromMap(java.util.IdentityHashMap<KeyMapping, Boolean>())
        unique.addAll(allMappings)
        val grouped = HashMap<InputConstants.Key, MutableList<KeyMapping>>(unique.size)
        val groupedDefault = HashMap<InputConstants.Key, MutableList<KeyMapping>>(unique.size)
        val idLookup = HashMap<String, KeyMapping>(unique.size)

        for (mapping in unique) {
            idLookup[mapping.name] = mapping

            val key = mapping.key
            if (key != InputConstants.UNKNOWN) {
                grouped.getOrPut(key) { ArrayList(2) }.add(mapping)
            }

            val defKey = mapping.defaultKey
            if (defKey != InputConstants.UNKNOWN) {
                groupedDefault.getOrPut(defKey) { ArrayList(2) }.add(mapping)
            }
        }

        val frozenByKey = HashMap<InputConstants.Key, List<KeyMapping>>(grouped.size)
        for ((k, list) in grouped) {
            frozenByKey[k] = Collections.unmodifiableList(list)
        }

        val frozenByDefault = HashMap<InputConstants.Key, List<KeyMapping>>(groupedDefault.size)
        for ((k, list) in groupedDefault) {
            frozenByDefault[k] = Collections.unmodifiableList(list)
        }

        byKey = Collections.unmodifiableMap(frozenByKey)
        byDefaultKey = Collections.unmodifiableMap(frozenByDefault)
        byId = Collections.unmodifiableMap(idLookup)
        populated = true
    }

    @JvmStatic
    fun isPopulated(): Boolean = populated

    @JvmStatic
    fun getByKey(key: InputConstants.Key): List<KeyMapping> {
        if (key == InputConstants.UNKNOWN) return emptyList()
        return byKey[key] ?: emptyList()
    }

    @JvmStatic
    fun getByDefaultKey(key: InputConstants.Key): List<KeyMapping> {
        if (key == InputConstants.UNKNOWN) return emptyList()
        return byDefaultKey[key] ?: emptyList()
    }

    @JvmStatic
    fun getById(keyId: String): KeyMapping? = byId[keyId]

    @JvmStatic
    fun getKeyIndexView(): Map<InputConstants.Key, List<KeyMapping>> = byKey
}
