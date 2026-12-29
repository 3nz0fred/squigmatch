package app.squigmatch.shared.ui.components

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import kotlin.math.roundToInt

/** Where [value] sits along [range], 0..1. */
fun sliderFraction(value: Float, range: ClosedFloatingPointRange<Float>): Float =
    if (range.endInclusive == range.start) 0f else ((value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)

/** The value at [fraction] (0..1) along [range], snapped to [steps] equal intervals when steps > 0. */
fun sliderValue(fraction: Float, range: ClosedFloatingPointRange<Float>, steps: Int): Float {
    val f = fraction.coerceIn(0f, 1f).let { if (steps > 0) (it * steps).roundToInt() / steps.toFloat() else it }
    return range.start + f * (range.endInclusive - range.start)
}

/**
 * A filled-track slider with a round thumb. The fill runs from [origin] (the range start by default; pass 0 on a
 * range of -6..6 for a bipolar slider) to the thumb. [ticks] are values to mark on the track. The whole height of the
 * density's target is the hit area; arrow keys move it when focused.
 */
@Composable
fun SmSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    enabled: Boolean = true,
    origin: Float = valueRange.start,
    ticks: List<Float> = emptyList(),
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    /** A double-click on the slider (back to its middle, say). */
    onDoubleClick: (() -> Unit)? = null,
    /** The spoken name of the slider ("Bass"). */
    contentDescription: String? = null,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val st = interactionSource.smInteraction(enabled)
    val focus = remember { FocusRequester() }
    var dragging by remember { mutableStateOf(false) }
    val sliding = remember { booleanArrayOf(false) }   // a drag took over from the press: its release is the end
    val doubled by rememberUpdatedState(onDoubleClick)
    var width by remember { mutableStateOf(1) }
    val current by rememberUpdatedState(value)
    val change by rememberUpdatedState(onValueChange)
    val finished by rememberUpdatedState(onValueChangeFinished)
    val range by rememberUpdatedState(valueRange)
    val stepCount by rememberUpdatedState(steps)
    val radius = d.sliderThumb / 2
    val pressed = dragging || st.pressed
    fun fractionAt(x: Float, density: Float): Float {
        val inset = radius.value * density
        return ((x - inset) / (width - 2 * inset).coerceAtLeast(1f)).coerceIn(0f, 1f)
    }

    androidx.compose.foundation.layout.Box(
        modifier.height(d.target).alpha(if (enabled) 1f else 0.45f)
            .onSizeChanged { width = it.width.coerceAtLeast(1) }
            .semantics {
                if (contentDescription != null) this.contentDescription = contentDescription
                if (!enabled) disabled()
                progressBarRangeInfo = ProgressBarRangeInfo(current.coerceIn(range.start, range.endInclusive), range.start..range.endInclusive)
                if (enabled) setProgress { v -> change(v.coerceIn(range.start, range.endInclusive)); finished?.invoke(); true }
            }
            .hoverable(interactionSource, enabled)
            .focusRequester(focus)
            .focusable(enabled, interactionSource)
            .onKeyEvent { e ->
                if (!enabled || e.type != KeyEventType.KeyDown) return@onKeyEvent false
                val span = range.endInclusive - range.start
                val step = if (stepCount > 0) span / stepCount else span / 20f
                when (e.key) {
                    Key.DirectionRight, Key.DirectionUp -> { change((current + step).coerceIn(range.start, range.endInclusive)); finished?.invoke(); true }
                    Key.DirectionLeft, Key.DirectionDown -> { change((current - step).coerceIn(range.start, range.endInclusive)); finished?.invoke(); true }
                    Key.MoveHome -> { change(range.start); finished?.invoke(); true }
                    Key.MoveEnd -> { change(range.endInclusive); finished?.invoke(); true }
                    else -> false
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onDoubleTap = if (onDoubleClick == null) null else { _ -> doubled?.invoke() },
                    onPress = { p ->
                        sliding[0] = false
                        dragging = true
                        focus.requestFocus()
                        change(sliderValue(fractionAt(p.x, density), range, stepCount))
                        val released = tryAwaitRelease()
                        // cancelled because it became a drag: the slide is one change until that ends
                        if (released || !sliding[0]) { dragging = false; finished?.invoke() }
                    },
                )
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectDragGestures(
                    onDragStart = { sliding[0] = true; dragging = true },
                    onDragEnd = { dragging = false; finished?.invoke() },
                    onDragCancel = { dragging = false; finished?.invoke() },
                ) { c, _ -> c.consume(); change(sliderValue(fractionAt(c.position.x, density), range, stepCount)) }
            }
            .drawBehind {
                val dn = density
                val r = radius.toPx() + (if (pressed) 1.dp.toPx() else 0f)
                val inset = radius.toPx()
                val usable = (size.width - 2 * inset).coerceAtLeast(1f)
                val cy = size.height / 2
                val frac = sliderFraction(current, range)
                val at0 = sliderFraction(origin, range)
                fun xOf(f: Float) = inset + usable * f
                val track = 4.dp.toPx()
                drawRoundRect(t.track, Offset(inset, cy - track / 2), Size(usable, track), CornerRadius(track / 2))
                val a = xOf(minOf(at0, frac))
                val b = xOf(maxOf(at0, frac))
                val fillColour = if (enabled) t.ac else t.line3
                drawRoundRect(fillColour, Offset(a, cy - track / 2), Size(b - a, track), CornerRadius(track / 2))
                // light themes: the bright fill is under 3:1 on the panel, so the filled part gets a fine edge in the darker signal tone
                if (enabled && !t.dark && b - a > 0f) drawRoundRect(t.acOutline, Offset(a, cy - track / 2), Size(b - a, track), CornerRadius(track / 2), style = Stroke(1.dp.toPx()))
                for (tick in ticks) drawRoundRect(t.line3, Offset(xOf(sliderFraction(tick, range)) - dn, cy - 5.dp.toPx()), Size(2 * dn, 10.dp.toPx()), CornerRadius(dn))
                val cx = xOf(frac)
                if (st.focused) drawCircle(t.acText, r + 4.dp.toPx(), Offset(cx, cy), style = Stroke(2.dp.toPx()))
                drawCircle(Color.Black.copy(alpha = if (t.dark) 0.35f else 0.18f), r, Offset(cx, cy + 1.dp.toPx()))
                drawCircle(t.line2, r + 1.dp.toPx(), Offset(cx, cy))
                drawCircle(t.thumb, r, Offset(cx, cy))
                val dot = r * (if (st.hovered || pressed) 0.6f else 0.5f)
                drawCircle(if (enabled) t.ac else t.tx2, dot, Offset(cx, cy))
            },
    )
}
