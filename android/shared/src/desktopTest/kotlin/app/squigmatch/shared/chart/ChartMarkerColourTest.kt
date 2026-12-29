package app.squigmatch.shared.chart

import androidx.compose.ui.graphics.Color
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals

class ChartMarkerColourTest {
    private val colors = ChartColors(eq = Color.Cyan, background = Color.Gray, marker = Color.Blue, onMarker = Color.White)

    @Test fun theDotsUseTheirOwnColour() {
        assertEquals(Color.Blue, colors.markerFill)
        assertEquals(Color.White, colors.markerText)
        assertEquals(Color.Blue, colors.withOverrides(mapOf(SeriesKey.SOURCE to Color.Red)).markerFill)
    }

    @Test fun theDotsFollowAColourTheUserChoseForTheEq() {
        val c = colors.withOverrides(mapOf(SeriesKey.EQ to Color.Magenta))
        assertEquals(Color.Magenta, c.markerFill)
        assertEquals(Color.Gray, c.markerText)
    }
}
