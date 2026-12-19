package com.phonedex.agent.ui.theme

import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Centralized PhoneDex design tokens: industrial-minimalist graphite/stone surfaces with a
 * single signal-lime accent. Dark is the default product identity; light is a purpose-built
 * warm off-white counterpart rather than a mechanical inversion.
 */
@Immutable
data class PhoneDexColorTokens(
    val isDark: Boolean,
    val background: Color,
    val surface: Color,
    val elevated: Color,
    val inset: Color,
    val border: Color,
    val borderStrong: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    val accentFill: Color,
    val onAccent: Color,
    val accentSoft: Color,
    val warning: Color,
    val warningSoft: Color,
    val error: Color,
    val errorSoft: Color,
    val success: Color,
    val successSoft: Color,
    val warmOffWhite: Color,
    val scrim: Color
)

object PhoneDexColors {
    /** Signal lime is the one chromatic signature used for live/active states and overlays. */
    val SignalLime = Color(0xFFC4F36B)

    val dark = PhoneDexColorTokens(
        isDark = true,
        background = Color(0xFF111310),
        surface = Color(0xFF191B17),
        elevated = Color(0xFF22241F),
        inset = Color(0xFF141612),
        border = Color(0xFF35382F),
        borderStrong = Color(0xFF4A4E42),
        textPrimary = Color(0xFFF0F0E8),
        textSecondary = Color(0xFFA1A398),
        textMuted = Color(0xFF70736A),
        accent = Color(0xFFC4F36B),
        accentFill = Color(0xFFC4F36B),
        onAccent = Color(0xFF14170F),
        accentSoft = Color(0x24C4F36B),
        warning = Color(0xFFD9AE63),
        warningSoft = Color(0x26D9AE63),
        error = Color(0xFFE08A76),
        errorSoft = Color(0x26E08A76),
        success = Color(0xFFA9D47A),
        successSoft = Color(0x24A9D47A),
        warmOffWhite = Color(0xFFE8E3D6),
        scrim = Color(0xCC0B0D0A)
    )

    val light = PhoneDexColorTokens(
        isDark = false,
        background = Color(0xFFF3F0E7),
        surface = Color(0xFFFAF8F1),
        elevated = Color(0xFFFFFFFF),
        inset = Color(0xFFEDE9DD),
        border = Color(0xFFD3CEC0),
        borderStrong = Color(0xFFB4AE9D),
        textPrimary = Color(0xFF1B1D18),
        textSecondary = Color(0xFF54574C),
        textMuted = Color(0xFF7A7D6F),
        accent = Color(0xFF4F6F16),
        accentFill = Color(0xFFC4F36B),
        onAccent = Color(0xFF111310),
        accentSoft = Color(0x334F6F16),
        warning = Color(0xFF8A5A12),
        warningSoft = Color(0x24D9AE63),
        error = Color(0xFFA63A26),
        errorSoft = Color(0x1FE08A76),
        success = Color(0xFF3F6A1C),
        successSoft = Color(0x247CA84A),
        warmOffWhite = Color(0xFFFAF8F1),
        scrim = Color(0x991B1D18)
    )

    // Compatibility aliases retained for any external references; screens consume LocalPhoneDexColors.
    val Obsidian = dark.background
    val SurfaceDark = dark.surface
    val SurfaceElevated = dark.elevated
    val BorderHairline = dark.border
    val TextPrimary = dark.textPrimary
    val TextSecondary = dark.textSecondary
    val TextMuted = dark.textMuted
    val SkyAccent = dark.accent
    val MintAccent = dark.accent
    val EmeraldSuccess = dark.success
    val AmberCaution = dark.warning
    val CoralError = dark.error
}

val LocalPhoneDexColors = compositionLocalOf { PhoneDexColors.dark }
val LocalReducedMotion = compositionLocalOf { false }

object PhoneDexTheme {
    val colors: PhoneDexColorTokens
        @Composable get() = LocalPhoneDexColors.current

    val reducedMotion: Boolean
        @Composable get() = LocalReducedMotion.current
}

fun PhoneDexColorTokens.toColorScheme(): ColorScheme {
    return if (isDark) {
        darkColorScheme(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = accentSoft,
            onPrimaryContainer = textPrimary,
            secondary = textSecondary,
            onSecondary = background,
            tertiary = warning,
            onTertiary = background,
            background = background,
            onBackground = textPrimary,
            surface = surface,
            onSurface = textPrimary,
            surfaceVariant = elevated,
            onSurfaceVariant = textSecondary,
            outline = border,
            outlineVariant = border,
            error = error,
            onError = background
        )
    } else {
        lightColorScheme(
            primary = accent,
            onPrimary = Color.White,
            primaryContainer = accentFill,
            onPrimaryContainer = onAccent,
            secondary = textSecondary,
            onSecondary = background,
            tertiary = warning,
            onTertiary = Color.White,
            background = background,
            onBackground = textPrimary,
            surface = surface,
            onSurface = textPrimary,
            surfaceVariant = elevated,
            onSurfaceVariant = textSecondary,
            outline = border,
            outlineVariant = border,
            error = error,
            onError = Color.White
        )
    }
}

val PhoneDexShapes = Shapes(
    extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(4.dp),
    small = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
    large = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
    extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
)

val PhoneDexTypography = Typography(
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 28.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.5).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 24.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.3).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 20.sp,
        lineHeight = 25.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 18.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 16.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.Normal
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 12.sp,
        lineHeight = 17.sp,
        fontWeight = FontWeight.Normal
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 13.sp,
        lineHeight = 17.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.1.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.3.sp
    )
)

/** Technical metadata style; monospace is reserved for state names, IDs, and telemetry values. */
val MonoMetaStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = 11.sp,
    lineHeight = 15.sp,
    fontWeight = FontWeight.Medium,
    letterSpacing = 0.4.sp
)

val CapsLabelStyle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontSize = 10.5.sp,
    lineHeight = 14.sp,
    fontWeight = FontWeight.SemiBold,
    letterSpacing = 1.1.sp
)

@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        val animator = Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        )
        val transition = Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.TRANSITION_ANIMATION_SCALE,
            1f
        )
        animator == 0f || transition == 0f
    }
}

@Composable
fun PhoneDexTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val tokens = if (darkTheme) PhoneDexColors.dark else PhoneDexColors.light
    val reducedMotion = rememberReducedMotion()
    CompositionLocalProvider(
        LocalPhoneDexColors provides tokens,
        LocalReducedMotion provides reducedMotion
    ) {
        MaterialTheme(
            colorScheme = tokens.toColorScheme(),
            typography = PhoneDexTypography,
            shapes = PhoneDexShapes,
            content = content
        )
    }
}
