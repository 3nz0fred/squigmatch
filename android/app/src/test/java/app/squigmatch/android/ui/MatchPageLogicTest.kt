package app.squigmatch.android.ui

import app.squigmatch.android.chart.ChartData
import app.squigmatch.android.chart.SeriesKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MatchPageLogicTest {
    private val keys = listOf(
        "kind", "status", "step1", "source", "swap", "target", "step2", "fit", "step3", "result", "next", "export",
    )
    private val titles = mapOf(1 to "Pick", 2 to "Fit", 3 to "Result")

    private fun chart(src: Boolean = false, tgt: Boolean = false, post: Boolean = false): ChartData {
        val f = floatArrayOf(20f, 200f, 2000f, 20000f)
        val c = floatArrayOf(0f, 1f, 2f, 3f)
        return ChartData(f, c.takeIf { src }, c.takeIf { tgt }, null, c.takeIf { post }, null, null, FloatArray(0))
    }

    @Test
    fun noStepBeforeTheFirstHeader() {
        assertNull(stickyLabel(keys, 0, titles))
        assertNull(stickyLabel(keys, 1, titles))
    }

    @Test
    fun stepOneNamesTheSide() {
        assertEquals("1 Pick", stickyLabel(keys, 2, titles))
        assertEquals("1 Pick · What you have", stickyLabel(keys, 3, titles))
        assertEquals("1 Pick · What you want", stickyLabel(keys, 4, titles))
        assertEquals("1 Pick · What you want", stickyLabel(keys, 5, titles))
    }

    @Test
    fun laterStepsAndTheirSubsections() {
        assertEquals("2 Fit", stickyLabel(keys, 7, titles))
        assertEquals("3 Result", stickyLabel(keys, 9, titles))
        assertEquals("3 Result · Next steps", stickyLabel(keys, 10, titles))
        assertEquals("3 Result · Export", stickyLabel(keys, 11, titles))
    }

    @Test
    fun withoutAResultThePageEndsInStepTwo() {
        val short = keys.take(8)
        assertEquals("2 Fit", stickyLabel(short, 7, titles))
        assertEquals(2, stepAt(short, 100))
    }

    @Test
    fun thumbnailNeedsSomethingToDraw() {
        assertFalse(thumbnailVisible(null))
        assertFalse(thumbnailVisible(chart()))
        assertTrue(thumbnailVisible(chart(src = true)))
        assertTrue(thumbnailVisible(chart(tgt = true)))
        assertTrue(thumbnailVisible(chart(post = true)))
    }

    @Test
    fun thumbnailDrawsSourceAndTargetBeforeAFitAndTheResultAfter() {
        assertEquals(listOf(SeriesKey.TARGET, SeriesKey.SOURCE), thumbnailKeys(chart(src = true, tgt = true)))
        assertEquals(
            listOf(SeriesKey.TARGET, SeriesKey.SOURCE, SeriesKey.POST),
            thumbnailKeys(chart(src = true, tgt = true, post = true)),
        )
        assertTrue(thumbnailKeys(null).isEmpty())
    }

    @Test
    fun thumbnailPointsFillTheBoxTopIsHigh() {
        val pts = thumbnailPoints(floatArrayOf(20f, 20000f), floatArrayOf(0f, 10f), 0f, 10f, 56f, 28f)
        assertEquals(2, pts.size)
        assertEquals(0f, pts[0].first, 0.01f)
        assertEquals(28f, pts[0].second, 0.01f)   // lowest value at the bottom
        assertEquals(56f, pts[1].first, 0.01f)
        assertEquals(0f, pts[1].second, 0.01f)    // highest at the top
    }

    @Test
    fun thumbnailSkipsNonFiniteAndThins() {
        val f = FloatArray(480) { 20f + it }
        val v = FloatArray(480) { if (it == 0) Float.NaN else 1f }
        val pts = thumbnailPoints(f, v, 0f, 2f, 56f, 28f)
        assertTrue(pts.size <= 48)
        assertTrue(pts.isNotEmpty())
    }
}
