package org.ian.easykeybind.core.theme

enum class ThemeParticleEffect {
    NONE,
    FALLING_PETALS,
    RISING_EMBERS,
    FLOATING_RUNES,
    SCULK_PULSE
}

enum class ThemeBorderStyle {
    THIN,
    MEDIUM,
    GLOW
}

enum class ThemeParticleDensity(val count: Int) {
    OFF(0),
    LOW(10),
    NORMAL(20);

    companion object {
        fun fromCount(count: Int, enabled: Boolean): ThemeParticleDensity = when {
            !enabled || count <= 0 -> OFF
            count <= 12 -> LOW
            else -> NORMAL
        }
    }
}

/**
 * Pure, serializable UI theme profile for EasyKeybind screens, radial disc, and overlays.
 */
data class UiThemeProfile(
    val id: String,
    val displayName: String,
    val accentColor: Int,
    val secondaryColor: Int,
    val panelBgColor: Int,
    val panelOpacity: Float,
    val borderColor: Int,
    val borderAlpha: Float,
    val borderStyle: ThemeBorderStyle = ThemeBorderStyle.MEDIUM,
    val textColor: Int,
    val mutedTextColor: Int,
    val radialQualitySegments: Int = DEFAULT_RADIAL_SEGMENTS,
    val pulseAnimation: Boolean = true,
    val particleEffect: ThemeParticleEffect = ThemeParticleEffect.NONE,
    val particleCount: Int = 0,
    val isBuiltIn: Boolean = false,
    val sourceLabel: String = "built_in"
) {
    fun normalized(): UiThemeProfile {
        val cleanId = ThemeColorUtils.sanitizeThemeId(id)
        val cleanName = displayName.trim().ifEmpty { cleanId }
        return copy(
            id = cleanId,
            displayName = cleanName,
            accentColor = ThemeColorUtils.opaque(accentColor),
            secondaryColor = ThemeColorUtils.opaque(secondaryColor),
            panelBgColor = ThemeColorUtils.opaque(panelBgColor),
            panelOpacity = panelOpacity.coerceIn(MIN_OPACITY, MAX_OPACITY),
            borderColor = ThemeColorUtils.opaque(borderColor),
            borderAlpha = borderAlpha.coerceIn(0.05f, 1.0f),
            textColor = ThemeColorUtils.opaque(textColor),
            mutedTextColor = ThemeColorUtils.opaque(mutedTextColor),
            radialQualitySegments = radialQualitySegments.coerceIn(MIN_RADIAL_SEGMENTS, MAX_RADIAL_SEGMENTS),
            particleCount = particleCount.coerceIn(0, MAX_PARTICLE_COUNT)
        )
    }

    companion object {
        const val MIN_OPACITY = 0.15f
        const val MAX_OPACITY = 1.0f
        const val MIN_RADIAL_SEGMENTS = 128
        const val MAX_RADIAL_SEGMENTS = 180
        const val DEFAULT_RADIAL_SEGMENTS = 160
        const val MAX_PARTICLE_COUNT = 24
    }
}

/**
 * User quick-customization overrides layered on top of the selected [UiThemeProfile].
 */
