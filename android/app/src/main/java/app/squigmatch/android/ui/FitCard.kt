package app.squigmatch.android.ui

import app.squigmatch.shared.match.bandBoxMax
import app.squigmatch.shared.match.valueOf
import app.squigmatch.shared.match.FitRanges
import app.squigmatch.shared.match.LimitField
import app.squigmatch.shared.match.bandChipEnabled
import app.squigmatch.shared.match.canFit
import app.squigmatch.shared.match.deviceLabel
import app.squigmatch.shared.match.deviceName
import app.squigmatch.shared.match.deviceOptions
import app.squigmatch.shared.match.fitButtonLabel
import app.squigmatch.shared.match.limitRange
import app.squigmatch.shared.match.lockedBy
import app.squigmatch.shared.match.lockedHint
import app.squigmatch.shared.match.maxOutCaption
import app.squigmatch.shared.match.sliderSteps

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.android.MainViewModel
import app.squigmatch.android.SOURCE
import app.squigmatch.android.TARGET
import app.squigmatch.android.UiState
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.ui.components.SmBandPicker
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmDeviceCard
import app.squigmatch.shared.ui.components.SmDropdown
import app.squigmatch.shared.ui.components.SmFloatingBar
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmSlider
import app.squigmatch.shared.ui.components.SmStepHeader
import app.squigmatch.shared.ui.components.SmSwitchRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens

private val LEVEL_MATCH = listOf("average" to "Average 300 Hz – 3 kHz", "frequency" to "At a frequency")

/**
 * Step 3, Fit settings: how the EQ is built. Every setting is on the card (nothing is folded away or in a menu): the
 * device, the bands, Max out, the limits (a field a device decides is dashed, with a lock), the switches, level match and
 * rig compensation. See [ShapeCard] for the preferences on top of the target.
 */
@Composable
fun FitCard(state: UiState, engine: EngineState, vm: MainViewModel, modifier: Modifier = Modifier) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val set = engine.settings
    val placebo = set.nBands > engine.placeboBands
    SmPane(modifier.fillMaxWidth(), spacing = 12.dp) {
        SmStepHeader("Fit settings", step = 3)

        // The device: its card when one is connected, and the choice of device.
        if (engine.connected != null) {
            SmDeviceCard(
                name = engine.connected!!, via = "connected",
                detail = "Up to ${set.bandCap} bands" + if (set.locked.isNotEmpty()) " · limits set by the device" else "",
            )
        }
        SmDropdown(
            value = deviceLabel(set.device, engine.connected), options = deviceOptions(engine.devices, engine.connected),
            optionLabel = { it }, onSelect = { vm.setDevice(deviceName(it)) }, label = "Device", modifier = Modifier.fillMaxWidth(),
        )

        // Bands: the number, a box to type one (1 to 100), and the presets
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                SmText("Bands", color = t.tx2, size = d.small)
                SmText("${set.nBands}", color = if (placebo) t.warn else t.acText, size = 28.sp, weight = FontWeight.Medium, mono = true)
            }
            SmRangeField(
                set.nBands.toDouble(), FitRanges.MIN_BANDS.toDouble()..bandBoxMax(set.maxBands, set.bandCap).toDouble(),
                onCommit = { vm.setBands(it.toInt()) }, modifier = Modifier.width(112.dp), unit = "bands",
            )
        }
        SmBandPicker(
            engine.presets, set.nBands, vm::setBands,
            enabled = { bandChipEnabled(it, set.bandCap) }, placebo = { it > engine.placeboBands },
        )
        SmText(
            "Beyond about 10 to 20 bands you fit measurement noise, not sound. Up to ${set.maxBands} allowed anyway.",
            color = t.tx2, size = d.small, maxLines = 3,
        )
        AnimatedVisibility(visible = engine.placebo.isNotBlank()) { SmText(engine.placebo, color = t.warn, size = d.small, maxLines = 4) }

        SmSwitchRow(
            "Max out", set.maxOut, vm::setMaxOut,
            hint = "Follow the target as closely as the device allows: the most gain and Q it has, no soft limits.",
        )
        AnimatedVisibility(visible = set.maxOut) { SmText(maxOutCaption(set.effectiveLimits), color = t.tx2, size = d.small, maxLines = 4) }

        // The limits of the fit, in pairs. With Max out on they show what the fit really uses and can't be edited.
        AdvancedLimits(engine, vm)

        SmSwitchRow(
            "Shelf filters",
            set.useShelves, vm::setShelves, enabled = !set.shelvesLocked,
            hint = if (set.shelvesLocked) "${lockedHint(set.locked["shelves"] ?: set.device)}: it doesn't have both low and high shelves." else "Use low and high shelves where they help.",
        )
        SmSwitchRow("Smooth first", set.smoothing, vm::setSmoothing, hint = "1/24 octave, widening to 1/3 octave above 5 kHz (1/48 to 1/12 with Max out).")
        SmSwitchRow("Weight by reviewer agreement", set.agreement, vm::setAgreement, hint = "With stacked measurements, trust frequencies where reviewers agree more.")

        // Level match and rig compensation
        SmDropdown(
            value = LEVEL_MATCH.first { it.first == set.normMode }.second, options = LEVEL_MATCH, optionLabel = { it.second },
            onSelect = { vm.setNormMode(it.first) }, label = "Level match", modifier = Modifier.fillMaxWidth(),
        )
        AnimatedVisibility(visible = set.normMode == "frequency") {
            SmRangeField(
                set.normHz.toDouble(), FitRanges.NORM_HZ, onCommit = { vm.setNormHz(it.toInt()) },
                label = "Level match at", unit = "Hz", modifier = Modifier.fillMaxWidth(),
            )
        }
        if (state.kind == "iem") {
            SmSwitchRow("711 ↔ 5128 compensation", set.rigComp, vm::setRigComp, hint = "Correct for the difference between the two IEM measurement rigs (approximate).")
        }
    }
}

