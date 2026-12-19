package app.squigmatch.android.compare

import app.squigmatch.shared.compare.CmpCurve
import app.squigmatch.shared.compare.CmpSeries
import app.squigmatch.shared.compare.CmpSetRow
import app.squigmatch.shared.compare.CmpShare
import app.squigmatch.shared.compare.CmpState


import androidx.activity.compose.rememberLauncherForActivityResult
import app.squigmatch.android.ui.StyledSwitch
import app.squigmatch.android.ui.StyledSlider
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.chart.ChartColors
import app.squigmatch.android.ui.BrowseScreen
import app.squigmatch.android.ui.CurveList
import app.squigmatch.shared.match.fileStem
import app.squigmatch.android.ui.readPickedFile
import app.squigmatch.android.ui.theme.SheenButton
import app.squigmatch.android.ui.theme.glassSafeTextColor
import app.squigmatch.android.ui.theme.glassTint
import app.squigmatch.android.ui.theme.inputTopEdge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The Compare tab's sheets: one curve's controls, "+ Add", Share / Import, and the saved sets.

private val KINDS = listOf("iem" to "IEMs", "headphone" to "Headphones")

// ---- one curve

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CurveSheet(
    curve: CmpCurve,
    series: CmpSeries?,
    state: CmpState,
    onDismiss: () -> Unit,
    onColour: (String) -> Unit,
    onOffset: (Double) -> Unit,
    onPin: (Boolean) -> Unit,
    onHide: (Boolean) -> Unit,
    onBaseline: () -> Unit,
    onUse: (side: String) -> Unit,
    onRemove: () -> Unit,
) {
    val surface = ChartColors.fromScheme().background.toArgb()
    ModalBottomSheet(
        containerColor = glassTint(BottomSheetDefaults.ContainerColor),
        contentColor = contentColorFor(BottomSheetDefaults.ContainerColor),
        onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Dot(curve.colour, surface, 16)
                Column(Modifier.weight(1f)) {
                    Text(curve.title(), style = MaterialTheme.typography.titleMedium, maxLines = 3)
                    val sub = curveSubtitle(curve)
                    if (sub.isNotBlank()) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            imbalanceText(series)?.let {
                Text(
                    "! $it", style = MaterialTheme.typography.bodySmall, color = glassSafeTextColor(MaterialTheme.colorScheme.error),
                )
            }

            // colour
            Text("Colour", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val choices = (state.palette + curve.colour).filter { it.isNotBlank() }.distinct()
                for (hex in choices) {
                    val argb = parseHexColour(hex) ?: continue
                    val ring = if (hex.equals(curve.colour, ignoreCase = true)) {
                        Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                    } else Modifier
                    Box(
                        Modifier.size(36.dp).clip(CircleShape).background(Color(argb)).then(ring)
                            .clickable { onColour(hex) },
                    )
                }
            }

            // offset
            var offset by remember(curve.id, curve.offsetDb) { mutableStateOf(curve.offsetDb.toFloat()) }
            val range = state.offsetRange.toFloat()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Level offset", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                Text(offsetText(snapOffset(offset.toDouble(), range.toDouble())), style = MaterialTheme.typography.labelLarge)
                TextButton(onClick = { offset = 0f; onOffset(0.0) }, enabled = offset != 0f) { Text("Reset") }
            }
            StyledSlider(
                value = offset, onValueChange = { offset = it }, valueRange = -range..range,
                steps = (range * 4).toInt() - 1,
                onValueChangeFinished = { onOffset(snapOffset(offset.toDouble(), range.toDouble())) },
            )

            SwitchRow("Pin (kept when you clear)", curve.pinned, onPin)
            SwitchRow("Hide from the chart", curve.hidden, onHide)

            OutlinedButton(onClick = onBaseline, modifier = Modifier.fillMaxWidth()) {
                Text(if (state.baselineId == curve.id) "Stop using as baseline" else "Set as baseline")
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { onUse("source") }, enabled = !curve.isTarget && curve.loaded, modifier = Modifier.weight(1f)) {
                    Text("Use as source")
                }
                FilledTonalButton(onClick = { onUse("target") }, enabled = curve.loaded, modifier = Modifier.weight(1f)) {
                    Text("Use as target")
                }
            }
            TextButton(onClick = onRemove, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.Delete, null, Modifier.size(18.dp))
                Text("Remove from comparison", Modifier.padding(start = 6.dp), color = glassSafeTextColor(MaterialTheme.colorScheme.error))
            }
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        StyledSwitch(checked = checked, onCheckedChange = onChange)
    }
}

