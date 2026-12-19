package app.squigmatch.android.chart

import app.squigmatch.shared.chart.CHIP_CORNER
import app.squigmatch.shared.chart.cursorGestures
import app.squigmatch.shared.chart.pinchGestures
import app.squigmatch.shared.chart.CHIP_MARGIN
import app.squigmatch.shared.chart.CHIP_PADDING_X
import app.squigmatch.shared.chart.CHIP_PADDING_Y
import app.squigmatch.shared.chart.CORNER_RADIUS
import app.squigmatch.shared.chart.CURSOR_DOT_RADIUS
import app.squigmatch.shared.chart.ChartColors
import app.squigmatch.shared.chart.ChartPainter
import app.squigmatch.shared.chart.DASH_LENGTH
import app.squigmatch.shared.chart.FreqWindow
import app.squigmatch.shared.chart.GRID_WIDTH
import app.squigmatch.shared.chart.LABEL_BAND
import app.squigmatch.shared.chart.MARGIN_LEFT
import app.squigmatch.shared.chart.MARGIN_RIGHT
import app.squigmatch.shared.chart.MARGIN_TOP
import app.squigmatch.shared.chart.PlotFrame
import app.squigmatch.shared.chart.ResponseChart
import app.squigmatch.shared.chart.TouchState
import app.squigmatch.shared.chart.curvePath
import app.squigmatch.shared.chart.formatDb
import app.squigmatch.shared.chart.formatFrequency
import app.squigmatch.shared.chart.lineStyle
import app.squigmatch.shared.chart.nearestIndex
import app.squigmatch.shared.chart.yTicks
import app.squigmatch.shared.chart.zoomRange

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import kotlin.math.max

/**
 * The comparison chart: any number of curves on one log frequency axis, drawn with the same axes, grid, sound
 * regions, zoom and cursor as [ResponseChart] (it uses the same painter, so those look identical). Dashed series
 * (targets) are dashed. Touching or dragging shows a cursor and a readout listing every series' value at that
 * frequency; with a baseline the values are differences ("vs <name>").
 *
 * @param data what to draw, or null for an empty surface.
 * @param freqWindow the visible frequency range as (low, high), or null for 20 Hz to 20 kHz.
 * @param dbZoom magnification of the dB axis about its middle (1 = the engine's range).
 */
@Composable
fun CompareChart(
    data: CompareChartData?,
    modifier: Modifier = Modifier,
    colors: ChartColors = ChartColors.fromScheme(),
    freqWindow: Pair<Float, Float>? = null,
    onZoomGesture: ((anchor: Float, pan: Float, zoom: Float) -> Unit)? = null,
    onDoubleTap: (() -> Unit)? = null,
    dbZoom: Float = 1f,
) {
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = colors.label)
    val painter = ChartPainter(colors = colors, measurer = measurer, labelStyle = labelStyle)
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
        val shown = data ?: return@Canvas
        val frame = PlotFrame(
            width = size.width, height = size.height, offsetY = 0f,
            left = MARGIN_LEFT.toPx(), right = MARGIN_RIGHT.toPx(), top = MARGIN_TOP.toPx(), bottom = LABEL_BAND.toPx(),
            range = zoomRange(shown.range, dbZoom), window = window,
        )
        with(painter) {
            inPlot(frame) { drawRegionBands(frame) }
            drawGrid(frame, yTicks(frame.range))
            drawFrequencyLabels(frame)
            inPlot(frame) {
                drawZeroLine(frame, shown.centre, colors.grid)
                for (s in shown.series) drawSeries(frame, shown.freqs, s)
            }
            drawRegionLabels(frame)
        }
        val x = cursor.value
        if (x != null && !shown.isEmpty) drawCompareCursor(frame, shown, x, colors, measurer, labelStyle, painter)
    }
}

private fun DrawScope.drawZeroLine(frame: PlotFrame, centre: Float, grid: Color) {
    val y = frame.y(centre)
    drawLine(grid.copy(alpha = 0.8f), Offset(frame.plotLeft, y), Offset(frame.plotRight, y), GRID_WIDTH.toPx())
}

private fun DrawScope.drawSeries(frame: PlotFrame, freqs: FloatArray, s: CompareSeries) {
    val dash = if (s.dashed) PathEffect.dashPathEffect(floatArrayOf(DASH_LENGTH.toPx(), DASH_LENGTH.toPx())) else null
    drawPath(curvePath(frame, freqs, s.db), Color(s.argb), style = lineStyle(2f * density, dash))
}

private fun DrawScope.drawCompareCursor(
    frame: PlotFrame,
    data: CompareChartData,
    cursorX: Float,
    colors: ChartColors,
    measurer: TextMeasurer,
    labelStyle: TextStyle,
    painter: ChartPainter,
) {
    val x = cursorX.coerceIn(frame.plotLeft, frame.plotRight)
    val index = nearestIndex(data.freqs, frame.freqAt(x))
    val freq = data.freqs[index]
    val lineX = frame.x(freq)
    drawLine(colors.cursor, Offset(lineX, frame.plotTop), Offset(lineX, frame.plotBottom), GRID_WIDTH.toPx())
    val rows = data.readoutAt(index)
    with(painter) {
        for (s in data.series) {
            val v = s.db.getOrNull(index)?.takeIf { it.isFinite() } ?: continue
            drawDot(Offset(lineX, frame.y(v)), CURSOR_DOT_RADIUS.toPx(), Color(s.argb))
        }
    }
    val text = buildAnnotatedString {
        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
            append(formatFrequency(freq))
            if (data.baselineName != null) append("  vs ${data.baselineName}")
        }
        for (r in rows) {
            append("\n")
            withStyle(SpanStyle(color = Color(r.argb))) { append("● ${r.label} ") }
            append(formatDb(r.db))
        }
    }
    val margin = CHIP_MARGIN.toPx()
    val padX = CHIP_PADDING_X.toPx()
    val padY = CHIP_PADDING_Y.toPx()
    val maxTextWidth = max(1f, size.width - 2 * (margin + padX)).toInt()
    val layout = measurer.measure(text, labelStyle.copy(color = colors.chipText), constraints = Constraints(maxWidth = maxTextWidth))
    val chipSize = Size(layout.size.width + 2 * padX, layout.size.height + 2 * padY)
    // The chip sits on the side of the cursor with more room, so it does not cover the curves under the finger.
    val chipX = if (lineX > size.width / 2f) lineX - chipSize.width - margin else lineX + margin
    val clampedX = chipX.coerceIn(margin, max(margin, size.width - chipSize.width - margin))
    drawRoundRect(colors.chip.copy(alpha = 0.92f), Offset(clampedX, margin), chipSize, CornerRadius(CHIP_CORNER.toPx()))
    drawText(layout, topLeft = Offset(clampedX + padX, margin + padY))
}
