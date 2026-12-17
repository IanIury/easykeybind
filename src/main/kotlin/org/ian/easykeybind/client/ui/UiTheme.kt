package org.ian.easykeybind.client.ui

import org.ian.easykeybind.core.theme.BuiltInThemes
import org.ian.easykeybind.core.theme.ResolvedUiThemeProfile
import org.ian.easykeybind.core.theme.ThemeBorderStyle
import org.ian.easykeybind.core.theme.ThemeColorUtils
import org.ian.easykeybind.core.theme.ThemeParticleDensity
import org.ian.easykeybind.core.theme.ThemeParticleEffect
import kotlin.math.roundToInt

/**
 * Centralized Modern UI Design System tokens for EasyKeybind.
 * All screens, panels, popups, keycaps, badges, and overlays consume this palette.
 * Color & radial quality tokens update instantaneously (O(1) cached values) whenever
 * the user switches themes or adjusts Appearance & Themes controls.
 */
object UiTheme {
    // --- Radii & Spacing ---
    const val RADIUS_PANEL: Float = 12.0f
    const val RADIUS_SUBPANEL: Float = 10.0f
    const val RADIUS_CARD: Float = 6.0f
    const val RADIUS_BUTTON: Float = 6.0f
    const val RADIUS_KEYCAP: Float = 6.0f
    const val RADIUS_PILL: Float = 999.0f

    const val PANEL_GAP: Int = 8
    const val CARD_PADDING: Int = 8
    const val CARD_GAP: Int = 6

    // --- Active Theme Metadata & Animation Flags ---
    @JvmField
    var ACTIVE_THEME: ResolvedUiThemeProfile = ResolvedUiThemeProfile(
        baseThemeId = BuiltInThemes.MODERN_DARK_ID,
        profile = BuiltInThemes.MODERN_DARK,
        particlesEnabled = false,
        particleDensity = ThemeParticleDensity.OFF,
        isCustomized = false
    )

    @JvmField var ACCENT_COLOR: Int = BuiltInThemes.MODERN_DARK.accentColor
    @JvmField var SECONDARY_COLOR: Int = BuiltInThemes.MODERN_DARK.secondaryColor
    @JvmField var PANEL_BG_BASE: Int = BuiltInThemes.MODERN_DARK.panelBgColor
    @JvmField var PANEL_OPACITY: Float = BuiltInThemes.MODERN_DARK.panelOpacity
    @JvmField var BORDER_BASE_COLOR: Int = BuiltInThemes.MODERN_DARK.borderColor
    @JvmField var BORDER_ALPHA: Float = BuiltInThemes.MODERN_DARK.borderAlpha
    @JvmField var BORDER_STYLE: ThemeBorderStyle = BuiltInThemes.MODERN_DARK.borderStyle
    @JvmField var BORDER_THICKNESS: Float = 1.0f
    @JvmField var BORDER_GLOW: Boolean = false
    @JvmField var RADIAL_QUALITY_SEGMENTS: Int = BuiltInThemes.MODERN_DARK.radialQualitySegments
    @JvmField var PULSE_ANIMATION: Boolean = BuiltInThemes.MODERN_DARK.pulseAnimation
    @JvmField var PARTICLE_EFFECT: ThemeParticleEffect = BuiltInThemes.MODERN_DARK.particleEffect
    @JvmField var PARTICLE_COUNT: Int = BuiltInThemes.MODERN_DARK.particleCount
    @JvmField var PARTICLE_DENSITY: ThemeParticleDensity = ThemeParticleDensity.OFF
    @JvmField var PARTICLES_ENABLED: Boolean = false

    // --- Core Surfaces (Dark Glass / Theme-aware) ---
    @JvmField var BACKDROP_SCRIM: Int = 0x88080B12.toInt()
    @JvmField var MODAL_SCRIM: Int = 0x88080B12.toInt()

