package app.squigmatch.android.ui

import app.squigmatch.shared.browse.BROWSE_SORTS
import app.squigmatch.shared.browse.BrowseFilters
import app.squigmatch.shared.browse.BrowseResult
import app.squigmatch.shared.browse.BrowseRow
import app.squigmatch.shared.browse.BrowseScope
import app.squigmatch.shared.browse.browseRigs


import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.squigmatch.android.ui.theme.inputTopEdge
import app.squigmatch.android.MainViewModel
import kotlinx.coroutines.delay

private const val ROW_LIMIT = 300

/**
 * "Browse library": every IEM / headphone of the index (or just My IEMs / Favourites) with the PC library window's
 * filters (brand, text, tips, nozzle, rig, only models with variants), sorting and Clear filters. Picking a row
 * loads it into [side] (or adds it to the side's average when [stacking]), then closes. Back closes it.
 * Opens as a full-screen dialog from the side card, so the app's navigation is untouched.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BrowseScreen(
    side: String,
    kind: String,
    noun: String,
    nounPlural: String,
    stacking: Boolean,
    vm: MainViewModel?,
    onDismiss: () -> Unit,
    // Compare: the browser as a plain picker (no Match side): rows go to [onPick], data comes from these two.
    onPick: ((BrowseRow) -> Unit)? = null,
    subtitle: String? = null,
    loadRows: (suspend (BrowseFilters, Int) -> BrowseResult?)? = null,
    loadBrands: (suspend (String) -> List<String>)? = null,
) {
    var filters by remember { mutableStateOf(BrowseFilters()) }
    var result by remember { mutableStateOf<BrowseResult?>(null) }
    var brands by remember { mutableStateOf<List<String>>(emptyList()) }

    LaunchedEffect(filters.scope) { brands = loadBrands?.invoke(filters.scope) ?: vm?.browseBrands(filters.scope) ?: emptyList() }
    LaunchedEffect(filters) {
        delay(180)   // wait for typing to pause
        result = (loadRows?.invoke(filters, ROW_LIMIT) ?: vm?.browse(filters, ROW_LIMIT)) ?: result
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Close the library") }
                    Column(Modifier.weight(1f)) {
                        Text("Browse $nounPlural", style = MaterialTheme.typography.titleLarge)
                        Text(
                            subtitle ?: if (stacking) "Pick one to add to the ${side}'s average" else "Pick one to use as the $side",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (filters.activeCount > 0) {
                        TextButton(onClick = { filters = filters.cleared() }) { Text("Clear filters (${filters.activeCount})") }
                    }
                }

                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BrowseScope.ALL_SCOPES.forEach { scope ->
                            FilterChip(
                                selected = filters.scope == scope,
                                onClick = { filters = filters.copy(scope = scope, brand = "") },
                                label = { Text(scopeLabel(scope, nounPlural)) },
                            )
                        }
                    }
                    OutlinedTextField(
                        value = filters.text, onValueChange = { filters = filters.copy(text = it) }, singleLine = true,
                        label = { Text("Model, brand or reviewer (all words must match)") },
                        trailingIcon = {
                            if (filters.text.isNotEmpty()) {
                                IconButton(onClick = { filters = filters.copy(text = "") }) { Icon(Icons.Rounded.Clear, "Clear text") }
                            }
                        },
                        shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().inputTopEdge(hasFloatingLabel = filters.text.isNotEmpty()),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DropdownField(
                            label = "Brand", value = filters.brand.ifEmpty { "Any brand" },
                            options = listOf("") + brands, optionLabel = { it.ifEmpty { "Any brand" } },
                            onSelect = { filters = filters.copy(brand = it) }, modifier = Modifier.weight(1f),
                        )
                        DropdownField(
                            label = "Rig", value = filters.rig.ifEmpty { "Any rig" },
                            options = listOf("") + browseRigs(kind), optionLabel = { it.ifEmpty { "Any rig" } },
                            onSelect = { filters = filters.copy(rig = it) }, modifier = Modifier.weight(1f),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = filters.tips, onValueChange = { filters = filters.copy(tips = it) }, singleLine = true,
                            label = { Text("Tips contain") }, placeholder = { Text("spinfit, foam") },
                            shape = MaterialTheme.shapes.large, modifier = Modifier.weight(1f).inputTopEdge(hasFloatingLabel = filters.tips.isNotEmpty()),
                        )
                        OutlinedTextField(
                            value = filters.nozzle, onValueChange = { filters = filters.copy(nozzle = it) }, singleLine = true,
                            label = { Text("Nozzle / mode") }, placeholder = { Text("rumble, red") },
                            shape = MaterialTheme.shapes.large, modifier = Modifier.weight(1f).inputTopEdge(hasFloatingLabel = filters.nozzle.isNotEmpty()),
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Only models with variants", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        StyledSwitch(checked = filters.variantsOnly, onCheckedChange = { filters = filters.copy(variantsOnly = it) })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        DropdownField(
                            label = "Sort by", value = BROWSE_SORTS.firstOrNull { it.first == filters.sort }?.second ?: "",
                            options = BROWSE_SORTS, optionLabel = { it.second },
                            onSelect = { filters = filters.copy(sort = it.first) }, modifier = Modifier.weight(1f),
                        )
                        FilterChip(
                            selected = filters.desc, onClick = { filters = filters.copy(desc = !filters.desc) },
                            label = { Text(if (filters.desc) "Z → A" else "A → Z") },
                        )
                    }
                    Text(
                        result?.countText() ?: "Loading…", style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider()
                LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                    items(result?.rows ?: emptyList()) { row ->
                        BrowseRowItem(row) {
                            if (onPick != null) onPick(row) else vm?.pickRow(side, row, stacking)
                            onDismiss()
                        }
                    }
                }
            }
        }
    }
}

private fun scopeLabel(scope: String, nounPlural: String) = when (scope) {
    BrowseScope.OWNED -> "My $nounPlural"
    BrowseScope.FAVOURITES -> "Favourites"
    else -> "All $nounPlural"
}

@Composable
private fun BrowseRowItem(row: BrowseRow, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(row.model.ifBlank { row.label }, maxLines = 2) },
        supportingContent = {
            Text(listOf(row.brand, row.reviewer, row.rig, row.variantLabel).filter { it.isNotBlank() }.joinToString(" · "), maxLines = 2)
        },
        trailingContent = {
            Row {
                if (row.fav) Icon(Icons.Rounded.Star, "Favourite")
                if (row.mine) Icon(Icons.Rounded.Check, "Mine")
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick, role = Role.Button),
    )
}
