package app.squigmatch.android.eq

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.chart.ChartColors
import app.squigmatch.shared.ui.theme.GlassBallStyle
import app.squigmatch.android.ui.theme.LocalStyle
import app.squigmatch.shared.ui.theme.drawGlassBall
import app.squigmatch.shared.ui.theme.glassBallTextColour
import app.squigmatch.android.ui.theme.isGlass
import app.squigmatch.shared.chart.ChartData
import app.squigmatch.shared.chart.DbRange
import app.squigmatch.shared.chart.PlotFrame
import app.squigmatch.shared.chart.SOUND_REGIONS
import app.squigmatch.shared.chart.X_TICKS
import app.squigmatch.shared.chart.interpolateLog2
import app.squigmatch.android.ui.theme.glassTint
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.max

// The manual EQ graph: log frequency across, dB up and down, a numbered node per band. It shares the response
// chart's geometry (PlotFrame, sound regions, tick positions) so the two graphs read alike.

private val MARGIN_LEFT = 46.dp
private val MARGIN_RIGHT = 16.dp
private val MARGIN_TOP = 22.dp      // sound-region names
private val MARGIN_BOTTOM = 22.dp   // frequency labels
private val NODE_RADIUS = 11.dp
private val HIT_RADIUS = 22.dp
private val DOUBLE_TAP_SLOP = 40.dp
private val GRAPH_HEIGHT = 300.dp
private const val DOUBLE_TAP_MS = 320L
private const val LONG_PRESS_MS = 420L
private const val GRAPH_POINTS = 256
private const val OVERLAY_ALPHA = 0.55f

/** Y limit (dB, plus or minus) for a peak in dB: 12, growing to 24 and then 30. */
fun graphLimitDb(peak: Float): Float = when {
    peak <= 11.5f -> 12f
    peak <= 23.5f -> 24f
    else -> 30f
}

/** [own] when it is visibly apart from [result] somewhere, else null (no second line). */
fun differingCurve(own: FloatArray, result: FloatArray): FloatArray? =
    own.takeIf { o -> o.indices.any { abs(o[it] - result[it]) > 0.05f } }

/** What the graph does when the user acts on a node or on empty space. */
class EqGraphActions(
    val onSelect: (Int) -> Unit,
    val onBeginEdit: () -> Unit,
    val onEdit: (Int, (EqBand) -> EqBand) -> Unit,
    val onEndEdit: () -> Unit,
    val onAddAt: (freq: Double, gain: Double) -> Unit,
    val onBypass: (Int) -> Unit,
    val onDuplicate: (Int) -> Unit,
    val onDelete: (Int) -> Unit,
    val onShape: (Int, String) -> Unit,
)

/**
 * The EQ graph. [overlay] (the source and target pair, each shifted so its average sits at 0 dB) is drawn
 * faintly behind the EQ when [showPair] is on.
 *
 * Gestures: tap a node to select it; drag it for frequency (across) and gain (up and down); with two fingers
 * on a node, pinch for its Q; double-tap empty space to add a band there; long-press a node for its menu.
 * A drag or pinch is one undo step.
 */
