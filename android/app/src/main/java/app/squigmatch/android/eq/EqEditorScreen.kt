package app.squigmatch.android.eq

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.squigmatch.android.audio.AbCard
import app.squigmatch.android.audio.AbPlayer
import app.squigmatch.android.presets.SavePresetDialog
import app.squigmatch.android.ui.ExportSheet
import app.squigmatch.android.ui.readPickedFile
import app.squigmatch.shared.chart.ChartData
import app.squigmatch.shared.eq.EqShapeDeviceLimits
import app.squigmatch.shared.eq.EqShapes
import app.squigmatch.shared.ui.components.LocalSmInDialog
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmChip
import app.squigmatch.shared.ui.components.SmField
import app.squigmatch.shared.ui.components.SmLabelled
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmPhoneBar
import app.squigmatch.shared.ui.components.SmRangeField
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmSlider
import app.squigmatch.shared.ui.components.SmSwitchRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow

/** The manual EQ editor screen: graph, band inspector, band controls, shapes, preamp, listen, and colours. */
@OptIn(ExperimentalLayoutApi::class)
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
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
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
    DisposableEffect(Unit) { onDispose { AbPlayer.stopIfOwner("editor") } }
    val hasBands = eq.bands.isNotEmpty()

    // Import file...: an APO / AutoEQ text file into the editor (the Windows editor's Import file).
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val file = withContext(Dispatchers.IO) { runCatching { readPickedFile(context, uri) }.getOrNull() }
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
            containerColor = Color.Transparent,
            contentColor = t.tx,
            modifier = Modifier.fillMaxSize(),
            topBar = {
                SmPhoneBar(
                    title = "Editor",
                    modifier = Modifier.statusBarsPadding(),
                    chip = if (eq.bands.isNotEmpty()) {
                        { SmChip("${eq.bands.size} / $enabled on") }
                    } else null,
                    actions = {
                        SmButton(
                            null, vm::undo, enabled = ui.canUndo,
                            icon = Icons.AutoMirrored.Rounded.Undo, contentDescription = "Undo",
                        )
                        SmButton(
                            null, { savingPreset = true }, enabled = hasBands,
                            icon = Icons.Rounded.BookmarkAdd, contentDescription = "Save as preset",
                        )
                        Box {
                            SmButton(
                                null, { toolsOpen = true },
                                icon = Icons.Rounded.MoreVert, contentDescription = "Tools",
                            )
                            DropdownMenu(
                                containerColor = t.s3,
                                border = BorderStroke(1.dp, t.line2),
                                expanded = toolsOpen, onDismissRequest = { toolsOpen = false },
                            ) {
                                DropdownMenuItem(
                                    text = { SmText("Redo") },
                                    enabled = ui.canRedo,
                                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Redo, null, tint = t.tx) },
                                    onClick = { toolsOpen = false; vm.redo() },
                                )
                                DropdownMenuItem(
                                    text = { SmText("Export or share…") },
                                    enabled = hasBands,
                                    leadingIcon = { Icon(Icons.Rounded.Share, null, tint = t.tx) },
                                    onClick = { toolsOpen = false; exporting = true },
                                )
                                DropdownMenuItem(
                                    text = { SmText("Send to DAC") },
                                    enabled = hasBands,
                                    leadingIcon = { Icon(Icons.Rounded.Usb, null, tint = t.tx) },
                                    onClick = { toolsOpen = false; onSendToDevice() },
                                )
                                HorizontalDivider(color = t.line)
                                listOf(kind, if (kind == "iem") "headphone" else "iem").forEach { fitKind ->
                                    DropdownMenuItem(
                                        text = { SmText("Load ${fitNoun(fitKind)} fit") },
                                        leadingIcon = { Icon(Icons.Rounded.FileDownload, null, tint = t.tx) },
                                        onClick = { toolsOpen = false; vm.loadFromFit(fitKind) },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { SmText("Open a preset…") },
                                    leadingIcon = { Icon(Icons.Rounded.LibraryMusic, null, tint = t.tx) },
                                    onClick = { toolsOpen = false; onPresets() },
                                )
                                DropdownMenuItem(
                                    text = { SmText("Import file…") },
                                    leadingIcon = { Icon(Icons.Rounded.FileDownload, null, tint = t.tx) },
                                    onClick = { toolsOpen = false; importer.launch(arrayOf("text/plain", "text/*", "*/*")) },
                                )
                                DropdownMenuItem(
                                    text = { SmText("Paste from clipboard") },
                                    leadingIcon = { Icon(Icons.Rounded.ContentPaste, null, tint = t.tx) },
                                    onClick = {
                                        toolsOpen = false
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        vm.paste(cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty())
                                    },
                                )
                                HorizontalDivider(color = t.line)
                                DropdownMenuItem(
                                    text = { SmText("Sort by frequency") },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Sort, null, tint = t.tx) },
                                    onClick = { toolsOpen = false; vm.sort() },
                                )
                                DropdownMenuItem(
                                    text = { SmText("Flatten") },
                                    leadingIcon = { Icon(Icons.Rounded.Remove, null, tint = t.tx) },
                                    onClick = { toolsOpen = false; vm.flatten() },
                                )
                                DropdownMenuItem(
                                    text = { SmText("Zero all gains") },
                                    leadingIcon = { Icon(Icons.Rounded.Remove, null, tint = t.tx) },
                                    onClick = { toolsOpen = false; confirmZero = true },
                                )
                                DropdownMenuItem(
                                    text = { SmText("Clear all bands", color = t.bad) },
                                    leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = t.bad) },
                                    enabled = eq.bands.isNotEmpty() || eq.preamp != 0.0,
                                    onClick = { toolsOpen = false; confirmClear = true },
                                )
                            }
                        }
                    },
                )
            },
        ) { padding ->
            if (confirmZero) {
                EditorConfirmDialog(
                    title = "Zero all gains",
                    body = "Set every band to 0 dB with Q 1.0, and the preamp to 0 dB? Frequencies and shapes stay. You can undo this.",
                    confirmLabel = "Zero gains",
                    onConfirm = { confirmZero = false; vm.zeroGains() },
                    onDismiss = { confirmZero = false },
                )
            }
            if (confirmClear) {
                EditorConfirmDialog(
                    title = "Clear all bands",
                    body = "Remove all ${eq.bands.size} bands and set the preamp to 0 dB? Add band brings them back one at a time, and you can undo this.",
                    confirmLabel = "Clear all",
                    onConfirm = { confirmClear = false; vm.clearAll() },
                    onDismiss = { confirmClear = false },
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
                        start = 12.dp, end = 12.dp, top = 8.dp,
                        bottom = padding.calculateBottomPadding() + 24.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (eq.bands.isEmpty()) {
                        item(key = "empty") {
                            EqCard(title = "No bands yet") {
                                SmText(
                                    "Double-tap the graph to add a band, or start from a fit, a shape, or a preset.",
                                    color = t.tx2, size = d.small, maxLines = 3,
                                )
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf(kind, if (kind == "iem") "headphone" else "iem").forEach { fitKind ->
                                        SmButton(
                                            "Load ${fitNoun(fitKind)} fit",
                                            { vm.loadFromFit(fitKind) },
                                            kind = SmButtonKind.Tonal,
                                            icon = Icons.Rounded.FileDownload,
                                        )
                                    }
                                    SmButton("Open a preset", onPresets, icon = Icons.Rounded.LibraryMusic)
                                }
                            }
                        }
                    }

                    val selected = eq.band(eq.selected)
                    if (selected != null) {
                        item(key = "inspector") { BandInspector(eq, vm) }
                    }

                    item(key = "controls") { BandControls(eq, ui.canUndo, ui.canRedo, ui.canRestore, vm, view, onView = { view = it }) }

                    item(key = "shapes") { EqShapesCard(eq, vm) }

                    item(key = "preamp") { PreampCard(eq, ui.dragging, vm) }

                    // --- A/B listening (audio/AbCard.kt): plays the editor's EQ and follows edits live ---
                    item(key = "listen") {
                        AbCard(owner = "editor", bands = eq.bands, preamp = eq.preamp)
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

@Composable
private fun EditorConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 400.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                SmText(title, size = 16.sp, weight = FontWeight.SemiBold)
                SmText(body, color = t.tx2, size = d.small, maxLines = 6)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    SmButton("Cancel", onDismiss)
                    SmButton(confirmLabel, onConfirm, kind = SmButtonKind.Primary)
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
    val t = LocalSmTokens.current
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val full = (screenHeight * GRAPH_SCREEN_SHARE).coerceIn(170.dp, 320.dp)
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        EqGraph(
            eq = eq,
            overlay = chart,
            showPair = showPair && chart != null,
            actions = actions,
            modifier = Modifier.fillMaxWidth(),
            readOnly = collapsed,
            height = if (collapsed) GRAPH_SLIM else full,
        )
        Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (chart?.src != null && !collapsed) {
                SmChip("Show pair", selected = showPair, onClick = { onShowPair(!showPair) })
            }
            Box(
                Modifier.weight(1f).height(36.dp).clip(RoundedCornerShape(8.dp)).clickable { onCollapsed(!collapsed) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (collapsed) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                    contentDescription = if (collapsed) "Show the full graph" else "Make the graph smaller",
                    tint = t.tx2,
                )
            }
        }
    }
}

