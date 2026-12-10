package org.ian.easykeybind.core.conflict

/**
 * Pure state machine tracking mouse buttons that were already physically held when
 * RadialKeybindScreen opened vs buttons freshly pressed after the radial opened.
 *
 * - Pre-held buttons must preserve KeyMapping.isDown = true until their physical release.
 * - Releasing a pre-held button inside the radial must NEVER trigger slice selection or context menus.
 * - Radial interactions (mouseClicked / mouseReleased) require a fresh press after opening.
 */
class RadialMouseHoldTracker(
    initialHeldButtons: Collection<Int> = emptySet()
) {
    private val preHeldButtons = LinkedHashSet<Int>(initialHeldButtons)
    private val pressedAfterOpenButtons = HashSet<Int>()
    private val uiConsumedMouseButtons = HashSet<Int>()

    fun onRawPress(button: Int) {
        preHeldButtons.remove(button)
        uiConsumedMouseButtons.remove(button)
        pressedAfterOpenButtons.add(button)
    }

    /**
     * Records a physical mouse release. Returns true if [button] was in the pre-held set
     * (so its KeyMapping.isDown state should now be cleared).
     */
    fun onRawRelease(button: Int): Boolean {
        return preHeldButtons.remove(button)
    }

    fun markUiConsumedPress(button: Int) {
        if (button < 0) return
        preHeldButtons.remove(button)
        uiConsumedMouseButtons.add(button)
    }

    fun isUiConsumedButton(button: Int): Boolean = button in uiConsumedMouseButtons

    fun consumeUiConsumedRelease(button: Int): Boolean {
        val removed = uiConsumedMouseButtons.remove(button)
        if (removed) {
            pressedAfterOpenButtons.remove(button)
            preHeldButtons.remove(button)
        }
        return removed
    }

    fun getUiConsumedSnapshot(): Set<Int> = uiConsumedMouseButtons.toSet()

    fun shouldAllowMouseClicked(button: Int): Boolean {
        return button !in preHeldButtons &&
            button !in uiConsumedMouseButtons &&
            button in pressedAfterOpenButtons
    }

    fun consumeMouseReleased(button: Int): Boolean {
        if (button in preHeldButtons || button in uiConsumedMouseButtons) return false
        return pressedAfterOpenButtons.remove(button)
    }

    fun isPreHeld(button: Int): Boolean = button in preHeldButtons && button !in uiConsumedMouseButtons

    fun hasPressedAfterOpen(button: Int): Boolean = button in pressedAfterOpenButtons

    fun pruneReleasedButtons(physicallyDownButtons: Set<Int>) {
        preHeldButtons.retainAll(physicallyDownButtons)
        if (physicallyDownButtons.isEmpty()) {
            uiConsumedMouseButtons.clear()
        }
    }

    fun getPreHeldSnapshot(): Set<Int> = preHeldButtons.toSet()

    fun getPreservedButtonsOnClose(
        physicallyDownButtons: Set<Int>,
        excludedTriggerButton: Int? = null
    ): Set<Int> {
        if (preHeldButtons.isEmpty()) return emptySet()
        val preserved = LinkedHashSet<Int>()
        for (btn in preHeldButtons) {
            if (btn == excludedTriggerButton) continue
            if (btn in uiConsumedMouseButtons) continue
            if (btn in physicallyDownButtons) {
                preserved.add(btn)
            }
        }
        return preserved
    }

    fun clearAll() {
        preHeldButtons.clear()
        pressedAfterOpenButtons.clear()
        uiConsumedMouseButtons.clear()
    }
}
