package org.ian.easykeybind.client.ui

import com.mojang.blaze3d.platform.InputConstants
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.locale.Language
import net.minecraft.network.chat.Component
import org.ian.easykeybind.core.keyboard.KeyboardBlock
import org.ian.easykeybind.core.keyboard.KeyboardLayout
import org.ian.easykeybind.core.keyboard.VirtualKeyDef
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyInputType
import org.ian.easykeybind.core.model.VirtualInputId
import org.lwjgl.glfw.GLFW

data class ResolvedKeyInfo(
    val keycapLabel: String,
    val displayTitle: String,
    val nameKey: String
)

/**
 * Resolves GLFW physical keycaps and translated titles dynamically via GLFW.glfwGetKeyName
 * and InputConstants.Key.displayName, safely suppressing GLFW invalid-scancode error callbacks.
 */
object KeyboardKeyInfoResolver {

    private val ARROW_SYMBOLS = mapOf(
        262 to "→",
        263 to "←",
        264 to "↓",
        265 to "↑"
    )

    private val NON_PRINTABLE_MAIN_KEYS = setOf(32, 256, 257, 258, 259, 280)

    fun safeGlfwGetKeyName(glfwKey: Int, scanCode: Int): String? {
        if (glfwKey == GLFW.GLFW_KEY_UNKNOWN && scanCode <= 0) return null
        if (!RenderSystem.isOnRenderThread()) {
            if (glfwKey == GLFW.GLFW_KEY_UNKNOWN) return null
            return runCatching {
                GLFW.glfwGetKeyName(glfwKey, scanCode)?.trim()?.takeIf { it.isNotEmpty() }
            }.getOrNull()
        }
        val prev = GLFW.glfwSetErrorCallback(null)
        return try {
            GLFW.glfwGetKeyName(glfwKey, scanCode)?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        } finally {
            GLFW.glfwSetErrorCallback(prev)
        }
    }

    fun safeGetInputKeyDisplayComponent(mcKey: InputConstants.Key): Component {
        if (mcKey == InputConstants.UNKNOWN || mcKey.value < 0) {
            val unknownText = InputConstants.UNKNOWN.displayName.string.trim()
            return if (unknownText.isNotEmpty()) {
                InputConstants.UNKNOWN.displayName
            } else {
                Component.translatable("easykeybind.key.none")
            }
        }
        if (mcKey.type == InputConstants.Type.SCANCODE) {
            val glfwRaw = safeGlfwGetKeyName(GLFW.GLFW_KEY_UNKNOWN, mcKey.value)
            if (glfwRaw != null) {
                return Component.literal(glfwRaw)
            }
            if (Language.getInstance().has(mcKey.name)) {
                return Component.translatable(mcKey.name)
            }
            if (mcKey.value == 115) {
                return Component.translatable("easykeybind.key.abnt2_slash")
            }
            return Component.translatable(mcKey.name)
        }
        return mcKey.displayName
    }

    fun safeGetInputKeyDisplayName(mcKey: InputConstants.Key): String {
        val resolved = safeGetInputKeyDisplayComponent(mcKey).string.trim()
        return resolved.ifEmpty {
            Component.translatable("easykeybind.key.none").string
        }
    }

    fun getAvailableLayoutInputIds(): Set<VirtualInputId> {
        val available = HashSet<VirtualInputId>()
        for (keyDef in KeyboardLayout.allKeys) {
            when (keyDef.inputType) {
                KeyInputType.KEYBOARD -> {
                    val sc = runCatching { GLFW.glfwGetKeyScancode(keyDef.glfwCode) }.getOrDefault(-1)
                    if (sc >= 0) {
                        available += keyDef.inputId
                    }
                }
                KeyInputType.SCANCODE -> {
                    if (safeGlfwGetKeyName(GLFW.GLFW_KEY_UNKNOWN, keyDef.glfwCode) != null) {
                        available += keyDef.inputId
                    }
                }
                KeyInputType.MOUSE -> available += keyDef.inputId
            }
        }
        for (mouseDef in KeyboardLayout.allMouseKeys) {
            available += mouseDef.inputId
        }
        return available
    }

    fun compactMouseLabel(button: Int, fallbackDisplayLabel: String = ""): String {
        val mcKey = InputConstants.Type.MOUSE.getOrCreate(button)
        val mcTranslated = mcKey.displayName.string.trim().takeIf { it.isNotEmpty() }
            ?: fallbackDisplayLabel.trim().takeIf { it.isNotEmpty() }
        val maxChars = if (button == 2) 6 else 4
        return mcTranslated?.let { compactDynamicLabel(it, maxChars) }?.takeIf { it.isNotEmpty() }
            ?: "M${button + 1}"
    }

