package app.squigmatch.shared.chart

import app.squigmatch.shared.compare.CmpRender
import app.squigmatch.shared.compare.CmpState
import app.squigmatch.shared.compare.SimilarResult
import app.squigmatch.shared.compare.cmpColourForSurface
import app.squigmatch.shared.compare.cmpCurveFor
import app.squigmatch.shared.compare.cmpSimilarColours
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
    /** Used where [eqLabel] does not fit whole. */
    val eqLabelShort: String? = null,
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

/**
 * The graph while Find similar results are shown: the comparison as [render] draws it (so Level, Smooth, L/R/Avg,
 * Baseline and offsets all still work) with the ticked matches laid over it, and under it the EQ into each match.
 *
 * A match only comes as an average curve, so it is drawn relative to the base: its smoothed difference from the base,
 * added to the base as drawn, level-matched the way [norm] asks. With one side (L or R) and no baseline the match's own
 * average is drawn, levelled onto the base.
 */
fun SimilarResult.toSimilarChartData(
    shownSlots: Map<Int, Int>,
    baseArgb: Int,
    dark: Boolean,
    render: CmpRender? = null,
    state: CmpState? = null,
    baseId: String? = null,
    surfaceArgb: Int = if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt(),
): CompareChartData {
    val grid = freqs.toFloatArray()
    val colours = cmpSimilarColours(this, shownSlots, state, dark)
    fun argbOf(id: Int) = cmpColourForSurface(cmpParseHexColour(colours[id].orEmpty()) ?: baseArgb, surfaceArgb)

    val renderFreqs = render?.freqs?.toFloatArray() ?: FloatArray(0)
    fun onGrid(db: List<Float?>): FloatArray {
        val values = FloatArray(renderFreqs.size) { db.getOrNull(it) ?: Float.NaN }
        return FloatArray(grid.size) { interpolateLog(renderFreqs, values, grid[it]) }
    }
    val curves = render?.let { cmpVisibleSeries(it) }.orEmpty().map { s ->
        CompareSeries(
            id = s.id, label = s.label, db = onGrid(s.db),
            argb = cmpColourForSurface(cmpParseHexColour(s.colour) ?: 0xFF808080.toInt(), surfaceArgb),
            dashed = s.dashed, strokeWidth = if (s.id == baseId) 2.8f else 2f,
        )
    }
    val drawnBase = render?.series?.firstOrNull { it.id == baseId }
    val smoothing = state?.smoothingOct ?: 0.0
    val ownBase = smoothOct(grid, base.curve.toFloatArray(), smoothing)
    val baseLevels = drawnBase?.let { onGrid(it.db) }?.let { db -> FloatArray(db.size) { db[it] - drawnBase.offsetDb.toFloat() } }
        ?: ownBase
    val extra = if (drawnBase == null) {
        listOf(CompareSeries("base", base.model, ownBase, baseArgb, strokeWidth = 2.8f))
    } else emptyList()

    val norm = state?.norm
    /** The level a curve is matched at: what Level makes equal between curves. Phon keeps the engine's match. */
    fun level(db: FloatArray): Float {
        if (norm?.mode == "phon") return 0f
        if (norm?.mode == "hz") return interpolateLog(grid, db, norm.hz.toFloat()).let { if (it.isFinite()) it else 0f }
        var sum = 0f
        var n = 0
        for (i in grid.indices) if (grid[i] in 300f..3000f && db.getOrNull(i)?.isFinite() == true) { sum += db[i]; n++ }
        return if (n == 0) 0f else sum / n
    }

    val picked = similar.filter { it.id in shownSlots }
    val oneSide = state != null && state.channel != "avg" && render?.baselineId == null
    val matchSeries = picked.filter { cmpCurveFor(state, it) == null }.map { r ->
        val own = smoothOct(grid, r.curve.toFloatArray(), smoothing)
        val db = if (oneSide) {
            val shift = level(baseLevels) - level(own)
            FloatArray(grid.size) { (own.getOrNull(it) ?: Float.NaN) + shift }
        } else {
            val diff = FloatArray(grid.size) { (own.getOrNull(it) ?: Float.NaN) - (ownBase.getOrNull(it) ?: Float.NaN) }
            val shift = level(diff)
            FloatArray(grid.size) { baseLevels[it] + diff[it] - shift }
        }
        CompareSeries("sim-${r.id}", r.model, db, argbOf(r.id), strokeWidth = 1.7f)
    }
    val eqSeries = picked.filter { it.eq.size == grid.size }.map { r ->
        CompareSeries("eq-${r.id}", r.model, r.eq.toFloatArray(), argbOf(r.id), strokeWidth = 1.7f)
    }
    val eqMaxAbs = eqSeries.flatMap { it.db.asList() }.filter { it.isFinite() }.maxOfOrNull { kotlin.math.abs(it) } ?: 6f
    val eqHalf = kotlin.math.max(6f, kotlin.math.ceil(eqMaxAbs / 2f + 0.5f) * 2f)
    // the base is drawn last, over the matches
    val all = matchSeries + curves.sortedBy { it.id == baseId } + extra
    val baselineName = render?.baselineId?.let { id -> render.series.firstOrNull { it.id == id }?.label }
    return CompareChartData(
        freqs = grid,
        series = all,
        range = niceRange(all.map { it.db }),
        centre = render?.yCenter ?: 0f,
        baselineName = baselineName?.let { cmpShortName(it, 18) },
        eqSeries = eqSeries,
        eqRange = DbRange(-eqHalf, eqHalf),
        eqLabel = "EQ that turns your ${base.model} into each one",
        eqLabelShort = "EQ into each match",
        notRankedFromHz = if (loHz <= 25.0 && hiHz < 19500.0) hiHz.toFloat() else null,
    )
}

