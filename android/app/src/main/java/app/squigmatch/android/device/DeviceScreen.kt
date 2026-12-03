package app.squigmatch.android.device

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.squigmatch.android.DeviceInfoDto
import app.squigmatch.android.DeviceSlotDto
import app.squigmatch.android.EqDocument
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Device EQ: the USB DACs and dongles that keep a parametric EQ inside them. A header (device, connection, EQ switch,
 * Write), the chart of the shown slot, then one card per slot. Every write shows what the device will really store
 * first, backs up the slot, and is read back; Undo takes back the last action.
 *
 * [fitKind] is kept for the caller's sake (the main page's current kind); both kinds' last fits are in the menu.
 * [editorEq] is the EQ editor's current EQ; [onOpenInEditor] loads an EQ (with a name for the message) into the editor.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun DeviceScreen(
    vm: DeviceViewModel,
    @Suppress("UNUSED_PARAMETER") fitKind: String?,
    editorEq: () -> EqDocument,
    onBack: () -> Unit,
    onOpenInEditor: (EqDocument, String) -> Unit,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val snackbar = remember { SnackbarHostState() }
    var editingDac by remember { mutableStateOf<String?>(null) }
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

    val paste: (Int?) -> Unit = { slot ->
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        if (text.isNullOrBlank()) vm.say("The clipboard is empty.") else vm.writePasted(text, slot)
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
                    IconButton(onClick = vm::refreshAndRead) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Look for devices and read every slot again")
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
            if (ui.visible.isEmpty()) {
                item(key = "none") {
                    Text(
                        when {
                            !ui.scanned -> "Looking for devices…"
                            ui.devices.isNotEmpty() ->
                                "No DAC or dongle found. ${ui.devices.size} other USB device(s) are hidden; turn on \"Show all USB devices\" to list them."
                            else -> "No USB device found. Plug in a USB DAC or dongle (an OTG adapter may be needed) and it will appear here."
                        },
                        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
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
                    else -> supportedItems(d, ui, vm, editorEq, onOpenInEditor, paste) { editingDac = it }
                }
            }
            item(key = "showall") {
                Row(
                    Modifier.fillMaxWidth().clickable { vm.setShowAll(!ui.showAll) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = ui.showAll, onCheckedChange = vm::setShowAll)
                    Text("Show all USB devices", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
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
                val name = info?.slots?.firstOrNull { it.id == a.slot }?.name ?: "this slot"
                AlertDialog(
                    onDismissRequest = vm::dismissAsk,
                    title = { Text("Reset $name to flat?") },
                    text = { Text("$name will hold a flat EQ (no boost or cut). Its current EQ is backed up first, and Undo puts it back.") },
                    confirmButton = { TextButton(onClick = vm::confirmAsk) { Text("Reset") } },
                    dismissButton = { TextButton(onClick = vm::dismissAsk) { Text("Cancel") } },
                )
            }
            DeviceAsk.Restore -> AlertDialog(
                onDismissRequest = vm::dismissAsk,
                title = { Text("Restore backup?") },
                text = { Text("Write the last backup of $model back to the slot it came from?") },
                confirmButton = { TextButton(onClick = vm::confirmAsk) { Text("Restore") } },
                dismissButton = { TextButton(onClick = vm::dismissAsk) { Text("Cancel") } },
            )
        }
    }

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

@Composable
private fun DevicePicker(ui: DeviceUi, vm: DeviceViewModel) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ui.visible.forEach { d ->
            FilterChip(selected = d.name == ui.selected, onClick = { vm.select(d) }, label = { Text(d.title) })
        }
    }
}

@Composable
private fun PermissionCard(d: AttachedDevice, vm: DeviceViewModel) {
    InfoCard(d.title) {
        Text("%04X:%04X. SquigMatch needs your permission to talk to this device.".format(d.usb.vendorId, d.usb.productId), style = MaterialTheme.typography.bodyMedium)
        FilledTonalButton(onClick = { vm.requestPermission(d) }) { Text("Allow access") }
    }
}

