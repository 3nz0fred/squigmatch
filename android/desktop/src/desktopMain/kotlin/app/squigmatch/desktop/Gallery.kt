package app.squigmatch.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.readBundledText
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmChip
import app.squigmatch.shared.ui.components.SmField
import app.squigmatch.shared.ui.components.SmKnob
import app.squigmatch.shared.ui.components.SmNumberField
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmSlider
import app.squigmatch.shared.ui.components.SmStepHeader
import app.squigmatch.shared.ui.components.SmSwitch
import app.squigmatch.shared.ui.components.SmSwitchRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.components.SmTipBubble
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeSpecs
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmFonts
import app.squigmatch.shared.ui.tokens.SmForcedState
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme

/** The desktop app's fonts (Segoe UI Variable, Cascadia Mono) for the design system. */
val DesktopFonts = SmFonts { mono, weight -> Fonts.of(mono, weight) }

/** The built-in themes plus the Amber theme the rule tests use. */
fun galleryThemes(): List<ThemeSpec> =
    ThemeSpecs.presets(readBundledText("themes.json")) + ThemeSpec(name = "Amber", seed = "#E8A317", id = "amber", level = 1)

private val States = listOf(
    "Enabled" to null,
    "Hover" to SmForcedState(hover = true),
    "Pressed" to SmForcedState(pressed = true),
    "Focused" to SmForcedState(focused = true),
)

private val LabelWidth = 150.dp
private val CellWidth = 196.dp

/** One row of the component table: [cell] draws the control for a state; [locked] fills the last column where the control has one. */
@Composable
private fun GalleryRow(label: String, rowHeight: Int = 52, locked: (@Composable () -> Unit)? = null, cell: @Composable (enabled: Boolean) -> Unit) {
    val t = LocalSmTokens.current
    Row(Modifier.fillMaxWidth().height(rowHeight.dp), verticalAlignment = Alignment.CenterVertically) {
        SmText(label, Modifier.width(LabelWidth), color = t.tx2, size = 12.sp)
        for ((_, forced) in States) Box(Modifier.width(CellWidth), contentAlignment = Alignment.CenterStart) {
            CompositionLocalProvider(app.squigmatch.shared.ui.tokens.LocalSmForcedState provides forced) { cell(true) }
        }
        Box(Modifier.width(CellWidth), contentAlignment = Alignment.CenterStart) { cell(false) }
        Box(Modifier.width(CellWidth + 40.dp), contentAlignment = Alignment.CenterStart) { locked?.invoke() }
    }
}

@Composable
private fun GalleryHead() {
    val t = LocalSmTokens.current
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Box(Modifier.width(LabelWidth))
        for (name in States.map { it.first } + "Disabled") SmText(name, Modifier.width(CellWidth), color = t.tx2, size = 11.5.sp, weight = FontWeight.SemiBold)
        SmText("Locked", Modifier.width(CellWidth), color = t.tx2, size = 11.5.sp, weight = FontWeight.SemiBold)
    }
}

