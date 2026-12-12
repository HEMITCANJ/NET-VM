/* NETVM addition, 2026-12-12: KernelSU-style dark shell with iOS 26 liquid glass surfaces. GPL-3.0; see LICENSE. */
package app.aemu.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * The wallpaper the glass sits on.
 *
 * KernelSU's signature is a near-black shell with one saturated green; iOS 26 glass reads as glass only when there is
 * something colourful behind it. Three slow aurora blobs (green, blue, violet) drift under a dark wash. It is a plain
 * Canvas: no blur, no per-frame allocation, and it is drawn once behind the whole screen instead of per card.
 *
 * The drift is decoration and must not cost battery: it does not run at all in power-save mode or with the system's
 * animations switched off, and while it runs the phase is quantised, so the screen is redrawn a few times a second
 * instead of on every frame.
 */
@Composable
fun NetVmBackdrop(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val animate = remember(ctx) {
        val power = ctx.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
        power?.isPowerSaveMode != true &&
            android.provider.Settings.Global.getFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }
    val phase = if (animate) {
        val drift = rememberInfiniteTransition(label = "netvm-aurora")
        val raw = drift.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(28_000, easing = LinearEasing), RepeatMode.Reverse),
            label = "phase",
        )
        // one step moves a blob by about a pixel on a phone screen: no visible difference, a fraction of the redraws
        remember { derivedStateOf { (raw.value * AURORA_STEPS).roundToInt() / AURORA_STEPS } }
    } else remember { mutableStateOf(0f) }
    val scheme = MaterialTheme.colorScheme
    Box(modifier.background(scheme.background)) {
        androidx.compose.foundation.Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            val p = phase.value
            val travel = w * 0.22f
            // base wash: a touch lighter in the middle, so glass edges have something to sit on
            drawRect(
                Brush.verticalGradient(
                    listOf(
                        scheme.background,
                        scheme.surfaceContainerLow,
                        scheme.background,
                    )
                )
            )
            fun blob(cx: Float, cy: Float, radius: Float, color: Color, alpha: Float) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(color.copy(alpha = alpha), Color.Transparent),
                        center = Offset(cx, cy),
                        radius = radius,
                    ),
                    radius = radius,
                    center = Offset(cx, cy),
                )
            }
            blob(w * 0.18f + travel * p, h * 0.14f, w * 0.62f, scheme.primary, 0.16f)
            blob(w * 0.92f - travel * p, h * 0.34f, w * 0.55f, scheme.secondary, 0.13f)
            blob(w * 0.45f, h * 0.92f - travel * 0.6f * p, w * 0.75f, scheme.tertiary, 0.10f)
            // KernelSU-style vignette: darker at the very top and bottom
            drawRect(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.22f),
                    0.25f to Color.Transparent,
                    0.8f to Color.Transparent,
                    1f to Color.Black.copy(alpha = 0.28f),
                )
            )
        }
        content()
    }
}

/** Steps the aurora's phase is quantised to (see [NetVmBackdrop]). */
private const val AURORA_STEPS = 240f

/**
 * iOS 26 liquid glass surface: a translucent gradient fill, a hairline rim that catches the light, a bright top edge
 * and a soft drop shadow. Optionally clickable, with the same springy press the machine cards use.
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 24.dp,
    alpha: Float = 0.09f,
    borderAlpha: Float = 0.16f,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    val line = MaterialTheme.colorScheme.onSurface
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val scale = if (pressed) 0.985f else 1f

    Box(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(8.dp, shape, clip = false, ambientColor = Color.Black.copy(alpha = 0.35f), spotColor = Color.Black.copy(alpha = 0.45f))
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    0f to line.copy(alpha = alpha + 0.05f),
                    0.55f to line.copy(alpha = alpha * 0.7f),
                    1f to line.copy(alpha = alpha * 0.45f),
                )
            )
            .border(
                1.dp,
                Brush.verticalGradient(
                    0f to line.copy(alpha = borderAlpha),
                    0.5f to line.copy(alpha = borderAlpha * 0.55f),
                    1f to line.copy(alpha = borderAlpha * 0.35f),
                ),
                shape,
            )
            .then(if (onClick != null) Modifier.clickable(press, indication = null, onClick = onClick) else Modifier),
    ) {
        // the eye-catching top edge: a thin band of light just under the rim
        Box(
            Modifier.matchParentSize().clip(shape).background(
                Brush.verticalGradient(
                    0f to Color.White.copy(alpha = 0.10f),
                    0.10f to Color.White.copy(alpha = 0.02f),
                    0.25f to Color.Transparent,
                )
            )
        )
        Box(Modifier.padding(contentPadding), content = content)
    }
}

/** A glass card with padded content, for lists and settings. */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 24.dp,
    alpha: Float = 0.075f,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    GlassSurface(
        modifier = modifier,
        cornerRadius = cornerRadius,
        alpha = alpha,
        contentPadding = contentPadding,
        onClick = onClick,
        content = content,
    )
}

/** A small translucent capsule (status, "coming soon", counts). */
@Composable
fun GlassPill(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tint: Color = MaterialTheme.colorScheme.primary,
) {
    val shape = RoundedCornerShape(50)
    Row(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.38f))
            .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f), shape)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = tint, modifier = Modifier.width(14.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f))
    }
}

/**
 * Colours for the little "screen" artwork on a machine card, in NETVM's glass palette: the vendor is still readable,
 * but every gradient is deep enough for white text and translucent enough for the glass rim above it.
 */
internal val NetVmGreen = Color(0xFF3DDC84)
internal val NetVmBlue = Color(0xFF4F8CFF)
internal val NetVmViolet = Color(0xFF9B7BFF)
