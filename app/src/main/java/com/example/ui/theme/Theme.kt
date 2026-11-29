package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.core.AppThemeMode

private val RadjaDarkColorScheme = darkColorScheme(
    primary = LuminousViolet,
    onPrimary = PureWhite,
    primaryContainer = DeepRoyalPurple,
    onPrimaryContainer = SoftLavender,
    secondary = IndigoPulse,
    onSecondary = PureWhite,
    secondaryContainer = MidnightSlate,
    onSecondaryContainer = DarkOnSurface,
    tertiary = CosmicCyan,
    onTertiary = ObsidianBlack,
    background = ObsidianBlack,
    onBackground = DarkOnSurface,
    surface = MidnightDeep,
    onSurface = DarkOnSurface,
    surfaceVariant = MidnightNavy,
    onSurfaceVariant = DarkOnSurfaceMuted,
    surfaceContainerLow = MidnightDeep,
    surfaceContainer = MidnightNavy,
    surfaceContainerHigh = MidnightSlate,
    outline = MidnightBorder,
    outlineVariant = Color(0xFF1D2647),
    error = ErrorRedDark,
    onError = ObsidianBlack,
    errorContainer = ErrorContainerDark,
    onErrorContainer = Color(0xFFFECACA)
)

private val RadjaLightColorScheme = lightColorScheme(
    primary = ElectricPurple,
    onPrimary = PureWhite,
    primaryContainer = Color(0xFFEDE9FE),
    onPrimaryContainer = Color(0xFF2E1065),
    secondary = MidnightNavy,
    onSecondary = PureWhite,
    secondaryContainer = Color(0xFFE0E7FF),
    onSecondaryContainer = MidnightText,
    tertiary = IndigoPulse,
    onTertiary = PureWhite,
    background = MoonlightBg,
    onBackground = MidnightText,
    surface = PureWhite,
    onSurface = MidnightText,
    surfaceVariant = SoftLavenderSurface,
    onSurfaceVariant = SlateMuted,
    surfaceContainerLow = PureWhite,
    surfaceContainer = SoftLavenderSurface,
    surfaceContainerHigh = Color(0xFFE2E6F5),
    outline = LightIndigoBorder,
    outlineVariant = Color(0xFFE5E9F5),
    error = ErrorRedLight,
    onError = PureWhite,
    errorContainer = ErrorContainerLight,
    onErrorContainer = Color(0xFF7F1D1D)
)

private val RadjaShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

object RadjaBrushes {
    val primaryGlow = Brush.linearGradient(
        colors = listOf(ElectricPurple, IndigoPulse, MidnightNavy)
    )
    val luminousBorder = Brush.linearGradient(
        colors = listOf(SoftLavender, LuminousViolet, CosmicCyan)
    )
    val accentPill = Brush.horizontalGradient(
        colors = listOf(ElectricPurple, IndigoPulse)
    )
}

@Composable
fun RadjaAITheme(
    themeMode: AppThemeMode = AppThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val useDark = when (themeMode) {
        AppThemeMode.DARK -> true
        AppThemeMode.LIGHT -> false
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val colorScheme = if (useDark) RadjaDarkColorScheme else RadjaLightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = RadjaTypography,
        shapes = RadjaShapes,
        content = content
    )
}
