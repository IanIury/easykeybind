package org.ian.easykeybind.core.conflict

import org.ian.easykeybind.core.radial.RadialScrollTarget
import org.ian.easykeybind.core.radial.RadialScrollTargetKind

/**
 * Pure Kotlin helper for "Remember Choice" radial pre-selection and fast double-tap / retrigger execution.
 */
object RememberChoiceTracker {

    const val DOUBLE_TAP_WINDOW_MS = 280L
    const val CENTER_IGNORED_CHOICE_ID = "__CENTER_IGNORED__"
    const val SATELLITE_CENTER_IGNORED_CHOICE_ID = "__SATELLITE_CENTER_IGNORED__"
    private const val MAIN_SLICE_PREFIX = "SLICE:"
    private const val SATELLITE_SLICE_PREFIX = "SAT_SLICE:"

    fun sliceChoiceId(index: Int): String = "$MAIN_SLICE_PREFIX$index"

    fun satelliteSliceChoiceId(index: Int): String = "$SATELLITE_SLICE_PREFIX$index"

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

    /**
     * Resolves the unified index into [targets] for [rememberedChoiceId] (supporting slices,
     * [CENTER_IGNORED_CHOICE_ID], satellite slices, and [SATELLITE_CENTER_IGNORED_CHOICE_ID])
     * ONLY when Remember Choice is ON and the target is currently eligible in [targets].
     */
    fun resolveRememberedTargetIndex(
        rememberChoiceEnabled: Boolean,
        rememberedChoiceId: String?,
        targets: List<RadialScrollTarget>
    ): Int? {
        if (!rememberChoiceEnabled || rememberedChoiceId.isNullOrBlank() || targets.isEmpty()) return null
        return when {
            rememberedChoiceId == CENTER_IGNORED_CHOICE_ID -> {
                targets.indexOfFirst { it.kind == RadialScrollTargetKind.MAIN_CENTER }.takeIf { it >= 0 }
            }
            rememberedChoiceId == SATELLITE_CENTER_IGNORED_CHOICE_ID -> {
                targets.indexOfFirst { it.kind == RadialScrollTargetKind.SATELLITE_CENTER }.takeIf { it >= 0 }
            }
            rememberedChoiceId.startsWith(SATELLITE_SLICE_PREFIX) -> {
                val idx = rememberedChoiceId.removePrefix(SATELLITE_SLICE_PREFIX).toIntOrNull() ?: return null
                targets.indexOfFirst { it.kind == RadialScrollTargetKind.SATELLITE_SLICE && it.sliceIndex == idx }
                    .takeIf { it >= 0 }
            }
            rememberedChoiceId.startsWith(MAIN_SLICE_PREFIX) -> {
                val idx = rememberedChoiceId.removePrefix(MAIN_SLICE_PREFIX).toIntOrNull() ?: return null
                targets.indexOfFirst { it.kind == RadialScrollTargetKind.MAIN_SLICE && it.sliceIndex == idx }
                    .takeIf { it >= 0 }
            }
            else -> {
                val idx = rememberedChoiceId.toIntOrNull() ?: return null
                targets.indexOfFirst { it.kind == RadialScrollTargetKind.MAIN_SLICE && it.sliceIndex == idx }
                    .takeIf { it >= 0 }
            }
        }
    }

    fun resolveDoubleTapTarget(
        rememberChoiceEnabled: Boolean,
        rememberedChoiceId: String?,
        targets: List<RadialScrollTarget>,
        openTimestampMs: Long,
        nowMs: Long
    ): RadialScrollTarget? {
        if (!rememberChoiceEnabled || targets.isEmpty()) return null
        val elapsed = nowMs - openTimestampMs
        if (elapsed < 0L || elapsed > DOUBLE_TAP_WINDOW_MS) return null
        val idx = resolveRememberedTargetIndex(true, rememberedChoiceId, targets) ?: return null
        return targets[idx]
    }

    fun resolveRetriggerTarget(
        rememberChoiceEnabled: Boolean,
        rememberedChoiceId: String?,
        explicitTarget: RadialScrollTarget?,
        targets: List<RadialScrollTarget>
    ): RadialScrollTarget? {
        if (targets.isEmpty()) return null
        if (explicitTarget != null && targets.any { it == explicitTarget }) {
            return explicitTarget
        }
        val idx = resolveRememberedTargetIndex(rememberChoiceEnabled, rememberedChoiceId, targets) ?: return null
        return targets[idx]
    }
}
