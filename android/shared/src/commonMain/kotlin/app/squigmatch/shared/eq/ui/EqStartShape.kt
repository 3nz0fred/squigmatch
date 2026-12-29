package app.squigmatch.shared.eq.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.eq.EQ_MAX_BANDS
import app.squigmatch.shared.eq.EQ_SHAPE_FLAT
import app.squigmatch.shared.eq.EQ_STRENGTH_MAX
import app.squigmatch.shared.eq.EqShapes
import app.squigmatch.shared.eq.EqTone
import app.squigmatch.shared.eq.SharedEqEditorUi
import app.squigmatch.shared.eq.SharedEqEditorViewModel
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmChip
import app.squigmatch.shared.ui.components.SmRangeField
import app.squigmatch.shared.ui.components.SmReservedText
import app.squigmatch.shared.ui.components.SmSlider
import app.squigmatch.shared.ui.components.SmStepHeader
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.components.SmTooltipLayer
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import kotlin.math.round

// The top of the EQ tab: Start from, Shape and Tone. The wide and the narrow page show these same blocks.

/** A fit that "My fit" can start from: [kind] is "iem" or "headphone", [name] what the Match tab calls it. */
data class EqFitChoice(val kind: String, val name: String)

private const val NO_FIT = "Fit one on the IEM or Headphones tab"

@Composable
internal fun EqStartBlock(
    vm: SharedEqEditorViewModel,
    ui: SharedEqEditorUi,
    fits: List<EqFitChoice>,
    onOpenPresets: (() -> Unit)?,
    onImportFile: () -> Unit,
    onPaste: () -> Unit,
    /** Off where the page shows [EqFittingRow] pinned above its scrolling part. */
    showFitting: Boolean = true,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    SmStepHeader("Start from")
    if (fits.isEmpty()) {
        SmButton("My fit", {}, Modifier.fillMaxWidth(), enabled = false, tooltip = NO_FIT)
        SmText(NO_FIT, color = t.tx2, size = 11.sp, maxLines = 2)
    } else fits.forEach { f ->
        val label = "My ${if (f.kind == "headphone") "headphone" else "IEM"} fit: ${f.name}"
        SmButton(label, { vm.loadFromFit(f.kind) }, Modifier.fillMaxWidth(), kind = SmButtonKind.Tonal, tooltip = label)
    }
    SmButton("Saved or online", { onOpenPresets?.invoke() }, Modifier.fillMaxWidth(), kind = SmButtonKind.Tonal, enabled = onOpenPresets != null, icon = Icons.Rounded.LibraryMusic)
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
        SmButton("File", onImportFile, Modifier.weight(1f), enabled = !ui.fitting, icon = Icons.Rounded.FileOpen, horizontalPadding = 4.dp, contentDescription = "Import file")
        SmButton("Paste", onPaste, Modifier.weight(1f), enabled = !ui.fitting, icon = Icons.Rounded.ContentPaste, horizontalPadding = 4.dp)
        SmButton("Blank", vm::startBlank, Modifier.weight(1f), horizontalPadding = 4.dp, tooltip = "Five flat bands")
    }
    if (ui.fitting && showFitting) EqFittingRow(vm::cancelFit)
}

/** Shown until a Wavelet curve has been fitted. */
@Composable
fun EqFittingRow(onCancel: () -> Unit, modifier: Modifier = Modifier) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    Row(modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        SmText("Fitting bands to the curve…", Modifier.weight(1f), color = t.acText, weight = FontWeight.SemiBold, size = d.small, maxLines = 2)
        SmButton("Cancel", onCancel, horizontalPadding = 8.dp)
    }
}

/** A slider drag is one undo step: begun by its first change, ended on release (or when the slider leaves the screen). */
private class Slide(private val vm: SharedEqEditorViewModel) {
    private var on = false
    // where the history was before each of the last two slides: a double-click is two presses
    private var before: Any? = null
    private var last: Any? = null
    fun change(edit: () -> Unit) {
        if (!on) { on = true; before = last; last = vm.historyMark(); vm.beginEdit() }
        edit()
    }
    fun end() {
        if (on) { on = false; vm.endEdit() }
    }
    /** Back to the middle: one undo step to what was there before the double-click's first press. */
    fun reset(toMiddle: () -> Unit) {
        end()
        toMiddle()
        vm.oneStepSince(before)
    }
}

@Composable
private fun rememberSlide(vm: SharedEqEditorViewModel): Slide {
    val slide = remember(vm) { Slide(vm) }
    DisposableEffect(slide) { onDispose { slide.end() } }
    return slide
}