/** The one-time hint for the knobs: what starts a change and what scrolls. Remembered once dismissed. */
@Composable
private fun KnobHint() {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("eq_hints", Context.MODE_PRIVATE) }
    var show by remember { mutableStateOf(!prefs.getBoolean("knob_gesture", false)) }
    if (!show) return
    Row(
        Modifier.fillMaxWidth().background(t.acs.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
            .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SmText(
            "Drag a knob left or right to turn it. Swipe up or down to scroll. Double-tap a knob to reset it.",
            Modifier.weight(1f), color = t.onAcs, size = d.small, maxLines = 4,
        )
        SmButton("Got it", { prefs.edit().putBoolean("knob_gesture", true).apply(); show = false }, horizontalPadding = 10.dp)
    }
}

/** A flat band at a typed frequency. [onInsert] gets the text and answers whether it was taken (else the dialog stays). */
@Composable
private fun InsertAtFrequencyDialog(onDismiss: () -> Unit, onInsert: (String) -> Unit) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    var text by rememberSaveable { mutableStateOf("") }
    val valid = parseFrequency(text) != null
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 400.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                SmText("Add a band at a frequency", size = 16.sp, weight = FontWeight.SemiBold)
                SmLabelled("Frequency (${formatHz(FC_MIN)} to ${formatHz(FC_MAX)} Hz)") {
                    SmField(
                        value = text,
                        onValueChange = { text = it.take(8) },
                        modifier = Modifier.fillMaxWidth(),
                        unit = "Hz",
                        mono = true,
                        align = TextAlign.End,
                        label = "Frequency (Hz)",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        onEnter = { if (valid) onInsert(text) },
                    )
                }
                if (text.isNotBlank() && !valid) {
                    SmText("Enter a frequency between ${formatHz(FC_MIN)} and ${formatHz(FC_MAX)} Hz.", color = t.bad, size = d.small, maxLines = 2)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    SmButton("Cancel", onDismiss)
                    SmButton("Add", { onInsert(text) }, kind = SmButtonKind.Primary, enabled = valid)
                }
            }
        }
    }
}

