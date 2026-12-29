package app.squigmatch.android.eq

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.squigmatch.android.ui.PageSlider
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.eq.EQ_SHAPE_FLAT
import app.squigmatch.shared.eq.EQ_STRENGTH_MAX
import app.squigmatch.shared.eq.EqShapes
import app.squigmatch.shared.match.pickSummary
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmChip
import app.squigmatch.shared.ui.components.SmReservedText
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import kotlin.math.round

// The editor's first three blocks: Start from, Shape and Tone.

/** A fit that "My fit" can load: its side ("iem" or "headphone") and its name. */
data class FitStart(val kind: String, val name: String)

const val NO_FIT_REASON = "No fit yet: fit one on the Match tab first."

/** "What you have → target", from the sides of a Match state; null when it has no source. */
fun fitName(state: EngineState?): String? {
    if (state == null) return null
    val source = state.side("source").short
    val target = state.side("target").short.ifBlank { state.settings.targetCurve?.name.orEmpty() }
    return pickSummary(source, target) ?: source.ifBlank { null }
}

/**
 * The fits' names, taken from the fit itself: the sides as they were while it ran, kept when it succeeds
 * (MatchViewModel.fitSeconds changes only then), so later changes on Match can't rename it.
 */
class FitNames {
    var names: Map<String, String> = emptyMap()
        private set
    private val running = mutableMapOf<String, String?>()
    private val succeeded = mutableMapOf<String, Double>()

    fun seen(kind: String, fitting: Boolean, fitSeconds: Double?, state: EngineState?) {
        if (fitting && kind !in running) running[kind] = fitName(state)
        if (fitSeconds != null && succeeded[kind] != fitSeconds) {
            succeeded[kind] = fitSeconds
            val name = if (kind in running) running[kind] else fitName(state)
            names = if (name == null) names - kind else names + (kind to name)
        }
        if (!fitting) running.remove(kind)
    }
}

/** "My fit" for one side, or null when it has no fit. */
fun fitStart(kind: String, hasFit: Boolean, name: String?): FitStart? =
    if (hasFit) FitStart(kind, name ?: "${fitNoun(kind)} fit") else null

fun fitLabel(fit: FitStart, both: Boolean): String = if (both) "My ${fitNoun(fit.kind)} fit: ${fit.name}" else "My fit: ${fit.name}"

/** Tone sliders move in half decibels, Strength in steps of 5 %. */
fun snapTone(v: Float): Double = round(v * 2.0) / 2.0 + 0.0
fun snapStrength(v: Float): Double = round(v / 5.0) * 5.0

fun toneText(v: Double): String = if (v == 0.0) "0 dB" else "%+.1f dB".format(v)

/** Which shape chips and tone sliders have room for their bands. */
class LayerFits(val shapes: Set<String>, val tones: Set<String>) {
    val allFit: Boolean get() = shapes.size == EqShapes.library().shapes.size && tones.size == EqShapes.library().tones.size
}

fun layerFits(eq: EqState): LayerFits = LayerFits(
    EqShapes.library().shapes.map { it.id }.filter { eq.core.shapeFits(it) }.toSet(),
    EqShapes.library().tones.map { it.id }.filter { eq.core.toneFits(it) }.toSet(),
)

/** What has to be said about the layer as it is now. [held]: the slider under the finger, never counted as blocked. */
fun layerNotes(eq: EqState, fits: LayerFits, held: String? = null): List<String> = listOfNotNull(
    if (eq.layerResult.limited) "Boost limited to +12 dB" else null,
    if (eq.layerResult.approximate) "Approximate on this device" else null,
    // over the editor's own limit only: a device with fewer bands re-fits the EQ when it is sent
    if (eq.outputBands.size > MAX_BANDS) tooMany(eq.outputBands.size - MAX_BANDS) else null,
    // greyed sliders say why themselves; this is for when none can be moved from 0
    if (fits.allFit) null else eq.core.slidersMissing(setOfNotNull(held)).takeIf { it > 0 }?.let(::noRoom),
)

private fun noRoom(remove: Int) = "No free bands: remove $remove"