/** A name, a slider and its value, which can be typed. */
@Composable
private fun LayerSlider(
    label: String,
    value: Double,
    range: ClosedFloatingPointRange<Double>,
    /** The slider's step. */
    step: Double,
    decimals: Int,
    unit: String,
    enabled: Boolean,
    slide: Slide,
    onSet: (Double) -> Unit,
    onReset: () -> Unit,
    /** Why it is greyed: on hover, and said by a screen reader. */
    why: String? = null,
) {
    val d = LocalSmDensity.current
    val t = LocalSmTokens.current
    Box(if (why != null) Modifier.semantics(mergeDescendants = false) { stateDescription = why } else Modifier) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        SmText(label, Modifier.width(if (d.target > 40.dp) 84.dp else 70.dp), size = d.small, color = if (enabled) t.tx else t.tx2)
        SmSlider(
            value = value.toFloat(),
            onValueChange = { v -> slide.change { onSet(round(v * 10.0) / 10.0) } },
            modifier = Modifier.weight(1f),
            valueRange = range.start.toFloat()..range.endInclusive.toFloat(),
            enabled = enabled,
            origin = 0f,
            ticks = if (range.start < 0.0) listOf(0f) else emptyList(),
            steps = round((range.endInclusive - range.start) / step).toInt(),
            onValueChangeFinished = slide::end,
            onDoubleClick = { slide.reset(onReset) },
            contentDescription = label,
        )
        SmRangeField(value, range, onCommit = onSet, decimals = decimals, unit = unit, enabled = enabled, modifier = Modifier.width(if (d.target > 40.dp) 84.dp else 68.dp))
    }
    SmTooltipLayer(why)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EqShapeBlock(vm: SharedEqEditorViewModel, ui: SharedEqEditorUi) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val lib = remember { EqShapes.library() }
    val layer = ui.eq.layer
    val fits = remember(ui.eq.bands, layer, ui.eq.limits) { lib.shapes.associate { it.id to ui.eq.shapeFits(it.id) } }
    val slide = rememberSlide(vm)
    SmStepHeader("Shape")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        lib.shapes.forEach { s ->
            val enabled = fits[s.id] == true || layer.shape == s.id
            val why = if (enabled) null else ui.eq.shapeRoom(s.id)
            Box(if (why != null) Modifier.semantics(mergeDescendants = true) { stateDescription = why } else Modifier) {
                SmChip(s.label, selected = layer.shape == s.id, enabled = enabled, onClick = { vm.chooseShape(s.id) })
                SmTooltipLayer(why)
            }
        }
    }
    // "Flat" needs no line: its name says it. The space stays, so that choosing a shape moves nothing
    SmReservedText(
        if (layer.shape == EQ_SHAPE_FLAT) "" else lib.shape(layer.shape)?.line.orEmpty(),
        remember(lib) { lib.shapes.filter { it.id != EQ_SHAPE_FLAT }.map { it.line } }, color = t.tx2, size = d.small,
    )
    LayerSlider(
        "Strength", layer.strength, 0.0..EQ_STRENGTH_MAX, 5.0, 0, "%", layer.shape != EQ_SHAPE_FLAT, slide,
        onSet = vm::setStrength, onReset = { vm.setStrength(100.0) },
    )
}

@Composable
internal fun EqToneBlock(vm: SharedEqEditorViewModel, ui: SharedEqEditorUi) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val lib = remember { EqShapes.library() }
    val layer = ui.eq.layer
    val fits = remember(ui.eq.bands, layer, ui.eq.limits) { lib.tones.associate { it.id to ui.eq.toneFits(it.id) } }
    val slide = rememberSlide(vm)
    SmStepHeader("Tone")
    lib.tones.forEach { tone ->
        val enabled = fits[tone.id] == true || tone.id in ui.heldTones
        LayerSlider(
            tone.label, layer.tone(tone.id), tone.min..tone.max, 0.5, 1, "dB", enabled, slide,
            onSet = { vm.setTone(tone.id, it) }, onReset = { vm.setTone(tone.id, 0.0) },
            why = if (enabled) null else ui.eq.toneRoom(tone.id),
        )
    }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
        SmButton(
            "Reset", { resetTones(vm, lib.tones) }, enabled = layer.tones.isNotEmpty(), horizontalPadding = 10.dp,
            contentDescription = "Reset tone sliders",
        )
        SmButton(
            "Turn into bands", vm::turnIntoBands, Modifier.weight(1f), enabled = ui.eq.canTurnIntoBands,
            tooltip = ui.eq.turnRoom() ?: "Copy the shape and tone into bands you can edit",
        )
    }
    val result = ui.eq.layerResult
    // greyed chips and sliders say why by themselves; this is for when no slider can be moved from 0. One space for all
    // the notes, held whether there are any or not
    val remove = remember(ui.eq.bands, layer, ui.eq.limits, ui.heldTones) { ui.eq.slidersMissing(ui.heldTones) }
    SmReservedText(
        listOfNotNull(
            if (remove > 0) noRoom(remove) else null,
            if (result.limited) LIMITED else null,
            if (result.approximate) APPROXIMATE else null,
        ).joinToString(" \u00b7 "),
        listOf(listOf(noRoom(EQ_MAX_BANDS), LIMITED, APPROXIMATE).joinToString(" \u00b7 ")), color = t.warn, size = d.small,
    )
}

private fun noRoom(remove: Int) = "No free bands: remove $remove"
private const val LIMITED = "Boost limited to +12 dB"
private const val APPROXIMATE = "Approximate on this device"

/** All sliders back to the middle, as one undo step. */
private fun resetTones(vm: SharedEqEditorViewModel, tones: List<EqTone>) {
    vm.beginEdit()
    tones.forEach { vm.setTone(it.id, 0.0) }
    vm.endEdit()
}
