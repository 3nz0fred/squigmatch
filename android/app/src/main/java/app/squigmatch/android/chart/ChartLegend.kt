package app.squigmatch.android.chart

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp

private val DOT_SIZE = 10.dp
private val CHIP_SPACING = 8.dp

/**
 * Filter chips that show or hide each curve present in [data] (Target, Source, Source + EQ, EQ, Error).
 * Each chip has a dot in the curve's colour; a chip is selected while its curve is shown.
 *
 * @param hidden keys ([SeriesKey]) of the hidden curves.
 * @param onToggle called with a curve's key when its chip is tapped.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChartLegend(
    data: ChartData?,
    colors: ChartColors,
    hidden: Set<String>,
    onToggle: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (data == null) return
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(CHIP_SPACING),
        verticalArrangement = Arrangement.spacedBy(CHIP_SPACING),
    ) {
        for (series in CHART_SERIES) {
            if (data.curve(series.key) == null) continue
            FilterChip(
                selected = series.key !in hidden,
                onClick = { onToggle(series.key) },
                label = { Text(series.label) },
                leadingIcon = { ColorDot(colors.forKey(series.key)) },
            )
        }
        if (data.hasSpread || SeriesKey.SPREAD in hidden) {
            FilterChip(
                selected = SeriesKey.SPREAD !in hidden,
                onClick = { onToggle(SeriesKey.SPREAD) },
                label = { Text("Spread") },
                leadingIcon = { ColorDot(colors.label) },
            )
        }
    }
}

@Composable
private fun ColorDot(color: androidx.compose.ui.graphics.Color) {
    Box(Modifier.size(DOT_SIZE).background(color, CircleShape))
}

@Preview(showBackground = true, widthDp = 380)
@Composable
private fun ChartLegendPreview() {
    MaterialTheme {
        var hidden by remember { mutableStateOf(setOf(SeriesKey.ERROR)) }
        ChartLegend(
            data = sampleChartData(),
            colors = ChartColors.fromScheme(),
            hidden = hidden,
            onToggle = { key -> hidden = if (key in hidden) hidden - key else hidden + key },
            modifier = Modifier.padding(8.dp),
        )
    }
}
