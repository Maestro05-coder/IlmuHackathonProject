package com.ilmu.photocleaner.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Black + navy "instrument panel" scheme (UI-test restyle, Dec 2026).
 *
 * WHY one dark scheme: the brief is a true-black background with navy
 * surfaces — there is no sensible light variant, so the app is dark-only
 * and the system light setting is ignored (see Theme.kt).
 *
 * Contrast rules after feedback round 1 ("too bluey, too conflicting"):
 * - Surfaces are NEAR-black neutrals, not navy — blue panels everywhere
 *   made the whole screen read blue. Navy survives only as subdued
 *   secondary containers (badges, tonal buttons) and border tints.
 * - Primary is near-WHITE, so filled buttons, big numbers, and icons are
 *   white-on-black: high contrast, no color conflict.
 * - Blue accent lives only in tertiary (progress/links) — one hue, used
 *   sparingly.
 *
 * Error red is semantic (delete), not part of the look.
 */
val TerminalColorScheme = androidx.compose.material3.darkColorScheme(
    // WHY near-white primary: filled buttons, photo count, row icons — the
    // elements that used to be blue and fought each other. White on black
    // is the strongest contrast available.
    primary = Color(0xFFE8EEF7),
    onPrimary = Color(0xFF0A0E14),
    primaryContainer = Color(0xFF1B2B45),
    onPrimaryContainer = Color(0xFFC9D8F0),

    // Muted steel — tonal buttons and secondary emphasis.
    secondary = Color(0xFF8FA3C4),
    onSecondary = Color(0xFF0A0E14),
    secondaryContainer = Color(0xFF152238),
    onSecondaryContainer = Color(0xFFC9D8F0),

    // The one true blue accent, used sparingly.
    tertiary = Color(0xFF5B8DEF),
    onTertiary = Color(0xFF000A1F),
    tertiaryContainer = Color(0xFF12274A),
    onTertiaryContainer = Color(0xFFB7CCF0),

    // True black background; near-black neutral surfaces with the barest
    // navy hint so panels separate from the background without tinting
    // the whole screen blue.
    background = Color(0xFF000000),
    onBackground = Color(0xFFE8EEF7),
    surface = Color(0xFF0A0E14),
    onSurface = Color(0xFFE8EEF7),
    surfaceVariant = Color(0xFF10161F),
    onSurfaceVariant = Color(0xFF8B94A3),
    surfaceContainerLowest = Color(0xFF050709),
    surfaceContainerLow = Color(0xFF0A0E14),
    surfaceContainer = Color(0xFF0A0E14),
    surfaceContainerHigh = Color(0xFF10161F),
    surfaceContainerHighest = Color(0xFF1A2230),

    // 1dp borders and dividers.
    outline = Color(0xFF232B38),
    outlineVariant = Color(0xFF1A2230),

    // Inverse roles: snackbars and similar insets stay legible.
    inverseSurface = Color(0xFFE8EEF7),
    inverseOnSurface = Color(0xFF0A0E14),
    inversePrimary = Color(0xFF5B8DEF),

    // Delete semantics only.
    error = Color(0xFFE2574C),
    onError = Color(0xFF1A0000),
    errorContainer = Color(0xFF3A1410),
    onErrorContainer = Color(0xFFFFD9D5),
)
