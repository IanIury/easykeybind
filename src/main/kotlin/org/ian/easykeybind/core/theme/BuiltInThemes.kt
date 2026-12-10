package org.ian.easykeybind.core.theme

/**
 * 6 ready-to-use built-in themes inspired by Minecraft biomes & dimensions,
 * plus curated quick color swatches for the Appearance & Themes modal.
 */
object BuiltInThemes {

    const val MODERN_DARK_ID = "modern_dark"
    const val CHERRY_GROVE_ID = "cherry_grove"
    const val ANCIENT_CITY_ID = "ancient_city"
    const val THE_END_ID = "the_end"
    const val NETHER_CRIMSON_ID = "nether_crimson"
    const val VANILLA_CLASSIC_ID = "vanilla_classic"

    val MODERN_DARK = UiThemeProfile(
        id = MODERN_DARK_ID,
        displayName = "Modern Dark",
        accentColor = 0xFF38BDF8.toInt(),
        secondaryColor = 0xFFA855F7.toInt(),
        panelBgColor = 0xFF0D1117.toInt(),
        panelOpacity = 0.80f,
        borderColor = 0xFFFFFFFF.toInt(),
        borderAlpha = 0.14f,
        borderStyle = ThemeBorderStyle.THIN,
        textColor = 0xFFF8FAFC.toInt(),
        mutedTextColor = 0xFF8B98AC.toInt(),
        radialQualitySegments = 160,
        pulseAnimation = true,
        particleEffect = ThemeParticleEffect.NONE,
        particleCount = 0,
        isBuiltIn = true,
        sourceLabel = "built_in"
    )

    val CHERRY_GROVE = UiThemeProfile(
        id = CHERRY_GROVE_ID,
        displayName = "Cherry Grove",
        accentColor = 0xFFF48FB1.toInt(),
        secondaryColor = 0xFFCE93D8.toInt(),
        panelBgColor = 0xFF1A0F16.toInt(),
        panelOpacity = 0.80f,
        borderColor = 0xFFF48FB1.toInt(),
        borderAlpha = 0.44f,
        borderStyle = ThemeBorderStyle.MEDIUM,
        textColor = 0xFFFFF4F8.toInt(),
        mutedTextColor = 0xFFD2A3B6.toInt(),
        radialQualitySegments = 160,
        pulseAnimation = true,
        particleEffect = ThemeParticleEffect.FALLING_PETALS,
        particleCount = 18,
        isBuiltIn = true,
        sourceLabel = "built_in"
    )

    val ANCIENT_CITY = UiThemeProfile(
        id = ANCIENT_CITY_ID,
        displayName = "Ancient City (Sculk)",
        accentColor = 0xFF00E5FF.toInt(),
        secondaryColor = 0xFF1DE9B6.toInt(),
        panelBgColor = 0xFF061218.toInt(),
        panelOpacity = 0.80f,
        borderColor = 0xFF00E5FF.toInt(),
        borderAlpha = 0.46f,
        borderStyle = ThemeBorderStyle.GLOW,
        textColor = 0xFFE6FCFF.toInt(),
        mutedTextColor = 0xFF7BB8C4.toInt(),
        radialQualitySegments = 160,
        pulseAnimation = true,
        particleEffect = ThemeParticleEffect.SCULK_PULSE,
        particleCount = 16,
        isBuiltIn = true,
        sourceLabel = "built_in"
    )

    val THE_END = UiThemeProfile(
        id = THE_END_ID,
        displayName = "The End",
        accentColor = 0xFFD500F9.toInt(),
        secondaryColor = 0xFFB388FF.toInt(),
        panelBgColor = 0xFF10091D.toInt(),
        panelOpacity = 0.80f,
        borderColor = 0xFFD500F9.toInt(),
        borderAlpha = 0.42f,
        borderStyle = ThemeBorderStyle.GLOW,
        textColor = 0xFFF9EEFF.toInt(),
        mutedTextColor = 0xFFB995CC.toInt(),
        radialQualitySegments = 160,
        pulseAnimation = true,
        particleEffect = ThemeParticleEffect.FLOATING_RUNES,
        particleCount = 18,
        isBuiltIn = true,
        sourceLabel = "built_in"
    )

    val NETHER_CRIMSON = UiThemeProfile(
        id = NETHER_CRIMSON_ID,
        displayName = "Nether Crimson",
        accentColor = 0xFFFF5722.toInt(),
        secondaryColor = 0xFFFFB300.toInt(),
        panelBgColor = 0xFF1B0909.toInt(),
        panelOpacity = 0.80f,
        borderColor = 0xFFFF5722.toInt(),
        borderAlpha = 0.45f,
        borderStyle = ThemeBorderStyle.MEDIUM,
        textColor = 0xFFFFF2ED.toInt(),
        mutedTextColor = 0xFFD2998D.toInt(),
        radialQualitySegments = 160,
        pulseAnimation = true,
        particleEffect = ThemeParticleEffect.RISING_EMBERS,
        particleCount = 20,
        isBuiltIn = true,
        sourceLabel = "built_in"
    )

    val VANILLA_CLASSIC = UiThemeProfile(
        id = VANILLA_CLASSIC_ID,
        displayName = "Vanilla Classic",
        accentColor = 0xFFF5B727.toInt(),
        secondaryColor = 0xFFA3A3A3.toInt(),
        panelBgColor = 0xFF212121.toInt(),
        panelOpacity = 0.90f,
        borderColor = 0xFF9E9E9E.toInt(),
        borderAlpha = 0.65f,
        borderStyle = ThemeBorderStyle.THIN,
        textColor = 0xFFFFFFFF.toInt(),
        mutedTextColor = 0xFFBDBDBD.toInt(),
        radialQualitySegments = 144,
        pulseAnimation = false,
        particleEffect = ThemeParticleEffect.NONE,
        particleCount = 0,
        isBuiltIn = true,
        sourceLabel = "built_in"
    )

    val ALL: List<UiThemeProfile> = listOf(
        MODERN_DARK,
        CHERRY_GROVE,
        ANCIENT_CITY,
        THE_END,
        NETHER_CRIMSON,
        VANILLA_CLASSIC
    )

    val BY_ID: Map<String, UiThemeProfile> = ALL.associateBy { it.id }

    val ACCENT_SWATCHES: List<Int> = listOf(
        0xFF38BDF8.toInt(), // Sky Cyan
        0xFFF48FB1.toInt(), // Cherry Pink
        0xFF00E5FF.toInt(), // Sculk Cyan
        0xFFD500F9.toInt(), // End Magenta
        0xFFFF5722.toInt(), // Nether Ember
        0xFFF5B727.toInt(), // Classic Gold
        0xFF10B981.toInt(), // Emerald
        0xFFA855F7.toInt()  // Violet
    )

    val BG_TINT_SWATCHES: List<Int> = listOf(
        0xFF0D1117.toInt(), // Modern Dark
        0xFF1A0F16.toInt(), // Cherry Dark
        0xFF061218.toInt(), // Abyssal Sculk
        0xFF10091D.toInt(), // End Obsidian
        0xFF1B0909.toInt(), // Nether Crimson
        0xFF212121.toInt(), // Vanilla Stone
        0xFF0F172A.toInt()  // Slate Navy
    )
}
