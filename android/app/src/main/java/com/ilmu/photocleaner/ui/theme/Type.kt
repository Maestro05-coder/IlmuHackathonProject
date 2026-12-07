package com.ilmu.photocleaner.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.ilmu.photocleaner.R

/**
 * JetBrains Mono as the single family — weights carry hierarchy, no second
 * typeface. Sizes stay sp-based so system font scaling still works.
 * License: SIL OFL 1.1 (docs/licenses/jetbrains-mono-OFL.txt).
 */
val JetBrainsMono = FontFamily(
    Font(R.font.jetbrainsmono_regular, FontWeight.Normal),
    Font(R.font.jetbrainsmono_medium, FontWeight.Medium),
    Font(R.font.jetbrainsmono_semibold, FontWeight.SemiBold),
    Font(R.font.jetbrainsmono_bold, FontWeight.Bold),
    Font(R.font.jetbrainsmono_extrabold, FontWeight.ExtraBold),
)

/** Default M3 type scale, re-set in JetBrains Mono. */
private val Defaults = Typography()

private fun TextStyle.mono(): TextStyle = copy(fontFamily = JetBrainsMono)

val Typography = Typography(
    displayLarge = Defaults.displayLarge.mono(),
    displayMedium = Defaults.displayMedium.mono(),
    displaySmall = Defaults.displaySmall.mono(),
    headlineLarge = Defaults.headlineLarge.mono(),
    headlineMedium = Defaults.headlineMedium.mono(),
    headlineSmall = Defaults.headlineSmall.mono(),
    titleLarge = Defaults.titleLarge.mono(),
    titleMedium = Defaults.titleMedium.mono(),
    titleSmall = Defaults.titleSmall.mono(),
    bodyLarge = Defaults.bodyLarge.mono(),
    bodyMedium = Defaults.bodyMedium.mono(),
    bodySmall = Defaults.bodySmall.mono(),
    labelLarge = Defaults.labelLarge.mono(),
    labelMedium = Defaults.labelMedium.mono(),
    labelSmall = Defaults.labelSmall.mono(),
)