@Composable
fun EqGraph(
    eq: EqState,
    overlay: ChartData?,
    showPair: Boolean,
    actions: EqGraphActions,
    modifier: Modifier = Modifier,
    /** A picture only: no gestures, no band menu (the preset preview uses this). */
    readOnly: Boolean = false,
    height: androidx.compose.ui.unit.Dp = GRAPH_HEIGHT,
) {
    val density = LocalDensity.current
    val bandColours = LocalBandColours.current
    val measurer = rememberTextMeasurer()
    val chart = ChartColors.fromScheme()
    val primary = app.squigmatch.shared.ui.tokens.LocalSmTokens.current.acText   // the curve: the text tone, legible on a light card
    val style = LocalStyle.current
    val glassBalls = style.glass?.takeIf { style.isGlass }?.let { GlassBallStyle(it.ball, !style.dark, MaterialTheme.colorScheme.onSurface) }
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = chart.label)
    val nodeStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
    val freqs = remember { Biquad.logGrid(GRAPH_POINTS) }
    // the thick line is what leaves (own bands and layer); the thin one is the user's own bands, when they differ
    val curve = remember(eq.bands, eq.layer, eq.limits) { Biquad.curveDb(eq.outputBands, freqs) }
    val ownCurve = remember(eq.bands, eq.layer, eq.limits) { differingCurve(Biquad.curveDb(eq.bands, freqs), curve) }
    val selectedBand = eq.band(eq.selected)
    val selectedCurve = remember(selectedBand) { selectedBand?.let { Biquad.bandDb(it, freqs) } }
    val limit = graphLimitDb(
        max(
            max(curve.maxOfOrNull { abs(it) } ?: 0f, ownCurve?.maxOfOrNull { abs(it) } ?: 0f),
            eq.bands.maxOfOrNull { abs(it.gain).toFloat() } ?: 0f,
        ),
    )
    var size by remember { mutableStateOf(IntSize.Zero) }
    val menu = remember { mutableStateOf<Pair<Int, Offset>?>(null) }
    val taps = remember { TapTracker() }

    // The gesture coroutine outlives recompositions, so it reads the latest values through these.
    val eqNow by rememberUpdatedState(eq)
    val limitNow by rememberUpdatedState(limit)
    val sizeNow by rememberUpdatedState(size)
    val actionsNow by rememberUpdatedState(actions)

    Box(modifier.fillMaxWidth().height(height)) {
        Canvas(
            Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(20.dp))
                .background(chart.background)
                .onSizeChanged { size = it }
                .then(if (readOnly) Modifier else Modifier.pointerInput(Unit) {
                    awaitEachGesture {
                        val frame = frameOf(sizeNow, limitNow)
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val hit = hitTest(frame, eqNow.bands, down.position, HIT_RADIUS.toPx())
                        if (hit >= 0) actionsNow.onSelect(hit)
                        when (waitTapOrMove(down.position, viewConfiguration.touchSlop)) {
                            GestureEnd.Tap -> if (hit < 0) {
                                if (taps.isDoubleTap(down.uptimeMillis, down.position, DOUBLE_TAP_SLOP.toPx())) {
                                    taps.reset()
                                    actionsNow.onAddAt(
                                        frame.freqAt(down.position.x).toDouble(),
                                        frame.dbAt(down.position.y).toDouble(),
                                    )
                                } else {
                                    taps.record(down.uptimeMillis, down.position)
                                }
                            } else {
                                taps.reset()
                            }
                            GestureEnd.LongPress -> {
                                taps.reset()
                                if (hit >= 0) menu.value = hit to down.position
                                waitForRelease()
                            }
                            GestureEnd.Moved -> {
                                taps.reset()
                                if (hit >= 0) dragOrPinch(hit, frame, actionsNow) { eqNow.band(hit)?.q ?: 1.0 }
                            }
                        }
                    }
                }),
        ) {
            drawGraph(
                frame = frameOf(size, limit), freqs = freqs, curve = curve, selectedCurve = selectedCurve,
                eq = eq, overlay = overlay.takeIf { showPair }, chart = chart, primary = primary,
                labelStyle = labelStyle, nodeStyle = nodeStyle, measurer = measurer, limit = limit,
                bandColours = bandColours, glassBalls = glassBalls, ownCurve = ownCurve,
            )
        }

        menu.value?.takeIf { !readOnly }?.let { (index, at) ->
            val band = eq.band(index)
            if (band != null) {
                DropdownMenu(
                    containerColor = glassTint(MenuDefaults.containerColor),
                    expanded = true,
                    onDismissRequest = { menu.value = null },
                    offset = with(density) { DpOffset(at.x.toDp(), at.y.toDp()) },
                ) {
                    DropdownMenuItem(
                        text = { Text(if (band.enabled) "Bypass" else "Turn on") },
                        onClick = { actions.onBypass(index); menu.value = null },
                    )
                    DropdownMenuItem(
                        text = { Text("Duplicate") },
                        onClick = { actions.onDuplicate(index); menu.value = null },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete") },
                        onClick = { actions.onDelete(index); menu.value = null },
                    )
                    HorizontalDivider()
                    Text(
                        "Shape",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                    BAND_TYPES.forEach { type ->
                        DropdownMenuItem(
                            text = { Text(shapeName(type)) },
                            leadingIcon = if (type == band.type) {
                                { Icon(Icons.Rounded.Check, null) }
                            } else {
                                null
                            },
                            onClick = { actions.onShape(index, type); menu.value = null },
                        )
                    }
                }
            }
        }
    }
}

