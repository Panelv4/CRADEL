package dev.phoneagent.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Quiet dark studio palette — amber used as a signal, not a wallpaper. */
object Cradel {
    val Bg = Color(0xFF0B0C0F)
    val Surface = Color(0xFF14161B)
    val Surface2 = Color(0xFF1C1F26)
    val Line = Color(0xFF2A2E36)
    val Amber = Color(0xFFE8A04A)
    val AmberDim = Color(0xFFB87528)
    val Gold = Color(0xFFFFD9A0)
    val Text = Color(0xFFF3F0EA)
    val Muted = Color(0xFF8E8A82)
    val Danger = Color(0xFFFF8A80)
    val Ok = Color(0xFF8FCB9B)

    // Companion-interface palette (approved visual concept): pitch black, purple accents,
    // and the orange-to-blue branding gradient. The older tokens above keep every other
    // screen's quiet-dark-studio look untouched.
    val PitchBlack = Color(0xFF000000)
    val Purple = Color(0xFF8B5CF6)
    val PurpleDeep = Color(0xFF6D3BD1)
    val PurpleSoft = Color(0xFFC4B5FD)
    val PurpleLine = Color(0xFF3B2D63)
    val Orange = Color(0xFFFF8A3D)
    val Blue = Color(0xFF4DA3FF)
}

private val CradelColors = darkColorScheme(
    primary = Cradel.Amber,
    onPrimary = Color(0xFF1A1208),
    primaryContainer = Color(0xFF3A2A16),
    onPrimaryContainer = Cradel.Gold,
    secondary = Cradel.Gold,
    onSecondary = Color(0xFF1A140C),
    background = Cradel.Bg,
    onBackground = Cradel.Text,
    surface = Cradel.Surface,
    onSurface = Cradel.Text,
    surfaceVariant = Cradel.Surface2,
    onSurfaceVariant = Cradel.Muted,
    outline = Cradel.Line,
    error = Cradel.Danger,
    onError = Color(0xFF2A0C0A),
)

private val CradelType = Typography(
    headlineSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 22.sp, letterSpacing = (-0.3).sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 20.sp, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 16.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 13.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, letterSpacing = 0.4.sp),
)

@Composable
fun PhoneAgentTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = CradelColors, typography = CradelType, content = content)
}
