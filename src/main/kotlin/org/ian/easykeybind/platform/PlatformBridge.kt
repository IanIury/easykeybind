package org.ian.easykeybind.platform

import org.ian.easykeybind.core.model.KeyBindingSnapshot
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyModifierType

data class RebindSpec(
    val keyId: String,
    val key: KeyCode,
    val modifier: KeyModifierType,
    val customModifier: KeyCode? = null
)

/**
 * Version-agnostic platform abstraction separating core/UI workflows from NeoForge/Minecraft APIs
 * to keep future ports (e.g. 1.21.1 -> 26.x) localized to the platform/ package.
 */
interface KeybindPlatformBridge {
    fun snapshotAllBindings(): List<KeyBindingSnapshot>
    fun getDiscoveredMouseButtons(): Set<Int>
    fun unbind(keyId: String)
    fun setExclusive(keepKeyId: String, conflictingKeyIds: List<String>)
    fun rebind(keyId: String, key: KeyCode, modifier: KeyModifierType, customModifier: KeyCode? = null)
    fun resetToDefault(keyId: String)
    fun toggleIgnored(keyId: String): Boolean
    fun setIgnored(keyId: String, ignored: Boolean)
    fun unignoreAll(keyIds: List<String>)
    fun isIgnored(keyId: String): Boolean
    fun isCombatScrollMode(): Boolean
    fun toggleCombatScrollMode(): Boolean
    fun isRememberChoice(): Boolean
    fun toggleRememberChoice(): Boolean
    fun getRememberedSliceIndex(key: KeyCode, sliceCount: Int): Int?
    fun recordRememberedSliceIndex(key: KeyCode, sliceIndex: Int)
    fun resetAllModSettings()
    fun moveOrSwapKeyBindings(
        sourceKey: KeyCode,
        targetKey: KeyCode,
        modifier: KeyModifierType,
        swap: Boolean,
        customModifier: KeyCode? = null
    )
    fun restoreDefaultsForKey(key: KeyCode): Int
    fun unbindAllForKey(key: KeyCode, modifier: KeyModifierType, customModifier: KeyCode? = null): Int
    fun applyBatchRebinds(rebinds: List<RebindSpec>)
    fun triggerSingleBinding(
        keyId: String,
        conflictingKeyIds: List<String>,
        physicalKey: KeyCode,
        activeModifier: KeyModifierType = KeyModifierType.NONE,
        activeCustomModifier: KeyCode? = null,
        scanCode: Int = 0,
        modifiers: Int = 0,
        recordGrace: Boolean = true,
        forceSinglePulse: Boolean = false,
        holdPhysicalKey: KeyCode = physicalKey
    )
    fun triggerScreenBinding(
        keyId: String,
        conflictingKeyIds: List<String>,
        parentScreen: Any,
        physicalKey: KeyCode,
        scanCode: Int,
        modifiers: Int
    )
}
