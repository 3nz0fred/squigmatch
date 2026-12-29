package app.squigmatch.shared.eq.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.squigmatch.shared.eq.EQ_BUILTIN_SCHEMES
import app.squigmatch.shared.eq.SharedEqEditorUi
import app.squigmatch.shared.eq.SharedEqEditorViewModel
import app.squigmatch.shared.eq.eqBandColours
import app.squigmatch.shared.eq.eqColoursByRank
import app.squigmatch.shared.ui.components.LocalSmInDialog
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmField
import app.squigmatch.shared.ui.components.SmLabelled
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmSlider
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.theme.ThemeSpecs
import app.squigmatch.shared.ui.theme.Tonal
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens

private const val CUSTOM = "Custom"
private const val MIN_STOPS = 2
private const val MAX_STOPS = 5

/** "#RRGGBB" as a colour; grey for anything else. */
internal fun colourOf(hex: String): Color =
    ThemeSpecs.cleanHex(hex)?.let { Color(0xFF000000L or it.substring(1).toLong(16)) } ?: Color.Gray

/** The bands' colours: the engine's ramp for the scheme in use, by frequency rank. */
@Composable
internal fun rememberBandColours(vm: SharedEqEditorViewModel, ui: SharedEqEditorUi): List<Long> {
    val light = LocalSmTokens.current.bg.luminance() > 0.5f
    val stops = ui.colours[ui.colourScheme] ?: EQ_BUILTIN_SCHEMES.getValue("Sunrise")
    val fcs = ui.eq.bands.map { it.fc }
    val ramp by produceState<List<Long>?>(null, stops, fcs.size, light) { value = vm.colourRamp(stops, fcs.size, light) }
    return eqColoursByRank(ramp?.takeIf { it.size == fcs.size } ?: eqBandColours(stops, fcs.size), fcs)
}

