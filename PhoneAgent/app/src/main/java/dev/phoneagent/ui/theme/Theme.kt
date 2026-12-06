package dev.phoneagent.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val CradelColors = darkColorScheme(
    primary = Color(0xFFFFA13B),
    onPrimary = Color(0xFF241102),
    primaryContainer = Color(0xFF542809),
    onPrimaryContainer = Color(0xFFFFDFC0),
    secondary = Color(0xFFFFD179),
    onSecondary = Color(0xFF261800),
    tertiary = Color(0xFFE7A26C),
    background = Color(0xFF080705),
    onBackground = Color(0xFFF4EDE4),
    surface = Color(0xFF15110D),
    onSurface = Color(0xFFF4EDE4),
    surfaceVariant = Color(0xFF251B12),
    onSurfaceVariant = Color(0xFFB9A58E),
    error = Color(0xFFFF9C8F),
    onError = Color(0xFF350F0A)
)

/** CRADEL's ember-toned holographic palette is stable across Android versions. */
@Composable
fun PhoneAgentTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = CradelColors, content = content)
}