// ---- geometry

private fun androidx.compose.ui.unit.Density.frameOf(size: IntSize, limit: Float): PlotFrame = PlotFrame(
    width = size.width.toFloat(),
    height = size.height.toFloat(),
    offsetY = 0f,
    left = MARGIN_LEFT.toPx(),
    right = MARGIN_RIGHT.toPx(),
    top = MARGIN_TOP.toPx(),
    bottom = MARGIN_BOTTOM.toPx(),
    range = DbRange(-limit, limit),
)

/** The dB value at pixel row [y] of [this] frame. */
private fun PlotFrame.dbAt(y: Float): Float = range.hi - (y - plotTop) / plotHeight * range.span

/** Where band [band] sits on the graph. */
private fun PlotFrame.nodeCenter(band: EqBand): Offset = Offset(
    x(band.fc.toFloat()),
    y(band.gain.toFloat().coerceIn(range.lo, range.hi)),
)

/** The index of the node nearest [p] within [radius] pixels, or -1. */
private fun hitTest(frame: PlotFrame, bands: List<EqBand>, p: Offset, radius: Float): Int {
    var best = -1
    var bestDistance = radius
    bands.forEachIndexed { i, band ->
        val d = (frame.nodeCenter(band) - p).getDistance()
        if (d <= bestDistance) {
            best = i
            bestDistance = d
        }
    }
    return best
}

// ---- gestures

private enum class GestureEnd { Tap, LongPress, Moved }

/** Remembers the last tap on empty space, so a second one close by adds a band. */
private class TapTracker {
    private var time = -1L
    private var position = Offset.Zero

    fun isDoubleTap(now: Long, at: Offset, slop: Float): Boolean =
        time >= 0 && now - time < DOUBLE_TAP_MS && (at - position).getDistance() <= slop

    fun record(now: Long, at: Offset) {
        time = now
        position = at
    }

    fun reset() {
        time = -1L
    }
}

/** Waits for the finger to lift (a tap), to move or add a second finger, or for a long press. */
private suspend fun AwaitPointerEventScope.waitTapOrMove(start: Offset, slop: Float): GestureEnd {
    val outcome = withTimeoutOrNull(LONG_PRESS_MS) {
        var result: GestureEnd? = null
        while (result == null) {
            val pressed = awaitPointerEvent().changes.filter { it.pressed }
            result = when {
                pressed.isEmpty() -> GestureEnd.Tap
                pressed.size > 1 || (pressed[0].position - start).getDistance() > slop -> GestureEnd.Moved
                else -> null
            }
        }
        result
    }
    return outcome ?: GestureEnd.LongPress
}

private suspend fun AwaitPointerEventScope.waitForRelease() {
    while (awaitPointerEvent().changes.any { it.pressed }) {
        // the menu stays open until the finger lifts
    }
}

/**
 * Drags node [hit] to the pointer (frequency and gain), or with two fingers pinches its Q, which starts from
 * [startQ]. One undo step for the whole gesture.
 */