    @JvmField var PANEL_BG: Int = 0xE6111622.toInt()
    @JvmField var SUBPANEL_BG: Int = 0xB3151C2B.toInt()
    @JvmField var SUBPANEL_BORDER: Int = 0x22FFFFFF
    @JvmField var PANEL_BG_DEEP: Int = 0xD90E131E.toInt()
    @JvmField var PANEL_BG_POPUP: Int = 0xEE0E141F.toInt()
    @JvmField var PANEL_BORDER: Int = 0x28FFFFFF
    @JvmField var PANEL_BORDER_SUBTLE: Int = 0x18FFFFFF
    @JvmField var PANEL_TOP_HIGHLIGHT: Int = 0x16FFFFFF

    @JvmField var CARD_BG: Int = 0xCC182030.toInt()
    @JvmField var CARD_BG_SOFT: Int = 0xB3151C2B.toInt()
    @JvmField var CARD_BG_HOVER: Int = 0xE6222D42.toInt()
    @JvmField var CARD_ACTIVE_BG: Int = 0x3338BDF8
    @JvmField var CARD_ACTIVE_BORDER: Int = 0xFF38BDF8.toInt()
    @JvmField var CARD_BORDER: Int = 0x22FFFFFF
    @JvmField var CARD_BORDER_HOVER: Int = 0x44FFFFFF

    @JvmField var INPUT_BG: Int = 0xCC0D121C.toInt()
    @JvmField var INPUT_BORDER: Int = 0x26FFFFFF
    @JvmField var INPUT_BORDER_FOCUS: Int = 0xFF38BDF8.toInt()

    @JvmField var SWITCH_ON: Int = 0xFF22C55E.toInt()
    @JvmField var SWITCH_OFF: Int = 0xFF475569.toInt()
    @JvmField var SLIDER_TRACK_BG: Int = 0x66475569
    @JvmField var SLIDER_THUMB: Int = 0xFFF8FAFC.toInt()

    @JvmField var KEYCAP_HINT_BG: Int = 0xFF1E293B.toInt()
    @JvmField var KEYCAP_HINT_BORDER: Int = 0x44FFFFFF

    @JvmField var DIVIDER: Int = 0x18FFFFFF
    @JvmField var SCROLLBAR_TRACK: Int = 0x18FFFFFF
    @JvmField var SCROLLBAR_THUMB: Int = 0x44FFFFFF
    @JvmField var SCROLLBAR_THUMB_ACTIVE: Int = 0xCC38BDF8.toInt()

    // --- Typography ---
    @JvmField var TEXT_PRIMARY: Int = 0xFFF8FAFC.toInt()
    @JvmField var TEXT_SECONDARY: Int = 0xFFCBD5E1.toInt()
    @JvmField var TEXT_MUTED: Int = 0xFF94A3B8.toInt()
    @JvmField var TEXT_DISABLED: Int = 0xFF64748B.toInt()

    // --- Radial Wheel Derived Surfaces ---
    @JvmField var RADIAL_SLICE_BG: Int = 0xC60D1117.toInt()
    @JvmField var RADIAL_SLICE_GROUP_BG: Int = 0xCC12162A.toInt()
    @JvmField var RADIAL_SLICE_IGNORED_BG: Int = 0xC41D1712.toInt()
    @JvmField var RADIAL_SLICE_HOVER: Int = 0xDA172A45.toInt()
    @JvmField var RADIAL_SLICE_GROUP_HOVER: Int = 0xDF231B45.toInt()
    @JvmField var RADIAL_HUB_BG: Int = 0xF20D192B.toInt()
    @JvmField var RADIAL_DIVIDER: Int = 0x66334155
    @JvmField var RADIAL_OUTER_RING: Int = 0x3AFFFFFF

    // --- Primary Theme Accent (Cyan by default in Modern Dark; follows theme accentColor) ---
    @JvmField var CYAN_ACCENT: Int = 0xFF38BDF8.toInt()
    @JvmField var CYAN_FILL_SOFT: Int = 0x2838BDF8
    @JvmField var CYAN_FILL_HOVER: Int = 0x4238BDF8
    @JvmField var CYAN_BORDER: Int = 0x7738BDF8
    @JvmField var CYAN_TEXT: Int = 0xFFBAE6FD.toInt()

