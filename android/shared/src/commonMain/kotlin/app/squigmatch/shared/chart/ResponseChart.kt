package app.squigmatch.shared.chart

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// ---- layout and style constants

val CORNER_RADIUS = 12.dp
private const val RESPONSE_SHARE = 0.68f
val MARGIN_LEFT = 34.dp
val MARGIN_RIGHT = 24.dp  // room for the centred "20k" label clear of the rounded corner
val MARGIN_TOP = 10.dp
val CHART_GAP = 6.dp
val LABEL_BAND = 22.dp   // the frequency numbers, clear of the box's bottom edge
/** The room above the response plot for the sound-region names. */
private val REGION_BAND = 22.dp
val Y_LABEL_GAP = 4.dp

private const val SPREAD_ALPHA = 0.16f   // the reviewers' spread band
private const val DIM_ALPHA = 0.6f         // how much of the chart outside the matched range is covered
private const val BAND_ALPHA = 0.25f
private const val AREA_ALPHA = 0.18f
private const val LOWER_LABEL = "EQ and error"
private const val ZERO_LINE_ALPHA = 0.8f
private const val DIVIDER_ALPHA = 0.5f  // share of the grid colour used for sound-region dividers
val GRID_WIDTH = 1.dp
private val TARGET_BAND_WIDTH = 8.dp
private val TARGET_CORE_WIDTH = 1.5.dp
private val SOURCE_WIDTH = 2.dp
private val POST_WIDTH = 2.5.dp
private val EQ_WIDTH = 2.dp
private val ERROR_WIDTH = 1.2.dp
private val RAW_TARGET_WIDTH = 1.2.dp
val DASH_LENGTH = 5.dp
val NODE_RADIUS = 4.dp
val CURSOR_DOT_RADIUS = 4.dp
val DOT_RING = 2.dp
val PIXELS_PER_POINT = 2.dp

val CHIP_PADDING_X = 10.dp
val CHIP_PADDING_Y = 5.dp
val CHIP_MARGIN = 6.dp
val CHIP_CORNER = 12.dp

// Material 3 Expressive "emphasized" easing at a short, snappy duration.
private const val TRANSITION_MS = 300
private val EmphasizedEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/**
 * The frequency-response chart: a response chart (target, source, source + EQ) above a shorter
 * "EQ & error" chart, both on one log frequency axis, drawn on a rounded surface. The top of the response
 * chart names the sound regions; alternate regions are shaded on both charts.
 *
 * Touching or dragging shows a cursor through both charts with the values at that frequency.
 * When [data] changes the curves animate from the old to the new shape (when sizes match).
 *
 * Zoom is optional: [freqWindow] sets the visible frequency range (the whole axis when null). When
 * [onZoomGesture] is given, two fingers pinch and pan the chart, reported as (anchor, pan, zoom) for
 * [FreqWindow.transformed]; [onDoubleTap] is called on a double tap.
 *
 * @param data the curves, or null to draw an empty surface.
 * @param hidden keys ([SeriesKey]) of curves not to draw.
 * @param freqWindow the visible frequency range in Hz as (low, high), or null for 20 Hz to 20 kHz.
 * @param onZoomGesture called with (anchor 0..1 across the plot, pan as a fraction of the plot width, zoom
 *   factor) while two fingers move on the chart.
 * @param onDoubleTap called when the chart is double-tapped.
 * @param animate false makes a change of [data] show at once instead of easing in: a live preview that changes the data several
 *   times a second (the fit) would otherwise redraw the whole chart every frame with fresh paths, which grows the GPU's memory.
 * @param dbZoom magnification of the response chart's dB axis about its middle (1 = fitted to the curves).
 */
