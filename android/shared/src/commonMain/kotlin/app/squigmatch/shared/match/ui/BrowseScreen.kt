package app.squigmatch.shared.match.ui

import androidx.compose.foundation.background
import androidx.compose.material.icons.rounded.Close
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Star
import app.squigmatch.shared.ui.components.SmButtonKind
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key as contentKey
import app.squigmatch.shared.ui.tokens.SmDensity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.squigmatch.shared.browse.BROWSE_SORTS
import app.squigmatch.shared.browse.BrowseRow
import app.squigmatch.shared.browse.BrowseScope
import app.squigmatch.shared.browse.browseRigs
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.Side
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmChip
import app.squigmatch.shared.ui.components.SmDropdown
import app.squigmatch.shared.ui.components.SmField
import app.squigmatch.shared.ui.components.SmLabelled
import app.squigmatch.shared.ui.components.SmSwitchRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens

/**
 * "Browse library": every IEM / headphone of the index (or just My IEMs / Favourites) with the PC library window's filters
 * (brand, text, tips, nozzle, rig, only models with variants), sorting and Clear filters. Picking a row loads it into the side
 * the view model opened it for (or adds it to the side's average when the side's + Stack is on), then closes. Opens as a
 * full-screen dialog from the side card, so the app's navigation is untouched.
 */
@Composable
fun BrowseScreen(vm: MatchViewModel, engine: app.squigmatch.shared.EngineState) {
    val side = vm.browsing ?: return
    val t = LocalSmTokens.current
    val stacking = side in vm.stackArmed
    val close: () -> Unit = { vm.closeBrowse(); if (stacking) vm.toggleStackMode(side) }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(t.bg)) {
            BrowseBody(vm, engine, side, close, Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing))
        }
    }
}

/**
 * The library as a panel over the page (the wide layout): the same filters, list and picking as [BrowseScreen], on a raised panel
 * that leaves the window's title bar free; a click outside it closes it.
 */
