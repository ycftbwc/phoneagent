package dev.phoneagent.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val MidnightBg = Color(0xFF060A12)
val MidnightSurface = Color(0xFF0E1624)
val MidnightCard = Color(0xFF152033)
val MidnightBorder = Color(0xFF23324D)
val CyanAccent = Color(0xFF38BDF8)
val EmeraldSafe = Color(0xFF34D399)
val AmberWarn = Color(0xFFFBBF24)
val RoseRisk = Color(0xFFFB7185)
val TextPrimary = Color(0xFFF1F5F9)
val TextSecondary = Color(0xFF94A3B8)

private val PhoneAgentDarkColors = darkColorScheme(
    primary = CyanAccent,
    onPrimary = Color(0xFF041421),
    primaryContainer = Color(0xFF0D3A58),
    onPrimaryContainer = Color(0xFFE0F2FE),
    secondary = EmeraldSafe,
    onSecondary = Color(0xFF032117),
    secondaryContainer = Color(0xFF0C3B2E),
    onSecondaryContainer = Color(0xFFD1FAE5),
    tertiary = AmberWarn,
    error = RoseRisk,
    onError = Color(0xFF2A0710),
    background = MidnightBg,
    onBackground = TextPrimary,
    surface = MidnightSurface,
    onSurface = TextPrimary,
    surfaceVariant = MidnightCard,
    onSurfaceVariant = TextSecondary,
    outline = MidnightBorder,
)

private val PhoneAgentTypography = Typography(
    titleLarge = TextStyle(
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.3).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 17.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp,
        lineHeight = 23.sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.3.sp,
    ),
)

@Composable
fun PhoneAgentTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = PhoneAgentDarkColors,
        typography = PhoneAgentTypography,
        content = content,
    )
}
