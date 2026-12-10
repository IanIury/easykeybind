package org.ian.easykeybind.core.radial

import org.ian.easykeybind.core.config.KeybindConfigStore
import org.ian.easykeybind.core.conflict.SmartRuleEvaluator
import org.ian.easykeybind.core.model.ActionGroupDefinition
import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.PlayerRuleContext
import org.ian.easykeybind.core.model.RadialEntry
import org.ian.easykeybind.core.model.SmartRuleCondition

/**
 * Pure Kotlin resolver for Radial Action Groups:
 * - Applies saved custom groups for [triggerKey], filtering out missing/uninstalled action IDs at runtime.
 * - Optionally auto-groups remaining ungrouped actions sharing the same modId and exact default key+modifier,
 *   unless that auto-group signature was manually ungrouped/suppressed.
 * - Evaluates group-level Smart Visibility Rules (`group:<entryId>`) before slicing/ungrouping so hidden groups
 *   never leak individual member actions into the ungrouped pool.
 * - Applies persistent slice ordering via [RadialSliceOrderHelper.sortEntries].
 */
object ActionGroupResolver {

    fun autoGroupSignature(
        triggerKey: String,
        binding: KeyBindingSnapshot,
        excludedIds: Set<String> = setOf(KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID)
    ): String? {
        if (triggerKey.isBlank() || binding.defaultKey.isUnknown || binding.id in excludedIds) {
            return null
        }
        val normalizedMod = binding.modId.trim().lowercase().let { rawMod ->
            if (rawMod == "unknown" || rawMod.isEmpty()) {
                "unknown:${binding.categoryId.trim().lowercase()}"
            } else {
                rawMod
            }
        }
        return "$triggerKey|$normalizedMod|${binding.defaultKey.type.name}:${binding.defaultKey.value}:${binding.defaultModifier.name}"
    }

    fun collectHiddenBindingIdsByGroupSmartRules(
        triggerKey: String,
        bindings: List<KeyBindingSnapshot>,
        savedCustomGroups: List<ActionGroupDefinition>,
        suppressedAutoGroups: Set<String>,
        autoGroupSameModDefaultKey: Boolean,
        groupSmartRules: Map<String, SmartRuleCondition>,
        ruleContext: PlayerRuleContext?
    ): Set<String> {
        if (bindings.size < 2 || groupSmartRules.isEmpty() || ruleContext == null) return emptySet()
        val rawEntries = buildRawEntries(
            triggerKey = triggerKey,
            bindings = bindings,
            savedCustomGroups = savedCustomGroups,
            suppressedAutoGroups = suppressedAutoGroups,
            autoGroupSameModDefaultKey = autoGroupSameModDefaultKey
        )
        if (rawEntries.isEmpty()) return emptySet()
        val hiddenIds = HashSet<String>()
        for (entry in rawEntries) {
            if (!entry.isGroup) continue
            val ruleKey = KeybindConfigStore.groupSmartRuleKey(entry.entryId)
            val rule = groupSmartRules[ruleKey]?.takeUnless { it.isEmpty } ?: continue
            if (!SmartRuleEvaluator.evaluate(rule, ruleContext)) {
                for (member in entry.members) {
                    hiddenIds.add(member.id)
                }
            }
        }
        return hiddenIds
    }

    fun resolveEntries(
        triggerKey: String,
        bindings: List<KeyBindingSnapshot>,
        savedCustomGroups: List<ActionGroupDefinition>,
        suppressedAutoGroups: Set<String>,
        autoGroupSameModDefaultKey: Boolean,
        savedOrder: List<String> = emptyList()
    ): List<RadialEntry> {
        if (bindings.isEmpty()) return emptyList()
        val resolvedEntries = buildRawEntries(
            triggerKey = triggerKey,
            bindings = bindings,
            savedCustomGroups = savedCustomGroups,
            suppressedAutoGroups = suppressedAutoGroups,
            autoGroupSameModDefaultKey = autoGroupSameModDefaultKey
        )
        return RadialSliceOrderHelper.sortEntries(resolvedEntries, savedOrder)
    }

    private fun buildRawEntries(
        triggerKey: String,
        bindings: List<KeyBindingSnapshot>,
        savedCustomGroups: List<ActionGroupDefinition>,
        suppressedAutoGroups: Set<String>,
        autoGroupSameModDefaultKey: Boolean
    ): List<RadialEntry> {
        if (bindings.isEmpty()) return emptyList()

        val byId = LinkedHashMap<String, KeyBindingSnapshot>(bindings.size)
        for (binding in bindings) {
            byId.putIfAbsent(binding.id, binding)
        }

        val assignedIds = HashSet<String>(bindings.size)
        val resolvedCustom = ArrayList<RadialEntry>()

        for (group in savedCustomGroups) {
            if (group.id.isBlank() || group.actionIds.size < 2) continue
            val activeMembers = ArrayList<KeyBindingSnapshot>(group.actionIds.size)
            for (actionId in group.actionIds) {
                val member = byId[actionId] ?: continue
                if (actionId !in assignedIds) {
                    activeMembers.add(member)
                }
            }
            if (activeMembers.size >= 2) {
                for (member in activeMembers) {
                    assignedIds.add(member.id)
                }
                resolvedCustom.add(
                    RadialEntry(
                        entryId = group.id,
                        primaryBinding = activeMembers.first(),
                        members = activeMembers,
                        customName = group.name,
                        isAutoGroup = false,
                        autoSignature = null
                    )
                )
            }
        }

        val ungrouped = bindings.filter { it.id !in assignedIds }
        val resolvedEntries = ArrayList<RadialEntry>(resolvedCustom.size + ungrouped.size)
        resolvedEntries.addAll(resolvedCustom)

        if (!autoGroupSameModDefaultKey || ungrouped.size <= 1) {
            for (binding in ungrouped) {
                resolvedEntries.add(
                    RadialEntry(
                        entryId = binding.id,
                        primaryBinding = binding,
                        members = listOf(binding)
                    )
                )
            }
        } else {
            val buckets = LinkedHashMap<String, MutableList<KeyBindingSnapshot>>()
            val sigById = HashMap<String, String>(ungrouped.size)
            for (binding in ungrouped) {
                val sig = autoGroupSignature(triggerKey, binding)
                if (sig != null && sig !in suppressedAutoGroups) {
                    sigById[binding.id] = sig
                    buckets.getOrPut(sig) { ArrayList(2) }.add(binding)
                }
            }

            val emittedAutoSigs = HashSet<String>(buckets.size)
            for (binding in ungrouped) {
                val sig = sigById[binding.id]
                if (sig == null) {
                    resolvedEntries.add(
                        RadialEntry(
                            entryId = binding.id,
                            primaryBinding = binding,
                            members = listOf(binding)
                        )
                    )
                    continue
                }
                val bucket = buckets[sig]
                if (bucket == null || bucket.size < 2) {
                    resolvedEntries.add(
                        RadialEntry(
                            entryId = binding.id,
                            primaryBinding = binding,
                            members = listOf(binding)
                        )
                    )
                } else if (emittedAutoSigs.add(sig)) {
                    resolvedEntries.add(
                        RadialEntry(
                            entryId = "AUTO:$sig",
                            primaryBinding = bucket.first(),
                            members = bucket.toList(),
                            customName = "",
                            isAutoGroup = true,
                            autoSignature = sig
                        )
                    )
                }
            }
        }

        return resolvedEntries
    }
}
