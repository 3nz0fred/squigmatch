package app.squigmatch.android.eq

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.squigmatch.shared.ui.components.LocalSmInDialog
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmField
import app.squigmatch.shared.ui.components.SmLabelled
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens

/** The band colours (ARGB, band order) of the editor's chosen scheme; empty outside the editor. */
val LocalBandColours = compositionLocalOf<List<Long>> { emptyList() }

/** Band [index]'s colour: the editor's scheme when there is one, else the plain palette. */
@Composable
fun bandColourAt(index: Int): Long = LocalBandColours.current.getOrNull(index) ?: bandColour(index)

/** True on a light theme (the band colours have their own lightness ramp for each). */
@Composable
fun isLightTheme(): Boolean = !LocalSmTokens.current.dark

/** The colours the bands get: by frequency rank, in band order. Recomputed only when the frequencies, scheme or theme change. */
@Composable
fun rememberBandColours(bands: List<EqBand>, colours: BandColourState): List<Long> {
    val light = isLightTheme()
    val fcs = bands.map { it.fc }
    return remember(fcs, colours, light) { colours.bandColours(fcs, light) }
}

/** A strip of the colours a scheme gives 12 bands. */
@Composable
private fun GradientStrip(stops: List<String>, modifier: Modifier = Modifier) {
    val light = isLightTheme()
    val colours = remember(stops, light) { gradientColours(stops, PREVIEW_BANDS, light) }
    Row(modifier.clip(RoundedCornerShape(4.dp))) {
        colours.forEach { Box(Modifier.weight(1f).height(14.dp).background(Color(argbOf(it)))) }
    }
}

/**
 * The band colour controls: the scheme drop-down (built-ins, saved ones, Custom) and a menu beside it with
 * Randomise, Custom colours, Save colours and Delete. The dice button makes a random gradient (never brown),
 * shown live on the bands and in the strip; Save colours… keeps it. The choice is kept between runs.
 */
@Composable
fun ColourSchemePicker(
    colours: BandColourState,
    onChoose: (String) -> Unit,
    onCustom: (List<String>) -> Unit,
    onSave: (String) -> Unit,
    onDelete: (String) -> Unit,
    onRandomise: () -> Unit,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    var open by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(d.radius)

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f)) {
            Row(
                Modifier.fillMaxWidth().height(d.control).clip(shape)
                    .background(t.s2, shape).border(1.dp, t.line2, shape)
                    .clickable(role = Role.DropdownList) { open = true }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SmText(colours.scheme, Modifier.weight(1f))
                GradientStrip(colours.stops(), Modifier.width(56.dp))
                Icon(Icons.Rounded.ExpandMore, null, Modifier.size(d.icon), tint = t.tx2)
            }
            DropdownMenu(
                containerColor = t.s3,
                border = BorderStroke(1.dp, t.line2),
                expanded = open, onDismissRequest = { open = false },
            ) {
                colours.names.forEach { name ->
                    DropdownMenuItem(
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                GradientStrip(colours.stops(name), Modifier.width(56.dp))
                                SmText(name)
                            }
                        },
                        leadingIcon = if (name == colours.scheme) {
                            { Icon(Icons.Rounded.Check, null, tint = t.acText) }
                        } else null,
                        onClick = { open = false; onChoose(name) },
                    )
                }
            }
        }
        SmButton(null, onRandomise, icon = Icons.Rounded.Casino, contentDescription = "Randomise colours")
        Box {
            SmButton(null, { menu = true }, icon = Icons.Rounded.MoreVert, contentDescription = "Colour scheme options")
            DropdownMenu(
                containerColor = t.s3,
                border = BorderStroke(1.dp, t.line2),
                expanded = menu, onDismissRequest = { menu = false },
            ) {
                DropdownMenuItem(text = { SmText("Randomise colours") }, onClick = { menu = false; onRandomise() })
                DropdownMenuItem(text = { SmText("Custom colours…") }, onClick = { menu = false; editing = true })
                DropdownMenuItem(text = { SmText("Save colours…") }, onClick = { menu = false; saving = true })
                colours.saved.keys.forEach { name ->
                    DropdownMenuItem(text = { SmText("Delete “$name”") }, onClick = { menu = false; onDelete(name) })
                }
            }
        }
    }

    if (editing) {
        CustomColoursDialog(
            start = colours.stopsForEditing(),
            onDismiss = { editing = false },
            onConfirm = { stops -> editing = false; onCustom(stops) },
        )
    }
    if (saving) {
        SaveColoursDialog(
            initial = if (colours.scheme in colours.saved) colours.scheme else "My colours",
            onDismiss = { saving = false },
            onConfirm = { name -> saving = false; onSave(name) },
        )
    }
}

/** Pick 2 to 5 colour stops (as #RRGGBB), low frequencies first, with a preview of 12 bands. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomColoursDialog(start: List<String>, onDismiss: () -> Unit, onConfirm: (List<String>) -> Unit) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    var stops by rememberSaveable { mutableStateOf(start.joinToString(",")) }
    val list = stops.split(",")
    val valid = list.size in MIN_STOPS..MAX_STOPS && list.all { Regex("^#[0-9A-Fa-f]{6}$").matches(it.trim()) }
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 420.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                SmText("Custom band colours", size = 16.sp, weight = FontWeight.SemiBold)
                SmText(
                    "Pick 2 to 5 colours, low frequencies first. Low bands are drawn darker and high bands lighter " +
                        "whatever you pick, and no two bands share a colour.",
                    color = t.tx2, size = d.small, maxLines = 4,
                )
                list.forEachIndexed { k, stop ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val ok = Regex("^#[0-9A-Fa-f]{6}$").matches(stop.trim())
                        Box(
                            Modifier.size(32.dp).clip(RoundedCornerShape(8.dp))
                                .background(if (ok) Color(argbOf(stop.trim())) else Color.Transparent)
                                .border(1.dp, if (ok) t.line2 else t.bad, RoundedCornerShape(8.dp)),
                        )
                        SmField(
                            value = stop,
                            onValueChange = { v -> stops = list.toMutableList().also { it[k] = v.take(7) }.joinToString(",") },
                            modifier = Modifier.weight(1f),
                            mono = true,
                            align = TextAlign.Start,
                            label = "Colour ${k + 1}",
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                        )
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmButton("More", { stops = (list + list.last()).joinToString(",") }, enabled = list.size < MAX_STOPS)
                    SmButton("Fewer", { stops = list.dropLast(1).joinToString(",") }, enabled = list.size > MIN_STOPS)
                }
                if (valid) GradientStrip(list.map { it.trim() }, Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    SmButton("Cancel", onDismiss)
                    SmButton("OK", { onConfirm(list.map { it.trim() }) }, kind = SmButtonKind.Primary, enabled = valid)
                }
            }
        }
    }
}

@Composable
private fun SaveColoursDialog(initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial) }
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 400.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                SmText("Save colours", size = 16.sp, weight = FontWeight.SemiBold)
                SmLabelled("Name for these band colours") {
                    SmField(
                        value = name,
                        onValueChange = { name = it.take(MAX_SCHEME_NAME) },
                        modifier = Modifier.fillMaxWidth(),
                        mono = false,
                        align = TextAlign.Start,
                        label = "Name for these band colours",
                        onEnter = { if (name.isNotBlank()) onConfirm(name) },
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    SmButton("Cancel", onDismiss)
                    SmButton("Save", { onConfirm(name) }, kind = SmButtonKind.Primary, enabled = name.isNotBlank())
                }
            }
        }
    }
}
