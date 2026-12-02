package app.squigmatch.android.device

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.squigmatch.android.DeviceInfoDto
import app.squigmatch.android.EqDocument
import app.squigmatch.android.eq.BandBadge
import app.squigmatch.android.eq.EqBand
import app.squigmatch.android.eq.EqGraph
import app.squigmatch.android.eq.EqGraphActions
import app.squigmatch.android.eq.formatDb
import app.squigmatch.android.eq.formatHz
import app.squigmatch.android.eq.formatQ
import app.squigmatch.android.eq.shapeName
import app.squigmatch.android.presets.presetEqState
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** The graph's gestures do nothing here: the device's EQ is shown read-only. */
private val NoGraphActions = EqGraphActions(
    onSelect = {}, onBeginEdit = {}, onEdit = { _, _ -> }, onEndEdit = {}, onAddAt = { _, _ -> },
    onBypass = {}, onDuplicate = {}, onDelete = {}, onShape = { _, _ -> },
)

/**
 * Device EQ: the USB DACs and dongles that keep a parametric EQ inside them. Read it, edit it in the EQ editor,
 * and write the editor's EQ or the current fit back; every write asks first, backs up the slot, and is read back.
 *
 * [fitKind] is "iem" or "headphone" when there is a fit to write, else null; [editorEq] is the EQ editor's
 * current EQ; [onOpenInEditor] loads an EQ (with a name for the message) into the editor.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun DeviceScreen(
    vm: DeviceViewModel,
    fitKind: String?,
    editorEq: () -> EqDocument,
    onBack: () -> Unit,
    onOpenInEditor: (EqDocument, String) -> Unit,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val snackbar = remember { SnackbarHostState() }
    BackHandler(onBack = onBack)

    LaunchedEffect(ui.message) {
        val m = ui.message ?: return@LaunchedEffect
        snackbar.showSnackbar(m)
        vm.consumeMessage()
    }
    LaunchedEffect(ui.clipboardOut) {
        val text = ui.clipboardOut ?: return@LaunchedEffect
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("SquigMatch", text))
        vm.clipboardDone()
        snackbar.showSnackbar("Copied to the clipboard.")
    }

    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("Device EQ") },
                subtitle = { Text("The EQ stored inside a USB DAC or dongle") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
                },
                actions = {
                    IconButton(onClick = vm::refresh, enabled = ui.busy == null) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Look for devices again")
                    }
                },
                scrollBehavior = scroll,
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().imePadding(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ui.busy?.let { label ->
                item(key = "busy") {
                    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            LoadingIndicator(Modifier.size(32.dp))
                            Text(label, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            if (ui.devices.isEmpty()) {
                item(key = "none") {
                    Text(
                        if (ui.scanned) {
                            "No USB device found. Plug in a USB DAC or dongle (an OTG adapter may be needed) and it will appear here."
                        } else {
                            "Looking for devices…"
                        },
                        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(ui.devices, key = { it.name }) { d ->
                DeviceCard(
                    d = d, selected = d.name == ui.selected, ui = ui, vm = vm, busy = ui.busy != null,
                    fitKind = fitKind, editorEq = editorEq, onOpenInEditor = onOpenInEditor,
                    onPaste = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                        if (text.isNullOrBlank()) vm.say("The clipboard is empty.") else vm.writePasted(text)
                    },
                )
            }
        }
    }

    ui.confirm?.let { c ->
        ConfirmSheet(c, ui.device?.info?.model.orEmpty(), onConfirm = vm::confirmWrite, onCancel = vm::cancelWrite)
    }
    ui.outcome?.let { o -> OutcomeSheet(o, onDismiss = vm::dismissOutcome) }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun DeviceCard(
    d: AttachedDevice,
    selected: Boolean,
    ui: DeviceUi,
    vm: DeviceViewModel,
    busy: Boolean,
    fitKind: String?,
    editorEq: () -> EqDocument,
    onOpenInEditor: (EqDocument, String) -> Unit,
    onPaste: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().clickable { vm.select(d) },
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(d.title, style = MaterialTheme.typography.titleMedium)
            val ids = "%04X:%04X".format(d.usb.vendorId, d.usb.productId)
            when {
                !d.permitted -> {
                    Text("$ids. SquigMatch needs your permission to talk to this device.", style = MaterialTheme.typography.bodyMedium)
                    FilledTonalButton(onClick = { vm.requestPermission(d) }) { Text("Allow access") }
                }
                !d.info.supported -> {
                    Text("$ids. Not supported yet.", style = MaterialTheme.typography.bodyMedium)
                    if (d.info.note.isNotBlank()) {
                        Text(d.info.note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (selected) OutlinedButton(onClick = vm::copyReport) { Text("Copy device report") }
                }
                else -> {
                    Text(
                        "$ids. ${d.info.model}, up to ${d.info.maxBands} bands.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (d.info.note.isNotBlank()) {
                        Text(d.info.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (selected) SupportedControls(d.info, ui, vm, busy, fitKind, editorEq, onOpenInEditor, onPaste)
                    else Text("Tap to open.", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun SupportedControls(
    info: DeviceInfoDto,
    ui: DeviceUi,
    vm: DeviceViewModel,
    busy: Boolean,
    fitKind: String?,
    editorEq: () -> EqDocument,
    onOpenInEditor: (EqDocument, String) -> Unit,
    onPaste: () -> Unit,
) {
    val read = ui.read
    val target = ui.targetSlot
    val targetWritable = info.slots.any { it.id == target && it.writable }
    var editingDac by remember { mutableStateOf<String?>(null) }

    Text("Slot", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        info.slots.forEach { s ->
            FilterChip(
                selected = s.id == target,
                onClick = { vm.setTarget(s.id) },
                label = { Text(s.name + if (s.id == ui.activeSlot) " (active)" else if (!s.writable) " (read-only)" else "") },
            )
        }
    }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = vm::read, enabled = !busy) { Text("Read") }
        FilledTonalButton(onClick = vm::activate, enabled = !busy && target != null && target != ui.activeSlot) { Text("Activate") }
    }
    if (read != null) {
        val on = info.disabledSlot == null || ui.activeSlot != info.disabledSlot
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("EQ on", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Switch(checked = on, onCheckedChange = vm::setEnabled, enabled = !busy)
        }
        DeviceEqView(read.eq, read.pregain)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { onOpenInEditor(read.eq, info.model) }) { Text("Open in EQ editor") }
            OutlinedButton(onClick = vm::copyEq) { Text("Copy EQ") }
        }
    } else {
        Text("Press Read to see the EQ stored on the device.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    HorizontalDivider()
    val slotName = info.slots.firstOrNull { it.id == target }?.name ?: "the slot"
    Text(
        if (targetWritable) "Write to $slotName" else "Pick a slot that is not read-only to write to it.",
        style = MaterialTheme.typography.labelLarge,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { vm.writeEditor(editorEq()) }, enabled = !busy && targetWritable) { Text("Write EQ editor") }
        FilledTonalButton(onClick = { fitKind?.let(vm::writeFit) }, enabled = !busy && targetWritable && fitKind != null) { Text("Write current fit") }
        OutlinedButton(onClick = onPaste, enabled = !busy && targetWritable) { Text("Paste and write") }
        OutlinedButton(onClick = vm::restore, enabled = !busy) { Text("Restore backup") }
    }

    if (ui.dac.isNotEmpty()) {
        HorizontalDivider()
        Text("DAC settings", style = MaterialTheme.typography.labelLarge)
        ui.dac.forEach { (name, value) ->
            val flag = (value as? JsonPrimitive)?.booleanOrNull
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                if (flag != null) {
                    Switch(checked = flag, onCheckedChange = { vm.setDac(name, it.toString()) }, enabled = !busy)
                } else {
                    TextButton(onClick = { editingDac = name }, enabled = !busy) {
                        Text((value as? JsonPrimitive)?.content ?: value.toString())
                    }
                }
            }
        }
    }
    OutlinedButton(onClick = vm::copyReport) { Text("Copy device report") }

    editingDac?.let { name ->
        var text by remember(name) { mutableStateOf((ui.dac[name] as? JsonPrimitive)?.content.orEmpty()) }
        AlertDialog(
            onDismissRequest = { editingDac = null },
            title = { Text(name) },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { vm.setDac(name, dacValueJson(text)); editingDac = null }) { Text("Set") } },
            dismissButton = { TextButton(onClick = { editingDac = null }) { Text("Cancel") } },
        )
    }
}

/** The device's EQ: the curve (read-only graph), the pre-gain, any warnings, then one row per band. */
@Composable
private fun DeviceEqView(eq: EqDocument, pregain: Double) {
    val state = remember(eq) { presetEqState(eq) }
    Text(
        "${eq.bands.size} bands, device pre-gain ${formatDb(pregain)} dB",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    eq.warnings.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    EqGraph(eq = state, overlay = null, showPair = false, actions = NoGraphActions, modifier = Modifier.fillMaxWidth(), readOnly = true)
    BandRows(state.bands)
}

@Composable
private fun BandRows(bands: List<EqBand>) {
    Column(Modifier.fillMaxWidth()) {
        bands.forEachIndexed { i, band ->
            val tone = if (band.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                BandBadge(i, band.enabled, diameter = 26.dp)
                Spacer(Modifier.size(8.dp))
                Text(shapeName(band.type) + if (band.enabled) "" else " · off", style = MaterialTheme.typography.bodyMedium, color = tone, modifier = Modifier.weight(0.34f))
                Text(formatHz(band.fc), style = MaterialTheme.typography.bodyMedium, color = tone, modifier = Modifier.weight(0.22f))
                Text(formatDb(band.gain), style = MaterialTheme.typography.bodyMedium, color = tone, modifier = Modifier.weight(0.22f))
                Text(formatQ(band.q), style = MaterialTheme.typography.bodyMedium, color = tone, modifier = Modifier.weight(0.22f))
            }
        }
    }
}

/** Before a write: where it goes, what the device will really store, and what had to change to fit. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ConfirmSheet(c: WriteConfirm, model: String, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    ModalBottomSheet(onDismissRequest = onCancel, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Write to ${c.slotName}?", style = MaterialTheme.typography.headlineSmall)
            Text(
                "${c.label} will replace what is stored in ${c.slotName} on $model. The slot's current EQ is backed up first, " +
                    "and what is written is read back to check it.",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (c.fit.warnings.isEmpty()) {
                Text("It fits the device as it is.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text("Changes needed to fit the device", style = MaterialTheme.typography.titleSmall)
                c.fit.warnings.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
            }
            val state = remember(c.fit.eq) { presetEqState(c.fit.eq) }
            Text("What the device will store: ${state.bands.size} bands, pre-gain ${formatDb(c.fit.eq.preamp)} dB", style = MaterialTheme.typography.bodyMedium)
            EqGraph(eq = state, overlay = null, showPair = false, actions = NoGraphActions, modifier = Modifier.fillMaxWidth(), readOnly = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onConfirm) { Text("Write") }
                OutlinedButton(onClick = onCancel) { Text("Cancel") }
            }
        }
    }
}

/** After a write or restore: did the read-back match? */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OutcomeSheet(o: DeviceOutcome, onDismiss: () -> Unit) {
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(o.title, style = MaterialTheme.typography.headlineSmall, color = if (o.verified) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
            if (o.detail.isNotBlank()) Text(o.detail, style = MaterialTheme.typography.bodyMedium)
            if (o.verified) {
                Text("The device reports exactly what was written.", style = MaterialTheme.typography.bodyMedium)
            } else {
                Text("The device reports something different from what was written:", style = MaterialTheme.typography.bodyMedium)
                o.diffs.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
            }
            o.warnings.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Button(onClick = onDismiss) { Text("Done") }
        }
    }
}
