package app.squigmatch.shared.eq

import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

// The fast side of the peak searches. |H|^2 of a biquad is a quadratic in phi = sin^2(w/2) (the RBJ cookbook's form, which
// stays exact near 0 Hz), so a fixed grid needs its sines only once and a cascade needs one logarithm, not one per band.

internal fun eqPhi(freq: Double, fs: Double): Double = sin(PI * freq / fs).let { it * it }

/** The cascade as numbers: six per band (numerator, then denominator, as a quadratic in phi). */
internal class EqPowerCurve(bands: List<SharedEqBand>, fs: Double) {
    private val k = DoubleArray(bands.size * 6)

    init {
        bands.forEachIndexed { i, band ->
            val c = SharedBiquad.coefficients(band, fs)
            put(i * 6, c.b0, c.b1, c.b2)
            put(i * 6 + 3, c.a0, c.a1, c.a2)
        }
    }

    private fun put(at: Int, x0: Double, x1: Double, x2: Double) {
        val sum = x0 + x1 + x2
        k[at] = sum * sum
        k[at + 1] = -4.0 * (x0 * x1 + 4.0 * x0 * x2 + x1 * x2)
        k[at + 2] = 16.0 * x0 * x2
    }

    /** The gain at [phi] as a power ratio: `10 * log10` of it is the level in dB. */
    fun power(phi: Double): Double {
        var num = 1.0
        var den = 1.0
        var i = 0
        while (i < k.size) {
            num *= max(k[i] + phi * (k[i + 1] + phi * k[i + 2]), 1e-300)
            den *= max(k[i + 3] + phi * (k[i + 4] + phi * k[i + 5]), 1e-300)
            i += 6
        }
        return num / den
    }
}

/** A fixed grid for one sample rate: its frequencies and their phi. */
internal class EqGrid(val freqs: DoubleArray, val fs: Double) {
    val phi = DoubleArray(freqs.size) { eqPhi(freqs[it], fs) }
}

/** DC, then 600 log-spaced points from 10 Hz (at 48 kHz) to Nyquist. */
private fun peakGrid(fs: Double): EqGrid {
    val log = SharedBiquad.logGrid(600, 10f, (EQ_FS / 2.0).toFloat())
    val stretch = fs / EQ_FS
    return EqGrid(DoubleArray(log.size + 1) { if (it == 0) 0.0 else log[it - 1] * stretch }, fs)
}

private val GRIDS = listOf(44_100.0, 48_000.0, 96_000.0).associateWith { peakGrid(it) }

private const val REFINE_TOP = 8
private const val REFINE_STEPS = 8

/**
 * The highest point of [bands] (all taken as on) in dB: the grid and each centre, then the best few local peaks narrowed
 * down in four passes, each four times finer.
 */
internal fun eqSearchPeakDb(bands: List<SharedEqBand>, fs: Double): Double {
    val grid = GRIDS[fs] ?: peakGrid(fs)
    val curve = EqPowerCurve(bands, fs)
    val centres = DoubleArray(bands.size) { bands[it].fc }.apply { sort() }
    val n = grid.freqs.size + centres.size
    val freqs = DoubleArray(n)
    val resp = DoubleArray(n)
    var g = 0
    var c = 0
    for (i in 0 until n) {
        if (c >= centres.size || (g < grid.freqs.size && grid.freqs[g] <= centres[c])) {
            freqs[i] = grid.freqs[g]
            resp[i] = curve.power(grid.phi[g++])
        } else {
            freqs[i] = centres[c]
            resp[i] = curve.power(eqPhi(centres[c++], fs))
        }
    }
    // the highest local peaks, best first
    val top = IntArray(REFINE_TOP) { -1 }
    for (i in 0 until n) {
        if ((i > 0 && resp[i] <= resp[i - 1]) || (i < n - 1 && resp[i] < resp[i + 1])) continue
        var at = i
        for (j in top.indices) {
            if (top[j] < 0 || resp[at] > resp[top[j]]) {
                val lower = top[j]
                top[j] = at
                if (lower < 0) break
                at = lower
            }
        }
    }
    var best = resp.max()
    for (i in top) {
        if (i < 0) break
        var lo = freqs[max(i - 1, 0)]
        var hi = freqs[min(i + 1, n - 1)]
        repeat(4) {
            val step = (hi - lo) / REFINE_STEPS
            if (step > 0.0) {
                var here = lo
                var high = Double.NEGATIVE_INFINITY
                for (s in 0..REFINE_STEPS) {
                    val f = lo + step * s
                    val v = curve.power(eqPhi(f, fs))
                    if (v > high) { high = v; here = f }
                }
                best = max(best, high)
                lo = max(lo, here - step)
                hi = min(hi, here + step)
            }
        }
    }
    return 10.0 * log10(best)
}

/** The last answer of a costly function, for any thread: one reference holds the key and its value together. */
internal class EqLast<K, V> {
    private class Entry<K, V>(val key: K, val value: V)
    @Volatile private var last: Entry<K, V>? = null

    fun get(key: K, make: () -> V): V {
        last?.let { if (it.key == key) return it.value }
        return make().also { last = Entry(key, it) }
    }
}

/** The cap's grid (the same as eq_shapes.py): DC and 600 points from 10 Hz to 24 kHz, at 48 kHz. */
private val CAP_GRID = EqGrid(DoubleArray(601) { if (it == 0) 0.0 else 10.0 * 2400.0.pow((it - 1) / 599.0) }, EQ_FS)

/** Whether [bands] go above [db] anywhere on the cap's grid or at a centre; stops at the first place that does. */
internal fun eqGoesAbove(bands: List<SharedEqBand>, db: Double): Boolean {
    if (bands.isEmpty()) return false
    val curve = EqPowerCurve(bands, EQ_FS)
    val limit = 10.0.pow(db / 10.0)
    // the two ends first: shelves are at their highest there
    if (curve.power(CAP_GRID.phi.first()) > limit || curve.power(CAP_GRID.phi.last()) > limit) return true
    return CAP_GRID.phi.any { curve.power(it) > limit } || bands.any { curve.power(eqPhi(it.fc, EQ_FS)) > limit }
}