// ---- + Add

private enum class AddPage { Main, Targets }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AddSheet(vm: CompareViewModel, ui: CompareUi, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf(AddPage.Main) }
    var browsing by remember { mutableStateOf(false) }
    val atCapNow = atCap(ui.count + ui.pending.count { it.error == null })
    val noun = if (ui.addKind == "headphone") "headphone" else "IEM"
    val nounPlural = if (ui.addKind == "headphone") "headphones" else "IEMs"

    LaunchedEffect(ui.addKind) { vm.prepareIndex() }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val file = withContext(Dispatchers.IO) { runCatching { readPickedFile(context, uri) }.getOrNull() }
            if (file == null) vm.say("Could not read that file.") else { vm.addLocal(fileStem(file.first), file.second); onDismiss() }
        }
    }

    ModalBottomSheet(
        containerColor = glassTint(BottomSheetDefaults.ContainerColor),
        contentColor = contentColorFor(BottomSheetDefaults.ContainerColor),
        onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (page == AddPage.Targets) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { page = AddPage.Main }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                    Text("Add a target curve", style = MaterialTheme.typography.titleMedium)
                }
                LaunchedEffect(ui.addKind) { vm.loadTargets() }
                CurveList(
                    all = ui.targets, loading = ui.targetsLoading, onRetry = { vm.loadTargets(force = true) },
                    onPick = { vm.addTarget(ui.addKind, it); onDismiss() },
                )
            } else {
                Text("Add to the comparison", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 8.dp))
                if (atCapNow) {
                    Text(capMessage(), style = MaterialTheme.typography.bodyMedium, color = glassSafeTextColor(MaterialTheme.colorScheme.error), modifier = Modifier.padding(horizontal = 8.dp))
                }
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    KINDS.forEachIndexed { i, (key, label) ->
                        SegmentedButton(
                            selected = ui.addKind == key, onClick = { vm.setAddKind(key) },
                            shape = SegmentedButtonDefaults.itemShape(index = i, count = KINDS.size),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(label) }
                    }
                }
                OutlinedTextField(
                    value = ui.searchText, onValueChange = { vm.search(it) }, singleLine = true, enabled = ui.indexReady,
                    label = { Text(if (ui.indexReady) "Search $noun or brand" else "Loading the index…") },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    trailingIcon = {
                        if (ui.searchText.isNotEmpty()) IconButton(onClick = { vm.search("") }) { Icon(Icons.Rounded.Clear, "Clear search") }
                    },
                    shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().inputTopEdge(hasFloatingLabel = ui.searchText.isNotEmpty()),
                )
                if (ui.searching || !ui.indexReady) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                    ui.hits.forEach { hit ->
                        ListItem(
                            headlineContent = { Text(hit.label, maxLines = 2) },
                            supportingContent = if (hit.variants.size > 1) ({ Text("${hit.variants.size} variants: the first is added; Browse lists each") }) else null,
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.fillMaxWidth().clickable(enabled = !atCapNow) {
                                vm.addEntry(ui.addKind, hit.id, 0, hit.label); onDismiss()
                            },
                        )
                    }
                }
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { browsing = true }, enabled = ui.indexReady && !atCapNow, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.FolderOpen, null, Modifier.size(18.dp))
                        Text("Browse", Modifier.padding(start = 6.dp))
                    }
                    OutlinedButton(onClick = { page = AddPage.Targets }, enabled = !atCapNow, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.Star, null, Modifier.size(18.dp))
                        Text("Target", Modifier.padding(start = 6.dp))
                    }
                    OutlinedButton(
                        onClick = { importer.launch(arrayOf("text/plain", "text/csv", "text/*", "*/*")) },
                        enabled = !atCapNow, modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.FileOpen, null, Modifier.size(18.dp))
                        Text("File", Modifier.padding(start = 6.dp))
                    }
                }
            }
        }
    }

    if (browsing) {
        BrowseScreen(
            side = "compare", kind = ui.addKind, noun = noun, nounPlural = nounPlural, stacking = false, vm = null,
            onDismiss = { browsing = false },
            onPick = { row ->
                browsing = false
                // A saved row (My IEMs / Favourites) goes by its saved id, negative as the engine's load() takes it.
                vm.addEntry(ui.addKind, if (row.isSaved) -row.savedId - 1 else row.id, row.variant, row.label.ifBlank { row.model })
                onDismiss()
            },
            subtitle = "Pick one to add to the comparison",
            loadRows = { filters, limit -> vm.browse(filters, limit) },
            loadBrands = { scope -> vm.browseBrands(scope) },
        )
    }
}

