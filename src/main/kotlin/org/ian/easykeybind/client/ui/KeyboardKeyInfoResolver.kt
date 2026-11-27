package org.ian.easykeybind.client.ui

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.locale.Language
import net.minecraft.network.chat.Component
import org.ian.easykeybind.core.keyboard.KeyboardBlock
import org.ian.easykeybind.core.keyboard.VirtualKeyDef
import org.ian.easykeybind.core.model.KeyCode
import org.ian.easykeybind.core.model.KeyInputType
import org.lwjgl.glfw.GLFW

data class ResolvedKeyInfo(
    val keycapLabel: String,
    val displayTitle: String,
    val nameKey: String
)

/**
 * Resolves GLFW physical keycaps and translated titles safely (guarding against invalid scancodes -1).
 */
object KeyboardKeyInfoResolver {

    fun resolve(keyDef: VirtualKeyDef): ResolvedKeyInfo {
        if (keyDef.inputType == KeyInputType.MOUSE) {
            val mcKey = InputConstants.Type.MOUSE.getOrCreate(keyDef.glfwCode)
            val mcTranslated = mcKey.displayName.string.trim().takeIf { it.isNotEmpty() }
            return ResolvedKeyInfo(
                keycapLabel = keyDef.label,
                displayTitle = mcTranslated ?: keyDef.displayTitle,
                nameKey = mcKey.name
            )
        }

        val mcKey = InputConstants.Type.KEYSYM.getOrCreate(keyDef.glfwCode)
        val scanCode = runCatching { GLFW.glfwGetKeyScancode(keyDef.glfwCode) }.getOrDefault(-1)
        val hasValidScancode = scanCode >= 0

        val glfwRaw = if (hasValidScancode) {
            runCatching {
                GLFW.glfwGetKeyName(keyDef.glfwCode, scanCode)
            }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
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
            keyDef.block == KeyboardBlock.NUMPAD && glfwRaw != null -> glfwRaw.uppercase()
            glfwRaw != null && !keyDef.isModifierKey && keyDef.glfwCode !in setOf(32, 256, 257, 258, 259, 280) -> {
                glfwRaw.uppercase()
            }
            else -> compactKeycapFallback(keyDef.glfwCode, mcTranslated, keyDef.label)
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

    private fun compactKeycapFallback(glfwCode: Int, mcTranslated: String?, defaultLabel: String): String {
        return when (glfwCode) {
            256 -> "ESC"
            257 -> "ENT"
            258 -> "TAB"
            259 -> "BKSP"
            260 -> "INS"
            261 -> "DEL"
            262 -> "→"
            263 -> "←"
            264 -> "↓"
            265 -> "↑"
            266 -> "PGU"
            267 -> "PGD"
            268 -> "HM"
            269 -> "END"
            280 -> "CAPS"
            281 -> "SCR"
            282 -> "NUM"
            283 -> "PRT"
            284 -> "PAU"
            335 -> "ENT"
            340 -> "SHF"
            341 -> "CTR"
            342 -> "ALT"
            344 -> "RSH"
            345 -> "RCT"
            346 -> "RAL"
            32 -> mcTranslated?.uppercase()?.takeIf { it.length <= 6 } ?: "SPACE"
            else -> mcTranslated?.takeIf { it.length <= 4 }?.uppercase() ?: defaultLabel
        }
    }
}
