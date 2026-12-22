package app.squigmatch.android.device

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.TextMeasurer
import app.squigmatch.shared.chart.SOUND_REGIONS
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.max

/** One curve on a device chart: dB at the chart's shared frequency list. */
data class CurveLine(
    val db: List<Double>,
    val color: Color,
    val dashed: Boolean = false,
    val width: Dp = 2.5.dp,
    val label: String = "",
)

private const val F_LO = 20.0
private const val F_HI = 20_000.0

private fun xOf(hz: Double, left: Float, width: Float): Float =
    left + (ln(hz / F_LO) / ln(F_HI / F_LO)).toFloat() * width

private fun DrawScope.curvePath(freqs: List<Double>, db: List<Double>, left: Float, top: Float, w: Float, h: Float, yMax: Double): Path {
    val path = Path()
    val n = minOf(freqs.size, db.size)
    for (i in 0 until n) {
        val x = xOf(freqs[i], left, w)
        val y = top + h / 2 - (db[i].coerceIn(-yMax, yMax) / yMax).toFloat() * (h / 2)
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    return path
}

/** Alternate sound regions faintly shaded, dividers at the boundaries, and each name along the top if it fits. */
private fun DrawScope.drawRegions(
    measurer: TextMeasurer, label: TextStyle, tint: Color, grid: Color,
    left: Float, top: Float, w: Float, h: Float,
) {
    SOUND_REGIONS.forEachIndexed { i, region ->
        val x1 = xOf(region.lo.toDouble(), left, w)
        val x2 = xOf(region.hi.toDouble(), left, w)
        if (i % 2 == 1) drawRect(tint.copy(alpha = 0.06f), Offset(x1, top), Size(x2 - x1, h))
        if (i > 0) drawLine(grid.copy(alpha = 0.15f), Offset(x1, top), Offset(x1, top + h), strokeWidth = 1.dp.toPx())
        val m = measurer.measure(region.name, label)
        if (m.size.width + 6.dp.toPx() <= x2 - x1) {
            drawText(m, topLeft = Offset((x1 + x2) / 2f - m.size.width / 2f, top + 3.dp.toPx()))
        }
    }
}

private fun yLimit(lines: List<CurveLine>): Double {
    val peak = lines.maxOfOrNull { l -> l.db.maxOfOrNull { abs(it) } ?: 0.0 } ?: 0.0
    val raw = max(6.0, ceil(peak / 3.0) * 3.0)
    return if (raw > 12.0) ceil(peak / 6.0) * 6.0 else raw
}

/**
 * The device curves over 20 Hz to 20 kHz with a dB grid. Read-only: no gestures. [lines] share [freqs]; when there is
 * nothing to draw, [empty] is shown in the middle instead.
 */
@Composable
fun DeviceChart(
    freqs: List<Double>,
    lines: List<CurveLine>,
    modifier: Modifier = Modifier,
    height: Dp = 200.dp,
    empty: String = "",
) {
    val t = LocalSmTokens.current
    val grid = t.line2
    val axis = t.tx2
    val measurer = rememberTextMeasurer()
    val label = TextStyle(fontSize = 10.sp, color = axis)
    val drawn = lines.filter { it.db.isNotEmpty() }
    Box(modifier.fillMaxWidth().height(height), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxWidth().height(height)) {
            val left = 30.dp.toPx()
            val right = 8.dp.toPx()
            val top = 6.dp.toPx()
            val bottom = 18.dp.toPx()
            val w = size.width - left - right
            val h = size.height - top - bottom
            val yMax = yLimit(drawn)
            // dB grid every 3 dB (every 6 when the range is large), the 0 dB line a little stronger.
            val step = if (yMax > 12) 6.0 else 3.0
            var db = -yMax
            while (db <= yMax + 1e-9) {
                val y = top + h / 2 - (db / yMax).toFloat() * (h / 2)
                drawLine(grid.copy(alpha = if (abs(db) < 1e-9) 0.9f else 0.35f), Offset(left, y), Offset(left + w, y), strokeWidth = 1.dp.toPx())
                val text = "%+.0f".format(db).replace("+0", "0")
                val m = measurer.measure(text, label)
                drawText(m, topLeft = Offset(left - m.size.width - 4.dp.toPx(), y - m.size.height / 2f))
                db += step
            }
            drawRegions(measurer, label, axis, grid, left, top, w, h)
            for (hz in listOf(20.0, 100.0, 1000.0, 10000.0, 20000.0)) {
                val x = xOf(hz, left, w)
                if (hz != 20.0 && hz != 20000.0) drawLine(grid.copy(alpha = 0.35f), Offset(x, top), Offset(x, top + h), strokeWidth = 1.dp.toPx())
                val text = if (hz >= 1000) "${(hz / 1000).toInt()}k" else hz.toInt().toString()
                val m = measurer.measure(text, label)
                val tx = (x - m.size.width / 2f).coerceIn(left - 8.dp.toPx(), size.width - m.size.width.toFloat())
                drawText(m, topLeft = Offset(tx, top + h + 3.dp.toPx()))
            }
            drawn.forEach { l ->
                val effect = if (l.dashed) PathEffect.dashPathEffect(floatArrayOf(10.dp.toPx(), 7.dp.toPx())) else null
                drawPath(
                    curvePath(freqs, l.db, left, top, w, h, yMax), l.color,
                    style = Stroke(l.width.toPx(), cap = StrokeCap.Round, pathEffect = effect),
                )
            }
        }
        if (drawn.isEmpty() && empty.isNotEmpty()) {
            Text(empty, style = MaterialTheme.typography.bodyMedium, color = axis)
        }
    }
}

/** A tiny curve for a slot card: no axes, the 0 dB line only. */
@Composable
fun CurveThumbnail(freqs: List<Double>, db: List<Double>, color: Color, modifier: Modifier = Modifier) {
    val zero = LocalSmTokens.current.line2
    Canvas(modifier) {
        val h = size.height
        val w = size.width
        drawLine(zero, Offset(0f, h / 2), Offset(w, h / 2), strokeWidth = 1.dp.toPx())
        if (db.isEmpty()) return@Canvas
        val yMax = max(6.0, ceil((db.maxOfOrNull { abs(it) } ?: 0.0) / 3.0) * 3.0)
        drawPath(curvePath(freqs, db, 0f, 2.dp.toPx(), w, h - 4.dp.toPx(), yMax), color, style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round))
    }
}

/** Fixed colours for compared slots (the shown slot uses the theme's primary). */
val CompareColours = listOf(
    Color(0xFFFF9F43), Color(0xFF34D399), Color(0xFFF472B6), Color(0xFFC084FC), Color(0xFF22D3EE), Color(0xFFFECA57),
)

/** Light-mode-aware colours for compared slots so yellow/cyan never vanish on light backgrounds. */
fun compareColours(dark: Boolean): List<Color> = if (dark) CompareColours else listOf(
    Color(0xFFC25400), Color(0xFF047857), Color(0xFFBE185D), Color(0xFF6D28D9), Color(0xFF0E7490), Color(0xFF9A6700),
)