@Composable
fun BrowsePanel(vm: MatchViewModel, engine: app.squigmatch.shared.EngineState, modifier: Modifier = Modifier) {
    val side = vm.browsing ?: return
    val t = LocalSmTokens.current
    val stacking = side in vm.stackArmed
    val close: () -> Unit = { vm.closeBrowse(); if (stacking) vm.toggleStackMode(side) }
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier.fillMaxSize().background(t.shadow.copy(alpha = 0.55f))
            .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null, onClick = close)
            // Escape closes it, wherever the focus is inside (a preview event reaches this parent first)
            .onPreviewKeyEvent { e -> if (e.type == KeyEventType.KeyDown && e.key == Key.Escape) { close(); true } else false },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.padding(24.dp).widthIn(max = 880.dp).fillMaxWidth().fillMaxHeight().clip(shape).background(t.bg, shape).border(1.dp, t.line2, shape)
                .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null, onClick = {}),
        ) { BrowseBody(vm, engine, side, close, Modifier.fillMaxSize().padding(14.dp), closeIcon = Icons.Rounded.Close, focusSearch = true) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BrowseBody(
    vm: MatchViewModel, engine: app.squigmatch.shared.EngineState, side: Side, close: () -> Unit, modifier: Modifier,
    closeIcon: androidx.compose.ui.graphics.vector.ImageVector = Icons.AutoMirrored.Rounded.ArrowBack,
    /** The wide panel opens with its search focused (the phone's screen doesn't, so no keyboard jumps up). */
    focusSearch: Boolean = false,
) {
    val search = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { if (focusSearch) search.requestFocus() }
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val filters = vm.browseFilters
    val result = vm.browseResult
    val desktop = d == SmDensity.Desktop
    val stacking = side in vm.stackArmed
    var brands by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(filters.scope) { brands = vm.browseBrands(filters.scope) }

    run {
        run {
            Column(modifier) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                    SmButton(null, close, icon = closeIcon, contentDescription = "Close the library")
                    Column(Modifier.weight(1f).padding(start = 4.dp)) {
                        SmText("Browse ${engine.nounPlural}", size = 22.sp, weight = FontWeight.SemiBold, maxLines = 1)
                        SmText(
                            if (stacking) "Pick one to add to the ${side.key}'s average" else "Pick one to use as the ${side.key}",
                            color = t.tx2, size = d.small, maxLines = 2,
                        )
                    }
                    if (filters.activeCount > 0) SmButton("Clear filters (${filters.activeCount})", { vm.updateBrowseFilters(filters.cleared()) })
                }

                Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BrowseScope.ALL_SCOPES.forEach { scope ->
                            SmChip(
                                scopeLabel(scope, engine.nounPlural), selected = filters.scope == scope,
                                onClick = { vm.updateBrowseFilters(filters.copy(scope = scope, brand = "")) },
                            )
                        }
                    }
                    SmLabelled("Model, brand or reviewer (all words must match)") {
                        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                            SmField(filters.text, { vm.updateBrowseFilters(filters.copy(text = it)) }, Modifier.weight(1f), mono = false, align = TextAlign.Start, label = "Search the library", focusRequester = search)
                            if (filters.text.isNotEmpty()) SmButton("Clear", { vm.updateBrowseFilters(filters.copy(text = "")) }, contentDescription = "Clear text")
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmDropdown(
                            value = filters.brand.ifEmpty { "Any brand" }, options = listOf("") + brands, optionLabel = { it.ifEmpty { "Any brand" } },
                            onSelect = { vm.updateBrowseFilters(filters.copy(brand = it)) }, label = "Brand", modifier = Modifier.weight(1f),
                        )
                        SmDropdown(
                            value = filters.rig.ifEmpty { "Any rig" }, options = listOf("") + browseRigs(vm.kind), optionLabel = { it.ifEmpty { "Any rig" } },
                            onSelect = { vm.updateBrowseFilters(filters.copy(rig = it)) }, label = "Rig", modifier = Modifier.weight(1f),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmLabelled("Tips contain (spinfit, foam)", Modifier.weight(1f)) {
                            SmField(filters.tips, { vm.updateBrowseFilters(filters.copy(tips = it)) }, Modifier.fillMaxWidth(), mono = false, align = TextAlign.Start)
                        }
                        SmLabelled("Nozzle / mode (rumble, red)", Modifier.weight(1f)) {
                            SmField(filters.nozzle, { vm.updateBrowseFilters(filters.copy(nozzle = it)) }, Modifier.fillMaxWidth(), mono = false, align = TextAlign.Start)
                        }
                    }
                    SmSwitchRow("Only models with variants", filters.variantsOnly, { vm.updateBrowseFilters(filters.copy(variantsOnly = it)) })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                        SmDropdown(
                            value = BROWSE_SORTS.firstOrNull { it.first == filters.sort }?.second ?: "", options = BROWSE_SORTS, optionLabel = { it.second },
                            onSelect = { vm.updateBrowseFilters(filters.copy(sort = it.first)) }, label = "Sort by", modifier = Modifier.weight(1f),
                        )
                        SmChip(if (filters.desc) "Z \u2192 A" else "A \u2192 Z", selected = filters.desc, onClick = { vm.updateBrowseFilters(filters.copy(desc = !filters.desc)) })
                    }
                    if (desktop && result.matched > MatchViewModel.BROWSE_LIMIT) {
                        val start = vm.browseOffset
                        val end = start + result.rows.size
                        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                            SmText("Showing ${start + 1} to $end of ${result.matched} matches", Modifier.weight(1f), color = t.tx2, size = d.small)
                            SmButton("Previous", { vm.browsePage(false) }, enabled = !vm.browseBusy && start > 0)
                            SmButton("Next", { vm.browsePage(true) }, enabled = !vm.browseBusy && end < result.matched)
                        }
                    } else {
                        SmText(if (vm.browseBusy && result.rows.isEmpty()) "Loading\u2026" else result.countText(), color = t.tx2, size = d.small, weight = FontWeight.Medium)
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(t.line2))
                contentKey(vm.browseOffset) {
                    LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                        itemsIndexed(result.rows, key = { i, r -> "${r.id}/${r.variant}/${r.savedId}/$i" }) { _, row ->
                            BrowseRowItem(row, vm, onLoad = { destination ->
                                vm.pickRow(row, false, destination)
                                if (stacking) close()
                            }) {
                                vm.pickRow(row, stacking)
                                if (stacking) close()
                            }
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
private fun BrowseRowItem(row: BrowseRow, vm: MatchViewModel, onLoad: (Side) -> Unit, onClick: () -> Unit) {
    val d = LocalSmDensity.current
    val item = Modifier.fillMaxWidth().defaultMinSize(minHeight = d.target + 8.dp)
        .clickable(onClick = onClick, role = Role.Button)
    if (d == SmDensity.Desktop) {
        Row(item.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            BrowseDescription(row, Modifier.weight(1f).padding(end = 8.dp))
            BrowseActions(row, vm, onLoad)
        }
    } else {
        Column(item.padding(horizontal = 16.dp, vertical = 6.dp)) {
            BrowseDescription(row, Modifier)
            BrowseActions(row, vm, onLoad)
        }
    }
}

@Composable
private fun BrowseDescription(row: BrowseRow, modifier: Modifier) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    Column(modifier) {
        SmText(row.model.ifBlank { row.label }, maxLines = 2)
        SmText(listOf(row.brand, row.reviewer, row.rig, row.variantLabel).filter { it.isNotBlank() }.joinToString(" \u00b7 "), color = t.tx2, size = d.small, maxLines = 2)
    }
}

@Composable
private fun BrowseActions(row: BrowseRow, vm: MatchViewModel, onLoad: (Side) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (!row.local) {
            SmButton(null, { vm.toggleRow(row, "favourites") }, icon = Icons.Rounded.Star,
                kind = if (row.fav) SmButtonKind.Primary else SmButtonKind.Plain,
                tooltip = if (row.fav) "Remove ${row.label} from favourites" else "Add ${row.label} to favourites")
            if (!row.curve) SmButton(null, { vm.toggleRow(row, "owned") }, icon = Icons.Rounded.Check,
                kind = if (row.mine) SmButtonKind.Primary else SmButtonKind.Plain,
                tooltip = if (row.mine) "Remove ${row.label} from Mine" else "Add ${row.label} to Mine")
        }
        if (!row.curve) SmButton("Source", { onLoad(Side.Source) }, contentDescription = "Use ${row.label} as source")
        SmButton("Target", { onLoad(Side.Target) }, contentDescription = "Use ${row.label} as target")
    }
}
