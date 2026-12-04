package app.squigmatch.android.chart

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

// Pure Kotlin (no Android imports) so the geometry can be unit-tested on the JVM.
// Mirrors squigmatch/ui/graph.py and squigmatch_mobile/plot.py.

/** Lower edge of the frequency axis, in Hz. */
const val FREQ_MIN = 20f

/** Upper edge of the frequency axis, in Hz. */
const val FREQ_MAX = 20_000f

private val LOG_MIN = log10(FREQ_MIN)
private val LOG_MAX = log10(FREQ_MAX)
private val LN2 = ln(2f)

private const val FINITE_EPSILON = 1e-3f
private const val RANGE_SLACK = 1.02f      // a match range this close to the axis ends is treated as the whole axis
private const val RANGE_FALLBACK = 15f
private const val SMALL_TICK_STEP = 5
private const val MEDIUM_TICK_STEP = 10
private const val LARGE_TICK_STEP = 20
private const val SMALL_SPAN_LIMIT = 45f
private const val MEDIUM_SPAN_LIMIT = 90f

/** Frequencies (Hz) that get a vertical grid line and a label under the chart. */
val X_TICKS: List<Pair<Float, String>> = listOf(
    20f to "20", 50f to "50", 100f to "100", 200f to "200", 500f to "500", 1000f to "1k",
    2000f to "2k", 5000f to "5k", 10_000f to "10k", 20_000f to "20k",
)

/** A named band of the audible range, with its edges in Hz. */
data class SoundRegion(val name: String, val lo: Float, val hi: Float)

/** The sound regions along the top of the response chart, lowest first (as in the PC app). */
val SOUND_REGIONS: List<SoundRegion> = listOf(
    SoundRegion("Sub-bass", 20f, 60f),
    SoundRegion("Bass", 60f, 250f),
    SoundRegion("Low mids", 250f, 500f),
    SoundRegion("Mids", 500f, 2_000f),
    SoundRegion("Presence", 2_000f, 4_000f),
    SoundRegion("Treble", 4_000f, 10_000f),
    SoundRegion("Air", 10_000f, 20_000f),
)

/** Keys used to hide/show curves. */
object SeriesKey {
    const val TARGET = "tgt"
    const val SOURCE = "src"
    const val POST = "post"
    const val EQ = "eq"
    const val ERROR = "err"

    /** The reviewers' spread band (not a curve: it has no readout). */
    const val SPREAD = "spread"
}

/** A curve the chart knows about: its [key] (see [SeriesKey]) and legend [label]. */
data class ChartSeries(val key: String, val label: String)

/** The curves in legend / readout order. */
val CHART_SERIES: List<ChartSeries> = listOf(
    ChartSeries(SeriesKey.TARGET, "Target"),
    ChartSeries(SeriesKey.SOURCE, "Source"),
    ChartSeries(SeriesKey.POST, "Source + EQ"),
    ChartSeries(SeriesKey.EQ, "EQ"),
    ChartSeries(SeriesKey.ERROR, "Error"),
)

/**
 * All curves on one frequency grid [freqs] (Hz, ascending). Every other array has the same length as
 * [freqs] (in dB) or is null when that curve does not exist. [filterFreqs] are the EQ filters' centre
 * frequencies, drawn as dots on the EQ curve. [srcLo]/[srcHi] and [tgtLo]/[tgtHi] are the edges of the reviewers'
 * spread of a stacked side (null for a single measurement); [matchLo]..[matchHi] is the range the fit matches,
 * and the chart dims what lies outside it.
 */
