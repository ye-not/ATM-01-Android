package com.yenot.atm01.core.designsystem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val AtmColorScheme = darkColorScheme(
    primary = AtmColors.Primary,
    onPrimary = AtmColors.Background,
    secondary = AtmColors.TextSecondary,
    onSecondary = AtmColors.Background,
    background = AtmColors.Background,
    onBackground = AtmColors.TextPrimary,
    surface = AtmColors.Panel,
    onSurface = AtmColors.TextPrimary,
    onSurfaceVariant = AtmColors.TextSecondary,
    outline = AtmColors.Border,
    error = AtmColors.Warning,
    onError = AtmColors.Background
)

private val AtmMaterialTypography = Typography(
    titleLarge = AtmTypography.InstrumentTitle,
    bodyLarge = AtmTypography.Body,
    bodyMedium = AtmTypography.Body,
    labelMedium = AtmTypography.InstrumentLabel
)

private val AtmShapes = Shapes(
    extraSmall = RoundedCornerShape(AtmDimensions.CornerRadius),
    small = RoundedCornerShape(AtmDimensions.CornerRadius),
    medium = RoundedCornerShape(AtmDimensions.CornerRadius),
    large = RoundedCornerShape(AtmDimensions.CornerRadius),
    extraLarge = RoundedCornerShape(AtmDimensions.CornerRadius)
)

@Composable
fun AtmTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = AtmColorScheme,
        typography = AtmMaterialTypography,
        shapes = AtmShapes,
        content = content
    )
}
