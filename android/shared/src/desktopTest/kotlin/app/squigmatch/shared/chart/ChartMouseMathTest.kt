package app.squigmatch.shared.chart

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ChartMouseMathTest {
    @Test fun wheelKeepsTheFrequencyUnderThePointerAndClampsAtBothEnds() {
        val anchor = 0.28f
        val full = FreqWindow.FULL
        val view = full.transformed(wheelFactor(-3f), anchor)
        assertEquals(full.freqAt(anchor), view.freqAt(anchor), 0.001f)
        val max = view.transformed(wheelFactor(-100f), anchor)
        assertEquals(MAX_ZOOM, max.zoom, 0.001f)
        assertEquals(FREQ_MIN, max.transformed(1f, anchor, 100f).lo, 0.001f)
        assertEquals(FREQ_MAX, max.transformed(1f, anchor, -100f).hi, 0.02f)
        assertEquals(full, view.transformed(wheelFactor(3f), anchor))
        assertEquals(40f, scaleDb(39f, wheelFactor(-1f)))
        assertEquals(1f, scaleDb(1f, wheelFactor(1f)))
    }

    @Test fun hoverReadsEveryAvailableCurveAtBothEnds() {
        val data = CompareChartData(
            floatArrayOf(20f, 1000f, 20000f),
            listOf(
                CompareSeries("a", "A", floatArrayOf(-2f, 0f, 4f), 0),
                CompareSeries("b", "B", floatArrayOf(3f, 0f, -6f), 1),
            ), DbRange(-8f, 8f), 0f, null,
            eqSeries = listOf(CompareSeries("eq", "EQ", floatArrayOf(1f, 0f, Float.NaN), 1)),
        )
        fun levels(x: Float) = data.readoutAt(nearestIndex(data.freqs, FreqWindow.FULL.freqAt(x))).map { it.db }
        assertEquals(listOf(-2f, 3f, 1f), levels(0f))
        assertEquals(listOf(4f, -6f), levels(1f))
    }
}
