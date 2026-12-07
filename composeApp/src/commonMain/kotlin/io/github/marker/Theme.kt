package io.github.marker

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily

/** Cream paper with sepia ink; links in a deep Kotlin purple. */
private val PaperColors =
    lightColorScheme(
        primary = Color(0xFF6B42E0),
        onPrimary = Color(0xFFFFFBF2),
        primaryContainer = Color(0xFFE9E0FA),
        onPrimaryContainer = Color(0xFF2A1366),
        secondary = Color(0xFF8A6A45),
        onSecondary = Color(0xFFFFFBF2),
        secondaryContainer = Color(0xFFE9DCC4),
        onSecondaryContainer = Color(0xFF2E2418),
        tertiary = Color(0xFF9B4D3A),
        onTertiary = Color(0xFFFFFBF2),
        tertiaryContainer = Color(0xFFF5DDD3),
        onTertiaryContainer = Color(0xFF3D1409),
        error = Color(0xFFB0372B),
        onError = Color(0xFFFFFBF2),
        errorContainer = Color(0xFFF6DAD3),
        onErrorContainer = Color(0xFF410E07),
        background = Color(0xFFF7F1E3),
        onBackground = Color(0xFF3B3229),
        surface = Color(0xFFF7F1E3),
        onSurface = Color(0xFF3B3229),
        surfaceVariant = Color(0xFFEDE4D0),
        onSurfaceVariant = Color(0xFF6B5E4F),
        surfaceTint = Color(0xFF8A6A45),
        surfaceBright = Color(0xFFFBF7EE),
        surfaceDim = Color(0xFFE4DAC4),
        surfaceContainerLowest = Color(0xFFFBF7EE),
        surfaceContainerLow = Color(0xFFF3ECDC),
        surfaceContainer = Color(0xFFEFE7D5),
        surfaceContainerHigh = Color(0xFFEAE1CD),
        surfaceContainerHighest = Color(0xFFE4DAC4),
        inverseSurface = Color(0xFF3B3229),
        inverseOnSurface = Color(0xFFF7F1E3),
        inversePrimary = Color(0xFFB49BFF),
        outline = Color(0xFFA89A82),
        outlineVariant = Color(0xFFD9CDB4),
    )

/** The same paper by lamplight: warm charcoal with parchment-coloured text. */
private val NightPaperColors =
    darkColorScheme(
        primary = Color(0xFFB49BFF),
        onPrimary = Color(0xFF2A1366),
        primaryContainer = Color(0xFF4A2F9E),
        onPrimaryContainer = Color(0xFFE9E0FA),
        secondary = Color(0xFFCDB08A),
        onSecondary = Color(0xFF2E2418),
        secondaryContainer = Color(0xFF4A3B28),
        onSecondaryContainer = Color(0xFFF0E0C8),
        tertiary = Color(0xFFE3A08D),
        onTertiary = Color(0xFF4A1A0E),
        tertiaryContainer = Color(0xFF6B2E1F),
        onTertiaryContainer = Color(0xFFF5DDD3),
        error = Color(0xFFF2A496),
        onError = Color(0xFF5C1A10),
        errorContainer = Color(0xFF7A2A1E),
        onErrorContainer = Color(0xFFF6DAD3),
        background = Color(0xFF1F1B16),
        onBackground = Color(0xFFE8DFCF),
        surface = Color(0xFF1F1B16),
        onSurface = Color(0xFFE8DFCF),
        surfaceVariant = Color(0xFF2C261F),
        onSurfaceVariant = Color(0xFFB8AC98),
        surfaceTint = Color(0xFFCDB08A),
        surfaceBright = Color(0xFF3D362C),
        surfaceDim = Color(0xFF1F1B16),
        surfaceContainerLowest = Color(0xFF1A1612),
        surfaceContainerLow = Color(0xFF241F19),
        surfaceContainer = Color(0xFF28221C),
        surfaceContainerHigh = Color(0xFF2F2921),
        surfaceContainerHighest = Color(0xFF373027),
        inverseSurface = Color(0xFFE8DFCF),
        inverseOnSurface = Color(0xFF2C261F),
        inversePrimary = Color(0xFF6B42E0),
        outline = Color(0xFF7D705F),
        outlineVariant = Color(0xFF4A4136),
    )

/** The rendered document (headings, paragraphs, tables) is set in a serif face; the app's own UI keeps the default sans. */
val DocumentFontFamily: FontFamily = FontFamily.Serif

/** Paper-like Material 3 theme that follows the system light/dark setting. */
@Composable
fun MarkerTheme(content: @Composable () -> Unit) {
    val colors = if (isSystemInDarkTheme()) NightPaperColors else PaperColors
    MaterialTheme(colorScheme = colors) {
        Surface(color = MaterialTheme.colorScheme.background, content = content)
    }
}
