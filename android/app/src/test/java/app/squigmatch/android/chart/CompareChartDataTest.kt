package app.squigmatch.android.chart

import app.squigmatch.shared.chart.DbRange
import app.squigmatch.shared.chart.PlotFrame
import app.squigmatch.shared.chart.nearestIndex

import app.squigmatch.android.compare.CmpRender
import app.squigmatch.android.compare.CmpSeries
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CompareChartDataTest {
    private fun series(id: String, vararg db: Float?, hidden: Boolean = false, dashed: Boolean = false, colour: String = "#E4572E") =
        CmpSeries(id = id, label = "Name $id — Rev", colour = colour, dashed = dashed, db = db.toList(), hidden = hidden)

    private val render = CmpRender(
        freqs = listOf(20f, 200f, 2000f, 20000f),
        series = listOf(
            series("a", 0f, 4f, -2f, null),
            series("b", 1f, 2f, 3f, 4f, dashed = true, colour = "#17BEBB"),
            series("c", 9f, 9f, 9f, 9f, hidden = true),
        ),
        yRange = listOf(-10f, 10f), yCenter = 0f,
    )

    @Test
    fun onlyVisibleSeriesAreDrawnAndNullsBecomeGaps() {
        val data = render.toChartData(0xFF000000.toInt())
        assertEquals(listOf("a", "b"), data.series.map { it.id })
        assertTrue(data.series[0].db[3].isNaN())
        assertEquals(4f, data.series[0].db[1])
        assertEquals(listOf(false, true), data.series.map { it.dashed })
        assertEquals(4, data.freqs.size)
        assertFalse(data.isEmpty)
    }

    @Test
    fun theAxisIsTheEnginesRangeWhenItIsUsable() {
        assertEquals(DbRange(-10f, 10f), render.toChartData(0xFF000000.toInt()).range)
        assertEquals(DbRange(-15f, 20f), compareDbRange(listOf(-15f, 20f), emptyList()))
    }

    @Test
    fun aMissingOrEmptyRangeFallsBackToTheSeries() {
        val arrays = listOf(floatArrayOf(-20f, 0f), floatArrayOf(5f, 25f))
        val fitted = compareDbRange(emptyList(), arrays)
        assertTrue(fitted.lo <= -20f && fitted.hi >= 25f)
        assertEquals(fitted, compareDbRange(listOf(0f, 0f), arrays))
        assertEquals(fitted, compareDbRange(listOf(Float.NaN, 5f), arrays))
    }

    @Test
    fun severalSeriesShareOneYMapping() {
        val data = render.toChartData(0xFF000000.toInt())
        val frame = PlotFrame(width = 400f, height = 300f, offsetY = 0f, left = 40f, right = 20f, top = 10f, bottom = 20f, range = data.range)
        // top of the plot is the high end of the range, bottom the low end; the centre line is halfway
        assertEquals(10f, frame.y(10f), 1e-3f)
        assertEquals(280f, frame.y(-10f), 1e-3f)
        assertEquals(145f, frame.y(data.centre), 1e-3f)
        // a higher value is drawn higher, whichever series it belongs to
        val a = data.series[0].db
        val b = data.series[1].db
        assertTrue(frame.y(a[1]) < frame.y(b[1]) == a[1] > b[1])
        assertTrue(frame.y(b[3]) < frame.y(a[2]))
    }

    @Test
    fun theReadoutHasEveryVisibleSeriesAtTheTouchedFrequency() {
        val data = render.toChartData(0xFF000000.toInt())
        val frame = PlotFrame(400f, 300f, 0f, 40f, 20f, 10f, 20f, data.range)
        val index = nearestIndex(data.freqs, frame.freqAt(frame.x(2000f)))
        assertEquals(2, index)
        val rows = data.readoutAt(index)
        assertEquals(listOf("Name a", "Name b"), rows.map { it.label })
        assertEquals(listOf(-2f, 3f), rows.map { it.db })
        // a series with a gap there is left out
        assertEquals(listOf("Name b"), data.readoutAt(3).map { it.label })
        assertTrue(data.readoutAt(50).isEmpty())
    }

    @Test
    fun theBaselineNameComesFromTheSeriesEvenWhenItIsHidden() {
        val withBase = render.copy(baselineId = "c")
        assertEquals("Name c", withBase.toChartData(0xFF000000.toInt()).baselineName)
        assertNull(render.toChartData(0xFF000000.toInt()).baselineName)
    }

    @Test
    fun coloursAreKeptOrNudgedForTheBackground() {
        val pale = series("p", 0f, colour = "#FFF3B0")
        val r = render.copy(series = listOf(pale))
        val onLight = r.toChartData(0xFFFFFFFF.toInt()).series[0].argb
        val onDark = r.toChartData(0xFF000000.toInt()).series[0].argb
        assertEquals(0xFFFFF3B0.toInt(), onDark)       // pale already shows on dark
        assertTrue(onLight != onDark)                  // and is darkened on light
    }

    @Test
    fun anEmptyRenderIsEmpty() {
        assertTrue(CmpRender().toChartData(0).isEmpty)
    }
}
