package com.mobileagent.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * Design tokens
 * - primary   : Indigo  — brand / main actions
 * - secondary : Teal    — informational accents
 * - tertiary  : Amber   — caution, human takeover, permission hints
 * - surfaces  : cool neutral greys with a faint indigo tint, full M3 container ladder
 */

private val LightColors = lightColorScheme(
    primary = Color(0xFF4F46E5),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE3E5FF),
    onPrimaryContainer = Color(0xFF1E1A5E),
    inversePrimary = Color(0xFFB4BBFF),

    secondary = Color(0xFF0F766E),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD5F5EF),
    onSecondaryContainer = Color(0xFF0A3B37),

    tertiary = Color(0xFFB45309),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFEDD1),
    onTertiaryContainer = Color(0xFF4A2204),

    error = Color(0xFFDC2626),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFE4E4),
    onErrorContainer = Color(0xFF7F1D1D),

    background = Color(0xFFF6F7FB),
    onBackground = Color(0xFF111827),
    surface = Color(0xFFF6F7FB),
    onSurface = Color(0xFF111827),
    surfaceVariant = Color(0xFFE6E9F2),
    onSurfaceVariant = Color(0xFF3F4657),
    surfaceTint = Color(0xFF4F46E5),
    inverseSurface = Color(0xFF1F2433),
    inverseOnSurface = Color(0xFFEFF1F8),
    outline = Color(0xFF878FA3),
    outlineVariant = Color(0xFFD8DCE6),
    scrim = Color(0xFF000000),

    surfaceBright = Color(0xFFF6F7FB),
    surfaceDim = Color(0xFFD7DBE5),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFEFF1F7),
    surfaceContainerHigh = Color(0xFFE9ECF3),
    surfaceContainerHighest = Color(0xFFE3E6EE),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFAEB5FF),
    onPrimary = Color(0xFF1B176B),
    primaryContainer = Color(0xFF3A33B8),
    onPrimaryContainer = Color(0xFFE3E5FF),
    inversePrimary = Color(0xFF4F46E5),

    secondary = Color(0xFF6EE0D0),
    onSecondary = Color(0xFF00332E),
    secondaryContainer = Color(0xFF0F4F49),
    onSecondaryContainer = Color(0xFFCDF7F0),

    tertiary = Color(0xFFFFC46B),
    onTertiary = Color(0xFF452400),
    tertiaryContainer = Color(0xFF6B3A06),
    onTertiaryContainer = Color(0xFFFFE6C2),

    error = Color(0xFFFF8A8A),
    onError = Color(0xFF4C0808),
    errorContainer = Color(0xFF7A1C1C),
    onErrorContainer = Color(0xFFFFE1E1),

    background = Color(0xFF0D1018),
    onBackground = Color(0xFFE6E8F0),
    surface = Color(0xFF0D1018),
    onSurface = Color(0xFFE6E8F0),
    surfaceVariant = Color(0xFF2A2F3D),
    onSurfaceVariant = Color(0xFFB4BBCB),
    surfaceTint = Color(0xFFAEB5FF),
    inverseSurface = Color(0xFFE6E8F0),
    inverseOnSurface = Color(0xFF1B1F2A),
    outline = Color(0xFF6F778A),
    outlineVariant = Color(0xFF2E3443),
    scrim = Color(0xFF000000),

    surfaceBright = Color(0xFF2C3140),
    surfaceDim = Color(0xFF0D1018),
    surfaceContainerLowest = Color(0xFF080A10),
    surfaceContainerLow = Color(0xFF141824),
    surfaceContainer = Color(0xFF181C29),
    surfaceContainerHigh = Color(0xFF1F2432),
    surfaceContainerHighest = Color(0xFF272C3B),
)

private val BaseTypography = Typography()

private val AppTypography = Typography(
    displayLarge = BaseTypography.displayLarge.copy(fontWeight = FontWeight.SemiBold),
    displayMedium = BaseTypography.displayMedium.copy(fontWeight = FontWeight.SemiBold),
    displaySmall = BaseTypography.displaySmall.copy(fontWeight = FontWeight.SemiBold),
    headlineLarge = BaseTypography.headlineLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.25).sp),
    headlineMedium = BaseTypography.headlineMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
    headlineSmall = BaseTypography.headlineSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.1).sp),
    titleLarge = BaseTypography.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 21.sp, lineHeight = 28.sp),
    titleMedium = BaseTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    titleSmall = BaseTypography.titleSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    bodyLarge = BaseTypography.bodyLarge.copy(lineHeight = 25.sp, letterSpacing = 0.2.sp),
    bodyMedium = BaseTypography.bodyMedium.copy(lineHeight = 21.sp, letterSpacing = 0.15.sp),
    bodySmall = BaseTypography.bodySmall.copy(lineHeight = 18.sp, letterSpacing = 0.2.sp),
    labelLarge = BaseTypography.labelLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.1.sp),
    labelMedium = BaseTypography.labelMedium.copy(fontWeight = FontWeight.Medium, letterSpacing = 0.2.sp),
    labelSmall = BaseTypography.labelSmall.copy(fontWeight = FontWeight.Medium, letterSpacing = 0.3.sp),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp),
)

@Composable
fun MobileAgentTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = AppTypography,
        shapes = AppShapes,
        content = content,
    )
}
