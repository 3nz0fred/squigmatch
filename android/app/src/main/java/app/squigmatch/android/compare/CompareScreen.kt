package app.squigmatch.android.compare

import app.squigmatch.shared.compare.CmpCurve
import app.squigmatch.shared.compare.CmpSeries
import app.squigmatch.shared.compare.CmpState

import app.squigmatch.android.ui.theme.GlassStatusPill
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.squigmatch.shared.chart.ChartColors
import app.squigmatch.android.chart.CompareChart
import app.squigmatch.shared.chart.FreqWindow
import app.squigmatch.android.chart.toChartData
import app.squigmatch.android.ui.NumberField
import app.squigmatch.android.ui.theme.GlassBar
import app.squigmatch.android.ui.theme.GlassClickSurface
import app.squigmatch.android.ui.theme.GlassStrip
import app.squigmatch.android.ui.theme.GlassSurface
import app.squigmatch.android.ui.theme.SheenButton
import app.squigmatch.android.ui.theme.glassBarColors
import app.squigmatch.android.ui.theme.glassContainer
import app.squigmatch.android.ui.theme.glassSafeTextColor
import app.squigmatch.android.ui.theme.glassTint
import app.squigmatch.android.ui.theme.inputTopEdge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val BUTTON_ZOOM = 2f
private const val DB_ZOOM_STEP = 1.5f
private const val MAX_DB_ZOOM = 40f

/** What the curve sheet is open for. */
private data class SheetFor(val id: String)

/** The ⋮ menu's dialogs. */
private enum class Dialogs { None, SaveSet, OpenSet, Share }

