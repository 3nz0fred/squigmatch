package app.squigmatch.shared.chart

import app.squigmatch.shared.compare.CmpRender
import app.squigmatch.shared.compare.SIMILAR_PALETTE_DARK
import app.squigmatch.shared.compare.SIMILAR_PALETTE_LIGHT
import app.squigmatch.shared.compare.SimilarResult
import app.squigmatch.shared.compare.cmpColourForSurface
import app.squigmatch.shared.compare.cmpParseHexColour
import app.squigmatch.shared.compare.cmpShortName
import app.squigmatch.shared.compare.cmpVisibleSeries

class CompareSeries(
    val id: String,
    val label: String,
    val db: FloatArray,
    val argb: Int,
    val dashed: Boolean = false,
    val strokeWidth: Float = 2f,
)

class CompareChartData(
    val freqs: FloatArray,
    val series: List<CompareSeries>,
    val range: DbRange,
    val centre: Float,
    val baselineName: String?,
    /** Optional lower-pane EQ curves (e.g. Find similar: EQ turning base into each shown match). */
    val eqSeries: List<CompareSeries> = emptyList(),
    val eqRange: DbRange = DbRange(-8f, 8f),
    val eqLabel: String? = null,
    /** Shaded right band (Hz) marking frequencies excluded from Find similar ranking. */
    val notRankedFromHz: Float? = null,
) {
    val isEmpty: Boolean get() = series.isEmpty() || freqs.isEmpty()
}

fun CmpRender.toSharedChartData(surfaceArgb: Int): CompareChartData {
    val shown = cmpVisibleSeries(this)
    val grid = freqs.toFloatArray()
    val series = shown.map { s ->
        val base = cmpParseHexColour(s.colour) ?: 0xFF808080.toInt()
        CompareSeries(
            id = s.id,
            label = s.label,
            db = FloatArray(grid.size) { i -> s.db.getOrNull(i) ?: Float.NaN },
            argb = cmpColourForSurface(base, surfaceArgb),
            dashed = s.dashed,
        )
    }
    val name = baselineId?.let { id -> this.series.firstOrNull { it.id == id }?.label }
    return CompareChartData(grid, series, compareDbRange(yRange, series.map { it.db }), yCenter, name?.let { cmpShortName(it, 18) })
}

fun SimilarResult.toSimilarChartData(
    shownSlots: Map<Int, Int>,
    baseArgb: Int,
    dark: Boolean,
): CompareChartData {
    val palette = if (dark) SIMILAR_PALETTE_DARK else SIMILAR_PALETTE_LIGHT
    val grid = freqs.toFloatArray()
    val baseSeries = CompareSeries(
        id = "base",
        label = base.model,
        db = base.curve.toFloatArray(),
        argb = baseArgb,
        strokeWidth = 2.8f,
    )
    val picked = similar.filter { it.id in shownSlots }
    val matchSeries = picked.map { r ->
        val hex = palette[(shownSlots[r.id] ?: 0) % palette.size]
        CompareSeries(
            id = "sim-${r.id}",
            label = r.model,
            db = r.curve.toFloatArray(),
            argb = cmpParseHexColour(hex) ?: baseArgb,
            strokeWidth = 1.7f,
        )
    }
    val eqSeries = picked.filter { it.eq.size == grid.size }.map { r ->
        val hex = palette[(shownSlots[r.id] ?: 0) % palette.size]
        CompareSeries(
            id = "eq-${r.id}",
            label = r.model,
            db = r.eq.toFloatArray(),
            argb = cmpParseHexColour(hex) ?: baseArgb,
            strokeWidth = 1.7f,
        )
    }
    val eqMaxAbs = eqSeries.flatMap { it.db.asList() }.filter { it.isFinite() }.maxOfOrNull { kotlin.math.abs(it) } ?: 6f
    val eqHalf = kotlin.math.max(4f, kotlin.math.ceil(eqMaxAbs / 2f + 0.5f) * 2f)
    val all = listOf(baseSeries) + matchSeries
    return CompareChartData(
        freqs = grid,
        series = all,
        range = niceRange(all.map { it.db }),
        centre = 0f,
        baselineName = null,
        eqSeries = eqSeries,
        eqRange = DbRange(-eqHalf, eqHalf),
        eqLabel = "EQ that turns your ${cmpShortName(base.model, 22)} into each one",
        notRankedFromHz = if (loHz <= 25.0 && hiHz < 19500.0) hiHz.toFloat() else null,
    )
}

fun compareDbRange(yRange: List<Float>, series: List<FloatArray>): DbRange {
    val lo = yRange.getOrNull(0)
    val hi = yRange.getOrNull(1)
    if (lo != null && hi != null && lo.isFinite() && hi.isFinite() && hi - lo >= MIN_DB_SPAN) return DbRange(lo, hi)
    return niceRange(series)
}

class CompareReadout(val label: String, val argb: Int, val db: Float)

fun CompareChartData.readoutAt(index: Int): List<CompareReadout> =
    series.mapNotNull { s ->
        val v = s.db.getOrNull(index)
        if (v == null || v.isNaN()) null else CompareReadout(cmpShortName(s.label), s.argb, v)
    }
