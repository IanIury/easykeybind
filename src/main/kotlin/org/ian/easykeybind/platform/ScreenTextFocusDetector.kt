package org.ian.easykeybind.platform

import net.minecraft.client.gui.screens.Screen
import org.ian.easykeybind.client.TextInputFocusDetector

/**
 * Compatibility delegate for [TextInputFocusDetector].
 */
object ScreenTextFocusDetector {

    fun isTextInputFocused(screen: Screen?): Boolean {
        return TextInputFocusDetector.isTextInputFocused(screen)
    }
}