@Composable
private fun UnsupportedCard(d: AttachedDevice, vm: DeviceViewModel) {
    InfoCard(d.title) {
        Text("%04X:%04X. Not supported yet.".format(d.usb.vendorId, d.usb.productId), style = MaterialTheme.typography.bodyMedium)
        if (d.info.note.isNotBlank()) {
            Text(d.info.note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedButton(onClick = vm::copyReport) { Text("Copy device report") }
    }
}

@Composable
private fun InfoCard(title: String, content: @Composable () -> Unit) {
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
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
    editorEq: () -> EqDocument,
    onOpenInEditor: (EqDocument, String) -> Unit,
    paste: (Int?) -> Unit,
    editDac: (String) -> Unit,
) {
    val info = d.info
    item(key = "header") { DeviceHeader(d, ui, vm, editorEq, onOpenInEditor, paste) }
    item(key = "chart") { ChartCard(info, ui, vm, onOpenInEditor) }

    val users = info.slots.filter { it.writable }
    val presets = info.slots.filter { !it.writable }
    items(users.size, key = { "slot${users[it].id}" }) { i -> SlotCard(users[i], info, ui, vm, paste) }
    if (presets.isNotEmpty()) {
        item(key = "presets") { PresetsSection(presets, info, ui, vm, paste) }
    }
    if (ui.dac.isNotEmpty()) {
        item(key = "dac") { DacCard(ui, vm, editDac) }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun DeviceHeader(
    d: AttachedDevice,
    ui: DeviceUi,
    vm: DeviceViewModel,
    editorEq: () -> EqDocument,
    onOpenInEditor: (EqDocument, String) -> Unit,
    paste: (Int?) -> Unit,
) {
    val info = d.info
    val working = ui.working
    val target = targetSlot(info, ui.shownSlot, ui.activeSlot)
    val targetName = info.slots.firstOrNull { it.id == target }?.name
    var menu by remember { mutableStateOf(false) }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(d.title, style = MaterialTheme.typography.titleLarge)
                    Text(
                        "${info.model}, up to ${info.maxBands} bands",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text(
                        "● Connected", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
            if (info.note.isNotBlank()) {
                Text(info.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (ui.read != null) {
                    val on = info.disabledSlot == null || ui.activeSlot != info.disabledSlot
                    Text("EQ", style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.width(8.dp))
                    Switch(checked = on, onCheckedChange = { vm.setEnabled(it) }, enabled = !working)
                }
                Spacer(Modifier.weight(1f))
                val undo = ui.undoTop
                if (undo != null) {
                    TextButton(onClick = vm::undo, enabled = !working) { Text("Undo") }
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = "More") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        val canWrite = !working && target != null
                        val shown = ui.shownSlot ?: ui.activeSlot
                        val eq = shown?.let { eqOf(ui, it)?.first }
                        @Composable fun item(text: String, enabled: Boolean = true, action: () -> Unit) = DropdownMenuItem(
                            text = { Text(text) }, enabled = enabled, onClick = { menu = false; action() },
                        )
                        item("Write last IEM fit", canWrite) { vm.writeFit("iem") }
                        item("Write last headphone fit", canWrite) { vm.writeFit("headphone") }
                        item("Copy EQ", eq != null) { vm.copyEq() }
                        item("Paste EQ", canWrite) { paste(null) }
                        item("Open in EQ editor", eq != null) { eq?.let { onOpenInEditor(it, info.model) } }
                        HorizontalDivider()
                        item("Read all slots again", !working) { vm.readAll() }
                        item("Restore backup", !working) { vm.askRestore() }
                        item("Reset slot to flat", canWrite) { vm.askReset() }
                        item("Copy device report") { vm.copyReport() }
                    }
                }
            }
            Button(
                onClick = { vm.writeEditor(editorEq()) },
                enabled = !working && target != null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (targetName != null) "Write to $targetName" else "No slot can be written")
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
) {
    val shown = ui.shownSlot ?: ui.activeSlot
    val slot = info.slots.firstOrNull { it.id == shown }
    val primary = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val title = when {
                slot == null -> info.model
                slot.writable -> "Slot ${slotNumber(info.slots, slot.id)} · ${slot.name}"
                else -> "${slot.name} · built-in preset"
            }
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (slot != null) {
                val isActive = slot.id == ui.activeSlot
                Text(
                    slotCaption(isActive, ui.readAt, ui.read != null, ui.known[slot.id], nowIso()),
                    style = MaterialTheme.typography.bodySmall, color = muted,
                )
            }
            val lines = buildList {
                // Compared slots first (thin), the shown one on top, the active one dashed when another is shown.
                var i = 0
                ui.compare.filter { it != shown }.sorted().forEach { s ->
                    val db = curveOf(ui, s)
                    if (db.isNotEmpty()) {
                        add(CurveLine(db, CompareColours[i % CompareColours.size], width = 1.8.dp, label = info.slots.firstOrNull { it.id == s }?.name.orEmpty()))
                        i++
                    }
                }
                val active = ui.activeSlot
                if (active != null && active != shown && curveOf(ui, active).isNotEmpty()) {
                    add(CurveLine(curveOf(ui, active), muted, dashed = true, width = 2.dp, label = "Active"))
                }
                if (shown != null) add(CurveLine(curveOf(ui, shown), primary, label = slot?.name.orEmpty()))
            }
            DeviceChart(
                freqs = ui.freqs, lines = lines, height = 190.dp,
                empty = when {
                    ui.busy != null && ui.read == null -> "Reading…"
                    ui.read == null && ui.known.isEmpty() -> "Press Read to see the EQ stored on the device."
                    else -> "Not read yet. Activate this slot to read it."
                },
            )
            if (lines.size > 1) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    lines.reversed().forEach { l ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(width = 14.dp, height = 3.dp).background(l.color, MaterialTheme.shapes.extraSmall))
                            Spacer(Modifier.width(5.dp))
                            Text(l.label + if (l.dashed) " (dashed)" else "", style = MaterialTheme.typography.labelSmall, color = muted)
                        }
                    }
                }
            }
            val eq = shown?.let { eqOf(ui, it) }
            if (eq != null) {
                Text(bandsSummary(eq.first.bands.size, eq.second), style = MaterialTheme.typography.bodyMedium)
                if (shown == ui.activeSlot) {
                    eq.first.warnings.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
                }
                var showBands by remember(shown) { mutableStateOf(false) }
                TextButton(onClick = { showBands = !showBands }) { Text(if (showBands) "Hide bands" else "Show bands") }
                if (showBands) {
                    CompactBandList(eq.first.bands.map { BandLine(it.type, it.fc, it.gain, it.q, it.enabled) })
                }
            }
        }
    }
}

