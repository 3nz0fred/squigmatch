package app.squigmatch.android.audio

import app.squigmatch.android.eq.EqBand
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Golden values come from running the PC code with `py -3.10` from the repo root (numpy + scipy):
 *   F = [PEQFilter("PK",100,4,1.2), PEQFilter("PK",1000,-3,2.0), PEQFilter("HSC",8000,5,0.7), PEQFilter("LSC",60,6,0.7)]
 *   dsp.filters_to_sos(F); dsp.K_WEIGHT_POWER; eq = dsp.cascade_db(F); dsp.loudness_gain_db(eq)  (pink noise)
 *   buf = audio.generate_source("sine_sweep", 48000); f, psd = scipy.signal.welch(buf.astype(float64), fs=48000,
 *   nperseg=32768, axis=0); bp = dsp.grid_band_power(f, psd.sum(axis=1)); dsp.loudness_gain_db(eq, bp)
 */
class AbDspTest {
    private val bands = listOf(
        EqBand("PK", 100.0, 4.0, 1.2), EqBand("PK", 1000.0, -3.0, 2.0),
        EqBand("HSC", 8000.0, 5.0, 0.7), EqBand("LSC", 60.0, 6.0, 0.7),
    )

    @Test
    fun sosMatchesFiltersToSos() {
        val golden = arrayOf(
            doubleArrayOf(1.0025229819208494, -1.9912022399208094, 0.9888498637427046, 1.0, -1.9912022399208094, 0.991372845663554),
            doubleArrayOf(0.9890962355225023, -1.9088590758141457, 0.9362343100099104, 1.0, -1.9088590758141457, 0.9253305455324127),
            doubleArrayOf(1.457222246283704, -1.112888739679532, 0.39745279071422057, 1.0, -0.46349872472264286, 0.20528502204103524),
            doubleArrayOf(1.001948921355916, -1.9905388803968203, 0.9886766820537686, 1.0, -1.990560509669798, 0.9906039741367073),
        )
        val sos = AbDsp.toSos(bands)
        assertEquals(24, sos.size)
        for (r in golden.indices) for (c in 0 until 6) assertEquals(golden[r][c], sos[r * 6 + c], 1e-12, "row $r col $c")
    }

    @Test
    fun noBandsIsIdentity() {
        assertEquals(listOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0), AbDsp.toSos(emptyList()).toList())
        assertEquals(6, AbDsp.toSos(bands.map { it.copy(enabled = false) }).size)
    }

    @Test
    fun kWeightingAndCascadeMatchPython() {
        val idx = intArrayOf(0, 100, 250, 499)
        val k = doubleArrayOf(0.04703955674965098, 0.6701666869705134, 1.032790119285908, 2.536947140200662)
        val eq = doubleArrayOf(6.0284103525448725, 4.585621442928759, -0.5972008211944404, 4.994281684667831)
        val cascade = AbDsp.cascadeDb(bands)
        for (j in idx.indices) {
            assertEquals(k[j], AbDsp.kWeightPower[idx[j]], 1e-9, "K power ${idx[j]}")
            assertEquals(eq[j], cascade[idx[j]], 1e-9, "cascade ${idx[j]}")
        }
    }

    @Test
    fun loudnessGainPinkMatchesPython() {
        assertEquals(2.096555735725215, AbDsp.loudnessGainDb(AbDsp.cascadeDb(bands)), 1e-9)
    }

    @Test
    fun sweepSignalAndLoudnessGainMatchPython() {
        val sweep = AbDsp.generate(AbDsp.Signal.SWEEP)
        assertEquals(480000 * 2, sweep.size)
        assertEquals(0.16923154890537262, sweep[2 * 1000].toDouble(), 1e-6)
        assertEquals(0.30012643337249756, sweep[2 * 123456].toDouble(), 1e-6)
        assertEquals(-0.34435564279556274, sweep[2 * 400000].toDouble(), 1e-6)
        val n = sweep.size / 2
        val bp = AbDsp.signalBandPower(listOf(FloatArray(n) { sweep[2 * it] }, FloatArray(n) { sweep[2 * it + 1] }))
        assertEquals(0.12248149768326375, bp.sum(), 1e-6)
        assertEquals(4.808447961453405e-06, bp[0], 1e-9)
        assertEquals(0.0003139342061009402, bp[100], 1e-7)
        assertEquals(0.00021956204675281643, bp[250], 1e-7)
        assertEquals(1.8635861390161805, AbDsp.loudnessGainDb(AbDsp.cascadeDb(bands), bp), 0.005)
    }

    @Test
    fun generatedSignalsAreSaneAndBounded() {
        for (s in AbDsp.Signal.entries) {
            val x = AbDsp.generate(s, seconds = 2.0)
            assertTrue(x.size >= 2 * 96_000, "${s.label} length")
            val peak = x.maxOf { abs(it) }
            assertTrue(peak in 0.1f..0.9f, "${s.label} peak $peak")
        }
    }

    // ---- resampler

    private fun sine(freq: Double, rate: Int, seconds: Double) =
        FloatArray((rate * seconds).toInt() * 2) { sin(2 * PI * freq * (it / 2) / rate).toFloat() }

    @Test
    fun resampleSameRateIsIdentity() {
        val x = sine(1000.0, 48000, 0.1)
        assertTrue(AbDsp.resample(x, 48000, 48000) === x)
    }

    @Test
    fun resampleUp441To48KeepsTheTone() {
        val y = AbDsp.resample(sine(1000.0, 44100, 0.5), 44100, 48000)
        assertEquals(24000 * 2, y.size)
        var err = 0.0
        for (n in 2000 until 22000) err = maxOf(err, abs(y[2 * n] - sin(2 * PI * 1000.0 * n / 48000)))
        assertTrue(err < 1e-3, "max error $err")
    }

    @Test
    fun resampleDown96To48KeepsToneAndRemovesAlias() {
        val y = AbDsp.resample(sine(1000.0, 96000, 0.5), 96000, 48000)
        assertEquals(24000 * 2, y.size)
        var err = 0.0
        for (n in 2000 until 22000) err = maxOf(err, abs(y[2 * n] - sin(2 * PI * 1000.0 * n / 48000)))
        assertTrue(err < 1e-3, "max error $err")
        // 40 kHz is above the output Nyquist: it must be filtered out, not folded down to 8 kHz
        val z = AbDsp.resample(sine(40000.0, 96000, 0.5), 96000, 48000)
        var rms = 0.0
        for (n in 2000 until 22000) rms += z[2 * n] * z[2 * n]
        assertTrue(sqrt(rms / 20000) < 0.01, "alias rms ${sqrt(rms / 20000)}")
    }

    @Test
    fun fftOfSineLandsInOneBin() {
        val n = 1024
        val re = DoubleArray(n) { sin(2 * PI * 64 * it / n) }
        val im = DoubleArray(n)
        AbDsp.fft(re, im)
        assertEquals(n / 2.0, sqrt(re[64] * re[64] + im[64] * im[64]), 1e-6)
        assertEquals(0.0, sqrt(re[10] * re[10] + im[10] * im[10]), 1e-6)
    }
}
