package app.squigmatch.android.eq

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import app.squigmatch.android.ui.theme.glassTint
import app.squigmatch.android.ui.theme.inputTopEdge

/** The band colours (ARGB, band order) of the editor's chosen scheme; empty outside the editor. */
val LocalBandColours = compositionLocalOf<List<Long>> { emptyList() }

/** Band [index]'s colour: the editor's scheme when there is one, else the plain palette. */
@Composable
fun bandColourAt(index: Int): Long = LocalBandColours.current.getOrNull(index) ?: bandColour(index)

/** True on a light theme (the band colours have their own lightness ramp for each). */
@Composable
fun isLightTheme(): Boolean = MaterialTheme.colorScheme.background.luminance() > 0.5f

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
    var open by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f)) {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                Text(colours.scheme, Modifier.weight(1f))
                GradientStrip(colours.stops(), Modifier.width(56.dp))
            }
            DropdownMenu(
                containerColor = glassTint(MenuDefaults.containerColor),
                expanded = open, onDismissRequest = { open = false }) {
                colours.names.forEach { name ->
                    DropdownMenuItem(
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                GradientStrip(colours.stops(name), Modifier.width(56.dp))
                                Text(name)
                            }
                        },
                        leadingIcon = if (name == colours.scheme) {
                            { Icon(Icons.Rounded.Check, null) }
                        } else {
                            null
                        },
                        onClick = { open = false; onChoose(name) },
                    )
                }
            }
        }
        IconButton(onClick = onRandomise) { Icon(Icons.Rounded.Casino, contentDescription = "Randomise colours") }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = "Colour scheme options") }
            DropdownMenu(
                containerColor = glassTint(MenuDefaults.containerColor),
                expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Randomise colours") }, onClick = { menu = false; onRandomise() })
                DropdownMenuItem(text = { Text("Custom colours…") }, onClick = { menu = false; editing = true })
                DropdownMenuItem(text = { Text("Save colours…") }, onClick = { menu = false; saving = true })
                colours.saved.keys.forEach { name ->
                    DropdownMenuItem(text = { Text("Delete “$name”") }, onClick = { menu = false; onDelete(name) })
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
    var stops by rememberSaveable { mutableStateOf(start.joinToString(",")) }
    val list = stops.split(",")
    val valid = list.size in MIN_STOPS..MAX_STOPS && list.all { Regex("^#[0-9A-Fa-f]{6}$").matches(it.trim()) }
    AlertDialog(
        containerColor = glassTint(AlertDialogDefaults.containerColor),
        onDismissRequest = onDismiss,
        title = { Text("Custom band colours") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Pick 2 to 5 colours, low frequencies first. Low bands are drawn darker and high bands lighter " +
                        "whatever you pick, and no two bands share a colour.",
                    style = MaterialTheme.typography.bodySmall,
                )
                list.forEachIndexed { k, stop ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val ok = Regex("^#[0-9A-Fa-f]{6}$").matches(stop.trim())
                        Box(
                            Modifier.size(32.dp).clip(RoundedCornerShape(8.dp))
                                .background(if (ok) Color(argbOf(stop.trim())) else Color.Transparent)
                                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp)),
                        )
                        OutlinedTextField(
                            value = stop,
                            onValueChange = { v -> stops = list.toMutableList().also { it[k] = v.take(7) }.joinToString(",") },
                            singleLine = true,
                            isError = !ok,
                            label = { Text("Colour ${k + 1}") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                            modifier = Modifier.weight(1f).inputTopEdge(hasFloatingLabel = stop.isNotEmpty(), cornerRadius = 4.dp),
                        )
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = { stops = (list + list.last()).joinToString(",") }, enabled = list.size < MAX_STOPS,
                    ) { Text("More") }
                    TextButton(onClick = { stops = list.dropLast(1).joinToString(",") }, enabled = list.size > MIN_STOPS) { Text("Fewer") }
                }
                if (valid) GradientStrip(list.map { it.trim() }, Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(list.map { it.trim() }) }, enabled = valid) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SaveColoursDialog(initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        containerColor = glassTint(AlertDialogDefaults.containerColor),
        onDismissRequest = onDismiss,
        title = { Text("Save colours") },
        text = {
            OutlinedTextField(
                value = name, onValueChange = { name = it.take(MAX_SCHEME_NAME) }, singleLine = true,
                label = { Text("Name for these band colours") }, modifier = Modifier.fillMaxWidth().inputTopEdge(hasFloatingLabel = name.isNotEmpty(), cornerRadius = 4.dp),
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(name) }, enabled = name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
