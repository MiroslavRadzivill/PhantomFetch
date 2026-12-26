package com.neuromaniac.phantomfetch.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.neuromaniac.phantomfetch.data.GlassLevel
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

object FetchPalette {
    val Background = Color(0xFF0A0A0C)
    val AccentCyan = Color(0xFF38BDF8)
    val AccentViolet = Color(0xFF8B5CF6)
    val AccentEmerald = Color(0xFF10B981)
    val AccentAmber = Color(0xFFF59E0B)
    val AccentRose = Color(0xFFF43F5E)
    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFF94A3B8)
    val CardFillFull = Color(0x10FFFFFF)
    val CardFillLight = Color(0x14FFFFFF)
    val CardFillOff = Color(0xFF15161B)
    val RimTop = Color(0x42FFFFFF)
    val RimBottom = Color(0x0AFFFFFF)
}

private val DarkScheme = darkColorScheme(
    primary = FetchPalette.AccentCyan,
    secondary = FetchPalette.AccentViolet,
    tertiary = FetchPalette.AccentEmerald,
    background = FetchPalette.Background,
    surface = FetchPalette.CardFillOff,
    onPrimary = Color(0xFF06131C),
    onBackground = FetchPalette.TextPrimary,
    onSurface = FetchPalette.TextPrimary,
)

@Composable
fun PhantomFetchTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkScheme,
        content = content,
    )
}

/**
 * Dark canvas (#0A0A0C) with soft ambient radial blobs so static Haze glass bars have
 * luminous color behind them without any animated background shaders.
 */
@Composable
fun AmbientGlassBackdrop(
    glassLevel: GlassLevel,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize().background(FetchPalette.Background)) {
        if (glassLevel != GlassLevel.OFF) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(FetchPalette.AccentCyan.copy(alpha = 0.22f), Color.Transparent),
                        center = Offset(w * 0.16f, h * 0.10f),
                        radius = w * 0.72f,
                    ),
                    center = Offset(w * 0.16f, h * 0.10f),
                    radius = w * 0.72f,
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(FetchPalette.AccentViolet.copy(alpha = 0.20f), Color.Transparent),
                        center = Offset(w * 0.88f, h * 0.34f),
                        radius = w * 0.68f,
                    ),
                    center = Offset(w * 0.88f, h * 0.34f),
                    radius = w * 0.68f,
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(FetchPalette.AccentEmerald.copy(alpha = 0.13f), Color.Transparent),
                        center = Offset(w * 0.35f, h * 0.88f),
                        radius = w * 0.65f,
                    ),
                    center = Offset(w * 0.35f, h * 0.88f),
                    radius = w * 0.65f,
                )
            }
        }
    }
}

/**
 * Modifier for static glass bars ONLY (top bar, bottom nav bar, intercept sheet).
 * Uses Haze 14dp on FULL, lighter tint without heavy blur on LIGHT, solid on OFF.
 */
fun Modifier.staticGlassBar(hazeState: HazeState, glassLevel: GlassLevel): Modifier = when (glassLevel) {
    GlassLevel.FULL -> this.hazeEffect(
        state = hazeState,
        style = HazeStyle(
            backgroundColor = Color(0xFF0A0A0C),
            tint = HazeTint(Color(0x9A0D0E12)),
            blurRadius = 14.dp,
            noiseFactor = 0.04f,
        ),
    )
    GlassLevel.LIGHT -> this.background(Color(0xCC0E1015))
    GlassLevel.OFF -> this.background(Color(0xFF111217))
}

/**
 * List-friendly glass card with ZERO per-item blur and ZERO AGSL overhead
 * so LazyColumn scrolls smoothly at 120 Hz on Helio G99 / Mali-G57.
 */
@Composable
fun GlassCard(
    glassLevel: GlassLevel,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    val fill = when (glassLevel) {
        GlassLevel.FULL -> FetchPalette.CardFillFull
        GlassLevel.LIGHT -> FetchPalette.CardFillLight
        GlassLevel.OFF -> FetchPalette.CardFillOff
    }
    val borderBrush = Brush.linearGradient(
        colors = if (glassLevel == GlassLevel.OFF) {
            listOf(Color(0x1FFFFFFF), Color(0x12FFFFFF))
        } else {
            listOf(FetchPalette.RimTop, FetchPalette.RimBottom)
        },
    )
    Box(
        modifier = modifier
            .clip(shape)
            .background(fill, shape)
            .border(1.dp, borderBrush, shape),
        content = content,
    )
}
