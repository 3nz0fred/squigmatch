package app.squigmatch.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.squigmatch.android.chart.CHART_SERIES
import app.squigmatch.android.chart.ChartColors
import app.squigmatch.android.ui.theme.glassTint
import kotlin.random.Random

/** Ten preset curve colours: Material-style hues, in colour-wheel order. */
private val PRESET_COLOURS: List<Color> = listOf(
    0xFFE53935, 0xFFFB8C00, 0xFFFDD835, 0xFF9CCC65, 0xFF43A047,
    0xFF26A69A, 0xFF29B6F6, 0xFF3949AB, 0xFF8E24AA, 0xFFEC407A,
).map { Color(it) }

private val SWATCH_SIZE = 32.dp
private val DOT_SIZE = 12.dp

/**
 * Five hues evenly spaced around the colour wheel from a random start, one per curve in legend order.
 * Lightness suits the surface: lighter tones on a dark surface, deeper ones on a light surface.
 *
 * @param dark true when the surface is dark.
 * @return curve colours keyed by [app.squigmatch.android.chart.SeriesKey].
 */
fun randomCurveColours(dark: Boolean): Map<String, Color> {
    val start = Random.nextFloat() * 360f
    val step = 360f / CHART_SERIES.size
    val lightness = if (dark) 0.78f else 0.42f
    return CHART_SERIES.mapIndexed { i, series ->
        series.key to Color.hsl((start + i * step) % 360f, SATURATION, lightness)
    }.toMap()
}

private const val SATURATION = 0.7f

/**
 * Bottom sheet for picking each curve's colour. Each curve has a row of preset swatches (tap one to use it).
 * "Random" picks five evenly spaced hues, "Reset" goes back to the defaults.
 *
 * @param colors the colours in use now, with the overrides applied.
 * @param overrides the chosen colours, keyed by [app.squigmatch.android.chart.SeriesKey]; absent keys use defaults.
 * @param dark true on a dark surface, which [randomCurveColours] needs.
 * @param onChange called with the new overrides after any choice.
 * @param onDismiss called when the sheet is closed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CurveColourSheet(
    colors: ChartColors,
    overrides: Map<String, Color>,
    dark: Boolean,
    onChange: (Map<String, Color>) -> Unit,
    onDismiss: () -> Unit,
) {
    // Opens at full height, so Random and Reset (in the header) are always in view.
    ModalBottomSheet(
        containerColor = glassTint(BottomSheetDefaults.ContainerColor),
        contentColor = contentColorFor(BottomSheetDefaults.ContainerColor),
        onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Curve colours", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                FilledTonalButton(onClick = { onChange(randomCurveColours(dark)) }) { Text("Random") }
                TextButton(onClick = { onChange(emptyMap()) }) { Text("Reset") }
            }
            for (series in CHART_SERIES) {
                val current = colors.forKey(series.key)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(DOT_SIZE).background(current, CircleShape))
                        Spacer(Modifier.size(8.dp))
                        Text(series.label, style = MaterialTheme.typography.labelLarge)
                    }
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (preset in PRESET_COLOURS) {
                            Swatch(
                                colour = preset,
                                selected = current == preset,
                                onClick = { onChange(overrides + (series.key to preset)) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** A round preset swatch; the chosen one gets a ring in the surface's content colour. */
@Composable
private fun Swatch(colour: Color, selected: Boolean, onClick: () -> Unit) {
    val ring = if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier
    Box(
        Modifier
            .size(SWATCH_SIZE)
            .clip(CircleShape)
            .background(colour)
            .then(ring)
            .clickable(onClick = onClick),
    )
}
