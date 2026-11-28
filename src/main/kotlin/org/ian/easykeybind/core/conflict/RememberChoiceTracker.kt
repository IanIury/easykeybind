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
}
