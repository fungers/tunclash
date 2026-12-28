package com.mihomo.tproxy.ui

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Semantic status & traffic palette harmonized for both light and dark tonal surfaces.
 */
@Immutable
data class StatusColors(
    val ok: Color,
    val okContainer: Color,
    val onOkContainer: Color,
    val warn: Color,
    val warnContainer: Color,
    val onWarnContainer: Color,
    val danger: Color,
    val dangerContainer: Color,
    val onDangerContainer: Color
)

private val DarkStatusColors = StatusColors(
    ok = Color(0xFF34D399),
    okContainer = Color(0xFF0E3326),
    onOkContainer = Color(0xFF86EFAC),
    warn = Color(0xFFFBBF24),
    warnContainer = Color(0xFF3D2C0A),
    onWarnContainer = Color(0xFFFDE68A),
    danger = Color(0xFFF87171),
    dangerContainer = Color(0xFF451A1A),
    onDangerContainer = Color(0xFFFECACA)
)

private val LightStatusColors = StatusColors(
    ok = Color(0xFF16A34A),
    okContainer = Color(0xFFDCFCE7),
    onOkContainer = Color(0xFF14532D),
    warn = Color(0xFFD97706),
    warnContainer = Color(0xFFFEF3C7),
    onWarnContainer = Color(0xFF78350F),
    danger = Color(0xFFDC2626),
    dangerContainer = Color(0xFFFEE2E2),
    onDangerContainer = Color(0xFF7F1D1D)
)

val LocalStatusColors = staticCompositionLocalOf { DarkStatusColors }

/**
 * FlClash SurfaceLevel palette mirroring `prism_ui/lib/surface.dart` + `color.dart`.
 * Light: soft paper-gray page canvas with crisp white floating cards.
 * Dark: stepped tonal elevation (_darkCardTone=15, _darkBlockTone=21, _darkInsetTone=27).
 */
@Immutable
data class FlClashPalette(
    val page: Color,
    val card: Color,
    val block: Color,
    val inset: Color,
    val isDark: Boolean
)

private val DarkFlClashPalette = FlClashPalette(
    page = Color(0xFF0E1014),
    card = Color(0xFF1C1F26),
    block = Color(0xFF262A33),
    inset = Color(0xFF323742),
    isDark = true
)

private val LightFlClashPalette = FlClashPalette(
    page = Color(0xFFF2F3F7),
    card = Color(0xFFFFFFFF),
    block = Color(0xFFF0F2F6),
    inset = Color(0xFFE4E7EE),
    isDark = false
)

val LocalFlClashColors = staticCompositionLocalOf { DarkFlClashPalette }

/** Clean neutral dark palette paired with FhClash brand blue (no Monet/dynamic tint). */
private val FhClashDarkScheme = darkColorScheme(
    primary = Color(0xFF5E8BFF),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF1D2E57),
    onPrimaryContainer = Color(0xFFDCE6FF),
    secondary = Color(0xFF94A3B8),
    onSecondary = Color(0xFF0F172A),
    secondaryContainer = Color(0xFF232B3A),
    onSecondaryContainer = Color(0xFFE2E8F0),
    tertiary = Color(0xFF38BDF8),
    onTertiary = Color(0xFF082F49),
    tertiaryContainer = Color(0xFF12344D),
    onTertiaryContainer = Color(0xFFBAE6FD),
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF5C1B1B),
    onErrorContainer = Color(0xFFFECACA),
    background = Color(0xFF0E1014),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF0E1014),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF262A33),
    onSurfaceVariant = Color(0xFF94A3B8),
    surfaceContainerLowest = Color(0xFF0A0C0F),
    surfaceContainerLow = Color(0xFF1C1F26),
    surfaceContainer = Color(0xFF1C1F26),
    surfaceContainerHigh = Color(0xFF262A33),
    surfaceContainerHighest = Color(0xFF323742),
    outline = Color(0xFF64748B),
    outlineVariant = Color(0xFF2E3440)
)

/** Clean neutral white & brand blue light palette (no Monet/dynamic tint). */
private val FhClashLightScheme = lightColorScheme(
    primary = Color(0xFF3568F0),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE6EEFF),
    onPrimaryContainer = Color(0xFF15368A),
    secondary = Color(0xFF475569),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE8EDF5),
    onSecondaryContainer = Color(0xFF1E293B),
    tertiary = Color(0xFF0284C7),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFE0F2FE),
    onTertiaryContainer = Color(0xFF0C4A6E),
    error = Color(0xFFDC2626),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
    background = Color(0xFFF2F3F7),
    onBackground = Color(0xFF111827),
    surface = Color(0xFFF2F3F7),
    onSurface = Color(0xFF111827),
    surfaceVariant = Color(0xFFE4E7EE),
    onSurfaceVariant = Color(0xFF64748B),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFF0F2F6),
    surfaceContainerHigh = Color(0xFFEAECEF),
    surfaceContainerHighest = Color(0xFFE2E5EC),
    outline = Color(0xFF94A3B8),
    outlineVariant = Color(0xFFDCE3ED)
)

val ExpressiveTypography = Typography(
    displayMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 36.sp,
        lineHeight = 42.sp,
        letterSpacing = (-0.6).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.4).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 21.sp,
        lineHeight = 27.sp,
        letterSpacing = (-0.25).sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.5.sp,
        lineHeight = 21.sp
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.5.sp,
        lineHeight = 18.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 21.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.5.sp,
        lineHeight = 19.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.5.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.3.sp
    )
)

val ExpressiveShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

/**
 * Material 3 Expressive spring physics tokens (exact damping/stiffness from M3 ExpressiveMotionTokens).
 */
object ExpressiveMotion {
    fun <T> fastSpatial(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.6f, stiffness = 800f)
    fun <T> defaultSpatial(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.8f, stiffness = 380f)
    fun <T> fastEffects(): FiniteAnimationSpec<T> = spring(dampingRatio = 1.0f, stiffness = 3800f)
    fun <T> defaultEffects(): FiniteAnimationSpec<T> = spring(dampingRatio = 1.0f, stiffness = 1600f)
}

@Composable
fun TunClashTheme(
    darkTheme: Boolean,
    @Suppress("UNUSED_PARAMETER") dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) FhClashDarkScheme else FhClashLightScheme
    val statusColors = if (darkTheme) DarkStatusColors else LightStatusColors
    val flClashColors = if (darkTheme) DarkFlClashPalette else LightFlClashPalette

    CompositionLocalProvider(
        LocalStatusColors provides statusColors,
        LocalFlClashColors provides flClashColors
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            shapes = ExpressiveShapes,
            typography = ExpressiveTypography,
            content = content
        )
    }
}