@Composable
fun ResponseChart(
    data: ChartData?,
    modifier: Modifier = Modifier,
    colors: ChartColors = ChartColors.fromScheme(),
    hidden: Set<String> = emptySet(),
    freqWindow: Pair<Float, Float>? = null,
    onZoomGesture: ((anchor: Float, pan: Float, zoom: Float) -> Unit)? = null,
    onDoubleTap: (() -> Unit)? = null,
    dbZoom: Float = 1f,
    regionFontFamily: androidx.compose.ui.text.font.FontFamily? = null,
    animate: Boolean = true,
) {
    val painter = ChartPainter(
        colors = colors,
        measurer = rememberTextMeasurer(),
        labelStyle = MaterialTheme.typography.labelSmall.copy(color = colors.label),
        regionStyle = MaterialTheme.typography.labelSmall.copy(color = colors.label, fontFamily = regionFontFamily ?: MaterialTheme.typography.labelSmall.fontFamily),
    )
    val transition = rememberChartTransition(data, animate)
    val cursor = remember { mutableStateOf<Float?>(null) }
    val touch = remember { TouchState() }
    val zoomHandler = rememberUpdatedState(onZoomGesture)
    val doubleTapHandler = rememberUpdatedState(onDoubleTap)
    val window = freqWindow?.let { FreqWindow(it.first, it.second) } ?: FreqWindow.FULL
    Canvas(
        modifier
            .clip(RoundedCornerShape(CORNER_RADIUS))
            .background(colors.background)
            .onSizeChanged { touch.width = it.width.toFloat() }
            .cursorGestures(cursor, touch, doubleTapHandler)
            .then(if (onZoomGesture != null) Modifier.pinchGestures(touch, zoomHandler) else Modifier),
    ) {
        val shown = transition.current() ?: return@Canvas
        with(painter) { drawChart(shown, hidden, cursor.value, window, dbZoom) }
    }
}

// ---- animation

/** Holds the old and new data and an eased 0..1 progress between them. */
internal class ChartTransition(initial: ChartData?) {
    private var from: ChartData? = initial
    private var to: ChartData? = initial
    private val progress = Animatable(1f)

    /** The data to draw right now. Reads animated state, so call it while drawing. */
    fun current(): ChartData? = lerpChartData(from, to, progress.value)

    suspend fun animateTo(data: ChartData?, animate: Boolean = true) {
        if (data == to) return
        if (!animate) { from = data; to = data; progress.snapTo(1f); return }
        from = current()
        to = data
        progress.snapTo(0f)
        progress.animateTo(1f, tween(TRANSITION_MS, easing = EmphasizedEasing))
    }
}

@Composable
private fun rememberChartTransition(data: ChartData?, animate: Boolean): ChartTransition {
    val transition = remember { ChartTransition(data) }
    LaunchedEffect(data) { transition.animateTo(data, animate) }
    return transition
}

// ---- touch

/** Pointer state shared by the reading cursor and the pinch gesture: whether two fingers are down, and the chart width. */
class TouchState {
    var multi = false
    var width = 1f
}

/**
 * The reading cursor: follows a sideways drag, or a press held on one spot (null when let go). Ignored while
 * two fingers are down, so a pinch does not leave a cursor behind. Vertical swipes are left alone, so the page
 * still scrolls when a finger lands on the chart. A double tap calls [doubleTap].
 */
fun Modifier.cursorGestures(
    cursor: MutableState<Float?>,
    touch: TouchState,
    doubleTap: State<(() -> Unit)?>,
): Modifier = this
    .pointerInput(Unit) {
        detectHorizontalDragGestures(
            onDragStart = { if (!touch.multi) cursor.value = it.x },
            onDragEnd = { cursor.value = null },
            onDragCancel = { cursor.value = null },
            onHorizontalDrag = { change, _ ->
                if (!touch.multi) cursor.value = change.position.x
                change.consume()
            },
        )
    }
    .pointerInput(Unit) {
        detectTapGestures(
            onPress = {
                if (!touch.multi) cursor.value = it.x
                tryAwaitRelease()
                cursor.value = null
            },
            onDoubleTap = { doubleTap.value?.invoke() },
        )
    }

/**
 * Two-finger pinch and pan: reports the zoom about the midpoint between the fingers, and the midpoint's
 * movement, to [handler]. Consumes the two-finger movement so nothing else scrolls under it.
 */
fun Modifier.pinchGestures(touch: TouchState, handler: State<((Float, Float, Float) -> Unit)?>): Modifier =
    pointerInput(Unit) {
        val marginLeft = MARGIN_LEFT.toPx()
        val marginRight = MARGIN_RIGHT.toPx()
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var lastCentre = Offset.Zero
            var lastSpread = 0f
            var event: androidx.compose.ui.input.pointer.PointerEvent
            do {
                event = awaitPointerEvent()
                val down = event.changes.filter { it.pressed }
                touch.multi = down.size >= 2
                if (touch.multi) {
                    val centre = down.fold(Offset.Zero) { acc, c -> acc + c.position } / down.size.toFloat()
                    var sum = 0f
                    for (c in down) sum += (c.position - centre).getDistance()
                    val spread = sum / down.size
                    if (lastSpread > 0f && spread > 0f) {
                        val plotWidth = max(1f, touch.width - marginLeft - marginRight)
                        val anchor = (centre.x - marginLeft) / plotWidth
                        val pan = (centre.x - lastCentre.x) / plotWidth
                        handler.value?.invoke(anchor, pan, spread / lastSpread)
                        down.forEach { it.consume() }
                    }
                    lastCentre = centre
                    lastSpread = spread
                } else {
                    lastSpread = 0f
                }
            } while (event.changes.any { it.pressed })
            touch.multi = false
        }
    }