data class ChartData(
    val freqs: FloatArray,
    val src: FloatArray?,
    val tgt: FloatArray?,
    val tgtRaw: FloatArray?,
    val post: FloatArray?,
    val eq: FloatArray?,
    val err: FloatArray?,
    val filterFreqs: FloatArray,
    val srcLo: FloatArray? = null,
    val srcHi: FloatArray? = null,
    val tgtLo: FloatArray? = null,
    val tgtHi: FloatArray? = null,
    val matchLo: Float = FREQ_MIN,
    val matchHi: Float = FREQ_MAX,
) {
    /** True when a stacked side has a spread band to draw. */
    val hasSpread: Boolean get() = (srcLo != null && srcHi != null) || (tgtLo != null && tgtHi != null)

    /** True when the fit's range is narrower than the whole axis, so the rest is dimmed. */
    val hasDimmedRange: Boolean get() = matchLo > FREQ_MIN * RANGE_SLACK || matchHi < FREQ_MAX / RANGE_SLACK

    /** The curve for a [SeriesKey], or null when absent. */
    fun curve(key: String): FloatArray? = when (key) {
        SeriesKey.TARGET -> tgt
        SeriesKey.SOURCE -> src
        SeriesKey.POST -> post
        SeriesKey.EQ -> eq
        SeriesKey.ERROR -> err
        else -> null
    }

    /** True when the EQ & error chart should be shown. */
    val hasLowerChart: Boolean get() = eq != null || err != null

    /** True when the target before preferences differs from the target, so it is worth drawing. */
    val hasTargetPreferences: Boolean
        get() = tgt != null && tgtRaw != null &&
            (tgt.size != tgtRaw.size || tgt.indices.any { abs(tgt[it] - tgtRaw[it]) > FINITE_EPSILON })

    /** A copy without the curves whose key is in [hidden] (hiding the target also hides its raw form). */
    fun without(hidden: Set<String>): ChartData = if (hidden.isEmpty()) this else copy(
        src = src.takeUnless { SeriesKey.SOURCE in hidden },
        tgt = tgt.takeUnless { SeriesKey.TARGET in hidden },
        tgtRaw = tgtRaw.takeUnless { SeriesKey.TARGET in hidden },
        post = post.takeUnless { SeriesKey.POST in hidden },
        eq = eq.takeUnless { SeriesKey.EQ in hidden },
        err = err.takeUnless { SeriesKey.ERROR in hidden },
        srcLo = srcLo.takeUnless { SeriesKey.SPREAD in hidden }, srcHi = srcHi.takeUnless { SeriesKey.SPREAD in hidden },
        tgtLo = tgtLo.takeUnless { SeriesKey.SPREAD in hidden }, tgtHi = tgtHi.takeUnless { SeriesKey.SPREAD in hidden },
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ChartData) return false
        return freqs.contentEquals(other.freqs) && src.sameAs(other.src) && tgt.sameAs(other.tgt) &&
            tgtRaw.sameAs(other.tgtRaw) && post.sameAs(other.post) && eq.sameAs(other.eq) &&
            err.sameAs(other.err) && filterFreqs.contentEquals(other.filterFreqs) && srcLo.sameAs(other.srcLo) &&
            srcHi.sameAs(other.srcHi) && tgtLo.sameAs(other.tgtLo) && tgtHi.sameAs(other.tgtHi) &&
            matchLo == other.matchLo && matchHi == other.matchHi
    }

    override fun hashCode(): Int {
        var h = freqs.contentHashCode()
        for (a in listOf(src, tgt, tgtRaw, post, eq, err, srcLo, srcHi, tgtLo, tgtHi)) h = 31 * h + (a?.contentHashCode() ?: 0)
        return 31 * h + filterFreqs.contentHashCode()
    }
}

private fun FloatArray?.sameAs(other: FloatArray?): Boolean =
    if (this == null || other == null) this == null && other == null else contentEquals(other)

// ---- animation helper

/**
 * Blends two chart states: [t] = 0 gives [from], 1 gives [to]. Arrays interpolate only when both exist
 * with equal sizes; otherwise the target state's array is used as is.
 */
fun lerpChartData(from: ChartData?, to: ChartData?, t: Float): ChartData? {
    if (to == null || from == null || t >= 1f) return to
    if (t <= 0f) return from.takeIf { it.freqs.size == to.freqs.size } ?: to
    if (from.freqs.size != to.freqs.size) return to
    return to.copy(
        src = lerpArray(from.src, to.src, t),
        tgt = lerpArray(from.tgt, to.tgt, t),
        tgtRaw = lerpArray(from.tgtRaw, to.tgtRaw, t),
        post = lerpArray(from.post, to.post, t),
        eq = lerpArray(from.eq, to.eq, t),
        err = lerpArray(from.err, to.err, t),
        srcLo = lerpArray(from.srcLo, to.srcLo, t), srcHi = lerpArray(from.srcHi, to.srcHi, t),
        tgtLo = lerpArray(from.tgtLo, to.tgtLo, t), tgtHi = lerpArray(from.tgtHi, to.tgtHi, t),
    )
}

