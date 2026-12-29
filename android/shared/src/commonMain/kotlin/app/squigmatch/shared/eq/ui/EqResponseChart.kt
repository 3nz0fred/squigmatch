package app.squigmatch.shared.eq.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.chart.CORNER_RADIUS
import app.squigmatch.shared.chart.ChartData
import app.squigmatch.shared.chart.interpolateLog2
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import app.squigmatch.shared.chart.ChartColors
import app.squigmatch.shared.chart.ChartPainter
import app.squigmatch.shared.chart.DbRange
import app.squigmatch.shared.chart.FreqWindow
import app.squigmatch.shared.chart.LABEL_BAND
import app.squigmatch.shared.chart.MARGIN_LEFT
import app.squigmatch.shared.chart.MARGIN_RIGHT
import app.squigmatch.shared.chart.MARGIN_TOP
import app.squigmatch.shared.chart.PlotFrame
import app.squigmatch.shared.chart.curvePath
import app.squigmatch.shared.chart.yTicks
import app.squigmatch.shared.eq.EQ_FC_MAX
import app.squigmatch.shared.eq.EQ_FC_MIN
import app.squigmatch.shared.eq.EQ_GAIN_LIMIT
import app.squigmatch.shared.eq.EQ_Q_MAX
import app.squigmatch.shared.eq.EQ_Q_MIN
import app.squigmatch.shared.eq.SharedBiquad
import app.squigmatch.shared.eq.SharedEqBand
import app.squigmatch.shared.eq.SharedEqState
import app.squigmatch.shared.eq.eqInkForArgb
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow

private val EQ_GRID = SharedBiquad.logGrid(256)

/**
 * Interactive parametric EQ curve:
 * - Drag any numbered ball to change frequency (X) and gain (Y).
 * - Mouse wheel over the chart adjusts the selected band's Q.
 * - Double-tap empty area to add a new band at that frequency and gain.
 */
