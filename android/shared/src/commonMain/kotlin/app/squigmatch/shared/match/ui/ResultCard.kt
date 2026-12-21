package app.squigmatch.shared.match.ui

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
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmStepHeader
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.chart.ChartColorStore
import app.squigmatch.shared.platform.LocalPlatformServices
import androidx.compose.foundation.layout.padding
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
 * What only the platform can add to the result card: the A/B listening card (Android), the rig-converter loader that the
 * "no compensation curve" warning offers (Android), and the badge for a converted target. A null slot is left out (the badge
 * falls back to a plain chip).
 */
class MatchResultSlots(
    /** A/B listening for this fit's EQ: the filters and the preamp. */
    val abCard: (@Composable (filters: List<app.squigmatch.shared.Filter>, preamp: Double) -> Unit)? = null,
    /** The "Load converter..." button; [onChanged] runs after a converter was installed. */
    val loadConverter: (@Composable (onChanged: () -> Unit) -> Unit)? = null,
    /** The persistent badge for a converted measurement ("converted 711→5128"). */
    val convertedBadge: (@Composable (text: String) -> Unit)? = null,
    /** Desktop output bar hooks (null on Android, where the phone has its own controls). */
    val onPushApo: ((MatchViewModel) -> Unit)? = null,
    val onSavePreset: ((MatchViewModel) -> Unit)? = null,
    val onToggleListen: ((MatchViewModel) -> Unit)? = null,
    val listenPlaying: Boolean = false,
    val listenMode: String = "eq",
    val onListenMode: ((String) -> Unit)? = null,
)

