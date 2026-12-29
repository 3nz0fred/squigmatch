package app.squigmatch.shared.match.ui

import app.squigmatch.shared.match.bandBoxMax
import app.squigmatch.shared.match.valueOf
import app.squigmatch.shared.match.FitRanges
import app.squigmatch.shared.match.LimitField
import app.squigmatch.shared.match.bandChipEnabled
import app.squigmatch.shared.match.deviceLabel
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
import app.squigmatch.shared.match.sendToLabel
import app.squigmatch.shared.match.hzLabel
import app.squigmatch.shared.ui.components.SmTooltipLayer
import app.squigmatch.shared.ui.components.SmSegmented
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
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
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.Side
import app.squigmatch.shared.ui.components.SmRangeField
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

private val FIT_HELP = listOf(
    "Max out: follow the target as closely as the device allows, with the most gain and Q it has and no soft limits.",
    "Trust less above: measurements are less reliable in the treble, so errors above this count for less.",
    "Treble boost cap: the most a boost above 10 kHz may rise over the EQ's mid level.",
    "Shelf filters: use low and high shelves where they help.",
    "Smooth first: 1/24 octave, widening to 1/3 octave above 5 kHz (1/48 to 1/12 with Max out).",
    "Weight by reviewer agreement: with stacked measurements, trust frequencies where reviewers agree more.",
)

private val LEVEL_MATCH = listOf("average" to "Average 300 Hz – 3 kHz", "frequency" to "At a frequency")

/**
 * Step 3, Measurement: level match, rig compensation, and (on desktop) quick Library / Converter / Re-index controls.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun MeasurementCard(
    vm: MatchViewModel,
    engine: EngineState,
    modifier: Modifier = Modifier,
    onLibrary: (() -> Unit)? = null,
    loadConverter: (@Composable (onChanged: () -> Unit) -> Unit)? = null,
    showReindex: Boolean = false,
) {
    val set = engine.settings
    val compact = LocalSmDensity.current.target < 48.dp
    SmPane(modifier.fillMaxWidth(), contentPadding = if (compact) 10.dp else 14.dp, spacing = if (compact) 6.dp else 8.dp) {
        SmStepHeader(
            "Measurement", step = 3,
            trailing = if (showReindex) {
                { SmButton(null, vm::reindex, enabled = vm.canReindex, icon = Icons.Rounded.Refresh, tooltip = "Re-index", contentDescription = "Re-index") }
            } else null,
        )
        if (compact) {
            // desktop: both choices in sight; the second says the frequency it matches at
            SmText("Level match", color = LocalSmTokens.current.tx2, size = LocalSmDensity.current.small)
            val at = if (set.normHz >= 1000) "${hzLabel(set.normHz.toDouble()).removeSuffix("k")} kHz" else "${set.normHz} Hz"
            SmSegmented(
                listOf("Average 300 Hz – 3 kHz", "At $at"), LEVEL_MATCH.indexOfFirst { it.first == set.normMode }.coerceAtLeast(0),
                { vm.setNormMode(LEVEL_MATCH[it].first) }, Modifier.fillMaxWidth(),
            )
        } else {
            SmDropdown(
                value = LEVEL_MATCH.first { it.first == set.normMode }.second, options = LEVEL_MATCH, optionLabel = { it.second },
                onSelect = { vm.setNormMode(it.first) }, label = "Level match", modifier = Modifier.fillMaxWidth(),
            )
        }
        AnimatedVisibility(visible = set.normMode == "frequency") {
            SmRangeField(
                set.normHz.toDouble(), FitRanges.NORM_HZ, onCommit = { vm.setNormHz(it.toInt()) },
                label = "Level match at", unit = "Hz", modifier = Modifier.fillMaxWidth(),
            )
        }
        if (vm.kind == "iem") {
            SmSwitchRow(
                "711 ↔ 5128 compensation", set.rigComp, vm::setRigComp,
                hint = if (compact) "Approximate 711/5128 difference." else "Match across rigs (approximate).",
            )
        }
        if (onLibrary != null || (vm.kind == "iem" && loadConverter != null)) {
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (onLibrary != null) SmButton("Library", onLibrary, enabled = vm.indexReady, tooltip = "Every ${engine.noun}: all, your own and favourites")
                if (vm.kind == "iem") loadConverter?.invoke(vm::refreshState)
            }
        }
    }
}

/**
 * Step 5, Fit settings: how the EQ is built. Every setting is on the card (nothing is folded away or in a menu): the
 * device, the bands, Max out, the limits (a field a device decides is dashed, with a lock) and the switches.
 * See [MeasurementCard] (step 3) and [ShapeCard] (step 4).
 */