data class ThemeCustomizationState(
    val activeThemeId: String = BuiltInThemes.MODERN_DARK_ID,
    val overrideOpacity: Float? = null,
    val overrideAccentColor: Int? = null,
    val overridePanelBgColor: Int? = null,
    val overridePulseAnimation: Boolean? = null,
    val overrideParticlesEnabled: Boolean? = null,
    val overrideBorderStyle: ThemeBorderStyle? = null,
    val overrideParticleDensity: ThemeParticleDensity? = null
) {
    fun hasOverrides(): Boolean =
        overrideOpacity != null ||
            overrideAccentColor != null ||
            overridePanelBgColor != null ||
            overridePulseAnimation != null ||
            overrideParticlesEnabled != null ||
            overrideBorderStyle != null ||
            overrideParticleDensity != null

    fun resolve(baseProfile: UiThemeProfile): ResolvedUiThemeProfile {
        val cleanBase = baseProfile.normalized()
        val effectiveAccent = overrideAccentColor?.let { ThemeColorUtils.opaque(it) } ?: cleanBase.accentColor
        val effectivePanelBg = overridePanelBgColor?.let { ThemeColorUtils.opaque(it) } ?: cleanBase.panelBgColor
        val effectiveOpacity = (overrideOpacity ?: cleanBase.panelOpacity)
            .coerceIn(UiThemeProfile.MIN_OPACITY, UiThemeProfile.MAX_OPACITY)
        val effectiveBorderStyle = overrideBorderStyle ?: cleanBase.borderStyle
        val effectivePulse = overridePulseAnimation ?: cleanBase.pulseAnimation

        val baseParticlesActive = cleanBase.particleEffect != ThemeParticleEffect.NONE && cleanBase.particleCount > 0
        val effectiveParticlesEnabled = when {
            overrideParticleDensity != null -> overrideParticleDensity != ThemeParticleDensity.OFF
            overrideParticlesEnabled != null -> overrideParticlesEnabled
            else -> baseParticlesActive
        }
        val effectiveEffect = when {
            !effectiveParticlesEnabled -> ThemeParticleEffect.NONE
            cleanBase.particleEffect != ThemeParticleEffect.NONE -> cleanBase.particleEffect
            else -> ThemeParticleEffect.FLOATING_RUNES
        }
        val effectiveCount = when {
            !effectiveParticlesEnabled -> 0
            overrideParticleDensity != null -> overrideParticleDensity.count.coerceIn(0, UiThemeProfile.MAX_PARTICLE_COUNT)
            cleanBase.particleCount > 0 -> cleanBase.particleCount.coerceIn(1, UiThemeProfile.MAX_PARTICLE_COUNT)
            else -> 14
        }
        val resolvedDensity = overrideParticleDensity ?: ThemeParticleDensity.fromCount(effectiveCount, effectiveParticlesEnabled)

        val effectiveProfile = cleanBase.copy(
            accentColor = effectiveAccent,
            panelBgColor = effectivePanelBg,
            panelOpacity = effectiveOpacity,
            borderStyle = effectiveBorderStyle,
            pulseAnimation = effectivePulse,
            particleEffect = effectiveEffect,
            particleCount = effectiveCount
        )

        return ResolvedUiThemeProfile(
            baseThemeId = cleanBase.id,
            profile = effectiveProfile,
            particlesEnabled = effectiveParticlesEnabled,
            particleDensity = resolvedDensity,
            isCustomized = hasOverrides()
        )
    }
}

data class ResolvedUiThemeProfile(
    val baseThemeId: String,
    val profile: UiThemeProfile,
    val particlesEnabled: Boolean,
    val particleDensity: ThemeParticleDensity = ThemeParticleDensity.fromCount(profile.particleCount, particlesEnabled),
    val isCustomized: Boolean
)

/**
 * JSON-serializable DTO for `theme.json` and `theme_example.json`.
 * Accepts hex strings ("#RRGGBB", "#AARRGGBB", "0xAARRGGBB") for readability.
 */
data class UiThemeDto(
    val _comment: String? = null,
    val _instructions: List<String>? = null,
    val id: String? = null,
    val displayName: String? = null,
    val accentColor: String? = null,
    val secondaryColor: String? = null,
    val panelBgColor: String? = null,
    val panelOpacity: Float? = null,
    val borderColor: String? = null,
    val borderAlpha: Float? = null,
    val borderStyle: String? = null,
    val textColor: String? = null,
    val mutedTextColor: String? = null,
    val radialQualitySegments: Int? = null,
    val pulseAnimation: Boolean? = null,
    val particleEffect: String? = null,
    val particleCount: Int? = null
) {
    fun toProfile(fallbackId: String, sourceLabel: String = "config"): UiThemeProfile {
        val defaults = BuiltInThemes.MODERN_DARK
        val (bgRgb, bgAlphaHint) = ThemeColorUtils.parseColorWithAlphaHint(panelBgColor, defaults.panelBgColor)
        val (borderRgb, borderAlphaHint) = ThemeColorUtils.parseColorWithAlphaHint(borderColor, defaults.borderColor)
        val parsedOpacity = (panelOpacity ?: bgAlphaHint ?: defaults.panelOpacity)
            .coerceIn(UiThemeProfile.MIN_OPACITY, UiThemeProfile.MAX_OPACITY)
        val parsedBorderAlpha = (borderAlpha ?: borderAlphaHint ?: defaults.borderAlpha)
            .coerceIn(0.05f, 1.0f)
        val parsedBorderStyle = borderStyle?.trim()?.uppercase()
            ?.let { runCatching { ThemeBorderStyle.valueOf(it) }.getOrNull() }
            ?: ThemeBorderStyle.MEDIUM
        val parsedEffect = particleEffect?.trim()?.uppercase()
            ?.let { runCatching { ThemeParticleEffect.valueOf(it) }.getOrNull() }
            ?: defaults.particleEffect
        val parsedCount = (particleCount ?: if (parsedEffect != ThemeParticleEffect.NONE) 16 else 0)
            .coerceIn(0, UiThemeProfile.MAX_PARTICLE_COUNT)

        return UiThemeProfile(
            id = id?.takeIf { it.isNotBlank() } ?: fallbackId,
            displayName = displayName?.takeIf { it.isNotBlank() } ?: (id?.takeIf { it.isNotBlank() } ?: fallbackId),
            accentColor = ThemeColorUtils.parseColor(accentColor, defaults.accentColor),
            secondaryColor = ThemeColorUtils.parseColor(secondaryColor, defaults.secondaryColor),
            panelBgColor = bgRgb,
            panelOpacity = parsedOpacity,
            borderColor = borderRgb,
            borderAlpha = parsedBorderAlpha,
            borderStyle = parsedBorderStyle,
            textColor = ThemeColorUtils.parseColor(textColor, defaults.textColor),
            mutedTextColor = ThemeColorUtils.parseColor(mutedTextColor, defaults.mutedTextColor),
            radialQualitySegments = (radialQualitySegments ?: defaults.radialQualitySegments)
                .coerceIn(UiThemeProfile.MIN_RADIAL_SEGMENTS, UiThemeProfile.MAX_RADIAL_SEGMENTS),
            pulseAnimation = pulseAnimation ?: defaults.pulseAnimation,
            particleEffect = parsedEffect,
            particleCount = parsedCount,
            isBuiltIn = false,
            sourceLabel = sourceLabel
        ).normalized()
    }

    companion object {
        fun fromProfile(profile: UiThemeProfile): UiThemeDto {
            val clean = profile.normalized()
            return UiThemeDto(
                id = clean.id,
                displayName = clean.displayName,
                accentColor = ThemeColorUtils.formatHexRgb(clean.accentColor),
                secondaryColor = ThemeColorUtils.formatHexRgb(clean.secondaryColor),
                panelBgColor = ThemeColorUtils.formatHexRgb(clean.panelBgColor),
                panelOpacity = clean.panelOpacity,
                borderColor = ThemeColorUtils.formatHexRgb(clean.borderColor),
                borderAlpha = clean.borderAlpha,
                borderStyle = clean.borderStyle.name,
                textColor = ThemeColorUtils.formatHexRgb(clean.textColor),
                mutedTextColor = ThemeColorUtils.formatHexRgb(clean.mutedTextColor),
                radialQualitySegments = clean.radialQualitySegments,
                pulseAnimation = clean.pulseAnimation,
                particleEffect = clean.particleEffect.name,
                particleCount = clean.particleCount
            )
        }
    }
}