    // --- Secondary Theme Accent ---
    @JvmField var SECONDARY_ACCENT: Int = 0xFFA855F7.toInt()
    @JvmField var SECONDARY_FILL_SOFT: Int = 0x2EA855F7
    @JvmField var SECONDARY_BORDER: Int = 0x7EC084FC
    @JvmField var SECONDARY_TEXT: Int = 0xFFE9D5FF.toInt()

    // --- Amber / Orange (Free Look: ON / Warnings / Ignored) ---
    @JvmField var AMBER_ACCENT: Int = 0xFFFB923C.toInt()
    @JvmField var AMBER_FILL_SOFT: Int = 0x2DFB923C
    @JvmField var AMBER_FILL_HOVER: Int = 0x47FB923C
    @JvmField var AMBER_BORDER: Int = 0x88FB923C.toInt()
    @JvmField var AMBER_TEXT: Int = 0xFFFED7AA.toInt()

    @JvmField var GOLD_ACCENT: Int = 0xFFF59E0B.toInt()
    @JvmField var GOLD_FILL_SOFT: Int = 0x2AF59E0B
    @JvmField var GOLD_BORDER: Int = 0x77F59E0B
    @JvmField var GOLD_TEXT: Int = 0xFFFDE68A.toInt()

    // --- Purple (Modifiers / Chords / Satellite) ---
    @JvmField var PURPLE_ACCENT: Int = 0xFFA855F7.toInt()
    @JvmField var PURPLE_BRIGHT: Int = 0xFFC084FC.toInt()
    @JvmField var PURPLE_FILL_SOFT: Int = 0x2EA855F7
    @JvmField var PURPLE_FILL_HOVER: Int = 0x48A855F7
    @JvmField var PURPLE_BORDER: Int = 0x7EC084FC
    @JvmField var PURPLE_TEXT: Int = 0xFFE9D5FF.toInt()

    // --- Emerald / Teal (Active / In-Use / Allow / Remember / Smart Rules) ---
    @JvmField var EMERALD_ACCENT: Int = 0xFF10B981.toInt()
    @JvmField var EMERALD_BRIGHT: Int = 0xFF34D399.toInt()
    @JvmField var EMERALD_FILL_SOFT: Int = 0x2810B981
    @JvmField var EMERALD_FILL_HOVER: Int = 0x4210B981
    @JvmField var EMERALD_BORDER: Int = 0x7734D399
    @JvmField var EMERALD_TEXT: Int = 0xFFA7F3D0.toInt()

    @JvmField var TEAL_ACCENT: Int = 0xFF2DD4BF.toInt()
    @JvmField var TEAL_FILL_SOFT: Int = 0x282DD4BF
    @JvmField var TEAL_FILL_HOVER: Int = 0x402DD4BF
    @JvmField var TEAL_BORDER: Int = 0x772DD4BF
    @JvmField var TEAL_TEXT: Int = 0xFFCCFBF1.toInt()

    // --- Soft Red (Conflicts / Block / Destructive) ---
    @JvmField var RED_ACCENT: Int = 0xFFEF4444.toInt()
    @JvmField var RED_BRIGHT: Int = 0xFFF87171.toInt()
    @JvmField var RED_FILL_SOFT: Int = 0x2CEF4444
    @JvmField var RED_FILL_HOVER: Int = 0x46EF4444
    @JvmField var RED_BORDER: Int = 0x80F87171.toInt()
    @JvmField var RED_TEXT: Int = 0xFFFECACA.toInt()

    // --- Modern Keycap Palette ---
    @JvmField var KEYCAP_FREE_TOP: Int = 0xCC161E2E.toInt()
    @JvmField var KEYCAP_FREE_HOVER: Int = 0xE6222E44.toInt()
    @JvmField var KEYCAP_FREE_BORDER: Int = 0x26FFFFFF
    @JvmField var KEYCAP_FREE_BORDER_HOVER: Int = 0x6694A3B8
    @JvmField var KEYCAP_FREE_SKIRT: Int = 0xFF0A0F1A.toInt()

    @JvmField var KEYCAP_IN_USE_TOP: Int = 0xCC102B2F.toInt()
    @JvmField var KEYCAP_IN_USE_HOVER: Int = 0xE6153C41.toInt()
    @JvmField var KEYCAP_IN_USE_BORDER: Int = 0x662DD4BF
    @JvmField var KEYCAP_IN_USE_BORDER_HOVER: Int = 0xAA5EEAD4.toInt()
    @JvmField var KEYCAP_IN_USE_SKIRT: Int = 0xFF091B1E.toInt()