@Composable
fun FitCard(
    vm: MatchViewModel,
    engine: EngineState,
    modifier: Modifier = Modifier,
    step: Int = 5,
    headerTrailing: (@Composable () -> Unit)? = null,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val set = engine.settings
    val compact = d.target < 48.dp
    SmPane(modifier.fillMaxWidth(), contentPadding = if (compact) 10.dp else 14.dp, spacing = if (compact) 5.dp else 8.dp) {
        SmStepHeader("Fit settings", step = step, trailing = headerTrailing)

        // The device: its card when one is connected, and the choice of device.
        val connected = engine.connected
        if (connected != null) {
            SmDeviceCard(
                name = connected, via = "connected",
                detail = "Up to ${set.bandCap} bands" + if (set.locked.isNotEmpty()) " · limits set by the device" else "",
            )
        }
        SmDropdown(
            value = deviceLabel(set.device, connected), options = deviceOptions(engine.devices, connected),
            optionLabel = { it }, onSelect = { vm.setDevice(it) }, modifier = Modifier.fillMaxWidth(),
            // desktop with a device: its card right above already says what this is, and the card must end above the output bar
            label = if (compact && connected != null) null else "Device",
        )

        // Bands: label + compact typed box + preset chips (no oversized duplicate number, per D4)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            SmText("Bands", Modifier.weight(1f), color = t.tx2, size = d.small, weight = FontWeight.SemiBold)
            SmRangeField(
                set.nBands.toDouble(), FitRanges.MIN_BANDS.toDouble()..bandBoxMax(set.maxBands, set.bandCap).toDouble(),
                onCommit = { vm.setBands(it.toInt()) }, modifier = Modifier.width(104.dp), unit = "bands",
            )
        }
        SmBandPicker(
            engine.presets, set.nBands, vm::setBands,
            enabled = { bandChipEnabled(it, set.bandCap) }, placebo = { it > engine.placeboBands },
        )
        AnimatedVisibility(visible = engine.placebo.isNotBlank()) { SmText(engine.placebo, color = t.warn, size = d.small, maxLines = 4) }

        SmSwitchRow(
            "Max out", set.maxOut, vm::setMaxOut,
            hint = if (compact) "Use max gain/Q without soft limits." else "As close as the device allows.",
        )
        AnimatedVisibility(visible = set.maxOut) { SmText(maxOutCaption(set.effectiveLimits), color = t.tx2, size = d.small, maxLines = 4) }

        // The limits of the fit, in pairs. With Max out on they show what the fit really uses and can't be edited.
        AdvancedLimits(engine, vm, compact = compact)

        SmSwitchRow(
            "Shelf filters",
            set.useShelves, vm::setShelves, enabled = !set.shelvesLocked,
            hint = if (set.shelvesLocked) "${lockedHint(set.locked["shelves"] ?: set.device)}: no low/high shelves." else null,
        )
        SmSwitchRow("Smooth first", set.smoothing, vm::setSmoothing)
        SmSwitchRow("Weight by reviewer agreement", set.agreement, vm::setAgreement)
        // phone: the long explanations are one tap away instead of under every row
        if (!compact) {
            var about by rememberSaveable { mutableStateOf(false) }
            SmButton(
                if (about) "Hide explanations" else "What these settings do", { about = !about }, Modifier.fillMaxWidth(),
                icon = if (about) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            )
            AnimatedVisibility(visible = about) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FIT_HELP.forEach { SmText(it, color = t.tx2, size = d.small, maxLines = 6) }
                }
            }
        }
    }
}

