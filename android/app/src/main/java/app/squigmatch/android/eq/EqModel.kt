package app.squigmatch.android.eq

import app.squigmatch.shared.eq.EqLayer
import app.squigmatch.shared.eq.EqLayerBands
import app.squigmatch.shared.eq.EqShapeDeviceLimits
import app.squigmatch.shared.eq.SharedEqBand
import app.squigmatch.shared.eq.SharedEqState
import app.squigmatch.shared.eq.eqBlankState
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

// Pure Kotlin (no Android imports). Mirrors squigmatch/manual_eq.py: the same limits, clipping rules and
// operations, so an edit here means the same thing as on the PC.

const val MAX_BANDS = 12
const val FC_MIN = 20.0
const val FC_MAX = 20_000.0
const val GAIN_LIMIT = 30.0
const val Q_MIN = 0.1
const val Q_MAX = 30.0
const val PREAMP_MIN = -30.0
/** The slider only goes to 0; a file's positive preamp or avoid-clipping on a cut curve may go a little above. */
const val PREAMP_MAX = 12.0

/** Band types: PK peak, LSC low shelf, HSC high shelf. */
val BAND_TYPES = listOf("PK", "LSC", "HSC")

fun shapeName(type: String): String = when (type) {
    "LSC" -> "Low shelf"
    "HSC" -> "High shelf"
    else -> "Peak"
}

/** The band palette (cycles), as ARGB longs: red, orange, yellow, lime, teal, cyan, blue, indigo, violet, pink. */
val BAND_COLOURS: List<Long> = listOf(
    0xFFFF6B6BL, 0xFFFF9F43L, 0xFFFECA57L, 0xFFA3E635L, 0xFF34D399L,
    0xFF22D3EEL, 0xFF60A5FAL, 0xFF818CF8L, 0xFFC084FCL, 0xFFF472B6L,
)

fun bandColour(index: Int): Long = BAND_COLOURS[index % BAND_COLOURS.size]

/** One parametric band. Values are clamped by [clamped] whenever the model changes them. */
data class EqBand(
    val type: String = "PK",
    val fc: Double = 1000.0,
    val gain: Double = 0.0,
    val q: Double = 1.0,
    val enabled: Boolean = true,
) {
    fun clamped(): EqBand = copy(
        type = if (type in BAND_TYPES) type else "PK",
        fc = fc.coerceIn(FC_MIN, FC_MAX),
        gain = gain.coerceIn(-GAIN_LIMIT, GAIN_LIMIT),
        q = q.coerceIn(Q_MIN, Q_MAX),
    )
}

fun EqBand.toShared(): SharedEqBand = SharedEqBand(type, fc, gain, q, enabled)
fun SharedEqBand.toAppBand(): EqBand = EqBand(type, fc, gain, q, enabled)

/** A new EQ, and "Blank": the shared one (five flat bands with Avoid clipping on). */
fun eqBlankEqState(): EqState = eqBlankState().let {
    EqState(it.bands.map { b -> b.toAppBand() }, it.preamp, it.selected, clipBase = it.clipBase)
}

/**
 * The editor's EQ: bands in list order (the number on each band), a preamp, and the selected band
 * (-1 when there are no bands), with the shared shape-and-tone layer on top. Immutable: every operation returns a new state.
 * The layer maths is the shared editor's ([core]).
 */
