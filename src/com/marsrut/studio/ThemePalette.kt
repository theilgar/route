package com.marsrut.studio

import android.graphics.*

/** Active Dark / Light color palette applied consistently across native views and modals. */
data class ThemePalette(
    val isDark: Boolean,
    val bg: Int,
    val surface: Int,
    val card: Int,
    val cardElevated: Int,
    val border: Int,
    val text: Int,
    val textMuted: Int,
    val accent: Int,
    val accentDark: Int,
    val accentSoft: Int,
    val danger: Int,
    val dangerSoft: Int,
    val warning: Int,
    val warningSoft: Int,
    val info: Int,
    val infoSoft: Int,
    val purple: Int,
    val purpleSoft: Int,
    val ripple: Int,
    val overlayScrim: Int
) {
    companion object {
        /** Wallpaper accents (Material You) for light/dark; 0 = use the built-in emerald. */
        var dynamicAccentLight: Int = 0
        var dynamicAccentDark: Int = 0
        /** Pure-black variant of the dark palette (set from UiConfig.amoled). */
        var amoled: Boolean = false

        /** Last computed palette with the inputs it was built from (swapped atomically). */
        private class Cached(val theme: String, val amoled: Boolean, val dynL: Int, val dynD: Int, val palette: ThemePalette)
        @Volatile private var cached: Cached? = null

        /**
         * Bright accent for live map overlays (position dot, heading cone): the dark-theme accent,
         * so it stays vivid on map tiles in both themes; the wallpaper color when Material You is on.
         */
        val mapAccent: Int get() = if (dynamicAccentDark != 0) dynamicAccentDark else baseOf("dark").accent

        /** Palette for [themeName] and the current amoled / Material You settings; cached. */
        fun of(themeName: String): ThemePalette {
            val c = cached
            if (c != null && c.theme == themeName && c.amoled == amoled &&
                c.dynL == dynamicAccentLight && c.dynD == dynamicAccentDark) return c.palette
            val p = build(themeName)
            cached = Cached(themeName, amoled, dynamicAccentLight, dynamicAccentDark, p)
            return p
        }

        private fun build(themeName: String): ThemePalette {
            val base = baseOf(themeName).let { if (it.isDark && amoled) it.toAmoled() else it }
            val dyn = if (base.isDark) dynamicAccentDark else dynamicAccentLight
            if (dyn == 0) return base
            // Soft tint = accent blended ~20% over the card surface.
            fun mix(a: Int, b: Int, t: Float) = Color.rgb(
                (Color.red(a) * t + Color.red(b) * (1 - t)).toInt(),
                (Color.green(a) * t + Color.green(b) * (1 - t)).toInt(),
                (Color.blue(a) * t + Color.blue(b) * (1 - t)).toInt()
            )
            return base.copy(
                accent = dyn,
                accentDark = UiKit.shade(dyn, -0.2f),
                accentSoft = mix(dyn, base.card, if (base.isDark) 0.22f else 0.16f)
            )
        }

        /**
         * AMOLED: background and panels pure black (pixels off), cards neutral near-black so they
         * still separate from the background; no blue tint. Accent and status colors unchanged.
         */
        private fun ThemePalette.toAmoled(): ThemePalette = copy(
            bg = 0xFF000000.toInt(),
            surface = 0xFF000000.toInt(),
            card = 0xFF0B0B0F.toInt(),
            cardElevated = 0xFF15151B.toInt(),
            border = 0xFF26262E.toInt(),
            text = 0xFFF4F4F5.toInt(),
            textMuted = 0xFFA1A1AA.toInt(),
            overlayScrim = 0xCC000000.toInt()
        )

        private fun baseOf(themeName: String): ThemePalette {
            return if (themeName == "light") {
                ThemePalette(
                    isDark = false,
                    bg = 0xFFF4F6FA.toInt(),
                    surface = UiKit.WHITE,
                    card = UiKit.WHITE,
                    cardElevated = 0xFFEEF2F7.toInt(),
                    border = 0xFFE2E8F0.toInt(),
                    text = 0xFF0F172A.toInt(),
                    textMuted = 0xFF475569.toInt(),
                    accent = 0xFF047857.toInt(),
                    accentDark = 0xFF065F46.toInt(),
                    accentSoft = 0xFFD1FAE5.toInt(),
                    danger = 0xFFB91C1C.toInt(),
                    dangerSoft = 0xFFFEE2E2.toInt(),
                    warning = 0xFFB45309.toInt(),
                    warningSoft = 0xFFFEF3C7.toInt(),
                    info = 0xFF0369A1.toInt(),
                    infoSoft = 0xFFE0F2FE.toInt(),
                    purple = 0xFF7C3AED.toInt(),
                    purpleSoft = 0xFFEDE9FE.toInt(),
                    ripple = 0x1A0F172A,
                    overlayScrim = 0xAA0F172A.toInt()
                )
            } else {
                ThemePalette(
                    isDark = true,
                    bg = 0xFF070C17.toInt(),
                    surface = 0xFF0F1727.toInt(),
                    card = 0xFF141E33.toInt(),
                    cardElevated = 0xFF1B2741.toInt(),
                    border = 0xFF25324D.toInt(),
                    text = 0xFFF1F5F9.toInt(),
                    textMuted = 0xFF94A3B8.toInt(),
                    accent = 0xFF10B981.toInt(),
                    accentDark = 0xFF059669.toInt(),
                    accentSoft = 0xFF133A3A.toInt(),
                    danger = 0xFFEF4444.toInt(),
                    dangerSoft = 0xFF3B1822.toInt(),
                    warning = 0xFFF59E0B.toInt(),
                    warningSoft = 0xFF3D2C14.toInt(),
                    info = 0xFF38BDF8.toInt(),
                    infoSoft = 0xFF13334B.toInt(),
                    purple = 0xFF8B5CF6.toInt(),
                    purpleSoft = 0xFF2B214D.toInt(),
                    ripple = 0x33FFFFFF,
                    overlayScrim = 0xBB020617.toInt()
                )
            }
        }
    }
}

/** The app's type scale: every text size in the UI comes from here. */
enum class TextSize(val sp: Float) { MICRO(11f), CAPTION(12f), SMALL(13f), BODY(14f), LARGE(15f), TITLE(16f), HEADLINE(18f) }