/** [db] on [freqs] read at [hz], straight between neighbours on a log axis; the end values beyond them. */
internal fun interpolateLog(freqs: FloatArray, db: FloatArray, hz: Float): Float {
    if (freqs.isEmpty() || db.size < freqs.size) return Float.NaN
    var i = freqs.binarySearch(hz)
    if (i >= 0) return db[i]
    i = -i - 1
    if (i == 0) return db[0]
    if (i >= freqs.size) return db[freqs.size - 1]
    val f = kotlin.math.ln(hz / freqs[i - 1]) / kotlin.math.ln(freqs[i] / freqs[i - 1])
    return db[i - 1] + (db[i] - db[i - 1]) * f
}

/** Gaussian smoothing on a log axis whose full width at half height is [widthOct] octaves (the engine's `smooth_octave`). */
internal fun smoothOct(freqs: FloatArray, db: FloatArray, widthOct: Double): FloatArray {
    if (widthOct <= 0.0 || freqs.size < 2 || db.size != freqs.size) return db
    val sigma = widthOct / 2.3548
    val oct = DoubleArray(freqs.size) { kotlin.math.ln(freqs[it].toDouble()) / kotlin.math.ln(2.0) }
    return FloatArray(db.size) { i ->
        var sum = 0.0
        var weight = 0.0
        for (j in db.indices) {
            val x = (oct[j] - oct[i]) / sigma
            if (kotlin.math.abs(x) <= 4.0 && db[j].isFinite()) {
                val w = kotlin.math.exp(-0.5 * x * x)
                sum += w * db[j]
                weight += w
            }
        }
        if (weight == 0.0 || !db[i].isFinite()) db[i] else (sum / weight).toFloat()
    }
}

fun compareDbRange(yRange: List<Float>, series: List<FloatArray>): DbRange {
    val lo = yRange.getOrNull(0)
    val hi = yRange.getOrNull(1)
    if (lo != null && hi != null && lo.isFinite() && hi.isFinite() && hi - lo >= MIN_DB_SPAN) return DbRange(lo, hi)
    return niceRange(series)
}

class CompareReadout(val label: String, val argb: Int, val db: Float)

fun CompareChartData.readoutAt(index: Int): List<CompareReadout> = buildList {
    fun addLevel(s: CompareSeries, prefix: String) {
        val v = s.db.getOrNull(index)?.takeIf { it.isFinite() } ?: return
        add(CompareReadout(prefix + cmpShortName(s.label), s.argb, v))
    }
    series.forEach { addLevel(it, "") }
    eqSeries.forEach { addLevel(it, "EQ · ") }
}