// ---- drawing

/** The two chart areas of a canvas. */
private class ChartFrames(val response: PlotFrame, val lower: PlotFrame?) {
    val bottomMost: PlotFrame get() = lower ?: response
}

class ChartPainter(
    private val colors: ChartColors,
    private val measurer: TextMeasurer,
    private val labelStyle: TextStyle,
    /** The sound-region names (words, not numbers); the axis numbers use [labelStyle]. */
    private val regionStyle: TextStyle = labelStyle,
) {
    fun DrawScope.drawChart(full: ChartData, hidden: Set<String>, cursorX: Float?, window: FreqWindow, dbZoom: Float) {
        val visible = full.without(hidden)
        val frames = frames(visible, full.hasLowerChart, window, dbZoom)
        inPlot(frames.response) { drawRegionBands(frames.response) }
        frames.lower?.let { lower -> inPlot(lower) { drawRegionBands(lower) } }
        drawAxes(frames)
        inPlot(frames.response) { drawResponse(frames.response, visible, full.hasTargetPreferences) }
        frames.lower?.let { lower -> inPlot(lower) { drawLower(lower, visible) } }
        if (visible.hasDimmedRange) {
            inPlot(frames.response) { dimOutsideRange(frames.response, visible) }
            frames.lower?.let { lower -> inPlot(lower) { dimOutsideRange(lower, visible) } }
        }
        drawRegionLabels(frames.response, above = true)
        if (cursorX != null && full.freqs.isNotEmpty()) drawCursor(frames, visible, cursorX)
    }

    private fun DrawScope.frames(visible: ChartData, hasLower: Boolean, window: FreqWindow, dbZoom: Float): ChartFrames {
        val width = size.width
        val left = MARGIN_LEFT.toPx()
        val right = MARGIN_RIGHT.toPx()
        val gap = CHART_GAP.toPx()
        val labelBand = LABEL_BAND.toPx()
        val split = if (hasLower) size.height * RESPONSE_SHARE else size.height
        val response = PlotFrame(
            width = width, height = split, offsetY = 0f, left = left, right = right,
            top = REGION_BAND.toPx(), bottom = if (hasLower) gap else labelBand,
            range = zoomRange(niceRange(listOf(visible.tgt, visible.tgtRaw, visible.src, visible.post)), dbZoom),
            window = window,
        )
        val lower = if (hasLower) {
            PlotFrame(
                width = width, height = size.height - split, offsetY = split, left = left, right = right,
                top = gap, bottom = labelBand, range = symmetricRange(listOf(visible.eq, visible.err)),
                window = window,
            )
        } else null
        return ChartFrames(response, lower)
    }

    // -- axes and regions

    /** Draws [block] clipped to the plot area of [frame], so zoomed-in curves stop at the edges. */
    inline fun DrawScope.inPlot(frame: PlotFrame, crossinline block: DrawScope.() -> Unit) {
        clipRect(frame.plotLeft, frame.plotTop, frame.plotRight, frame.plotBottom) { block() }
    }

    private fun DrawScope.drawAxes(frames: ChartFrames) {
        drawGrid(frames.response, yTicks(frames.response.range), edgeLabelFree = frames.lower != null)
        frames.lower?.let { drawGrid(it, compactTicks(it.range)) }
        drawFrequencyLabels(frames.bottomMost)
    }

    /** [edgeLabelFree]: leave out the label of a tick on the plot's bottom edge (the plot below starts right there with its own). */
    fun DrawScope.drawGrid(frame: PlotFrame, ticks: List<Float>, edgeLabelFree: Boolean = false) {
        val gridColor = colors.grid
        val width = GRID_WIDTH.toPx()
        inPlot(frame) {
            for ((freq, _) in X_TICKS) {
                val x = frame.x(freq)
                drawLine(gridColor, Offset(x, frame.plotTop), Offset(x, frame.plotBottom), width)
            }
            for (db in ticks) {
                val y = frame.y(db)
                drawLine(gridColor, Offset(frame.plotLeft, y), Offset(frame.plotRight, y), width)
            }
        }
        for (db in ticks) {
            val y = frame.y(db)
            if (edgeLabelFree && y > frame.plotBottom - 1f) continue
            val label = measurer.measure(formatTick(db), labelStyle)
            val topLeft = Offset(
                frame.plotLeft - Y_LABEL_GAP.toPx() - label.size.width,
                y - label.size.height / 2f,
            )
            drawText(label, topLeft = topLeft)
        }
    }

    /** Only the labels inside the visible window are drawn; the rest would pile up at the edges. */
    fun DrawScope.drawFrequencyLabels(frame: PlotFrame) {
        val inset = max(Y_LABEL_GAP.toPx(), 8.dp.toPx())
        for ((freq, text) in X_TICKS) {
            val fraction = frame.window.fraction(freq)
            if (fraction < -EDGE_SLACK || fraction > 1f + EDGE_SLACK) continue
            val label = measurer.measure(text, labelStyle)
            val centred = frame.x(freq) - label.size.width / 2f
            // the first number starts at the y axis, not left of it, so it stays clear of the dB labels
            val first = max(inset, frame.plotLeft)
            val x = centred.coerceIn(first, max(first, size.width - label.size.width - inset))
            drawText(label, topLeft = Offset(x, frame.plotBottom + Y_LABEL_GAP.toPx()))
        }
    }

    /** Alternate sound regions shaded, and a faint divider at each boundary. */
    fun DrawScope.drawRegionBands(frame: PlotFrame) {
        SOUND_REGIONS.forEachIndexed { i, region ->
            if (i % 2 == 1) {
                val left = max(frame.x(region.lo), frame.plotLeft)
                val right = min(frame.x(region.hi), frame.plotRight)
                if (right > left) {
                    drawRect(colors.regionTint, Offset(left, frame.plotTop), Size(right - left, frame.plotHeight))
                }
            }
        }
        val divider = colors.grid.copy(alpha = colors.grid.alpha * DIVIDER_ALPHA)
        for (region in SOUND_REGIONS.drop(1)) {
            val x = frame.x(region.lo)
            drawLine(divider, Offset(x, frame.plotTop), Offset(x, frame.plotBottom), GRID_WIDTH.toPx())
        }
    }

    /**
     * The sound region names, centred (on the log scale) along the top of the response chart: inside the plot, or with
     * [above] in the band over it. A name is skipped when the visible part of its region is too narrow for it.
     */
    fun DrawScope.drawRegionLabels(frame: PlotFrame, above: Boolean = false) {
        val pad = Y_LABEL_GAP.toPx()
        for (region in SOUND_REGIONS) {
            val left = max(frame.x(region.lo), frame.plotLeft)
            val right = min(frame.x(region.hi), frame.plotRight)
            val centre = frame.x(sqrt(region.lo * region.hi))
            if (right <= left || centre < left || centre > right) continue
            val label = measurer.measure(region.name, regionStyle)
            if (label.size.width + 2 * pad > right - left) continue
            val x = (centre - label.size.width / 2f).coerceIn(left, right - label.size.width)
            drawText(label, topLeft = Offset(x, if (above) frame.plotTop - label.size.height - pad else frame.plotTop + pad))
        }
    }

    // -- curves

    /** Covers the part of the plot outside the range the fit matches, so it reads as "not used". */
    private fun DrawScope.dimOutsideRange(frame: PlotFrame, data: ChartData) {
        val cover = colors.background.copy(alpha = DIM_ALPHA)
        val lo = frame.x(data.matchLo).coerceIn(frame.plotLeft, frame.plotRight)
        val hi = frame.x(data.matchHi).coerceIn(frame.plotLeft, frame.plotRight)
        if (lo > frame.plotLeft) drawRect(cover, Offset(frame.plotLeft, frame.plotTop), Size(lo - frame.plotLeft, frame.plotHeight))
        if (hi < frame.plotRight) drawRect(cover, Offset(hi, frame.plotTop), Size(frame.plotRight - hi, frame.plotHeight))
    }

    /** The area between two curves (a stacked side's reviewers), closed along the top and bottom edges. */
    private fun DrawScope.drawSpread(frame: PlotFrame, freqs: FloatArray, lo: FloatArray?, hi: FloatArray?, color: Color) {
        if (lo == null || hi == null) return
        val low = curvePoints(frame, freqs, lo)
        val high = curvePoints(frame, freqs, hi)
        if (low.size < 2 || high.size < 2) return
        val path = Path().apply {
            low.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }
            for (i in high.indices.reversed()) lineTo(high[i].x, high[i].y)
            close()
        }
        drawPath(path, color.copy(alpha = SPREAD_ALPHA))
    }

    private fun DrawScope.drawResponse(frame: PlotFrame, data: ChartData, showRawTarget: Boolean) {
        val freqs = data.freqs
        drawSpread(frame, freqs, data.tgtLo, data.tgtHi, colors.target)
        drawSpread(frame, freqs, data.srcLo, data.srcHi, colors.source)
        data.tgt?.let {
            val path = curvePath(frame, freqs, it)
            drawPath(path, colors.target.copy(alpha = BAND_ALPHA), style = lineStyle(TARGET_BAND_WIDTH.toPx()))
            drawPath(path, colors.target, style = lineStyle(TARGET_CORE_WIDTH.toPx()))
        }
        if (showRawTarget) data.tgtRaw?.let {
            val dash = PathEffect.dashPathEffect(floatArrayOf(DASH_LENGTH.toPx(), DASH_LENGTH.toPx()))
            drawPath(curvePath(frame, freqs, it), colors.targetRaw, style = lineStyle(RAW_TARGET_WIDTH.toPx(), dash))
        }
        data.src?.let {
            val dash = PathEffect.dashPathEffect(floatArrayOf(DASH_LENGTH.toPx(), DASH_LENGTH.toPx()))
            drawPath(curvePath(frame, freqs, it), colors.source, style = lineStyle(SOURCE_WIDTH.toPx(), dash))
        }
        data.post?.let { drawPath(curvePath(frame, freqs, it), colors.post, style = lineStyle(POST_WIDTH.toPx())) }
    }

    private fun DrawScope.drawLower(frame: PlotFrame, data: ChartData) {
        val zeroY = frame.y(0f)
        drawLine(
            colors.grid.copy(alpha = ZERO_LINE_ALPHA), Offset(frame.plotLeft, zeroY), Offset(frame.plotRight, zeroY),
            GRID_WIDTH.toPx(),
        )
        drawText(measurer.measure(LOWER_LABEL, labelStyle), topLeft = Offset(frame.plotLeft + Y_LABEL_GAP.toPx(), frame.plotTop))
        data.eq?.let { eq ->
            val points = curvePoints(frame, data.freqs, eq)
            drawPath(areaPath(points, zeroY), colors.eq.copy(alpha = AREA_ALPHA))
            drawPath(pathOf(points), colors.eq, style = lineStyle(EQ_WIDTH.toPx()))
        }
        data.err?.let { drawPath(curvePath(frame, data.freqs, it), colors.error, style = lineStyle(ERROR_WIDTH.toPx())) }
        data.eq?.let { eq ->
            val numbered = data.filterFreqs.size <= 20
            val dotR = if (numbered) 7.5.dp.toPx() else NODE_RADIUS.toPx()
            data.filterFreqs.forEachIndexed { idx, fc ->
                val center = Offset(frame.x(fc), frame.y(interpolateLog2(data.freqs, eq, fc)))
                drawDot(center, dotR, colors.markerFill)
                if (numbered) {
                    val num = measurer.measure(
                        "${idx + 1}",
                        labelStyle.copy(color = colors.markerText, fontWeight = FontWeight.Bold, fontSize = labelStyle.fontSize * 0.9f),
                    )
                    drawText(num, topLeft = Offset(center.x - num.size.width / 2f, center.y - num.size.height / 2f))
                }
            }
        }
    }

    fun DrawScope.drawDot(center: Offset, radius: Float, color: Color) {
        drawCircle(colors.background, radius + DOT_RING.toPx(), center)
        drawCircle(color, radius, center)
    }

    // -- cursor

    private fun DrawScope.drawCursor(frames: ChartFrames, data: ChartData, cursorX: Float) {
        val response = frames.response
        val x = cursorX.coerceIn(response.plotLeft, response.plotRight)
        val index = nearestIndex(data.freqs, response.freqAt(x))
        val freq = data.freqs[index]
        val lineX = response.x(freq)
        drawLine(
            colors.cursor, Offset(lineX, response.plotTop), Offset(lineX, frames.bottomMost.plotBottom), GRID_WIDTH.toPx(),
        )
        val readout = mutableListOf<Triple<ChartSeries, Float, Color>>()
        for (series in CHART_SERIES) {
            val value = data.curve(series.key)?.getOrNull(index)?.takeIf { it.isFinite() } ?: continue
            val onLower = series.key == SeriesKey.EQ || series.key == SeriesKey.ERROR
            val frame = if (onLower) frames.lower ?: continue else response
            drawDot(Offset(lineX, frame.y(value)), CURSOR_DOT_RADIUS.toPx(), colors.forKey(series.key))
            readout += Triple(series, value, colors.forKey(series.key))
        }
        drawReadout(freq, readout, lineX)
    }

    private fun DrawScope.drawReadout(freq: Float, items: List<Triple<ChartSeries, Float, Color>>, anchorX: Float) {
        val text = buildReadout(freq, items)
        val margin = CHIP_MARGIN.toPx()
        val padX = CHIP_PADDING_X.toPx()
        val padY = CHIP_PADDING_Y.toPx()
        val maxTextWidth = max(1f, size.width - 2 * (margin + padX)).toInt()
        val layout = measurer.measure(text, labelStyle.copy(color = colors.chipText), constraints = Constraints(maxWidth = maxTextWidth))
        val chipSize = Size(layout.size.width + 2 * padX, layout.size.height + 2 * padY)
        val chipX = (anchorX - chipSize.width / 2).coerceIn(margin, max(margin, size.width - chipSize.width - margin))
        drawRoundRect(colors.chip, Offset(chipX, margin), chipSize, CornerRadius(CHIP_CORNER.toPx()))
        drawText(layout, topLeft = Offset(chipX + padX, margin + padY))
    }

    private fun buildReadout(freq: Float, items: List<Triple<ChartSeries, Float, Color>>): AnnotatedString =
        buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(formatFrequency(freq)) }
            for ((series, value, color) in items) {
                append("   ")
                withStyle(SpanStyle(color = color)) { append("● ${series.label} ") }
                append(formatDb(value))
            }
        }
}

