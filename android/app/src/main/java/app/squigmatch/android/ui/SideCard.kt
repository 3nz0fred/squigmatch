package app.squigmatch.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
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
fun SideCard(side: String, state: UiState, engine: EngineState, vm: MainViewModel, dot: Color, modifier: Modifier = Modifier) {
    val s = engine.side(side)
    val noun = engine.noun
    val title = if (side == "source") "What you have" else "What you want"
    val search = state.searchOf(side)
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current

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
            modifier = Modifier.fillMaxWidth(),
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
                            vm.pick(side, hit)
                            keyboard?.hide()
                            focus.clearFocus()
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
            Switch(checked = s.every, onCheckedChange = { vm.setEvery(side, it) }, enabled = s.loaded)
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