    @JvmField var KEYCAP_CONFLICT_TOP: Int = 0xCC33151B.toInt()
    @JvmField var KEYCAP_CONFLICT_HOVER: Int = 0xE64B1B24.toInt()
    @JvmField var KEYCAP_CONFLICT_BORDER: Int = 0x78EF4444
    @JvmField var KEYCAP_CONFLICT_BORDER_HOVER: Int = 0xCCF87171.toInt()
    @JvmField var KEYCAP_CONFLICT_SKIRT: Int = 0xFF1F0B0F.toInt()

    @JvmField var KEYCAP_MOD_TOP: Int = 0xCC27153D.toInt()
    @JvmField var KEYCAP_MOD_HOVER: Int = 0xE6391E5A.toInt()
    @JvmField var KEYCAP_MOD_BORDER: Int = 0x78A855F7
    @JvmField var KEYCAP_MOD_BORDER_HOVER: Int = 0xCCD8B4FE.toInt()
    @JvmField var KEYCAP_MOD_SKIRT: Int = 0xFF170B26.toInt()

    @JvmField var KEYCAP_SELECTED_RING: Int = 0xCCFACC15.toInt()

    /**
     * Updates all UI tokens from the resolved theme profile.
     * Called only when switching/customizing themes (never per frame).
     */
    fun applyTheme(resolved: ResolvedUiThemeProfile) {
        ACTIVE_THEME = resolved
        val p = resolved.profile

        val opacity = p.panelOpacity.coerceIn(0.15f, 1.0f)
        val borderAlpha = p.borderAlpha.coerceIn(0.05f, 1.0f)
        val bgRgb = p.panelBgColor
        val accent = p.accentColor
        val secondary = p.secondaryColor
        val border = p.borderColor
        val text = p.textColor
        val muted = p.mutedTextColor

        ACCENT_COLOR = accent
        SECONDARY_COLOR = secondary
        PANEL_BG_BASE = bgRgb
        PANEL_OPACITY = opacity
        BORDER_BASE_COLOR = border
        BORDER_ALPHA = borderAlpha
        BORDER_STYLE = p.borderStyle
        BORDER_THICKNESS = when (p.borderStyle) {
            ThemeBorderStyle.THIN -> 1.0f
            ThemeBorderStyle.MEDIUM -> 1.5f
            ThemeBorderStyle.GLOW -> 1.65f
        }
        BORDER_GLOW = p.borderStyle == ThemeBorderStyle.GLOW
        RADIAL_QUALITY_SEGMENTS = p.radialQualitySegments
        PULSE_ANIMATION = p.pulseAnimation
        PARTICLE_EFFECT = p.particleEffect
        PARTICLE_COUNT = p.particleCount
        PARTICLE_DENSITY = resolved.particleDensity
        PARTICLES_ENABLED = resolved.particlesEnabled

        val isExactModernDark = resolved.baseThemeId == BuiltInThemes.MODERN_DARK_ID && !resolved.isCustomized

        if (isExactModernDark) {
            BACKDROP_SCRIM = 0x88080B12.toInt()
            MODAL_SCRIM = 0x88080B12.toInt()
            PANEL_BG = 0xE6111622.toInt()
            SUBPANEL_BG = 0xB3151C2B.toInt()
            SUBPANEL_BORDER = 0x22FFFFFF
            PANEL_BG_DEEP = 0xD90E131E.toInt()
            PANEL_BG_POPUP = 0xEE0E141F.toInt()
            PANEL_BORDER = 0x28FFFFFF
            PANEL_BORDER_SUBTLE = 0x18FFFFFF
            PANEL_TOP_HIGHLIGHT = 0x16FFFFFF

            CARD_BG = 0xCC182030.toInt()
            CARD_BG_SOFT = 0xB3151C2B.toInt()
            CARD_BG_HOVER = 0xE6222D42.toInt()
            CARD_ACTIVE_BG = 0x3338BDF8
            CARD_ACTIVE_BORDER = 0xFF38BDF8.toInt()
            CARD_BORDER = 0x22FFFFFF
            CARD_BORDER_HOVER = 0x44FFFFFF

            INPUT_BG = 0xCC0D121C.toInt()
            INPUT_BORDER = 0x26FFFFFF
            INPUT_BORDER_FOCUS = 0xFF38BDF8.toInt()
            SWITCH_ON = 0xFF22C55E.toInt()
            SWITCH_OFF = 0xFF475569.toInt()
            SLIDER_TRACK_BG = 0x66475569
            SLIDER_THUMB = 0xFFF8FAFC.toInt()
            KEYCAP_HINT_BG = 0xFF1E293B.toInt()
            KEYCAP_HINT_BORDER = 0x44FFFFFF
            DIVIDER = 0x18FFFFFF
            SCROLLBAR_TRACK = 0x18FFFFFF
            SCROLLBAR_THUMB = 0x44FFFFFF
            SCROLLBAR_THUMB_ACTIVE = 0xCC38BDF8.toInt()

            TEXT_PRIMARY = 0xFFF8FAFC.toInt()
            TEXT_SECONDARY = 0xFFCBD5E1.toInt()
            TEXT_MUTED = 0xFF94A3B8.toInt()
            TEXT_DISABLED = 0xFF64748B.toInt()

            RADIAL_SLICE_BG = 0xC60D1117.toInt()
            RADIAL_SLICE_GROUP_BG = 0xCC12162A.toInt()
            RADIAL_SLICE_IGNORED_BG = 0xC41D1712.toInt()
            RADIAL_SLICE_HOVER = 0xDA172A45.toInt()
            RADIAL_SLICE_GROUP_HOVER = 0xDF231B45.toInt()
            RADIAL_HUB_BG = 0xF20D192B.toInt()
            RADIAL_DIVIDER = 0x66334155
            RADIAL_OUTER_RING = 0x3AFFFFFF

            CYAN_ACCENT = 0xFF38BDF8.toInt()
            CYAN_FILL_SOFT = 0x2838BDF8
            CYAN_FILL_HOVER = 0x4238BDF8
            CYAN_BORDER = 0x7738BDF8
            CYAN_TEXT = 0xFFBAE6FD.toInt()

            SECONDARY_ACCENT = 0xFFA855F7.toInt()
            SECONDARY_FILL_SOFT = 0x2EA855F7
            SECONDARY_BORDER = 0x7EC084FC
            SECONDARY_TEXT = 0xFFE9D5FF.toInt()

            KEYCAP_FREE_TOP = 0xCC161E2E.toInt()
            KEYCAP_FREE_HOVER = 0xE6222E44.toInt()
            KEYCAP_FREE_BORDER = 0x26FFFFFF
            KEYCAP_FREE_BORDER_HOVER = 0x6694A3B8
            KEYCAP_FREE_SKIRT = 0xFF0A0F1A.toInt()

            KEYCAP_IN_USE_TOP = 0xCC102B2F.toInt()
            KEYCAP_IN_USE_HOVER = 0xE6153C41.toInt()
            KEYCAP_IN_USE_BORDER = 0x662DD4BF
            KEYCAP_IN_USE_BORDER_HOVER = 0xAA5EEAD4.toInt()
            KEYCAP_IN_USE_SKIRT = 0xFF091B1E.toInt()

            KEYCAP_CONFLICT_TOP = 0xCC33151B.toInt()
            KEYCAP_CONFLICT_HOVER = 0xE64B1B24.toInt()
            KEYCAP_CONFLICT_BORDER = 0x78EF4444
            KEYCAP_CONFLICT_BORDER_HOVER = 0xCCF87171.toInt()
            KEYCAP_CONFLICT_SKIRT = 0xFF1F0B0F.toInt()

            KEYCAP_MOD_TOP = 0xCC27153D.toInt()
            KEYCAP_MOD_HOVER = 0xE6391E5A.toInt()
            KEYCAP_MOD_BORDER = 0x78A855F7
            KEYCAP_MOD_BORDER_HOVER = 0xCCD8B4FE.toInt()
            KEYCAP_MOD_SKIRT = 0xFF170B26.toInt()
            return
        }

        // Dynamic palette derivation for custom & themed biomes
        val bgDark = ThemeColorUtils.darken(bgRgb, 0.24f)
        val bgDeep = ThemeColorUtils.darken(bgRgb, 0.16f)
        val bgPopup = ThemeColorUtils.mixRgb(0.06f, bgRgb, accent)
        val cardBase = ThemeColorUtils.lighten(bgRgb, 0.06f)
        val cardHover = ThemeColorUtils.mixRgb(0.16f, cardBase, accent)

        val scrimAlpha = (0.40f + opacity * 0.14f).coerceIn(0.36f, 0.58f)
        BACKDROP_SCRIM = ThemeColorUtils.withAlpha(bgDark, scrimAlpha)
        MODAL_SCRIM = ThemeColorUtils.withAlpha(bgDark, (scrimAlpha + 0.08f).coerceIn(0.45f, 0.68f))

        PANEL_BG = ThemeColorUtils.withAlpha(bgRgb, opacity)
        SUBPANEL_BG = ThemeColorUtils.withAlpha(ThemeColorUtils.lighten(bgRgb, 0.04f), (opacity * 0.78f).coerceIn(0.24f, 0.86f))
        SUBPANEL_BORDER = ThemeColorUtils.withAlpha(border, (borderAlpha * 0.85f).coerceIn(0.08f, 0.75f))
        PANEL_BG_DEEP = ThemeColorUtils.withAlpha(bgDeep, (opacity + 0.05f).coerceIn(0.20f, 1.0f))
        PANEL_BG_POPUP = ThemeColorUtils.withAlpha(bgPopup, (opacity + 0.08f).coerceIn(0.35f, 0.96f))

        PANEL_BORDER = ThemeColorUtils.withAlpha(border, borderAlpha)
        PANEL_BORDER_SUBTLE = ThemeColorUtils.withAlpha(border, (borderAlpha * 0.72f).coerceIn(0.05f, 0.80f))
        PANEL_TOP_HIGHLIGHT = ThemeColorUtils.withAlpha(ThemeColorUtils.mixRgb(0.35f, border, accent), (borderAlpha * 0.65f).coerceIn(0.06f, 0.25f))

        CARD_BG = ThemeColorUtils.withAlpha(cardBase, (opacity * 0.88f).coerceIn(0.22f, 0.92f))
        CARD_BG_SOFT = ThemeColorUtils.withAlpha(cardBase, (opacity * 0.78f).coerceIn(0.15f, 0.88f))
        CARD_BG_HOVER = ThemeColorUtils.withAlpha(cardHover, (opacity + 0.06f).coerceIn(0.28f, 0.96f))
        CARD_ACTIVE_BG = ThemeColorUtils.withAlpha(accent, 0.20f)
        CARD_ACTIVE_BORDER = ThemeColorUtils.withAlpha(accent, 1.0f)
        CARD_BORDER = ThemeColorUtils.withAlpha(border, (borderAlpha * 0.95f).coerceIn(0.10f, 0.80f))
        CARD_BORDER_HOVER = ThemeColorUtils.withAlpha(ThemeColorUtils.mixRgb(0.65f, border, accent), (borderAlpha * 1.65f).coerceIn(0.28f, 0.95f))

        INPUT_BG = ThemeColorUtils.withAlpha(bgDark, (opacity * 0.88f).coerceIn(0.22f, 0.92f))
        INPUT_BORDER = ThemeColorUtils.withAlpha(border, (borderAlpha * 0.95f).coerceIn(0.12f, 0.75f))
        INPUT_BORDER_FOCUS = ThemeColorUtils.withAlpha(accent, 0.95f)
        SWITCH_ON = 0xFF22C55E.toInt()
        SWITCH_OFF = 0xFF475569.toInt()
        SLIDER_TRACK_BG = 0x66475569
        SLIDER_THUMB = ThemeColorUtils.withAlpha(text, 1.0f)
        KEYCAP_HINT_BG = ThemeColorUtils.withAlpha(ThemeColorUtils.lighten(bgRgb, 0.08f), 0.95f)
        KEYCAP_HINT_BORDER = ThemeColorUtils.withAlpha(border, 0.27f)
        DIVIDER = ThemeColorUtils.withAlpha(border, (borderAlpha * 0.68f).coerceIn(0.06f, 0.40f))
        SCROLLBAR_TRACK = ThemeColorUtils.withAlpha(border, 0.10f)
        SCROLLBAR_THUMB = ThemeColorUtils.withAlpha(border, 0.27f)
        SCROLLBAR_THUMB_ACTIVE = ThemeColorUtils.withAlpha(accent, 0.85f)

        TEXT_PRIMARY = text
        TEXT_SECONDARY = ThemeColorUtils.mixRgb(0.32f, text, muted)
        TEXT_MUTED = muted
        TEXT_DISABLED = ThemeColorUtils.mixRgb(0.55f, muted, bgRgb)

        val sliceHoverRgb = ThemeColorUtils.mixRgb(0.26f, bgRgb, accent)
        val groupBgRgb = ThemeColorUtils.mixRgb(0.12f, bgRgb, secondary)
        val groupHoverRgb = ThemeColorUtils.mixRgb(0.28f, bgRgb, secondary)
        val hubBgRgb = ThemeColorUtils.mixRgb(0.18f, bgDeep, accent)
        val radialAlpha = opacity.coerceIn(0.20f, 0.96f)
        val radialHoverAlpha = (opacity + 0.12f).coerceIn(0.30f, 0.98f)
        RADIAL_SLICE_BG = ThemeColorUtils.withAlpha(bgRgb, radialAlpha)
        RADIAL_SLICE_GROUP_BG = ThemeColorUtils.withAlpha(groupBgRgb, (radialAlpha + 0.03f).coerceIn(0.22f, 0.96f))
        RADIAL_SLICE_IGNORED_BG = ThemeColorUtils.withAlpha(ThemeColorUtils.mixRgb(0.18f, bgRgb, AMBER_ACCENT), (radialAlpha * 0.96f).coerceIn(0.20f, 0.94f))
        RADIAL_SLICE_HOVER = ThemeColorUtils.withAlpha(sliceHoverRgb, radialHoverAlpha)
        RADIAL_SLICE_GROUP_HOVER = ThemeColorUtils.withAlpha(groupHoverRgb, radialHoverAlpha)
        RADIAL_HUB_BG = ThemeColorUtils.withAlpha(hubBgRgb, (opacity + 0.15f).coerceIn(0.35f, 0.97f))
        RADIAL_DIVIDER = ThemeColorUtils.withAlpha(ThemeColorUtils.mixRgb(0.55f, border, muted), (borderAlpha * 0.95f).coerceIn(0.16f, 0.65f))
        RADIAL_OUTER_RING = ThemeColorUtils.withAlpha(ThemeColorUtils.mixRgb(0.40f, border, accent), (borderAlpha * 1.15f).coerceIn(0.22f, 0.82f))

        CYAN_ACCENT = accent
        CYAN_FILL_SOFT = ThemeColorUtils.withAlpha(accent, 0.17f)
        CYAN_FILL_HOVER = ThemeColorUtils.withAlpha(accent, 0.28f)
        CYAN_BORDER = ThemeColorUtils.withAlpha(accent, 0.52f)
        CYAN_TEXT = ThemeColorUtils.lighten(accent, 0.56f)

        SECONDARY_ACCENT = secondary
        SECONDARY_FILL_SOFT = ThemeColorUtils.withAlpha(secondary, 0.18f)
        SECONDARY_BORDER = ThemeColorUtils.withAlpha(secondary, 0.52f)
        SECONDARY_TEXT = ThemeColorUtils.lighten(secondary, 0.56f)

        // Keycaps follow panel background + opacity + accent
        val keyFreeTop = ThemeColorUtils.lighten(bgRgb, 0.08f)
        val keyFreeHover = ThemeColorUtils.lighten(bgRgb, 0.16f)
        val keyFreeSkirt = ThemeColorUtils.darken(bgRgb, 0.34f)
        KEYCAP_FREE_TOP = ThemeColorUtils.withAlpha(keyFreeTop, opacity)
        KEYCAP_FREE_HOVER = ThemeColorUtils.withAlpha(keyFreeHover, (opacity + 0.10f).coerceIn(0.28f, 0.96f))
        KEYCAP_FREE_BORDER = ThemeColorUtils.withAlpha(border, (borderAlpha * 1.05f).coerceIn(0.14f, 0.65f))
        KEYCAP_FREE_BORDER_HOVER = ThemeColorUtils.withAlpha(ThemeColorUtils.mixRgb(0.5f, border, accent), 0.60f)
        KEYCAP_FREE_SKIRT = ThemeColorUtils.withAlpha(keyFreeSkirt, (opacity + 0.15f).coerceIn(0.45f, 1.0f))

        val inUseAccent = ThemeColorUtils.mixRgb(0.40f, accent, TEAL_ACCENT)
        val keyInUseTop = ThemeColorUtils.mixRgb(0.22f, bgRgb, inUseAccent)
        val keyInUseHover = ThemeColorUtils.mixRgb(0.32f, bgRgb, inUseAccent)
        val keyInUseSkirt = ThemeColorUtils.darken(keyInUseTop, 0.35f)
        KEYCAP_IN_USE_TOP = ThemeColorUtils.withAlpha(keyInUseTop, (opacity + 0.04f).coerceIn(0.24f, 0.95f))
        KEYCAP_IN_USE_HOVER = ThemeColorUtils.withAlpha(keyInUseHover, (opacity + 0.12f).coerceIn(0.32f, 0.98f))
        KEYCAP_IN_USE_BORDER = ThemeColorUtils.withAlpha(inUseAccent, 0.45f)
        KEYCAP_IN_USE_BORDER_HOVER = ThemeColorUtils.withAlpha(ThemeColorUtils.lighten(inUseAccent, 0.3f), 0.72f)
        KEYCAP_IN_USE_SKIRT = ThemeColorUtils.withAlpha(keyInUseSkirt, (opacity + 0.15f).coerceIn(0.45f, 1.0f))

        val keyConflictTop = ThemeColorUtils.mixRgb(0.24f, bgRgb, RED_ACCENT)
        val keyConflictHover = ThemeColorUtils.mixRgb(0.36f, bgRgb, RED_ACCENT)
        KEYCAP_CONFLICT_TOP = ThemeColorUtils.withAlpha(keyConflictTop, (opacity + 0.05f).coerceIn(0.28f, 0.95f))
        KEYCAP_CONFLICT_HOVER = ThemeColorUtils.withAlpha(keyConflictHover, (opacity + 0.12f).coerceIn(0.35f, 0.98f))
        KEYCAP_CONFLICT_BORDER = 0x78EF4444
        KEYCAP_CONFLICT_BORDER_HOVER = 0xCCF87171.toInt()
        KEYCAP_CONFLICT_SKIRT = ThemeColorUtils.withAlpha(ThemeColorUtils.darken(keyConflictTop, 0.36f), (opacity + 0.15f).coerceIn(0.50f, 1.0f))

        val keyModTop = ThemeColorUtils.mixRgb(0.24f, bgRgb, PURPLE_ACCENT)
        val keyModHover = ThemeColorUtils.mixRgb(0.35f, bgRgb, PURPLE_ACCENT)
        KEYCAP_MOD_TOP = ThemeColorUtils.withAlpha(keyModTop, (opacity + 0.05f).coerceIn(0.28f, 0.95f))
        KEYCAP_MOD_HOVER = ThemeColorUtils.withAlpha(keyModHover, (opacity + 0.12f).coerceIn(0.35f, 0.98f))
        KEYCAP_MOD_BORDER = 0x78A855F7
        KEYCAP_MOD_BORDER_HOVER = 0xCCD8B4FE.toInt()
        KEYCAP_MOD_SKIRT = ThemeColorUtils.withAlpha(ThemeColorUtils.darken(keyModTop, 0.36f), (opacity + 0.15f).coerceIn(0.50f, 1.0f))
    }

    fun formatAlphaPercent(opacity: Float = PANEL_OPACITY): String {
        return "${(opacity.coerceIn(0.15f, 1.0f) * 100f).roundToInt()}%"
    }
}
