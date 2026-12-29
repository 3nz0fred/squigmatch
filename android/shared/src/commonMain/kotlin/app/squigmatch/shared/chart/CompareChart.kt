package app.squigmatch.shared.chart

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
import androidx.compose.ui.unit.dp
import kotlin.math.max

/**
 * Shared multi-curve comparison chart (used by both Android and Desktop).
 * Supports single-pane comparison AND dual-pane Find similar view (upper FR + shaded `not ranked` band + lower EQ curves).
 */
@Composable
fun SharedCompareChart(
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
        val upperFrame = drawCompareChart(shown, painter, colors, measurer, labelStyle, window, dbZoom)

        val x = cursor.value
        if (x != null && !shown.isEmpty) drawCompareCursor(upperFrame, shown, x, colors, measurer, labelStyle, painter)
    }
}

/** Everything but the cursor, on the whole draw area: the screen's chart and the PNG export draw the same thing. */
internal fun DrawScope.drawCompareChart(
    shown: CompareChartData,
    painter: ChartPainter,
    colors: ChartColors,
    measurer: TextMeasurer,
    labelStyle: TextStyle,
    window: FreqWindow,
    dbZoom: Float,
): PlotFrame {
    val hasEq = shown.eqSeries.isNotEmpty()
    val gapPx = if (hasEq) 20.dp.toPx() else 0f
    val topPx = MARGIN_TOP.toPx()
    val bottomPx = LABEL_BAND.toPx()
    val avail = max(40f, size.height - topPx - bottomPx - gapPx)
    val upperH = if (hasEq) avail * 0.64f else avail
    val lowerH = if (hasEq) avail - upperH else 0f

    val upperFrame = PlotFrame(
        width = size.width, height = topPx + upperH + bottomPx, offsetY = 0f,
        left = MARGIN_LEFT.toPx(), right = MARGIN_RIGHT.toPx(), top = topPx, bottom = bottomPx,
        range = zoomRange(shown.range, dbZoom), window = window,
    )
    with(painter) {
        inPlot(upperFrame) {
            drawRegionBands(upperFrame)
            shown.notRankedFromHz?.let { cutHz ->
                val x0 = upperFrame.x(cutHz).coerceIn(upperFrame.plotLeft, upperFrame.plotRight)
                if (upperFrame.plotRight > x0) {
                    drawRect(colors.label.copy(alpha = 0.08f), Offset(x0, upperFrame.plotTop), Size(upperFrame.plotRight - x0, upperFrame.plotHeight))
                    val nr = measurer.measure("not ranked", labelStyle)
                    drawText(nr, topLeft = Offset((x0 + 6.dp.toPx()).coerceAtMost(upperFrame.plotRight - nr.size.width - 2f), upperFrame.plotTop + 20.dp.toPx()))
                }
            }
        }
        drawGrid(upperFrame, yTicks(upperFrame.range))
        inPlot(upperFrame) {
            drawZeroLine(upperFrame, shown.centre, colors.grid)
            for (s in shown.series) drawSeries(upperFrame, shown.freqs, s)
        }
        drawRegionLabels(upperFrame)
        if (!hasEq) drawFrequencyLabels(upperFrame)
    }

    if (hasEq) {
        val lowerOffset = topPx + upperH + gapPx
        val lowerFrame = PlotFrame(
            width = size.width, height = lowerH + bottomPx, offsetY = lowerOffset,
            left = MARGIN_LEFT.toPx(), right = MARGIN_RIGHT.toPx(), top = 0f, bottom = bottomPx,
            range = shown.eqRange, window = window,
        )
        with(painter) {
            drawGrid(lowerFrame, compactTicks(lowerFrame.range))   // both ends marked, so the curves' size can be read
            drawFrequencyLabels(lowerFrame)
            inPlot(lowerFrame) {
                drawZeroLine(lowerFrame, 0f, colors.grid)
                for (s in shown.eqSeries) drawSeries(lowerFrame, shown.freqs, s)
                shown.eqLabel?.let { lbl ->
                    val maxW = (lowerFrame.plotWidth - 12.dp.toPx()).toInt().coerceAtLeast(1)
                    // the whole caption, else the short one, else none: never cut off
                    val style = labelStyle.copy(fontWeight = FontWeight.SemiBold)
                    val lay = listOfNotNull(lbl, shown.eqLabelShort).map { measurer.measure(it, style, softWrap = false, maxLines = 1) }
                        .firstOrNull { it.size.width <= maxW }
                    if (lay != null) drawText(lay, topLeft = Offset(lowerFrame.plotLeft + 6.dp.toPx(), lowerFrame.plotTop + 3.dp.toPx()))
                }
            }
        }
    }
    return upperFrame
}

private fun DrawScope.drawZeroLine(frame: PlotFrame, centre: Float, grid: Color) {
    val y = frame.y(centre)
    drawLine(grid.copy(alpha = 0.8f), Offset(frame.plotLeft, y), Offset(frame.plotRight, y), GRID_WIDTH.toPx())
}

private fun DrawScope.drawSeries(frame: PlotFrame, freqs: FloatArray, s: CompareSeries) {
    val dash = if (s.dashed) PathEffect.dashPathEffect(floatArrayOf(DASH_LENGTH.toPx(), DASH_LENGTH.toPx())) else null
    drawPath(curvePath(frame, freqs, s.db), Color(s.argb), style = lineStyle(s.strokeWidth * density, dash))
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
    val chipX = if (lineX > size.width / 2f) lineX - chipSize.width - margin else lineX + margin
    val clampedX = chipX.coerceIn(margin, max(margin, size.width - chipSize.width - margin))
    drawRoundRect(colors.chip.copy(alpha = 0.92f), Offset(clampedX, margin), chipSize, CornerRadius(CHIP_CORNER.toPx()))
    drawText(layout, topLeft = Offset(clampedX + padX, margin + padY))
}
