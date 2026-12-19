package app.squigmatch.android.ui

import androidx.compose.ui.graphics.RectangleShape
import app.squigmatch.android.ui.theme.BarEdge
import app.squigmatch.android.ui.theme.GlassSurface
import app.squigmatch.android.ui.theme.LocalStyle
import app.squigmatch.android.ui.theme.SheenButton
import app.squigmatch.android.ui.theme.glassSafeTextColor
import app.squigmatch.android.ui.theme.isGlass
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.squigmatch.android.EngineState
import app.squigmatch.android.MainViewModel
import app.squigmatch.android.SOURCE
import app.squigmatch.android.Settings
import app.squigmatch.android.TARGET
import app.squigmatch.android.UiState

private val LEVEL_MATCH = listOf("average" to "Average 300 Hz – 3 kHz", "frequency" to "At a frequency")

/**
 * Step 2: how the EQ is built. The essentials stay in view (bands, device, Max out); everything
 * else is under "More options", closed at first, with a badge when something there differs from [baseline].
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FitCard(state: UiState, engine: EngineState, vm: MainViewModel, baseline: Settings, modifier: Modifier = Modifier) {
    val set = engine.settings
    val placebo = set.nBands > engine.placeboBands
    var advanced by rememberSaveable { mutableStateOf(false) }
    var more by rememberSaveable { mutableStateOf(false) }
    val changed = changedMoreOptions(set.copy(useShelves = set.shelvesWish, limits = set.wish.limits), baseline)
    SectionCard(title = "Fit", subtitle = "How the EQ is built", modifier = modifier, container = MaterialTheme.colorScheme.surfaceContainer) {
        // Bands: a big number, a box to type one (1 to 100), and the presets
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "${set.nBands}", style = MaterialTheme.typography.displayMedium,
                color = glassSafeTextColor(if (placebo) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary),
            )
            Text("bands", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp).weight(1f))
            NumberField(
                "Bands", set.nBands.toDouble(), FitRanges.MIN_BANDS.toDouble()..bandBoxMax(set.maxBands, set.bandCap).toDouble(),
                onCommit = { vm.setBands(it.toInt()) }, modifier = Modifier.width(112.dp),
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(ButtonGroupGap), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            engine.presets.forEach { n ->
                val isPlacebo = n > engine.placeboBands
                ToggleButton(
                    checked = set.nBands == n,
                    onCheckedChange = { vm.setBands(n) },
                    enabled = bandChipEnabled(n, set.bandCap),
                    colors = if (isPlacebo) ToggleButtonDefaults.colors(checkedContainerColor = MaterialTheme.colorScheme.tertiary, checkedContentColor = MaterialTheme.colorScheme.onTertiary, containerColor = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer) else ToggleButtonDefaults.colors(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("$n") }
            }
        }
        Text(
            "Beyond about 10 to 20 bands you fit measurement noise, not sound. Up to ${set.maxBands} allowed anyway.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        AnimatedVisibility(visible = engine.placebo.isNotBlank()) {
            Text(engine.placebo, style = MaterialTheme.typography.bodySmall, color = glassSafeTextColor(MaterialTheme.colorScheme.tertiary))
        }

        DropdownField(
            label = "Device",
            value = deviceLabel(set.device, engine.connected),
            options = deviceOptions(engine.devices, engine.connected),
            optionLabel = { it },
            onSelect = { vm.setDevice(deviceName(it)) },
            modifier = Modifier.fillMaxWidth(),
        )
        SwitchRow(
            "Max out", "Follow the target as closely as the device allows: the most gain and Q it has, no soft limits.",
            set.maxOut, vm::setMaxOut,
        )
        AnimatedVisibility(visible = set.maxOut) {
            Text(maxOutCaption(set.effectiveLimits), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        HorizontalDivider()
        TextButton(onClick = { more = !more }, modifier = Modifier.fillMaxWidth()) {
            Text("More options")
            if (changed.isNotEmpty()) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.padding(start = 8.dp)) {
                    Text(
                        "changed", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            Icon(if (more) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
        }
        if (changed.isNotEmpty() && !more) {
            Text(
                changed.joinToString(", "), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AnimatedVisibility(visible = more) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SwitchRow(
                    "Shelf filters",
                    if (set.shelvesLocked) "${lockedHint(set.locked["shelves"] ?: set.device)}: it doesn't have both low and high shelves." else "Use low and high shelves where they help.",
                    set.useShelves, vm::setShelves, enabled = !set.shelvesLocked,
                )
                SwitchRow("Smooth first", "1/24 octave, widening to 1/3 octave above 5 kHz (1/48 to 1/12 with Max out).", set.smoothing, vm::setSmoothing)
                SwitchRow("Weight by reviewer agreement", "With stacked measurements, trust frequencies where reviewers agree more.", set.agreement, vm::setAgreement)

                // Level match and rig compensation
                DropdownField(
                    label = "Level match",
                    value = LEVEL_MATCH.first { it.first == set.normMode }.second,
                    options = LEVEL_MATCH,
                    optionLabel = { it.second },
                    onSelect = { vm.setNormMode(it.first) },
                    modifier = Modifier.fillMaxWidth(),
                )
                AnimatedVisibility(visible = set.normMode == "frequency") {
                    NumberField(
                        "Level match at", set.normHz.toDouble(), FitRanges.NORM_HZ, onCommit = { vm.setNormHz(it.toInt()) },
                        unit = " Hz", modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (state.kind == "iem") {
                    SwitchRow("711 ↔ 5128 compensation", "Correct for the difference between the two IEM measurement rigs (approximate).", set.rigComp, vm::setRigComp)
                }

                // Advanced: the limits of the fit
                TextButton(onClick = { advanced = !advanced }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (advanced) "Hide advanced" else "Advanced")
                    Icon(if (advanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                }
                AnimatedVisibility(visible = advanced) { AdvancedLimits(engine, vm) }

                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Your preferences", style = MaterialTheme.typography.titleMedium)
                        Text("On top of the target.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = vm::resetPrefs, enabled = set.prefs != app.squigmatch.android.Prefs()) { Text("Reset") }
                }
                PrefSlider("Tilt", "dB/oct", set.prefs.tilt, FitRanges.TILT, 0.1, 2, "Pivots around 1 kHz") { vm.setPref("tilt", it) }
                PrefSlider("Bass", "dB", set.prefs.bass, FitRanges.BASS, 0.5, 1, "Low shelf at 105 Hz") { vm.setPref("bass", it) }
                PrefSlider("Treble", "dB", set.prefs.treble, FitRanges.TREBLE, 0.5, 1, "High shelf at 4.5 kHz") { vm.setPref("treble", it) }
                PrefSlider("Ear gain", "dB", set.prefs.eargain, FitRanges.EAR_GAIN, 0.5, 1, "Peak at 2.75 kHz") { vm.setPref("eargain", it) }
                SwitchRow(
                    "Add as separate filters",
                    "On: preferences are extra filters, so they change instantly (up to 7 filters). Off: they're fitted into the target, using the fit's bands; changing them needs a re-fit.",
                    set.layerPrefs, vm::setLayer,
                )
            }
        }
    }
}

/**
 * The Fit action, pinned above the bottom bar: "Fit EQ" when both sides are chosen (else what is missing), and
 * while a fit runs its progress and Stop.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FitBar(state: UiState, engine: EngineState, vm: MainViewModel, modifier: Modifier = Modifier) {
    val set = engine.settings
    val ready = canFit(
        engine.side(SOURCE).loaded, engine.side(TARGET).loaded, set.targetCurve != null, state.indexReady, state.fitting,
    )
    val bar: @Composable () -> Unit = {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // Normal Material 3 buttons (40dp); while fitting, a slim progress line sits between Fit and Stop.
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                SheenButton(onClick = vm::fit, enabled = ready, modifier = if (state.fitting) Modifier else Modifier.weight(1f)) {
                    Icon(Icons.Rounded.AutoFixHigh, null, Modifier.size(ButtonDefaults.IconSize))
                    Text(
                        if (state.fitting) "Fitting…" else fitButtonLabel(set.nBands, engine.placeboBands),
                        Modifier.padding(start = ButtonDefaults.IconSpacing),
                    )
                }
                if (state.fitting) {
                    val p = state.fitProgress
                    val total = p?.total ?: 0
                    Box(Modifier.weight(1f)) {
                        if (p != null && total > 0) {
                            LinearProgressIndicator(progress = { (p.bands.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                    OutlinedButton(onClick = vm::stop) {
                        Icon(Icons.Rounded.Stop, null, Modifier.size(ButtonDefaults.IconSize))
                        Text("Stop", Modifier.padding(start = ButtonDefaults.IconSpacing))
                    }
                }
            }
            if (!ready && !state.fitting) {
                Text(
                    if (!state.indexReady) "Waiting for the database…" else "Pick a source and a target above to fit.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    if (LocalStyle.current.isGlass) GlassSurface(shape = RectangleShape, barEdge = BarEdge.Top, modifier = modifier.fillMaxWidth(), content = bar)
    else Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 3.dp, modifier = modifier.fillMaxWidth(), content = bar)
}

private val ButtonGroupGap = 2.dp

/** The seven limits in pairs, as in the PC app. With Max out on they show what the fit really uses and can't be edited. */
@Composable
private fun AdvancedLimits(engine: EngineState, vm: MainViewModel) {
    val set = engine.settings
    val shown = if (set.maxOut) set.effectiveLimits else set.limits
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LimitField.entries.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { f ->
                    val by = lockedBy(set, f)
                    NumberField(
                        f.label, shown.valueOf(f), limitRange(f, set.limitBounds), onCommit = { vm.setLimit(f, it) },
                        decimals = if (f.integer) 0 else 1, unit = f.unit, enabled = !set.maxOut && by == null,
                        supporting = by?.takeIf { !set.maxOut }?.let(::lockedHint), modifier = Modifier.weight(1f),
                    )
                }
                if (pair.size == 1) Column(Modifier.weight(1f)) {}
            }
        }
        Text(
            "Measurements are less reliable in the treble, so errors above Trust less above count for less. " +
                "The treble boost cap is the most a boost above 10 kHz may rise over the EQ's mid level.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (set.maxOut) {
            Text("Max out is on: these are the values the fit uses.", style = MaterialTheme.typography.bodySmall, color = glassSafeTextColor(MaterialTheme.colorScheme.tertiary))
        }
    }
}

@Composable
private fun SwitchRow(title: String, support: String, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(support, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        StyledSwitch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

/** Shows the dragged value live, tells the engine only when the finger lifts or a typed value is committed. */
@Composable
private fun PrefSlider(
    label: String, unit: String, value: Double, range: ClosedFloatingPointRange<Double>, step: Double, decimals: Int,
    hint: String, onCommit: (Double) -> Unit,
) {
    var drag by remember { mutableFloatStateOf(Float.NaN) }
    val shown = if (drag.isNaN()) value.toFloat() else drag
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyLarge)
                Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            NumberField(unit, shown.toDouble(), range, onCommit = onCommit, decimals = decimals, modifier = Modifier.width(132.dp))
        }
        StyledSlider(
            value = shown,
            onValueChange = { drag = it },
            onValueChangeFinished = {
                if (!drag.isNaN()) onCommit(Math.round(Math.round(drag / step) * step * 100) / 100.0)
                drag = Float.NaN
            },
            valueRange = range.start.toFloat()..range.endInclusive.toFloat(),
            steps = sliderSteps(range, step),
        )
    }
}