data class ThemePresetDto(
    val activeThemeId: String = BuiltInThemes.MODERN_DARK_ID,
    val overrideOpacity: Float? = null,
    val overrideAccentColor: String? = null,
    val overridePanelBgColor: String? = null,
    val overridePulseAnimation: Boolean? = null,
    val overrideParticlesEnabled: Boolean? = null,
    val overrideBorderStyle: String? = null,
    val overrideParticleDensity: String? = null,
    val fallbackTheme: UiThemeDto? = null
) {
    fun toCustomizationState(): ThemeCustomizationState {
        return ThemeCustomizationState(
            activeThemeId = activeThemeId.trim().ifEmpty { BuiltInThemes.MODERN_DARK_ID },
            overrideOpacity = overrideOpacity?.coerceIn(UiThemeProfile.MIN_OPACITY, UiThemeProfile.MAX_OPACITY),
            overrideAccentColor = overrideAccentColor?.takeIf { ThemeColorUtils.isValidHexColor(it) }
                ?.let { ThemeColorUtils.parseColor(it, BuiltInThemes.MODERN_DARK.accentColor) },
            overridePanelBgColor = overridePanelBgColor?.takeIf { ThemeColorUtils.isValidHexColor(it) }
                ?.let { ThemeColorUtils.parseColor(it, BuiltInThemes.MODERN_DARK.panelBgColor) },
            overridePulseAnimation = overridePulseAnimation,
            overrideParticlesEnabled = overrideParticlesEnabled,
            overrideBorderStyle = overrideBorderStyle?.trim()?.uppercase()
                ?.let { runCatching { ThemeBorderStyle.valueOf(it) }.getOrNull() },
            overrideParticleDensity = overrideParticleDensity?.trim()?.uppercase()
                ?.let { runCatching { ThemeParticleDensity.valueOf(it) }.getOrNull() }
        )
    }

    companion object {
        fun fromState(state: ThemeCustomizationState, baseProfile: UiThemeProfile): ThemePresetDto {
            return ThemePresetDto(
                activeThemeId = state.activeThemeId,
                overrideOpacity = state.overrideOpacity,
                overrideAccentColor = state.overrideAccentColor?.let { ThemeColorUtils.formatHexRgb(it) },
                overridePanelBgColor = state.overridePanelBgColor?.let { ThemeColorUtils.formatHexRgb(it) },
                overridePulseAnimation = state.overridePulseAnimation,
                overrideParticlesEnabled = state.overrideParticlesEnabled,
                overrideBorderStyle = state.overrideBorderStyle?.name,
                overrideParticleDensity = state.overrideParticleDensity?.name,
                fallbackTheme = if (!baseProfile.isBuiltIn) UiThemeDto.fromProfile(baseProfile) else null
            )
        }
    }
}
