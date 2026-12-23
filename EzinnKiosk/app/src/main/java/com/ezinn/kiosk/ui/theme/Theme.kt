package com.ezinn.kiosk.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object EzinnColors {
    val BgObsidian = Color(0xFFF5F7F4)
    val SurfaceDark = Color(0xFFFFFFFF)
    val SurfaceElevated = Color(0xFFFFFFFF)
    val SurfaceHighlight = Color(0xFFEAF3EE)
    val BorderSubtle = Color(0xFFE1E9E3)
    val BorderBright = Color(0xFFBDCEC2)

    val TextPrimary = Color(0xFF192B23)
    val TextSecondary = Color(0xFF53655B)
    val TextMuted = Color(0xFF74837A)

    // Calm botanical green with soft blue, amber and coral status accents.
    val CyanGlow = Color(0xFF16745D)
    val CyanDeep = Color(0xFF0D5A49)
    val SkyAccent = Color(0xFF416F9B)
    val AmberGold = Color(0xFF9B6415)
    val EmeraldOk = Color(0xFF287653)
    val CoralError = Color(0xFFB53C4B)
    val ErrorBg = Color(0xFFFCEDEF)
    val WarnBg = Color(0xFFFFF4DB)
    val SuccessBg = Color(0xFFEAF4EC)
}

private val EzinnLightColorScheme = lightColorScheme(
    primary = EzinnColors.CyanGlow,
    onPrimary = Color.White,
    secondary = EzinnColors.SkyAccent,
    onSecondary = Color.White,
    tertiary = EzinnColors.AmberGold,
    background = EzinnColors.BgObsidian,
    onBackground = EzinnColors.TextPrimary,
    surface = EzinnColors.SurfaceElevated,
    onSurface = EzinnColors.TextPrimary,
    surfaceVariant = EzinnColors.SurfaceElevated,
    onSurfaceVariant = EzinnColors.TextSecondary,
    error = EzinnColors.CoralError,
    onError = Color.White,
    outline = EzinnColors.BorderBright
)

private val EzinnTypography = Typography(
    displayLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 42.sp, lineHeight = 48.sp, letterSpacing = (-0.5).sp),
    headlineLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 32.sp, lineHeight = 38.sp),
    headlineMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 30.sp),
    titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 22.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 15.sp, letterSpacing = 0.4.sp)
)

@Composable
fun EzinnKioskTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = EzinnLightColorScheme,
        typography = EzinnTypography,
        content = content
    )
}
