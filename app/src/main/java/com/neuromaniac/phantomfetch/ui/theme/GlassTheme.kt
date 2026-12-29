package com.neuromaniac.phantomfetch.ui.theme

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neuromaniac.phantomfetch.data.AccentStyle
import com.neuromaniac.phantomfetch.data.GlassLevel
import com.neuromaniac.phantomfetch.data.ThemeMode
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

/**
 * Legacy aliases kept for ShareActivity compatibility.
 */
object FetchPalette {
    val Background = Color(0xFF0B0C10)
    val AccentCyan = Color(0xFF38BDF8)
    val AccentViolet = Color(0xFF818CF8)
    val AccentEmerald = Color(0xFF34D399)
    val AccentAmber = Color(0xFFFBBF24)
    val AccentRose = Color(0xFFFB7185)
    val TextPrimary = Color(0xFFF5F7FA)
    val TextSecondary = Color(0xFF8E95A5)
    val CardFillFull = Color(0xFF14161C)
    val CardFillLight = Color(0xFF14161C)
    val CardFillOff = Color(0xFF14161C)
    val RimTop = Color(0x18FFFFFF)
    val RimBottom = Color(0x0AFFFFFF)
}

@Immutable
data class FetchColors(
    val isDark: Boolean,
    val canvas: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val surfaceSubtle: Color,
    val hairline: Color,
    val glassBg: Color,
    val glassTint: Color,
    val glassRimTop: Color,
    val glassRimBottom: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val accent: Color,
    val onAccent: Color,
    val accentSoft: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    val track: Color,
)

private val DefaultDarkColors = FetchColors(
    isDark = true,
    canvas = Color(0xFF0B0C10),
    surface = Color(0xFF14161C),
    surfaceElevated = Color(0xFF1C1F27),
    surfaceSubtle = Color(0xFF101217),
    hairline = Color(0x14FFFFFF),
    glassBg = Color(0xFF0E1015),
    glassTint = Color(0xB314161C),
    glassRimTop = Color(0x2EFFFFFF),
    glassRimBottom = Color(0x08FFFFFF),
    textPrimary = Color(0xFFF5F7FA),
    textSecondary = Color(0xFF8E95A5),
    textTertiary = Color(0xFF5B6272),
    accent = Color(0xFF38BDF8),
    onAccent = Color(0xFF051520),
    accentSoft = Color(0x2438BDF8),
    success = Color(0xFF34D399),
    warning = Color(0xFFFBBF24),
    danger = Color(0xFFFB7185),
    track = Color(0x1AFFFFFF),
)

val LocalFetchColors = staticCompositionLocalOf { DefaultDarkColors }

object FetchTheme {
    val colors: FetchColors
        @Composable get() = LocalFetchColors.current

    val tnumStyle = TextStyle(fontFeatureSettings = "tnum")
}

private val FetchTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 28.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.8).sp,
        fontFeatureSettings = "tnum",
    ),
    headlineMedium = TextStyle(
        fontSize = 26.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.6).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.4).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodySmall = TextStyle(
        fontSize = 12.5.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.05.sp,
        fontFeatureSettings = "tnum",
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelSmall = TextStyle(
        fontSize = 10.5.sp,
        lineHeight = 12.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.45.sp,
    ),
)

@Composable
fun PhantomFetchTheme(
    themeMode: ThemeMode = ThemeMode.OBSIDIAN,
    accentStyle: AccentStyle = AccentStyle.ICE,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val isDark = themeMode != ThemeMode.LIGHT
    val dynamicSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    val accentPair: Pair<Color, Color> = when (accentStyle) {
        AccentStyle.ICE -> if (isDark) Color(0xFF38BDF8) to Color(0xFF041520) else Color(0xFF0284C7) to Color.White
        AccentStyle.INDIGO -> if (isDark) Color(0xFF818CF8) to Color(0xFF0C0F29) else Color(0xFF4F46E5) to Color.White
        AccentStyle.EMERALD -> if (isDark) Color(0xFF34D399) to Color(0xFF031B13) else Color(0xFF059669) to Color.White
        AccentStyle.DYNAMIC -> if (dynamicSupported) {
            val dyn = if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            dyn.primary to dyn.onPrimary
        } else {
            if (isDark) Color(0xFF38BDF8) to Color(0xFF041520) else Color(0xFF0284C7) to Color.White
        }
    }

    val colors = when (themeMode) {
        ThemeMode.OBSIDIAN -> DefaultDarkColors.copy(
            accent = accentPair.first,
            onAccent = accentPair.second,
            accentSoft = accentPair.first.copy(alpha = 0.16f),
        )
        ThemeMode.OLED -> DefaultDarkColors.copy(
            canvas = Color(0xFF000000),
            surface = Color(0xFF0E1014),
            surfaceElevated = Color(0xFF161920),
            surfaceSubtle = Color(0xFF090A0D),
            hairline = Color(0x18FFFFFF),
            glassBg = Color(0xFF08090C),
            glassTint = Color(0xBF0E1014),
            accent = accentPair.first,
            onAccent = accentPair.second,
            accentSoft = accentPair.first.copy(alpha = 0.16f),
        )
        ThemeMode.LIGHT -> FetchColors(
            isDark = false,
            canvas = Color(0xFFF4F5F7),
            surface = Color(0xFFFFFFFF),
            surfaceElevated = Color(0xFFFFFFFF),
            surfaceSubtle = Color(0xFFECEEF2),
            hairline = Color(0x120F172A),
            glassBg = Color(0xFFF4F5F7),
            glassTint = Color(0xC9FFFFFF),
            glassRimTop = Color(0xD9FFFFFF),
            glassRimBottom = Color(0x140F172A),
            textPrimary = Color(0xFF0F172A),
            textSecondary = Color(0xFF5B6475),
            textTertiary = Color(0xFF8C96A6),
            accent = accentPair.first,
            onAccent = accentPair.second,
            accentSoft = accentPair.first.copy(alpha = 0.12f),
            success = Color(0xFF059669),
            warning = Color(0xFFD97706),
            danger = Color(0xFFE11D48),
            track = Color(0x140F172A),
        )
    }

    val m3Scheme = if (isDark) {
        darkColorScheme(
            primary = colors.accent,
            onPrimary = colors.onAccent,
            secondary = colors.accent,
            background = colors.canvas,
            surface = colors.surface,
            surfaceVariant = colors.surfaceElevated,
            onBackground = colors.textPrimary,
            onSurface = colors.textPrimary,
            onSurfaceVariant = colors.textSecondary,
            error = colors.danger,
            outline = colors.hairline,
        )
    } else {
        lightColorScheme(
            primary = colors.accent,
            onPrimary = colors.onAccent,
            secondary = colors.accent,
            background = colors.canvas,
            surface = colors.surface,
            surfaceVariant = colors.surfaceSubtle,
            onBackground = colors.textPrimary,
            onSurface = colors.textPrimary,
            onSurfaceVariant = colors.textSecondary,
            error = colors.danger,
            outline = colors.hairline,
        )
    }

    CompositionLocalProvider(LocalFetchColors provides colors) {
        MaterialTheme(
            colorScheme = m3Scheme,
            typography = FetchTypography,
            content = content,
        )
    }
}

