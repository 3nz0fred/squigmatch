package app.squigmatch.android.eq

import android.content.ClipData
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.LibraryMusic
import app.squigmatch.android.presets.SavePresetDialog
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.material3.Slider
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.pow

/** The manual EQ editor screen: graph, band inspector, band controls, preamp, and the Tools menu. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun EqEditorScreen(
    vm: EqEditorViewModel,
    kind: String,
    chart: ChartData?,
    onBack: () -> Unit,
    onPresets: () -> Unit,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val eq = ui.eq
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val snackbar = remember { SnackbarHostState() }
    var view by rememberSaveable { mutableStateOf(EqView.Knobs) }
    var showPair by rememberSaveable { mutableStateOf(true) }
    var toolsOpen by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<ExportedFile?>(null) }
    var savingPreset by remember { mutableStateOf(false) }
    val enabled = eq.enabledCount

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val file = pending
        pending = null
        if (uri != null && file != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(file.text.toByteArray()) }
                    }.isSuccess
                }
                vm.say(if (ok) "Saved ${file.name}." else "Could not save ${file.name}.")
            }
        }
    }

    LaunchedEffect(ui.message) {
        val message = ui.message ?: return@LaunchedEffect
        snackbar.showSnackbar(message)
        vm.consumeMessage()
    }

    BackHandler(onBack = onBack)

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

    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("EQ editor") },
                subtitle = { Text("${eq.bands.size} bands · $enabled enabled") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onPresets) {
                        Icon(Icons.Rounded.LibraryMusic, contentDescription = "Presets")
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
                        DropdownMenu(expanded = toolsOpen, onDismissRequest = { toolsOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Load from fit") },
                                leadingIcon = { Icon(Icons.Rounded.FileDownload, null) },
                                onClick = { toolsOpen = false; vm.loadFromFit(kind) },
                            )
                            DropdownMenuItem(
                                text = { Text("Flatten") },
                                leadingIcon = { Icon(Icons.Rounded.Remove, null) },
                                onClick = { toolsOpen = false; vm.flatten() },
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
                                text = { Text("Save as preset…") },
                                leadingIcon = { Icon(Icons.Rounded.BookmarkAdd, null) },
                                onClick = { toolsOpen = false; savingPreset = true },
                            )
                            HorizontalDivider()
                            Text(
                                "Export format",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            )
                            EQ_FORMATS.forEach { (key, label) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    leadingIcon = if (key == ui.format) {
                                        { Icon(Icons.Rounded.Check, null) }
                                    } else {
                                        null
                                    },
                                    onClick = { vm.setFormat(key) },
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("Save file") },
                                leadingIcon = { Icon(Icons.Rounded.Save, null) },
                                onClick = {
                                    toolsOpen = false
                                    scope.launch {
                                        vm.export(ui.format)?.let { pending = it; saver.launch(it.name) }
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Share") },
                                leadingIcon = { Icon(Icons.Rounded.Share, null) },
                                onClick = {
                                    toolsOpen = false
                                    scope.launch {
                                        vm.export(ui.format)?.let { f ->
                                            val send = Intent(Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(Intent.EXTRA_SUBJECT, f.name)
                                                putExtra(Intent.EXTRA_TEXT, f.text)
                                            }
                                            context.startActivity(Intent.createChooser(send, f.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                        }
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Copy") },
                                leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) },
                                onClick = {
                                    toolsOpen = false
                                    scope.launch {
                                        vm.export(ui.format)?.let { f ->
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            cm.setPrimaryClip(ClipData.newPlainText(f.name, f.text))
                                            vm.say("Copied ${f.name} to the clipboard.")
                                        }
                                    }
                                },
                            )
                        }
                    }
                },
                scrollBehavior = scroll,
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (savingPreset) {
            SavePresetDialog(
                onDismiss = { savingPreset = false },
                onSave = { name, presetKind -> savingPreset = false; vm.saveAsPreset(name, presetKind) },
            )
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "graph") {
                EqCard(title = "EQ curve", subtitle = "20 Hz to 20 kHz · drag a point to adjust") {
                    if (chart?.src != null) {
                        FilterChip(
                            selected = showPair,
                            onClick = { showPair = !showPair },
                            label = { Text("Show pair") },
                        )
                    }
                    EqGraph(
                        eq = eq,
                        overlay = chart,
                        showPair = showPair && chart != null,
                        actions = graphActions,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (eq.bands.isEmpty()) {
                        Text(
                            "No bands yet. Double-tap the graph to add one, or load the fitted EQ from Tools.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            val selected = eq.band(eq.selected)
            if (selected != null) {
                item(key = "inspector") { BandInspector(eq, vm) }
            }

            item(key = "controls") { BandControls(eq, vm, view, onView = { view = it }) }

            item(key = "preamp") { PreampCard(eq, vm) }
        }
    }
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
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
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

/** The band controls: a three-way view switch, the count and Add band, then the chosen view. */
@Composable
private fun BandControls(eq: EqState, vm: EqEditorViewModel, view: EqView, onView: (EqView) -> Unit) {
    val options = EqView.entries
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
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${eq.bands.size} bands · ${eq.enabledCount} enabled",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            FilledTonalButton(onClick = vm::addBand, enabled = !eq.isFull) {
                Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                Text("Add band", Modifier.padding(start = 6.dp))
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
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(eq.bands) { i, band ->
                        KnobBandCard(i, band, vm)
                    }
                }
            }
            EqView.Faders -> FaderRow(eq, vm)
            EqView.Table -> BandTable(eq, vm)
        }
    }
}

/** The preamp slider and value, and the clipping warning with Avoid clipping. */
@Composable
private fun PreampCard(eq: EqState, vm: EqEditorViewModel) {
    val over = remember(eq) { eq.clippingOverDb() }
    EqCard(title = "Preamp") {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Slider(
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
                    Button(onClick = vm::avoidClipping) { Text("Avoid clipping") }
                }
            }
        }
    }
}
