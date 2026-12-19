package app.squigmatch.android.ui

import app.squigmatch.shared.match.Quality
import app.squigmatch.shared.match.errorQuality
import app.squigmatch.shared.match.errorTileTitle
import app.squigmatch.shared.match.hzLabel

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmChip
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmStepHeader
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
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
import app.squigmatch.shared.EngineState
import app.squigmatch.android.UiState
import app.squigmatch.android.compare.ConvertedBadge
import app.squigmatch.android.compare.LoadConverterButton
import app.squigmatch.android.chart.ChartColorStore
import app.squigmatch.shared.chart.ChartColors
import app.squigmatch.shared.chart.BandHistoryChart
import app.squigmatch.shared.chart.ChartLegend
import app.squigmatch.shared.chart.ResponseChart
import app.squigmatch.shared.chart.historyPoints
import app.squigmatch.shared.RangeRow

/** The chart's curve colours from the design tokens: the target in text colour, the source and error curves as the theme sets them. */
@Composable
fun matchChartColors(): ChartColors {
    val t = LocalSmTokens.current
    return ChartColors.fromScheme().copy(target = t.tx, source = t.sourceCurve, post = t.acText, eq = t.acText, error = t.errorCurve)
}

/**
 * The result card: the response chart with its legend, the error summary and the filter list.
 * The header has a Colours action (pick each curve's colour, kept across launches) and a Fullscreen action
 * (the chart full screen, zoomable).
 */
@Composable
fun ResultCard(state: UiState, engine: EngineState, modifier: Modifier = Modifier, onConverterChanged: () -> Unit = {}) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val curves = engine.curves
    val context = LocalContext.current
    var hidden by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    var showRanges by rememberSaveable { mutableStateOf(false) }
    var showColours by rememberSaveable { mutableStateOf(false) }
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    var overrides by remember { mutableStateOf(ChartColorStore.load(context)) }
    val dark = t.dark
    val colors = matchChartColors().withOverrides(overrides)
    val hiddenSet = hidden.toSet()
    val toggle: (String) -> Unit = { k -> hidden = if (k in hidden) hidden - k else hidden + k }

    SmPane(modifier.fillMaxWidth(), spacing = 12.dp) {
        SmStepHeader(
            "Result",
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SmButton(null, { showColours = true }, icon = Icons.Rounded.Palette, contentDescription = "Curve colours")
                    SmButton(null, { fullscreen = true }, icon = Icons.Rounded.Fullscreen, contentDescription = "Full screen chart")
                }
            },
        )
        ResponseChart(state.chart, Modifier.fillMaxWidth().height(320.dp), colors, hiddenSet)
        ChartLegend(state.chart, colors, hiddenSet, onToggle = toggle)

        // The two error tiles: over the matched range, and up to 8 kHz where the measurements are most trustworthy
        if (curves.errorBefore != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ErrorTile(errorTileTitle(curves.rangeHz), curves.errorFullBefore, curves.errorFullAfter, Modifier.weight(1f))
                ErrorTile("Error up to 8 kHz", curves.errorBefore, curves.errorAfter, Modifier.weight(1f))
            }
        }
        curves.notes.forEach { SmText(it, color = t.tx2, size = d.small, maxLines = 6) }
        if (curves.filters.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmChip("${curves.filters.size} filters")
                SmChip("Preamp %.1f dB".format(curves.preamp))
            }
        }
        AnimatedVisibility(visible = curves.warn.isNotBlank()) {
            val shape = RoundedCornerShape(d.radius)
            Column(
                Modifier.fillMaxWidth().background(t.bad.copy(alpha = 0.16f), shape).border(1.dp, t.bad.copy(alpha = 0.5f), shape).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SmText(curves.warn, maxLines = 8)
                // Rig converter: offered when an IEM measurement is blocked by a 711 / 5128 mismatch (compare/RigConverter.kt)
                if (!curves.fitOk && "no compensation curve" in curves.warn) {
                    LoadConverterButton(installed = false, onChanged = onConverterChanged)
                }
            }
        }
        if (curves.converted.isNotBlank()) ConvertedBadge(curves.converted)
        engine.problems.forEach { SmText(it, color = t.bad, size = d.small, maxLines = 6) }

        // Error by number of bands: from the finished fit, or growing while one runs
        val history = historyPoints(if (state.fitting) state.fitProgress?.history.orEmpty() else curves.history)
        if (history.isNotEmpty()) {
            SmText("Error by number of bands: where more bands stop helping", color = t.tx2, size = d.small, maxLines = 3)
            BandHistoryChart(history, engine.placeboBands)
        }
        if (curves.ranges.isNotEmpty() && curves.ranges.first().src != null) {
            SmButton(
                if (showRanges) "Hide frequency ranges" else "By frequency range", { showRanges = !showRanges },
                modifier = Modifier.fillMaxWidth(), icon = if (showRanges) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            )
            AnimatedVisibility(visible = showRanges) { RangeTable(curves.ranges, hasEq = curves.filters.isNotEmpty()) }
        }
        if (curves.filters.isNotEmpty()) {
            SmButton(
                if (showFilters) "Hide filters" else "Show filters", { showFilters = !showFilters },
                modifier = Modifier.fillMaxWidth(), icon = if (showFilters) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            )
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

/** Tint for an error: green under 1 dB, yellow under 2, orange above (the PC app's); deeper tones on a light surface. */
@Composable
private fun qualityColor(q: Quality): Color {
    val dark = LocalSmTokens.current.dark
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
    val t = LocalSmTokens.current
    val shape = RoundedCornerShape(LocalSmDensity.current.radius)
    Column(modifier.fillMaxWidth().background(t.s2, shape).border(1.dp, t.line, shape).padding(14.dp)) {
        SmText(
            if (after != null) "%.2f → %.2f dB".format(before, after) else "%.2f dB".format(before),
            color = if (after != null) qualityColor(errorQuality(after)) else t.tx, size = 18.sp, weight = FontWeight.Medium, mono = true,
        )
        SmText(title, color = t.tx2, size = LocalSmDensity.current.small, maxLines = 2)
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