private suspend fun AwaitPointerEventScope.dragOrPinch(
    hit: Int,
    frame: PlotFrame,
    actions: EqGraphActions,
    startQ: () -> Double,
) {
    actions.onBeginEdit()
    var pinchStartDistance = 0f
    var pinchStartQ = 0f
    try {
        while (true) {
            val pressed = awaitPointerEvent().changes.filter { it.pressed }
            if (pressed.isEmpty()) break
            if (pressed.size >= 2) {
                val distance = max((pressed[0].position - pressed[1].position).getDistance(), 1f)
                if (pinchStartDistance <= 0f) {
                    pinchStartDistance = distance
                    pinchStartQ = startQ().toFloat()
                }
                val q = (pinchStartQ * distance / pinchStartDistance).coerceIn(Q_MIN.toFloat(), Q_MAX.toFloat())
                actions.onEdit(hit) { it.copy(q = q.toDouble()) }
                pressed.forEach { it.consume() }
            } else {
                pinchStartDistance = 0f
                val p = pressed[0].position
                val fc = frame.freqAt(p.x).coerceIn(FC_MIN.toFloat(), FC_MAX.toFloat())
                val gain = frame.dbAt(p.y).coerceIn(-GAIN_LIMIT.toFloat(), GAIN_LIMIT.toFloat())
                actions.onEdit(hit) { it.copy(fc = fc.toDouble(), gain = gain.toDouble()) }
                pressed[0].consume()
            }
        }
    } finally {
        actions.onEndEdit()
    }
}

// ---- drawing

private fun DrawScope.drawGraph(
    frame: PlotFrame,
    freqs: FloatArray,
    curve: FloatArray,
    selectedCurve: FloatArray?,
    eq: EqState,
    overlay: ChartData?,
    chart: ChartColors,
    primary: Color,
    labelStyle: TextStyle,
    nodeStyle: TextStyle,
    measurer: TextMeasurer,
    limit: Float,
    bandColours: List<Long>,
    glassBalls: GlassBallStyle? = null,
    ownCurve: FloatArray? = null,
) {
    val plotTop = frame.plotTop
    val plotBottom = frame.plotBottom
    val plotLeft = frame.plotLeft
    val plotRight = frame.plotRight
    val hairline = 1.dp.toPx()

    // sound regions: every other one tinted, names along the top
    SOUND_REGIONS.forEachIndexed { i, region ->
        val x1 = frame.x(region.lo)
        val x2 = frame.x(region.hi)
        if (i % 2 == 1) drawRect(chart.regionTint, Offset(x1, plotTop), Size(x2 - x1, plotBottom - plotTop))
        val name = measurer.measure(region.name, labelStyle)
        if (name.size.width < (x2 - x1) - 6.dp.toPx()) {
            drawText(name, topLeft = Offset((x1 + x2) / 2f - name.size.width / 2f, 2.dp.toPx()))
        }
    }

    // grid: frequency lines, dB lines (+/- limit, half limit, and a stronger 0 dB line)
    X_TICKS.forEach { (f, _) ->
        val x = frame.x(f)
        drawLine(chart.grid, Offset(x, plotTop), Offset(x, plotBottom), strokeWidth = hairline)
    }
    listOf(-limit, -limit / 2f, 0f, limit / 2f, limit).forEach { v ->
        val y = frame.y(v)
        val zero = v == 0f
        drawLine(
            if (zero) chart.label.copy(alpha = 0.6f) else chart.grid,
            Offset(plotLeft, y), Offset(plotRight, y),
            strokeWidth = if (zero) 1.5.dp.toPx() else hairline,
        )
        val text = when {
            v > 0f -> "+${v.toInt()} dB"
            v < 0f -> "−${(-v).toInt()} dB"
            else -> "0 dB"
        }
        val layout = measurer.measure(text, labelStyle)
        drawText(layout, topLeft = Offset(plotLeft - layout.size.width - 6.dp.toPx(), y - layout.size.height / 2f))
    }
    X_TICKS.forEach { (f, label) ->
        val layout = measurer.measure(label, labelStyle)
        drawText(layout, topLeft = Offset(frame.x(f) - layout.size.width / 2f, plotBottom + 4.dp.toPx()))
    }

    clipRect(plotLeft, plotTop - 1f, plotRight, plotBottom + 1f) {
        overlay?.let { drawOverlay(frame, freqs, it, chart) }

        // the selected band's own curve, filled in its colour
        val selectedIndex = eq.selected
        if (selectedCurve != null && selectedIndex in eq.bands.indices) {
            val colour = Color(bandColours.getOrNull(selectedIndex) ?: bandColour(selectedIndex))
            val zeroY = frame.y(0f)
            val fill = curvePath(frame, freqs, selectedCurve, limit).apply {
                lineTo(frame.x(freqs.last()), zeroY)
                lineTo(frame.x(freqs.first()), zeroY)
                close()
            }
            drawPath(fill, colour.copy(alpha = 0.25f))
            drawPath(curvePath(frame, freqs, selectedCurve, limit), colour, style = Stroke(width = 1.5.dp.toPx()))
        }

        ownCurve?.let {
            drawPath(curvePath(frame, freqs, it, limit), primary.copy(alpha = 0.6f), style = Stroke(width = 1.5.dp.toPx()))
        }

        // the total curve
        drawPath(
            curvePath(frame, freqs, curve, limit), primary,
            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
        )
    }

    // nodes: numbered, filled when on, hollow when bypassed; a halo on the selected one
    val radius = NODE_RADIUS.toPx()
    eq.bands.forEachIndexed { i, band ->
        val center = frame.nodeCenter(band)
        val argb = bandColours.getOrNull(i) ?: bandColour(i)
        val colour = Color(argb)
        if (i == eq.selected) drawCircle(colour.copy(alpha = 0.28f), radius = radius * 1.7f, center = center)
        val number = (i + 1).toString()
        if (glassBalls != null) {
            drawGlassBall(center, radius, colour, band.enabled, i == eq.selected, glassBalls.light, glassBalls.values)
            drawNumber(measurer, number, nodeStyle.copy(color = glassBallTextColour(glassBalls.light, band.enabled, colour, glassBalls.text)), center)
            return@forEachIndexed
        }
        if (band.enabled) {
            drawCircle(colour, radius = radius, center = center)
            drawNumber(measurer, number, nodeStyle.copy(color = Color(inkForArgb(argb))), center)
        } else {
            drawCircle(chart.background, radius = radius, center = center)
            drawCircle(colour.copy(alpha = 0.7f), radius = radius, center = center, style = Stroke(width = 2.dp.toPx()))
            drawNumber(measurer, number, nodeStyle.copy(color = colour.copy(alpha = 0.8f)), center)
        }
    }
}