/**
 * Step 4, Shape the target: the preferences (tilt, bass, treble, ear gain) on top of the target, and whether they are
 * extra filters or fitted into the target.
 */
@Composable
fun ShapeCard(engine: EngineState, vm: MainViewModel, modifier: Modifier = Modifier) {
    val t = LocalSmTokens.current
    val set = engine.settings
    SmPane(modifier.fillMaxWidth(), spacing = 8.dp) {
        SmStepHeader(
            "Shape the target", step = 4,
            trailing = { SmButton("Reset", vm::resetPrefs, enabled = set.prefs != app.squigmatch.shared.Prefs()) },
        )
        SmText("On top of the target.", color = t.tx2, size = LocalSmDensity.current.small)
        PrefSlider("Tilt", "dB/oct", set.prefs.tilt, FitRanges.TILT, 0.1, 2, "Pivots around 1 kHz") { vm.setPref("tilt", it) }
        PrefSlider("Bass", "dB", set.prefs.bass, FitRanges.BASS, 0.5, 1, "Low shelf at 105 Hz") { vm.setPref("bass", it) }
        PrefSlider("Treble", "dB", set.prefs.treble, FitRanges.TREBLE, 0.5, 1, "High shelf at 4.5 kHz") { vm.setPref("treble", it) }
        PrefSlider("Ear gain", "dB", set.prefs.eargain, FitRanges.EAR_GAIN, 0.5, 1, "Peak at 2.75 kHz") { vm.setPref("eargain", it) }
        SmSwitchRow(
            "Add as separate filters", set.layerPrefs, vm::setLayer,
            hint = "On: preferences are extra filters, so they change instantly (up to 7 filters). Off: they're fitted into the target, using the fit's bands; changing them needs a re-fit.",
        )
    }
}

/**
 * The Fit action, floating above the bottom bar: "Fit EQ" when both sides are chosen (else what is missing), the result
 * so far, and while a fit runs its progress and Stop.
 */
