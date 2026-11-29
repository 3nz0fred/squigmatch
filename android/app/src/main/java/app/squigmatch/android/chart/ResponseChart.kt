package app.squigmatch.android.chart

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

// ---- layout and style constants

private val CORNER_RADIUS = 20.dp
private const val RESPONSE_SHARE = 0.68f
private val MARGIN_LEFT = 34.dp
private val MARGIN_RIGHT = 18.dp  // room for the centred "20k" label
private val MARGIN_TOP = 10.dp
private val CHART_GAP = 6.dp
private val LABEL_BAND = 16.dp
private val Y_LABEL_GAP = 4.dp

private const val BAND_ALPHA = 0.25f
private const val AREA_ALPHA = 0.18f
private const val ZERO_LINE_ALPHA = 0.8f
private val GRID_WIDTH = 1.dp
private val TARGET_BAND_WIDTH = 8.dp
private val TARGET_CORE_WIDTH = 1.5.dp
private val SOURCE_WIDTH = 2.dp
private val POST_WIDTH = 2.5.dp
private val EQ_WIDTH = 2.dp
private val ERROR_WIDTH = 1.2.dp
private val RAW_TARGET_WIDTH = 1.2.dp
private val DASH_LENGTH = 5.dp
private val NODE_RADIUS = 4.dp
private val CURSOR_DOT_RADIUS = 4.dp
private val DOT_RING = 2.dp
private val PIXELS_PER_POINT = 2.dp

private val CHIP_PADDING_X = 10.dp
private val CHIP_PADDING_Y = 5.dp
private val CHIP_MARGIN = 6.dp
private val CHIP_CORNER = 12.dp

// Material 3 Expressive "emphasized" easing at a short, snappy duration.
private const val TRANSITION_MS = 300
private val EmphasizedEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/**
 * The frequency-response chart: a response chart (target, source, source + EQ) above a shorter
 * "EQ & error" chart, both on one log frequency axis, drawn on a rounded surface.
 *
 * Touching or dragging shows a cursor through both charts with the values at that frequency.
 * When [data] changes the curves animate from the old to the new shape (when sizes match).
 *
 * @param data the curves, or null to draw an empty surface.
 * @param hidden keys ([SeriesKey]) of curves not to draw.
 */
@Composable
fun ResponseChart(
    data: ChartData?,
    modifier: Modifier = Modifier,
    colors: ChartColors = ChartColors.fromScheme(),
    hidden: Set<String> = emptySet(),
) {
    val painter = ChartPainter(
        colors = colors,
        measurer = rememberTextMeasurer(),
        labelStyle = MaterialTheme.typography.labelSmall.copy(color = colors.label),
    )
    val transition = rememberChartTransition(data)
    val cursor = remember { mutableStateOf<Float?>(null) }
    Canvas(
        modifier
            .clip(RoundedCornerShape(CORNER_RADIUS))
            .background(colors.background)
            .cursorGestures(cursor),
    ) {
        val shown = transition.current() ?: return@Canvas
        with(painter) { drawChart(shown, hidden, cursor.value) }
    }
}

// ---- animation

/** Holds the old and new data and an eased 0..1 progress between them. */
private class ChartTransition(initial: ChartData?) {
    private var from: ChartData? = initial
    private var to: ChartData? = initial
    private val progress = Animatable(1f)

    /** The data to draw right now. Reads animated state, so call it while drawing. */
    fun current(): ChartData? = lerpChartData(from, to, progress.value)

    suspend fun animateTo(data: ChartData?) {
        if (data == to) return
        from = current()
        to = data
        progress.snapTo(0f)
        progress.animateTo(1f, tween(TRANSITION_MS, easing = EmphasizedEasing))
    }
}

@Composable
private fun rememberChartTransition(data: ChartData?): ChartTransition {
    val transition = remember { ChartTransition(data) }
    LaunchedEffect(data) { transition.animateTo(data) }
    return transition
}

// ---- touch

/**
 * The reading cursor: follows a sideways drag, or a press held on one spot (null when let go).
 * Vertical swipes are left alone, so the page still scrolls when a finger lands on the chart.
 */
private fun Modifier.cursorGestures(cursor: MutableState<Float?>): Modifier = this
    .pointerInput(Unit) {
        detectHorizontalDragGestures(
            onDragStart = { cursor.value = it.x },
            onDragEnd = { cursor.value = null },
            onDragCancel = { cursor.value = null },
            onHorizontalDrag = { change, _ ->
                cursor.value = change.position.x
                change.consume()
            },
        )
    }
    .pointerInput(Unit) {
        detectTapGestures(onPress = {
            cursor.value = it.x
            tryAwaitRelease()
            cursor.value = null
        })
    }

// ---- drawing