/** Make, change and delete colour schemes: 2 to 5 colours, low frequencies to high. */
@Composable
internal fun EqColourEditor(vm: SharedEqEditorViewModel, ui: SharedEqEditorUi, onDismiss: () -> Unit) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    fun isSaved(name: String) = name in ui.colours && name !in EQ_BUILTIN_SCHEMES && name != CUSTOM
    // the saved scheme the editor was opened on: the one Save may replace without asking
    val opened = remember { ui.colourScheme.takeIf { isSaved(it) } }
    var name by remember {
        mutableStateOf(opened ?: generateSequence(1) { it + 1 }.map { if (it == 1) "My colours" else "My colours $it" }.first { it !in ui.colours })
    }
    var replacing by remember { mutableStateOf(false) }
    // the sliders' own hue, saturation and lightness, and the hex they made: a grey hex has no hue to read back
    var sliders by remember { mutableStateOf<Pair<String, DoubleArray>?>(null) }
    var stops by remember {
        val start = ui.editingStops.ifEmpty { ui.colours[ui.colourScheme].orEmpty().take(MAX_STOPS) }
        mutableStateOf(if (start.size >= MIN_STOPS) start else (start + start).ifEmpty { listOf("#5B3FD6", "#FFC93C") })
    }
    var chosen by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    val valid = stops.all { ThemeSpecs.cleanHex(it) != null }
    val trimmed = name.trim().replace(Regex("\\s+"), " ")
    val done: (String?) -> Unit = { why -> if (why == null) onDismiss() else error = why }
    fun pick(i: Int) { chosen = i; sliders = null }
    fun set(i: Int, hex: String) { stops = stops.mapIndexed { j, s -> if (j == i) hex else s }; error = null }

    val light = t.bg.luminance() > 0.5f
    val preview by produceState<List<Long>?>(null, stops, light) { if (valid) value = vm.colourRamp(stops, 10, light) }

    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 420.dp).fillMaxWidth().heightIn(max = 760.dp), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                SmText("Band colours", size = 16.sp, weight = FontWeight.SemiBold)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
                    SmLabelled("Name") {
                        SmField(name, { name = it.take(40); error = null; deleting = false; replacing = false }, Modifier.fillMaxWidth(), mono = false, align = TextAlign.Start, label = "Name")
                    }
                    SmText("Colours, from the lowest band to the highest", color = t.tx2, size = d.small)
                    stops.forEachIndexed { i, hex ->
                        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                            Box(
                                Modifier.size(d.control).clip(RoundedCornerShape(8.dp)).background(colourOf(hex))
                                    .border(if (i == chosen) 2.dp else 1.dp, if (i == chosen) t.tx else t.line2, RoundedCornerShape(8.dp))
                                    .clickable { pick(i) }
                                    .semantics { contentDescription = "Change colour ${i + 1}" },
                            )
                            SmField(hex, { v -> pick(i); set(i, (if (v.startsWith("#")) v else "#$v").take(7)) }, Modifier.weight(1f), align = TextAlign.Start, label = "Colour ${i + 1}")
                            SmButton(null, { stops = stops.filterIndexed { j, _ -> j != i }; pick(0) }, enabled = stops.size > MIN_STOPS, icon = Icons.Rounded.Close, contentDescription = "Remove colour ${i + 1}")
                        }
                    }
                    SmButton("Add colour", { stops = stops + stops.last(); pick(stops.lastIndex) }, Modifier.fillMaxWidth(), enabled = stops.size < MAX_STOPS, icon = Icons.Rounded.Add)
                    ThemeSpecs.cleanHex(stops.getOrNull(chosen))?.let { hex ->
                        val hsl = sliders?.takeIf { it.first == hex }?.second ?: Tonal.hexToHsl(hex)
                        fun move(h: Double = hsl[0], s: Double = hsl[1], l: Double = hsl[2]) {
                            val next = Tonal.rgbToHex(Tonal.hslToRgb(h, s, l))
                            sliders = ThemeSpecs.cleanHex(next).orEmpty() to doubleArrayOf(h, s, l)
                            set(chosen, next)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            SmText("Colour ${chosen + 1}: hue", color = t.tx2, size = d.small)
                            SmSlider(hsl[0].toFloat(), { move(h = it.toDouble()) }, valueRange = 0f..359f, contentDescription = "Hue")
                            SmText("Saturation", color = t.tx2, size = d.small)
                            SmSlider(hsl[1].toFloat(), { move(s = it.toDouble()) }, valueRange = 0f..1f, contentDescription = "Saturation")
                            SmText("Lightness", color = t.tx2, size = d.small)
                            SmSlider(hsl[2].toFloat(), { move(l = it.toDouble()) }, valueRange = 0.2f..0.85f, contentDescription = "Lightness")
                        }
                    }
                    SmText("On the graph (low bands darker, high bands lighter)", color = t.tx2, size = d.small)
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(2.dp)) {
                        (preview?.takeIf { valid } ?: eqBandColours(stops.filter { ThemeSpecs.cleanHex(it) != null }, 10)).forEach {
                            Box(Modifier.weight(1f).height(14.dp).background(Color(it), RoundedCornerShape(3.dp)))
                        }
                    }
                }
                if (!valid) SmText("Enter each colour as #RRGGBB.", color = t.bad, size = d.small)
                error?.let { SmText(it, color = t.bad, size = d.small, maxLines = 4) }
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    if (isSaved(trimmed)) SmButton(
                        if (deleting) "Delete for good?" else "Delete",
                        { if (deleting) vm.deleteScheme(trimmed, done) else deleting = true },
                        icon = Icons.Rounded.Delete,
                    )
                    Box(Modifier.weight(1f))
                    SmButton("Cancel", onDismiss)
                    // replacing another scheme of yours takes a second press, as deleting does
                    val other = isSaved(trimmed) && trimmed != opened
                    SmButton(
                        if (other && replacing) "Replace?" else "Save",
                        { if (other && !replacing) replacing = true else vm.saveScheme(trimmed, stops.map { it.uppercase() }, done) },
                        kind = SmButtonKind.Primary, enabled = valid && trimmed.isNotEmpty(),
                    )
                }
                if (isSaved(trimmed)) SmText("Save replaces your colours of that name.", color = t.tx2, size = d.small)
            }
        }
    }
}
