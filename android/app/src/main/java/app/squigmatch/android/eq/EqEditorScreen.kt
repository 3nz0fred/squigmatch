package app.squigmatch.android.eq

import android.content.ClipData
import app.squigmatch.android.ui.StyledSlider
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.contentColorFor
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.rounded.LibraryMusic
import app.squigmatch.android.presets.SavePresetDialog
import app.squigmatch.android.ui.ExportSheet
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.heightIn
import app.squigmatch.android.chart.ChartData
import app.squigmatch.android.ExportedFile
import app.squigmatch.android.ui.theme.buttonSheen
import app.squigmatch.android.ui.theme.inputTopEdge
import app.squigmatch.android.ui.theme.isGlass
import app.squigmatch.android.ui.theme.LocalStyle
import app.squigmatch.android.ui.theme.GlassStrip
import app.squigmatch.android.ui.theme.GlassBar
import app.squigmatch.android.ui.theme.GlassCard
import app.squigmatch.android.ui.theme.glassBarColors
import app.squigmatch.android.ui.theme.glassContainer
import app.squigmatch.android.ui.theme.glassTint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.pow

/** The manual EQ editor screen: graph, band inspector, band controls, preamp, and the Tools menu. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun EqEditorScreen(
    vm: EqEditorViewModel,
    kind: String,
    chart: ChartData?,
    onPresets: () -> Unit,
    onSendToDevice: () -> Unit,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val eq = ui.eq
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var view by rememberSaveable { mutableStateOf(EqView.Knobs) }
    var showPair by rememberSaveable { mutableStateOf(true) }
    var graphCollapsed by rememberSaveable { mutableStateOf(false) }
    var toolsOpen by remember { mutableStateOf(false) }
    var exporting by rememberSaveable { mutableStateOf(false) }
    var savingPreset by remember { mutableStateOf(false) }
    var confirmZero by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val enabled = eq.enabledCount
    // A/B listening: leaving the editor stops its playback (audio/AbPlayer.kt)
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { app.squigmatch.android.audio.AbPlayer.stopIfOwner("editor") } }
    val hasBands = eq.bands.isNotEmpty()
    // The editor's messages (and Undo after a hand-off replaced the EQ) show in the app's snackbar.

    // Import file...: an APO / AutoEQ text file into the editor (the Windows editor's Import file).
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val file = withContext(Dispatchers.IO) { runCatching { app.squigmatch.android.ui.readPickedFile(context, uri) }.getOrNull() }
            if (file == null) vm.say("Could not read that file.") else vm.importFile(file.first, file.second)
        }
    }


    val graphActions = remember(vm) {
        EqGraphActions(
            onSelect = vm::select,
            onBeginEdit = vm::beginEdit,
            onEdit = vm::edit,
            onEndEdit = vm::endEdit,
            onAddAt = vm::addAt,
            onBypass = vm::toggleBypass,
            onDuplicate = vm::duplicate,
            onDelete = vm::remove,
            onShape = { i, type -> vm.edit(i) { it.copy(type = type) } },
        )
    }

    val bandColours = rememberBandColours(eq.bands, ui.colours)

    CompositionLocalProvider(LocalBandColours provides bandColours) {
    Scaffold(
        containerColor = glassContainer(MaterialTheme.colorScheme.background),
        contentColor = contentColorFor(MaterialTheme.colorScheme.background),
        modifier = Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            GlassBar {
                LargeFlexibleTopAppBar(
                    colors = glassBarColors(),
                    title = { Text("Editor") },
                    subtitle = { Text("${eq.bands.size} bands · $enabled enabled") },
                    actions = {
                        IconButton(onClick = { savingPreset = true }, enabled = hasBands) {
                            Icon(Icons.Rounded.BookmarkAdd, contentDescription = "Save as preset")
                        }
                        IconButton(onClick = { exporting = true }, enabled = hasBands) {
                            Icon(Icons.Rounded.Share, contentDescription = "Export or share")
                        }
                        IconButton(onClick = onSendToDevice, enabled = hasBands) {
                            Icon(Icons.Rounded.Usb, contentDescription = "Send to DAC")
                        }
                        IconButton(onClick = vm::undo, enabled = ui.canUndo) {
                            Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "Undo")
                        }
                        IconButton(onClick = vm::redo, enabled = ui.canRedo) {
                            Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = "Redo")
                        }
                        Box {
                            IconButton(onClick = { toolsOpen = true }) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "Tools")
                            }
                            DropdownMenu(
                                containerColor = glassTint(MenuDefaults.containerColor),
                                expanded = toolsOpen, onDismissRequest = { toolsOpen = false }) {
                                // The fit of either side can be loaded; the one on screen comes first.
                                listOf(kind, if (kind == "iem") "headphone" else "iem").forEach { fitKind ->
                                    DropdownMenuItem(
                                        text = { Text("Load ${fitNoun(fitKind)} fit") },
                                        leadingIcon = { Icon(Icons.Rounded.FileDownload, null) },
                                        onClick = { toolsOpen = false; vm.loadFromFit(fitKind) },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Flatten") },
                                    leadingIcon = { Icon(Icons.Rounded.Remove, null) },
                                    onClick = { toolsOpen = false; vm.flatten() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Zero all gains") },
                                    leadingIcon = { Icon(Icons.Rounded.Remove, null) },
                                    onClick = { toolsOpen = false; confirmZero = true },
                                )
                                DropdownMenuItem(
                                    text = { Text("Clear all bands") },
                                    leadingIcon = { Icon(Icons.Rounded.Delete, null) },
                                    enabled = eq.bands.isNotEmpty() || eq.preamp != 0.0,
                                    onClick = { toolsOpen = false; confirmClear = true },
                                )
                                DropdownMenuItem(
                                    text = { Text("Sort by frequency") },
                                    leadingIcon = { Icon(Icons.Rounded.Sort, null) },
                                    onClick = { toolsOpen = false; vm.sort() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Paste from clipboard") },
                                    leadingIcon = { Icon(Icons.Rounded.ContentPaste, null) },
                                    onClick = {
                                        toolsOpen = false
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        vm.paste(cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty())
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Open a preset…") },
                                    leadingIcon = { Icon(Icons.Rounded.LibraryMusic, null) },
                                    onClick = { toolsOpen = false; onPresets() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Import file…") },
                                    leadingIcon = { Icon(Icons.Rounded.FileDownload, null) },
                                    onClick = { toolsOpen = false; importer.launch(arrayOf("text/plain", "text/*", "*/*")) },
                                )
                            }
                        }
                    },
                    scrollBehavior = scroll,
                )
            }
        },
    ) { padding ->
        if (confirmZero) {
            AlertDialog(
                containerColor = glassTint(AlertDialogDefaults.containerColor),
                onDismissRequest = { confirmZero = false },
                title = { Text("Zero all gains") },
                text = { Text("Set every band to 0 dB with Q 1.0, and the preamp to 0 dB? Frequencies and shapes stay. You can undo this.") },
                confirmButton = { TextButton(onClick = { confirmZero = false; vm.zeroGains() }) { Text("Zero gains") } },
                dismissButton = { TextButton(onClick = { confirmZero = false }) { Text("Cancel") } },
            )
        }
        if (confirmClear) {
            AlertDialog(
                containerColor = glassTint(AlertDialogDefaults.containerColor),
                onDismissRequest = { confirmClear = false },
                title = { Text("Clear all bands") },
                text = { Text("Remove all ${eq.bands.size} bands and set the preamp to 0 dB? Add band brings them back one at a time, and you can undo this.") },
                confirmButton = { TextButton(onClick = { confirmClear = false; vm.clearAll() }) { Text("Clear all") } },
                dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
            )
        }
        if (savingPreset) {
            SavePresetDialog(
                onDismiss = { savingPreset = false },
                onSave = { name, presetKind -> savingPreset = false; vm.saveAsPreset(name, presetKind) },
            )
        }
        if (exporting) {
            ExportSheet(
                title = "Export the EQ",
                formats = EQ_FORMATS,
                format = ui.format,
                onFormat = vm::setFormat,
                ready = hasBands,
                export = { vm.export(it) },
                say = { vm.say(it) },
                onDismiss = { exporting = false },
            )
        }
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
        // The graph stays pinned above the scrolling list, so every change shows on it as it is made.
        PinnedGraph(
            eq = eq, chart = chart, showPair = showPair, onShowPair = { showPair = it },
            collapsed = graphCollapsed, onCollapsed = { graphCollapsed = it }, actions = graphActions,
        )
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (eq.bands.isEmpty()) {
                item(key = "empty") {
                    EqCard(title = "No bands yet") {
                        Text(
                            "Double-tap the graph to add a band, or start from a fit or a preset.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(kind, if (kind == "iem") "headphone" else "iem").forEach { fitKind ->
                                FilledTonalButton(onClick = { vm.loadFromFit(fitKind) }) {
                                    Icon(Icons.Rounded.FileDownload, null, Modifier.size(18.dp))
                                    Text("Load ${fitNoun(fitKind)} fit", Modifier.padding(start = 6.dp))
                                }
                            }
                            FilledTonalButton(onClick = onPresets) {
                                Icon(Icons.Rounded.LibraryMusic, null, Modifier.size(18.dp))
                                Text("Open a preset", Modifier.padding(start = 6.dp))
                            }
                        }
                    }
                }
            }

            val selected = eq.band(eq.selected)
            if (selected != null) {
                item(key = "inspector") { BandInspector(eq, vm) }
            }

            item(key = "controls") { BandControls(eq, ui.canUndo, ui.canRedo, ui.canRestore, vm, view, onView = { view = it }) }

            item(key = "preamp") { PreampCard(eq, ui.dragging, vm) }

            // --- A/B listening (audio/AbCard.kt): plays the editor's EQ and follows edits live ---
            item(key = "listen") {
                app.squigmatch.android.audio.AbCard(owner = "editor", bands = eq.bands, preamp = eq.preamp)
            }

            item(key = "colours") {
                EqCard(title = "Band colours", subtitle = "A gradient along the bands, low to high frequency") {
                    ColourSchemePicker(
                        colours = ui.colours,
                        onChoose = vm::chooseScheme,
                        onCustom = vm::setCustomColours,
                        onSave = vm::saveColours,
                        onDelete = vm::deleteScheme,
                        onRandomise = vm::randomiseColours,
                    )
                }
            }
        }
        }
    }
    }
}

