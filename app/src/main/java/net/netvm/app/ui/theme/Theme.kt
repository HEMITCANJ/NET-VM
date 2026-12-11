package net.netvm.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * NETVM visual identity.
 *
 * Two influences, deliberately layered rather than blended into mush: the **KernelSU kit** supplies
 * the structure — dense rows, monospace accents, a restrained dark palette with one signal colour —
 * while **iOS liquid glass** supplies the surfaces: translucent, blurred, softly bordered panels
 * that read as panes floating over the wallpaper rather than as flat cards.
 */

// ---------------------------------------------------------------- palette

object NetVmPalette {
    val Background = Color(0xFF0A0C10)
    val BackgroundElevated = Color(0xFF11141B)

    /** The single "signal" colour: used for anything actionable or live. */
    val Accent = Color(0xFF4F8CFF)
    val AccentSoft = Color(0xFF7FA9FF)

    /** KernelSU's green, reserved for root / success so it never competes with [Accent]. */
    val Root = Color(0xFF3DDC84)
    val RootSoft = Color(0xFF7CE7C4)

    val Warning = Color(0xFFFFB340)
    val Danger = Color(0xFFFF6B6B)

    val TextPrimary = Color(0xFFF2F4F8)
    val TextSecondary = Color(0xFFA8B0C0)
    val TextTertiary = Color(0xFF6C7486)

    /** Hairline borders on glass panes — barely there, but they define the edge. */
    val GlassBorder = Color(0x1FFFFFFF)
    val GlassHighlight = Color(0x33FFFFFF)

    /** Tint of the guest screen frame, so the emulator bezel reads as a separate object. */
    val GuestBezel = Color(0xFF1A1F2A)
}

// ---------------------------------------------------------------- glass

/**
 * Sizing and shading constants for the liquid-glass surfaces.
 *
 * Grouped in one place because every pane in the app must use the same radii and opacities —
 * mismatched glass is instantly readable as wrong.
 */
@Immutable
data class GlassStyle(
    val cornerRadius: Float,
    val containerColor: Color,
    val borderColor: Color,
    val highlightColor: Color,
    val blurRadius: Float,
    val elevation: Float,
) {
    companion object {
        /** Default pane: list rows, settings groups, dialogs. */
        val Pane = GlassStyle(
            cornerRadius = 22f,
            containerColor = Color(0x14FFFFFF),
            borderColor = NetVmPalette.GlassBorder,
            highlightColor = NetVmPalette.GlassHighlight,
            blurRadius = 18f,
            elevation = 0f,
        )

        /** Floating controls: the FAB, transport buttons over the guest screen. */
        val Floating = GlassStyle(
            cornerRadius = 28f,
            containerColor = Color(0x24FFFFFF),
            borderColor = Color(0x2EFFFFFF),
            highlightColor = Color(0x40FFFFFF),
            blurRadius = 24f,
            elevation = 6f,
        )

        /** Subtle inset pane: chips, badges, code-ish readouts. */
        val Inset = GlassStyle(
            cornerRadius = 12f,
            containerColor = Color(0x0FFFFFFF),
            borderColor = Color(0x14FFFFFF),
            highlightColor = Color(0x1FFFFFFF),
            blurRadius = 10f,
            elevation = 0f,
        )
    }
}

private val LocalGlassStyle = staticCompositionLocalOf { GlassStyle.Pane }

/** Ambient glass style, so a component can inherit the pane it is rendered inside. */
val LocalNetVmGlass: GlassStyle
    @Composable
    @ReadOnlyComposable
    get() = LocalGlassStyle.current

@Composable
fun ProvideGlassStyle(style: GlassStyle, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalGlassStyle provides style, content = content)
}

// ---------------------------------------------------------------- material

private val DarkColors = darkColorScheme(
    primary = NetVmPalette.Accent,
    onPrimary = Color.White,
    primaryContainer = NetVmPalette.Accent.copy(alpha = 0.18f),
    onPrimaryContainer = NetVmPalette.AccentSoft,
    secondary = NetVmPalette.RootSoft,
    onSecondary = Color(0xFF04140C),
    background = NetVmPalette.Background,
    onBackground = NetVmPalette.TextPrimary,
    surface = NetVmPalette.BackgroundElevated,
    onSurface = NetVmPalette.TextPrimary,
    surfaceVariant = Color(0xFF171B24),
    onSurfaceVariant = NetVmPalette.TextSecondary,
    outline = NetVmPalette.TextTertiary,
    error = NetVmPalette.Danger,
    onError = Color.White,
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF1B5FE0),
    onPrimary = Color.White,
    secondary = Color(0xFF0E9E5B),
    onSecondary = Color.White,
    background = Color(0xFFF4F6FA),
    onBackground = Color(0xFF12151B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF12151B),
    surfaceVariant = Color(0xFFE7EAF1),
    onSurfaceVariant = Color(0xFF4A5261),
    outline = Color(0xFF8A92A3),
    error = Color(0xFFC62828),
    onError = Color.White,
)

private val NetVmTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 34.sp,
        letterSpacing = (-0.5).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelSmall = TextStyle(
        // The KernelSU-kit tell: metadata and identifiers are set in mono.
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        letterSpacing = 0.4.sp,
    ),
)

/**
 * NETVM theme.
 *
 * [darkTheme] is honoured but the guest screen is always dark, so light mode only ever affects the
 * chrome around it — which is why the light scheme stays close to the dark one in structure.
 */
@Composable
fun NetVmTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = NetVmTypography,
        content = content,
    )
}
