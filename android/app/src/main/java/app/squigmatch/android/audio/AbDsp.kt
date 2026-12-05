package app.squigmatch.android.audio

import app.squigmatch.android.eq.Biquad
import app.squigmatch.android.eq.EqBand
import app.squigmatch.android.eq.EQ_FS
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

// Pure Kotlin (no Android imports). The maths of the A/B player, ported from squigmatch/dsp.py
// (filters_to_sos, K_WEIGHT_*, loudness_gain_db, grid_band_power) and squigmatch/audio.py (band_power).

/** Playback sample rate (audio.AudioEngine.fs). */
const val AB_FS = 48_000

/** The analysis grid dsp.FREQ_GRID: 500 points, log-spaced 20 Hz .. 20 kHz. */
const val GRID_POINTS = 500

object AbDsp {

    val freqGrid: DoubleArray = DoubleArray(GRID_POINTS) { i -> 20.0 * (20_000.0 / 20.0).pow(i / (GRID_POINTS - 1.0)) }
    private val log2Grid = DoubleArray(GRID_POINTS) { i -> kotlin.math.ln(freqGrid[i]) / kotlin.math.ln(2.0) }
    private val gridOctStep = log2Grid[1] - log2Grid[0]

    /** ITU-R BS.1770 K-weighting at 48 kHz (dsp.K_WEIGHT_SOS_48K), rows of b0 b1 b2 a0 a1 a2. */
    private val kWeightSos = arrayOf(
        doubleArrayOf(1.53512485958697, -2.69169618940638, 1.19839281085285, 1.0, -1.69065929318241, 0.73248077421585),
        doubleArrayOf(1.0, -2.0, 1.0, 1.0, -1.99004745483398, 0.99007225036621),
    )

    /** |K-weighting|^2 on the grid (dsp.K_WEIGHT_POWER). */
    val kWeightPower: DoubleArray = DoubleArray(GRID_POINTS) { i ->
        val w = 2.0 * PI * freqGrid[i] / AB_FS
        val c1 = cos(w); val s1 = sin(w); val c2 = cos(2 * w); val s2 = sin(2 * w)
        var p = 1.0
        for (r in kWeightSos) {
            val nr = r[0] + r[1] * c1 + r[2] * c2
            val ni = -(r[1] * s1 + r[2] * s2)
            val dr = r[3] + r[4] * c1 + r[5] * c2
            val di = -(r[4] * s1 + r[5] * s2)
            p *= (nr * nr + ni * ni) / (dr * dr + di * di)
        }
        p
    }

    /** Normalised second-order sections of the enabled bands, 6 numbers each: b0/a0 b1/a0 b2/a0 1 a1/a0 a2/a0.
     *  No bands gives one identity section, as dsp.filters_to_sos does. */
    fun toSos(bands: List<EqBand>): DoubleArray {
        val on = bands.filter { it.enabled }
        if (on.isEmpty()) return doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
        val out = DoubleArray(on.size * 6)
        on.forEachIndexed { i, band ->
            val c = Biquad.coefficients(band)
            out[i * 6] = c.b0 / c.a0; out[i * 6 + 1] = c.b1 / c.a0; out[i * 6 + 2] = c.b2 / c.a0
            out[i * 6 + 3] = 1.0; out[i * 6 + 4] = c.a1 / c.a0; out[i * 6 + 5] = c.a2 / c.a0
        }
        return out
    }

    /** Summed response of the enabled bands on the grid, dB (dsp.cascade_db). */
    fun cascadeDb(bands: List<EqBand>): DoubleArray {
        val out = DoubleArray(GRID_POINTS)
        for (b in bands) {
            if (!b.enabled) continue
            val c = Biquad.coefficients(b)
            for (i in 0 until GRID_POINTS) out[i] += Biquad.responseDb(c, freqGrid[i])
        }
        return out
    }

    /**
     * K-weighted loudness change (dB) an EQ curve causes on a signal (dsp.loudness_gain_db).
     * [signalPower] is the signal's power per grid band (see [gridBandPower]); null is pink noise, equal power per grid point.
     */
    fun loudnessGainDb(eqDb: DoubleArray, signalPower: DoubleArray? = null): Double {
        var total = 0.0
        var weighted = 0.0
        for (i in 0 until GRID_POINTS) {
            val w = kWeightPower[i] * (signalPower?.get(i) ?: 1.0)
            total += w
            weighted += w * 10.0.pow(eqDb[i] / 10.0)
        }
        if (total <= 0.0) return 0.0
        return 10.0 * log10(weighted / total)
    }

