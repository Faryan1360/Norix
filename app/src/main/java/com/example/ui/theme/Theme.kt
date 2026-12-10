package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val NorixDarkColorScheme = darkColorScheme(
    primary = NorixColors.primaryLight,
    onPrimary = Color(0xFF100C3A),
    primaryContainer = NorixColors.primaryDark,
    onPrimaryContainer = Color(0xFFE4E1FF),
    secondary = NorixColors.accent,
    onSecondary = SkyOnSecondary,
    secondaryContainer = SkyContainer,
    onSecondaryContainer = SkyOnContainer,
    tertiary = NorixColors.warning,
    onTertiary = AmberOnTertiary,
    tertiaryContainer = AmberContainer,
    onTertiaryContainer = AmberOnContainer,
    error = NorixColors.error,
    onError = CoralOnError,
    errorContainer = CoralContainer,
    onErrorContainer = CoralOnContainer,
    background = NorixColors.dark,
    onBackground = SlateTextPrimary,
    surface = NorixColors.surface,
    onSurface = SlateTextPrimary,
    surfaceVariant = NorixColors.surfaceElevated,
    onSurfaceVariant = SlateTextSecondary,
    surfaceContainerLowest = NorixColors.dark,
    surfaceContainerLow = NorixColors.surface,
    surfaceContainer = NorixColors.surfaceElevated,
    surfaceContainerHigh = NorixColors.surfaceHighest,
    outline = NorixColors.outline,
    outlineVariant = NorixColors.outline.copy(alpha = 0.55f)
)

private val NorixLightColorScheme = lightColorScheme(
    primary = NorixColors.primary,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE4E1FF),
    onPrimaryContainer = Color(0xFF1D1668),
    secondary = NorixColors.accentDark,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD0F8FF),
    onSecondaryContainer = Color(0xFF003544),
    tertiary = NorixColors.warning,
    onTertiary = AmberOnTertiary,
    error = NorixColors.error,
    onError = Color.White,
    background = NorixColors.light,
    onBackground = LightTextPrimary,
    surface = LightSurface,
    onSurface = LightTextPrimary,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightTextSecondary
)

val NorixShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun NorixTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) NorixDarkColorScheme else NorixLightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = SeparTypography,
        shapes = NorixShapes,
        content = content
    )
}
