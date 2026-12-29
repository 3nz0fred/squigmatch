package app.squigmatch.shared.chart

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.max

// Error by number of bands: where more bands stop helping (the PC app's small chart under the error tiles).

/** One point: the error ([db]) after fitting [bands] bands. */
data class HistoryPoint(val bands: Int, val db: Float)

/** The axes of the chart: x from 0 to [maxBands], y from 0 to [maxDb] (both whole numbers so the labels are tidy). */
data class HistoryBounds(val maxBands: Int, val maxDb: Float)

/** [raw] as [bands, dB] pairs (the engine's shape) -> points; anything malformed or not finite is skipped. */
fun historyPoints(raw: List<List<Double>>): List<HistoryPoint> = raw.mapNotNull { p ->
    val bands = p.getOrNull(0)
    val db = p.getOrNull(1)
    if (bands == null || db == null || !bands.isFinite() || !db.isFinite() || bands < 0) null
    else HistoryPoint(bands.toInt(), db.toFloat())
}

/** Axis limits holding every point; the placebo line's position only counts when the fit reaches it. */
fun historyBounds(points: List<HistoryPoint>): HistoryBounds {
    val maxBands = max(points.maxOfOrNull { it.bands } ?: 1, 1)
    val maxDb = points.maxOfOrNull { it.db } ?: 1f
    return HistoryBounds(maxBands, max(ceil(maxDb).toInt(), 1).toFloat())
}

/** Whether the placebo marker belongs on the chart: only when the fit has more bands than [placeboBands]. */
fun showsPlacebo(bounds: HistoryBounds, placeboBands: Int): Boolean = bounds.maxBands > placeboBands

private val HISTORY_MARGIN_LEFT = 30.dp
private val MARGIN = 10.dp
private val HISTORY_LABEL_BAND = 16.dp
private val LINE_WIDTH = 2.dp
private val DOT_RADIUS = 3.dp

/**
 * A small line chart of [points] (error against number of bands). Draws nothing but the surface while there
 * are fewer than one point. [placeboBands] draws the dashed "placebo" marker when the fit goes past it.
 */
@Composable
fun BandHistoryChart(
    points: List<HistoryPoint>,
    placeboBands: Int,
    modifier: Modifier = Modifier,
    lineColor: Color = app.squigmatch.shared.ui.tokens.LocalSmTokens.current.acText,
    placeboColor: Color = MaterialTheme.colorScheme.tertiary,
    gridColor: Color = MaterialTheme.colorScheme.outlineVariant,
    labelColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    background: Color = MaterialTheme.colorScheme.surfaceContainer,
) {
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = labelColor)
    Canvas(modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(16.dp)).background(background)) {
        if (points.isEmpty()) return@Canvas
        val b = historyBounds(points)
        val left = HISTORY_MARGIN_LEFT.toPx()
        val right = size.width - MARGIN.toPx()
        val top = MARGIN.toPx()
        val bottom = size.height - HISTORY_LABEL_BAND.toPx()
        val xs = b.maxBands.toFloat()
        fun x(bands: Int) = left + (right - left) * bands / xs
        fun y(db: Float) = bottom - (bottom - top) * db / b.maxDb

        // y grid: 0 and the top value, and the middle one when there is room
        for (v in listOf(0f, b.maxDb / 2, b.maxDb).distinct()) {
            drawLine(gridColor, Offset(left, y(v)), Offset(right, y(v)), 1.dp.toPx())
            drawLabel(measurer, labelStyle, "%.0f".format(v), Offset(left - 4.dp.toPx(), y(v)), alignRight = true)
        }
        drawLabel(measurer, labelStyle, "bands", Offset((left + right) / 2, bottom + 2.dp.toPx()), centre = true)
        drawLabel(measurer, labelStyle, "${b.maxBands}", Offset(right - 8.dp.toPx(), bottom + 2.dp.toPx()), centre = true)

        if (showsPlacebo(b, placeboBands)) {
            val px = x(placeboBands)
            drawLine(
                placeboColor, Offset(px, top), Offset(px, bottom), 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())),
            )
            drawLabel(measurer, labelStyle.copy(color = placeboColor), "placebo →", Offset(px + 3.dp.toPx(), top + 2.dp.toPx()))
        }
        val path = Path()
        points.forEachIndexed { i, p -> if (i == 0) path.moveTo(x(p.bands), y(p.db)) else path.lineTo(x(p.bands), y(p.db)) }
        drawPath(path, lineColor, style = Stroke(LINE_WIDTH.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        points.forEach { drawCircle(lineColor, DOT_RADIUS.toPx(), Offset(x(it.bands), y(it.db))) }
    }
}

private fun DrawScope.drawLabel(
    measurer: androidx.compose.ui.text.TextMeasurer, style: TextStyle, text: String, at: Offset,
    alignRight: Boolean = false, centre: Boolean = false,
) {
    val layout = measurer.measure(text, style)
    val x = when {
        alignRight -> at.x - layout.size.width
        centre -> at.x - layout.size.width / 2f
        else -> at.x
    }
    val y = if (alignRight) at.y - layout.size.height / 2f else at.y
    drawText(layout, topLeft = Offset(x, y))
}