/** Slack, as a share of the window, before a frequency label is treated as off the chart. */
const val EDGE_SLACK = 1e-4f

// ---- curve geometry helpers

fun lineStyle(width: Float, pathEffect: PathEffect? = null) =
    Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = pathEffect)

/**
 * Pixel points of a curve within the frame's window, thinned to about one point per [PIXELS_PER_POINT];
 * non-finite values are skipped. One sample either side of the window is kept so the line runs to the edge.
 */
fun DrawScope.curvePoints(frame: PlotFrame, freqs: FloatArray, values: FloatArray): List<Offset> {
    val n = min(freqs.size, values.size)
    if (n == 0) return emptyList()
    var first = 0
    while (first < n - 1 && freqs[first + 1] < frame.window.lo) first++
    var last = n - 1
    while (last > first && freqs[last - 1] > frame.window.hi) last--
    val stride = max(1, ((last - first + 1) / (frame.plotWidth / PIXELS_PER_POINT.toPx())).toInt())
    val points = ArrayList<Offset>((last - first) / stride + 2)
    var i = first
    while (true) {
        val k = min(i, last)
        if (values[k].isFinite()) points += Offset(frame.x(freqs[k]), frame.y(values[k]))
        if (k == last) break
        i += stride
    }
    return points
}

fun pathOf(points: List<Offset>): Path = Path().apply {
    points.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }
}

/** The curve closed down (or up) to the horizontal line at [baselineY]. */
fun areaPath(points: List<Offset>, baselineY: Float): Path = Path().apply {
    if (points.size < 2) return@apply
    moveTo(points.first().x, baselineY)
    points.forEach { lineTo(it.x, it.y) }
    lineTo(points.last().x, baselineY)
    close()
}

fun DrawScope.curvePath(frame: PlotFrame, freqs: FloatArray, values: FloatArray): Path =
    pathOf(curvePoints(frame, freqs, values))

// ---- formatting

const val KILO = 1000f

fun formatFrequency(freq: Float): String =
    if (freq >= KILO) String.format(Locale.US, "%.2f kHz", freq / KILO) else String.format(Locale.US, "%.0f Hz", freq)

fun formatDb(db: Float): String = String.format(Locale.US, "%+.1f dB", db)


