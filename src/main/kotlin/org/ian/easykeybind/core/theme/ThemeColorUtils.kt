package org.ian.easykeybind.core.theme

import kotlin.math.roundToInt

/**
 * Pure Kotlin ARGB color utilities and hex parser/formatter for themes.
 */
object ThemeColorUtils {

    fun parseColor(raw: String?, fallback: Int): Int {
        return parseColorWithAlphaHint(raw, fallback).first
    }

    /**
     * Parses "#RRGGBB", "#AARRGGBB", "0xRRGGBB", or "0xAARRGGBB".
     * Returns (fullOpaqueRgbOrArgbWithFFAlpha, optionalExplicitAlpha01WhenLessThan255).
     */
    fun parseColorWithAlphaHint(raw: String?, fallback: Int): Pair<Int, Float?> {
        val cleaned = raw?.trim().orEmpty()
        if (cleaned.isEmpty()) return (fallback or (0xFF shl 24)) to null

        val hex = when {
            cleaned.startsWith("#") -> cleaned.substring(1)
            cleaned.startsWith("0x", ignoreCase = true) -> cleaned.substring(2)
            else -> cleaned
        }.trim()

        if (hex.length == 6) {
            val rgb = hex.toLongOrNull(16) ?: return (fallback or (0xFF shl 24)) to null
            return ((0xFFL shl 24) or (rgb and 0xFFFFFFL)).toInt() to null
        }

        if (hex.length == 8) {
            val argb = hex.toLongOrNull(16) ?: return (fallback or (0xFF shl 24)) to null
            val alphaByte = ((argb ushr 24) and 0xFFL).toInt()
            val alphaHint = if (alphaByte in 1..254) (alphaByte / 255f) else null
            val opaque = ((0xFFL shl 24) or (argb and 0xFFFFFFL)).toInt()
            return opaque to alphaHint
        }

        return (fallback or (0xFF shl 24)) to null
    }

    fun isValidHexColor(raw: String?): Boolean {
        val cleaned = raw?.trim().orEmpty()
        if (cleaned.isEmpty()) return false
        val hex = when {
            cleaned.startsWith("#") -> cleaned.substring(1)
            cleaned.startsWith("0x", ignoreCase = true) -> cleaned.substring(2)
            else -> cleaned
        }.trim()
        if (hex.length != 6 && hex.length != 8) return false
        return hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    }

    fun formatHexRgb(argb: Int): String {
        return String.format("#%06X", argb and 0xFFFFFF)
    }

    fun formatHexArgb(argb: Int): String {
        return String.format("#%08X", argb)
    }

    fun opaque(rgbOrArgb: Int): Int {
        return rgbOrArgb or (0xFF shl 24)
    }

    fun withAlpha(rgbOrArgb: Int, alpha01: Float): Int {
        val a = (alpha01.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        return (rgbOrArgb and 0x00FFFFFF) or (a shl 24)
    }

    fun withAlphaByte(rgbOrArgb: Int, alphaByte: Int): Int {
        return (rgbOrArgb and 0x00FFFFFF) or ((alphaByte.coerceIn(0, 255)) shl 24)
    }

    fun lerpArgb(t: Float, argbA: Int, argbB: Int): Int {
        val clamped = t.coerceIn(0f, 1f)
        val aA = (argbA ushr 24) and 0xFF
        val rA = (argbA ushr 16) and 0xFF
        val gA = (argbA ushr 8) and 0xFF
        val bA = argbA and 0xFF

        val aB = (argbB ushr 24) and 0xFF
        val rB = (argbB ushr 16) and 0xFF
        val gB = (argbB ushr 8) and 0xFF
        val bB = argbB and 0xFF

        val a = (aA + (aB - aA) * clamped).roundToInt().coerceIn(0, 255)
        val r = (rA + (rB - rA) * clamped).roundToInt().coerceIn(0, 255)
        val g = (gA + (gB - gA) * clamped).roundToInt().coerceIn(0, 255)
        val b = (bA + (bB - bA) * clamped).roundToInt().coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun mixRgb(t: Float, colorA: Int, colorB: Int): Int {
        return opaque(lerpArgb(t, opaque(colorA), opaque(colorB)))
    }

    fun lighten(color: Int, factor: Float): Int {
        return mixRgb(factor.coerceIn(0f, 1f), color, 0xFFFFFFFF.toInt())
    }

    fun darken(color: Int, factor: Float): Int {
        return mixRgb(factor.coerceIn(0f, 1f), color, 0xFF000000.toInt())
    }

    fun sanitizeThemeId(raw: String): String {
        val normalized = raw.trim().lowercase()
            .replace(Regex("[^a-z0-9_\\-]+"), "_")
            .replace(Regex("_+"), "_")
            .trim('_', '-')
        return if (normalized.isEmpty() || normalized.startsWith("template")) {
            if (normalized == "template") "custom_template" else "custom_theme"
        } else {
            normalized
        }
    }
}