/** The pinned graph's heights: the share of the screen it takes, and the slim strip it collapses to. */
private const val GRAPH_SCREEN_SHARE = 0.30f
private val GRAPH_SLIM = 96.dp

/**
 * The EQ graph above the list: about 30% of the screen, live, with a small handle under it that collapses it
 * to a slim read-only strip (and brings it back). Show pair sits on the handle row.
 */
@Composable
private fun PinnedGraph(
    eq: EqState, chart: ChartData?, showPair: Boolean, onShowPair: (Boolean) -> Unit,
    collapsed: Boolean, onCollapsed: (Boolean) -> Unit, actions: EqGraphActions,
) {
    val screenHeight = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp
    val full = (screenHeight * GRAPH_SCREEN_SHARE).coerceIn(170.dp, 320.dp)
    // Glass: no opaque band; the chart keeps its own rounded plot area and the handle row sits on a strip.
    val body: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            EqGraph(
                eq = eq,
                overlay = chart,
                showPair = showPair && chart != null,
                actions = actions,
                modifier = Modifier.fillMaxWidth(),
                readOnly = collapsed,
                height = if (collapsed) GRAPH_SLIM else full,
            )
            GlassStrip {
            Row(Modifier.fillMaxWidth().height(36.dp), verticalAlignment = Alignment.CenterVertically) {
                if (chart?.src != null && !collapsed) {
                    FilterChip(selected = showPair, onClick = { onShowPair(!showPair) }, label = { Text("Show pair") })
                }
                Box(
                    Modifier.weight(1f).fillMaxSize().clickable { onCollapsed(!collapsed) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (collapsed) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                        contentDescription = if (collapsed) "Show the full graph" else "Make the graph smaller",
                    )
                }
            }
            }
        }
    }
    if (LocalStyle.current.isGlass) body()
    else Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 1.dp) { body() }
}

