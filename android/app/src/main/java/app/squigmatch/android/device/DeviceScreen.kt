package app.squigmatch.android.device

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.squigmatch.android.ui.sameDevice
import app.squigmatch.shared.DeviceInfoDto
import app.squigmatch.shared.DeviceSlotDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.match.WriteSource
import app.squigmatch.shared.match.availableSources
import app.squigmatch.shared.match.effectiveSource
import app.squigmatch.shared.match.writeButtonLabel
import app.squigmatch.shared.ui.components.LocalSmInDialog
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmChip
import app.squigmatch.shared.ui.components.SmDropdown
import app.squigmatch.shared.ui.components.SmField
import app.squigmatch.shared.ui.components.SmLabelled
import app.squigmatch.shared.ui.components.SmLedDot
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmPhoneBar
import app.squigmatch.shared.ui.components.SmSearchField
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmSwitch
import app.squigmatch.shared.ui.components.SmSwitchRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Device EQ: the USB and Bluetooth DACs that keep a parametric EQ inside them.
 * Messages and clipboard actions flow through the root snackbar in App.kt.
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
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val context = LocalContext.current
    var renaming by remember { mutableStateOf<Int?>(null) }
    var pendingEditor by remember { mutableStateOf<Pair<EqDocument, String>?>(null) }
    val btPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) vm.say("SquigMatch needs the Nearby devices permission to list Bluetooth devices.")
        vm.setBluetooth(granted)
    }
    val clipboardHasText = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
        .primaryClipDescription?.hasMimeType("text/*") == true
    val sources = availableSources(editorHasBands, fitKinds, clipboardHasText)
    val source = effectiveSource(writeSource, sources)
    val openInEditor: (EqDocument, String) -> Unit = { doc, model ->
        if (editorDropNote(doc.warnings) != null) pendingEditor = doc to model else onOpenInEditor(doc, model)
    }

    LaunchedEffect(Unit) {
        vm.refreshQuickLoad()
        vm.onTabShown()
    }

    val paste: (Int?) -> Unit = { slot ->
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        if (text.isNullOrBlank()) vm.say("The clipboard is empty.") else vm.writePasted(text, slot)
    }
    val startWrite: (WriteSource) -> Unit = { s ->
        when (s) {
            WriteSource.EditorEq -> vm.writeEditor(editorEq())
            WriteSource.IemFit -> vm.writeFit("iem")
            WriteSource.HeadphoneFit -> vm.writeFit("headphone")
            WriteSource.Clipboard -> paste(null)
        }
    }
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
        containerColor = Color.Transparent,
        contentColor = t.tx,
        modifier = Modifier.fillMaxSize(),
        topBar = {
            SmPhoneBar(
                title = "Device",
                modifier = Modifier.statusBarsPadding(),
                actions = {
                    SmButton(
                        null, vm::refreshAndRead,
                        icon = Icons.Rounded.Refresh,
                        contentDescription = "Look for devices and read every slot again",
                    )
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().imePadding(),
            contentPadding = PaddingValues(
                start = 12.dp, end = 12.dp, top = padding.calculateTopPadding() + 4.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (autoWrite != null && missing != null) {
                item(key = "waiting") {
                    SmPane(Modifier.fillMaxWidth(), contentPadding = 14.dp, spacing = 6.dp) {
                        SmText("Ready to send the ${autoWrite.phrase}", weight = FontWeight.SemiBold)
                        SmText(missing, color = t.tx2, size = d.small, maxLines = 4)
                        SmButton("Cancel", onAutoWriteHandled, horizontalPadding = 12.dp)
                    }
                }
            }
            val progress = ui.busy ?: ui.planning
            if (progress != null) {
                item(key = "busy") {
                    SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator(Modifier.size(20.dp), color = t.acText, strokeWidth = 2.dp)
                            SmText(progress, size = d.small, maxLines = 3)
                        }
                    }
                }
            }
            val banner = ui.errorBanner
            if (banner != null) {
                item(key = "errorBanner") {
                    val shape = RoundedCornerShape(12.dp)
                    Column(
                        Modifier.fillMaxWidth()
                            .background(t.bad.copy(alpha = 0.16f), shape)
                            .border(1.dp, t.bad.copy(alpha = 0.5f), shape)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SmText(banner, color = t.tx, size = d.small, maxLines = 5)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (ui.canRetryError) {
                                SmButton("Retry", vm::retryLastError, enabled = !ui.working, kind = SmButtonKind.Tonal, horizontalPadding = 12.dp)
                            }
                            SmButton("Dismiss", vm::dismissErrorBanner, horizontalPadding = 12.dp)
                        }
                    }
                }
            }
            if (ui.visible.isEmpty()) {
                item(key = "none") {
                    SmPane(Modifier.fillMaxWidth(), contentPadding = 16.dp, spacing = 10.dp) {
                        SmText(
                            when {
                                !ui.scanned -> "Looking for devices…"
                                ui.devices.isNotEmpty() ->
                                    "No DAC or dongle found. ${ui.devices.size} other USB device(s) are hidden; turn on \"Show all USB devices\" to list them."
                                else -> "No device found. Plug in a USB DAC or dongle (an OTG adapter may be needed) and it will appear here." +
                                    if (ui.bluetooth) " Paired FiiO Bluetooth devices are listed too." else ""
                            },
                            color = t.tx2, maxLines = 5,
                        )
                        if (showAllShortcut(ui.scanned, ui.showAll, ui.visible.size)) {
                            SmButton("Show all USB devices", { vm.setShowAll(true) }, kind = SmButtonKind.Tonal)
                        }
                    }
                }
            }
            if (ui.visible.size > 1) {
                item(key = "picker") { DevicePicker(ui, vm) }
            }
            val dev = ui.device
            if (dev != null) {
                when {
                    !dev.permitted -> item(key = "permission") { PermissionCard(dev, vm) }
                    !dev.info.supported -> item(key = "unsupported") { UnsupportedCard(dev, vm) }
                    else -> supportedItems(dev, ui, vm, sources, source, onWriteSource, startWrite, openInEditor, paste) { renaming = it }
                }
            }
            item(key = "discoveryOptions") {
                val toggleBluetooth: (Boolean) -> Unit = { on ->
                    if (on && vm.bluetoothNeedsPermission()) btPermission.launch(Manifest.permission.BLUETOOTH_CONNECT) else vm.setBluetooth(on)
                }
                SmPane(Modifier.fillMaxWidth(), contentPadding = 14.dp, spacing = 4.dp) {
                    SmSwitchRow(
                        label = "Show all USB devices",
                        checked = ui.showAll,
                        onCheckedChange = vm::setShowAll,
                    )
                    SmSwitchRow(
                        label = "Show Bluetooth devices",
                        hint = "Paired FiiO devices. Pair them in Android's Bluetooth settings first.",
                        checked = ui.bluetooth,
                        onCheckedChange = toggleBluetooth,
                    )
                }
            }
        }
    }

    ui.dump?.let { text ->
        val dev = ui.device
        val subject = dumpShareSubject(dev?.usb?.vendorId ?: 0, dev?.usb?.productId ?: 0)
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
                DeviceConfirmDialog(
                    title = "Reset $name to flat?",
                    body = "$name will hold a flat EQ (no boost or cut). Its current EQ is backed up first, and Undo puts it back.",
                    confirmLabel = "Reset",
                    onConfirm = vm::confirmAsk,
                    onDismiss = vm::dismissAsk,
                )
            }
            DeviceAsk.Restore -> DeviceConfirmDialog(
                title = "Restore backup?",
                body = "Write the last backup of $model back to the slot it came from?",
                confirmLabel = "Restore",
                onConfirm = vm::confirmAsk,
                onDismiss = vm::dismissAsk,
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
            val save = { vm.rename(id, text); renaming = null }
            Dialog(onDismissRequest = { renaming = null }) {
                CompositionLocalProvider(LocalSmInDialog provides true) {
                    SmPane(Modifier.widthIn(max = 400.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                        SmText("Rename slot", size = 16.sp, weight = FontWeight.SemiBold)
                        SmText("Name for ${slot.name} on ${info.model} (kept on this phone only; empty = default):", color = t.tx2, size = d.small, maxLines = 3)
                        SmLabelled("Slot name") {
                            SmField(
                                value = text,
                                onValueChange = { text = it.take(SLOT_NAME_MAX) },
                                modifier = Modifier.fillMaxWidth(),
                                mono = false,
                                align = TextAlign.Start,
                                placeholder = slot.name,
                                label = "Slot name",
                                onEnter = save,
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                            SmButton("Cancel", { renaming = null })
                            SmButton("Save", save, kind = SmButtonKind.Primary)
                        }
                    }
                }
            }
        }
    }

    pendingEditor?.let { (doc, model) ->
        DeviceConfirmDialog(
            title = "Open in the EQ editor?",
            body = editorDropNote(doc.warnings).orEmpty(),
            confirmLabel = "Open anyway",
            onConfirm = { pendingEditor = null; onOpenInEditor(doc, model) },
            onDismiss = { pendingEditor = null },
        )
    }
}

