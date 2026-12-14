package app.squigmatch.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.squigmatch.android.ui.theme.glassTint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import app.squigmatch.android.ui.theme.glassSafeTextColor
import app.squigmatch.android.ui.theme.inputTopEdge
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.squigmatch.android.EngineState
import app.squigmatch.android.MainViewModel
import app.squigmatch.android.SavedItem
import app.squigmatch.android.SearchHit
import app.squigmatch.android.UiState

/** One of the two cards: pick what you have (source) or what you want (target). */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SideCard(
    side: String, state: UiState, engine: EngineState, vm: MainViewModel, dot: Color, modifier: Modifier = Modifier,
    onCompare: ((String) -> Unit)? = null,
) {
    val s = engine.side(side)
    val noun = engine.noun
    val title = if (side == "source") "What you have" else "What you want"
    val search = state.searchOf(side)
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Windows parity: + Stack (the next pick is added to the average), Import file, Browse library.
    var stacking by remember(side) { mutableStateOf(false) }
    var browsing by remember(side) { mutableStateOf(false) }
    var importedFile by remember(side) { mutableStateOf<Pair<String, String>?>(null) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val file = withContext(Dispatchers.IO) { runCatching { readPickedFile(context, uri) }.getOrNull() }
            val averaged = s.loaded && !(side == "target" && engine.settings.targetCurve != null)
            when {
                file == null -> vm.say("Could not read that file.")
                averaged -> importedFile = file          // ask: replace the side, or add it to the average
                else -> vm.importLocal(side, file.first, file.second, stack = false)
            }
        }
    }

    SectionCard(title = title, dot = dot, modifier = modifier) {
        AnimatedVisibility(visible = side in state.loading) {
            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
        }
        Text(
            s.describe.ifBlank { if (side == "source") "No $noun yet" else "No target $noun yet" },
            style = MaterialTheme.typography.bodyLarge,
        )
        AnimatedVisibility(visible = s.loaded && (s.rig.isNotBlank() || s.reviewers > 0)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (s.rig.isNotBlank()) AssistChip(onClick = {}, label = { Text("Rig ${s.rig}") })
                if (s.reviewers > 0) AssistChip(onClick = {}, label = { Text(if (s.reviewers == 1) "1 reviewer" else "${s.reviewers} reviewers") })
            }
        }

        OutlinedTextField(
            value = search.text,
            onValueChange = { vm.search(side, it) },
            singleLine = true,
            enabled = state.indexReady,
            label = { Text(if (state.indexReady) "Search $noun or brand" else "Waiting for the index…") },
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = {
                if (search.text.isNotEmpty()) {
                    IconButton(onClick = { vm.search(side, "") }) { Icon(Icons.Rounded.Clear, "Clear search") }
                }
            },
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth().inputTopEdge(hasFloatingLabel = search.text.isNotEmpty()),
        )
        AnimatedVisibility(visible = search.searching) { LinearWavyProgressIndicator(Modifier.fillMaxWidth()) }
        // Results appear under the field: scroll them into view, above the keyboard.
        val results = remember { BringIntoViewRequester() }
        LaunchedEffect(search.hits) {
            if (search.hits.isNotEmpty()) {
                delay(150)  // let the list lay out first
                results.bringIntoView()
            }
        }
        AnimatedVisibility(visible = search.hits.isNotEmpty()) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.bringIntoViewRequester(results)) {
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    search.hits.forEach { hit ->
                        HitRow(hit) {
                            if (stacking) vm.stackAdd(side, hit.id) else vm.pick(side, hit)
                            stacking = false
                            keyboard?.hide()
                            focus.clearFocus()
                        }
                    }
                }
            }
        }

        // Browse library / Import file / + Stack / Stack all (the PC app's buttons of the same names)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedButton(onClick = { browsing = true }, enabled = state.indexReady) {
                Icon(Icons.Rounded.FolderOpen, null, Modifier.size(18.dp))
                Text("Browse…", Modifier.padding(start = 6.dp))
            }
            OutlinedButton(onClick = { importer.launch(arrayOf("text/plain", "text/csv", "text/*", "*/*")) }) {
                Icon(Icons.Rounded.FileOpen, null, Modifier.size(18.dp))
                Text("Import file…", Modifier.padding(start = 6.dp))
            }
            if (stacking) {
                FilledTonalButton(onClick = { stacking = false }) { Text("Cancel + Stack") }
            } else {
                OutlinedButton(onClick = { stacking = true }, enabled = state.indexReady) { Text("+ Stack") }
            }
            OutlinedButton(onClick = { vm.stackAll(side) }, enabled = s.variants.isNotEmpty()) { Text("Stack all") }
            // Compare hand-off: adds this side to the Compare tab and opens it (the caller does both).
            if (onCompare != null) TextButton(onClick = { onCompare(side) }, enabled = s.loaded) { Text("Compare") }
        }
        AnimatedVisibility(visible = stacking) {
            Text(
                "Search or browse, then pick a measurement to add to the $side's average.",
                style = MaterialTheme.typography.bodySmall, color = glassSafeTextColor(MaterialTheme.colorScheme.primary),
            )
        }
        if (browsing) {
            BrowseScreen(side, engine.kind, noun, engine.nounPlural, stacking, vm, onDismiss = { browsing = false; stacking = false })
        }
        importedFile?.let { file ->
            AlertDialog(
                containerColor = glassTint(AlertDialogDefaults.containerColor),
                onDismissRequest = { importedFile = null },
                title = { Text("Import ${file.first}") },
                text = { Text("Replace the current $side, or add this file to the $side average?") },
                confirmButton = {
                    TextButton(onClick = { importedFile = null; vm.importLocal(side, file.first, file.second, stack = true) }) {
                        Text("Add to average")
                    }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = { importedFile = null }) { Text("Cancel") }
                        TextButton(onClick = { importedFile = null; vm.importLocal(side, file.first, file.second, stack = false) }) {
                            Text("Replace")
                        }
                    }
                },
            )
        }

        // The target is either an IEM / headphone (above) or a target curve (the picker): one or the other.
        if (side == "target") {
            HorizontalDivider()
            Text(
                "Or use a target curve", style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TargetCurvePicker(state, engine, vm)
        }

        // The members of the average: one row each with a remove button, and Clear stack.
        AnimatedVisibility(visible = s.stack.size > 1) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "In the average (${s.stack.size}, median)", Modifier.weight(1f),
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = { vm.stackClear(side) }) { Text("Clear stack") }
                }
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState())) {
                        s.stack.forEach { m ->
                            ListItem(
                                headlineContent = { Text(m.title(), maxLines = 2, style = MaterialTheme.typography.bodyMedium) },
                                supportingContent = if (m.rig.isNotBlank()) ({ Text(if (m.local) "Local file · ${m.rig}" else "Rig ${m.rig}") }) else null,
                                trailingContent = {
                                    IconButton(onClick = { vm.stackRemove(side, m.index) }) {
                                        Icon(Icons.Rounded.Close, "Remove ${m.title()} from the average")
                                    }
                                },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            )
                        }
                    }
                }
            }
        }

        if (engine.saved.isNotEmpty()) {
            DropdownField(
                label = "My ${engine.nounPlural} & Favourites",
                value = "",
                options = engine.saved,
                optionLabel = { it.label },
                onSelect = { item: SavedItem ->
                    vm.loadSaved(side, item)
                    focus.clearFocus()
                },
                leading = { item ->
                    Icon(if (item.list == "owned") Icons.Rounded.Check else Icons.Rounded.Star, null)
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        AnimatedVisibility(visible = s.variants.size > 1) {
            DropdownField(
                label = "Variant",
                value = s.variants.getOrNull(s.variant) ?: "",
                options = s.variants.indices.toList(),
                optionLabel = { s.variants.getOrElse(it) { "" } },
                onSelect = { vm.setVariant(side, it) },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Every reviewer (median)", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Combine the measurements from all reviewers.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StyledSwitch(checked = s.every, onCheckedChange = { vm.setEvery(side, it) }, enabled = s.loaded)
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ToggleButton(
                checked = s.favourite, onCheckedChange = { vm.toggleList(side, "favourites") }, enabled = s.loaded,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) {
                Icon(if (s.favourite) Icons.Rounded.Star else Icons.Rounded.StarBorder, null, Modifier.size(ToggleButtonDefaults.IconSize))
                Text("Favourite", Modifier.padding(start = ToggleButtonDefaults.IconSpacing))
            }
            ToggleButton(
                checked = s.mine, onCheckedChange = { vm.toggleList(side, "owned") }, enabled = s.loaded,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) {
                Icon(Icons.Rounded.Check, null, Modifier.size(ToggleButtonDefaults.IconSize))
                Text("Mine", Modifier.padding(start = ToggleButtonDefaults.IconSpacing))
            }
        }
    }
}

@Composable
private fun HitRow(hit: SearchHit, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(hit.label, maxLines = 2) },
        supportingContent = if (hit.variants.size > 1) ({ Text("${hit.variants.size} variants") }) else null,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick, role = Role.Button),
    )
}

/** The swap button that sits between the two cards. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SwapButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        FilledTonalIconButton(
            onClick = onClick,
            modifier = Modifier.size(64.dp),
            shape = MaterialShapes.Cookie9Sided.toShape(),
        ) {
            Icon(Icons.Rounded.SwapVert, contentDescription = "Swap source and target", modifier = Modifier.size(32.dp))
        }
    }
}
