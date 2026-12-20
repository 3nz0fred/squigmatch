package app.squigmatch.shared.chart

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/**
 * The live fit preview changes the chart's data five times a second. If each change eased in (300 ms) the chart would be
 * redrawn every frame for the whole fit, with new paths each time, and the GPU memory of the desktop window kept growing
 * (task 6 of phase 3). With animation off, a change shows at once and nothing is left animating.
 */
class ChartTransitionTest {
    @Test
    fun aChangeWithoutAnimationShowsAtOnce() = runBlocking {
        val first = sampleChartData(points = 50)
        val second = sampleChartData(points = 50).copy(matchHi = 9000f)
        val transition = ChartTransition(first)
        assertSame(first, transition.current())
        transition.animateTo(second, animate = false)
        assertSame(second, transition.current())
        val third = sampleChartData(points = 50).copy(matchHi = 8000f)
        transition.animateTo(third, animate = false)
        assertSame(third, transition.current())
    }
}