/**
 * The Compare tab: many curves on one chart (squig.link style). From the top: the chip row (Normalise, Baseline,
 * Smoothing, Channels), the chart, the legend, the curve list and "+ Add". Everything is kept by [vm]; the engine does
 * the maths. [onUse] hands a curve to Match ("Use as source / target") and [onSettings] opens Settings.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun CompareScreen(
    vm: CompareViewModel,
    onSettings: () -> Unit,
    onUse: (curveId: String, side: String) -> Unit,
    onMessage: (String) -> Unit,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = ChartColors.fromScheme()
    var menu by remember { mutableStateOf(false) }
    var dialog by rememberSaveable { mutableStateOf(Dialogs.None) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var addingRef by rememberSaveable { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<SheetFor?>(null) }
    var view by remember { mutableStateOf(FreqWindow.FULL) }
    var dbZoom by remember { mutableStateOf(1f) }

    LaunchedEffect(ui.message) {
        val m = ui.message ?: return@LaunchedEffect
        onMessage(m)
        vm.messageShown()
    }

    val csvSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val file = vm.csv() ?: return@launch
            val ok = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(file.text.toByteArray()) } }.isSuccess
            }
            onMessage(if (ok) "Saved ${file.name}." else "Could not save the file.")
        }
    }

    val state = ui.state
    val chartData = remember(ui.render, colors.background) { ui.render?.toChartData(colors.background.toArgb()) }

    Scaffold(
        containerColor = glassContainer(MaterialTheme.colorScheme.background),
        contentColor = contentColorFor(MaterialTheme.colorScheme.background),
        topBar = {
            GlassBar {
                TopAppBar(
                    colors = glassBarColors(),
                    title = { Text("Compare") },
                    actions = {
                        IconButton(onClick = { vm.openShare(); dialog = Dialogs.Share },) {
                            Icon(Icons.Rounded.Share, contentDescription = "Share")
                        }
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = "More") }
                            DropdownMenu(
                                containerColor = glassTint(MenuDefaults.containerColor),
                                expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text("Save set…") }, enabled = ui.count > 0,
                                    onClick = { menu = false; dialog = Dialogs.SaveSet },
                                )
                                DropdownMenuItem(
                                    text = { Text("Open set…") },
                                    onClick = { menu = false; vm.refreshSets(); dialog = Dialogs.OpenSet },
                                )
                                DropdownMenuItem(
                                    text = { Text("Export CSV") }, enabled = ui.count > 0,
                                    onClick = { menu = false; csvSaver.launch("SquigMatch comparison.csv") },
                                )
                                DropdownMenuItem(
                                    text = { Text("Clear (keep pinned)") }, enabled = ui.count > 0,
                                    onClick = { menu = false; vm.clear(keepPinned = true) },
                                )
                            }
                        }
                        IconButton(onClick = onSettings) { Icon(Icons.Rounded.Settings, contentDescription = "Settings") }
                    },
                )
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (ui.busy != null) {
                item(key = "busy") {
                    GlassStrip(Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                            Text(ui.busy!!, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }

            if (ui.isEmpty && !ui.restoring) {
                item(key = "empty") { EmptyState(onAdd = { adding = true }) }
            } else if (state != null) {
                item(key = "chips") { ChipRow(state, vm) }
                item(key = "chart") {
                    CompareChart(
                        data = chartData,
                        modifier = Modifier.fillMaxWidth().height(300.dp),
                        colors = colors,
                        freqWindow = view.toPair(),
                        onZoomGesture = { anchor, pan, zoom -> view = view.transformed(zoom, anchor, pan) },
                        onDoubleTap = { view = FreqWindow.FULL; dbZoom = 1f },
                        dbZoom = dbZoom,
                    )
                }
                item(key = "zoom") {
                    GlassStrip(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("%.1f×".format(view.zoom), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                            IconButton(onClick = { view = view.transformed(BUTTON_ZOOM, anchor = 0.5f) }) { Icon(Icons.Rounded.ZoomIn, "Zoom in") }
                            IconButton(onClick = { view = view.transformed(1f / BUTTON_ZOOM, anchor = 0.5f) }) { Icon(Icons.Rounded.ZoomOut, "Zoom out") }
                            TextButton(onClick = { dbZoom = (dbZoom * DB_ZOOM_STEP).coerceAtMost(MAX_DB_ZOOM) }) { Text("dB +") }
                            TextButton(onClick = { dbZoom = (dbZoom / DB_ZOOM_STEP).coerceAtLeast(1f) }) { Text("dB −") }
                            IconButton(onClick = { view = FreqWindow.FULL; dbZoom = 1f }) { Icon(Icons.Rounded.RestartAlt, "Reset zoom") }
                        }
                    }
                }
                ui.render?.rigWarning?.takeIf { it.isNotBlank() }?.let { warning ->
                    item(key = "rig") {
                        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.tertiaryContainer) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    warning, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                )
                                // Rig converter: offered when the two rigs are IEM measurements and no converter is installed
                                if (!state.converter.installed && "no compensation curve" in warning) {
                                    LoadConverterButton(installed = false, onChanged = { vm.converterChanged() })
                                }
                            }
                        }
                    }
                }
                // A target from another rig is never an error: one line says it is shown as it is
                ui.render?.notes.orEmpty().forEach { note ->
                    item(key = "note-$note") {
                        GlassStrip(Modifier.fillMaxWidth()) {
                            Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if ((ui.render?.truncated ?: 0) > 0) {
                    item(key = "truncated") {
                        GlassStatusPill {
                            Text(capMessage(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                item(key = "legend") {
                    Legend(
                        legendItems(ui.render), surface = colors.background.toArgb(),
                        onToggle = { item -> vm.setHidden(item.id, item.visible) },
                        onOpen = { item -> sheet = SheetFor(item.id) },
                    )
                }
                item(key = "list-head") {
                    GlassStrip(Modifier.fillMaxWidth()) {
                        Text(
                            if (state.count == 1) "1 curve" else "${state.count} curves",
                            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(state.curves.size, key = { state.curves[it].id }) { i ->
                    val curve = state.curves[i]
                    CurveRow(
                        curve = curve, series = ui.render?.series?.firstOrNull { it.id == curve.id },
                        isBaseline = state.baselineId == curve.id, surface = colors.background.toArgb(),
                        onOpen = { sheet = SheetFor(curve.id) },
                    )
                }
            }
            items(ui.pending.size, key = { "pending-${ui.pending[it].key}" }) { i ->
                val p = ui.pending[i]
                PendingCurveRow(p, onRetry = { vm.retry(p.key) }, onDismiss = { vm.dismissPending(p.key) })
            }
            if (state != null && !ui.isEmpty) {
                // References: dashed targets behind the curves, in their own list (not counted in the curve cap)
                item(key = "refs-head") {
                    GlassStrip(Modifier.fillMaxWidth()) {
                        Text("References", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                items(state.references.size, key = { "ref-${state.references[it].id}" }) { i ->
                    val ref = state.references[i]
                    ReferenceRow(
                        curve = ref, series = ui.render?.series?.firstOrNull { it.id == ref.id },
                        onToggle = { hide -> vm.setRefHidden(ref.id, hide) }, onRemove = { vm.removeReference(ref.id) },
                    )
                }
                items(ui.refPendingTitles.size, key = { "ref-pending-$it-${ui.refPendingTitles[it]}" }) { i ->
                    GlassStrip(Modifier.fillMaxWidth()) {
                        Text("Adding ${ui.refPendingTitles[i]}…", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                item(key = "refs-add") { AddReferenceButton(state, ui.refPending) { addingRef = true } }
            }
            if (!ui.isEmpty || ui.restoring) {
                item(key = "add") {
                    SheenButton(onClick = { adding = true }, enabled = ui.busy == null, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                        Text("Add", Modifier.padding(start = 8.dp))
                    }
                }
            }
            if (state != null && !ui.isEmpty) {
                // Tilt panel at the bottom (squig.link's preference adjustments)
                item(key = "tilt") { TiltPanel(state, onChange = vm::setTilt, onReset = vm::resetTilt) }
            }
        }
    }

    sheet?.let { target ->
        val curve = state?.curve(target.id)
        if (curve == null) sheet = null else CurveSheet(
            curve = curve, series = ui.render?.series?.firstOrNull { it.id == curve.id }, state = state,
            onDismiss = { sheet = null },
            onColour = { vm.setColour(curve.id, it) },
            onOffset = { vm.setOffset(curve.id, it) },
            onPin = { vm.setPinned(curve.id, it) },
            onHide = { vm.setHidden(curve.id, it) },
            onBaseline = { vm.setBaseline(if (state.baselineId == curve.id) null else curve.id) },
            onUse = { side -> sheet = null; onUse(curve.id, side) },
            onRemove = { sheet = null; vm.remove(curve.id) },
        )
    }

    if (adding) AddSheet(vm = vm, ui = ui, onDismiss = { adding = false })
    if (addingRef) ReferenceSheet(vm = vm, ui = ui, onDismiss = { addingRef = false })

    when (dialog) {
        Dialogs.Share -> ShareSheet(
            share = ui.share, onImport = { text, replace -> dialog = Dialogs.None; vm.importShare(text, replace) },
            onDismiss = { dialog = Dialogs.None; vm.closeShare() },
        )
        Dialogs.SaveSet -> SaveSetDialog(onSave = { dialog = Dialogs.None; vm.saveSet(it) }, onDismiss = { dialog = Dialogs.None })
        Dialogs.OpenSet -> OpenSetSheet(
            sets = ui.sets, onOpen = { dialog = Dialogs.None; vm.openSet(it) },
            onDelete = { vm.deleteSet(it) }, onDismiss = { dialog = Dialogs.None },
        )
        Dialogs.None -> Unit
    }
}

@Composable
private fun EmptyState(onAdd: () -> Unit) {
    GlassSurface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Compare curves", style = MaterialTheme.typography.titleLarge)
            Text(
                "Put several IEMs, headphones and target curves on one chart, like a squig.link graph. " +
                    "Normalise them, set one as the baseline to see differences, and send any curve to Match.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SheenButton(onClick = onAdd) { Text("Add IEM or target") }
        }
    }
}

// ---- the chip row: Normalise, Baseline, Smoothing, Channels

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChipRow(state: CmpState, vm: CompareViewModel) {
    var numberFor by remember { mutableStateOf<String?>(null) }   // "hz" or "phon": the value dialog
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        MenuChip("Normalise: ${normLabel(state.norm)}") { close ->
            DropdownMenuItem(text = { Text("Loudness (300–3000 Hz)") }, onClick = { close(); vm.setNorm("band") })
            DropdownMenuItem(text = { Text("At frequency…") }, onClick = { close(); numberFor = "hz" })
            DropdownMenuItem(text = { Text("Phon…") }, onClick = { close(); numberFor = "phon" })
        }
        MenuChip("Baseline: ${baselineLabel(state)}") { close ->
            DropdownMenuItem(text = { Text("None") }, onClick = { close(); vm.setBaseline(null) })
            state.curves.forEach { c ->
                DropdownMenuItem(text = { Text(shortName(c.title(), 32)) }, onClick = { close(); vm.setBaseline(c.id) })
            }
            state.references.forEach { c ->     // a reference is a baseline only when chosen here
                DropdownMenuItem(text = { Text(shortName(c.title(), 24) + " (reference)") }, onClick = { close(); vm.setBaseline(c.id) })
            }
        }
        MenuChip("Smoothing: ${smoothingLabel(state.smoothingOct)}") { close ->
            val options = (listOf(0.0) + state.smoothings.filter { it > 0 }).distinct()
            options.forEach { oct ->
                DropdownMenuItem(text = { Text(smoothingLabel(oct)) }, onClick = { close(); vm.setSmoothing(oct) })
            }
        }
        MenuChip("Channels: ${channelLabel(state.channel)}") { close ->
            listOf("avg", "L", "R").forEach { ch ->
                DropdownMenuItem(
                    text = { Text(channelLabel(ch)) }, enabled = channelEnabled(ch, state),
                    onClick = { close(); vm.setChannel(ch) },
                )
            }
        }
    }
    numberFor?.let { mode ->
        val hz = mode == "hz"
        val range = if (hz) state.normHzRange else state.normPhonRange
        var value by remember(mode) { mutableStateOf(if (hz) state.norm.hz else state.norm.phon) }
        AlertDialog(
            containerColor = glassTint(AlertDialogDefaults.containerColor),
            onDismissRequest = { numberFor = null },
            title = { Text(if (hz) "Level at a frequency" else "Phon level") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (hz) "Every curve is set to 0 dB around this frequency." else "Curves are matched to this loudness, as squig.link does.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    NumberField(
                        label = if (hz) "Frequency" else "Phon", value = value,
                        range = (range.getOrElse(0) { 20.0 })..(range.getOrElse(1) { 20000.0 }),
                        onCommit = { value = it }, decimals = if (hz) 0 else 0, unit = if (hz) " Hz" else " phon",
                    )
                }
            },
            confirmButton = { TextButton(onClick = { numberFor = null; vm.setNorm(mode, value) }) { Text("Apply") } },
            dismissButton = { TextButton(onClick = { numberFor = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun MenuChip(label: String, items: @Composable (close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        AssistChip(onClick = { open = true }, label = { Text(label, maxLines = 1) })
        DropdownMenu(
            containerColor = glassTint(MenuDefaults.containerColor),
            expanded = open, onDismissRequest = { open = false }) { items { open = false } }
    }
}

// ---- legend and rows

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun Legend(items: List<LegendItem>, surface: Int, onToggle: (LegendItem) -> Unit, onOpen: (LegendItem) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { item ->
            Surface(
                shape = MaterialTheme.shapes.small,
                color = if (item.visible) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.combinedClickable(onClick = { onToggle(item) }, onLongClick = { onOpen(item) }),
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp).alpha(if (item.visible) 1f else 0.5f),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Dot(item.colour, surface)
                    Text(item.name, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            }
        }
    }
}

@Composable
internal fun Dot(hex: String, surface: Int, size: Int = 12) {
    val argb = colourForSurface(parseHexColour(hex) ?: 0xFF808080.toInt(), surface)
    Box(Modifier.size(size.dp).background(Color(argb), CircleShape))
}

@Composable
private fun CurveRow(curve: CmpCurve, series: CmpSeries?, isBaseline: Boolean, surface: Int, onOpen: () -> Unit) {
    GlassClickSurface(
        onClick = onOpen, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Dot(curve.colour, surface, 14)
            Column(Modifier.weight(1f).alpha(if (curve.hidden) 0.5f else 1f)) {
                Text(curve.title(), style = MaterialTheme.typography.bodyLarge, maxLines = 2)
                val sub = curveSubtitle(curve) + if (isBaseline) (if (curveSubtitle(curve).isEmpty()) "Baseline" else " · Baseline") else ""
                if (sub.isNotBlank()) {
                    Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
                convertedBadge(series)?.let { ConvertedBadge(it, Modifier.padding(top = 2.dp)) }
                if (!curve.loaded) {
                    Text(
                        "Not loaded: open the curve's menu and remove it, then add it again.",
                        style = MaterialTheme.typography.bodySmall, color = glassSafeTextColor(MaterialTheme.colorScheme.error),
                    )
                }
            }
            if (series?.imbalance?.flag == true) {
                Text("!", color = glassSafeTextColor(MaterialTheme.colorScheme.error), style = MaterialTheme.typography.titleMedium)
            }
            IconButton(onClick = onOpen) { Icon(Icons.Rounded.MoreVert, contentDescription = "Options for ${curve.title()}") }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PendingCurveRow(p: PendingRow, onRetry: () -> Unit, onDismiss: () -> Unit) {
    GlassSurface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(p.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2)
            if (p.error == null) {
                LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                Text("Downloading…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text(p.error, style = MaterialTheme.typography.bodySmall, color = glassSafeTextColor(MaterialTheme.colorScheme.error))
                Row {
                    TextButton(onClick = onRetry) { Text("Retry") }
                    TextButton(onClick = onDismiss) { Text("Dismiss") }
                }
            }
        }
    }
}

// ---- share, sets

internal fun copyText(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

internal fun shareText(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, null))
}

@Composable
private fun SaveSetDialog(onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        containerColor = glassTint(AlertDialogDefaults.containerColor),
        onDismissRequest = onDismiss,
        title = { Text("Save set") },
        text = {
            OutlinedTextField(
                value = name, onValueChange = { name = it.take(60) }, singleLine = true, label = { Text("Name") },
                shape = MaterialTheme.shapes.large, modifier = Modifier.inputTopEdge(hasFloatingLabel = name.isNotEmpty()),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(name) }, enabled = name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
