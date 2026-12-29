package app.squigmatch.android.eq

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** "Avoid clipping" only ever lowers the preamp, and never leaves it above 0 dB. */
class AvoidClippingTest {
    private fun state(gain: Double, preamp: Double) =
        EqState(listOf(EqBand("PK", 1000.0, gain, 1.0, true)), preamp = preamp, selected = 0)

    @Test
    fun lowersThePreampUntilNothingClips() = assertEquals(-6.0, state(6.0, -2.0).avoidClipping().preamp, 0.11)

    @Test
    fun neverRaisesALowerPreamp() = assertEquals(-10.0, state(6.0, -10.0).avoidClipping().preamp)

    @Test
    fun neverStaysAboveZero() {
        val preamp = state(-6.0, 5.0).avoidClipping().preamp
        assertTrue(preamp <= 0.0 && preamp >= -0.11, "preamp $preamp")   // rounded down to 0.1 dB
    }
}
