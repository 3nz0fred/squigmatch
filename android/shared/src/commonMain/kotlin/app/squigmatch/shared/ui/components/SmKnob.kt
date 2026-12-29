package app.squigmatch.shared.ui.components

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import kotlin.math.cos
import kotlin.math.sin

/**
 * A rotary knob (the EQ editor's frequency, gain and width): 270 degrees of travel with ticks, a filled arc, a round
 * cap and a pointer. Drag up or down (or scroll) to turn it; arrow keys when focused. [bipolar] fills from the middle.
 * [colour] is the arc and pointer colour (a band colour); it defaults to the signal (the text tone, legible as a thin arc in light mode).
 */
@Composable
fun SmKnob(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    enabled: Boolean = true,
    bipolar: Boolean = false,
    size: Dp = LocalSmDensity.current.knob,
    colour: Color? = null,
    onValueChangeFinished: (() -> Unit)? = null,
    /** The spoken name of the knob ("Gain"). */
    contentDescription: String? = null,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val t = LocalSmTokens.current
    val st = interactionSource.smInteraction(enabled)
    val focus = remember { FocusRequester() }
    var dragging by remember { mutableStateOf(false) }
    val current by rememberUpdatedState(value)
    val change by rememberUpdatedState(onValueChange)
    val finished by rememberUpdatedState(onValueChangeFinished)
    val range by rememberUpdatedState(valueRange)
    val arc = if (enabled) (colour ?: t.acText) else t.line3
    val pressed = dragging || st.pressed
    fun move(deltaFraction: Float) {
        val span = range.endInclusive - range.start
        change((current + deltaFraction * span).coerceIn(range.start, range.endInclusive))
    }
    Box(
        modifier.size(size).alpha(if (enabled) 1f else 0.45f)
            .semantics {
                if (contentDescription != null) this.contentDescription = contentDescription
                if (!enabled) disabled()
                progressBarRangeInfo = ProgressBarRangeInfo(current.coerceIn(range.start, range.endInclusive), range.start..range.endInclusive)
                if (enabled) setProgress { v -> change(v.coerceIn(range.start, range.endInclusive)); true }
            }
            .hoverable(interactionSource, enabled)
            .focusRequester(focus)
            .focusable(enabled, interactionSource)
            .onKeyEvent { e ->
                if (!enabled || e.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (e.key) {
                    Key.DirectionUp, Key.DirectionRight -> { move(0.02f); finished?.invoke(); true }
                    Key.DirectionDown, Key.DirectionLeft -> { move(-0.02f); finished?.invoke(); true }
                    Key.MoveHome -> { change(range.start); finished?.invoke(); true }
                    Key.MoveEnd -> { change(range.endInclusive); finished?.invoke(); true }
                    else -> false
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                // the value is accumulated here during a drag, not read back from the recomposed state
                var acc = 0f
                detectDragGestures(
                    onDragStart = { dragging = true; focus.requestFocus(); acc = current },
                    onDragEnd = { dragging = false; finished?.invoke() },
                    onDragCancel = { dragging = false; finished?.invoke() },
                ) { c, drag ->
                    c.consume()
                    val span = range.endInclusive - range.start
                    acc = (acc - drag.y / 150.dp.toPx() * span).coerceIn(range.start, range.endInclusive)
                    change(acc)
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent()
                        if (e.type == PointerEventType.Scroll) {
                            val dy = e.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                            if (dy != 0f) { move(-dy * 0.03f); finished?.invoke(); e.changes.forEach { it.consume() } }
                        }
                    }
                }
            }
            .drawBehind {
                // drawn on the 72 unit grid of the prototype's knob, scaled to the size
                val u = this.size.minDimension / 72f
                val c = Offset(this.size.width / 2, this.size.height / 2)
                val a0 = 135f
                val sweep = 270f
                val frac = sliderFraction(current, range)
                fun pt(deg: Float, r: Float) = Offset(c.x + r * u * cos(Math.toRadians(deg.toDouble())).toFloat(), c.y + r * u * sin(Math.toRadians(deg.toDouble())).toFloat())
                for (k in 0..10) drawLine(t.line3, pt(a0 + sweep * k / 10, 33f), pt(a0 + sweep * k / 10, 36f), 1.2f * u)
                val r = 26f * u
                val box = Size(2 * r, 2 * r)
                val tl = Offset(c.x - r, c.y - r)
                drawArc(t.track, a0, sweep, false, tl, box, style = Stroke(5f * u, cap = StrokeCap.Round))
                val from = if (bipolar) a0 + sweep / 2 else a0
                val to = a0 + sweep * frac
                val lo = minOf(from, to)
                val span = kotlin.math.abs(to - from).coerceAtLeast(0.5f)
                drawArc(arc, lo, span, false, tl, box, style = Stroke(5f * u, cap = StrokeCap.Round))
                if (st.focused) drawCircle(t.acText, 22.5f * u, c, style = Stroke(2.dp.toPx()))
                drawCircle(if (st.hovered) lerp(t.thumb, t.tx, 0.08f) else t.thumb, 19f * u, c)
                drawCircle(if (pressed) t.acText else t.line2, 19f * u, c, style = Stroke(if (pressed) 2.dp.toPx() else 1.dp.toPx()))
                drawLine(arc, c, pt(a0 + sweep * frac, 16f), 3f * u, StrokeCap.Round)
            },
    )
}
