package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

data class StudioExtendedColors(
    val liveEmerald: Color,
    val liveEmeraldContainer: Color,
    val bypassAmber: Color,
    val bypassAmberContainer: Color,
    val betaViolet: Color,
    val betaVioletContainer: Color,
    val cardBorder: Color,
    val meterTrack: Color,
    val isDark: Boolean
)

val LocalStudioColors = staticCompositionLocalOf {
    StudioExtendedColors(
        liveEmerald = EmeraldLive,
        liveEmeraldContainer = EmeraldContainerDark,
        bypassAmber = AmberBypass,
        bypassAmberContainer = AmberContainerDark,
        betaViolet = VioletBeta,
        betaVioletContainer = VioletContainerDark,
        cardBorder = StudioDarkSurfaceBorder,
        meterTrack = StudioDarkSurfaceHigh,
        isDark = true
    )
}

private val StudioDarkColorScheme = darkColorScheme(
    primary = CyanNeon,
    onPrimary = Color(0xFF07131D),
    primaryContainer = CyanContainerDark,
    onPrimaryContainer = CyanNeon,
    secondary = EmeraldLive,
    onSecondary = Color(0xFF051A0D),
    secondaryContainer = EmeraldContainerDark,
    onSecondaryContainer = EmeraldLive,
    tertiary = MagentaAccent,
    onTertiary = Color(0xFF240916),
    tertiaryContainer = MagentaContainerDark,
    onTertiaryContainer = MagentaAccent,
    background = StudioDarkBg,
    onBackground = StudioDarkText,
    surface = StudioDarkSurface,
    onSurface = StudioDarkText,
    surfaceVariant = StudioDarkSurfaceHigh,
    onSurfaceVariant = StudioDarkTextMuted,
    outline = StudioDarkSurfaceBorder,
    outlineVariant = StudioDarkSurfaceBorder,
    error = Color(0xFFEF4444),
    onError = Color(0xFF240808)
)

private val StudioLightColorScheme = lightColorScheme(
    primary = CyanStudioLight,
    onPrimary = Color.White,
    primaryContainer = CyanContainerLight,
    onPrimaryContainer = Color(0xFF0369A1),
    secondary = EmeraldStudioLight,
    onSecondary = Color.White,
    secondaryContainer = EmeraldContainerLight,
    onSecondaryContainer = Color(0xFF047857),
    tertiary = MagentaStudioLight,
    onTertiary = Color.White,
    tertiaryContainer = MagentaContainerLight,
    onTertiaryContainer = Color(0xFF9D174D),
    background = StudioLightBg,
    onBackground = StudioLightText,
    surface = StudioLightSurface,
    onSurface = StudioLightText,
    surfaceVariant = StudioLightSurfaceHigh,
    onSurfaceVariant = StudioLightTextMuted,
    outline = StudioLightSurfaceBorder,
    outlineVariant = Color(0xFFE2E8F0),
    error = Color(0xFFDC2626),
    onError = Color.White
)

private val StudioShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun StudioEqTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) StudioDarkColorScheme else StudioLightColorScheme
    val extendedColors = if (darkTheme) {
        StudioExtendedColors(
            liveEmerald = EmeraldLive,
            liveEmeraldContainer = EmeraldContainerDark,
            bypassAmber = AmberBypass,
            bypassAmberContainer = AmberContainerDark,
            betaViolet = VioletBeta,
            betaVioletContainer = VioletContainerDark,
            cardBorder = StudioDarkSurfaceBorder,
            meterTrack = StudioDarkSurfaceHigh,
            isDark = true
        )
    } else {
        StudioExtendedColors(
            liveEmerald = EmeraldStudioLight,
            liveEmeraldContainer = EmeraldContainerLight,
            bypassAmber = AmberStudioLight,
            bypassAmberContainer = AmberContainerLight,
            betaViolet = VioletStudioLight,
            betaVioletContainer = VioletContainerLight,
            cardBorder = StudioLightSurfaceBorder,
            meterTrack = Color(0xFFE2E8F0),
            isDark = false
        )
    }

    CompositionLocalProvider(LocalStudioColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = StudioTypography,
            shapes = StudioShapes,
            content = content
        )
    }
}
