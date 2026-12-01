package app.squigmatch.android.eq

import kotlin.math.exp
import kotlin.math.floor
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

/**
 * The editor's EQ: bands in list order (the number on each band), a preamp, and the selected band
 * (-1 when there are no bands). Immutable: every operation returns a new state.
 */
data class EqState(
    val bands: List<EqBand> = emptyList(),
    val preamp: Double = 0.0,
    val selected: Int = -1,
) {
    val isFull: Boolean get() = bands.size >= MAX_BANDS
    val enabledCount: Int get() = bands.count { it.enabled }
    fun band(i: Int): EqBand? = bands.getOrNull(i)

    /** The same bands and preamp (ignores the selection): undo and drag use this to tell what changed. */
    fun sameContent(other: EqState): Boolean = bands == other.bands && preamp == other.preamp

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

/** Dense grid for the peak search: DC, then 2 Hz to 24 kHz log-spaced (covers a shelf's full boost). */
private val PEAK_GRID: DoubleArray = run {
    val points = 800
    val lo = 2.0
    val hi = 24_000.0
    val ratio = hi / lo
    DoubleArray(points + 1) { i -> if (i == 0) 0.0 else lo * exp(ln(ratio) * (i - 1) / (points - 1)) }
}

/** Highest point of the enabled bands' summed response (dB), from DC to 24 kHz, centres included. */
fun curvePeakDb(bands: List<EqBand>): Double {
    val enabled = bands.filter { it.enabled }
    if (enabled.isEmpty()) return 0.0
    val filters = enabled.map { Biquad.coefficients(it) }
    val freqs = PEAK_GRID + enabled.map { it.fc }.toDoubleArray()
    var best = Double.NEGATIVE_INFINITY
    for (f in freqs) {
        var sum = 0.0
        for (c in filters) sum += Biquad.responseDb(c, f)
        if (sum > best) best = sum
    }
    return best
}

/** The highest point of the EQ curve (without the preamp). */
fun EqState.curvePeak(): Double = curvePeakDb(bands)

/** Highest point of the curve plus the preamp: what the output reaches at the worst frequency. */
fun EqState.peakDb(): Double = curvePeak() + preamp

/** How far the output goes over 0 dB (0 when it does not clip). */
fun EqState.clippingOverDb(): Double = max(0.0, peakDb())

/**
 * Sets the preamp to minus the curve's highest point, rounded down to 0.1 dB, so the output peaks at or
 * below 0 dB.
 */
fun EqState.avoidClipping(): EqState {
    val target = floor(-curvePeak() * 10.0) / 10.0
    return setPreamp(target)
}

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
