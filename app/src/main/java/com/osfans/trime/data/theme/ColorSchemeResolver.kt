/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.theme

/**
 * Pure scheme-selection logic: picks the active color scheme from the
 * selected scheme id, the follow-system-day-night preference and the current
 * night state. Extracted from ColorManager so it is unit-testable.
 */
internal object ColorSchemeResolver {
    private const val DEFAULT_SCHEME = "default"
    private const val LIGHT_SCHEME_KEY = "light_scheme"
    private const val DARK_SCHEME_KEY = "dark_scheme"

    /**
     * An explicit selection is kept until the user picks another one, also
     * across mode switches and restarts: only a scheme declaring day/night
     * links follows the mode, and a link pointing nowhere falls back to the
     * scheme itself.
     *
     * @param schemes color schemes of a theme that is known to be usable;
     *   [ThemeLoader] refuses a theme declaring none, so this map is never empty.
     * @return the colors of the scheme in use
     */
    fun resolve(
        schemes: PresetColorSchemes,
        selectedSchemeId: String,
        followSystemDayNight: Boolean,
        isNightMode: Boolean,
    ): ColorScheme {
        require(schemes.isNotEmpty()) { "The theme defines no color scheme" }
        fun scheme(id: String): ColorScheme? = schemes[id]
        fun linkedScheme(source: ColorScheme): ColorScheme? {
            val linkKey = if (isNightMode) DARK_SCHEME_KEY else LIGHT_SCHEME_KEY
            return source[linkKey]?.let { scheme(it) }
        }
        val defaultScheme = scheme(DEFAULT_SCHEME) ?: schemes.values.first()
        if (!followSystemDayNight) {
            return scheme(selectedSchemeId) ?: defaultScheme
        }
        val selected = scheme(selectedSchemeId) ?: return linkedScheme(defaultScheme) ?: defaultScheme
        val lightSchemeId = selected[LIGHT_SCHEME_KEY]
        val darkSchemeId = selected[DARK_SCHEME_KEY]
        return when {
            lightSchemeId != null && darkSchemeId != null ->
                // Both are set: pick by the current mode.
                scheme(if (isNightMode) darkSchemeId else lightSchemeId)
                    ?: linkedScheme(defaultScheme)
                    ?: selected

            lightSchemeId != null ->
                // Light scheme only: this is a dark scheme.
                if (isNightMode) selected else scheme(lightSchemeId) ?: selected

            darkSchemeId != null ->
                // Dark scheme only: this is a light scheme.
                if (isNightMode) scheme(darkSchemeId) ?: selected else selected

            // No links: the scheme is its own light and dark variant, so an
            // explicit choice is kept instead of following the default scheme.
            else -> selected
        }
    }

    /**
     * The schemes worth offering in a picker. When the user follows the
     * system day/night mode, only schemes matching the current mode are
     * listed (picking one still records it, and its day/night link takes
     * over when the mode flips); otherwise every scheme is listed.
     *
     * A scheme counts as dark when another scheme links to it as its
     * dark variant or it only declares a light variant, and vice versa.
     * Schemes with no usable link information (most legacy themes) are
     * classified by the luminance of their background color; schemes
     * that cannot be classified at all stay visible in both modes.
     */
    fun visibleSchemes(
        schemes: PresetColorSchemes,
        followSystemDayNight: Boolean,
        isNightMode: Boolean,
    ): PresetColorSchemes {
        if (!followSystemDayNight) return schemes
        val darkIds = schemes.values.mapNotNull { it[DARK_SCHEME_KEY] }.toSet()
        val lightIds = schemes.values.mapNotNull { it[LIGHT_SCHEME_KEY] }.toSet()

        fun isDark(id: String, scheme: ColorScheme): Boolean? = when {
            id in darkIds && id !in lightIds -> true
            id in lightIds && id !in darkIds -> false
            scheme[LIGHT_SCHEME_KEY] != null && scheme[DARK_SCHEME_KEY] == null -> true
            scheme[DARK_SCHEME_KEY] != null && scheme[LIGHT_SCHEME_KEY] == null -> false
            else -> backgroundLuminance(scheme)?.let { it < 0.5 }
        }

        val visible = schemes.filter { (id, scheme) ->
            isDark(id, scheme)?.let { it == isNightMode } ?: true
        }
        // Never leave the picker empty because every scheme classified
        // into the other mode.
        return visible.ifEmpty { schemes }
    }

    /** Relative luminance (0..1) of a scheme background, or null if unparseable. */
    private fun backgroundLuminance(scheme: ColorScheme): Double? {
        val raw = scheme["back_color"] ?: scheme["keyboard_back_color"] ?: return null
        val argb = parseArgb(raw) ?: return null
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
    }

    private fun parseArgb(raw: String): Long? {
        val value = raw.trim()
        value.toLongOrNull()?.let { return it }
        val hex = value.removePrefix("#").removePrefix("0x").removePrefix("0X")
        if (hex.isEmpty() || hex.any { it !in "0123456789abcdefABCDEF" }) return null
        return hex.toLongOrNull(16)
    }
}
