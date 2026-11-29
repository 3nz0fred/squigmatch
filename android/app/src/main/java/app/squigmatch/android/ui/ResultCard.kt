package app.squigmatch.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.AssistChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.squigmatch.android.EngineState
import app.squigmatch.android.UiState
import app.squigmatch.android.chart.ChartColors
import app.squigmatch.android.chart.ChartLegend
import app.squigmatch.android.chart.ResponseChart

@Composable
fun ResultCard(state: UiState, engine: EngineState, modifier: Modifier = Modifier) {
    val curves = engine.curves
    var hidden by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    val colors = ChartColors.fromScheme()
    val hiddenSet = hidden.toSet()

    SectionCard(title = "Result", modifier = modifier) {
        ResponseChart(state.chart, Modifier.fillMaxWidth().height(320.dp), colors, hiddenSet)
        ChartLegend(
            state.chart, colors, hiddenSet,
            onToggle = { k -> hidden = if (k in hidden) hidden - k else hidden + k },
        )

        val before = curves.errorBefore
        val after = curves.errorAfter
        if (before != null && after != null) {
            val good = after < 1.0
            Surface(
                shape = MaterialTheme.shapes.large,
                color = if (good) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = if (good) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            ) {
                Column(Modifier.fillMaxWidth().padding(20.dp)) {
                    Text("%.2f → %.2f dB".format(before, after), style = MaterialTheme.typography.displaySmall)
                    Text("Error up to 8 kHz", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        if (curves.filters.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = {}, label = { Text("${curves.filters.size} filters") })
                AssistChip(onClick = {}, label = { Text("Preamp %.1f dB".format(curves.preamp)) })
            }
        }
        AnimatedVisibility(visible = curves.warn.isNotBlank()) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer) {
                Text(curves.warn, Modifier.fillMaxWidth().padding(16.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
        engine.problems.forEach {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }

        if (curves.filters.isNotEmpty()) {
            HorizontalDivider()
            TextButton(onClick = { showFilters = !showFilters }, modifier = Modifier.fillMaxWidth()) {
                Text(if (showFilters) "Hide filters" else "Show filters")
                Icon(if (showFilters) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
            }
            AnimatedVisibility(visible = showFilters) {
                Column(Modifier.horizontalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterRow("#", "Type", "Hz", "Gain", "Q", "Role", header = true)
                    curves.filters.forEachIndexed { i, f ->
                        FilterRow("${i + 1}", f.type, "%.0f".format(f.fc), "%+.2f".format(f.gain), "%.2f".format(f.q), f.role)
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterRow(n: String, type: String, hz: String, gain: String, q: String, role: String, header: Boolean = false) {
    val style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
    val color = if (header) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(n to 3, type to 4, hz to 7, gain to 7, q to 6, role to 11).forEach { (t, w) ->
            Text(t.padEnd(w), style = style, color = color, maxLines = 1)
        }
    }
}
