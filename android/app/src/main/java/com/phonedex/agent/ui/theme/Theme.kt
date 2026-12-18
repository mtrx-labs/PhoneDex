package com.phonedex.agent.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object PhoneDexColors {
    val Obsidian = Color(0xFF090C10)
    val SurfaceDark = Color(0xFF101620)
    val SurfaceElevated = Color(0xFF161E2B)
    val BorderHairline = Color(0xFF243042)

    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)

    val SkyAccent = Color(0xFF38BDF8)
    val MintAccent = Color(0xFF2DD4BF)
    val EmeraldSuccess = Color(0xFF34D399)
    val AmberCaution = Color(0xFFFBBF24)
    val CoralError = Color(0xFFF87171)
}

private val DarkScheme = darkColorScheme(
    primary = PhoneDexColors.SkyAccent,
    onPrimary = PhoneDexColors.Obsidian,
    secondary = PhoneDexColors.MintAccent,
    onSecondary = PhoneDexColors.Obsidian,
    tertiary = PhoneDexColors.AmberCaution,
    background = PhoneDexColors.Obsidian,
    onBackground = PhoneDexColors.TextPrimary,
    surface = PhoneDexColors.SurfaceDark,
    onSurface = PhoneDexColors.TextPrimary,
    surfaceVariant = PhoneDexColors.SurfaceElevated,
    onSurfaceVariant = PhoneDexColors.TextSecondary,
    outline = PhoneDexColors.BorderHairline,
    error = PhoneDexColors.CoralError,
    onError = PhoneDexColors.Obsidian
)

private val PhoneDexTypography = Typography(
    headlineLarge = TextStyle(
        fontSize = 26.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.5).sp
    ),
    headlineSmall = TextStyle(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Medium
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 17.sp,
        fontWeight = FontWeight.Normal
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.2.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium
    )
)

@Composable
fun PhoneDexTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkScheme,
        typography = PhoneDexTypography,
        content = content
    )
}
