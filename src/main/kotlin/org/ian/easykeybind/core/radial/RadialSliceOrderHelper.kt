package org.ian.easykeybind.core.radial

import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyModifierType
import org.ian.easykeybind.core.model.RadialEntry

/**
 * Pure Kotlin helper for canonical radial trigger keys, persistent slice ordering,
 * and swapping visible slices while preserving relative positions of hidden/inactive bindings.
 */
object RadialSliceOrderHelper {

    fun mainTriggerKey(
        key: KeyCode,
        modifier: KeyModifierType,
        customModifier: KeyCode? = null
    ): String {
        val custom = customModifier?.takeUnless { it.isUnknown }
        return if (custom != null) {
            "CHORD:${custom.type.name}:${custom.value}->${key.type.name}:${key.value}"
        } else {
            "MAIN:${modifier.name}:${key.type.name}:${key.value}"
        }
    }

    fun satelliteTriggerKey(modifierKey: KeyCode): String {
        return "SATELLITE:${modifierKey.type.name}:${modifierKey.value}"
    }

    /**
     * Orders [bindings] according to [savedOrder], keeping any newly bound or unseen
     * actions appended in their original relative order.
     */
    fun sortBindings(
        bindings: List<KeyBindingSnapshot>,
        savedOrder: List<String>
    ): List<KeyBindingSnapshot> {
        if (bindings.size <= 1 || savedOrder.isEmpty()) return bindings

        val orderIndex = HashMap<String, Int>(savedOrder.size)
        for ((index, id) in savedOrder.withIndex()) {
            if (id.isNotBlank()) {
                orderIndex.putIfAbsent(id, index)
            }
        }
        if (orderIndex.isEmpty()) return bindings

        val ordered = ArrayList<Pair<Int, KeyBindingSnapshot>>(bindings.size)
        val unseen = ArrayList<KeyBindingSnapshot>()
        for (binding in bindings) {
            val idx = orderIndex[binding.id]
            if (idx != null) {
                ordered.add(idx to binding)
            } else {
                unseen.add(binding)
            }
        }
        if (ordered.isEmpty()) return bindings

        ordered.sortBy { it.first }
        val result = ArrayList<KeyBindingSnapshot>(bindings.size)
        for ((_, binding) in ordered) {
            result.add(binding)
        }
        result.addAll(unseen)
        return result
    }

    /**
     * Orders [entries] according to [savedOrder], matching [RadialEntry.entryId] first
     * and falling back to the earliest saved index of any member ID when an action was
     * upgraded into a group, keeping newly added actions appended cleanly.
     */
    fun sortEntries(
        entries: List<RadialEntry>,
        savedOrder: List<String>
    ): List<RadialEntry> {
        if (entries.size <= 1 || savedOrder.isEmpty()) return entries

        val orderIndex = HashMap<String, Int>(savedOrder.size)
        for ((index, id) in savedOrder.withIndex()) {
            if (id.isNotBlank()) {
                orderIndex.putIfAbsent(id, index)
            }
        }
        if (orderIndex.isEmpty()) return entries

        val ordered = ArrayList<Pair<Int, RadialEntry>>(entries.size)
        val unseen = ArrayList<RadialEntry>()
        for (entry in entries) {
            val directIdx = orderIndex[entry.entryId]
            val idx = directIdx ?: entry.members.mapNotNull { orderIndex[it.id] }.minOrNull()
            if (idx != null) {
                ordered.add(idx to entry)
            } else {
                unseen.add(entry)
            }
        }
        if (ordered.isEmpty()) return entries

        ordered.sortBy { it.first }
        val result = ArrayList<RadialEntry>(entries.size)
        for ((_, entry) in ordered) {
            result.add(entry)
        }
        result.addAll(unseen)
        return result
    }

    /**
     * Merges [existingOrder] with [visibleIds] and swaps [idA] and [idB],
     * preserving the relative positions of any bindings currently hidden by context or Smart Rules.
     */
    fun swapInOrder(
        existingOrder: List<String>,
        visibleIds: List<String>,
        idA: String,
        idB: String
    ): List<String> {
        val merged = ArrayList<String>(existingOrder.size + visibleIds.size)
        val seen = HashSet<String>(existingOrder.size + visibleIds.size)

        for (id in existingOrder) {
            if (id.isNotBlank() && seen.add(id)) {
                merged.add(id)
            }
        }
        for (id in visibleIds) {
            if (id.isNotBlank() && seen.add(id)) {
                merged.add(id)
            }
        }
        if (idA.isNotBlank() && seen.add(idA)) {
            merged.add(idA)
        }
        if (idB.isNotBlank() && seen.add(idB)) {
            merged.add(idB)
        }

        if (idA == idB) return merged
        val idxA = merged.indexOf(idA)
        val idxB = merged.indexOf(idB)
        if (idxA >= 0 && idxB >= 0 && idxA != idxB) {
            merged[idxA] = idB
            merged[idxB] = idA
        }
        return merged
    }
}
