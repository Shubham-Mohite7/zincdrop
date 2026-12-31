package com.example.zincdrop.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Pure monochrome Apple Pro palette.
 * Solid black canvas, elevated charcoal surfaces, crisp white accents, zero gradients.
 */
object ZincPalette {
    val Canvas = Color(0xFF000000)
    val Surface = Color(0xFF141414)
    val SurfaceElevated = Color(0xFF1C1C1E)
    val SurfaceMuted = Color(0xFF262629)
    val Hairline = Color(0xFF2A2A2D)

    val LabelPrimary = Color(0xFFFFFFFF)
    val LabelSecondary = Color(0xFF8E8E93)
    val LabelTertiary = Color(0xFF58585E)

    val Accent = Color(0xFFFFFFFF)
    val OnAccent = Color(0xFF000000)

    // Restrained semantic indicators used only for small status dots and destructive actions.
    val StatusGreen = Color(0xFF30D158)
    val StatusAmber = Color(0xFFFF9F0A)
    val StatusRed = Color(0xFFFF453A)
}

private val MonochromeScheme = darkColorScheme(
    primary = ZincPalette.Accent,
    onPrimary = ZincPalette.OnAccent,
    primaryContainer = ZincPalette.SurfaceMuted,
    onPrimaryContainer = ZincPalette.LabelPrimary,
    secondary = ZincPalette.LabelSecondary,
    onSecondary = ZincPalette.Canvas,
    background = ZincPalette.Canvas,
    onBackground = ZincPalette.LabelPrimary,
    surface = ZincPalette.Surface,
    onSurface = ZincPalette.LabelPrimary,
    surfaceVariant = ZincPalette.SurfaceMuted,
    onSurfaceVariant = ZincPalette.LabelSecondary,
    outline = ZincPalette.Hairline,
    outlineVariant = ZincPalette.Hairline,
    error = ZincPalette.StatusRed,
    onError = Color.White,
)

private val AppleProTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 31.sp,
        lineHeight = 35.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.8).sp,
    ),
    headlineMedium = TextStyle(
        fontSize = 23.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.45).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 19.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.3).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = (-0.1).sp,
    ),
    bodySmall = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.05.sp,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.6.sp,
    ),
)

@Composable
fun ZincDropTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MonochromeScheme,
        typography = AppleProTypography,
        content = content,
    )
}