/**
 * The result card: the response chart with its legend, the error summary and the filter list.
 * The header has a Colours action (pick each curve's colour, kept across launches) and a Fullscreen action
 * (the chart full screen, zoomable).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ResultCard(
    vm: MatchViewModel, engine: EngineState, modifier: Modifier = Modifier, slots: MatchResultSlots = MatchResultSlots(),
    /** The chart's height: the phone's 320 dp, or what the wide layout has room for. */
    chartHeight: androidx.compose.ui.unit.Dp = 320.dp,
    /** Show the filter list and the frequency ranges from the start (the wide layout has the room). */
    startExpanded: Boolean = false,
    /** Tighter padding/spacing so the desktop Result pane fits cleanly at 1440×900. */
    compact: Boolean = false,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val curves = engine.curves
    val files = LocalPlatformServices.current.settings
    val colourStore = remember(files) { ChartColorStore(files.open(ChartColorStore.FILE), files.writeExecutor) }
    val chart = vm.chartData
    var hidden by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var viewMode by rememberSaveable { mutableStateOf(0) } // 0 = Filters, 1 = Stacks, 2 = APO text
    var showFilters by rememberSaveable { mutableStateOf(startExpanded) }
    var showRanges by rememberSaveable { mutableStateOf(startExpanded) }
    var showHistory by rememberSaveable { mutableStateOf(!compact) }
    var showColours by rememberSaveable { mutableStateOf(false) }
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    var overrides by remember { mutableStateOf(colourStore.load()) }
    val dark = t.dark
    val colors = matchChartColors().withOverrides(overrides)
    val hiddenSet = hidden.toSet()
    val toggle: (String) -> Unit = { k -> hidden = if (k in hidden) hidden - k else hidden + k }

    SmPane(modifier.fillMaxWidth(), contentPadding = if (compact) 10.dp else 14.dp, spacing = if (compact) 6.dp else 8.dp) {
        if (compact) {
            SmStepHeader(
                "Result",
                trailing = {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        SmSegmented(listOf("Filters", "Stacks", "APO text"), viewMode, { viewMode = it })
                        SmButton(null, { showColours = true }, icon = Icons.Rounded.Palette, contentDescription = "Curve colours")
                        SmButton(null, { fullscreen = true }, icon = Icons.Rounded.Fullscreen, contentDescription = "Full screen chart")
                    }
                },
            )
        } else {
            SmStepHeader(
                "Result",
                trailing = {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        SmButton(null, { showColours = true }, icon = Icons.Rounded.Palette, contentDescription = "Curve colours")
                        SmButton(null, { fullscreen = true }, icon = Icons.Rounded.Fullscreen, contentDescription = "Full screen chart")
                    }
                },
            )
            SmSegmented(listOf("Filters", "Stacks", "APO text"), viewMode, { viewMode = it }, Modifier.fillMaxWidth())
        }
        ChartLegend(chart, colors, hiddenSet, onToggle = toggle)
        ResponseChart(chart, Modifier.fillMaxWidth().height(chartHeight), colors, hiddenSet, animate = !vm.fitting)
        if (!compact) vm.fitSeconds?.let { if (!vm.fitting && curves.filters.isNotEmpty()) SmText("Fitted in %.1f s".format(java.util.Locale.US, it), color = t.tx2, size = d.small) }

        when (viewMode) {
            1 -> StacksView(engine)
            2 -> ApoTextView(curves.preamp, curves.filters)
            else -> {
                // Compact 7-region tiles (coloured by residual error severity)
                if (curves.ranges.isNotEmpty() && curves.ranges.first().src != null) {
                    FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp)) {
                        curves.ranges.forEach { r ->
                            val err = r.err
                            val col = if (err != null && curves.filters.isNotEmpty()) qualityColor(errorQuality(err)) else t.tx2
                            val shape = RoundedCornerShape(8.dp)
                            Column(
                                Modifier.background(t.s2, shape).border(1.dp, t.line, shape).padding(horizontal = 8.dp, vertical = 5.dp),
                            ) {
                                SmText(r.name, color = t.tx2, size = d.small)
                                SmText(
                                    err?.let { "%.2f dB".format(it) } ?: r.needed.dbOrDash(),
                                    color = col, size = d.small, weight = FontWeight.SemiBold, mono = true,
                                )
                            }
                        }
                    }
                }
                // Compact numbered filter tiles
                if (curves.filters.isNotEmpty()) {
                    FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp)) {
                        curves.filters.take(20).forEachIndexed { i, f ->
                            val shape = RoundedCornerShape(8.dp)
                            Row(
                                Modifier.background(t.s2, shape).border(1.dp, t.line, shape).padding(horizontal = 7.dp, vertical = 4.dp),
                                Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
                            ) {
                                Box(Modifier.size(18.dp).background(colors.eq, CircleShape), contentAlignment = Alignment.Center) {
                                    SmText("${i + 1}", color = colors.background, size = d.small, weight = FontWeight.Bold, mono = true)
                                }
                                SmText("${f.type} %.0f".format(f.fc), size = d.small, mono = true)
                                SmText("%+.1f".format(f.gain), color = t.tx2, size = d.small, mono = true)
                            }
                        }
                    }
                }
                curves.notes.forEach { SmText(it, color = t.tx2, size = d.small, maxLines = 6) }
                AnimatedVisibility(visible = curves.warn.isNotBlank()) {
                    val shape = RoundedCornerShape(d.radius)
                    Column(
                        Modifier.fillMaxWidth().background(t.bad.copy(alpha = 0.16f), shape).border(1.dp, t.bad.copy(alpha = 0.5f), shape).padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SmText(curves.warn, maxLines = 8)
                        if (!curves.fitOk && "no compensation curve" in curves.warn) {
                            slots.loadConverter?.invoke(vm::refreshState)
                        }
                    }
                }
                if (curves.converted.isNotBlank()) slots.convertedBadge?.invoke(curves.converted) ?: SmChip(curves.converted)
                engine.problems.forEach { SmText(it, color = t.bad, size = d.small, maxLines = 6) }

                val history = historyPoints(if (vm.fitting) vm.fit.history else curves.history)
                val hasRanges = curves.ranges.isNotEmpty() && curves.ranges.first().src != null
                val hasFilters = curves.filters.isNotEmpty()
                if (compact) {
                    if (hasRanges || hasFilters || history.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
                            if (hasRanges) SmButton(
                                if (showRanges) "Hide ranges" else "By frequency range", { showRanges = !showRanges },
                                modifier = Modifier.weight(1f), icon = if (showRanges) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                horizontalPadding = 8.dp,
                            )
                            if (hasFilters) SmButton(
                                if (showFilters) "Hide filter table" else "Show filter table", { showFilters = !showFilters },
                                modifier = Modifier.weight(1f), icon = if (showFilters) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                horizontalPadding = 8.dp,
                            )
                            if (history.isNotEmpty()) SmButton(
                                if (showHistory) "Hide error chart" else "Error by bands", { showHistory = !showHistory },
                                modifier = Modifier.weight(1f), icon = if (showHistory) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                horizontalPadding = 8.dp,
                            )
                        }
                        if (history.isNotEmpty()) AnimatedVisibility(visible = showHistory) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                SmText("Error by number of bands: where more bands stop helping", color = t.tx2, size = d.small, maxLines = 3)
                                BandHistoryChart(history, engine.placeboBands)
                            }
                        }
                        if (hasRanges) AnimatedVisibility(visible = showRanges) { RangeTable(curves.ranges, hasEq = hasFilters) }
                        if (hasFilters) AnimatedVisibility(visible = showFilters) {
                            Column(Modifier.horizontalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                FilterRow("#", "Type", "Hz", "Gain", "Q", "Role", header = true)
                                curves.filters.forEachIndexed { i, f ->
                                    FilterRow("${i + 1}", f.type, "%.0f".format(f.fc), "%+.2f".format(f.gain), "%.2f".format(f.q), f.role)
                                }
                            }
                        }
                    }
                } else {
                    if (history.isNotEmpty()) {
                        SmText("Error by number of bands: where more bands stop helping", color = t.tx2, size = d.small, maxLines = 3)
                        BandHistoryChart(history, engine.placeboBands)
                    }
                    if (hasRanges) {
                        SmButton(
                            if (showRanges) "Hide frequency ranges" else "By frequency range", { showRanges = !showRanges },
                            modifier = Modifier.fillMaxWidth(), icon = if (showRanges) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        )
                        AnimatedVisibility(visible = showRanges) { RangeTable(curves.ranges, hasEq = hasFilters) }
                    }
                    if (hasFilters) {
                        SmButton(
                            if (showFilters) "Hide filter table" else "Show filter table", { showFilters = !showFilters },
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
                }
            }
        }
        // A/B listening (Android's own card): plays this fit's EQ
        if (curves.filters.isNotEmpty()) slots.abCard?.invoke(curves.filters, curves.preamp)
    }

    if (showColours) {
        CurveColourSheet(
            colors = colors,
            overrides = overrides,
            dark = dark,
            onChange = {
                overrides = it
                colourStore.save(it)
            },
            onDismiss = { showColours = false },
        )
    }
    if (fullscreen) {
        FullscreenChart(
            data = chart,
            colors = colors,
            hidden = hiddenSet,
            onToggle = toggle,
            onDismiss = { fullscreen = false },
            animate = !vm.fitting,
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
    val t = LocalSmTokens.current
    Column(Modifier.horizontalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        RangeLine(listOf("RANGE", "HZ", "SOURCE", "TARGET", "NEEDED", "ERROR AFTER EQ"), t.tx2)
        rows.forEach { r ->
            val err = r.err
            val errColor = if (err != null && hasEq) qualityColor(errorQuality(err)) else t.tx
            RangeLine(
                listOf(
                    r.name, "${hzLabel(r.lo)}\u2013${hzLabel(r.hi)}", r.src.dbOrDash(), r.tgt.dbOrDash(),
                    r.needed.dbOrDash(), err?.let { "%.2f dB".format(it) } ?: "\u2013",
                ),
                t.tx, errColor,
            )
        }
    }
}

@Composable
private fun StacksView(engine: EngineState) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val shape = RoundedCornerShape(d.radius)
    Column(Modifier.fillMaxWidth().background(t.s2, shape).border(1.dp, t.line, shape).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("Source" to engine.side("source"), "Target" to engine.side("target")).forEach { (label, side) ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SmText("$label (${side.stack.size.coerceAtLeast(if (side.loaded) 1 else 0)})", weight = FontWeight.SemiBold, size = d.small)
                if (side.stack.isNotEmpty()) {
                    side.stack.forEach { m -> SmText("• ${m.name} (${m.rig})", color = t.tx2, size = d.small) }
                } else {
                    SmText(side.describe.ifBlank { "None loaded" }, color = t.tx2, size = d.small)
                }
            }
        }
    }
}

