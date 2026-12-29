package app.squigmatch.shared.compare

import app.squigmatch.shared.chart.toSimilarChartData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The Find similar overlay: the colours the list, graph and rows share, the graph controls, and what Match A -> B loads. */
class CompareOverlayTest {
    private val freqs = List(64) { (20.0 * Math.pow(1000.0, it / 63.0)).toFloat() }
    private fun flat(v: Float) = List(64) { v }
    private val own = CmpCurve("c1", label = "Base", model = "Base", colour = "#5AA9FF", reviewer = "R")
    private val other = CmpCurve("c2", label = "Other", model = "Other", colour = "#FF7A7A", reviewer = "R")
    private val state = CmpState(curves = listOf(own, other), count = 2)
    private fun render(baseDb: Float, offset: Double = 0.0, baseline: String? = null) = CmpRender(
        freqs = freqs,
        series = listOf(
            CmpSeries("c1", "Base", "#5AA9FF", db = flat(baseDb), offsetDb = offset),
            CmpSeries("c2", "Other", "#FF7A7A", db = flat(1f)),
        ),
        baselineId = baseline,
    )
    private val bumpy = List(64) { if (it == 40) 9f else 0f }
    private val result = SimilarResult(
        freqs = freqs, base = SimilarBase("Base", curve = flat(0f)),
        similar = listOf(SimilarRow(1, "Match one", "A", curve = bumpy, eq = flat(1f)), SimilarRow(2, "Other", "R", curve = flat(0f), eq = flat(0f))),
    )
    private val shown = mapOf(1 to 0, 2 to 1)

    @Test fun aRowHasOneColourAndNeverAComparisonCurvesUnlessItIsThatCurve() {
        val colours = cmpSimilarColours(result, shown, state, dark = true)
        assertEquals("#FF7A7A", colours[2], "a row already in the comparison wears its curve's colour")
        assertNotEquals("#5AA9FF", colours[1], "a match does not take the base's colour")
        val data = result.toSimilarChartData(shown, -1, true, render(0f), state, "c1", 0xFF101010.toInt())
        val match = data.series.single { it.id == "sim-1" }
        assertEquals(cmpColourForSurface(cmpParseHexColour(colours.getValue(1))!!, 0xFF101010.toInt()), match.argb)
        assertEquals(match.argb, data.eqSeries.single { it.id == "eq-1" }.argb, "the EQ curve below is the same colour")
        assertEquals(cmpColourForSurface(cmpParseHexColour("#5AA9FF")!!, 0xFF101010.toInt()), data.series.single { it.id == "c1" }.argb)
        assertTrue(data.series.none { it.id == "sim-2" }, "a match that is already a curve is not drawn twice")
    }

    @Test fun theOverlayFollowsTheComparisonAsDrawn() {
        // the base is drawn 3 dB up (a level offset of 2 on top of a 1 dB normalisation): the match follows the normalisation only
        val data = result.toSimilarChartData(shown, -1, true, render(3f, offset = 2.0), state, "c1")
        assertEquals(3f, data.series.single { it.id == "c1" }.db[5], 0.001f)
        val match = data.series.single { it.id == "sim-1" }.db
        val meanShift = 9f * freqs.indices.count { it == 40 && freqs[it] in 300f..3000f } / freqs.count { it in 300f..3000f }
        assertEquals(1f - meanShift, match[5], 0.01f)
    }

    @Test fun smoothingAndBaselineApplyToTheMatches() {
        val rough = result.toSimilarChartData(shown, -1, true, render(0f), state, "c1")
        val smooth = result.toSimilarChartData(shown, -1, true, render(0f), state.copy(smoothingOct = 1.0 / 3), "c1")
        fun peak(d: app.squigmatch.shared.chart.CompareChartData) = d.series.single { it.id == "sim-1" }.db.max()
        assertTrue(peak(smooth) < peak(rough) - 2f, "smoothing flattens the match: ${peak(rough)} -> ${peak(smooth)}")
        // with the base as the baseline the base is drawn at zero and the match shows its difference from it
        val based = result.toSimilarChartData(shown, -1, true, render(0f, baseline = "c1"), state, "c1")
        assertEquals("Base", based.baselineName)
        assertTrue(based.series.single { it.id == "sim-1" }.db[40] > 6f)
    }

    @Test fun matchPairSkipsATargetAsTheSource() {
        assertNull(cmpMatchPair(null))
        assertNull(cmpMatchPair(CmpState(curves = listOf(own))))
        val target = CmpCurve("t", kind = "target", label = "Target")
        val pair = cmpMatchPair(CmpState(curves = listOf(target, own)))!!
        assertEquals("c1" to "t", pair.first.id to pair.second.id)
        assertEquals("c1" to "c2", cmpMatchPair(state)!!.let { it.first.id to it.second.id })
        assertNull(cmpMatchPair(CmpState(curves = listOf(target, target.copy(id = "t2")))), "nothing measured to be the source")
    }
}
