package app.squigmatch.shared.ui.components

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SmMathTest {
    @Test fun sliderFractionIsPositionAlongTheRange() {
        assertEquals(0.5f, sliderFraction(0f, -6f..6f), 1e-6f)
        assertEquals(0f, sliderFraction(-9f, -6f..6f), "clamped below")
        assertEquals(1f, sliderFraction(9f, -6f..6f), "clamped above")
        assertEquals(0f, sliderFraction(3f, 3f..3f), "an empty range")
    }

    @Test fun sliderValueSnapsToStepsAndStaysInRange() {
        assertEquals(-6f, sliderValue(-1f, -6f..6f, 0), 1e-6f)
        assertEquals(6f, sliderValue(2f, -6f..6f, 0), 1e-6f)
        assertEquals(0f, sliderValue(0.49f, -6f..6f, 24), 1e-5f)       // 24 steps of 0.5 dB: 0.49 snaps to the middle
        assertEquals(-0.5f, sliderValue(0.46f, -6f..6f, 24), 1e-5f)
        assertEquals(0.3f, sliderValue(0.3f, 0f..1f, 0), 1e-6f)
    }

    @Test fun numbersAreFormattedForTheFields() {
        assertEquals("+1.5", formatNumber(1.5, 1, signed = true))
        assertEquals("\u22120.5", formatNumber(-0.5, 1, signed = true))
        assertEquals("0.0", formatNumber(0.0, 1, signed = true), "zero has no sign")
        assertEquals("0.0", formatNumber(-0.04, 1, signed = true), "a value that rounds to zero has no sign")
        assertEquals("12.0", formatNumber(12.0, 1, signed = false))
        assertEquals("8000", formatNumber(8000.0, 0, signed = false))
        assertEquals("16000", formatNumber(15999.6, 0, signed = false))
    }

    @Test fun aNumberShownRoundedIsNotCommittedWithoutAnEdit() {
        assertEquals(NumberCommit.None, numberCommit("0.7", 0.707, 1, false), "0.707 shown as 0.7 must not be written back")
        assertEquals(NumberCommit.Value(0.9), numberCommit("0.9", 0.707, 1, false))
        assertEquals(NumberCommit.Revert, numberCommit("abc", 0.707, 1, false))
        assertEquals(NumberCommit.Value(-2.5), numberCommit("\u22122.5", 1.0, 1, true))
    }
}