/**
 * Step 4, Shape the target: the preferences (tilt, bass, treble, ear gain) on top of the target, and whether they are
 * extra filters or fitted into the target.
 */
@Composable
fun ShapeCard(engine: EngineState, vm: MatchViewModel, modifier: Modifier = Modifier) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val compact = d.target < 48.dp
    val set = engine.settings
    SmPane(modifier.fillMaxWidth(), contentPadding = if (compact) 10.dp else 14.dp, spacing = if (compact) 3.dp else 8.dp) {
        SmStepHeader(
            "Shape the target", step = 4,
            trailing = { SmButton("Reset", vm::resetPrefs, enabled = set.prefs != app.squigmatch.shared.Prefs()) },
        )
        PrefSlider("Tilt", "dB/oct", set.prefs.tilt, FitRanges.TILT, 0.1, 2, "Pivots around 1 kHz", compact) { vm.setPref("tilt", it) }
        PrefSlider("Bass", "dB", set.prefs.bass, FitRanges.BASS, 0.5, 1, "Low shelf at 105 Hz", compact) { vm.setPref("bass", it) }
        PrefSlider("Treble", "dB", set.prefs.treble, FitRanges.TREBLE, 0.5, 1, "High shelf at 4.5 kHz", compact) { vm.setPref("treble", it) }
        PrefSlider("Ear gain", "dB", set.prefs.eargain, FitRanges.EAR_GAIN, 0.5, 1, "Peak at 2.75 kHz", compact) { vm.setPref("eargain", it) }
        val layerHint = "On: extra filters, instant (up to 7). Off: fitted into the target; needs a re-fit."
        // on the PC there is no room for the sentence: it is the label's tooltip, as the sliders' notes are
        SmSwitchRow(
            "Add as separate filters", set.layerPrefs, vm::setLayer,
            hint = if (compact) null else layerHint, tooltip = if (compact) layerHint else null,
        )
    }
}

/**
 * The Fit action, floating above the bottom bar: "Fit EQ" when both sides are chosen (else what is missing), the result
 * so far, and while a fit runs its progress and Stop.
 */