private fun DrawScope.drawNumber(measurer: TextMeasurer, text: String, style: TextStyle, center: Offset) {
    val layout = measurer.measure(text, style)
    drawText(layout, topLeft = Offset(center.x - layout.size.width / 2f, center.y - layout.size.height / 2f))
}

/** The source and target pair, each shifted by the source's average so both sit near 0 dB. */
private fun DrawScope.drawOverlay(frame: PlotFrame, freqs: FloatArray, data: ChartData, chart: ChartColors) {
    val source = data.src ?: return
    val finite = source.filter { it.isFinite() }
    if (finite.isEmpty()) return
    val shift = finite.average().toFloat()
    fun shifted(values: FloatArray?): FloatArray? = values?.let { v -> FloatArray(v.size) { v[it] - shift } }
    val lines = listOf(
        shifted(data.tgt) to chart.target,
        shifted(source) to chart.source,
        shifted(data.post) to chart.post,
    )
    lines.forEach { (values, colour) ->
        if (values == null) return@forEach
        val sampled = FloatArray(freqs.size) { i -> interpolateLog2(data.freqs, values, freqs[i]) }
        drawPath(
            curvePath(frame, freqs, sampled, frame.range.hi),
            colour.copy(alpha = OVERLAY_ALPHA),
            style = Stroke(width = 1.5.dp.toPx()),
        )
    }
}

/** A path through the curve [values] (dB) on [freqs]; missing values (NaN) break the line. */
private fun curvePath(frame: PlotFrame, freqs: FloatArray, values: FloatArray, limit: Float): Path {
    val path = Path()
    var started = false
    for (i in freqs.indices) {
        val v = values.getOrNull(i) ?: break
        if (!v.isFinite()) {
            started = false
            continue
        }
        val x = frame.x(freqs[i])
        val y = frame.y(v.coerceIn(-limit, limit))
        if (started) path.lineTo(x, y) else path.moveTo(x, y)
        started = true
    }
    return path
}