private fun lerpArray(a: FloatArray?, b: FloatArray?, t: Float): FloatArray? {
    if (a == null || b == null || a.size != b.size) return b
    return FloatArray(b.size) { a[it] + (b[it] - a[it]) * t }
}

// ---- axes

/** A y range in dB. */
data class DbRange(val lo: Float, val hi: Float) {
    val span: Float get() = hi - lo
}

/** Position of [freq] along the log axis, 0 at [FREQ_MIN] and 1 at [FREQ_MAX]. */
fun logFraction(freq: Float): Float =
    (log10(freq.coerceIn(FREQ_MIN, FREQ_MAX)) - LOG_MIN) / (LOG_MAX - LOG_MIN)

/** Inverse of [logFraction]. */
fun freqAtFraction(fraction: Float): Float =
    10f.pow(LOG_MIN + fraction.coerceIn(0f, 1f) * (LOG_MAX - LOG_MIN))

/**
 * A y range that holds every array (plus [pad] dB), on a multiple of [step], at least [minSpan] tall.
 * Non-finite values are ignored; with no data it falls back to +/-15 dB.
 */
fun niceRange(arrays: List<FloatArray?>, pad: Float = 3f, step: Float = 5f, minSpan: Float = 30f): DbRange {
    val bounds = finiteBounds(arrays) ?: return DbRange(-RANGE_FALLBACK, RANGE_FALLBACK)
    var lo = bounds.first - pad
    var hi = bounds.second + pad
    if (hi - lo < minSpan) {
        val mid = (hi + lo) / 2
        lo = mid - minSpan / 2
        hi = mid + minSpan / 2
    }
    return DbRange(floor(lo / step) * step, ceil(hi / step) * step)
}

/** Smallest and largest dB span the response chart's zoom allows (the PC app's 1 to 200 dB). */
const val MIN_DB_SPAN = 1f
const val MAX_DB_SPAN = 200f

/** [range] zoomed in by [factor] (above 1 zooms in) about its middle; the span stays within 1..200 dB. */
fun zoomRange(range: DbRange, factor: Float): DbRange {
    if (factor == 1f || !factor.isFinite() || factor <= 0f) return range
    val mid = (range.lo + range.hi) / 2
    val half = (range.span / factor).coerceIn(MIN_DB_SPAN, MAX_DB_SPAN) / 2
    return DbRange(mid - half, mid + half)
}

/** +/-limit around 0 dB holding every array, on a multiple of [step], at least [minLim]. */
fun symmetricRange(arrays: List<FloatArray?>, step: Float = 3f, minLim: Float = 6f): DbRange {
    val peak = finiteBounds(arrays)?.let { max(abs(it.first), abs(it.second)) } ?: 0f
    val limit = max(minLim, ceil((peak + 1f) / step) * step)
    return DbRange(-limit, limit)
}

private fun finiteBounds(arrays: List<FloatArray?>): Pair<Float, Float>? {
    var lo = Float.POSITIVE_INFINITY
    var hi = Float.NEGATIVE_INFINITY
    for (array in arrays) {
        if (array == null) continue
        for (v in array) {
            if (!v.isFinite()) continue
            lo = min(lo, v)
            hi = max(hi, v)
        }
    }
    return if (lo <= hi) lo to hi else null
}

/** Y ticks for the big response chart: every 5, 10 or 20 dB depending on the span. */
fun yTicks(range: DbRange): List<Float> {
    val step = when {
        range.span <= SMALL_SPAN_LIMIT -> SMALL_TICK_STEP
        range.span <= MEDIUM_SPAN_LIMIT -> MEDIUM_TICK_STEP
        else -> LARGE_TICK_STEP
    }
    val first = ceil(range.lo / step).toInt() * step
    return generateSequence(first) { it + step }.takeWhile { it <= range.hi }.map { it.toFloat() }.toList()
}

/** Y ticks for the short EQ & error chart: just -N, 0 and +N so labels never crowd. */
fun compactTicks(range: DbRange): List<Float> = listOf(range.lo, 0f, range.hi)

/** A y tick label: "0", "+5" or "-5" (with a real minus sign). */
fun formatTick(db: Float): String = when {
    db == 0f -> "0"
    db > 0f -> "+${db.toInt()}"
    else -> "−${(-db).toInt()}"
}

// ---- lookup

