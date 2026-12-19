package app.squigmatch.android

import app.squigmatch.android.chart.ChartData
import app.squigmatch.android.chart.FREQ_MAX
import app.squigmatch.android.chart.FREQ_MIN

// Pure Kotlin: the engine's curves as the chart wants them.

private fun List<Float?>?.toArray(): FloatArray? = this?.let { list -> FloatArray(list.size) { i -> list[i] ?: Float.NaN } }

/** Engine curves (lists with nulls) -> the chart's arrays (NaN for gaps), with the spread bands and the matched range. */
fun Curves.toChartData(): ChartData? {
    if (freqs.isEmpty() || (src == null && tgt == null)) return null
    val source = spread["source"]
    val target = spread["target"]
    return ChartData(
        freqs = freqs.toFloatArray(), src = src.toArray(), tgt = tgt.toArray(), tgtRaw = tgtRaw.toArray(),
        post = post.toArray(), eq = eq.toArray(), err = err.toArray(),
        filterFreqs = filters.map { it.fc.toFloat() }.toFloatArray(),
        srcLo = source?.lo.toArray(), srcHi = source?.hi.toArray(),
        tgtLo = target?.lo.toArray(), tgtHi = target?.hi.toArray(),
        matchLo = (rangeHz.getOrNull(0)?.toFloat() ?: FREQ_MIN).coerceIn(FREQ_MIN, FREQ_MAX),
        matchHi = (rangeHz.getOrNull(1)?.toFloat() ?: FREQ_MAX).coerceIn(FREQ_MIN, FREQ_MAX),
    )
}

/**
 * [this] with the EQ curve of a fit in progress ([eq] on the same grid, null leaves the chart as it is): the live
 * preview while bands are being added. The filter dots go too, since the old filters no longer match the curve.
 */
fun ChartData.withPreviewEq(eq: List<Float?>?): ChartData {
    val curve = eq.toArray() ?: return this
    if (curve.size != freqs.size) return this
    return copy(eq = curve, filterFreqs = FloatArray(0))
}
