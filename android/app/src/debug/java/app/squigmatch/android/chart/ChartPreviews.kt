package app.squigmatch.android.chart

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.chart.ChartColors
import app.squigmatch.shared.chart.ChartLegend
import app.squigmatch.shared.chart.ResponseChart
import app.squigmatch.shared.chart.SeriesKey
import app.squigmatch.shared.chart.sampleChartData

// Android Studio previews of the shared chart (debug builds only; the shared module has no preview dependency).

@Preview(showBackground = true, widthDp = 380, heightDp = 340)
@Composable
private fun ResponseChartPreview() {
    MaterialTheme {
        ResponseChart(
            data = sampleChartData(),
            modifier = Modifier.fillMaxWidth().height(320.dp).padding(8.dp),
        )
    }
}

@Preview(showBackground = true, widthDp = 380, heightDp = 240)
@Composable
private fun ResponseChartNoEqPreview() {
    MaterialTheme {
        ResponseChart(
            data = sampleChartData(withEq = false),
            modifier = Modifier.fillMaxWidth().height(220.dp).padding(8.dp),
        )
    }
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