/** The most the notes ever say at once: their space is held, so that a slider never moves under the finger. */
private val NOTES_ROOM = listOf(
    listOf("Boost limited to +12 dB", "Approximate on this device", tooMany(MAX_BANDS), noRoom(MAX_BANDS)).joinToString(" \u00b7 "),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StartFromCard(
    empty: Boolean, fits: List<FitStart>,
    onFit: (String) -> Unit, onPresets: () -> Unit, onFile: () -> Unit, onPaste: () -> Unit, onBlank: () -> Unit,
    fitting: Boolean = false,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    EqCard(title = "Start from") {
        if (empty) {
            SmText("No bands yet. Pick a start, or double-tap the graph to add a band.", color = t.tx2, size = d.small, maxLines = 3)
        }
        if (fits.isEmpty()) {
            SmButton("My fit", {}, Modifier.fillMaxWidth(), enabled = false, tooltip = NO_FIT_REASON)
            SmText(NO_FIT_REASON, color = t.tx2, size = d.small, maxLines = 3)
        } else {
            fits.forEach { fit ->
                SmButton(
                    fitLabel(fit, fits.size > 1), { onFit(fit.kind) }, Modifier.fillMaxWidth(),
                    kind = SmButtonKind.Tonal, icon = Icons.Rounded.FileDownload, maxLines = 3,
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SmButton("Saved or online", onPresets, icon = Icons.Rounded.LibraryMusic)
            SmButton("File", onFile, enabled = !fitting, icon = Icons.Rounded.FolderOpen, contentDescription = "Import a file")
            SmButton("Paste", onPaste, enabled = !fitting, icon = Icons.Rounded.ContentPaste)
            SmButton("Blank", onBlank, contentDescription = "Blank: five flat bands")
        }
    }
}

@Composable
private fun LayerNotes(notes: List<String>) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    SmReservedText(notes.joinToString(" \u00b7 "), NOTES_ROOM, color = t.warn, size = d.small, weight = FontWeight.Medium)
}

@Composable
private fun SliderHead(label: String, value: String) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SmText(label, Modifier.weight(1f), size = d.body, weight = FontWeight.Medium)
        SmText(value, color = t.tx2, size = d.small, mono = true)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShapeCard(eq: EqState, fits: LayerFits, vm: EqEditorViewModel) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val lib = remember { EqShapes.library() }
    val chosen = eq.layer.shape
    EqCard(title = "Shape") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            lib.shapes.forEach { s ->
                SmChip(s.label, selected = chosen == s.id, enabled = s.id == chosen || s.id in fits.shapes, onClick = { vm.chooseShape(s.id) })
            }
        }
        SmReservedText(lib.shape(chosen)?.line.orEmpty(), remember(lib) { lib.shapes.map { it.line } }, color = t.tx2, size = d.small)
        val strength = if (chosen == EQ_SHAPE_FLAT) 100.0 else eq.layer.strength
        SliderHead("Strength", "%.0f %%".format(strength))
        PageSlider(
            value = strength.toFloat(), onChange = { vm.setStrength(snapStrength(it)) },
            valueRange = 0f..EQ_STRENGTH_MAX.toFloat(), contentDescription = "Shape strength",
            enabled = chosen != EQ_SHAPE_FLAT, valueText = "%.0f percent".format(strength),
            onStart = vm::beginEdit, onEnd = vm::endEdit,
        )
    }
}

@Composable
internal fun ToneCard(eq: EqState, fits: LayerFits, vm: EqEditorViewModel) {
    val lib = remember { EqShapes.library() }
    EqCard(
        title = "Tone",
        trailing = { SmButton("Reset", vm::resetTones, enabled = eq.layer.tones.isNotEmpty(), contentDescription = "Reset the tone sliders") },
    ) {
        // the slider under the finger stays usable, also when it passes 0
        var held by remember { mutableStateOf<String?>(null) }
        lib.tones.forEach { tone ->
            val value = eq.layer.tone(tone.id)
            val enabled = tone.id in fits.tones || tone.id == held
            // no hover on a phone: a greyed slider says why where its value is
            SliderHead(tone.label, if (!enabled && value == 0.0) eq.core.toneRoom(tone.id) else toneText(value))
            PageSlider(
                value = value.toFloat(), onChange = { vm.setTone(tone.id, snapTone(it)) },
                valueRange = tone.min.toFloat()..tone.max.toFloat(), contentDescription = tone.label,
                enabled = enabled, origin = 0f, valueText = toneText(value),
                onStart = { held = tone.id; vm.beginEdit() }, onEnd = { held = null; vm.endEdit() },
            )
        }
        // the button, its reason and the notes are always there, at one height
        val t = LocalSmTokens.current
        val d = LocalSmDensity.current
        SmButton("Turn into bands", vm::turnIntoBands, enabled = eq.core.canTurnIntoBands)
        SmReservedText(eq.core.turnRoom().orEmpty(), listOf("Needs $MAX_BANDS bands, $MAX_BANDS are free"), color = t.tx2, size = d.small)
        LayerNotes(layerNotes(eq, fits, held))
    }
}
