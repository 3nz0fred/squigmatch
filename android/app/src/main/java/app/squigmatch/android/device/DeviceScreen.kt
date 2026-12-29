package app.squigmatch.android.device

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.squigmatch.android.ui.sameDevice
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.EqHistoryEntryDto
import app.squigmatch.shared.PresetDto
import app.squigmatch.shared.device.ui.DeviceRestoreDialog
import app.squigmatch.shared.device.ui.PhoneDeviceActions
import app.squigmatch.shared.device.ui.PhoneDeviceScreen
import app.squigmatch.shared.device.ui.PhoneWaiting
import app.squigmatch.shared.match.WriteSource
import app.squigmatch.shared.match.availableSources
import app.squigmatch.shared.ui.components.LocalSmInDialog
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmField
import app.squigmatch.shared.ui.components.SmLabelled
import app.squigmatch.shared.ui.components.SmPane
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
@Composable
fun DeviceScreen(
    vm: DeviceViewModel,
    fitKinds: Set<String>,
    editorHasBands: Boolean,
    editorIsFlat: Boolean,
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
    val context = LocalContext.current
    val d = LocalSmDensity.current
    var renaming by remember { mutableStateOf<Int?>(null) }
    var pendingEditor by remember { mutableStateOf<Pair<EqDocument, String>?>(null) }
    val btPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) vm.say("SquigMatch needs the Nearby devices permission to list Bluetooth devices.")
        vm.setBluetooth(granted)
    }
    val clipboardHasText = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
        .primaryClipDescription?.hasMimeType("text/*") == true
    val sources = availableSources(editorHasBands, fitKinds, clipboardHasText)
    val source = sourceToOffer(writeSource, sources, editorIsFlat)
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

    val toggleBluetooth: (Boolean) -> Unit = { on ->
        if (on && vm.bluetoothNeedsPermission()) btPermission.launch(Manifest.permission.BLUETOOTH_CONNECT) else vm.setBluetooth(on)
    }
    val actions = object : PhoneDeviceActions {
        override fun refresh() = vm.refreshAndRead()
        override fun setShowAll(on: Boolean) = vm.setShowAll(on)
        override fun setBluetooth(on: Boolean) = toggleBluetooth(on)
        override fun select(name: String) { ui.visible.firstOrNull { it.name == name }?.let { vm.select(it) } }
        override fun requestPermission(name: String) { ui.visible.firstOrNull { it.name == name }?.let { vm.requestPermission(it) } }
        override fun copyReport() = vm.copyReport()
        override fun dumpForSupport() = vm.dumpForSupport()
        override fun read() = vm.read()
        override fun readAll() = vm.readAll()
        override fun readSlot(slot: Int) = vm.readSlot(slot)
        override fun setEnabled(on: Boolean) = vm.setEnabled(on)
        override fun undo() = vm.undo()
        override fun restore() = vm.askRestore()
        override fun show(slot: Int) = vm.show(slot)
        override fun activate(slot: Int) = vm.activate(slot)
        override fun toggleCompare(slot: Int) = vm.toggleCompare(slot)
        override fun rename(slot: Int) { renaming = slot }
        override fun paste(slot: Int?) = paste.invoke(slot)
        override fun reset() = vm.askReset()
        override fun copyEq() = vm.copyEq()
        override fun openInEditor(eq: EqDocument, model: String) = openInEditor.invoke(eq, model)
        override fun write(source: WriteSource) = startWrite(source)
        override fun setSource(source: WriteSource) = onWriteSource(source)
        override fun writePreset(preset: PresetDto, slot: Int?) = vm.writePreset(preset, slot)
        override fun writeHistory(entry: EqHistoryEntryDto, slot: Int?) = vm.writeHistory(entry, slot)
        override fun refreshQuickLoad() = vm.refreshQuickLoad()
        override fun clearHistory() = vm.clearHistory()
        override fun setDac(name: String, valueJson: String) = vm.setDac(name, valueJson)
        override fun retryError() = vm.retryLastError()
        override fun dismissError() = vm.dismissErrorBanner()
        override fun cancelWaiting() = onAutoWriteHandled()
    }
    val waiting = if (autoWrite != null && missing != null) PhoneWaiting("Ready to send the ${autoWrite.phrase}", missing) else null

    CompositionLocalProvider(LocalContentColor provides t.tx) {
        PhoneDeviceScreen(
            ui.toPhoneUi(sources, source, waiting, nowIso()), actions,
            barModifier = Modifier.statusBarsPadding(),
        )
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
            is DeviceAsk.Restore -> DeviceRestoreDialog(
                a.choice, remember(a.choice.backups) { SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date()) },
                onSelect = vm::selectBackup, onConfirm = vm::confirmAsk, onDismiss = vm::dismissAsk,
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

private fun nowIso(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date())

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

/** What a write or restore did. App draws it, over whichever tab is open. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun OutcomeSheet(o: DeviceOutcome, onDismiss: () -> Unit) {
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