@Composable
private fun SlotCard(slot: DeviceSlotDto, info: DeviceInfoDto, ui: DeviceUi, vm: DeviceViewModel, paste: (Int?) -> Unit) {
    val isActive = slot.id == ui.activeSlot
    val isShown = slot.id == (ui.shownSlot ?: ui.activeSlot)
    val db = curveOf(ui, slot.id)
    val eq = eqOf(ui, slot.id)
    val working = ui.working
    val number = slotNumber(info.slots, slot.id)
    Surface(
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
                        Text(slot.name, style = MaterialTheme.typography.titleMedium)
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
    var open by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth().clickable { open = !open },
        ) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Built-in presets (${presets.size})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(if (open) "Hide" else "Show", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
        if (open) presets.forEach { SlotCard(it, info, ui, vm, paste) }
    }
}

@Composable
private fun DacCard(ui: DeviceUi, vm: DeviceViewModel, editDac: (String) -> Unit) {
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("DAC settings", style = MaterialTheme.typography.titleMedium)
            ui.dac.forEach { (name, value) ->
                val flag = (value as? JsonPrimitive)?.booleanOrNull
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    if (flag != null) {
                        Switch(checked = flag, onCheckedChange = { vm.setDac(name, it.toString()) }, enabled = !ui.working)
                    } else {
                        TextButton(onClick = { editDac(name) }, enabled = !ui.working) {
                            Text((value as? JsonPrimitive)?.content ?: value.toString())
                        }
                    }
                }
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
