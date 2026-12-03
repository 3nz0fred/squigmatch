package app.squigmatch.android.eq

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Reference values from squigmatch/dsp.py (cascade_db at fs = 48 kHz) on the grid 20, 100, 1000, 3000, 10000 Hz.
 * Generated with: dsp.cascade_db([PEQFilter(type, fc, gain, q)], freqs=f)
 */
class BiquadTest {

    private val grid = floatArrayOf(20f, 100f, 1000f, 3000f, 10000f)

    private fun assertCurve(expected: DoubleArray, actual: FloatArray, label: String) {
        assertEquals(expected.size, actual.size, "$label: length")
        expected.indices.forEach { i ->
            assertEquals(expected[i], actual[i].toDouble(), 0.01, "$label at ${grid[i]} Hz")
        }
    }

    @Test
    fun peakMatchesPython() {
        val band = EqBand(type = "PK", fc = 1000.0, gain = 6.0, q = 1.0)
        assertCurve(
            doubleArrayOf(0.00258884, 0.06518689, 6.0, 0.75934110, 0.04760191),
            Biquad.bandDb(band, grid), "PK 1 kHz +6 dB Q1",
        )
    }

    @Test
    fun lowShelfMatchesPython() {
        val band = EqBand(type = "LSC", fc = 200.0, gain = -4.0, q = 0.7)
        assertCurve(
            doubleArrayOf(-3.99876299, -3.74108166, -0.00984375, -0.00043432, -0.00002432),
            Biquad.bandDb(band, grid), "LSC 200 Hz -4 dB Q0.7",
        )
    }

    @Test
    fun highShelfMatchesPython() {
        val band = EqBand(type = "HSC", fc = 4000.0, gain = 5.0, q = 0.9)
        assertCurve(
            doubleArrayOf(-0.00004630, -0.00115625, -0.10160629, 0.58446933, 5.17178942),
            Biquad.bandDb(band, grid), "HSC 4 kHz +5 dB Q0.9",
        )
    }

    @Test
    fun narrowCutMatchesPython() {
        val band = EqBand(type = "PK", fc = 2000.0, gain = -3.0, q = 2.5)
        assertCurve(
            doubleArrayOf(-0.00004841, -0.00121557, -0.19970215, -0.55054843, -0.01521935),
            Biquad.bandDb(band, grid), "PK 2 kHz -3 dB Q2.5",
        )
    }

    @Test
    fun cascadeSumsEnabledBandsOnly() {
        val a = EqBand(type = "PK", fc = 1000.0, gain = 6.0, q = 1.0)
        val b = EqBand(type = "LSC", fc = 200.0, gain = -4.0, q = 0.7)
        val off = b.copy(enabled = false)
        val both = Biquad.curveDb(listOf(a, b), grid)
        val expected = Biquad.bandDb(a, grid).zip(Biquad.bandDb(b, grid)) { x, y -> x + y }
        expected.indices.forEach { assertEquals(expected[it].toDouble(), both[it].toDouble(), 1e-3) }
        val withOff = Biquad.curveDb(listOf(a, off), grid)
        assertCurve(
            doubleArrayOf(0.00258884, 0.06518689, 6.0, 0.75934110, 0.04760191),
            withOff, "bypassed shelf adds nothing",
        )
    }

    @Test
    fun zeroGainIsFlat() {
        val flat = Biquad.curveDb(listOf(EqBand(type = "HSC", fc = 4000.0, gain = 0.0, q = 0.7)), grid)
        flat.forEach { assertEquals(0.0, it.toDouble(), 1e-4) }
    }
}