@Composable
fun FitFloatingBar(
    vm: MatchViewModel,
    engine: EngineState,
    modifier: Modifier = Modifier,
    /** True when the Summary card is scrolled off screen (show error + Fit EQ); false at top (show Output / Send / ▶ if a fit exists). */
    showFitAction: Boolean = true,
    onToggleListen: ((MatchViewModel) -> Unit)? = null,
    listenPlaying: Boolean = false,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val set = engine.settings
    val ready = vm.canFit
    val hasFit = engine.curves.filters.isNotEmpty()
    SmFloatingBar(modifier) {
        if (vm.fitting) {
            val p = vm.fit
            val total = p.total
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                SmText("Fitting…", weight = FontWeight.SemiBold)
                if (total > 0) LinearProgressIndicator(progress = { (p.bands.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = t.acText, trackColor = t.s3)
                else LinearProgressIndicator(Modifier.fillMaxWidth(), color = t.acText, trackColor = t.s3)
            }
            SmButton("Stop", vm::stopFit, icon = Icons.Rounded.Stop)
        } else if (!showFitAction && hasFit) {
            Column(Modifier.weight(1f)) {
                SmText("Output", weight = FontWeight.SemiBold)
                SmText("APO · Wavelet · device", color = t.tx2, size = d.small, maxLines = 2)
            }
            if (onToggleListen != null) {
                SmButton(
                    null, { onToggleListen(vm) }, enabled = listenPlaying || vm.canUseFit,
                    icon = if (listenPlaying) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    tooltip = if (listenPlaying) "Stop A/B preview" else "Listen to the EQ",
                    contentDescription = if (listenPlaying) "Stop A/B preview" else "Listen to the EQ",
                )
            }
            SmButton(
                sendToLabel(engine.connected, set.deviceConnected), vm::sendToDevice, enabled = vm.canUseFit, kind = SmButtonKind.Primary,
                icon = Icons.AutoMirrored.Rounded.Send, horizontalPadding = 12.dp,
            )
        } else {
            val curves = engine.curves
            val after = curves.errorAfter   // the same figure as the result card's headline
            Column(Modifier.weight(1f)) {
                when {
                    !vm.indexReady -> SmText("Waiting for the database…", color = t.tx2, size = d.small, maxLines = 2)
                    !ready -> SmText("Pick a source and a target above to fit.", color = t.tx2, size = d.small, maxLines = 2)
                    after != null && hasFit -> {
                        SmText("%.2f dB".format(after), color = t.acText, weight = FontWeight.SemiBold, mono = true)
                        SmText("error · ${curves.filters.size} filters", color = t.tx2, size = d.small)
                    }
                    else -> SmText("Ready to fit", color = t.tx2, size = d.small)
                }
            }
            SmButton(
                fitButtonLabel(set.nBands, engine.placeboBands), vm::fitEq, enabled = ready, kind = SmButtonKind.Primary,
                icon = Icons.Rounded.AutoFixHigh, textSize = 15.sp, modifier = Modifier.height(44.dp),
            )
        }
    }
}

/** The seven limits in pairs, as in the PC app. With Max out on they show what the fit really uses and can't be edited. */
@Composable
private fun AdvancedLimits(engine: EngineState, vm: MatchViewModel, compact: Boolean = false) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val set = engine.settings
    val shown = if (set.maxOut) set.effectiveLimits else set.limits
    var anyLocked = false
    Column(verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp)) {
        LimitField.entries.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp)) {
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
        if (anyLocked) SmText("Dashed + lock = set by ${lockedHint(set.device).removePrefix("Set by ")}.", color = t.tx2, size = d.small, maxLines = 2)
        if (set.maxOut) SmText("Max out is on: these are the values the fit uses.", color = t.warn, size = d.small)
    }
}

/** Shows the dragged value live, tells the engine only when the finger lifts or a typed value is committed. */
@Composable
private fun PrefSlider(
    label: String, unit: String, value: Double, range: ClosedFloatingPointRange<Double>, step: Double, decimals: Int,
    hint: String, compact: Boolean = false, onCommit: (Double) -> Unit,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    var drag by remember { mutableFloatStateOf(Float.NaN) }
    val shown = if (drag.isNaN()) value.toFloat() else drag
    val slider: @Composable (Modifier) -> Unit = { m ->
        SmSlider(
            value = shown,
            onValueChange = { drag = it },
            onValueChangeFinished = {
                if (!drag.isNaN()) onCommit(Math.round(Math.round(drag / step) * step * 100) / 100.0)
                drag = Float.NaN
            },
            modifier = m,
            valueRange = range.start.toFloat()..range.endInclusive.toFloat(),
            origin = 0f, steps = sliderSteps(range, step), contentDescription = label,
        )
    }
    val box: @Composable (Modifier) -> Unit = { m -> SmRangeField(shown.toDouble(), range, onCommit = onCommit, decimals = decimals, unit = unit, modifier = m) }
    if (compact) {
        // desktop: one row (label, slider, value); what the label means is its tooltip
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Box(Modifier.width(56.dp).semantics { stateDescription = hint }) {
                SmText(label, weight = FontWeight.Medium)
                SmTooltipLayer(hint)
            }
            slider(Modifier.weight(1f))
            box(Modifier.width(96.dp))
        }
    } else {
        Column {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Row(Modifier.weight(1f), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                    SmText(label, weight = FontWeight.Medium)
                    SmText(hint, color = t.tx2, size = d.small, maxLines = 2)
                }
                box(Modifier.width(120.dp))
            }
            slider(Modifier.fillMaxWidth())
        }
    }
}
