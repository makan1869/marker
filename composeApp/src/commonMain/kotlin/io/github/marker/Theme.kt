package io.github.marker

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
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
        background = Color(0xFFF7F1E3),
        onBackground = Color(0xFF3B3229),
        surface = Color(0xFFF7F1E3),
        onSurface = Color(0xFF3B3229),
        surfaceVariant = Color(0xFFEDE4D0),
        onSurfaceVariant = Color(0xFF6B5E4F),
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
        background = Color(0xFF1F1B16),
        onBackground = Color(0xFFE8DFCF),
        surface = Color(0xFF1F1B16),
        onSurface = Color(0xFFE8DFCF),
        surfaceVariant = Color(0xFF2C261F),
        onSurfaceVariant = Color(0xFFB8AC98),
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

/** Document text (display, headline, title, body) is set in a serif face; UI labels keep the default sans. */
private val PaperTypography =
    Typography().run {
        fun TextStyle.serif() = copy(fontFamily = FontFamily.Serif)
        copy(
            displayLarge = displayLarge.serif(),
            displayMedium = displayMedium.serif(),
            displaySmall = displaySmall.serif(),
            headlineLarge = headlineLarge.serif(),
            headlineMedium = headlineMedium.serif(),
            headlineSmall = headlineSmall.serif(),
            titleLarge = titleLarge.serif(),
            titleMedium = titleMedium.serif(),
            titleSmall = titleSmall.serif(),
            bodyLarge = bodyLarge.serif(),
            bodyMedium = bodyMedium.serif(),
            bodySmall = bodySmall.serif(),
        )
    }

/** Paper-like Material 3 theme that follows the system light/dark setting. */
@Composable
fun MarkerTheme(content: @Composable () -> Unit) {
    val colors = if (isSystemInDarkTheme()) NightPaperColors else PaperColors
    MaterialTheme(colorScheme = colors, typography = PaperTypography) {
        Surface(color = MaterialTheme.colorScheme.background, content = content)
    }
}
