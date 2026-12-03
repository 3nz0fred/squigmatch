package app.squigmatch.android.eq

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Reference values from squigmatch/dsp.py peak_gain_db (fs = 48 kHz): both platforms must agree within 0.01 dB. */
class PeakSearchTest {

    @Test
    fun narrowHighPeak() {
        val bands = listOf(EqBand(type = "PK", fc = 9000.0, gain = 12.0, q = 10.0))
        assertEquals(11.99999999999997, curvePeakDb(bands), 0.01)
    }

    @Test
    fun lowShelfBelowTheGrid() {
        val bands = listOf(EqBand(type = "LSC", fc = 30.0, gain = 8.0, q = 0.707))
        assertEquals(8.000000000018048, curvePeakDb(bands), 0.01)
    }

    @Test
    fun mixedSet() {
        val bands = listOf(
            EqBand(type = "PK", fc = 1000.0, gain = 6.0, q = 1.0),
            EqBand(type = "HSC", fc = 8000.0, gain = 5.0, q = 0.7),
            EqBand(type = "PK", fc = 100.0, gain = -3.0, q = 2.0),
            EqBand(type = "PK", fc = 20000.0, gain = 10.0, q = 8.0),
            EqBand(type = "LSC", fc = 60.0, gain = 4.0, q = 0.9),
        )
        assertEquals(14.996506516013008, curvePeakDb(bands), 0.01)
    }
}
