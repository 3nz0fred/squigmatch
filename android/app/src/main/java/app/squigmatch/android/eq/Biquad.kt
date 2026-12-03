package app.squigmatch.android.eq

import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

// Pure Kotlin (no Android imports): the RBJ biquad magnitude response, ported from squigmatch/dsp.py
// (biquad_coeffs and cascade_db) so the editor's curve matches the PC app at 48 kHz.

/** Sample rate the curves are computed at (dsp.FS_DEFAULT). */
const val EQ_FS = 48_000.0

/** Unnormalised biquad: H(z) = (b0 + b1 z^-1 + b2 z^-2) / (a0 + a1 z^-1 + a2 z^-2). */
class BiquadCoefficients internal constructor(
    val b0: Double, val b1: Double, val b2: Double,
    val a0: Double, val a1: Double, val a2: Double,
)

object Biquad {

    /** RBJ Audio-EQ-Cookbook coefficients for one band (same formulas as dsp.biquad_coeffs). */
    fun coefficients(band: EqBand): BiquadCoefficients {
        val w0 = 2.0 * Math.PI / EQ_FS * band.fc
        val cw = cos(w0)
        val sw = sin(w0)
        val a = 10.0.pow(band.gain / 40.0)
        val alpha = sw / (2.0 * band.q)
        return when (band.type) {
            "LSC" -> {
                val s = 2.0 * sqrt(a) * alpha
                val ap1 = a + 1.0
                val am1 = a - 1.0
                BiquadCoefficients(
                    b0 = a * (ap1 - am1 * cw + s),
                    b1 = 2.0 * a * (am1 - ap1 * cw),
                    b2 = a * (ap1 - am1 * cw - s),
                    a0 = ap1 + am1 * cw + s,
                    a1 = -2.0 * (am1 + ap1 * cw),
                    a2 = ap1 + am1 * cw - s,
                )
            }
            "HSC" -> {
                val s = 2.0 * sqrt(a) * alpha
                val ap1 = a + 1.0
                val am1 = a - 1.0
                BiquadCoefficients(
                    b0 = a * (ap1 + am1 * cw + s),
                    b1 = -2.0 * a * (am1 + ap1 * cw),
                    b2 = a * (ap1 + am1 * cw - s),
                    a0 = ap1 - am1 * cw + s,
                    a1 = 2.0 * (am1 - ap1 * cw),
                    a2 = ap1 - am1 * cw - s,
                )
            }
            else -> BiquadCoefficients( // "PK" (and anything unknown, which the model never produces)
                b0 = 1.0 + alpha * a,
                b1 = -2.0 * cw,
                b2 = 1.0 - alpha * a,
                a0 = 1.0 + alpha / a,
                a1 = -2.0 * cw,
                a2 = 1.0 - alpha / a,
            )
        }
    }

    /** Magnitude in dB of one biquad at [freq] Hz. */
    fun responseDb(c: BiquadCoefficients, freq: Double): Double {
        val w = 2.0 * Math.PI * freq / EQ_FS
        return responseDbAt(c, cos(w), sin(w), cos(2.0 * w), sin(2.0 * w))
    }

    /** As [responseDb] with the trig of w = 2 pi f / fs already worked out (for fixed grids). */
    fun responseDbAt(c: BiquadCoefficients, c1: Double, s1: Double, c2: Double, s2: Double): Double {
        // z^-1 = cos w - j sin w, z^-2 = cos 2w - j sin 2w
        val numRe = c.b0 + c.b1 * c1 + c.b2 * c2
        val numIm = -(c.b1 * s1 + c.b2 * s2)
        val denRe = c.a0 + c.a1 * c1 + c.a2 * c2
        val denIm = -(c.a1 * s1 + c.a2 * s2)
        val num = max(numRe * numRe + numIm * numIm, 1e-300)
        val den = max(denRe * denRe + denIm * denIm, 1e-300)
        return 10.0 * log10(num / den)
    }

    /** Response in dB of one band at each frequency (Hz). Disabled bands still give their own curve. */
    fun bandDb(band: EqBand, freqs: FloatArray): FloatArray {
        val c = coefficients(band)
        return FloatArray(freqs.size) { i -> responseDb(c, freqs[i].toDouble()).toFloat() }
    }

    /** Summed response in dB of the enabled bands at each frequency (Hz). */
    fun curveDb(bands: List<EqBand>, freqs: FloatArray): FloatArray {
        val out = FloatArray(freqs.size)
        for (band in bands) {
            if (!band.enabled) continue
            val c = coefficients(band)
            for (i in freqs.indices) out[i] += responseDb(c, freqs[i].toDouble()).toFloat()
        }
        return out
    }

    /** [points] frequencies, log-spaced from [lo] to [hi] Hz. */
    fun logGrid(points: Int = 256, lo: Float = 20f, hi: Float = 20_000f): FloatArray {
        val ratio = hi / lo
        return FloatArray(points) { i -> lo * ratio.toDouble().pow(i / (points - 1.0)).toFloat() }
    }
}