    fun resolve(keyDef: VirtualKeyDef): ResolvedKeyInfo {
        val maxChars = maxCharsForWidth(keyDef.widthUnits)

        if (keyDef.inputType == KeyInputType.MOUSE) {
            val mcKey = InputConstants.Type.MOUSE.getOrCreate(keyDef.glfwCode)
            val mcTranslated = mcKey.displayName.string.trim().takeIf { it.isNotEmpty() }
            val keycapLabel = mcTranslated?.let { compactDynamicLabel(it, maxChars) }?.takeIf { it.isNotEmpty() }
                ?: keyDef.label
            return ResolvedKeyInfo(
                keycapLabel = keycapLabel,
                displayTitle = mcTranslated ?: keyDef.displayTitle,
                nameKey = mcKey.name
            )
        }

        if (keyDef.inputType == KeyInputType.SCANCODE) {
            val mcKey = InputConstants.Type.SCANCODE.getOrCreate(keyDef.glfwCode)
            val glfwRaw = safeGlfwGetKeyName(GLFW.GLFW_KEY_UNKNOWN, keyDef.glfwCode)
            val mcTranslated = when {
                glfwRaw != null -> glfwRaw
                Language.getInstance().has(mcKey.name) ->
                    Component.translatable(mcKey.name).string.trim().takeIf { it.isNotEmpty() }
                keyDef.glfwCode == 115 ->
                    Component.translatable("easykeybind.key.abnt2_slash").string.trim().takeIf { it.isNotEmpty() }
                else -> null
            }
            val displayTitle = when {
                glfwRaw != null && mcTranslated != null && !mcTranslated.equals(glfwRaw, ignoreCase = true) ->
                    "${glfwRaw.uppercase()} ($mcTranslated)"
                glfwRaw != null -> glfwRaw.uppercase()
                else -> mcTranslated ?: keyDef.displayTitle
            }
            val keycapLabel = when {
                glfwRaw != null -> compactDynamicLabel(glfwRaw, maxChars)
                keyDef.glfwCode == 115 -> keyDef.label
                mcTranslated != null -> compactDynamicLabel(mcTranslated, maxChars)
                else -> keyDef.label
            }
            return ResolvedKeyInfo(
                keycapLabel = keycapLabel,
                displayTitle = displayTitle,
                nameKey = mcKey.name
            )
        }

        val mcKey = InputConstants.Type.KEYSYM.getOrCreate(keyDef.glfwCode)
        val scanCode = runCatching { GLFW.glfwGetKeyScancode(keyDef.glfwCode) }.getOrDefault(-1)
        val hasValidScancode = scanCode >= 0

        val glfwRaw = if (hasValidScancode) {
            safeGlfwGetKeyName(keyDef.glfwCode, scanCode)
        } else {
            null
        }

        val mcTranslated = if (hasValidScancode) {
            mcKey.displayName.string.trim().takeIf { it.isNotEmpty() }
        } else if (Language.getInstance().has(mcKey.name)) {
            Component.translatable(mcKey.name).string.trim().takeIf { it.isNotEmpty() }
        } else {
            null
        }

        val displayTitle = when {
            keyDef.glfwCode in 320..336 -> mcTranslated ?: keyDef.displayTitle
            glfwRaw != null && mcTranslated != null && !mcTranslated.equals(glfwRaw, ignoreCase = true) ->
                "${glfwRaw.uppercase()} ($mcTranslated)"
            glfwRaw != null -> glfwRaw.uppercase()
            else -> mcTranslated ?: keyDef.displayTitle
        }

        val keycapLabel = when {
            keyDef.glfwCode in ARROW_SYMBOLS -> ARROW_SYMBOLS.getValue(keyDef.glfwCode)
            keyDef.block == KeyboardBlock.NUMPAD && glfwRaw != null -> glfwRaw.uppercase()
            glfwRaw != null && !keyDef.isModifierKey && keyDef.glfwCode !in NON_PRINTABLE_MAIN_KEYS -> {
                glfwRaw.uppercase()
            }
            mcTranslated != null -> compactDynamicLabel(mcTranslated, maxChars)
            else -> keyDef.label
        }

        return ResolvedKeyInfo(
            keycapLabel = keycapLabel,
            displayTitle = displayTitle,
            nameKey = mcKey.name
        )
    }

    fun toKeyCode(keyDef: VirtualKeyDef): KeyCode {
        val info = resolve(keyDef)
        return KeyCode(
            type = keyDef.inputType,
            value = keyDef.glfwCode,
            nameKey = info.nameKey,
            displayLabel = info.displayTitle
        )
    }

    private fun maxCharsForWidth(widthUnits: Float): Int = when {
        widthUnits >= 4.0f -> 10
        widthUnits >= 2.0f -> 6
        widthUnits >= 1.5f -> 5
        else -> 4
    }

    private fun compactDynamicLabel(translated: String, maxChars: Int): String {
        val clean = translated.trim().replace(Regex("\\s+"), " ")
        if (clean.isEmpty()) return ""
        val upper = clean.uppercase()
        if (upper.length <= maxChars) return upper

        val rawWords = upper.split(' ').filter { it.isNotEmpty() }
        val stopWords = setOf("DO", "DA", "DE", "DOS", "DAS", "OF", "THE", "DU", "DES", "DER", "DIE")
        val words = if (rawWords.size >= 3) {
            rawWords.filterNot { it in stopWords }.ifEmpty { rawWords }
        } else {
            rawWords
        }

        if (words.size == 1) {
            return words[0].take(maxChars)
        }

        val last = words.last()
        if (last.all { it.isDigit() } && last.length < maxChars) {
            val prefixBudget = (maxChars - last.length).coerceAtLeast(1)
            return words.first().take(prefixBudget) + last
        }

        if (words.size == 2) {
            val firstPart = words[0].take(1)
            val secondBudget = (maxChars - 2).coerceAtLeast(1)
            val secondPart = words[1].take(secondBudget)
            return "$firstPart.$secondPart"
        }

        return words.joinToString(".") { it.take(1) }.take(maxChars)
    }
}
