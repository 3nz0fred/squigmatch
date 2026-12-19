package app.squigmatch.android.chart

import app.squigmatch.shared.chart.ChartSeries
import app.squigmatch.shared.chart.DbRange
import app.squigmatch.shared.chart.MIN_DB_SPAN
import app.squigmatch.shared.chart.niceRange

import app.squigmatch.android.compare.CmpRender
import app.squigmatch.android.compare.colourForSurface
import app.squigmatch.android.compare.parseHexColour
import app.squigmatch.android.compare.shortName
import app.squigmatch.android.compare.visibleSeries

// The Compare chart's data and the arithmetic around it. Pure Kotlin (no Compose), so it can be unit-tested.
// Named CompareSeries because ChartSeries already means one of the Match chart's five fixed curves.

/** One curve of the Compare chart: [db] on the shared frequency grid (NaN where there is no value), colour as opaque ARGB. */
class CompareSeries(
    val id: String,
    val label: String,
    val db: FloatArray,
    val argb: Int,
    val dashed: Boolean,
)

/** Everything the Compare chart draws: the shared [freqs], the visible [series] and the engine's dB range. */
class CompareChartData(
    val freqs: FloatArray,
    val series: List<CompareSeries>,
    val range: DbRange,
    /** Where the 0 dB / phon reference line is drawn (the render's y_center). */
    val centre: Float,
    /** The baseline curve's name, or null: the readout then says "vs <name>". */
    val baselineName: String?,
) {
    val isEmpty: Boolean get() = series.isEmpty() || freqs.isEmpty()
}

/**
 * The chart data for a render, from its visible series. Colours are nudged to contrast with [surfaceArgb] (the chart's
 * background), so a pale curve is still seen on a light theme and a dark one on a dark theme.
 */
fun CmpRender.toChartData(surfaceArgb: Int): CompareChartData {
    val shown = visibleSeries(this)
    val grid = freqs.toFloatArray()
    val series = shown.map { s ->
        val base = parseHexColour(s.colour) ?: 0xFF808080.toInt()
        CompareSeries(
            id = s.id,
            label = s.label,
            db = FloatArray(grid.size) { i -> s.db.getOrNull(i) ?: Float.NaN },
            argb = colourForSurface(base, surfaceArgb),
            dashed = s.dashed,
        )
    }
    val name = baselineId?.let { id -> this.series.firstOrNull { it.id == id }?.label }
    return CompareChartData(grid, series, compareDbRange(yRange, series.map { it.db }), yCenter, name?.let { shortName(it, 18) })
}

/**
 * The dB axis of a Compare chart: the engine's `y_range` when it is a usable (low, high) pair, else a nice range
 * fitted to every visible series together.
 */
fun compareDbRange(yRange: List<Float>, series: List<FloatArray>): DbRange {
    val lo = yRange.getOrNull(0)
    val hi = yRange.getOrNull(1)
    if (lo != null && hi != null && lo.isFinite() && hi.isFinite() && hi - lo >= MIN_DB_SPAN) return DbRange(lo, hi)
    return niceRange(series)
}

/** One line of the hover readout. */
class CompareReadout(val label: String, val argb: Int, val db: Float)

/** The values of every series at grid [index]; a series with no value there is left out. */
fun CompareChartData.readoutAt(index: Int): List<CompareReadout> =
    series.mapNotNull { s ->
        val v = s.db.getOrNull(index)
        if (v == null || v.isNaN()) null else CompareReadout(shortName(s.label), s.argb, v)
    }
