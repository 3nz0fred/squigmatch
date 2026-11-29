package app.squigmatch.android.ui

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.squigmatch.android.EngineState
import app.squigmatch.android.MainViewModel
import app.squigmatch.android.UiState

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FitCard(state: UiState, engine: EngineState, vm: MainViewModel, modifier: Modifier = Modifier) {
    val set = engine.settings
    SectionCard(title = "Fit", subtitle = "How the EQ is built", modifier = modifier, container = MaterialTheme.colorScheme.surfaceContainer) {
        // Bands
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${set.nBands}", style = MaterialTheme.typography.displayMedium, color = MaterialTheme.colorScheme.primary)
            Text("bands", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(ButtonGroupGap), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            engine.presets.forEach { n ->
                val placebo = n > engine.placeboBands
                ToggleButton(
                    checked = set.nBands == n,
                    onCheckedChange = { vm.setBands(n) },
                    colors = if (placebo) ToggleButtonDefaults.colors(checkedContainerColor = MaterialTheme.colorScheme.tertiary, checkedContentColor = MaterialTheme.colorScheme.onTertiary, containerColor = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer) else ToggleButtonDefaults.colors(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("$n") }
            }
        }
        AnimatedVisibility(visible = engine.placebo.isNotBlank()) {
            Text(engine.placebo, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
        }

        DropdownField(
            label = "Device",
            value = set.device,
            options = engine.devices,
            optionLabel = { it },
            onSelect = { vm.setDevice(it) },
            modifier = Modifier.fillMaxWidth(),
        )

        SwitchRow("Shelf filters", "Use low and high shelves where they help.", set.useShelves, vm::setShelves)
        SwitchRow(
            "Max out", "Follow the target as closely as the device allows: full range, most gain and Q.",
            set.maxOut, vm::setMaxOut,
        )

        HorizontalDivider()
        Text("Your preferences", style = MaterialTheme.typography.titleMedium)
        PrefSlider("Tilt", "dB/oct", set.prefs.tilt, -2f..2f, 39, 1) { vm.setPref("tilt", it) }
        PrefSlider("Bass", "dB", set.prefs.bass, -12f..12f, 0, 1) { vm.setPref("bass", it) }
        PrefSlider("Treble", "dB", set.prefs.treble, -12f..12f, 0, 1) { vm.setPref("treble", it) }
        PrefSlider("Ear gain", "dB", set.prefs.eargain, -10f..10f, 39, 1) { vm.setPref("eargain", it) }
        SwitchRow("Add as separate filters", "Keep the preferences as their own filters instead of blending them into the fit.", set.layerPrefs, vm::setLayer)

        AnimatedVisibility(visible = state.fitting) {
            val p = state.fitProgress
            val total = p?.total ?: 0
            if (p != null && total > 0) {
                LinearWavyProgressIndicator(progress = { (p.bands.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        Button(
            onClick = vm::fit,
            enabled = !state.fitting && state.indexReady,
            modifier = Modifier.fillMaxWidth().heightIn(min = ButtonDefaults.LargeContainerHeight),
            contentPadding = ButtonDefaults.contentPaddingFor(ButtonDefaults.LargeContainerHeight),
        ) {
            Icon(Icons.Rounded.AutoFixHigh, null, Modifier.size(ButtonDefaults.iconSizeFor(ButtonDefaults.LargeContainerHeight)))
            Text("Fit EQ", Modifier.padding(start = ButtonDefaults.iconSpacingFor(ButtonDefaults.LargeContainerHeight)), style = MaterialTheme.typography.titleMedium)
        }
        AnimatedVisibility(visible = state.fitting) {
            FilledTonalButton(onClick = vm::stop, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Icon(Icons.Rounded.Stop, null, Modifier.size(ButtonDefaults.IconSize))
                Text("Stop", Modifier.padding(start = ButtonDefaults.IconSpacing))
            }
        }
    }
}

private val ButtonGroupGap = 2.dp

@Composable
private fun SwitchRow(title: String, support: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(support, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** Shows the dragged value live, tells the engine only when the finger lifts. */
@Composable
private fun PrefSlider(
    label: String, unit: String, value: Double, range: ClosedFloatingPointRange<Float>, steps: Int, decimals: Int,
    onCommit: (Double) -> Unit,
) {
    var drag by remember { mutableFloatStateOf(Float.NaN) }
    val shown = if (drag.isNaN()) value.toFloat() else drag
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text("%+.${decimals}f %s".format(shown, unit), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = shown,
            onValueChange = { drag = it },
            onValueChangeFinished = {
                if (!drag.isNaN()) onCommit(drag.toDouble())
                drag = Float.NaN
            },
            valueRange = range,
            steps = if (steps == 0) (range.endInclusive - range.start).toInt() - 1 else steps,
        )
    }
}