@Composable
private fun DeviceConfirmDialog(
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DevicePicker(ui: DeviceUi, vm: DeviceViewModel) {
    SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            ui.visible.forEach { dev ->
                SmChip(
                    devicePickerLabel(dev.title, !dev.permitted || dev.info.supported),
                    selected = dev.name == ui.selected,
                    onClick = { vm.select(dev) },
                )
            }
        }
    }
}

@Composable
private fun PermissionCard(d: AttachedDevice, vm: DeviceViewModel) {
    InfoCard(d.title) {
        SmText("${d.idText}. SquigMatch needs your permission to talk to this device.", size = LocalSmDensity.current.small, maxLines = 3)
        SmButton("Allow access", { vm.requestPermission(d) }, kind = SmButtonKind.Primary)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UnsupportedCard(d: AttachedDevice, vm: DeviceViewModel) {
    val t = LocalSmTokens.current
    val dn = LocalSmDensity.current
    InfoCard(d.title, pill = "Not supported", pillColour = t.warn, bluetooth = d.isBluetooth) {
        SmText("${d.idText}. Not supported yet.", size = dn.small, maxLines = 2)
        if (d.info.note.isNotBlank()) SmText(d.info.note, color = t.tx2, size = dn.small, maxLines = 4)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SmButton("Copy device report", vm::copyReport, horizontalPadding = 12.dp)
            if (!d.isBluetooth) SmButton("Dump for support", vm::dumpForSupport, horizontalPadding = 12.dp)
        }
    }
}

@Composable
private fun BluetoothMark() {
    Icon(
        Icons.Rounded.Bluetooth, contentDescription = "Bluetooth",
        modifier = Modifier.size(18.dp), tint = LocalSmTokens.current.tx2,
    )
}

@Composable
private fun InfoCard(
    title: String,
    pill: String? = null,
    pillColour: Color = LocalSmTokens.current.ok,
    bluetooth: Boolean = false,
    content: @Composable () -> Unit,
) {
    val t = LocalSmTokens.current
    SmPane(Modifier.fillMaxWidth(), contentPadding = 14.dp, spacing = 10.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (bluetooth) BluetoothMark()
            SmText(title, Modifier.weight(1f), size = 16.sp, weight = FontWeight.SemiBold, maxLines = 2)
            if (pill != null) {
                Row(
                    Modifier.background(t.s2, CircleShape).border(1.dp, t.line2, CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SmLedDot(colour = pillColour)
                    SmText(pill, size = 11.5.sp, weight = FontWeight.Medium)
                }
            }
        }
        content()
    }
}

private fun curveOf(ui: DeviceUi, slot: Int): List<Double> =
    if (slot == ui.activeSlot && ui.read != null) ui.read.curveDb else ui.known[slot]?.curveDb.orEmpty()

private fun eqOf(ui: DeviceUi, slot: Int): Pair<EqDocument, Double>? =
    if (slot == ui.activeSlot && ui.read != null) ui.read.eq to ui.read.pregain else ui.known[slot]?.let { it.eq to it.pregain }

private fun nowIso(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date())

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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceHeader(
    d: AttachedDevice,
    ui: DeviceUi,
    vm: DeviceViewModel,
) {
    val t = LocalSmTokens.current
    val dn = LocalSmDensity.current
    val info = d.info
    val working = ui.working
    var menu by remember { mutableStateOf(false) }
    val statusPill = when {
        !d.isBluetooth -> "Connected"
        ui.read != null -> "Connected"
        else -> "Paired"
    }
    SmPane(Modifier.fillMaxWidth(), contentPadding = 14.dp, spacing = 10.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (d.isBluetooth) BluetoothMark()
            Column(Modifier.weight(1f)) {
                SmText(d.title, size = 17.sp, weight = FontWeight.SemiBold, maxLines = 2)
                SmText("${info.model}, up to ${info.maxBands} bands", color = t.tx2, size = dn.small)
            }
            Row(
                Modifier.background(t.acs, CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SmLedDot()
                SmText(statusPill, color = t.onAcs, size = 11.5.sp, weight = FontWeight.SemiBold)
            }
        }
        if (info.note.isNotBlank()) SmText(info.note, color = t.tx2, size = dn.small, maxLines = 4)
        if (d.btTarget?.needsAudio == true) {
            SmText(
                "While it talks to the device, SquigMatch plays silence to it (it only answers then). Your music isn't interrupted.",
                color = t.tx2, size = dn.small, maxLines = 4,
            )
        }
        if (ui.read == null) {
            SmButton(
                if (d.isBluetooth) "Connect & read EQ" else "Read EQ from device",
                vm::read,
                Modifier.fillMaxWidth(),
                kind = SmButtonKind.Primary,
                enabled = !working,
            )
        }
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (ui.read != null) {
                val on = info.disabledSlot == null || ui.activeSlot != info.disabledSlot
                val canDisable = info.canDisable ?: (info.disabledSlot != null)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SmText("EQ", weight = FontWeight.Medium)
                    SmSwitch(checked = on, onCheckedChange = { vm.setEnabled(it) }, enabled = !working && (canDisable || !on))
                }
            }
            ui.undoTop?.let { undo ->
                SmButton(undoLabel(undo.text), vm::undo, enabled = !working, horizontalPadding = 12.dp)
            }
            SmButton("Restore backup", vm::askRestore, enabled = !working, horizontalPadding = 12.dp)
            Box {
                SmButton(null, { menu = true }, icon = Icons.Rounded.MoreVert, contentDescription = "More diagnostics")
                DropdownMenu(
                    containerColor = t.s3,
                    border = BorderStroke(1.dp, t.line2),
                    expanded = menu, onDismissRequest = { menu = false },
                ) {
                    @Composable fun item(text: String, enabled: Boolean = true, action: () -> Unit) = DropdownMenuItem(
                        text = { SmText(text) }, enabled = enabled, onClick = { menu = false; action() },
                    )
                    item("Read active slot", !working) { vm.read() }
                    item("Read all slots", !working) { vm.readAll() }
                    HorizontalDivider(color = t.line)
                    item("Copy device report") { vm.copyReport() }
                    item("Dump for support", !working && !d.isBluetooth) { vm.dumpForSupport() }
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
    val t = LocalSmTokens.current
    val dn = LocalSmDensity.current
    val working = ui.working
    val target = targetSlot(info, ui.shownSlot, ui.activeSlot)
    val targetName = target?.let { slotLabelOf(info, ui.names, it) }
    var tab by remember { mutableStateOf(0) }
    var presetQuery by remember { mutableStateOf("") }
    SmPane(Modifier.fillMaxWidth(), contentPadding = 14.dp, spacing = 10.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmText("Load EQ to slot", Modifier.weight(1f), size = 16.sp, weight = FontWeight.SemiBold)
            SmText(targetName?.let { "Target: $it" } ?: "Pick a USER slot", color = t.tx2, size = dn.small)
        }
        SmSegmented(
            options = listOf("Current", "Saved (${ui.savedPresets.size})", "Recent (${ui.recentHistory.size})"),
            selected = tab,
            onSelect = {
                tab = it
                if (it != 0) vm.refreshQuickLoad()
            },
            modifier = Modifier.fillMaxWidth(),
        )
        when (tab) {
            0 -> {
                if (sources.isEmpty()) {
                    SmText("Nothing ready yet — run a match, edit an EQ, or pick Saved / Recent above.", color = t.tx2, size = dn.small, maxLines = 3)
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        sources.forEach { s ->
                            SmChip(s.label, selected = s == source, onClick = { onSource(s) })
                        }
                    }
                }
                SmButton(
                    writeButtonLabel(source, targetName),
                    { source?.let(write) },
                    Modifier.fillMaxWidth(),
                    kind = SmButtonKind.Primary,
                    enabled = !working && target != null && source != null,
                )
            }
            1 -> {
                if (ui.savedPresets.size > 4) {
                    SmSearchField(
                        value = presetQuery,
                        onValueChange = { presetQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        hint = "Filter saved presets…",
                        leadingIcon = { Icon(Icons.Rounded.Search, null, Modifier.size(18.dp), tint = t.tx2) },
                        showClear = true,
                    )
                }
                val filtered = if (presetQuery.isBlank()) ui.savedPresets else ui.savedPresets.filter {
                    it.name.contains(presetQuery.trim(), ignoreCase = true) ||
                        it.details.contains(presetQuery.trim(), ignoreCase = true)
                }
                if (filtered.isEmpty()) {
                    SmText(
                        if (ui.savedPresets.isEmpty()) "No saved presets yet — save one in the EQ editor or Presets tab."
                        else "No saved presets match \"$presetQuery\".",
                        color = t.tx2, size = dn.small, maxLines = 3,
                    )
                } else {
                    filtered.take(12).forEach { preset ->
                        QuickLoadRow(
                            title = preset.name,
                            subtitle = bandsSummary(preset.eq.bands.size, preset.eq.preamp),
                            actionLabel = "Write",
                            enabled = !working && target != null,
                            onClick = { vm.writePreset(preset, target) },
                        )
                    }
                }
            }
            else -> {
                if (ui.recentHistory.isEmpty()) {
                    SmText("No recent matches or DAC writes yet.", color = t.tx2, size = dn.small)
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
                        SmButton("Clear history", vm::clearHistory, enabled = !working, horizontalPadding = 12.dp)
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
    val t = LocalSmTokens.current
    val dn = LocalSmDensity.current
    val shape = RoundedCornerShape(dn.radius)
    Row(
        Modifier.fillMaxWidth().background(t.s2, shape).border(1.dp, t.line, shape).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            SmText(title, weight = FontWeight.Medium, maxLines = 1)
            SmText(subtitle, color = t.tx2, size = dn.small, maxLines = 1)
        }
        SmButton(actionLabel, onClick, kind = SmButtonKind.Tonal, enabled = enabled, horizontalPadding = 12.dp)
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
    val t = LocalSmTokens.current
    val dn = LocalSmDensity.current
    val shown = ui.shownSlot ?: ui.activeSlot
    val slot = info.slots.firstOrNull { it.id == shown }
    val eqOff = ui.activeSlot != null && info.disabledSlot != null && ui.activeSlot == info.disabledSlot && shown == ui.activeSlot
    val primary = t.acText
    val muted = t.tx2
    val palette = compareColours(t.dark)
    SmPane(Modifier.fillMaxWidth(), contentPadding = 14.dp, spacing = 8.dp) {
        val title = when {
            eqOff -> "EQ off"
            slot == null -> info.model
            slot.writable -> "Slot ${slotNumber(info.slots, slot.id)} · ${slotLabel(slot, ui.names)}"
            else -> "${slotLabel(slot, ui.names)} · built-in preset"
        }
        SmText(title, size = 16.sp, weight = FontWeight.SemiBold)
        if (eqOff) {
            SmText("Active · EQ bypassed on ${info.model}", color = muted, size = dn.small)
        } else if (slot != null) {
            val isActive = slot.id == ui.activeSlot
            SmText(slotCaption(isActive, ui.readAt, ui.read != null, ui.known[slot.id], nowIso()), color = muted, size = dn.small)
        }
        val legend = if (eqOff) emptyList() else legendEntries(
            shown, ui.activeSlot, ui.compare, { slotLabelOf(info, ui.names, it) }, { curveOf(ui, it).isNotEmpty() },
        )
        val colours = legend.filter { it.kind == LegendKind.COMPARED }.mapIndexed { i, e -> e.slot to palette[i % palette.size] }.toMap()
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
            SmButton("Turn EQ on", { vm.setEnabled(true) }, Modifier.fillMaxWidth(), kind = SmButtonKind.Primary, enabled = !ui.working)
        } else if (unread && slot != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                SmButton("Read slot", { vm.readSlot(slot.id) }, Modifier.weight(1f), kind = SmButtonKind.Tonal, enabled = !ui.working)
                SmButton("Activate", { vm.activate(slot.id) }, Modifier.weight(1f), kind = SmButtonKind.Primary, enabled = !ui.working)
            }
        }
        if (legend.size > 1) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SmButton(
                "Edit in EQ editor",
                { eq?.let { onOpenInEditor(it.first, info.model) } },
                kind = SmButtonKind.Tonal,
                enabled = eq != null && !ui.working,
                horizontalPadding = 12.dp,
            )
            SmButton("Copy EQ", vm::copyEq, enabled = eq != null && !ui.working, horizontalPadding = 12.dp)
            SmButton("Paste EQ", { paste(slot?.id) }, enabled = canWriteSlot, horizontalPadding = 12.dp)
            SmButton("Reset to flat", vm::askReset, enabled = canWriteSlot, horizontalPadding = 12.dp)
        }
        if (eq != null) {
            eq.first.warnings.forEach { SmText(it, color = muted, size = dn.small, maxLines = 3) }
            var showBands by remember(shown) { mutableStateOf(false) }
            SmButton(if (showBands) "Hide bands" else "Show bands", { showBands = !showBands }, horizontalPadding = 12.dp)
            if (showBands) {
                CompactBandList(eq.first.bands.map { BandLine(it.type, it.fc, it.gain, it.q, it.enabled) })
            }
        }
    }
}

@Composable
private fun LegendChip(text: String, colour: Color, dashed: Boolean, onRemove: (() -> Unit)?) {
    val t = LocalSmTokens.current
    Row(
        Modifier.background(t.s2, CircleShape).border(1.dp, t.line2, CircleShape)
            .padding(start = 10.dp, end = if (onRemove == null) 10.dp else 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(width = 14.dp, height = if (dashed) 2.dp else 3.dp).background(colour, RoundedCornerShape(2.dp)))
        Spacer(Modifier.width(6.dp))
        SmText(text, size = 11.5.sp)
        if (onRemove != null) {
            IconButton(onClick = onRemove, modifier = Modifier.size(22.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Stop comparing $text", modifier = Modifier.size(14.dp), tint = t.tx2)
            }
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    val t = LocalSmTokens.current
    val shape = RoundedCornerShape(LocalSmDensity.current.radius)
    Column(modifier.background(t.s2, shape).border(1.dp, t.line, shape).padding(horizontal = 10.dp, vertical = 7.dp)) {
        SmText(value, weight = FontWeight.SemiBold, mono = true)
        SmText(label.uppercase(), color = t.tx2, size = 10.5.sp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SlotCard(
    slot: DeviceSlotDto, info: DeviceInfoDto, ui: DeviceUi, vm: DeviceViewModel, paste: (Int?) -> Unit,
    rename: ((Int) -> Unit)? = null,
) {
    val t = LocalSmTokens.current
    val dn = LocalSmDensity.current
    val isActive = slot.id == ui.activeSlot
    val isShown = slot.id == (ui.shownSlot ?: ui.activeSlot)
    val db = curveOf(ui, slot.id)
    val eq = eqOf(ui, slot.id)
    val working = ui.working
    val number = slotNumber(info.slots, slot.id)
    val outline = if (isShown) Modifier.border(1.5.dp, t.acOutline, RoundedCornerShape(12.dp)) else Modifier
    SmPane(
        modifier = Modifier.fillMaxWidth().then(outline).clip(RoundedCornerShape(12.dp)).clickable { vm.show(slot.id) },
        contentPadding = 12.dp,
        spacing = 8.dp,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (number.isNotEmpty()) {
                Box(Modifier.size(32.dp).background(t.acs, CircleShape), contentAlignment = Alignment.Center) {
                    SmText(number, color = t.onAcs, weight = FontWeight.Bold, mono = true)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SmText(slotLabel(slot, ui.names), Modifier.weight(1f, fill = false), weight = FontWeight.SemiBold)
                    if (slot.writable && rename != null) {
                        IconButton(onClick = { rename(slot.id) }, modifier = Modifier.size(26.dp)) {
                            Icon(
                                Icons.Rounded.Edit, contentDescription = "Rename ${slot.name} (kept on this phone only)",
                                modifier = Modifier.size(16.dp), tint = t.tx2,
                            )
                        }
                    }
                    if (isActive) Chip("ACTIVE", t.ac, t.onAc)
                    if (isShown) Chip("SHOWN", t.acs, t.onAcs)
                }
                SmText(if (eq != null) bandsSummary(eq.first.bands.size, eq.second) else "Not read yet", color = t.tx2, size = dn.small)
            }
            CurveThumbnail(ui.freqs, db, if (isShown) t.acText else t.tx2, Modifier.size(width = 68.dp, height = 30.dp))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SmButton(
                if (slot.id in ui.compare) "Uncompare" else "Compare",
                { vm.toggleCompare(slot.id) },
                enabled = db.isNotEmpty() && !isShown,
                horizontalPadding = 12.dp,
            )
            SmButton("Activate", { vm.activate(slot.id) }, kind = SmButtonKind.Tonal, enabled = !working && !isActive, horizontalPadding = 12.dp)
            if (slot.writable) {
                SmButton("Paste", { paste(slot.id) }, enabled = !working, horizontalPadding = 12.dp)
            }
        }
    }
}

@Composable
private fun Chip(text: String, container: Color, content: Color) {
    Box(Modifier.background(container, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp)) {
        SmText(text, color = content, size = 10.sp, weight = FontWeight.Bold)
    }
}

@Composable
private fun PresetsSection(presets: List<DeviceSlotDto>, info: DeviceInfoDto, ui: DeviceUi, vm: DeviceViewModel, paste: (Int?) -> Unit) {
    val t = LocalSmTokens.current
    val presetSelected = presets.any { it.id == ui.activeSlot || it.id == ui.shownSlot }
    var open by remember(presetSelected) { mutableStateOf(presetSelected) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SmPane(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { open = !open },
            contentPadding = 14.dp,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SmText("Built-in presets (${presets.size})", Modifier.weight(1f), weight = FontWeight.SemiBold)
                SmText(if (open) "Hide" else "Show", color = t.acText, weight = FontWeight.Medium)
            }
        }
        if (open) presets.forEach { SlotCard(it, info, ui, vm, paste) }
    }
}

@Composable
private fun DacCard(ui: DeviceUi, vm: DeviceViewModel) {
    val t = LocalSmTokens.current
    val dn = LocalSmDensity.current
    SmPane(Modifier.fillMaxWidth(), contentPadding = 14.dp, spacing = 10.dp) {
        Column {
            SmText("DAC settings", size = 16.sp, weight = FontWeight.SemiBold)
            SmText("Stored in the device", color = t.tx2, size = dn.small)
        }
        dacRows(ui.dac, ui.dacSpecs).forEach { row ->
            key(row.name) {
                SmDropdown(
                    value = row.choices[row.selected].label,
                    options = row.choices,
                    optionLabel = { it.label },
                    onSelect = { c -> vm.setDac(row.name, c.valueJson) },
                    label = row.label,
                    enabled = !ui.working && row.choices.size > 1,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DumpSheet(text: String, subject: String, onCopy: () -> Unit, onShare: () -> Unit, onDismiss: () -> Unit) {
    val t = LocalSmTokens.current
    val dn = LocalSmDensity.current
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    ModalBottomSheet(
        containerColor = t.s1,
        contentColor = t.tx,
        onDismissRequest = onDismiss, sheetState = sheetState,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SmText(subject, size = 18.sp, weight = FontWeight.SemiBold)
            SmText("Reads only \u2014 nothing is written to the device.", color = t.tx2, size = dn.small)
            Box(
                Modifier.fillMaxWidth().height(300.dp)
                    .background(t.s2, RoundedCornerShape(8.dp))
                    .border(1.dp, t.line, RoundedCornerShape(8.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(10.dp),
            ) {
                SmText(text, mono = true, size = 11.sp, maxLines = Int.MAX_VALUE)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmButton("Copy", onCopy, kind = SmButtonKind.Primary)
                SmButton("Share", onShare, kind = SmButtonKind.Tonal)
                SmButton("Close", onDismiss)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OutcomeSheet(o: DeviceOutcome, onDismiss: () -> Unit) {
    val t = LocalSmTokens.current
    val dn = LocalSmDensity.current
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    ModalBottomSheet(
        containerColor = t.s1,
        contentColor = t.tx,
        onDismissRequest = onDismiss, sheetState = sheetState,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SmText(o.title, size = 20.sp, weight = FontWeight.SemiBold, color = if (o.verified) t.tx else t.bad, maxLines = 2)
            if (o.detail.isNotBlank()) SmText(o.detail, color = t.tx2, size = dn.small, maxLines = 3)
            if (o.verified) {
                SmText("The device reports exactly what was written.", maxLines = 2)
            } else {
                SmText("The device reports something different from what was written:", maxLines = 2)
                o.diffs.forEach { SmText("• $it", size = dn.small, maxLines = 3) }
            }
            o.warnings.forEach { SmText("• $it", color = t.tx2, size = dn.small, maxLines = 3) }
            SmButton("Done", onDismiss, Modifier.fillMaxWidth(), kind = SmButtonKind.Primary)
        }
    }
}