/** The two chart areas of a canvas. */
private class ChartFrames(val response: PlotFrame, val lower: PlotFrame?) {
    val bottomMost: PlotFrame get() = lower ?: response
}

private class ChartPainter(
    private val colors: ChartColors,
    private val measurer: TextMeasurer,
    private val labelStyle: TextStyle,
) {
    fun DrawScope.drawChart(full: ChartData, hidden: Set<String>, cursorX: Float?) {
        val visible = full.without(hidden)
        val frames = frames(visible, full.hasLowerChart)
        drawAxes(frames)
        frames.lower?.let { drawLower(it, visible) }
        drawResponse(frames.response, visible, full.hasTargetPreferences)
        if (cursorX != null && full.freqs.isNotEmpty()) drawCursor(frames, visible, cursorX)
    }

    private fun DrawScope.frames(visible: ChartData, hasLower: Boolean): ChartFrames {
        val width = size.width
        val left = MARGIN_LEFT.toPx()
        val right = MARGIN_RIGHT.toPx()
        val gap = CHART_GAP.toPx()
        val labelBand = LABEL_BAND.toPx()
        val split = if (hasLower) size.height * RESPONSE_SHARE else size.height
        val response = PlotFrame(
            width = width, height = split, offsetY = 0f, left = left, right = right,
            top = MARGIN_TOP.toPx(), bottom = if (hasLower) gap else labelBand,
            range = niceRange(listOf(visible.tgt, visible.tgtRaw, visible.src, visible.post)),
        )
        val lower = if (hasLower) {
            PlotFrame(
                width = width, height = size.height - split, offsetY = split, left = left, right = right,
                top = gap, bottom = labelBand, range = symmetricRange(listOf(visible.eq, visible.err)),
            )
        } else null
        return ChartFrames(response, lower)
    }

    // -- axes

    private fun DrawScope.drawAxes(frames: ChartFrames) {
        drawGrid(frames.response, yTicks(frames.response.range))
        frames.lower?.let { drawGrid(it, compactTicks(it.range)) }
        drawFrequencyLabels(frames.bottomMost)
    }

    private fun DrawScope.drawGrid(frame: PlotFrame, ticks: List<Float>) {
        val gridColor = colors.grid
        val width = GRID_WIDTH.toPx()
        for ((freq, _) in X_TICKS) {
            val x = frame.x(freq)
            drawLine(gridColor, Offset(x, frame.plotTop), Offset(x, frame.plotBottom), width)
        }
        for (db in ticks) {
            val y = frame.y(db)
            drawLine(gridColor, Offset(frame.plotLeft, y), Offset(frame.plotRight, y), width)
            val label = measurer.measure(formatTick(db), labelStyle)
            val topLeft = Offset(
                frame.plotLeft - Y_LABEL_GAP.toPx() - label.size.width,
                y - label.size.height / 2f,
            )
            drawText(label, topLeft = topLeft)
        }
    }

    private fun DrawScope.drawFrequencyLabels(frame: PlotFrame) {
        val inset = Y_LABEL_GAP.toPx() / 2
        for ((freq, text) in X_TICKS) {
            val label = measurer.measure(text, labelStyle)
            val centred = frame.x(freq) - label.size.width / 2f
            val x = centred.coerceIn(inset, max(inset, size.width - label.size.width - inset))
            drawText(label, topLeft = Offset(x, frame.plotBottom + Y_LABEL_GAP.toPx()))
        }
    }

    // -- curves

    private fun DrawScope.drawResponse(frame: PlotFrame, data: ChartData, showRawTarget: Boolean) {
        val freqs = data.freqs
        data.tgt?.let {
            val path = curvePath(frame, freqs, it)
            drawPath(path, colors.target.copy(alpha = BAND_ALPHA), style = lineStyle(TARGET_BAND_WIDTH.toPx()))
            drawPath(path, colors.target, style = lineStyle(TARGET_CORE_WIDTH.toPx()))
        }
        if (showRawTarget) data.tgtRaw?.let {
            val dash = PathEffect.dashPathEffect(floatArrayOf(DASH_LENGTH.toPx(), DASH_LENGTH.toPx()))
            drawPath(curvePath(frame, freqs, it), colors.targetRaw, style = lineStyle(RAW_TARGET_WIDTH.toPx(), dash))
        }
        data.src?.let { drawPath(curvePath(frame, freqs, it), colors.source, style = lineStyle(SOURCE_WIDTH.toPx())) }
        data.post?.let { drawPath(curvePath(frame, freqs, it), colors.post, style = lineStyle(POST_WIDTH.toPx())) }
    }

    private fun DrawScope.drawLower(frame: PlotFrame, data: ChartData) {
        val zeroY = frame.y(0f)
        drawLine(
            colors.grid.copy(alpha = ZERO_LINE_ALPHA), Offset(frame.plotLeft, zeroY), Offset(frame.plotRight, zeroY),
            GRID_WIDTH.toPx(),
        )
        data.eq?.let { eq ->
            val points = curvePoints(frame, data.freqs, eq)
            drawPath(areaPath(points, zeroY), colors.eq.copy(alpha = AREA_ALPHA))
            drawPath(pathOf(points), colors.eq, style = lineStyle(EQ_WIDTH.toPx()))
        }
        data.err?.let { drawPath(curvePath(frame, data.freqs, it), colors.error, style = lineStyle(ERROR_WIDTH.toPx())) }
        data.eq?.let { eq ->
            for (fc in data.filterFreqs) {
                val center = Offset(frame.x(fc), frame.y(interpolateLog2(data.freqs, eq, fc)))
                drawDot(center, NODE_RADIUS.toPx(), colors.eq)
            }
        }
    }

    private fun DrawScope.drawDot(center: Offset, radius: Float, color: Color) {
        drawCircle(colors.background, radius + DOT_RING.toPx(), center)
        drawCircle(color, radius, center)
    }

    // -- cursor

    private fun DrawScope.drawCursor(frames: ChartFrames, data: ChartData, cursorX: Float) {
        val response = frames.response
        val fraction = (cursorX - response.plotLeft) / response.plotWidth
        val index = nearestIndex(data.freqs, freqAtFraction(fraction))
        val freq = data.freqs[index]
        val x = response.x(freq)
        drawLine(
            colors.cursor, Offset(x, response.plotTop), Offset(x, frames.bottomMost.plotBottom), GRID_WIDTH.toPx(),
        )
        val readout = mutableListOf<Triple<ChartSeries, Float, Color>>()
        for (series in CHART_SERIES) {
            val value = data.curve(series.key)?.getOrNull(index)?.takeIf { it.isFinite() } ?: continue
            val onLower = series.key == SeriesKey.EQ || series.key == SeriesKey.ERROR
            val frame = if (onLower) frames.lower ?: continue else response
            drawDot(Offset(x, frame.y(value)), CURSOR_DOT_RADIUS.toPx(), colors.forKey(series.key))
            readout += Triple(series, value, colors.forKey(series.key))
        }
        drawReadout(freq, readout, x)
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

// ---- curve geometry helpers

private fun lineStyle(width: Float, pathEffect: PathEffect? = null) =
    Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = pathEffect)

/** Pixel points of a curve, thinned to about one point per [PIXELS_PER_POINT]; non-finite values are skipped. */
private fun DrawScope.curvePoints(frame: PlotFrame, freqs: FloatArray, values: FloatArray): List<Offset> {
    val n = min(freqs.size, values.size)
    val stride = max(1, (n / (frame.plotWidth / PIXELS_PER_POINT.toPx())).toInt())
    val points = ArrayList<Offset>(n / stride + 2)
    var i = 0
    while (i < n) {
        if (values[i].isFinite()) points += Offset(frame.x(freqs[i]), frame.y(values[i]))
        i = if (i == n - 1) n else min(i + stride, n - 1)
    }
    return points
}

private fun pathOf(points: List<Offset>): Path = Path().apply {
    points.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }
}

