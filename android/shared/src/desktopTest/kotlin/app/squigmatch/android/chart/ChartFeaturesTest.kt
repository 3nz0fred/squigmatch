package app.squigmatch.android.chart

import app.squigmatch.android.EngineJson
import app.squigmatch.android.Curves
import app.squigmatch.android.FitProgress
import app.squigmatch.android.SpreadBand
import app.squigmatch.android.toChartData
import app.squigmatch.android.withPreviewEq
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChartFeaturesTest {
    private fun data(spread: Boolean = false, matchLo: Float = FREQ_MIN, matchHi: Float = FREQ_MAX): ChartData {
        val base = sampleChartData(points = 50)
        return if (!spread) base.copy(matchLo = matchLo, matchHi = matchHi) else base.copy(
            srcLo = FloatArray(50) { 1f }, srcHi = FloatArray(50) { 2f }, matchLo = matchLo, matchHi = matchHi,
        )
    }

    @Test
    fun theDbAxisZoomsAboutItsMiddleAndStaysWithinTheLimits() {
        val r = DbRange(-20f, 20f)
        assertEquals(r, zoomRange(r, 1f))
        assertEquals(DbRange(-10f, 10f), zoomRange(r, 2f))
        assertEquals(DbRange(-40f, 40f), zoomRange(r, 0.5f))
        assertEquals(1f, zoomRange(r, 1000f).span)                 // not less than 1 dB tall
        assertEquals(200f, zoomRange(r, 0.001f).span)              // not more than 200 dB
        assertEquals(r, zoomRange(r, Float.NaN))
        val off = zoomRange(DbRange(60f, 100f), 2f)
        assertEquals(DbRange(70f, 90f), off)                       // about the middle, not about 0 dB
    }

    @Test
    fun spreadAndDimmingAreDetected() {
        assertFalse(data().hasSpread)
        assertTrue(data(spread = true).hasSpread)
        assertFalse(data().hasDimmedRange)
        assertFalse(data(matchLo = 20.1f, matchHi = 19_990f).hasDimmedRange)   // the whole axis, give or take
        assertTrue(data(matchLo = 100f).hasDimmedRange)
        assertTrue(data(matchHi = 16_000f).hasDimmedRange)
    }

    @Test
    fun hidingTheSpreadKeyDropsTheBandOnly() {
        val d = data(spread = true)
        val hidden = d.without(setOf(SeriesKey.SPREAD))
        assertFalse(hidden.hasSpread)
        assertNotNull(hidden.src)
        assertTrue(d.without(setOf(SeriesKey.SOURCE)).hasSpread)
    }

    @Test
    fun dataWithADifferentSpreadOrRangeIsNotEqual() {
        assertEquals(data(spread = true), data(spread = true))
        assertNotEquals(data(), data(spread = true))
        assertNotEquals(data(), data(matchLo = 200f))
    }

    @Test
    fun theEngineCurvesCarryTheSpreadAndTheMatchRange() {
        val curves = Curves(
            freqs = listOf(20f, 200f, 2000f), src = listOf(0f, 1f, null), tgt = listOf(0f, 0f, 0f),
            spread = mapOf("source" to SpreadBand(lo = listOf(-1f, 0f, 0f), hi = listOf(1f, 2f, 3f))),
            rangeHz = listOf(100.0, 8000.0),
        )
        val d = curves.toChartData()!!
        assertTrue(d.src!![2].isNaN())
        assertEquals(listOf(1f, 2f, 3f), d.srcHi!!.toList())
        assertNull(d.tgtLo)
        assertEquals(100f, d.matchLo)
        assertEquals(8000f, d.matchHi)
        assertNull(Curves().toChartData())
    }

    @Test
    fun theLivePreviewReplacesTheEqAndKeepsTheRest() {
        val d = data(spread = true)
        val eq = List(50) { 3f }
        val preview = d.withPreviewEq(eq)
        assertEquals(List(50) { 3f }, preview.eq!!.toList())
        assertEquals(0, preview.filterFreqs.size)
        assertSame(d.src, preview.src)
        assertSame(d, d.withPreviewEq(null))                        // no EQ yet: nothing changes
        assertSame(d, d.withPreviewEq(List(7) { 1f }))              // a grid that doesn't fit is ignored
    }

    @Test
    fun theHistoryChartKeepsGoodPointsAndSizesItsAxes() {
        val points = historyPoints(listOf(listOf(0.0, 4.2), listOf(2.0, 1.1), listOf(5.0), listOf(Double.NaN, 1.0), listOf(8.0, 0.4)))
        assertEquals(listOf(HistoryPoint(0, 4.2f), HistoryPoint(2, 1.1f), HistoryPoint(8, 0.4f)), points)
        val b = historyBounds(points)
        assertEquals(HistoryBounds(8, 5f), b)
        assertEquals(HistoryBounds(1, 1f), historyBounds(emptyList()))
        assertFalse(showsPlacebo(b, 30))
        assertTrue(showsPlacebo(HistoryBounds(60, 3f), 30))
    }

    @Test
    fun theFitProgressTheBridgeSendsDecodes() {
        val text = """{"running":true,"bands":3,"total":10,"rmse":1.2,"elapsed":0.5,"stage":"band 3/10",
            "eq":[0.0,1.5,null],"history":[[0,3.0],[1,2.1]],"extra":1}"""
        val p = EngineJson.json.decodeFromString(FitProgress.serializer(), text)
        assertEquals(3, p.eq!!.size)
        assertNull(p.eq!![2])
        assertEquals(listOf(listOf(0.0, 3.0), listOf(1.0, 2.1)), p.history)
        assertNull(EngineJson.json.decodeFromString(FitProgress.serializer(), """{"running":false}""").eq)   // an old reply
    }
}