// ---- share and import

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShareSheet(share: CmpShare?, onImport: (text: String, replace: Boolean) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    ModalBottomSheet(
        containerColor = glassTint(BottomSheetDefaults.ContainerColor),
        contentColor = contentColorFor(BottomSheetDefaults.ContainerColor),
        onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Share this comparison", style = MaterialTheme.typography.titleLarge)
            if (share == null) {
                LinearWavyIndicator()
            } else {
                Text("SquigMatch code (opens in SquigMatch, keeps colours, offsets and settings)", style = MaterialTheme.typography.labelLarge)
                OutlinedTextField(value = share.code, onValueChange = {}, readOnly = true, maxLines = 3, modifier = Modifier.fillMaxWidth().inputTopEdge(hasLabel = false, cornerRadius = 4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { copyText(context, "SquigMatch comparison", share.code) }) { Text("Copy code") }
                    OutlinedButton(onClick = { shareText(context, share.code) }) { Text("Share code") }
                }
                val squigLink = share.squigLink
                if (squigLink != null) {
                    Text("squig.link address (opens in a browser)", style = MaterialTheme.typography.labelLarge)
                    OutlinedTextField(value = squigLink, onValueChange = {}, readOnly = true, maxLines = 3, modifier = Modifier.fillMaxWidth().inputTopEdge(hasLabel = false, cornerRadius = 4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { copyText(context, "squig link", squigLink) }) { Text("Copy link") }
                        OutlinedButton(onClick = { shareText(context, squigLink) }) { Text("Share link") }
                    }
                } else {
                    Text(
                        "A squig.link address needs every measurement from one site, so only the code is offered.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider()
            Text("Import", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = text, onValueChange = { text = it }, label = { Text("Code or squig.link address") },
                maxLines = 3, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().inputTopEdge(hasFloatingLabel = text.isNotEmpty()),
                trailingIcon = {
                    TextButton(onClick = { text = clipboardText(context) }) { Text("Paste") }
                },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SheenButton(onClick = { onImport(text, true) }, enabled = text.isNotBlank()) { Text("Replace") }
                OutlinedButton(onClick = { onImport(text, false) }, enabled = text.isNotBlank()) { Text("Add to the list") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LinearWavyIndicator() = LinearWavyProgressIndicator(Modifier.fillMaxWidth())

private fun clipboardText(context: android.content.Context): String {
    val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    return cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty().trim()
}

// ---- saved sets

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OpenSetSheet(sets: List<CmpSetRow>, onOpen: (String) -> Unit, onDelete: (String) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(
        containerColor = glassTint(BottomSheetDefaults.ContainerColor),
        contentColor = contentColorFor(BottomSheetDefaults.ContainerColor),
        onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Text("Saved sets", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            if (sets.isEmpty()) {
                Text(
                    "Nothing saved yet. Use Save set… in the menu.",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
            }
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                sets.forEach { set ->
                    ListItem(
                        headlineContent = { Text(set.name) },
                        supportingContent = { Text(if (set.curves == 1) "1 curve" else "${set.curves} curves") },
                        trailingContent = {
                            IconButton(onClick = { onDelete(set.id) }) { Icon(Icons.Rounded.Delete, "Delete ${set.name}") }
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.clickable { onOpen(set.id) },
                    )
                }
            }
        }
    }
}
