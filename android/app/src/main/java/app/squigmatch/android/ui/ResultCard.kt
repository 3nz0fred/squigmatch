package app.squigmatch.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.squigmatch.android.EngineState
import app.squigmatch.android.UiState
import app.squigmatch.android.chart.ChartColorStore
import app.squigmatch.android.chart.ChartColors
import app.squigmatch.android.chart.ChartLegend
import app.squigmatch.android.chart.ResponseChart

/**
 * The result card: the response chart with its legend, the error summary and the filter list.
 * The header has a Colours action (pick each curve's colour, kept across launches) and a Fullscreen action
 * (the chart full screen, zoomable).
 */
@Composable
fun ResultCard(state: UiState, engine: EngineState, onEditByHand: () -> Unit = {}, modifier: Modifier = Modifier) {
    val curves = engine.curves
    val context = LocalContext.current
    var hidden by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    var showColours by rememberSaveable { mutableStateOf(false) }
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    var overrides by remember { mutableStateOf(ChartColorStore.load(context)) }
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val colors = ChartColors.fromScheme().withOverrides(overrides)
    val hiddenSet = hidden.toSet()
    val toggle: (String) -> Unit = { k -> hidden = if (k in hidden) hidden - k else hidden + k }

    ResultFrame(
        modifier = modifier,
        actions = {
            IconButton(onClick = { showColours = true }) { Icon(Icons.Rounded.Palette, "Curve colours") }
            IconButton(onClick = { fullscreen = true }) { Icon(Icons.Rounded.Fullscreen, "Full screen chart") }
        },
    ) {
        ResponseChart(state.chart, Modifier.fillMaxWidth().height(320.dp), colors, hiddenSet)
        ChartLegend(state.chart, colors, hiddenSet, onToggle = toggle)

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
        FilledTonalButton(onClick = onEditByHand, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Icon(Icons.Rounded.Tune, null, Modifier.size(ButtonDefaults.IconSize))
            Text("Edit by hand", Modifier.padding(start = 6.dp))
        }
    }

    if (showColours) {
        CurveColourSheet(
            colors = colors,
            overrides = overrides,
            dark = dark,
            onChange = {
                overrides = it
                ChartColorStore.save(context, it)
            },
            onDismiss = { showColours = false },
        )
    }
    if (fullscreen) {
        FullscreenChart(
            data = state.chart,
            colors = colors,
            hidden = hiddenSet,
            onToggle = toggle,
            onDismiss = { fullscreen = false },
        )
    }
}

/**
 * The card frame used by the result card: a rounded card with a title row (the title, then [actions] at its
 * right) above [content]. Matches [SectionCard], which has no room for actions.
 */
@Composable
private fun ResultFrame(
    modifier: Modifier,
    actions: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Result", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                actions()
            }
            content()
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
