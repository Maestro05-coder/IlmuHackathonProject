package com.ilmu.photocleaner.ui.theme

import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

/**
 * Sharp corners everywhere: M3 components (buttons, cards, dialogs, chips,
 * snackbars) all resolve their shape from [Shapes], so one override here
 * squares the whole app.
 *
 * WHY CutCornerShape(0): Shapes requires CornerBasedShape, so a zero cut
 * stands in for RectangleShape and renders fully square.
 */
val AppShapes = Shapes(
    extraSmall = CutCornerShape(0.dp),
    small = CutCornerShape(0.dp),
    medium = CutCornerShape(0.dp),
    large = CutCornerShape(0.dp),
    extraLarge = CutCornerShape(0.dp),
)

@Composable
fun PhotoCleanerTheme(
    // Params kept for call-site compatibility but intentionally ignored.
    // WHY: the black/navy restyle is dark-only — dynamic color would
    // wallpaper-tint the palette away and the light scheme doesn't exist.
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = TerminalColorScheme,
        typography = Typography,
        shapes = AppShapes,
        content = content,
    )
}
