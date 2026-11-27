package org.ian.easykeybind.platform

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

    inline fun <T> runWithExclusive(targetMapping: KeyMapping, block: () -> T): T {
        val previous = activeMapping
        activeMapping = targetMapping
        try {
            return block()
        } finally {
            activeMapping = previous
        }
    }
}
