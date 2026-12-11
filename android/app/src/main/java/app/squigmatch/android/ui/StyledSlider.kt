package app.squigmatch.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import app.squigmatch.android.ui.theme.GlassControlConstants
import app.squigmatch.android.ui.theme.LocalStyle
import app.squigmatch.android.ui.theme.drawGlassThumb
import app.squigmatch.android.ui.theme.glassEdge
import app.squigmatch.android.ui.theme.glassSliderFillAlpha
import app.squigmatch.android.ui.theme.glassThumbBrush
import app.squigmatch.android.ui.theme.isGlass

/**
 * The app's slider. Current: exactly the Material3 [Slider] with these arguments. Glass: the same slider (same gestures
 * and semantics) with a frosted pill track, an accent fill from the start to the value and a round glass thumb, as the
 * PC app's GrabSlider.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StyledSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val style = LocalStyle.current
    if (!style.isGlass) {
        Slider(
            value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled,
            valueRange = valueRange, steps = steps, onValueChangeFinished = onValueChangeFinished,
        )
        return
    }
    val light = !style.dark
    val accent = MaterialTheme.colorScheme.primary
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    // the Slider that takes a state (so the thumb and track can be replaced) keeps its value in the caller's hands
    val state = remember(valueRange, steps) { SliderState(value, steps, valueRange) }
    if (state.value != value) state.value = value
    Slider(
        state = state, onValueChange = onValueChange, modifier = modifier, enabled = enabled,
        onValueChangeFinished = onValueChangeFinished, interactionSource = source,
        thumb = { GlassSliderThumb(enabled, pressed, light) },
        track = { s -> GlassSliderTrack(s, enabled, light, accent) },
    )
}

@Composable
private fun GlassSliderThumb(enabled: Boolean, pressed: Boolean, light: Boolean) {
    // the box is the pressed size, so the thumb growing does not move the track's ends
    val box = (GlassControlConstants.SLIDER_THUMB_RADIUS + GlassControlConstants.SLIDER_PRESSED_GROW) * 2
    Box(
        Modifier.size(box.dp).drawWithCache {
            val r = (GlassControlConstants.SLIDER_THUMB_RADIUS + if (pressed) GlassControlConstants.SLIDER_PRESSED_GROW else 0f) * density
            val centre = Offset(size.width / 2f, size.height / 2f)
            val brush = glassThumbBrush(centre.y - r, centre.y + r, enabled)
            onDrawBehind { drawGlassThumb(centre, r, brush, light, density) }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GlassSliderTrack(state: SliderState, enabled: Boolean, light: Boolean, accent: androidx.compose.ui.graphics.Color) {
    val fillColour = accent.copy(alpha = glassSliderFillAlpha(enabled))
    val edge = glassEdge(light, GlassControlConstants.SLIDER_TRACK_EDGE_ALPHA)
    val body = glassEdge(light, GlassControlConstants.SLIDER_TRACK_FILL_ALPHA)
    Canvas(Modifier.fillMaxWidth().height(GlassControlConstants.SLIDER_TRACK.dp)) {
        val h = size.height
        val half = h / 2f
        val inset = (GlassControlConstants.SLIDER_THUMB_RADIUS + GlassControlConstants.SLIDER_PRESSED_GROW) * density
        val range = state.trackRange
        val f = if (range.endInclusive == range.start) 0f else ((state.value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
        // the pill, then the accent from the start to the thumb (the thumb centre travels from inset to width - inset)
        drawRoundRect(body, Offset.Zero, size, CornerRadius(half, half))
        val rim = GlassControlConstants.SLIDER_TRACK_EDGE_PX * density
        drawRoundRect(edge, Offset(rim / 2, rim / 2), Size(size.width - rim, h - rim), CornerRadius(half, half), style = Stroke(rim))
        val x0 = half
        val x1 = inset + f * (size.width - 2 * inset)
        if (x1 > x0) drawLine(fillColour, Offset(x0, half), Offset(x1, half), strokeWidth = h, cap = StrokeCap.Round)
    }
}