/** How the bands are shown in the band controls. */
enum class EqView(val label: String) { Knobs("Knobs"), Faders("Faders"), Table("Table") }

/** A card with a title, a subtitle and content in a column, backed by [SmPane]. */
@Composable
private fun EqCard(
    title: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    SmPane(Modifier.fillMaxWidth(), contentPadding = 14.dp, spacing = 10.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                SmText(title, size = 16.sp, weight = FontWeight.SemiBold)
                if (subtitle != null) {
                    SmText(subtitle, color = t.tx2, size = d.small, maxLines = 2)
                }
            }
            trailing?.invoke()
        }
        content()
    }
}

/** Band Ⓝ with previous and next, the shape, stacked full-width frequency, gain and Q steppers (fits 360dp cleanly), and bypass. */
@Composable
private fun BandInspector(eq: EqState, vm: EqEditorViewModel) {
    val index = eq.selected
    val band = eq.band(index) ?: return
    val d = LocalSmDensity.current
    EqCard(title = "Band") {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SmButton(null, { vm.select(index - 1) }, enabled = index > 0, icon = Icons.Rounded.ChevronLeft, contentDescription = "Previous band")
            BandBadge(index, band.enabled, diameter = 32.dp)
            SmButton(null, { vm.select(index + 1) }, enabled = index < eq.bands.lastIndex, icon = Icons.Rounded.ChevronRight, contentDescription = "Next band")
            Spacer(Modifier.weight(1f))
            Row(
                Modifier.clip(RoundedCornerShape(8.dp)).clickable { vm.toggleBypass(index) }.padding(end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = !band.enabled, onCheckedChange = { vm.toggleBypass(index) })
                SmText("Bypass", size = d.small, weight = FontWeight.Medium)
            }
        }
        ShapeDropdown(band.type) { bt -> vm.edit(index) { it.copy(type = bt) } }
        Stepper(
            label = "Frequency", value = band.fc, format = ::formatHz, unit = "Hz",
            onMinus = { vm.edit(index) { it.copy(fc = (it.fc / 2.0.pow(1.0 / 12.0)).coerceIn(FC_MIN, FC_MAX)) } },
            onPlus = { vm.edit(index) { it.copy(fc = (it.fc * 2.0.pow(1.0 / 12.0)).coerceIn(FC_MIN, FC_MAX)) } },
            onCommit = { v -> vm.edit(index) { it.copy(fc = v) } },
            modifier = Modifier.fillMaxWidth(),
        )
        Stepper(
            label = "Gain", value = band.gain, format = ::formatDb, unit = "dB",
            onMinus = { vm.edit(index) { it.copy(gain = (it.gain - 0.1).coerceIn(-GAIN_LIMIT, GAIN_LIMIT)) } },
            onPlus = { vm.edit(index) { it.copy(gain = (it.gain + 0.1).coerceIn(-GAIN_LIMIT, GAIN_LIMIT)) } },
            onCommit = { v -> vm.edit(index) { it.copy(gain = v) } },
            modifier = Modifier.fillMaxWidth(),
        )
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
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val options = EqView.entries
    var confirmReset by remember { mutableStateOf(false) }
    var insertAt by remember { mutableStateOf(false) }
    if (confirmReset) {
        val n = eq.bands.size
        EditorConfirmDialog(
            title = "Reset the EQ",
            body = "Reset all $n ${if (n == 1) "band" else "bands"}? They stay, but each becomes a flat peak (0 dB, on), " +
                "spread evenly from 20 Hz to 20 kHz with a matching width, and the preamp goes to 0 dB. You can undo this.",
            confirmLabel = "Reset",
            onConfirm = { confirmReset = false; vm.resetAll() },
            onDismiss = { confirmReset = false },
        )
    }
    if (insertAt) {
        InsertAtFrequencyDialog(
            onDismiss = { insertAt = false },
            onInsert = { text -> if (vm.insertAtFrequency(text)) insertAt = false },
        )
    }
    EqCard(title = "Band controls") {
        SmSegmented(
            options = options.map { it.label },
            selected = options.indexOf(view).coerceAtLeast(0),
            onSelect = { onView(options[it]) },
            modifier = Modifier.fillMaxWidth(),
        )
        SmText("${eq.bands.size} bands · ${eq.enabledCount} enabled", color = t.tx2, size = d.small)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SmButton("Add band", vm::addBand, kind = SmButtonKind.Tonal, icon = Icons.Rounded.Add, enabled = !eq.isFull, horizontalPadding = 12.dp)
            SmButton("At Hz…", { insertAt = true }, enabled = !eq.isFull, horizontalPadding = 12.dp)
            SmButton("Remove", vm::removeLastBand, icon = Icons.Rounded.Remove, enabled = eq.bands.isNotEmpty(), horizontalPadding = 12.dp)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SmButton("Undo", vm::undo, icon = Icons.AutoMirrored.Rounded.Undo, enabled = canUndo, horizontalPadding = 10.dp)
            SmButton("Redo", vm::redo, icon = Icons.AutoMirrored.Rounded.Redo, enabled = canRedo, horizontalPadding = 10.dp)
            SmButton("Restore", vm::restore, icon = Icons.Rounded.History, enabled = canRestore, horizontalPadding = 10.dp)
            SmButton("Reset", { confirmReset = true }, icon = Icons.Rounded.RestartAlt, enabled = !eq.isFullyReset, horizontalPadding = 10.dp)
        }
        if (eq.isFull) {
            SmText("The EQ holds up to $MAX_BANDS bands. Remove one to add another.", color = t.tx2, size = d.small, maxLines = 2)
        }
        when (view) {
            EqView.Knobs -> if (eq.bands.isEmpty()) {
                SmText("No bands yet.", color = t.tx2, size = d.small)
            } else {
                KnobHint()
                KnobBandGrid(eq, vm)
            }
            EqView.Faders -> FaderRow(eq, vm)
            EqView.Table -> BandTable(eq, vm)
        }
    }
}