data class EqState(
    val bands: List<EqBand> = emptyList(),
    val preamp: Double = 0.0,
    val selected: Int = -1,
    /** Set while "Avoid clipping" is on: the preamp may go below it to stop clipping, never above. Null: off. */
    val clipBase: Double? = null,
    /** The shape and tone sliders on top of [bands]. */
    val layer: EqLayer = EqLayer(),
    /** What the chosen device takes; not part of the EQ (not saved). */
    val limits: EqShapeDeviceLimits = EqShapeDeviceLimits(),
) {
    /** This EQ as the shared editor's state; worked out once. */
    val core: SharedEqState by lazy { SharedEqState(bands.map { it.toShared() }, preamp, selected, clipBase, layer, limits) }
    val layerResult: EqLayerBands get() = core.layerResult
    /** What graph, listen, save, copy, export and send use: own bands and layer together. */
    val outputBands: List<EqBand> by lazy { core.outputBands.map { it.toAppBand() } }
    /** The preamp that stops clipping without ever going above the switch's base. */
    fun followingPeak(): EqState = clipBase?.let { copy(preamp = core.safePreamp(it)) } ?: this

    /** Nothing that would be heard: no switched-on band with a gain in what leaves the editor. */
    val soundsFlat: Boolean get() = outputBands.none { it.enabled && it.gain != 0.0 }

    val isFull: Boolean get() = bands.size >= MAX_BANDS
    val enabledCount: Int get() = bands.count { it.enabled }
    fun band(i: Int): EqBand? = bands.getOrNull(i)

    /** The same bands, preamp and layer (ignores the selection): undo and drag use this to tell what changed. */
    fun sameContent(other: EqState): Boolean = bands == other.bands && preamp == other.preamp && layer == other.layer

    fun select(i: Int): EqState = copy(selected = if (i in bands.indices) i else if (bands.isEmpty()) -1 else selected.coerceIn(-1, bands.lastIndex))

    fun setPreamp(value: Double): EqState = copy(preamp = value.coerceIn(PREAMP_MIN, PREAMP_MAX))

    /** Changes band [i] with [change]; the result is clamped. No-op for a bad index. */
    fun edit(i: Int, change: (EqBand) -> EqBand): EqState {
        if (i !in bands.indices) return this
        return copy(bands = bands.mapIndexed { j, b -> if (j == i) change(b).clamped() else b })
    }

    /** Adds a band at [fc] (appended, and selected). Refused (no change) when the EQ is full. */
    fun add(fc: Double, gain: Double = 0.0, type: String = "PK", q: Double = 1.0): EqState {
        if (isFull) return this
        val band = EqBand(type = type, fc = fc, gain = gain, q = q).clamped()
        val next = bands + band
        return copy(bands = next, selected = next.lastIndex)
    }

    /**
     * Adds a band just before the first band with a higher frequency (so a list ordered by frequency stays
     * ordered; the other bands keep their order), and selects it. Mirrors ManualEq.insert_sorted.
     * Refused (no change) when the EQ is full.
     */
    fun insertSorted(fc: Double, gain: Double = 0.0, type: String = "PK", q: Double = 1.0): EqState {
        if (isFull) return this
        val band = EqBand(type = type, fc = fc, gain = gain, q = q).clamped()
        val i = bands.indexOfFirst { it.fc > band.fc }.let { if (it < 0) bands.size else it }
        return copy(bands = bands.toMutableList().apply { add(i, band) }, selected = i)
    }

    fun remove(i: Int): EqState {
        if (i !in bands.indices) return this
        val next = bands.filterIndexed { j, _ -> j != i }
        return copy(bands = next, selected = if (next.isEmpty()) -1 else minOf(i, next.lastIndex))
    }

    /** A copy of band [i] inserted just after it, and selected. Refused when full. */
    fun duplicate(i: Int): EqState {
        if (i !in bands.indices || isFull) return this
        val next = bands.toMutableList().apply { add(i + 1, bands[i]) }
        return copy(bands = next, selected = i + 1)
    }

    fun toggleBypass(i: Int): EqState = edit(i) { it.copy(enabled = !it.enabled) }

    /** Bands in ascending frequency; the selection follows its band. */
    fun sorted(): EqState {
        val order = bands.indices.sortedBy { bands[it].fc }
        val selectedNow = if (selected in bands.indices) order.indexOf(selected) else -1
        return copy(bands = order.map { bands[it] }, selected = selectedNow)
    }

    /** Every gain to 0 dB. */
    fun flattened(): EqState = copy(bands = bands.map { it.copy(gain = 0.0) })
}

// ---- curve, clipping

/**
 * The peak search, same method as dsp.peak_gain_db: a dense grid (DC, then 5000 log-spaced points from 2 Hz to
 * Nyquist) plus each band's centre, then the best 8 candidates refined locally with 129 points each.
 */
private const val PEAK_POINTS = 5000
private const val REFINE_TOP = 8
private const val REFINE_POINTS = 129
private const val NYQUIST = EQ_FS / 2.0

private val PEAK_GRID: DoubleArray = DoubleArray(PEAK_POINTS + 1) { i ->
    if (i == 0) 0.0 else 2.0 * Math.pow(NYQUIST / 2.0, (i - 1) / (PEAK_POINTS - 1.0))
}
private val PEAK_W = DoubleArray(PEAK_GRID.size) { 2.0 * Math.PI * PEAK_GRID[it] / EQ_FS }
private val PEAK_C1 = DoubleArray(PEAK_GRID.size) { kotlin.math.cos(PEAK_W[it]) }
private val PEAK_S1 = DoubleArray(PEAK_GRID.size) { kotlin.math.sin(PEAK_W[it]) }
private val PEAK_C2 = DoubleArray(PEAK_GRID.size) { kotlin.math.cos(2.0 * PEAK_W[it]) }
private val PEAK_S2 = DoubleArray(PEAK_GRID.size) { kotlin.math.sin(2.0 * PEAK_W[it]) }

private fun sumDb(filters: List<BiquadCoefficients>, f: Double): Double {
    var sum = 0.0
    for (c in filters) sum += Biquad.responseDb(c, f)
    return sum
}

