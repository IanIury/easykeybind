package org.ian.easykeybind.platform

import net.minecraft.client.KeyMapping
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyModifierType

/**
 * Stores the last radial choice with a 1500 ms grace window so double-tap actions
 * on the same physical key skip the radial and dispatch directly to the chosen mapping.
 */
object DoubleTapGraceTracker {

    const val GRACE_WINDOW_MS = 1500L

    data class LastChosenAction(
        val key: KeyCode,
        val modifier: KeyModifierType,
        val customModifier: KeyCode?,
        val targetMapping: KeyMapping,
        val conflictingMappings: List<KeyMapping>,
        var expiresAtMs: Long
    )

    @Volatile
    private var lastChosen: LastChosenAction? = null

    fun recordChoice(
        key: KeyCode,
        modifier: KeyModifierType,
        targetMapping: KeyMapping,
        conflictingMappings: List<KeyMapping>,
        customModifier: KeyCode? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (key.isUnknown || targetMapping.isUnbound) {
            lastChosen = null
            return
        }
        lastChosen = LastChosenAction(
            key = key,
            modifier = modifier,
            customModifier = customModifier?.takeUnless { it.isUnknown },
            targetMapping = targetMapping,
            conflictingMappings = conflictingMappings,
            expiresAtMs = nowMs + GRACE_WINDOW_MS
        )
    }

    fun tryConsumeGrace(
        pressedKey: KeyCode,
        resolvedModifier: KeyModifierType,
        resolvedCustomModifier: KeyCode? = null,
        nowMs: Long = System.currentTimeMillis()
    ): LastChosenAction? {
        val entry = lastChosen ?: return null
        if (nowMs > entry.expiresAtMs) {
            lastChosen = null
            return null
        }
        if (pressedKey.isUnknown || entry.key.type != pressedKey.type || entry.key.value != pressedKey.value) {
            return null
        }
        val cleanCustom = resolvedCustomModifier?.takeUnless { it.isUnknown }
        val customMatches = (entry.customModifier == null && cleanCustom == null) ||
            (entry.customModifier != null && cleanCustom != null &&
                entry.customModifier.type == cleanCustom.type && entry.customModifier.value == cleanCustom.value)
        if (!customMatches || entry.modifier != resolvedModifier) {
            return null
        }
        if (entry.targetMapping.isUnbound || !entry.targetMapping.keyConflictContext.isActive) {
            lastChosen = null
            return null
        }

        // Renew grace window for another 1500 ms to support rapid repeated taps
        entry.expiresAtMs = nowMs + GRACE_WINDOW_MS
        return entry
    }

    fun clear() {
        lastChosen = null
    }
}