/** Every component in every state, for the design review (and the PNGs the task renders). */
@Composable
fun SmGalleryBody() {
    val t = LocalSmTokens.current
    var sw by remember { mutableStateOf(true) }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SmPane(Modifier.fillMaxWidth(), contentPadding = 16.dp) {
            SmStepHeader("Controls, every state", step = 1, trailing = { SmButton("Reset", {}) })
            Box(Modifier.height(10.dp))
            GalleryHead()
            GalleryRow("Button, plain") { en -> SmButton("Browse", {}, icon = Icons.Rounded.Search, enabled = en) }
            GalleryRow("Button, primary") { en -> SmButton("Push to Equalizer APO", {}, kind = SmButtonKind.Primary, enabled = en) }
            GalleryRow("Button, tonal") { en -> SmButton("Send to KA15", {}, kind = SmButtonKind.Tonal, icon = Icons.Rounded.Send, enabled = en) }
            GalleryRow("Icon button") { en -> SmButton(null, {}, icon = Icons.Rounded.Star, enabled = en, tooltip = "Favourite") }
            GalleryRow("Segmented", 56) { en -> SmSegmented(listOf("Average", "At 1 kHz"), 0, {}, enabled = en) }
            GalleryRow("Switch, off") { en -> SmSwitch(false, {}, enabled = en) }
            GalleryRow("Switch, on") { en -> SmSwitch(true, {}, enabled = en) }
            GalleryRow(
                "Field with a unit",
                locked = { SmField("12.0", {}, Modifier.width(170.dp), unit = "dB", locked = true, lockedBy = "FiiO KA15") },
            ) { en -> SmField("+1.5", {}, Modifier.width(150.dp), unit = "dB", enabled = en) }
            GalleryRow("Slider, centred", 48) { en -> SmSlider(0.6f, {}, Modifier.width(160.dp), enabled = en, origin = 0.5f, ticks = listOf(0.5f)) }
            GalleryRow("Slider, from start", 48) { en -> SmSlider(0.35f, {}, Modifier.width(160.dp), enabled = en) }
            GalleryRow("Knob", 84) { en -> SmKnob(0.7f, {}, enabled = en) }
            GalleryRow("Knob, centred", 84) { en -> SmKnob(0.3f, {}, enabled = en, bipolar = true, colour = t.sourceCurve) }
            GalleryRow("Chip") { _ -> SmChip("Adri-N", icon = Icons.Rounded.Person) }
            GalleryRow("Chip, pressable") { en -> SmChip("711 rig", onClick = {}, enabled = en) }
            GalleryRow("Chip, selected") { en -> SmChip("Mine", icon = Icons.Rounded.Check, selected = true, onClick = {}, enabled = en) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            SmPane(Modifier.width(420.dp), spacing = 8.dp) {
                SmStepHeader("Shape the target", step = 4, trailing = { SmButton("Reset", {}) })
                SmSwitchRow("711 \u2194 5128 compensation", sw, { sw = it }, hint = "match across rigs")
                SmSwitchRow("Max out", false, {}, hint = "follow the target as closely as the device allows")
                SmSwitchRow("Locked option", true, {}, enabled = false)
            }
            SmPane(Modifier.width(420.dp), spacing = 8.dp) {
                SmStepHeader("Fit settings", step = 5)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        SmText("Max boost", color = t.tx2, size = 12.sp)
                        SmField("12.0", {}, Modifier.fillMaxWidth(), unit = "dB", locked = true, lockedBy = "FiiO KA15")
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        SmText("Trust less above", color = t.tx2, size = 12.sp)
                        SmNumberField(8000.0, {}, Modifier.fillMaxWidth(), unit = "Hz", decimals = 0)
                    }
                }
                SmSegmented(listOf("5", "8", "10", "15"), 2, {})
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SmTipBubble("Set by FiiO KA15")
                    SmText("the tooltip a locked field shows", color = t.tx2, size = 12.sp)
                }
            }
            SmPane(Modifier.weight(1f), spacing = 8.dp) {
                SmStepHeader("Result")
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SmText("0.21", color = t.acText, size = 30.sp, mono = true, weight = FontWeight.Medium)
                    SmText("dB", color = t.tx2, size = 13.sp, modifier = Modifier.padding(bottom = 5.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.width(26.dp).height(4.dp).background(t.errorCurve))
                    SmText("Error", color = t.tx2, size = 12.sp)
                    Box(Modifier.width(26.dp).height(4.dp).background(t.sourceCurve))
                    SmText("Source", color = t.tx2, size = 12.sp)
                }
            }
        }
    }
}

/** The gallery as a window-sized screen: the backdrop with the body on it. */
@Composable
fun SmGallery(spec: ThemeSpec, mode: SmMode, material: SmMaterial, scroll: Boolean = false, blur: Boolean = true) {
    SmTheme(spec, mode, material, SmDensity.Desktop, DesktopFonts) {
        SmBackdrop(Modifier.fillMaxSize(), blur) {
            Box(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier) { SmGalleryBody() }
        }
    }
}

/** The phone sizing: 48 dp targets, one column. */
@Composable
fun SmPhoneGallery(spec: ThemeSpec, mode: SmMode, material: SmMaterial) {
    SmTheme(spec, mode, material, SmDensity.Phone, DesktopFonts) {
        val t = LocalSmTokens.current
        SmBackdrop(Modifier.fillMaxSize()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SmPane(Modifier.fillMaxWidth(), spacing = 10.dp) {
                    SmStepHeader("Fit settings", step = 5, trailing = { SmButton(null, {}, icon = Icons.Rounded.Add) })
                    SmButton("Fit EQ", {}, Modifier.fillMaxWidth(), kind = SmButtonKind.Primary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmButton("Stop", {}, Modifier.weight(1f)); SmButton("Send", {}, Modifier.weight(1f), kind = SmButtonKind.Tonal, icon = Icons.Rounded.Send)
                    }
                    SmSegmented(listOf("Average", "At 1 kHz"), 0, {})
                    SmSwitchRow("Shelf filters", true, {}, hint = "use low and high shelves")
                    SmSwitchRow("Smooth first", false, {})
                    SmSlider(0.62f, {}, origin = 0.5f, ticks = listOf(0.5f))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        SmField("+1.5", {}, Modifier.weight(1f), unit = "dB")
                        SmField("12.0", {}, Modifier.weight(1f), unit = "dB", locked = true, lockedBy = "FiiO KA15")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        SmChip("Adri-N", icon = Icons.Rounded.Person); SmChip("711 rig", onClick = {}); SmChip("Mine", selected = true, onClick = {})
                        Box(Modifier.weight(1f)); SmKnob(0.6f, {})
                    }
                    SmText("Phone sizing: 48 dp hit targets", color = t.tx2, size = 12.sp)
                }
            }
        }
    }
}
