package app.squigmatch.shared.chart

import app.squigmatch.shared.compare.SimilarBase
import app.squigmatch.shared.compare.SimilarResult
import app.squigmatch.shared.compare.SimilarRow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Find similar's lower graph: a scale that can be read even for close matches, and a short caption for narrow screens. */
class CompareEqScaleTest {
    private val flat = List(4) { 0f }

    @Test fun closeMatchesStillGetPlusAndMinusSix() {
        val result = SimilarResult(
            freqs = listOf(20f, 200f, 2000f, 20000f), base = SimilarBase("Blessing 2", "r", "711", flat),
            similar = listOf(SimilarRow(1, "Kato", "r", "711", 0, 0.5, flat, List(4) { 2f }, 8, 0.1)),
        )
        val data = result.toSimilarChartData(mapOf(1 to 0), baseArgb = -1, dark = true)
        assertEquals(listOf(-6f, 0f, 6f), compactTicks(data.eqRange))
        assertEquals("EQ into each match", data.eqLabelShort)
    }
}