    /** Power of a signal in each grid band, from a PSD on the linear frequencies k * [df] (dsp.grid_band_power). */
    fun gridBandPower(df: Double, psd: DoubleArray): DoubleArray {
        val n = psd.size
        val cum = DoubleArray(n)
        for (k in 1 until n) cum[k] = cum[k - 1] + (psd[k] + psd[k - 1]) / 2.0 * df
        val half = gridOctStep / 2.0
        val edges = DoubleArray(GRID_POINTS + 1) { i ->
            val l2 = when (i) {
                0 -> log2Grid[0] - half
                GRID_POINTS -> log2Grid[GRID_POINTS - 1] + half
                else -> (log2Grid[i] + log2Grid[i - 1]) / 2.0
            }
            2.0.pow(l2)
        }
        // np.interp(edges, freqs, cum): clamped to the end values outside the table
        val at = DoubleArray(edges.size) { i ->
            val x = edges[i] / df
            when {
                x <= 0.0 -> cum[0]
                x >= n - 1 -> cum[n - 1]
                else -> { val k = x.toInt(); cum[k] + (cum[k + 1] - cum[k]) * (x - k) }
            }
        }
        return DoubleArray(GRID_POINTS) { at[it + 1] - at[it] }
    }

    /**
     * Welch PSD summed over the channels, then [gridBandPower] (audio.AudioEngine.band_power): Hann window
     * (periodic), 50% overlap, constant detrend, density scaling, one-sided; segment 32768 (or, for a short
     * signal, the largest power of two that fits: scipy would use the exact length, which needs a non-radix-2 FFT).
     * [channels] is one array per channel.
     */
    fun signalBandPower(channels: List<FloatArray>, fs: Int = AB_FS): DoubleArray {
        val len = channels[0].size
        var nper = 32768
        while (nper > len && nper > 8) nper /= 2
        val step = nper / 2
        val nseg = if (len >= nper) (len - nper + step) / step else 0
        val window = DoubleArray(nper) { 0.5 - 0.5 * cos(2.0 * PI * it / nper) } // periodic Hann
        val winSq = window.sumOf { it * it }
        val scale = 1.0 / (fs * winSq)
        val psd = DoubleArray(nper / 2 + 1)
        val re = DoubleArray(nper)
        val im = DoubleArray(nper)
        for (ch in channels) {
            for (s in 0 until nseg) {
                val off = s * step
                var mean = 0.0
                for (i in 0 until nper) mean += ch[off + i]
                mean /= nper
                for (i in 0 until nper) { re[i] = (ch[off + i] - mean) * window[i]; im[i] = 0.0 }
                fft(re, im)
                for (k in psd.indices) {
                    var p = (re[k] * re[k] + im[k] * im[k]) * scale
                    if (k != 0 && k != nper / 2) p *= 2.0
                    psd[k] += p / nseg
                }
            }
        }
        return gridBandPower(fs.toDouble() / nper, psd)
    }

