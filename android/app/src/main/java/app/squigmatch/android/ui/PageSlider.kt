package app.squigmatch.android.ui

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import app.squigmatch.shared.ui.components.SmSlider
import app.squigmatch.shared.ui.components.sliderValue
import app.squigmatch.shared.ui.tokens.LocalSmDensity

/**
 * [SmSlider] for a page that scrolls: only a sideways drag or a tap moves it, so a swipe up or down that starts on it
 * scrolls the page. A drag calls [onStart] and [onEnd] around its changes (one undo step). [SmSlider] underneath
 * draws it and speaks to screen readers; the layer on top takes the touches.
 */
@Composable
fun PageSlider(
    value: Float,
    onChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    contentDescription: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    enabled: Boolean = true,
    origin: Float = valueRange.start,
    /** The value as said aloud ("+2.0 dB"). */
    valueText: String? = null,
    onStart: () -> Unit = {},
    onEnd: () -> Unit = {},
) {
    val inset = LocalSmDensity.current.sliderThumb / 2
    val change by rememberUpdatedState(onChange)
    val start by rememberUpdatedState(onStart)
    val end by rememberUpdatedState(onEnd)
    val range by rememberUpdatedState(valueRange)
    val dragging = remember { mutableStateOf(false) }
    // a rotation in the middle of a drag must not leave the drag's undo step open
    DisposableEffect(Unit) { onDispose { if (dragging.value) { dragging.value = false; end() } } }

    Box(modifier) {
        SmSlider(
            value = value, onValueChange = { change(it) }, valueRange = valueRange, enabled = enabled, origin = origin,
            contentDescription = contentDescription,
            modifier = Modifier.fillMaxWidth().semantics { if (valueText != null) stateDescription = valueText },
        )
        if (enabled) {
            fun at(x: Float, width: Int, density: Float): Float {
                val i = inset.value * density
                return sliderValue((x - i) / (width - 2 * i).coerceAtLeast(1f), range, 0)
            }
            fun finish() {
                if (dragging.value) { dragging.value = false; end() }
            }
            Box(
                Modifier.matchParentSize()
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures(
                            onDragStart = { dragging.value = true; start() },
                            onDragEnd = { finish() },
                            onDragCancel = { finish() },
                        ) { c, _ -> c.consume(); change(at(c.position.x, size.width, density)) }
                    }
                    .pointerInput(Unit) { detectTapGestures { p -> change(at(p.x, size.width, density)) } },
            )
        }
    }
}
