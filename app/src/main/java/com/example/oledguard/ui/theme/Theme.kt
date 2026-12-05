package com.example.oledguard.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val OledBg = Color(0xFF07090C)
val OledSurface = Color(0xFF101318)
val OledSurfaceHigh = Color(0xFF171B22)
val OledOutline = Color(0xFF262D38)
val OledAccent = Color(0xFF22D3EE)
val OledAccentSoft = Color(0xFF0E3A44)
val OledText = Color(0xFFE8EDF2)
val OledTextPrimary = Color(0xFFF5F8FC)
val OledTextDim = Color(0xFF8B97A6)
val OledDanger = Color(0xFFFF6B6B)

private val OledColorScheme = darkColorScheme(
    primary = OledAccent,
    onPrimary = Color(0xFF00242B),
    primaryContainer = OledAccentSoft,
    onPrimaryContainer = Color(0xFFB8F4FF),
    secondary = Color(0xFF9BB0C6),
    onSecondary = Color(0xFF0B1219),
    secondaryContainer = Color(0xFF1B2530),
    onSecondaryContainer = Color(0xFFD7E4F0),
    tertiary = Color(0xFF7BE0B0),
    onTertiary = Color(0xFF00251A),
    background = OledBg,
    onBackground = OledText,
    surface = OledSurface,
    onSurface = OledText,
    surfaceVariant = OledSurfaceHigh,
    onSurfaceVariant = OledTextDim,
    surfaceTint = OledAccent,
    outline = OledOutline,
    outlineVariant = Color(0xFF1D232C),
    error = OledDanger,
    onError = Color(0xFF2B0000),
    errorContainer = Color(0xFF3A1114),
    onErrorContainer = Color(0xFFFFD7D7)
)

private val OledTypography = Typography(
    headlineSmall = TextStyle(fontWeight = FontWeight.Bold, fontSize = 26.sp, letterSpacing = (-0.5).sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 21.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
    titleSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp),
    bodyMedium = TextStyle(fontSize = 14.sp),
    bodySmall = TextStyle(fontSize = 12.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, letterSpacing = 0.4.sp)
)

private val OledShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp)
)

@Composable
fun OledGuardTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = OledColorScheme,
        typography = OledTypography,
        shapes = OledShapes,
        content = content
    )
}