@Composable
fun EqResponseChart(
    eq: SharedEqState,
    bandColours: List<Long>,
    colors: ChartColors,
    onSelect: (Int) -> Unit,
    onBeginDrag: () -> Unit,
    onDragBand: (index: Int, fc: Double, gain: Double) -> Unit,
    onEndDrag: () -> Unit,
    onAdjustQ: (index: Int, q: Double) -> Unit,
    onAddAt: (fc: Double, gain: Double) -> Unit,
    modifier: Modifier = Modifier,
    dbHalfSpan: Float = 15f,
    /** The current match's source and target: drawn as Source + this EQ, and Target ("Show pair"). */
    pair: ChartData? = null,
    /** A right-click on a band's ball, with where it was in the window. */
    onMenu: (Int, Offset) -> Unit = { _, _ -> },
) {
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = colors.label)
    val painter = ChartPainter(colors = colors, measurer = measurer, labelStyle = labelStyle)
    val range = remember(dbHalfSpan) { DbRange(-dbHalfSpan, dbHalfSpan) }
    val currentEq by rememberUpdatedState(eq)
    val sizeRef = remember { FloatArray(2) }
    val dragRef = remember { intArrayOf(-1) }

    fun frameFor(w: Float, h: Float, density: Float) = PlotFrame(
        width = w, height = h, offsetY = 0f,
        left = (MARGIN_LEFT.value * density),
        right = (MARGIN_RIGHT.value * density),
        top = (MARGIN_TOP.value * density),
        bottom = (LABEL_BAND.value * density),
        range = range,
        window = FreqWindow.FULL,
    )

    val densityVal = androidx.compose.ui.platform.LocalDensity.current.density

    Canvas(
        modifier
            .clip(RoundedCornerShape(CORNER_RADIUS))
            .background(colors.background)
            .onSizeChanged { sizeRef[0] = it.width.toFloat(); sizeRef[1] = it.height.toFloat() }
            .bandMenu { pos, at ->
                val f = frameFor(sizeRef[0], sizeRef[1], densityVal)
                fun distance(i: Int) = currentEq.bands[i].let { hypot(pos.x - f.x(it.fc.toFloat()), pos.y - f.y(it.gain.toFloat().coerceIn(range.lo, range.hi))) }
                val hit = currentEq.bands.indices.minByOrNull { distance(it) }
                if (hit != null && distance(hit) < 24f * densityVal) onMenu(hit, at)
            }
            .pointerInput(densityVal, dbHalfSpan) {
                detectTapGestures(
                    onTap = { pos ->
                        val f = frameFor(sizeRef[0], sizeRef[1], densityVal)
                        val hit = currentEq.bands.indices.minByOrNull { i ->
                            val b = currentEq.bands[i]
                            hypot(pos.x - f.x(b.fc.toFloat()), pos.y - f.y(b.gain.toFloat()))
                        }
                        if (hit != null) {
                            val b = currentEq.bands[hit]
                            if (hypot(pos.x - f.x(b.fc.toFloat()), pos.y - f.y(b.gain.toFloat())) < 24.dp.toPx()) {
                                onSelect(hit)
                            }
                        }
                    },
                    onDoubleTap = { pos ->
                        val f = frameFor(sizeRef[0], sizeRef[1], densityVal)
                        val fc = f.freqAt(pos.x).toDouble().coerceIn(EQ_FC_MIN, EQ_FC_MAX)
                        val frac = ((pos.y - f.plotTop) / f.plotHeight).coerceIn(0f, 1f)
                        val gain = (range.hi - frac * (range.hi - range.lo)).toDouble().coerceIn(-EQ_GAIN_LIMIT, EQ_GAIN_LIMIT)
                        onAddAt(fc, gain)
                    },
                )
            }
            .pointerInput(densityVal, dbHalfSpan) {
                detectDragGestures(
                    onDragStart = { start ->
                        val f = frameFor(sizeRef[0], sizeRef[1], densityVal)
                        val hit = currentEq.bands.indices.minByOrNull { i ->
                            val b = currentEq.bands[i]
                            hypot(start.x - f.x(b.fc.toFloat()), start.y - f.y(b.gain.toFloat()))
                        }
                        if (hit != null) {
                            val b = currentEq.bands[hit]
                            if (hypot(start.x - f.x(b.fc.toFloat()), start.y - f.y(b.gain.toFloat())) < 28.dp.toPx()) {
                                dragRef[0] = hit
                                onSelect(hit)
                                onBeginDrag()
                            } else {
                                dragRef[0] = -1
                            }
                        }
                    },
                    onDragEnd = { if (dragRef[0] >= 0) { dragRef[0] = -1; onEndDrag() } },
                    onDragCancel = { if (dragRef[0] >= 0) { dragRef[0] = -1; onEndDrag() } },
                    onDrag = { change, _ ->
                        val idx = dragRef[0]
                        if (idx in currentEq.bands.indices) {
                            change.consume()
                            val f = frameFor(sizeRef[0], sizeRef[1], densityVal)
                            val fc = f.freqAt(change.position.x).toDouble().coerceIn(EQ_FC_MIN, EQ_FC_MAX)
                            val frac = ((change.position.y - f.plotTop) / f.plotHeight).coerceIn(0f, 1f)
                            val gain = (range.hi - frac * (range.hi - range.lo)).toDouble().coerceIn(-EQ_GAIN_LIMIT, EQ_GAIN_LIMIT)
                            onDragBand(idx, fc, gain)
                        }
                    },
                )
            }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Scroll) {
                            val sel = currentEq.selected
                            if (sel in currentEq.bands.indices) {
                                val dy = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                                if (dy != 0f) {
                                    val b = currentEq.bands[sel]
                                    val factor = if (dy < 0f) 1.12 else 1.0 / 1.12
                                    onAdjustQ(sel, (b.q * factor).coerceIn(EQ_Q_MIN, EQ_Q_MAX))
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        }
                    }
                }
            },
    ) {
        val frame = frameFor(size.width, size.height, density)
        with(painter) {
            inPlot(frame) { drawRegionBands(frame) }
            drawGrid(frame, yTicks(frame.range))
            drawFrequencyLabels(frame)
            inPlot(frame) {
                val y0 = frame.y(0f)
                drawLine(colors.grid.copy(alpha = 0.85f), Offset(frame.plotLeft, y0), Offset(frame.plotRight, y0), 1.2.dp.toPx())

                pair?.let { drawPair(frame, it, eq.outputBands, colors) }

                // Individual band curves (subtle fill for selected)
                eq.bands.forEachIndexed { i, b ->
                    val col = Color(bandColours.getOrElse(i) { 0xFF60A5FAL })
                    val db = SharedBiquad.bandDb(b, EQ_GRID)
                    val path = curvePath(frame, EQ_GRID, db)
                    val alpha = if (!b.enabled) 0.16f else if (i == eq.selected) 0.85f else 0.35f
                    if (i == eq.selected && b.enabled) {
                        val fillPath = Path().apply {
                            addPath(path)
                            lineTo(frame.x(EQ_GRID.last()), y0)
                            lineTo(frame.x(EQ_GRID.first()), y0)
                            close()
                        }
                        drawPath(fillPath, col.copy(alpha = 0.16f))
                    }
                    drawPath(path, col.copy(alpha = alpha), style = Stroke(width = (if (i == eq.selected) 2.dp else 1.3.dp).toPx()))
                }

                // thin: your own bands, when the shape or tone makes the result differ; thick: the result
                if (eq.layerResult.bands.isNotEmpty() && eq.bands.any { it.enabled }) {
                    val own = curvePath(frame, EQ_GRID, SharedBiquad.curveDb(eq.bands, EQ_GRID))
                    drawPath(own, colors.post.copy(alpha = 0.7f), style = Stroke(width = 1.2.dp.toPx()))
                }
                if (eq.outputBands.any { it.enabled }) {
                    val total = curvePath(frame, EQ_GRID, SharedBiquad.curveDb(eq.outputBands, EQ_GRID))
                    drawPath(total, colors.post, style = Stroke(width = 3.dp.toPx()))
                }

                // Draggable numbered balls
                eq.bands.forEachIndexed { i, b ->
                    val col = Color(bandColours.getOrElse(i) { 0xFF60A5FAL })
                    val cx = frame.x(b.fc.toFloat())
                    val cy = frame.y(b.gain.toFloat().coerceIn(range.lo, range.hi))
                    val isSel = i == eq.selected
                    val r = (if (isSel) 11.dp else 9.dp).toPx()
                    if (isSel) drawCircle(col.copy(alpha = 0.28f), r + 4.dp.toPx(), Offset(cx, cy))
                    drawCircle(if (b.enabled) col else col.copy(alpha = 0.35f), r, Offset(cx, cy))
                    if (isSel) drawCircle(colors.target, r, Offset(cx, cy), style = Stroke(1.8.dp.toPx()))
                    val ink = Color(eqInkForArgb(bandColours.getOrElse(i) { 0xFF60A5FAL }))
                    val lay = measurer.measure("${i + 1}", labelStyle.copy(color = ink, fontSize = 10.sp, fontWeight = FontWeight.Bold))
                    drawText(lay, topLeft = Offset(cx - lay.size.width / 2f, cy - lay.size.height / 2f))
                }
            }
            drawRegionLabels(frame)
        }
    }
}

