package com.example.zincdrop.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val ZincBlue = Color(0xFF0071E3)
val ZincBlueDark = Color(0xFF0A84FF)
val ZincIndigo = Color(0xFF5E5CE6)
val ZincGreen = Color(0xFF28CD41)
val ZincGreenDark = Color(0xFF30D158)
val ZincRed = Color(0xFFFF3B30)
val ZincAmber = Color(0xFFFF9F0A)

private val LightColors = lightColorScheme(
    primary = ZincBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE8F2FC),
    onPrimaryContainer = Color(0xFF003B78),
    secondary = ZincGreen,
    onSecondary = Color.White,
    background = Color(0xFFF5F5F7),
    onBackground = Color(0xFF111113),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF111113),
    surfaceVariant = Color(0xFFEBEBF0),
    onSurfaceVariant = Color(0xFF6E6E73),
    outlineVariant = Color(0xFFDCDCE2),
    error = ZincRed,
)

private val DarkColors = darkColorScheme(
    primary = ZincBlueDark,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF0C2B4D),
    onPrimaryContainer = Color(0xFFD6E9FF),
    secondary = ZincGreenDark,
    onSecondary = Color.Black,
    background = Color(0xFF000000),
    onBackground = Color(0xFFF5F5F7),
    surface = Color(0xFF161618),
    onSurface = Color(0xFFF5F5F7),
    surfaceVariant = Color(0xFF262629),
    onSurfaceVariant = Color(0xFF98989D),
    outlineVariant = Color(0xFF2E2E32),
    error = Color(0xFFFF453A),
)

private val ZincTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 32.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.9).sp,
    ),
    headlineMedium = TextStyle(
        fontSize = 24.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.5).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 19.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.3).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = (-0.1).sp,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.1.sp,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.6.sp,
    ),
)

@Composable
fun ZincDropTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = ZincTypography,
        content = content,
    )
}
