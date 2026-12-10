package org.ian.easykeybind.platform

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.KeyMapping

/**
 * Synchronous exclusive dispatch guard ensuring that while Easy Keybind replays
 * a chosen KeyMapping (in GUI ScreenEvent.KeyPressed or world InputEvent),
 * all other KeyMappings return false from isActiveAndMatches / matches / matchesMouse.
 */
object ExclusiveDispatchContext {
    @Volatile
    @JvmStatic
    var activeMapping: KeyMapping? = null

    @Volatile
    @JvmStatic
    var activeMappings: Set<KeyMapping> = emptySet()

    @Volatile
    @JvmStatic
    var strictExclusive: Boolean = false

    @JvmStatic
    fun isAnyActive(): Boolean = activeMapping != null || activeMappings.isNotEmpty()

    @JvmStatic
    fun isStrictExclusive(): Boolean = strictExclusive

    @JvmStatic
    fun isExplicitlyTargetedMapping(mapping: KeyMapping): Boolean {
        if (KeyConflictResolver.isMappingSuppressedUntilPhysicalRelease(mapping)) {
            return false
        }
        val single = activeMapping
        if (single != null && single === mapping) return true
        val group = activeMappings
        return group.isNotEmpty() && group.any { it === mapping }
    }

    @JvmStatic
    fun isMappingAllowed(mapping: KeyMapping): Boolean {
        if (KeyConflictResolver.isMappingSuppressedUntilPhysicalRelease(mapping)) {
            return false
        }
        if (isExplicitlyTargetedMapping(mapping)) {
            return true
        }
        return !strictExclusive && SimulatedKeyDispatcher.isActiveWorldIgnoredMapping(mapping)
    }

    @JvmStatic
    fun sharesPhysicalKeyWithAnyActive(mapping: KeyMapping): Boolean {
        val targetKey = mapping.key
        if (targetKey == InputConstants.UNKNOWN) return false
        val single = activeMapping
        if (single != null && single !== mapping && single.key == targetKey) return true
        val group = activeMappings
        if (group.isNotEmpty()) {
            for (active in group) {
                if (active !== mapping && active.key == targetKey) return true
            }
        }
        return false
    }

    inline fun <T> runWithExclusive(targetMapping: KeyMapping, block: () -> T): T {
        val previousSingle = activeMapping
        val previousGroup = activeMappings
        activeMapping = targetMapping
        activeMappings = setOf(targetMapping)
        try {
            return block()
        } finally {
            activeMapping = previousSingle
            activeMappings = previousGroup
        }
    }

    inline fun <T> runWithStrictExclusive(targetMapping: KeyMapping, block: () -> T): T {
        val previousSingle = activeMapping
        val previousGroup = activeMappings
        val previousStrict = strictExclusive
        activeMapping = targetMapping
        activeMappings = setOf(targetMapping)
        strictExclusive = true
        try {
            return block()
        } finally {
            activeMapping = previousSingle
            activeMappings = previousGroup
            strictExclusive = previousStrict
        }
    }

    inline fun <T> runWithExclusiveGroup(targetMappings: Collection<KeyMapping>, block: () -> T): T {
        val previousSingle = activeMapping
        val previousGroup = activeMappings
        val distinct = targetMappings.toSet()
        activeMapping = distinct.firstOrNull()
        activeMappings = distinct
        try {
            return block()
        } finally {
            activeMapping = previousSingle
            activeMappings = previousGroup
        }
    }
}