/** Highest point of the enabled bands' summed response (dB), from DC to Nyquist, centres included. */
fun curvePeakDb(bands: List<EqBand>): Double {
    val enabled = bands.filter { it.enabled }
    if (enabled.isEmpty()) return 0.0
    val filters = enabled.map { Biquad.coefficients(it) }
    val n = PEAK_GRID.size
    val resp = DoubleArray(n)
    for (i in 0 until n) {
        var sum = 0.0
        for (c in filters) sum += Biquad.responseDbAt(c, PEAK_C1[i], PEAK_S1[i], PEAK_C2[i], PEAK_S2[i])
        resp[i] = sum
    }
    var best = Double.NEGATIVE_INFINITY
    // Candidates to refine: (lower, upper) frequency bounds and the response there; keep the top few.
    val candLo = DoubleArray(REFINE_TOP); val candHi = DoubleArray(REFINE_TOP)
    val candVal = DoubleArray(REFINE_TOP) { Double.NEGATIVE_INFINITY }
    fun offer(value: Double, lo: Double, hi: Double) {
        if (value > best) best = value
        var worst = 0
        for (j in 1 until REFINE_TOP) if (candVal[j] < candVal[worst]) worst = j
        if (value > candVal[worst]) { candVal[worst] = value; candLo[worst] = lo; candHi[worst] = hi }
    }
    for (i in 0 until n) offer(resp[i], PEAK_GRID[maxOf(i - 1, 0)], PEAK_GRID[minOf(i + 1, n - 1)])
    for (band in enabled) {
        val fc = band.fc.coerceIn(1.0, NYQUIST)
        var j = java.util.Arrays.binarySearch(PEAK_GRID, fc)
        if (j < 0) j = -j - 2
        j = j.coerceIn(0, n - 2)
        offer(sumDb(filters, fc), PEAK_GRID[j], PEAK_GRID[j + 1])
    }
    for (k in 0 until REFINE_TOP) {
        if (candVal[k] == Double.NEGATIVE_INFINITY || candHi[k] <= candLo[k]) continue
        for (m in 0 until REFINE_POINTS) {
            val f = candLo[k] + (candHi[k] - candLo[k]) * m / (REFINE_POINTS - 1.0)
            val v = sumDb(filters, f)
            if (v > best) best = v
        }
    }
    return best
}

/** The highest point of what leaves the editor (without the preamp), by the shared rule. */
fun EqState.curvePeak(): Double = core.curvePeak()

/** Highest point of the curve plus the preamp: what the output reaches at the worst frequency. */
fun EqState.peakDb(): Double = curvePeak() + preamp

/** How far the output goes over 0 dB (0 when it does not clip). */
fun EqState.clippingOverDb(): Double = max(0.0, peakDb())

/**
 * Lowers the preamp to minus the curve's highest point, rounded down to 0.1 dB, so the output peaks at or
 * below 0 dB. It never raises the preamp and never leaves it above 0 dB (the shared editor's rule).
 */
fun EqState.avoidClipping(): EqState = setPreamp(core.safePreamp(preamp))

/**
 * The centre (Hz) for a new band: the middle of the widest gap between existing bands on the log axis
 * (1 kHz for an empty EQ).
 */
fun EqState.suggestFrequency(): Double {
    if (bands.isEmpty()) return 1000.0
    val edges = (listOf(FC_MIN) + bands.map { it.fc }.sorted() + listOf(FC_MAX))
    var bestGap = -1.0
    var best = 1000.0
    for (i in 0 until edges.size - 1) {
        val gap = ln(edges[i + 1] / edges[i])
        if (gap > bestGap) {
            bestGap = gap
            best = sqrt(edges[i] * edges[i + 1])
        }
    }
    return best
}

/** The 12 fixed set points "Add band" fills, band 1 to band 12 (Hz). Mirrors manual_eq.SET_POINTS. */
val SET_POINTS: List<Double> = listOf(
    20.0, 32.0, 63.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 12000.0, 16000.0,
)

/** A set point counts as taken when a band sits within this many octaves of it. Mirrors manual_eq.COLLIDE_OCTAVES. */
const val COLLIDE_OCTAVES = 1.0 / 6.0

/** The Q of a flat peak one octave wide: q_for_octaves(1.0) on the PC. */
val Q_ONE_OCTAVE: Double = sqrt(2.0)

/** The lowest set point with no band within [COLLIDE_OCTAVES] of it, or null when every one is taken. */
fun nextSetPoint(fcs: List<Double>): Double? =
    SET_POINTS.firstOrNull { sp -> fcs.all { f -> f <= 0.0 || abs(ln(sp / f) / ln(2.0)) >= COLLIDE_OCTAVES } }
