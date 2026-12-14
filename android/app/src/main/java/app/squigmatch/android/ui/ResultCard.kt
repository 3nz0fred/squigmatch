package app.squigmatch.android.ui

import app.squigmatch.android.ui.theme.GlassCard
import app.squigmatch.android.ui.theme.glassSafeTextColor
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.squigmatch.android.EngineState
import app.squigmatch.android.UiState
import app.squigmatch.android.compare.ConvertedBadge
import app.squigmatch.android.compare.LoadConverterButton
import app.squigmatch.android.chart.ChartColorStore
import app.squigmatch.android.chart.ChartColors
import app.squigmatch.android.chart.BandHistoryChart
import app.squigmatch.android.chart.ChartLegend
import app.squigmatch.android.chart.ResponseChart
import app.squigmatch.android.chart.historyPoints
import app.squigmatch.android.RangeRow

/**
 * The result card: the response chart with its legend, the error summary and the filter list.
 * The header has a Colours action (pick each curve's colour, kept across launches) and a Fullscreen action
 * (the chart full screen, zoomable).
 */
@Composable
fun ResultCard(state: UiState, engine: EngineState, modifier: Modifier = Modifier, onConverterChanged: () -> Unit = {}) {
    val curves = engine.curves
    val context = LocalContext.current
    var hidden by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    var showRanges by rememberSaveable { mutableStateOf(false) }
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

        // The two error tiles: over the matched range, and up to 8 kHz where the measurements are most trustworthy
        if (curves.errorBefore != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ErrorTile(errorTileTitle(curves.rangeHz), curves.errorFullBefore, curves.errorFullAfter, Modifier.weight(1f))
                ErrorTile("Error up to 8 kHz", curves.errorBefore, curves.errorAfter, Modifier.weight(1f))
            }
        }
        curves.notes.forEach {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (curves.filters.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = {}, label = { Text("${curves.filters.size} filters") })
                AssistChip(onClick = {}, label = { Text("Preamp %.1f dB".format(curves.preamp)) })
            }
        }
        AnimatedVisibility(visible = curves.warn.isNotBlank()) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(curves.warn, style = MaterialTheme.typography.bodyMedium)
                    // Rig converter: offered when an IEM measurement is blocked by a 711 / 5128 mismatch (compare/RigConverter.kt)
                    if (!curves.fitOk && "no compensation curve" in curves.warn) {
                        LoadConverterButton(installed = false, onChanged = onConverterChanged)
                    }
                }
            }
        }
        if (curves.converted.isNotBlank()) ConvertedBadge(curves.converted)
        engine.problems.forEach {
            Text(it, style = MaterialTheme.typography.bodySmall, color = glassSafeTextColor(MaterialTheme.colorScheme.error))
        }

        // Error by number of bands: from the finished fit, or growing while one runs
        val history = historyPoints(if (state.fitting) state.fitProgress?.history.orEmpty() else curves.history)
        if (history.isNotEmpty()) {
            Text("Error by number of bands: where more bands stop helping", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            BandHistoryChart(history, engine.placeboBands)
        }
        if (curves.ranges.isNotEmpty() && curves.ranges.first().src != null) {
            HorizontalDivider()
            TextButton(onClick = { showRanges = !showRanges }, modifier = Modifier.fillMaxWidth()) {
                Text(if (showRanges) "Hide frequency ranges" else "By frequency range")
                Icon(if (showRanges) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
            }
            AnimatedVisibility(visible = showRanges) { RangeTable(curves.ranges, hasEq = curves.filters.isNotEmpty()) }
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
        // --- A/B listening (audio/AbCard.kt): plays this fit's EQ; one self-contained insertion ---
        if (curves.filters.isNotEmpty()) {
            HorizontalDivider()
            app.squigmatch.android.audio.AbCard(
                owner = "result",
                bands = remember(curves.filters) {
                    curves.filters.map { app.squigmatch.android.eq.EqBand(it.type, it.fc, it.gain, it.q) }
                },
                preamp = curves.preamp,
                framed = false,
            )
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
    GlassCard(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        container = MaterialTheme.colorScheme.surfaceContainerLow,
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

/** Tint for an error: green under 1 dB, yellow under 2, orange above (the PC app's); deeper tones on a light surface. */
@Composable
private fun qualityColor(q: Quality): Color {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    return when (q) {
        Quality.GOOD -> if (dark) Color(0xFF7DDB8F) else Color(0xFF1E8A3E)
        Quality.FAIR -> if (dark) Color(0xFFF2D35E) else Color(0xFF8A6D00)
        Quality.POOR -> if (dark) Color(0xFFFFA45C) else Color(0xFFC25400)
    }
}

/** "before → after dB", coloured by how good the result is; just "before dB" until there is an EQ. */
@Composable
private fun ErrorTile(title: String, before: Double?, after: Double?, modifier: Modifier = Modifier) {
    if (before == null) return
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = modifier) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Text(
                if (after != null) "%.2f → %.2f dB".format(before, after) else "%.2f dB".format(before),
                style = MaterialTheme.typography.titleLarge,
                color = if (after != null) qualityColor(errorQuality(after)) else MaterialTheme.colorScheme.onSurface,
            )
            Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The average level of both curves per sound region, what the source needs, and the error left after the EQ. */
@Composable
private fun RangeTable(rows: List<RangeRow>, hasEq: Boolean) {
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
    Column(Modifier.horizontalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        RangeLine(listOf("RANGE", "HZ", "SOURCE", "TARGET", "NEEDED", "ERROR AFTER EQ"), mono, MaterialTheme.colorScheme.onSurfaceVariant)
        rows.forEach { r ->
            val err = r.err
            val errColor = if (err != null && hasEq) qualityColor(errorQuality(err)) else MaterialTheme.colorScheme.onSurface
            RangeLine(
                listOf(
                    r.name, "${hzLabel(r.lo)}–${hzLabel(r.hi)}", r.src.dbOrDash(), r.tgt.dbOrDash(),
                    r.needed.dbOrDash(), err?.let { "%.2f dB".format(it) } ?: "–",
                ),
                mono, MaterialTheme.colorScheme.onSurface, errColor,
            )
        }
    }
}

private fun Double?.dbOrDash(): String = this?.let { "%+.1f dB".format(it) } ?: "–"

@Composable
private fun RangeLine(cells: List<String>, style: androidx.compose.ui.text.TextStyle, color: Color, lastColor: Color = color) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(9, 9, 9, 9, 9, 14).forEachIndexed { i, w ->
            Text(cells[i].padEnd(w), style = style, color = if (i == cells.lastIndex) lastColor else color, maxLines = 1)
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