@Composable
private fun ApoTextView(preamp: Double, filters: List<app.squigmatch.shared.Filter>) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val shape = RoundedCornerShape(d.radius)
    val text = remember(preamp, filters) {
        if (filters.isEmpty()) "Fit an EQ first to preview Equalizer APO text."
        else buildString {
            appendLine("Preamp: %.1f dB".format(java.util.Locale.US, preamp))
            filters.forEachIndexed { i, f ->
                appendLine("Filter ${i + 1}: ON ${f.type} Fc %.0f Hz Gain %.2f dB Q %.2f".format(java.util.Locale.US, f.fc, f.gain, f.q))
            }
        }.trimEnd()
    }
    Column(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).background(t.s2, shape).border(1.dp, t.line, shape).padding(12.dp)) {
        SmText(text, size = d.small, mono = true, maxLines = 120)
    }
}

private fun Double?.dbOrDash(): String = this?.let { "%+.1f dB".format(it) } ?: "\u2013"

@Composable
private fun RangeLine(cells: List<String>, color: Color, lastColor: Color = color) {
    val d = LocalSmDensity.current
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(9, 9, 9, 9, 9, 14).forEachIndexed { i, w ->
            SmText(cells[i].padEnd(w), color = if (i == cells.lastIndex) lastColor else color, size = d.small, mono = true, maxLines = 1)
        }
    }
}

@Composable
private fun FilterRow(n: String, type: String, hz: String, gain: String, q: String, role: String, header: Boolean = false) {
    val t = LocalSmTokens.current
    val color = if (header) t.tx2 else t.tx
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(n to 3, type to 4, hz to 7, gain to 7, q to 6, role to 11).forEach { (text, w) ->
            SmText(text.padEnd(w), color = color, mono = true, maxLines = 1)
        }
    }
}