@Composable
fun FitFloatingBar(state: UiState, engine: EngineState, vm: MainViewModel, modifier: Modifier = Modifier) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val set = engine.settings
    val ready = canFit(
        engine.side(SOURCE).loaded, engine.side(TARGET).loaded, set.targetCurve != null, state.indexReady, state.fitting,
    )
    SmFloatingBar(modifier) {
        if (state.fitting) {
            val p = state.fitProgress
            val total = p?.total ?: 0
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                SmText("Fitting…", weight = FontWeight.SemiBold)
                if (p != null && total > 0) LinearProgressIndicator(progress = { (p.bands.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            SmButton("Stop", vm::stop, icon = Icons.Rounded.Stop)
        } else {
            val curves = engine.curves
            val after = curves.errorFullAfter
            Column(Modifier.weight(1f)) {
                when {
                    !state.indexReady -> SmText("Waiting for the database…", color = t.tx2, size = d.small, maxLines = 2)
                    !ready -> SmText("Pick a source and a target above to fit.", color = t.tx2, size = d.small, maxLines = 2)
                    after != null && curves.filters.isNotEmpty() -> {
                        SmText("%.2f dB".format(after), color = t.acText, weight = FontWeight.SemiBold, mono = true)
                        SmText("error · ${curves.filters.size} filters", color = t.tx2, size = d.small)
                    }
                    else -> SmText("Ready to fit", color = t.tx2, size = d.small)
                }
            }
            SmButton(
                fitButtonLabel(set.nBands, engine.placeboBands), vm::fit, enabled = ready, kind = SmButtonKind.Primary,
                icon = Icons.Rounded.AutoFixHigh, textSize = 15.sp, modifier = Modifier.height(44.dp),
            )
        }
    }
}

/** The seven limits in pairs, as in the PC app. With Max out on they show what the fit really uses and can't be edited. */
@Composable
private fun AdvancedLimits(engine: EngineState, vm: MainViewModel) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val set = engine.settings
    val shown = if (set.maxOut) set.effectiveLimits else set.limits
    var anyLocked = false
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LimitField.entries.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { f ->
                    val by = lockedBy(set, f)?.takeIf { !set.maxOut }
                    if (by != null) anyLocked = true
                    SmRangeField(
                        shown.valueOf(f), limitRange(f, set.limitBounds), onCommit = { vm.setLimit(f, it) },
                        label = f.label, decimals = if (f.integer) 0 else 1, unit = f.unit,
                        enabled = !set.maxOut, lockedBy = by, modifier = Modifier.weight(1f),
                    )
                }
                if (pair.size == 1) Box(Modifier.weight(1f)) {}
            }
        }
        if (anyLocked) SmText("A dashed field with a lock is set by the device: ${lockedHint(set.device).removePrefix("Set by ")}.", color = t.tx2, size = d.small, maxLines = 2)
        SmText(
            "Measurements are less reliable in the treble, so errors above Trust less above count for less. " +
                "The treble boost cap is the most a boost above 10 kHz may rise over the EQ's mid level.",
            color = t.tx2, size = d.small, maxLines = 5,
        )
        if (set.maxOut) SmText("Max out is on: these are the values the fit uses.", color = t.warn, size = d.small)
    }
}

/** Shows the dragged value live, tells the engine only when the finger lifts or a typed value is committed. */
@Composable
private fun PrefSlider(
    label: String, unit: String, value: Double, range: ClosedFloatingPointRange<Double>, step: Double, decimals: Int,
    hint: String, onCommit: (Double) -> Unit,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    var drag by remember { mutableFloatStateOf(Float.NaN) }
    val shown = if (drag.isNaN()) value.toFloat() else drag
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                SmText(label)
                SmText(hint, color = t.tx2, size = d.small, maxLines = 2)
            }
            SmRangeField(shown.toDouble(), range, onCommit = onCommit, decimals = decimals, unit = unit, modifier = Modifier.width(132.dp))
        }
        SmSlider(
            value = shown,
            onValueChange = { drag = it },
            onValueChangeFinished = {
                if (!drag.isNaN()) onCommit(Math.round(Math.round(drag / step) * step * 100) / 100.0)
                drag = Float.NaN
            },
            modifier = Modifier.fillMaxWidth(),
            valueRange = range.start.toFloat()..range.endInclusive.toFloat(),
            origin = 0f, steps = sliderSteps(range, step), contentDescription = label,
        )
    }
}
