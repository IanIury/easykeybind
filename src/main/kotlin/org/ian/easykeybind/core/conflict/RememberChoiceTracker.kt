package org.ian.easykeybind.core.conflict

/**
 * Pure Kotlin helper for "Remember Choice" radial pre-selection and fast double-tap execution.
 */
object RememberChoiceTracker {

    const val DOUBLE_TAP_WINDOW_MS = 280L

    /**
     * Resolves the initial slice index when opening the Radial Menu.
     * - When Remember Choice is OFF: always starts at 0.
     * - When Remember Choice is ON: returns [rememberedIndex] if valid for [sliceCount], else 0.
     */
    fun resolveInitialSliceIndex(
        rememberChoiceEnabled: Boolean,
        rememberedIndex: Int?,
        sliceCount: Int
    ): Int {
        if (sliceCount <= 0) return 0
        if (!rememberChoiceEnabled) return 0
        return if (rememberedIndex != null && rememberedIndex in 0 until sliceCount) {
            rememberedIndex
        } else {
            0
        }
    }

    /**
     * Returns the slice index to execute immediately when pressing the trigger key a second time
     * within [DOUBLE_TAP_WINDOW_MS], or null if fast double-tap is disabled/expired/unavailable.
     */
    fun resolveDoubleTapSliceIndex(
        rememberChoiceEnabled: Boolean,
        rememberedIndex: Int?,
        sliceCount: Int,
        openTimestampMs: Long,
        nowMs: Long
    ): Int? {
        if (!rememberChoiceEnabled || sliceCount <= 0) return null
        if (rememberedIndex == null || rememberedIndex !in 0 until sliceCount) return null
        val elapsed = nowMs - openTimestampMs
        if (elapsed < 0L || elapsed > DOUBLE_TAP_WINDOW_MS) return null
        return rememberedIndex
    }

    /**
     * Returns the saved slice index ONLY when Remember Choice is ON and [rememberedIndex] is valid;
     * never falls back to 0 when no saved choice exists.
     */
    fun resolveInitialRememberedIndex(
        rememberChoiceEnabled: Boolean,
        rememberedIndex: Int?,
        sliceCount: Int
    ): Int? {
        if (!rememberChoiceEnabled || sliceCount <= 0) return null
        return if (rememberedIndex != null && rememberedIndex in 0 until sliceCount) {
            rememberedIndex
        } else {
            null
        }
    }

    /**
     * Resolves which slice to execute when re-pressing the same trigger key while the Radial Menu
     * is already open (without time-window expiry):
     * - Prefers [explicitlyHighlightedIndex] (hovered/scrolled) even when Remember Choice is OFF.
     * - Otherwise falls back to [rememberedIndex] ONLY when Remember Choice is ON and valid.
     * - Returns null if neither exists (radial should simply close without executing).
     */
    fun resolveRetriggerSliceIndex(
        rememberChoiceEnabled: Boolean,
        rememberedIndex: Int?,
        explicitlyHighlightedIndex: Int?,
        sliceCount: Int
    ): Int? {
        if (sliceCount <= 0) return null
        if (explicitlyHighlightedIndex != null && explicitlyHighlightedIndex in 0 until sliceCount) {
            return explicitlyHighlightedIndex
        }
        if (rememberChoiceEnabled && rememberedIndex != null && rememberedIndex in 0 until sliceCount) {
            return rememberedIndex
        }
        return null
    }
}
