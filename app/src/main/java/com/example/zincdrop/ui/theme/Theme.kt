package com.example.zincdrop.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Matched directly to the ZincDrop splash screen palette.
val ZincCyan = Color(0xFF5AD2FF)
val ZincViolet = Color(0xFFB18CFF)
val ZincGreen = Color(0xFF30D158)
val ZincRed = Color(0xFFFF453A)
val ZincAmber = Color(0xFFFF9F0A)
val ZincGlassBase = Color(0xD90E0E14) // argb(215, 14, 14, 20)
val ZincGlassRim = Color(0x30FFFFFF)  // 0x30FFFFFF rim from splash tile

private val CosmicColors = darkColorScheme(
    primary = ZincCyan,
    onPrimary = Color(0xFF04131A),
    primaryContainer = Color(0xFF142A36),
    onPrimaryContainer = Color(0xFFD5F4FF),
    secondary = ZincViolet,
    onSecondary = Color(0xFF120B24),
    background = Color(0xFF000000),
    onBackground = Color(0xFFF5F5F7),
    surface = ZincGlassBase,
    onSurface = Color(0xFFF5F5F7),
    surfaceVariant = Color(0xFF1D1D26),
    onSurfaceVariant = Color(0xFFAEAEB2),
    outlineVariant = ZincGlassRim,
    error = ZincRed,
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
        letterSpacing = 0.8.sp,
    ),
)

@Composable
fun ZincDropTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = CosmicColors,
        typography = ZincTypography,
        content = content,
    )
}