/** Shared EQ Shapes card backed by `eq_shapes.json` via [EqShapes]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EqShapesCard(eq: EqState, vm: EqEditorViewModel) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val lib = remember { EqShapes.library() }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var selectedIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var amount by rememberSaveable { mutableDoubleStateOf(lib.defaultAmountDb) }
    var reverse by rememberSaveable { mutableStateOf(false) }
    var stackOnTop by rememberSaveable { mutableStateOf(false) }

    val preview = remember(selectedIds, amount, reverse) {
        EqShapes.buildBands(
            shapes = selectedIds,
            amount = amount,
            reverse = reverse,
            limits = EqShapeDeviceLimits(maxBands = MAX_BANDS),
        )
    }
    val totalBands = if (stackOnTop) eq.bands.size + preview.size else preview.size

    EqCard(
        title = "EQ shapes",
        subtitle = "Quick tonal tilts & presets",
        trailing = {
            SmButton(
                null, { expanded = !expanded },
                icon = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (expanded) "Collapse EQ shapes" else "Expand EQ shapes",
            )
        },
    ) {
        if (!expanded) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                lib.presets.take(4).forEach { p ->
                    SmChip(p.label, onClick = {
                        val bands = EqShapes.buildBands(p.shapes, p.amount, p.reverse, EqShapeDeviceLimits(maxBands = MAX_BANDS))
                            .map { EqBand(it.type, it.fc, it.gain, it.q, it.enabled) }
                        vm.applyShapeBands(bands, stackOnTop = false, label = p.label)
                    })
                }
            }
        }
        AnimatedVisibility(visible = expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SmText("Range shapes", color = t.tx2, size = d.small, weight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    lib.rangeShapes.forEach { s ->
                        val on = s.id in selectedIds
                        SmChip(s.label, selected = on, onClick = {
                            selectedIds = if (on) selectedIds - s.id else selectedIds + s.id
                        })
                    }
                }
                SmText("Overall shapes", color = t.tx2, size = d.small, weight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    lib.overallShapes.forEach { s ->
                        val on = s.id in selectedIds
                        SmChip(s.label, selected = on, onClick = {
                            selectedIds = if (on) selectedIds - s.id else selectedIds + s.id
                        })
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SmText("Amount", Modifier.weight(1f), color = t.tx2, size = d.small, weight = FontWeight.SemiBold)
                    SmRangeField(amount, 1.0..12.0, onCommit = { amount = it }, decimals = 1, unit = "dB", modifier = Modifier.width(110.dp))
                }
                SmSlider(
                    value = amount.toFloat().coerceIn(1f, 12f),
                    onValueChange = { amount = it.toDouble() },
                    modifier = Modifier.fillMaxWidth(),
                    valueRange = 1f..12f,
                    contentDescription = "Shape amount",
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    lib.amountPresets.forEach { ap ->
                        SmChip(ap.label, selected = abs(amount - ap.db) < 0.1, onClick = { amount = ap.db })
                    }
                }
                SmSwitchRow("Reverse range shapes", reverse, { reverse = it })
                SmSwitchRow("Add on top of current EQ", stackOnTop, { stackOnTop = it })
                SmText(
                    "Band count: $totalBands / $MAX_BANDS",
                    color = if (totalBands > MAX_BANDS) t.warn else t.tx2,
                    size = d.small,
                    mono = true,
                )
                SmButton(
                    text = if (stackOnTop) "Add shape bands" else "Apply shapes",
                    onClick = {
                        val bands = preview.map { EqBand(it.type, it.fc, it.gain, it.q, it.enabled) }
                        vm.applyShapeBands(bands, stackOnTop = stackOnTop, label = "EQ shapes")
                    },
                    modifier = Modifier.fillMaxWidth(),
                    kind = SmButtonKind.Primary,
                    enabled = selectedIds.isNotEmpty() && preview.isNotEmpty(),
                )
                HorizontalDivider(color = t.line)
                SmText("Ready-made presets", color = t.tx2, size = d.small, weight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    lib.presets.forEach { p ->
                        SmButton(
                            p.label,
                            {
                                val bands = EqShapes.buildBands(p.shapes, p.amount, p.reverse, EqShapeDeviceLimits(maxBands = MAX_BANDS))
                                    .map { EqBand(it.type, it.fc, it.gain, it.q, it.enabled) }
                                vm.applyShapeBands(bands, stackOnTop = stackOnTop, label = p.label)
                            },
                            kind = SmButtonKind.Tonal,
                            horizontalPadding = 12.dp,
                        )
                    }
                }
            }
        }
    }
}

/** The preamp slider and value, and the clipping warning with Avoid clipping. */
@Composable
private fun PreampCard(eq: EqState, dragging: Boolean, vm: EqEditorViewModel) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    // The peak search is the heavy part: it runs off the main thread, only when the bands change and no
    // drag is running (so a knob or node drag never waits for it). The preamp is added on top, which is cheap.
    var curvePeak by remember { mutableStateOf(eq.curvePeak()) }
    LaunchedEffect(eq.bands, dragging) {
        if (!dragging) curvePeak = withContext(Dispatchers.Default) { curvePeakDb(eq.bands) }
    }
    val over = max(0.0, curvePeak + eq.preamp)
    EqCard(title = "Preamp") {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SmSlider(
                value = eq.preamp.coerceIn(PREAMP_MIN, 0.0).toFloat(),
                onValueChange = { v -> vm.beginEdit(); vm.setPreamp(v.toDouble()) },
                onValueChangeFinished = { vm.endEdit() },
                valueRange = PREAMP_MIN.toFloat()..0f,
                modifier = Modifier.weight(1f),
                contentDescription = "Preamp",
            )
            Box(
                Modifier.background(t.s2, RoundedCornerShape(d.radius))
                    .border(1.dp, t.line2, RoundedCornerShape(d.radius))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                SmText("%+.1f dB".format(eq.preamp), weight = FontWeight.Medium, mono = true)
            }
        }
        if (over > 0.05) {
            Row(
                Modifier.fillMaxWidth()
                    .background(t.bad.copy(alpha = 0.16f), RoundedCornerShape(d.radius))
                    .border(1.dp, t.bad.copy(alpha = 0.5f), RoundedCornerShape(d.radius))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    SmText("Clipping risk", color = t.bad, weight = FontWeight.SemiBold)
                    SmText("%.1f dB over".format(over), color = t.tx2, size = d.small, mono = true)
                }
                SmButton("Avoid clipping", vm::avoidClipping, kind = SmButtonKind.Primary, horizontalPadding = 12.dp)
            }
        }
    }
}