/** The one-time hint for the knobs: what starts a change and what scrolls. Remembered once dismissed. */
@Composable
private fun KnobHint() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("eq_hints", Context.MODE_PRIVATE) }
    var show by remember { mutableStateOf(!prefs.getBoolean("knob_gesture", false)) }
    if (!show) return
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Turn a knob by dragging it left or right. Swipe up or down, even on a knob, to scroll. " +
                    "Double-tap a knob to reset it.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { prefs.edit().putBoolean("knob_gesture", true).apply(); show = false }) { Text("Got it") }
        }
    }
}

private val ACTION_PADDING = PaddingValues(horizontal = 12.dp, vertical = 6.dp)

/** A flat band at a typed frequency. [onInsert] gets the text and answers whether it was taken (else the dialog stays). */
@Composable
private fun InsertAtFrequencyDialog(onDismiss: () -> Unit, onInsert: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val valid = parseFrequency(text) != null
    AlertDialog(
        containerColor = glassTint(AlertDialogDefaults.containerColor),
        onDismissRequest = onDismiss,
        title = { Text("Add a band at a frequency") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(8) },
                singleLine = true,
                isError = text.isNotBlank() && !valid,
                label = { Text("Frequency (Hz)") },
                supportingText = { Text("${formatHz(FC_MIN)} to ${formatHz(FC_MAX)} Hz") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth().inputTopEdge(cornerRadius = 4.dp),
            )
        },
        confirmButton = { TextButton(onClick = { onInsert(text) }, enabled = valid) { Text("Add") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** How the bands are shown in the band controls. */
enum class EqView(val label: String) { Knobs("Knobs"), Faders("Faders"), Table("Table") }

/** A card with a title, a subtitle and content in a column. */
@Composable
private fun EqCard(
    title: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        container = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleLarge)
                    if (subtitle != null) {
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                trailing?.invoke()
            }
            content()
        }
    }
}