/** Index in ascending [freqs] whose frequency is closest to [freq] on the log axis. */
fun nearestIndex(freqs: FloatArray, freq: Float): Int {
    if (freqs.isEmpty()) return 0
    val i = lowerBound(freqs, freq)
    if (i <= 0) return 0
    if (i >= freqs.size) return freqs.size - 1
    val below = ln(freq / freqs[i - 1])
    val above = ln(freqs[i] / freq)
    return if (below <= above) i - 1 else i
}

/** The value of [values] at [freq], interpolated linearly on log2 frequency and clamped at the ends. */
fun interpolateLog2(freqs: FloatArray, values: FloatArray, freq: Float): Float {
    val n = min(freqs.size, values.size)
    if (n == 0) return Float.NaN
    val i = lowerBound(freqs, freq, n)
    if (i <= 0) return values[0]
    if (i >= n) return values[n - 1]
    val t = (ln(freq / freqs[i - 1]) / LN2) / (ln(freqs[i] / freqs[i - 1]) / LN2)
    return values[i - 1] + (values[i] - values[i - 1]) * t
}

/** First index in the ascending [freqs] whose value is >= [freq] (or [n] when none is). */
private fun lowerBound(freqs: FloatArray, freq: Float, n: Int = freqs.size): Int {
    var lo = 0
    var hi = n
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (freqs[mid] < freq) lo = mid + 1 else hi = mid
    }
    return lo
}

/**
 * Pixel geometry of one chart: it occupies [offsetY] until [offsetY] + [height] of a canvas [width] wide,
 * with the given margins, and maps Hz and dB to pixels. Frequencies map across the visible [window]
 * (the whole axis unless the chart is zoomed); points outside it fall beyond the plot edges.
 */
class PlotFrame(
    val width: Float,
    val height: Float,
    val offsetY: Float,
    val left: Float,
    val right: Float,
    val top: Float,
    val bottom: Float,
    val range: DbRange,
    val window: FreqWindow = FreqWindow.FULL,
) {
    val plotLeft: Float get() = left
    val plotRight: Float get() = width - right
    val plotTop: Float get() = offsetY + top
    val plotBottom: Float get() = offsetY + height - bottom
    val plotWidth: Float get() = max(plotRight - plotLeft, 1f)
    val plotHeight: Float get() = max(plotBottom - plotTop, 1f)

    /** Pixel x of [freq] Hz. */
    fun x(freq: Float): Float = plotLeft + plotWidth * window.fraction(freq)

    /** The frequency under pixel [x] (may be outside the window when [x] is beyond the plot). */
    fun freqAt(x: Float): Float = window.freqAt((x - plotLeft) / plotWidth)

    /** Pixel y of [db]. */
    fun y(db: Float): Float = plotTop + plotHeight * (range.hi - db) / range.span
}

// ---- sample data (previews and tests)

/** A synthetic response with a few EQ filters, for previews. */
internal fun sampleChartData(points: Int = 200, withEq: Boolean = true): ChartData {
    val ratio = FREQ_MAX / FREQ_MIN
    val freqs = FloatArray(points) { FREQ_MIN * ratio.pow(it / (points - 1f)) }
    val filters = floatArrayOf(60f, 250f, 1000f, 3500f, 9000f)
    val gains = floatArrayOf(4f, -3f, 2f, -5f, 3f)
    val src = FloatArray(points) { 70f + 6f * exp(-ln(freqs[it] / 80f).pow(2) / 2f) + 3f * sin(ln(freqs[it]) * 3f) }
    val tgt = FloatArray(points) { 70f + 5f * exp(-ln(freqs[it] / 60f).pow(2) / 1.5f) - 2f * logFraction(freqs[it]) }
    val tgtRaw = FloatArray(points) { tgt[it] + 1.5f * logFraction(freqs[it]) }
    val eq = FloatArray(points) { i ->
        filters.indices.sumOf { k -> (gains[k] * exp(-ln(freqs[i] / filters[k]).pow(2) / 0.5f)).toDouble() }.toFloat()
    }
    val post = FloatArray(points) { src[it] + eq[it] }
    val err = FloatArray(points) { post[it] - tgt[it] }
    return ChartData(
        freqs = freqs, src = src, tgt = tgt, tgtRaw = tgtRaw,
        post = post.takeIf { withEq }, eq = eq.takeIf { withEq }, err = err.takeIf { withEq },
        filterFreqs = if (withEq) filters else FloatArray(0),
    )
}
