package gridfox.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val GridFoxLightColors = lightColorScheme(
    primary = Color(0xFF216A57),
    onPrimary = Color(0xFFFFFFFF),
    secondary = Color(0xFF8A5A00),
    onSecondary = Color(0xFFFFFFFF),
    tertiary = Color(0xFF00687A),
    background = Color(0xFFF5F1E6),
    surface = Color(0xFFFFFBF4),
    surfaceVariant = Color(0xFFE6E4D7),
    onSurface = Color(0xFF1A1C19),
    onSurfaceVariant = Color(0xFF40483F),
)

private val GridFoxDarkColors = darkColorScheme(
    primary = Color(0xFF72D1B2),
    secondary = Color(0xFFF1B250),
    tertiary = Color(0xFF78D1E7),
    background = Color(0xFF111614),
    surface = Color(0xFF18201C),
    surfaceVariant = Color(0xFF243029),
    onSurface = Color(0xFFE7F0EA),
    onSurfaceVariant = Color(0xFFB4C2B6),
)

@Composable
fun GridFoxTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (androidx.compose.foundation.isSystemInDarkTheme()) GridFoxDarkColors else GridFoxLightColors,
        content = content,
    )
}