/** The curve closed down (or up) to the horizontal line at [baselineY]. */
private fun areaPath(points: List<Offset>, baselineY: Float): Path = Path().apply {
    if (points.size < 2) return@apply
    moveTo(points.first().x, baselineY)
    points.forEach { lineTo(it.x, it.y) }
    lineTo(points.last().x, baselineY)
    close()
}

private fun DrawScope.curvePath(frame: PlotFrame, freqs: FloatArray, values: FloatArray): Path =
    pathOf(curvePoints(frame, freqs, values))

// ---- formatting

private const val KILO = 1000f

private fun formatFrequency(freq: Float): String =
    if (freq >= KILO) String.format(Locale.US, "%.2f kHz", freq / KILO) else String.format(Locale.US, "%.0f Hz", freq)

private fun formatDb(db: Float): String = String.format(Locale.US, "%+.1f dB", db)

// ---- preview

@Preview(showBackground = true, widthDp = 380, heightDp = 340)
@Composable
private fun ResponseChartPreview() {
    MaterialTheme {
        ResponseChart(
            data = sampleChartData(),
            modifier = Modifier.fillMaxWidth().height(320.dp).padding(8.dp),
        )
    }
}

@Preview(showBackground = true, widthDp = 380, heightDp = 240)
@Composable
private fun ResponseChartNoEqPreview() {
    MaterialTheme {
        ResponseChart(
            data = sampleChartData(withEq = false),
            modifier = Modifier.fillMaxWidth().height(220.dp).padding(8.dp),
        )
    }
}