    /** In-place radix-2 FFT; the size must be a power of two. */
    fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { val tr = re[i]; re[i] = re[j]; re[j] = tr; val ti = im[i]; im[i] = im[j]; im[j] = ti }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val a = i + k; val b = a + len / 2
                    val xr = re[b] * cr - im[b] * ci
                    val xi = re[b] * ci + im[b] * cr
                    re[b] = re[a] - xr; im[b] = im[a] - xi
                    re[a] += xr; im[a] += xi
                    val nr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }

    // ---------------------------------------------------------------- resampling

    private const val HALF_TAPS = 12          // zero crossings each side of the windowed sinc
    private const val PHASES = 2048           // kernel table resolution

    /**
     * Windowed-sinc resampler of interleaved stereo [data] from [fromHz] to [toHz] (the Windows app uses scipy's
     * resample_poly, a polyphase FIR; this is the same idea done directly). Blackman-windowed sinc, 12 zero
     * crossings per side, kernel table of 2048 phases (nearest phase, error well below -90 dB), low-pass at the
     * lower of the two Nyquists so down-sampling does not alias. Edges are treated as silence.
     */
    fun resample(data: FloatArray, fromHz: Int, toHz: Int): FloatArray {
        if (fromHz == toHz) return data
        val inFrames = data.size / 2
        val outFrames = ((inFrames.toLong() * toHz) / fromHz).toInt()
        val scale = min(1.0, toHz.toDouble() / fromHz)              // cut-off relative to the input rate
        val reach = HALF_TAPS / scale                                // input samples each side
        val table = DoubleArray(PHASES + 1) { i ->
            val u = (i.toDouble() / PHASES) * 2.0 - 1.0              // -1..1 over the window
            val x = u * HALF_TAPS
            val sinc = if (abs(x) < 1e-12) 1.0 else sin(PI * x) / (PI * x)
            sinc * (0.42 + 0.5 * cos(PI * u) + 0.08 * cos(2.0 * PI * u))   // Blackman
        }
        val out = FloatArray(outFrames * 2)
        val step = fromHz.toDouble() / toHz
        for (n in 0 until outFrames) {
            val t = n * step
            val first = kotlin.math.ceil(t - reach).toInt()
            val last = kotlin.math.floor(t + reach).toInt()
            var l = 0.0; var r = 0.0; var wsum = 0.0
            for (i in first..last) {
                val u = (i - t) * scale / HALF_TAPS                   // -1..1
                val w = scale * table[((u + 1.0) * 0.5 * PHASES + 0.5).toInt().coerceIn(0, PHASES)]
                wsum += w
                if (i in 0 until inFrames) { l += w * data[2 * i]; r += w * data[2 * i + 1] }
            }
            // wsum is ~1 for every phase; dividing keeps DC gain exactly 1 whatever the phase
            val g = if (wsum > 1e-9) 1.0 / wsum else 1.0
            out[2 * n] = (l * g).toFloat(); out[2 * n + 1] = (r * g).toFloat()
        }
        return out
    }

    // ---------------------------------------------------------------- test signals

    /** Test signal names, in the order Windows lists them (audio.SOURCES minus the user's file). */
    enum class Signal(val label: String) {
        PINK("Pink noise"), BASS("Bass transients"), PAD("Harmonic pad"), SWEEP("Log sine sweep"),
    }

    /**
     * One of the test signals as interleaved stereo float, [seconds] long (audio.generate_source). The sweep,
     * pad and kick are the same formulas. Pink noise and the hi-hat noise are the same method (FFT shaping,
     * 1/sqrt(f)) but use java.util.Random, not numpy's generator, so the samples differ; the pink noise buffer is
     * 2^19 frames (10.9 s) because the FFT is radix-2.
     */
    fun generate(signal: Signal, fs: Int = AB_FS, seconds: Double = 10.0): FloatArray {
        val n = (fs * seconds).toInt()
        return when (signal) {
            Signal.SWEEP -> {
                val k = kotlin.math.ln(20000.0 / 20.0) / seconds
                FloatArray(n * 2) { idx ->
                    val t = (idx / 2).toDouble() / fs
                    (0.35 * sin(2.0 * PI * 20.0 * (kotlin.math.exp(k * t) - 1.0) / k)).toFloat()
                }
            }
            Signal.BASS -> {
                val rng = java.util.Random(101)
                val beat = DoubleArray(n)
                val blen = (60.0 / 108.0 * fs).toInt()
                var s0 = 0
                while (s0 < n - blen) {
                    var phase = 0.0
                    for (i in 0 until blen) {
                        val lt = i.toDouble() / fs
                        phase += 42.0 + 110.0 * kotlin.math.exp(-lt * 32.0)
                        val kick = 0.55 * sin(2.0 * PI * phase / fs) * kotlin.math.exp(-lt * 6.5)
                        val ht = ((i - blen / 2 + blen) % blen).toDouble() / fs   // np.roll(lt, blen // 2)
                        val hat = if (ht < 0.15) 0.18 * rng.nextGaussian() * kotlin.math.exp(-ht * 45.0) else 0.0
                        beat[s0 + i] = (kick + hat).coerceIn(-0.8, 0.8)
                    }
                    s0 += blen
                }
                FloatArray(n * 2) { beat[it / 2].toFloat() }
            }
            Signal.PAD -> {
                val left = DoubleArray(n); val right = DoubleArray(n)
                val centres = doubleArrayOf(130.81, 196.00, 246.94, 293.66, 329.63, 369.99, 587.33)
                centres.forEachIndexed { i, cf ->
                    for (h in 1..9) {
                        if (cf * h >= 18000.0) continue
                        val a0 = 0.12 / h.toDouble().pow(1.15)
                        val fr = cf * (1.0 + (i - 3) * 0.0008) * h
                        for (s in 0 until n) {
                            val t = s.toDouble() / fs
                            val amp = a0 * (1.0 + 0.15 * sin(2.0 * PI * 0.4 * t + i))
                            left[s] += amp * sin(2.0 * PI * cf * h * t)
                            right[s] += amp * sin(2.0 * PI * fr * t + 0.4)
                        }
                    }
                }
                var peak = 0.0
                for (s in 0 until n) peak = max(peak, max(abs(left[s]), abs(right[s])))
                val g = 0.4 / (peak + 1e-9)
                FloatArray(n * 2) { (if (it % 2 == 0) left[it / 2] else right[it / 2]).times(g).toFloat() }
            }
            Signal.PINK -> {
                var m = 1
                while (m < n) m = m shl 1            // radix-2 FFT: 2^19 frames for the default 10 s
                val rng = java.util.Random(101)
                val chans = Array(2) {
                    val re = DoubleArray(m) { rng.nextGaussian() }
                    val im = DoubleArray(m)
                    fft(re, im)
                    // multiply by the 1/sqrt(max(f,20)) shape, conjugate-symmetric, DC and negative-half mirrored
                    for (k in 0..m / 2) {
                        val f = k.toDouble() * fs / m
                        val sc = if (k == 0) 0.0 else 1.0 / sqrt(max(f, 20.0))
                        re[k] *= sc; im[k] = if (k == m / 2) 0.0 else im[k] * sc
                        if (k in 1 until m / 2) { re[m - k] = re[k]; im[m - k] = -im[k] }
                    }
                    // inverse FFT by conjugation
                    for (k in 0 until m) im[k] = -im[k]
                    fft(re, im)
                    DoubleArray(m) { re[it] / m }
                }
                var peak = 0.0
                for (c in chans) for (v in c) peak = max(peak, abs(v))
                val g = 0.35 / (peak + 1e-9)
                FloatArray(m * 2) { (chans[it % 2][it / 2] * g).toFloat() }
            }
        }
    }
}
