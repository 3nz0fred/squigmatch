package app.squigmatch.android.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Earbuds
import androidx.compose.material.icons.rounded.StackedLineChart
import app.squigmatch.shared.match.Route
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The bottom bar's glyphs: Match is the earbuds (not the Fit button's wand), Compare the chart with several lines. */
class NavIconTest {
    @Test fun matchAndCompareHaveTheirOwnGlyphs() {
        assertEquals(Icons.Rounded.Earbuds.name, iconOf(Route.Match).name)
        assertEquals(Icons.Rounded.StackedLineChart.name, iconOf(Route.Compare).name)
    }
}
