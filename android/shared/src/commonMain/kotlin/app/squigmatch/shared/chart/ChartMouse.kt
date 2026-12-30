package app.squigmatch.shared.chart

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import kotlin.math.pow

internal fun wheelFactor(delta: Float) = 1.2f.pow(-delta.coerceIn(-10f, 10f))
internal fun scaleDb(current: Float, factor: Float) = (current * factor).coerceIn(1f, 40f)

/** Handle mouse motion before a scrolling parent. Leave taps (including double click) and touch
 * to the chart's existing gesture detectors. Read the latest callbacks without restarting a drag. */
@Composable
private fun Modifier.chartMouse(
    enabled: Boolean,
    hover: MutableState<Float?>,
    zoomed: Boolean,
    transform: (anchor: Float, pan: Float, factor: Float) -> Unit,
    scaleLevel: (Float) -> Unit,
): Modifier {
    val move = rememberUpdatedState(transform)
    val scale = rememberUpdatedState(scaleLevel)
    val canPan = rememberUpdatedState(zoomed)
    return pointerInput(enabled) {
        if (!enabled) {
            hover.value = null
            return@pointerInput
        }
        val left = MARGIN_LEFT.toPx()
        val right = MARGIN_RIGHT.toPx()
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull() ?: continue
                if (change.type != PointerType.Mouse || event.type == PointerEventType.Exit) {
                    hover.value = null
                    continue
                }
                val width = (size.width - left - right).coerceAtLeast(1f)
                val x = change.position.x
                hover.value = x.takeIf { it in left..(left + width) && change.position.y in 0f..size.height.toFloat() }
                if (change.isConsumed) continue
                when (event.type) {
                    PointerEventType.Scroll -> {
                        val dy = change.scrollDelta.y
                        if (dy == 0f || !dy.isFinite()) continue
                        val factor = wheelFactor(dy)
                        if (event.keyboardModifiers.isCtrlPressed) scale.value(factor)
                        else move.value(((x - left) / width).coerceIn(0f, 1f), 0f, factor)
                        // Consume even at the limits so the page stays put.
                        change.consume()
                    }
                    PointerEventType.Move -> if (canPan.value && change.pressed && event.buttons.isPrimaryPressed) {
                        move.value(0.5f, (x - change.previousPosition.x) / width, 1f)
                        change.consume()
                    }
                }
            }
        }
    }
}

internal class ChartInput(
    val modifier: Modifier,
    val window: FreqWindow,
    val level: Float,
    private val cursor: MutableState<Float?>,
    private val hover: MutableState<Float?>,
) {
    // Read only in the draw phase so hover does not recompose the whole chart.
    val cursorX: Float? get() = cursor.value ?: hover.value
}

@Composable
internal fun chartInput(
    enabled: Boolean,
    freqWindow: Pair<Float, Float>?,
    dbZoom: Float,
    onZoomGesture: ((Float, Float, Float) -> Unit)?,
    onDbScale: ((Float) -> Unit)?,
    onDoubleTap: (() -> Unit)?,
): ChartInput {
    val cursor = remember { mutableStateOf<Float?>(null) }
    val touch = remember { TouchState() }
    val zoomHandler = rememberUpdatedState(onZoomGesture)
    val hover = remember { mutableStateOf<Float?>(null) }
    // Inline Match has no external controls. Fullscreen and Compare own their viewport for export/reset.
    val localWindow = remember { mutableStateOf(FreqWindow.FULL) }
    val localDb = remember { mutableStateOf(1f) }
    val window = freqWindow?.let { FreqWindow(it.first, it.second) } ?: localWindow.value
    val level = if (onDbScale == null) dbZoom * localDb.value else dbZoom
    val doubleTapHandler = rememberUpdatedState<(() -> Unit)?> {
        localWindow.value = FreqWindow.FULL
        localDb.value = 1f
        onDoubleTap?.invoke()
    }
    val modifier = Modifier
        .onSizeChanged { touch.width = it.width.toFloat() }
        .chartMouse(
            enabled, hover, window.zoom > 1f,
            transform = onZoomGesture ?: { anchor, pan, factor ->
                localWindow.value = localWindow.value.transformed(factor, anchor, pan)
            },
            scaleLevel = onDbScale ?: { localDb.value = scaleDb(localDb.value, it) },
        )
        .cursorGestures(cursor, touch, doubleTapHandler)
        .then(if (onZoomGesture != null) Modifier.pinchGestures(touch, zoomHandler) else Modifier)
    return ChartInput(modifier, window, level, cursor, hover)
}