/**
 * Calm canvas backdrop: strictly no muddy bottom blobs.
 * Adds only a whisper of top luminance when a download is actively running.
 */
@Composable
fun AmbientGlassBackdrop(
    glassLevel: GlassLevel,
    activeGlowAlpha: Float = 0.0f,
    modifier: Modifier = Modifier,
) {
    val c = FetchTheme.colors
    Box(modifier = modifier.fillMaxSize().background(c.canvas)) {
        if (glassLevel != GlassLevel.OFF && c.isDark && activeGlowAlpha > 0.01f) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(c.accent.copy(alpha = activeGlowAlpha), Color.Transparent),
                        center = Offset(w * 0.5f, -h * 0.06f),
                        radius = w * 0.85f,
                    ),
                    center = Offset(w * 0.5f, -h * 0.06f),
                    radius = w * 0.85f,
                )
            }
        }
    }
}

/**
 * Liquid Glass modifier reserved STRICTLY for floating navigation/control layers
 * (bottom dock capsule, circular + island, top floating buttons). Never used on list rows.
 */
@Composable
fun Modifier.floatingGlass(
    hazeState: HazeState,
    glassLevel: GlassLevel,
    shape: Shape,
    elevation: Dp = 10.dp,
): Modifier {
    val c = FetchTheme.colors
    val rim = Brush.verticalGradient(listOf(c.glassRimTop, c.glassRimBottom))
    val base = this
        .then(
            if (elevation > 0.dp) {
                Modifier.shadow(
                    elevation = elevation,
                    shape = shape,
                    ambientColor = if (c.isDark) Color.Black.copy(alpha = 0.45f) else Color(0x220F172A),
                    spotColor = if (c.isDark) Color.Black.copy(alpha = 0.55f) else Color(0x220F172A),
                )
            } else {
                Modifier
            },
        )
        .clip(shape)

    return when (glassLevel) {
        GlassLevel.FULL -> base
            .hazeEffect(
                state = hazeState,
                style = HazeStyle(
                    backgroundColor = c.glassBg,
                    tint = HazeTint(c.glassTint),
                    blurRadius = 18.dp,
                    noiseFactor = if (c.isDark) 0.03f else 0.015f,
                ),
            )
            .border(0.75.dp, rim, shape)
        GlassLevel.LIGHT -> base
            .background(c.surfaceElevated.copy(alpha = if (c.isDark) 0.90f else 0.94f), shape)
            .border(0.75.dp, rim, shape)
        GlassLevel.OFF -> base
            .background(c.surfaceElevated, shape)
            .border(0.75.dp, c.hairline, shape)
    }
}

fun Modifier.staticGlassBar(hazeState: HazeState, glassLevel: GlassLevel): Modifier = when (glassLevel) {
    GlassLevel.FULL -> this.hazeEffect(
        state = hazeState,
        style = HazeStyle(
            backgroundColor = Color(0xFF0E1015),
            tint = HazeTint(Color(0xA612141A)),
            blurRadius = 14.dp,
            noiseFactor = 0.03f,
        ),
    )
    GlassLevel.LIGHT -> this.background(Color(0xD912141A))
    GlassLevel.OFF -> this.background(Color(0xFF14161C))
}

/**
 * Calm tonal content surface (ZERO per-item blur, locked at 120 Hz on Helio G99 / Mali-G57).
 */
@Composable
fun TonalCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 22.dp,
    elevated: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val c = FetchTheme.colors
    val shape = RoundedCornerShape(cornerRadius)
    val fill = if (elevated) c.surfaceElevated else c.surface
    val shadowMod = if (!c.isDark) {
        Modifier.shadow(
            elevation = 3.dp,
            shape = shape,
            ambientColor = Color(0x140F172A),
            spotColor = Color(0x120F172A),
        )
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .then(shadowMod)
            .clip(shape)
            .background(fill, shape)
            .border(0.75.dp, c.hairline, shape),
        content = content,
    )
}

/**
 * Legacy wrapper used by ShareActivity so existing flows adopt the new calm surface automatically.
 */
@Composable
fun GlassCard(
    glassLevel: GlassLevel,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 22.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    TonalCard(
        modifier = modifier,
        cornerRadius = cornerRadius,
        elevated = glassLevel != GlassLevel.OFF,
        content = content,
    )
}
