package com.ilmu.photocleaner.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Black + navy "instrument panel" scheme (UI-test restyle, Dec 2026).
 *
 * WHY one dark scheme: the brief is a true-black background with navy
 * surfaces — there is no sensible light variant, so the app is dark-only
 * and the system light setting is ignored (see Theme.kt).
 *
 * Error red is semantic (delete), not part of the look.
 */
val TerminalColorScheme = androidx.compose.material3.darkColorScheme(
    // Accent: navy-blue bright enough to read as text on black.
    primary = Color(0xFF5B8DEF),
    onPrimary = Color(0xFF000A1F),
    primaryContainer = Color(0xFF1E3A5F),
    onPrimaryContainer = Color(0xFFB7CCF0),

    secondary = Color(0xFF4A7BD0),
    onSecondary = Color(0xFF000A1F),
    secondaryContainer = Color(0xFF12274A),
    onSecondaryContainer = Color(0xFFB7CCF0),

    tertiary = Color(0xFF4A7BD0),
    onTertiary = Color(0xFF000A1F),
    tertiaryContainer = Color(0xFF12274A),
    onTertiaryContainer = Color(0xFFB7CCF0),

    // True black background, navy panels.
    background = Color(0xFF000000),
    onBackground = Color(0xFFE8EEF7),
    surface = Color(0xFF0B1B33),
    onSurface = Color(0xFFE8EEF7),
    surfaceVariant = Color(0xFF12274A),
    onSurfaceVariant = Color(0xFF8FA3C4),
    surfaceContainerLowest = Color(0xFF050D1A),
    surfaceContainerLow = Color(0xFF0B1B33),
    surfaceContainer = Color(0xFF0B1B33),
    surfaceContainerHigh = Color(0xFF12274A),
    surfaceContainerHighest = Color(0xFF1E3A5F),

    // 1dp borders and dividers.
    outline = Color(0xFF1E3A5F),
    outlineVariant = Color(0xFF1E3A5F),

    // Inverse roles: snackbars and similar insets stay legible.
    inverseSurface = Color(0xFFE8EEF7),
    inverseOnSurface = Color(0xFF0B1B33),
    inversePrimary = Color(0xFF5B8DEF),

    // Delete semantics only.
    error = Color(0xFFE2574C),
    onError = Color(0xFF1A0000),
    errorContainer = Color(0xFF3A1410),
    onErrorContainer = Color(0xFFFFD9D5),
)
