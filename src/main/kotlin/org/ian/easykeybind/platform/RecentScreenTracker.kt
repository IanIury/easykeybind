package org.ian.easykeybind.platform

import net.minecraft.client.gui.screens.Screen
import org.ian.easykeybind.core.model.ScreenDescriptor
import java.util.ArrayDeque

/**
 * Tracks recently opened non-EasyKeybind GUI screens so the Smart Visibility Rules UI
 * can offer one-click quick-add chips for recent screens.
 */
object RecentScreenTracker {

    private const val MAX_RECENT = 8
    private val recent = ArrayDeque<ScreenDescriptor>()

    @Synchronized
    fun record(screen: Screen?) {
        if (screen == null) return
        val clsName = screen.javaClass.name
        if (clsName.startsWith("org.ian.easykeybind.")) return
        val descriptor = runCatching { KeyConflictResolver.bridge.describeScreen(screen) }.getOrNull() ?: return
        recent.removeIf { it.className == descriptor.className }
        recent.addFirst(descriptor)
        while (recent.size > MAX_RECENT) {
            recent.removeLast()
        }
    }

    @Synchronized
    fun getRecent(): List<ScreenDescriptor> = recent.toList()

    @Synchronized
    fun clear() {
        recent.clear()
    }
}
