package net.netvm.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import net.netvm.app.ui.theme.GlassStyle
import net.netvm.app.ui.theme.LocalNetVmGlass

/**
 * A liquid-glass pane.
 *
 * Backdrop blur needs a render target the composition cannot sample from, so the effect is
 * approximated with a translucent fill, a hairline border and a top-edge highlight — the three cues
 * that actually make glass read as glass. [style] carries the radii and opacities so every pane in
 * the app agrees.
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    style: GlassStyle = LocalNetVmGlass,
    shape: Shape = RoundedCornerShape(style.cornerRadius.dp),
    onClick: (() -> Unit)? = null,
    contentAlignment: Alignment = Alignment.CenterStart,
    content: @Composable BoxScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }

    var base = modifier
        .shadow(if (style.elevation > 0f) style.elevation.dp else 0.dp, shape, clip = false)
        .clip(shape)
        .background(style.containerColor, shape)
        .border(1.dp, style.borderColor, shape)

    if (onClick != null) {
        base = base.clickable(interactionSource = interaction, indication = null, onClick = onClick)
    }

    Box(modifier = base, contentAlignment = contentAlignment, content = content)
}

/** The bright top edge that sells the "pane of glass" reading. */
@Composable
fun Modifier.glassHighlight(style: GlassStyle = LocalNetVmGlass): Modifier = this.then(
    Modifier.border(
        width = 1.dp,
        color = style.highlightColor,
        shape = RoundedCornerShape(style.cornerRadius.dp),
    ),
)