/** Band Ⓝ with previous and next, the shape, frequency, gain and Q steppers, and bypass. */
@Composable
private fun BandInspector(eq: EqState, vm: EqEditorViewModel) {
    val index = eq.selected
    val band = eq.band(index) ?: return
    EqCard(title = "Band") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.select(index - 1) }, enabled = index > 0) {
                Icon(Icons.Rounded.ChevronLeft, "Previous band")
            }
            BandBadge(index, band.enabled, diameter = 32.dp)
            IconButton(onClick = { vm.select(index + 1) }, enabled = index < eq.bands.lastIndex) {
                Icon(Icons.Rounded.ChevronRight, "Next band")
            }
            Spacer(Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = !band.enabled, onCheckedChange = { vm.toggleBypass(index) })
                Text("Bypass", style = MaterialTheme.typography.labelLarge)
            }
        }
        ShapeDropdown(band.type) { t -> vm.edit(index) { it.copy(type = t) } }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Stepper(
                label = "Frequency", value = band.fc, format = ::formatHz, unit = "Hz",
                onMinus = { vm.edit(index) { it.copy(fc = (it.fc / 2.0.pow(1.0 / 12.0)).coerceIn(FC_MIN, FC_MAX)) } },
                onPlus = { vm.edit(index) { it.copy(fc = (it.fc * 2.0.pow(1.0 / 12.0)).coerceIn(FC_MIN, FC_MAX)) } },
                onCommit = { v -> vm.edit(index) { it.copy(fc = v) } },
                modifier = Modifier.weight(1f),
            )
            Stepper(
                label = "Gain", value = band.gain, format = ::formatDb, unit = "dB",
                onMinus = { vm.edit(index) { it.copy(gain = (it.gain - 0.1).coerceIn(-GAIN_LIMIT, GAIN_LIMIT)) } },
                onPlus = { vm.edit(index) { it.copy(gain = (it.gain + 0.1).coerceIn(-GAIN_LIMIT, GAIN_LIMIT)) } },
                onCommit = { v -> vm.edit(index) { it.copy(gain = v) } },
                modifier = Modifier.weight(1f),
            )
        }
        Stepper(
            label = "Width (Q)", value = band.q, format = ::formatQ, unit = "Q",
            onMinus = { vm.edit(index) { it.copy(q = (it.q - 0.05).coerceIn(Q_MIN, Q_MAX)) } },
            onPlus = { vm.edit(index) { it.copy(q = (it.q + 0.05).coerceIn(Q_MIN, Q_MAX)) } },
            onCommit = { v -> vm.edit(index) { it.copy(q = v) } },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
/** The band controls: a three-way view switch, the count and Add band, then the chosen view. */
@Composable
private fun BandControls(
    eq: EqState, canUndo: Boolean, canRedo: Boolean, canRestore: Boolean,
    vm: EqEditorViewModel, view: EqView, onView: (EqView) -> Unit,
) {
    val options = EqView.entries
    var confirmReset by remember { mutableStateOf(false) }
    var insertAt by remember { mutableStateOf(false) }
    if (confirmReset) {
        AlertDialog(
            containerColor = glassTint(AlertDialogDefaults.containerColor),
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset the EQ") },
            text = {
                val n = eq.bands.size
                Text(
                    "Reset all $n ${if (n == 1) "band" else "bands"}? They stay, but each becomes a flat peak (0 dB, on), " +
                        "spread evenly from 20 Hz to 20 kHz with a matching width, and the preamp goes to 0 dB. You can undo this.",
                )
            },
            confirmButton = { TextButton(onClick = { confirmReset = false; vm.resetAll() }) { Text("Reset") } },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
        )
    }
    if (insertAt) {
        InsertAtFrequencyDialog(
            onDismiss = { insertAt = false },
            onInsert = { text -> if (vm.insertAtFrequency(text)) insertAt = false },
        )
    }
    EqCard(title = "Band controls") {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { i, option ->
                SegmentedButton(
                    selected = view == option,
                    onClick = { onView(option) },
                    shape = SegmentedButtonDefaults.itemShape(index = i, count = options.size),
                ) { Text(option.label) }
            }
        }
        Text(
            "${eq.bands.size} bands · ${eq.enabledCount} enabled",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { insertAt = true }, enabled = !eq.isFull) { Text("At frequency…") }
            FilledTonalButton(onClick = vm::addBand, enabled = !eq.isFull) {
                Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                Text("Add band", Modifier.padding(start = 6.dp))
            }
            OutlinedButton(onClick = vm::removeLastBand, enabled = eq.bands.isNotEmpty()) {
                Icon(Icons.Rounded.Remove, null, Modifier.size(18.dp))
                Text("Remove band", Modifier.padding(start = 6.dp))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedButton(onClick = vm::undo, enabled = canUndo, contentPadding = ACTION_PADDING) {
                Icon(Icons.AutoMirrored.Rounded.Undo, null, Modifier.size(18.dp))
                Text("Undo", Modifier.padding(start = 4.dp))
            }
            OutlinedButton(onClick = vm::redo, enabled = canRedo, contentPadding = ACTION_PADDING) {
                Icon(Icons.AutoMirrored.Rounded.Redo, null, Modifier.size(18.dp))
                Text("Redo", Modifier.padding(start = 4.dp))
            }
            OutlinedButton(onClick = vm::restore, enabled = canRestore, contentPadding = ACTION_PADDING) {
                Icon(Icons.Rounded.History, null, Modifier.size(18.dp))
                Text("Restore", Modifier.padding(start = 4.dp))
            }
            OutlinedButton(
                onClick = { confirmReset = true }, enabled = !eq.isFullyReset,
                contentPadding = ACTION_PADDING,
            ) {
                Icon(Icons.Rounded.RestartAlt, null, Modifier.size(18.dp))
                Text("Reset", Modifier.padding(start = 4.dp))
            }
        }
        if (eq.isFull) {
            Text(
                "The EQ holds up to $MAX_BANDS bands. Remove one to add another.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when (view) {
            EqView.Knobs -> if (eq.bands.isEmpty()) {
                Text("No bands yet.", style = MaterialTheme.typography.bodyMedium)
            } else {
                KnobHint()
                KnobBandGrid(eq, vm)
            }
            EqView.Faders -> FaderRow(eq, vm)
            EqView.Table -> BandTable(eq, vm)
        }
    }
}

/** The preamp slider and value, and the clipping warning with Avoid clipping. */
@Composable
private fun PreampCard(eq: EqState, dragging: Boolean, vm: EqEditorViewModel) {
    // The peak search is the heavy part: it runs off the main thread, only when the bands change and no
    // drag is running (so a knob or node drag never waits for it). The preamp is added on top, which is cheap.
    var curvePeak by remember { mutableStateOf(eq.curvePeak()) }
    LaunchedEffect(eq.bands, dragging) {
        if (!dragging) curvePeak = withContext(Dispatchers.Default) { curvePeakDb(eq.bands) }
    }
    val over = max(0.0, curvePeak + eq.preamp)
    EqCard(title = "Preamp") {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StyledSlider(
                value = eq.preamp.coerceIn(PREAMP_MIN, 0.0).toFloat(),
                onValueChange = { v -> vm.beginEdit(); vm.setPreamp(v.toDouble()) },
                onValueChangeFinished = { vm.endEdit() },
                valueRange = PREAMP_MIN.toFloat()..0f,
                modifier = Modifier.weight(1f),
            )
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                Text(
                    "%+.1f dB".format(eq.preamp),
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
        if (over > 0.05) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Clipping risk", style = MaterialTheme.typography.titleSmall)
                        Text("%.1f dB over".format(over), style = MaterialTheme.typography.bodySmall)
                    }
                    Button(onClick = vm::avoidClipping, modifier = Modifier.buttonSheen()) { Text("Avoid clipping") }
                }
            }
        }
    }
}
