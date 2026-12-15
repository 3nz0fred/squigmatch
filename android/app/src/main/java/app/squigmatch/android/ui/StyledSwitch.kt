package app.squigmatch.android.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.squigmatch.android.ui.theme.GlassControlConstants
import app.squigmatch.android.ui.theme.LocalStyle
import app.squigmatch.android.ui.theme.drawGlassThumb
import app.squigmatch.android.ui.theme.glassEdge
import app.squigmatch.android.ui.theme.glassSwitchAlphas
import app.squigmatch.android.ui.theme.glassThumbBrush
import app.squigmatch.android.ui.theme.isGlass

private val OUT_CUBIC = CubicBezierEasing(0.215f, 0.61f, 0.355f, 1f)

/**
 * The app's switch. Current: exactly the Material3 [Switch]. Glass: the PC app's toggle (a frosted track that fills with
 * the theme's primary colour, a round glass thumb), the same 52 x 32 dp size and the same touch handling.
 */
@Composable
fun StyledSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val style = LocalStyle.current
    if (!style.isGlass) {
        Switch(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled)
        return
    }
    val light = !style.dark
    val t = animateFloatAsState(if (checked) 1f else 0f, tween(GlassControlConstants.SWITCH_DURATION_MS, easing = OUT_CUBIC), label = "switch")
    val toggle = if (onCheckedChange != null) {
        Modifier.minimumInteractiveComponentSize().toggleable(
            value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange,
        )
    } else Modifier
    val primary = MaterialTheme.colorScheme.primary
    Box(
        modifier.then(toggle).size(52.dp, 32.dp).drawWithCache {
            val h = size.height
            val k = h / GlassControlConstants.SWITCH_TRACK_H        // the 38 x 22 design, scaled to fill 52 x 32
            val inset = GlassControlConstants.SWITCH_INSET * k
            val d = h - 2 * inset
            val cy = h / 2f
            val brush = glassThumbBrush(cy - d / 2f, cy + d / 2f, enabled)
            val radius = CornerRadius(h / 2f, h / 2f)
            val rim = GlassControlConstants.SWITCH_EDGE_PX * density
            val inner = Size(size.width - rim, h - rim)
            onDrawBehind {
                val tv = t.value
                val a = glassSwitchAlphas(enabled, tv)
                drawRoundRect(glassEdge(light, a.fill), Offset(rim / 2, rim / 2), inner, radius)
                drawRoundRect(glassEdge(light, a.edge), Offset(rim / 2, rim / 2), inner, radius, style = Stroke(rim))
                drawRoundRect(primary.copy(alpha = a.on), Offset.Zero, size, radius)
                val cx = inset + d / 2f + tv * (size.width - d - 2 * inset)
                drawGlassThumb(Offset(cx, cy), d / 2f, brush, light, density)
            }
        },
    )
}
