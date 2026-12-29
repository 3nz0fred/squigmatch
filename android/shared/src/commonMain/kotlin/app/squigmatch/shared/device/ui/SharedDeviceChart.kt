package app.squigmatch.shared.device.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.chart.SOUND_REGIONS
import app.squigmatch.shared.chart.interpolateLog2
import androidx.compose.ui.text.font.FontWeight
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.max

/** One curve plotted on [SharedDeviceChart]. */
data class DeviceCurveLine(
    val db: List<Double>,
    val color: Color,
    val dashed: Boolean = false,
    val width: Dp = 2.4.dp,
    val label: String = "",
    /** Centre frequencies of the curve's bands: a numbered dot on the curve at each. */
    val dots: List<Double> = emptyList(),
)

private const val F_LO = 20.0
private const val F_HI = 20_000.0
private val FREQ_TICKS = listOf(20.0, 50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0, 10_000.0, 20_000.0)
private val FREQ_LABELS = listOf("20", "50", "100", "200", "500", "1k", "2k", "5k", "10k", "20k")

private fun xOf(hz: Double, left: Float, width: Float): Float =
    left + (ln(hz.coerceIn(F_LO, F_HI) / F_LO) / ln(F_HI / F_LO)).toFloat() * width

private fun curvePath(freqs: List<Double>, db: List<Double>, left: Float, top: Float, w: Float, h: Float, yMax: Double): Path {
    val path = Path()
    val n = minOf(freqs.size, db.size)
    if (n == 0) return path
    for (i in 0 until n) {
        val x = xOf(freqs[i], left, w)
        val y = top + h / 2f - (db[i].coerceIn(-yMax, yMax) / yMax).toFloat() * (h / 2f)
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    return path
}

private fun DrawScope.drawRegions(
    measurer: TextMeasurer,
    label: TextStyle,
    tint: Color,
    grid: Color,
    left: Float,
    top: Float,
    w: Float,
    h: Float,
) {
    SOUND_REGIONS.forEachIndexed { i, region ->
        val x1 = xOf(region.lo.toDouble(), left, w)
        val x2 = xOf(region.hi.toDouble(), left, w)
        if (i % 2 == 1) drawRect(tint.copy(alpha = 0.055f), Offset(x1, top), Size(x2 - x1, h))
        if (i > 0) drawLine(grid.copy(alpha = 0.45f), Offset(x1, top), Offset(x1, top + h), strokeWidth = 1.dp.toPx())
        val m = measurer.measure(region.name, label)
        if (m.size.width + 6.dp.toPx() <= x2 - x1) {
            drawText(m, topLeft = Offset((x1 + x2) / 2f - m.size.width / 2f, top + 4.dp.toPx()))
        }
    }
}

private fun yLimit(lines: List<DeviceCurveLine>): Double {
    val peak = lines.maxOfOrNull { l -> l.db.maxOfOrNull { abs(it) } ?: 0.0 } ?: 0.0
    val raw = max(6.0, ceil(peak / 3.0) * 3.0)
    return if (raw > 12.0) ceil(peak / 6.0) * 6.0 else raw
}

/**
 * Sm-themed 20 Hz–20 kHz response chart for hardware PEQ slots and fit previews.
 */
@Composable
fun SharedDeviceChart(
    freqs: List<Double>,
    lines: List<DeviceCurveLine>,
    modifier: Modifier = Modifier,
    height: Dp = 220.dp,
    empty: String = "",
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val measurer = rememberTextMeasurer()
    val axisStyle = TextStyle(fontSize = 10.sp, color = t.tx2)
    val drawn = lines.filter { it.db.isNotEmpty() }
    val dotInk = t.s1

    Box(modifier.fillMaxWidth().height(height), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxWidth().height(height)) {
            val padL = 32.dp.toPx()
            val padR = 12.dp.toPx()
            val padT = 8.dp.toPx()
            val padB = 20.dp.toPx()
            val w = (size.width - padL - padR).coerceAtLeast(10f)
            val h = (size.height - padT - padB).coerceAtLeast(10f)
            val yMax = yLimit(drawn)
            val step = if (yMax <= 6.0) 3.0 else if (yMax <= 12.0) 6.0 else 6.0

            drawRegions(measurer, axisStyle, t.tx, t.line, padL, padT, w, h)

            var db = -yMax
            while (db <= yMax + 0.01) {
                val y = padT + h / 2f - (db / yMax).toFloat() * (h / 2f)
                val isZero = abs(db) < 0.01
                drawLine(
                    color = if (isZero) t.line3 else t.line,
                    start = Offset(padL, y),
                    end = Offset(padL + w, y),
                    strokeWidth = if (isZero) 1.2.dp.toPx() else 0.7.dp.toPx(),
                )
                val label = when {
                    isZero -> "0"
                    db > 0 -> "+${db.toInt()}"
                    else -> "\u2212${abs(db).toInt()}"
                }
                val m = measurer.measure(label, axisStyle)
                drawText(m, topLeft = Offset(padL - m.size.width - 5.dp.toPx(), y - m.size.height / 2f))
                db += step
            }

            FREQ_TICKS.forEachIndexed { idx, hz ->
                val x = xOf(hz, padL, w)
                drawLine(t.line.copy(alpha = 0.35f), Offset(x, padT), Offset(x, padT + h), strokeWidth = 0.7.dp.toPx())
                val m = measurer.measure(FREQ_LABELS[idx], axisStyle)
                drawText(m, topLeft = Offset((x - m.size.width / 2f).coerceIn(0f, size.width - m.size.width), padT + h + 4.dp.toPx()))
            }

            if (freqs.isNotEmpty()) {
                drawn.forEach { line ->
                    val path = curvePath(freqs, line.db, padL, padT, w, h, yMax)
                    val effect = if (line.dashed) PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 5.dp.toPx())) else null
                    drawPath(
                        path = path,
                        color = line.color,
                        style = Stroke(width = line.width.toPx(), cap = StrokeCap.Round, pathEffect = effect),
                    )
                }
                drawn.forEach { line ->
                    val grid = FloatArray(minOf(freqs.size, line.db.size)) { freqs[it].toFloat() }
                    val values = FloatArray(grid.size) { line.db[it].toFloat() }
                    line.dots.forEachIndexed { i, fc ->
                        val at = interpolateLog2(grid, values, fc.toFloat()).toDouble().coerceIn(-yMax, yMax)
                        val c = Offset(xOf(fc, padL, w), padT + h / 2f - (at / yMax).toFloat() * (h / 2f))
                        drawCircle(line.color, 7.5.dp.toPx(), c)
                        val n = measurer.measure("${i + 1}", TextStyle(fontSize = 9.sp, fontWeight = FontWeight.Bold, color = dotInk))
                        drawText(n, topLeft = Offset(c.x - n.size.width / 2f, c.y - n.size.height / 2f))
                    }
                }
            }
        }
        if (drawn.isEmpty() && empty.isNotBlank()) {
            SmText(empty, Modifier.padding(horizontal = 36.dp), color = t.tx2, size = d.small, maxLines = 5, align = TextAlign.Center)
        }
    }
}

/** Tiny inline curve preview drawn in slot rows (matching Reference design 2 `device.html`). */
@Composable
fun SlotSparkline(
    freqs: List<Double>,
    db: List<Double>,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val t = LocalSmTokens.current
    Canvas(modifier) {
        val h = size.height
        val w = size.width
        drawLine(t.line2, Offset(0f, h / 2f), Offset(w, h / 2f), strokeWidth = 1.dp.toPx())
        if (freqs.isEmpty() || db.isEmpty()) return@Canvas
        val peak = max(6.0, db.maxOfOrNull { abs(it) } ?: 6.0)
        val path = curvePath(freqs, db, 0f, 1.dp.toPx(), w, (h - 2.dp.toPx()).coerceAtLeast(1f), peak)
        drawPath(path, color = color, style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round))
    }
}