/** Both curves of the pair, shifted by the source's average so they sit near 0 dB like the EQ does. */
private fun DrawScope.drawPair(frame: PlotFrame, pair: ChartData, bands: List<SharedEqBand>, colors: ChartColors) {
    val (sourceEq, target) = pairCurves(pair, bands, EQ_GRID) ?: return
    drawPath(
        curvePath(frame, EQ_GRID, target), colors.label,
        style = Stroke(width = 1.4.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))),
    )
    drawPath(curvePath(frame, EQ_GRID, sourceEq), colors.target.copy(alpha = 0.85f), style = Stroke(width = 1.4.dp.toPx()))
}

/** Source + [bands] and the target on [grid], both less the source's average; null without both curves. */
fun pairCurves(pair: ChartData, bands: List<SharedEqBand>, grid: FloatArray): Pair<FloatArray, FloatArray>? {
    val source = pair.src ?: return null
    val target = pair.tgt ?: return null
    val finite = source.filter { it.isFinite() }
    if (finite.isEmpty()) return null
    val shift = finite.average().toFloat()
    val eq = SharedBiquad.curveDb(bands, grid)
    return FloatArray(grid.size) { interpolateLog2(pair.freqs, source, grid[it]) - shift + eq[it] } to
        FloatArray(grid.size) { interpolateLog2(pair.freqs, target, grid[it]) - shift }
}
