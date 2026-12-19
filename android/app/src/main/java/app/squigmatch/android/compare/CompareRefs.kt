package app.squigmatch.android.compare

import app.squigmatch.shared.compare.CmpCurve
import app.squigmatch.shared.compare.CmpSeries
import app.squigmatch.shared.compare.CmpState
import app.squigmatch.shared.compare.REFERENCE_CAP

import androidx.compose.foundation.background
import app.squigmatch.android.ui.StyledSlider
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.squigmatch.android.ui.CurveList
import app.squigmatch.android.ui.theme.GlassStrip
import app.squigmatch.android.ui.theme.GlassSurface
import app.squigmatch.android.ui.theme.glassTint

// The References section (their own list, header and "Add reference target…" button) and the Tilt panel at the bottom of
// the Compare view. The maths is the engine's (compare.py: references, tilt_response_db); this is only the screen.

/** One reference: a dashed colour dot, its legend name (with the tilt), who/rig/badge, hide and remove. */
@Composable
fun ReferenceRow(
    curve: CmpCurve, series: CmpSeries?, onToggle: (Boolean) -> Unit, onRemove: () -> Unit, modifier: Modifier = Modifier,
) {
    val colour = parseHexColour(curve.colour)?.let { Color(it) } ?: MaterialTheme.colorScheme.outline
    GlassSurface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 14.dp, top = 6.dp, bottom = 6.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(14.dp).background(colour, CircleShape))
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    series?.label?.takeIf { it.isNotBlank() } ?: curve.title(), style = MaterialTheme.typography.bodyLarge, maxLines = 1,
                )
                val sub = referenceSubtitle(curve, series).ifBlank { if (!curve.loaded) "not downloaded" else "" }
                if (sub.isNotBlank()) {
                    Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
                series?.note?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            IconButton(onClick = { onToggle(!curve.hidden) }) {
                Icon(if (curve.hidden) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (curve.hidden) "Show reference" else "Hide reference")
            }
            IconButton(onClick = onRemove) { Icon(Icons.Rounded.Close, "Remove reference") }
        }
    }
}

/** The "Add reference target…" row and the pending downloads, under the references. */
@Composable
fun AddReferenceButton(state: CmpState?, pending: Int, onClick: () -> Unit) {
    val full = referencesFull(state, pending)
    GlassStrip {
        OutlinedButton(onClick = onClick, enabled = !full, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
            Text(if (full) referenceCapMessage(state?.refCap ?: REFERENCE_CAP) else "Add reference target…", Modifier.padding(start = 8.dp))
        }
    }
}

/** Pick a target curve to use as a reference (the same list as "Add target", into the separate References list). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReferenceSheet(vm: CompareViewModel, ui: CompareUi, onDismiss: () -> Unit) {
    LaunchedEffect(ui.addKind) { vm.prepareIndex(); vm.loadTargets() }
    ModalBottomSheet(
        containerColor = glassTint(BottomSheetDefaults.ContainerColor),
        contentColor = contentColorFor(BottomSheetDefaults.ContainerColor),
        onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Add a reference target", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 24.dp))
            Text(
                "References are dashed target curves behind your curves. They are separate from the curve list and stay when you clear it.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            CurveList(
                all = ui.targets, loading = ui.targetsLoading, onRetry = { vm.loadTargets(force = true) },
                onPick = { vm.addReferenceTarget(ui.addKind, it); onDismiss() },
            )
        }
    }
}

/** Tilt at the bottom of the Compare view: four sliders with their numbers and Reset. */
@Composable
fun TiltPanel(state: CmpState, onChange: (key: String, value: Double) -> Unit, onReset: () -> Unit, modifier: Modifier = Modifier) {
    GlassSurface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Tilt", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "squig.link's preference adjustments, for references and target curves",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onReset, enabled = state.tilt.active) { Text("Reset") }
            }
            TILT_FIELDS.forEach { f ->
                val range = state.tiltRanges[f.key] ?: listOf(-4.0, 4.0)
                val committed = state.tilt.value(f.key)
                var dragging by remember(f.key) { mutableStateOf<Float?>(null) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(f.title, Modifier.weight(0.28f), style = MaterialTheme.typography.bodyMedium)
                    StyledSlider(
                        value = (dragging ?: committed.toFloat()).coerceIn(range[0].toFloat(), range[1].toFloat()),
                        onValueChange = { dragging = it },
                        onValueChangeFinished = {
                            dragging?.let { onChange(f.key, snapTilt(it.toDouble(), f.step, range)) }
                            dragging = null
                        },
                        valueRange = range[0].toFloat()..range[1].toFloat(),
                        modifier = Modifier.weight(0.47f),
                    )
                    Text(
                        tiltValueText(dragging?.let { snapTilt(it.toDouble(), f.step, range) } ?: committed, f.unit),
                        Modifier.weight(0.25f), style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}
