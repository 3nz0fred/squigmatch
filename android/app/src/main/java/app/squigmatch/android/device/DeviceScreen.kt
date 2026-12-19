package app.squigmatch.android.device

import android.content.ClipData
import app.squigmatch.android.ui.StyledSwitch
import android.content.ClipboardManager
import android.content.Context
import android.Manifest
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.BottomSheetDefaults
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
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.squigmatch.shared.DeviceInfoDto
import app.squigmatch.shared.DeviceSlotDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.EqHistoryEntryDto
import app.squigmatch.shared.PresetDto
import app.squigmatch.shared.match.WriteSource
import app.squigmatch.shared.match.availableSources
import app.squigmatch.android.ui.sameDevice
import app.squigmatch.shared.match.effectiveSource
import app.squigmatch.android.ui.theme.GlassBar
import app.squigmatch.android.ui.theme.GlassStrip
import app.squigmatch.android.ui.theme.GlassSurface
import app.squigmatch.android.ui.theme.SheenButton
import app.squigmatch.android.ui.theme.glassBarColors
import app.squigmatch.android.ui.theme.glassContainer
import app.squigmatch.android.ui.theme.glassSafeTextColor
import app.squigmatch.android.ui.theme.glassTint
import app.squigmatch.android.ui.theme.inputTopEdge
import app.squigmatch.shared.match.writeButtonLabel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Device EQ: the USB DACs and dongles that keep a parametric EQ inside them. A header (device, connection, EQ switch,
 * Write), the chart of the shown slot, then one card per slot. Every write shows what the device will really store
 * first, backs up the slot, and is read back; Undo takes back the last action.
 *
 * What the big Write button writes is the "What to write" selector: [writeSource] is the user's choice (or what the
 * screen they came from handed over), shown only if it still exists among [editorHasBands], [fitKinds] and the
 * clipboard. [autoWrite] is a hand-off ("Send to DAC"; [autoWriteKey]: only to that device): once a device and a slot are ready it starts that write
 * (the preview sheet) by itself, then calls [onAutoWriteHandled]; until then the screen says what is missing.
 * [editorEq] is the EQ editor's current EQ; [onOpenInEditor] loads an EQ (with a name for the message) into the editor.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun DeviceScreen(
    vm: DeviceViewModel,
    fitKinds: Set<String>,
    editorHasBands: Boolean,
    writeSource: WriteSource?,
    onWriteSource: (WriteSource) -> Unit,
    autoWrite: WriteSource?,
    autoWriteKey: String? = null,
    onAutoWriteHandled: () -> Unit,
    editorEq: () -> EqDocument,
    onOpenInEditor: (EqDocument, String) -> Unit,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val snackbar = remember { SnackbarHostState() }
    var renaming by remember { mutableStateOf<Int?>(null) }
    var pendingEditor by remember { mutableStateOf<Pair<EqDocument, String>?>(null) }
    // "Show Bluetooth devices" asks for Android's Nearby devices permission (API 31+) only when it is first turned on.
    val btPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) vm.say("SquigMatch needs the Nearby devices permission to list Bluetooth devices.")
        vm.setBluetooth(granted)
    }
    val clipboardHasText = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
        .primaryClipDescription?.hasMimeType("text/*") == true
    val sources = availableSources(editorHasBands, fitKinds, clipboardHasText)
    val source = effectiveSource(writeSource, sources)
    // Bands the editor can't hold (low-pass, high-pass...) are dropped on the way: say so before opening it.
    val openInEditor: (EqDocument, String) -> Unit = { doc, model ->
        if (editorDropNote(doc.warnings) != null) pendingEditor = doc to model else onOpenInEditor(doc, model)
    }

    LaunchedEffect(Unit) {
        vm.refreshQuickLoad()
        vm.onTabShown()
    }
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

    val paste: (Int?) -> Unit = { slot ->
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        if (text.isNullOrBlank()) vm.say("The clipboard is empty.") else vm.writePasted(text, slot)
    }
    // The big Write button and a "Send to DAC" hand-off: both go to the preview sheet, then the write.
    val startWrite: (WriteSource) -> Unit = { s ->
        when (s) {
            WriteSource.EditorEq -> vm.writeEditor(editorEq())
            WriteSource.IemFit -> vm.writeFit("iem")
            WriteSource.HeadphoneFit -> vm.writeFit("headphone")
            WriteSource.Clipboard -> paste(null)
        }
    }
    // What a hand-off waits for, in plain words (null: nothing, the write can start).
    val d0 = ui.device
    val missing = when {
        !ui.scanned || ui.busy != null && ui.read == null -> "Looking for your device…"
        d0 == null -> "Plug in a USB DAC or dongle (an OTG adapter may be needed), or pair a Bluetooth one."
        autoWrite != null && !sameDevice(autoWriteKey, d0) -> "The connected device changed. Cancel, then press Send to device again."
        !d0.permitted -> "Allow access to ${d0.title} below."
        !d0.info.supported -> "${d0.title} isn't supported yet."
        targetSlot(d0.info, ui.shownSlot, ui.activeSlot) == null -> "This device has no slot that can be written."
        ui.working -> "Wait for the device to finish…"
        else -> null
    }
    LaunchedEffect(autoWrite, missing) {
        if (autoWrite != null && missing == null) {
            onAutoWriteHandled()
            startWrite(autoWrite)
        }
    }

    Scaffold(
        containerColor = glassContainer(MaterialTheme.colorScheme.background),
        contentColor = contentColorFor(MaterialTheme.colorScheme.background),
        modifier = Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            GlassBar {
                LargeFlexibleTopAppBar(
                    colors = glassBarColors(),
                    title = { Text("Device") },
                    subtitle = { Text("The EQ stored inside a DAC or dongle") },
                    actions = {
                        IconButton(onClick = vm::refreshAndRead) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Look for devices and read every slot again")
                        }
                    },
                    scrollBehavior = scroll,
                )
            }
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
            if (autoWrite != null && missing != null) {
                item(key = "waiting") {
                    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Ready to send the ${autoWrite.phrase}", style = MaterialTheme.typography.titleSmall)
                            Text(missing, style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = onAutoWriteHandled) { Text("Cancel") }
                        }
                    }
                }
            }
            val progress = ui.busy ?: ui.planning
            if (progress != null) {
                item(key = "busy") {
                    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            LoadingIndicator(Modifier.size(32.dp))
                            Text(progress, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            val banner = ui.errorBanner
            if (banner != null) {
                item(key = "errorBanner") {
                    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(banner, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (ui.canRetryError) {
                                    TextButton(onClick = vm::retryLastError, enabled = !ui.working) {
                                        Text("Retry", color = MaterialTheme.colorScheme.onErrorContainer)
                                    }
                                }
                                TextButton(onClick = vm::dismissErrorBanner) {
                                    Text("Dismiss", color = MaterialTheme.colorScheme.onErrorContainer)
                                }
                            }
                        }
                    }
                }
            }
            if (ui.visible.isEmpty()) {
                item(key = "none") {
                    GlassStrip(Modifier.fillMaxWidth()) {
                        Column {
                            Text(
                                when {
                                    !ui.scanned -> "Looking for devices…"
                                    ui.devices.isNotEmpty() ->
                                        "No DAC or dongle found. ${ui.devices.size} other USB device(s) are hidden; turn on \"Show all USB devices\" to list them."
                                    else -> "No device found. Plug in a USB DAC or dongle (an OTG adapter may be needed) and it will appear here." +
                                        if (ui.bluetooth) " Paired FiiO Bluetooth devices are listed too." else ""
                                },
                                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (showAllShortcut(ui.scanned, ui.showAll, ui.visible.size)) {
                                FilledTonalButton(onClick = { vm.setShowAll(true) }, modifier = Modifier.padding(top = 8.dp)) {
                                    Text("Show all USB devices")
                                }
                            }
                        }
                    }
                }
            }
            if (ui.visible.size > 1) {
                item(key = "picker") { DevicePicker(ui, vm) }
            }
            val d = ui.device
            if (d != null) {
                when {
                    !d.permitted -> item(key = "permission") { PermissionCard(d, vm) }
                    !d.info.supported -> item(key = "unsupported") { UnsupportedCard(d, vm) }
                    else -> supportedItems(d, ui, vm, sources, source, onWriteSource, startWrite, openInEditor, paste) { renaming = it }
                }
            }
            item(key = "showall") {
                GlassStrip(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.setShowAll(!ui.showAll) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = ui.showAll, onCheckedChange = vm::setShowAll)
                        Text("Show all USB devices", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            item(key = "bluetooth") {
                val toggleBluetooth: (Boolean) -> Unit = { on ->
                    if (on && vm.bluetoothNeedsPermission()) btPermission.launch(Manifest.permission.BLUETOOTH_CONNECT) else vm.setBluetooth(on)
                }
                GlassStrip(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().clickable { toggleBluetooth(!ui.bluetooth) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = ui.bluetooth, onCheckedChange = toggleBluetooth)
                        Column {
                            Text("Show Bluetooth devices", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Paired FiiO devices. Pair them in Android's Bluetooth settings first.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }

    ui.dump?.let { text ->
        val d = ui.device
        val subject = dumpShareSubject(d?.usb?.vendorId ?: 0, d?.usb?.productId ?: 0)
        DumpSheet(
            text, subject, onCopy = vm::copyDump, onDismiss = vm::dismissDump,
            onShare = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, text)
                context.startActivity(Intent.createChooser(send, subject))
            },
        )
    }

    ui.plan?.let { c ->
        FitPreviewSheet(
            c, ui.device?.info?.model.orEmpty(),
            onWrite = vm::confirmWrite,
            onOpenInEditor = {
                vm.cancelWrite()
                onOpenInEditor(c.plan.eq, ui.device?.info?.model.orEmpty())
            },
            onCancel = vm::cancelWrite,
        )
    }
    ui.outcome?.let { o -> OutcomeSheet(o, onDismiss = vm::dismissOutcome) }

    ui.ask?.let { a ->
        val info = ui.device?.info
        val model = info?.model.orEmpty()
        when (a) {
            is DeviceAsk.Reset -> {
                val name = info?.let { slotLabelOf(it, ui.names, a.slot) } ?: "this slot"
                AlertDialog(
                    containerColor = glassTint(AlertDialogDefaults.containerColor),
                    onDismissRequest = vm::dismissAsk,
                    title = { Text("Reset $name to flat?") },
                    text = { Text("$name will hold a flat EQ (no boost or cut). Its current EQ is backed up first, and Undo puts it back.") },
                    confirmButton = { TextButton(onClick = vm::confirmAsk) { Text("Reset") } },
                    dismissButton = { TextButton(onClick = vm::dismissAsk) { Text("Cancel") } },
                )
            }
            DeviceAsk.Restore -> AlertDialog(
                containerColor = glassTint(AlertDialogDefaults.containerColor),
                onDismissRequest = vm::dismissAsk,
                title = { Text("Restore backup?") },
                text = { Text("Write the last backup of $model back to the slot it came from?") },
                confirmButton = { TextButton(onClick = vm::confirmAsk) { Text("Restore") } },
                dismissButton = { TextButton(onClick = vm::dismissAsk) { Text("Cancel") } },
            )
        }
    }

    renaming?.let { id ->
        val info = ui.device?.info
        val slot = info?.slots?.firstOrNull { it.id == id }
        if (info == null || slot == null) {
            renaming = null
        } else {
            var text by remember(id) { mutableStateOf(ui.names[id].orEmpty()) }
            AlertDialog(
                containerColor = glassTint(AlertDialogDefaults.containerColor),
                onDismissRequest = { renaming = null },
                title = { Text("Rename slot") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Name for ${slot.name} on ${info.model} (kept on this phone only; empty = default):",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        OutlinedTextField(
                            value = text, onValueChange = { text = it.take(SLOT_NAME_MAX) }, singleLine = true,
                            placeholder = { Text(slot.name) },
                            modifier = Modifier.inputTopEdge(hasLabel = false, cornerRadius = 4.dp),
                        )
                    }
                },
                confirmButton = { TextButton(onClick = { vm.rename(id, text); renaming = null }) { Text("Save") } },
                dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
            )
        }
    }

    pendingEditor?.let { (doc, model) ->
        AlertDialog(
            containerColor = glassTint(AlertDialogDefaults.containerColor),
            onDismissRequest = { pendingEditor = null },
            title = { Text("Open in the EQ editor?") },
            text = { Text(editorDropNote(doc.warnings).orEmpty()) },
            confirmButton = { TextButton(onClick = { pendingEditor = null; onOpenInEditor(doc, model) }) { Text("Open anyway") } },
            dismissButton = { TextButton(onClick = { pendingEditor = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun DevicePicker(ui: DeviceUi, vm: DeviceViewModel) {
    GlassStrip {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ui.visible.forEach { d ->
                FilterChip(
                    selected = d.name == ui.selected, onClick = { vm.select(d) },
                    label = { Text(devicePickerLabel(d.title, !d.permitted || d.info.supported)) },
                )
            }
        }
    }
}

@Composable
private fun PermissionCard(d: AttachedDevice, vm: DeviceViewModel) {
    InfoCard(d.title) {
        Text("${d.idText}. SquigMatch needs your permission to talk to this device.", style = MaterialTheme.typography.bodyMedium)
        FilledTonalButton(onClick = { vm.requestPermission(d) }) { Text("Allow access") }
    }
}

@Composable
private fun UnsupportedCard(d: AttachedDevice, vm: DeviceViewModel) {
    InfoCard(d.title, pill = "● Not supported", bluetooth = d.isBluetooth) {
        Text("${d.idText}. Not supported yet.", style = MaterialTheme.typography.bodyMedium)
        if (d.info.note.isNotBlank()) {
            Text(d.info.note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedButton(onClick = vm::copyReport) { Text("Copy device report") }
        if (!d.isBluetooth) OutlinedButton(onClick = vm::dumpForSupport) { Text("Dump for support") }
    }
}

@Composable
private fun BluetoothMark() {
    Icon(
        Icons.Rounded.Bluetooth, contentDescription = "Bluetooth",
        modifier = Modifier.padding(end = 8.dp).size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun InfoCard(title: String, pill: String? = null, bluetooth: Boolean = false, content: @Composable () -> Unit) {
    GlassSurface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (bluetooth) BluetoothMark()
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (pill != null) {
                    // Amber, like the desktop's "Not supported" connection pill.
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.tertiaryContainer) {
                        Text(
                            pill, style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
            content()
        }
    }
}

/** The curve (dB at the shared grid) of a slot, from the live read for the active one, else from memory. */
private fun curveOf(ui: DeviceUi, slot: Int): List<Double> =
    if (slot == ui.activeSlot && ui.read != null) ui.read.curveDb else ui.known[slot]?.curveDb.orEmpty()

private fun eqOf(ui: DeviceUi, slot: Int): Pair<EqDocument, Double>? =
    if (slot == ui.activeSlot && ui.read != null) ui.read.eq to ui.read.pregain else ui.known[slot]?.let { it.eq to it.pregain }

private fun nowIso(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date())

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
private fun LazyListScope.supportedItems(
    d: AttachedDevice,
    ui: DeviceUi,
    vm: DeviceViewModel,
    sources: List<WriteSource>,
    source: WriteSource?,
    onSource: (WriteSource) -> Unit,
    write: (WriteSource) -> Unit,
    onOpenInEditor: (EqDocument, String) -> Unit,
    paste: (Int?) -> Unit,
    rename: (Int) -> Unit,
) {
    val info = d.info
    item(key = "header") { DeviceHeader(d, ui, vm) }
    item(key = "quickload") { QuickLoadCard(info, ui, vm, sources, source, onSource, write) }
    item(key = "chart") { ChartCard(info, ui, vm, onOpenInEditor, paste) }

    val users = info.slots.filter { it.writable }
    val presets = info.slots.filter { !it.writable }
    items(users.size, key = { "slot${users[it].id}" }) { i -> SlotCard(users[i], info, ui, vm, paste, rename) }
    if (presets.isNotEmpty()) {
        item(key = "presets") { PresetsSection(presets, info, ui, vm, paste) }
    }
    if (ui.dac.isNotEmpty()) {
        item(key = "dac") { DacCard(ui, vm) }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun DeviceHeader(
    d: AttachedDevice,
    ui: DeviceUi,
    vm: DeviceViewModel,
) {
    val info = d.info
    val working = ui.working
    var menu by remember { mutableStateOf(false) }
    val statusPill = when {
        !d.isBluetooth -> "● Connected"
        ui.read != null -> "● Connected"
        else -> "● Paired"
    }
    GlassSurface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (d.isBluetooth) BluetoothMark()
                Column(Modifier.weight(1f)) {
                    Text(d.title, style = MaterialTheme.typography.titleLarge)
                    Text(
                        "${info.model}, up to ${info.maxBands} bands",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text(
                        statusPill, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
            if (info.note.isNotBlank()) {
                Text(info.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (d.btTarget?.needsAudio == true) {
                Text(
                    "While it talks to the device, SquigMatch plays silence to it (it only answers then). Your music isn't interrupted.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (ui.read == null) {
                FilledTonalButton(onClick = vm::read, enabled = !working) {
                    Text(if (d.isBluetooth) "Connect & read EQ" else "Read EQ from device")
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (ui.read != null) {
                    val on = info.disabledSlot == null || ui.activeSlot != info.disabledSlot
                    val canDisable = info.canDisable ?: (info.disabledSlot != null)
                    Text("EQ", style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.width(8.dp))
                    StyledSwitch(
                        checked = on,
                        onCheckedChange = { vm.setEnabled(it) },
                        enabled = !working && (canDisable || !on),
                    )
                }
                Spacer(Modifier.weight(1f))
                val undo = ui.undoTop
                if (undo != null) {
                    TextButton(onClick = vm::undo, enabled = !working, modifier = Modifier.weight(3f, fill = false)) {
                        Text(undoLabel(undo.text), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                OutlinedButton(onClick = vm::askRestore, enabled = !working, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                    Text("Restore backup", maxLines = 1)
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = "More diagnostics") }
                    DropdownMenu(
                        containerColor = glassTint(MenuDefaults.containerColor),
                        expanded = menu, onDismissRequest = { menu = false }) {
                        @Composable fun item(text: String, enabled: Boolean = true, action: () -> Unit) = DropdownMenuItem(
                            text = { Text(text) }, enabled = enabled, onClick = { menu = false; action() },
                        )
                        item("Read active slot", !working) { vm.read() }
                        item("Read all slots", !working) { vm.readAll() }
                        HorizontalDivider()
                        item("Copy device report") { vm.copyReport() }
                        item("Dump for support", !working && !d.isBluetooth) { vm.dumpForSupport() }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickLoadCard(
    info: DeviceInfoDto,
    ui: DeviceUi,
    vm: DeviceViewModel,
    sources: List<WriteSource>,
    source: WriteSource?,
    onSource: (WriteSource) -> Unit,
    write: (WriteSource) -> Unit,
) {
    val working = ui.working
    val target = targetSlot(info, ui.shownSlot, ui.activeSlot)
    val targetName = target?.let { slotLabelOf(info, ui.names, it) }
    var tab by remember { mutableStateOf(0) } // 0 = Current, 1 = Saved Presets, 2 = Recent
    var presetQuery by remember { mutableStateOf("") }
    GlassSurface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Load EQ to slot", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(
                    targetName?.let { "Target: $it" } ?: "Pick a USER slot",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("Current") })
                FilterChip(
                    selected = tab == 1,
                    onClick = { tab = 1; vm.refreshQuickLoad() },
                    label = { Text("Saved (${ui.savedPresets.size})") },
                )
                FilterChip(
                    selected = tab == 2,
                    onClick = { tab = 2; vm.refreshQuickLoad() },
                    label = { Text("Recent (${ui.recentHistory.size})") },
                )
            }
            when (tab) {
                0 -> {
                    if (sources.isEmpty()) {
                        Text(
                            "Nothing ready yet — run a match, edit an EQ, or pick Saved / Recent above.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            sources.forEach { s ->
                                FilterChip(selected = s == source, onClick = { onSource(s) }, label = { Text(s.label) })
                            }
                        }
                    }
                    SheenButton(
                        onClick = { source?.let(write) },
                        enabled = !working && target != null && source != null,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(writeButtonLabel(source, targetName), maxLines = 2)
                    }
                }
                1 -> {
                    if (ui.savedPresets.size > 4) {
                        OutlinedTextField(
                            value = presetQuery,
                            onValueChange = { presetQuery = it },
                            singleLine = true,
                            placeholder = { Text("Filter saved presets…") },
                            modifier = Modifier.fillMaxWidth().inputTopEdge(hasLabel = false, cornerRadius = 4.dp),
                        )
                    }
                    val filtered = if (presetQuery.isBlank()) ui.savedPresets else ui.savedPresets.filter {
                        it.name.contains(presetQuery.trim(), ignoreCase = true) ||
                            it.details.contains(presetQuery.trim(), ignoreCase = true)
                    }
                    if (filtered.isEmpty()) {
                        Text(
                            if (ui.savedPresets.isEmpty()) "No saved presets yet — save one in the EQ editor or Presets tab."
                            else "No saved presets match \"$presetQuery\".",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        filtered.take(12).forEach { preset ->
                            QuickLoadRow(
                                title = preset.name,
                                subtitle = bandsSummary(preset.eq.bands.size, preset.eq.preamp),
                                actionLabel = targetName?.let { "Write" } ?: "Write",
                                enabled = !working && target != null,
                                onClick = { vm.writePreset(preset, target) },
                            )
                        }
                    }
                }
                else -> {
                    if (ui.recentHistory.isEmpty()) {
                        Text(
                            "No recent matches or DAC writes yet.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        val now = nowIso()
                        ui.recentHistory.take(12).forEach { entry ->
                            val src = when (entry.source) {
                                "match" -> "Match"
                                "device_write" -> "DAC write"
                                "editor" -> "Editor"
                                else -> entry.source
                            }
                            val whenText = stampText(entry.created, now)
                            val bandWord = "${entry.bandCount} band${if (entry.bandCount == 1) "" else "s"}"
                            val meta = listOf(src, whenText, bandWord).filter { it.isNotBlank() }.joinToString(" · ")
                            QuickLoadRow(
                                title = entry.label,
                                subtitle = meta,
                                actionLabel = "Write",
                                enabled = !working && target != null,
                                onClick = { vm.writeHistory(entry, target) },
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = vm::clearHistory, enabled = !working) { Text("Clear history") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickLoadRow(
    title: String,
    subtitle: String,
    actionLabel: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            FilledTonalButton(onClick = onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                Text(actionLabel)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChartCard(
    info: DeviceInfoDto,
    ui: DeviceUi,
    vm: DeviceViewModel,
    onOpenInEditor: (EqDocument, String) -> Unit,
    paste: (Int?) -> Unit,
) {
    val shown = ui.shownSlot ?: ui.activeSlot
    val slot = info.slots.firstOrNull { it.id == shown }
    val eqOff = ui.activeSlot != null && info.disabledSlot != null && ui.activeSlot == info.disabledSlot && shown == ui.activeSlot
    val primary = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    GlassSurface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val title = when {
                eqOff -> "EQ off"
                slot == null -> info.model
                slot.writable -> "Slot ${slotNumber(info.slots, slot.id)} · ${slotLabel(slot, ui.names)}"
                else -> "${slotLabel(slot, ui.names)} · built-in preset"
            }
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (eqOff) {
                Text(
                    "Active · EQ bypassed on ${info.model}",
                    style = MaterialTheme.typography.bodySmall, color = muted,
                )
            } else if (slot != null) {
                val isActive = slot.id == ui.activeSlot
                Text(
                    slotCaption(isActive, ui.readAt, ui.read != null, ui.known[slot.id], nowIso()),
                    style = MaterialTheme.typography.bodySmall, color = muted,
                )
            }
            // The shown slot solid on top, the active one dashed when another is shown, compared slots thin beneath.
            val legend = if (eqOff) emptyList() else legendEntries(
                shown, ui.activeSlot, ui.compare, { slotLabelOf(info, ui.names, it) }, { curveOf(ui, it).isNotEmpty() },
            )
            val colours = legend.filter { it.kind == LegendKind.COMPARED }.mapIndexed { i, e -> e.slot to CompareColours[i % CompareColours.size] }.toMap()
            val lines = legend.reversed().map { e ->
                val db = curveOf(ui, e.slot)
                when (e.kind) {
                    LegendKind.SHOWN -> CurveLine(db, primary, label = e.label)
                    LegendKind.ACTIVE -> CurveLine(db, muted, dashed = true, width = 2.dp, label = e.label)
                    LegendKind.COMPARED -> CurveLine(db, colours.getValue(e.slot), width = 1.8.dp, label = e.label)
                }
            }
            val unread = !eqOff && shown != null && curveOf(ui, shown).isEmpty()
            DeviceChart(
                freqs = ui.freqs, lines = lines, height = 190.dp,
                empty = when {
                    eqOff -> "EQ is currently turned off on this device."
                    ui.busy != null && ui.read == null -> "Reading…"
                    ui.read == null && ui.known.isEmpty() -> "Press Read to see the EQ stored on the device."
                    else -> "This slot hasn't been read yet."
                },
            )
            if (eqOff) {
                SheenButton(onClick = { vm.setEnabled(true) }, enabled = !ui.working, modifier = Modifier.fillMaxWidth()) {
                    Text("Turn EQ on")
                }
            } else if (unread && slot != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    FilledTonalButton(onClick = { vm.readSlot(slot.id) }, enabled = !ui.working, modifier = Modifier.weight(1f)) {
                        Text("Read slot")
                    }
                    SheenButton(onClick = { vm.activate(slot.id) }, enabled = !ui.working, modifier = Modifier.weight(1f)) {
                        Text("Activate")
                    }
                }
            }
            if (legend.size > 1) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    legend.forEach { e ->
                        val colour = when (e.kind) {
                            LegendKind.SHOWN -> primary
                            LegendKind.ACTIVE -> muted
                            LegendKind.COMPARED -> colours.getValue(e.slot)
                        }
                        LegendChip(e.label, colour, e.kind == LegendKind.ACTIVE, if (e.kind == LegendKind.COMPARED) ({ vm.toggleCompare(e.slot) }) else null)
                    }
                }
            }
            val eq = if (eqOff) null else shown?.let { eqOf(ui, it) }
            val tiles = statTiles(
                eq?.let { it.first.bands.size to it.second }, ui.activeSlot,
                ui.activeSlot?.let { slotLabelOf(info, ui.names, it) },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                StatTile("Pre-gain", tiles.pregain, Modifier.weight(1f))
                StatTile("Bands", tiles.bands, Modifier.weight(1f))
                StatTile("Active slot", tiles.active, Modifier.weight(1f))
            }
            val canWriteSlot = !ui.working && slot?.writable == true
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FilledTonalButton(
                    onClick = { eq?.let { onOpenInEditor(it.first, info.model) } },
                    enabled = eq != null && !ui.working,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) { Text("Edit in EQ editor") }
                OutlinedButton(
                    onClick = vm::copyEq,
                    enabled = eq != null && !ui.working,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) { Text("Copy EQ") }
                OutlinedButton(
                    onClick = { paste(slot?.id) },
                    enabled = canWriteSlot,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) { Text("Paste EQ") }
                OutlinedButton(
                    onClick = vm::askReset,
                    enabled = canWriteSlot,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) { Text("Reset to flat") }
            }
            if (eq != null) {
                eq.first.warnings.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
                var showBands by remember(shown) { mutableStateOf(false) }
                TextButton(onClick = { showBands = !showBands }) { Text(if (showBands) "Hide bands" else "Show bands") }
                if (showBands) {
                    CompactBandList(eq.first.bands.map { BandLine(it.type, it.fc, it.gain, it.q, it.enabled) })
                }
            }
        }
    }
}

/** A legend entry: its colour, its name, and an x that stops comparing the slot (compared slots only). */
@Composable
private fun LegendChip(text: String, colour: Color, dashed: Boolean, onRemove: (() -> Unit)?) {
    Surface(shape = CircleShape, color = Color.Transparent, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Row(Modifier.padding(start = 10.dp, end = if (onRemove == null) 10.dp else 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(width = 14.dp, height = if (dashed) 2.dp else 3.dp).background(colour, MaterialTheme.shapes.extraSmall))
            Spacer(Modifier.width(6.dp))
            Text(text, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(vertical = 5.dp))
            if (onRemove != null) {
                IconButton(onClick = onRemove, modifier = Modifier.size(24.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Stop comparing $text", modifier = Modifier.size(14.dp))
                }
            }
        }
    }
}

/** A big value with a small label under it. */
@Composable
private fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = modifier) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(value, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SlotCard(
    slot: DeviceSlotDto, info: DeviceInfoDto, ui: DeviceUi, vm: DeviceViewModel, paste: (Int?) -> Unit,
    rename: ((Int) -> Unit)? = null,
) {
    val isActive = slot.id == ui.activeSlot
    val isShown = slot.id == (ui.shownSlot ?: ui.activeSlot)
    val db = curveOf(ui, slot.id)
    val eq = eqOf(ui, slot.id)
    val working = ui.working
    val number = slotNumber(info.slots, slot.id)
    GlassSurface(
        shape = MaterialTheme.shapes.extraLarge,
        color = if (isShown) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer,
        border = if (isShown) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier.fillMaxWidth().clickable { vm.show(slot.id) },
    ) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (number.isNotEmpty()) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(34.dp)) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(number, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(slotLabel(slot, ui.names), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f, fill = false))
                        if (slot.writable && rename != null) {
                            IconButton(onClick = { rename(slot.id) }, modifier = Modifier.size(28.dp)) {
                                Icon(
                                    Icons.Rounded.Edit, contentDescription = "Rename ${slot.name} (kept on this phone only)",
                                    modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (isActive) Chip("ACTIVE", MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary)
                        if (isShown) Chip("SHOWN", MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                    Text(
                        if (eq != null) bandsSummary(eq.first.bands.size, eq.second) else "Not read yet",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                CurveThumbnail(
                    ui.freqs, db,
                    if (isShown) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    Modifier.padding(end = 8.dp).size(width = 72.dp, height = 32.dp),
                )
            }
            Row {
                TextButton(onClick = { vm.toggleCompare(slot.id) }, enabled = db.isNotEmpty() && !isShown) {
                    Text(if (slot.id in ui.compare) "UNCOMPARE" else "COMPARE")
                }
                TextButton(onClick = { vm.activate(slot.id) }, enabled = !working && !isActive) { Text("ACTIVATE") }
                if (slot.writable) {
                    TextButton(onClick = { paste(slot.id) }, enabled = !working) { Text("PASTE") }
                }
            }
        }
    }
}

@Composable
private fun Chip(text: String, container: Color, content: Color) {
    Surface(shape = MaterialTheme.shapes.small, color = container) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = content, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
    }
}

@Composable
private fun PresetsSection(presets: List<DeviceSlotDto>, info: DeviceInfoDto, ui: DeviceUi, vm: DeviceViewModel, paste: (Int?) -> Unit) {
    val presetSelected = presets.any { it.id == ui.activeSlot || it.id == ui.shownSlot }
    var open by remember(presetSelected) { mutableStateOf(presetSelected) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassSurface(
            shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth().clickable { open = !open },
        ) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Built-in presets (${presets.size})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(if (open) "Hide" else "Show", style = MaterialTheme.typography.labelLarge, color = glassSafeTextColor(MaterialTheme.colorScheme.primary))
            }
        }
        if (open) presets.forEach { SlotCard(it, info, ui, vm, paste) }
    }
}

@Composable
private fun DacCard(ui: DeviceUi, vm: DeviceViewModel) {
    GlassSurface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("DAC settings", style = MaterialTheme.typography.titleMedium)
            Text("Stored in the device", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            dacRows(ui.dac, ui.dacSpecs).forEach { row ->
                key(row.name) {
                    var open by remember(row.name) { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(row.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        Box {
                            OutlinedButton(onClick = { open = true }, enabled = !ui.working && row.choices.size > 1) {
                                Text(row.choices[row.selected].label)
                            }
                            DropdownMenu(
                                containerColor = glassTint(MenuDefaults.containerColor),
                                expanded = open, onDismissRequest = { open = false }) {
                                row.choices.forEachIndexed { i, c ->
                                    DropdownMenuItem(
                                        text = { Text(c.label) }, enabled = i != row.selected,
                                        onClick = { open = false; vm.setDac(row.name, c.valueJson) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The "Dump for support" result: scrollable monospace text to copy or share. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DumpSheet(text: String, subject: String, onCopy: () -> Unit, onShare: () -> Unit, onDismiss: () -> Unit) {
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    ModalBottomSheet(
        containerColor = glassTint(BottomSheetDefaults.ContainerColor),
        contentColor = contentColorFor(BottomSheetDefaults.ContainerColor),
        onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(subject, style = MaterialTheme.typography.titleMedium)
            Text("Reads only \u2014 nothing is written to the device.", style = MaterialTheme.typography.bodyMedium)
            Text(
                text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.fillMaxWidth().height(320.dp).verticalScroll(rememberScrollState()),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SheenButton(onClick = onCopy) { Text("Copy") }
                OutlinedButton(onClick = onShare) { Text("Share") }
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        }
    }
}

/** After a write or restore: did the read-back match? */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OutcomeSheet(o: DeviceOutcome, onDismiss: () -> Unit) {
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    ModalBottomSheet(
        containerColor = glassTint(BottomSheetDefaults.ContainerColor),
        contentColor = contentColorFor(BottomSheetDefaults.ContainerColor),
        onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(o.title, style = MaterialTheme.typography.headlineSmall, color = if (o.verified) MaterialTheme.colorScheme.onSurface else glassSafeTextColor(MaterialTheme.colorScheme.error))
            if (o.detail.isNotBlank()) Text(o.detail, style = MaterialTheme.typography.bodyMedium)
            if (o.verified) {
                Text("The device reports exactly what was written.", style = MaterialTheme.typography.bodyMedium)
            } else {
                Text("The device reports something different from what was written:", style = MaterialTheme.typography.bodyMedium)
                o.diffs.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
            }
            o.warnings.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            SheenButton(onClick = onDismiss) { Text("Done") }
        }
    }
}
