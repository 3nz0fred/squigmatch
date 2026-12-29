package app.squigmatch.shared.device.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SettingsBackupRestore
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.DeviceInfoDto
import app.squigmatch.shared.DeviceSlotDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.EqHistoryEntryDto
import app.squigmatch.shared.HwReadDto
import app.squigmatch.shared.PresetDto
import app.squigmatch.shared.device.DacSpecDto
import app.squigmatch.shared.device.KnownSlotDto
import app.squigmatch.shared.device.LegendKind
import app.squigmatch.shared.device.bandsSummary
import app.squigmatch.shared.device.dacRows
import app.squigmatch.shared.device.devicePickerLabel
import app.squigmatch.shared.device.legendEntries
import app.squigmatch.shared.device.slotCaption
import app.squigmatch.shared.device.slotLabel
import app.squigmatch.shared.device.slotLabelOf
import app.squigmatch.shared.device.slotNumber
import app.squigmatch.shared.device.stampText
import app.squigmatch.shared.device.statTiles
import app.squigmatch.shared.device.targetSlot
import app.squigmatch.shared.device.undoLabel
import app.squigmatch.shared.match.WriteSource
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmChip
import app.squigmatch.shared.ui.components.SmFloatingBar
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmPhoneBar
import app.squigmatch.shared.ui.components.SmSearchField
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmSwitch
import app.squigmatch.shared.ui.components.SmSwitchRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import kotlinx.serialization.json.JsonObject

// The phone's Device EQ screen (Reference design 2, phone.html screenDevice). Stateless: the Android app maps its own view
// model onto [PhoneDeviceUi] and [PhoneDeviceActions], so the layout and every enable rule can be tested on the desktop JVM.

/** One listed device. [title] is what it is called, [connected] is Bluetooth's (false: paired but off). */
data class PhoneDevice(
    val name: String,
    val title: String,
    val idText: String,
    val permitted: Boolean,
    val info: DeviceInfoDto,
    val bluetooth: Boolean = false,
    val connected: Boolean? = null,
    /** Silence is played to it while SquigMatch talks to it. */
    val needsAudio: Boolean = false,
)

/** A write handed over from another screen that cannot start yet, and why. */
data class PhoneWaiting(val title: String, val reason: String)

data class PhoneDeviceUi(
    val scanned: Boolean = false,
    val showAll: Boolean = false,
    val bluetooth: Boolean = false,
    /** The listed devices (hidden ones are not here). */
    val devices: List<PhoneDevice> = emptyList(),
    /** Every USB device found, listed or not. */
    val hiddenCount: Int = 0,
    val selected: String? = null,
    val busy: String? = null,
    val planning: String? = null,
    val errorBanner: String? = null,
    val canRetryError: Boolean = false,
    val waiting: PhoneWaiting? = null,
    val read: HwReadDto? = null,
    val readAt: String? = null,
    val activeSlot: Int? = null,
    val shownSlot: Int? = null,
    val compare: Set<Int> = emptySet(),
    val known: Map<Int, KnownSlotDto> = emptyMap(),
    val names: Map<Int, String> = emptyMap(),
    val freqs: List<Double> = emptyList(),
    val dac: JsonObject = JsonObject(emptyMap()),
    val dacSpecs: Map<String, DacSpecDto> = emptyMap(),
    /** What the newest undo entry of this device undoes; null: nothing to undo. */
    val undoText: String? = null,
    val savedPresets: List<PresetDto> = emptyList(),
    val recentHistory: List<EqHistoryEntryDto> = emptyList(),
    /** What can be written now, and the one the write button uses. */
    val sources: List<WriteSource> = emptyList(),
    val source: WriteSource? = null,
    val nowIso: String = "",
) {
    val device: PhoneDevice? get() = devices.firstOrNull { it.name == selected }
    val working: Boolean get() = busy != null || planning != null
    fun curveOf(slot: Int): List<Double> =
        if (slot == activeSlot && read != null) read.curveDb else known[slot]?.curveDb.orEmpty()
    fun eqOf(slot: Int): Pair<EqDocument, Double>? =
        if (slot == activeSlot && read != null) read.eq to read.pregain else known[slot]?.let { it.eq to it.pregain }
}

interface PhoneDeviceActions {
    fun refresh()
    fun setShowAll(on: Boolean)
    fun setBluetooth(on: Boolean)
    fun select(name: String)
    fun requestPermission(name: String)
    fun copyReport()
    fun dumpForSupport()
    fun read()
    fun readAll()
    fun readSlot(slot: Int)
    fun setEnabled(on: Boolean)
    fun undo()
    fun restore()
    fun show(slot: Int)
    fun activate(slot: Int)
    fun toggleCompare(slot: Int)
    fun rename(slot: Int)
    fun paste(slot: Int?)
    fun reset()
    fun copyEq()
    fun openInEditor(eq: EqDocument, model: String)
    fun write(source: WriteSource)
    fun setSource(source: WriteSource)
    fun writePreset(preset: PresetDto, slot: Int?)
    fun writeHistory(entry: EqHistoryEntryDto, slot: Int?)
    fun refreshQuickLoad()
    fun clearHistory()
    fun setDac(name: String, valueJson: String)
    fun retryError()
    fun dismissError()
    fun cancelWaiting()
}

/** Why the write button can't run, or null when it can. */
internal fun writeBlock(ui: PhoneDeviceUi): String? {
    val d = ui.device
    return when {
        d == null -> if (!ui.scanned) "Looking for your device…"
        else if (ui.devices.isNotEmpty()) "Choose a device above."
        else "Plug in a USB DAC or dongle, or pair a Bluetooth one."
        !d.permitted -> "Allow access to ${d.title} above."
        !d.info.supported -> "${d.title} isn't supported yet."
        targetSlot(d.info, ui.shownSlot, ui.activeSlot) == null -> "This device has no slot that can be written."
        ui.source == null -> "Nothing ready yet: run a match, edit an EQ, or pick Saved or Recent."
        ui.working -> "Wait for the device to finish…"
        else -> null
    }
}

@Composable
fun PhoneDeviceScreen(ui: PhoneDeviceUi, actions: PhoneDeviceActions, modifier: Modifier = Modifier, barModifier: Modifier = Modifier) {
    val dev = ui.device
    val supported = dev != null && dev.permitted && dev.info.supported
    Column(modifier.fillMaxSize().imePadding()) {
        SmPhoneBar(
            title = "Device EQ",
            modifier = barModifier,
            actions = {
                SmButton(null, actions::refresh, icon = Icons.Rounded.Refresh, contentDescription = "Look for devices and read every slot again")
                if (supported) DiagnosticsMenu(ui, dev!!, actions)
            },
        )
        // Keyed items: the list stays on the item the user is looking at while a message comes or goes above it,
        // so the control under the finger does not move. At the very top it shows the new message instead.
        val list = rememberLazyListState()
        remember(ui.waiting != null, ui.working, ui.errorBanner != null) {
            Snapshot.withoutReadObservation {
                if (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0) list.requestScrollToItem(0)
            }
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            state = list,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            messages(ui, actions)
            item("device") { if (ui.devices.isEmpty()) NoDevice(ui, actions) else DeviceCard(ui, actions) }
            if (supported) {
                val info = dev!!.info
                item("slots") { SlotChips(ui, info, actions) }
                item("graph") { GraphCard(ui, info, actions) }
                item("slotActions") { SlotCard(ui, info, actions) }
                item("quickLoad") { QuickLoadCard(ui, info, actions) }
                item("bands") { BandsCard(ui) }
                if (ui.dac.isNotEmpty()) item("dac") { DacCard(ui, actions) }
            }
            item("diagnostics") { DiagnosticsCard(ui, actions) }
        }
        WriteBar(ui, actions)
    }
}

// ---------------------------------------------------------------------------------------------- top

@Composable
private fun DiagnosticsMenu(ui: PhoneDeviceUi, dev: PhoneDevice, actions: PhoneDeviceActions) {
    val t = LocalSmTokens.current
    var menu by remember { mutableStateOf(false) }
    Box {
        SmButton(null, { menu = true }, icon = Icons.Rounded.MoreVert, contentDescription = "More diagnostics")
        DropdownMenu(containerColor = t.s3, border = BorderStroke(1.dp, t.line2), expanded = menu, onDismissRequest = { menu = false }) {
            @Composable fun item(text: String, enabled: Boolean = true, action: () -> Unit) = DropdownMenuItem(
                text = { SmText(text) }, enabled = enabled, onClick = { menu = false; action() },
            )
            item("Read active slot", !ui.working, actions::read)
            item("Read all slots", !ui.working, actions::readAll)
            HorizontalDivider(color = t.line)
            item("Copy device report", action = actions::copyReport)
            item("Dump for support", !ui.working && !dev.bluetooth, actions::dumpForSupport)
        }
    }
}

private fun LazyListScope.messages(ui: PhoneDeviceUi, actions: PhoneDeviceActions) {
    ui.waiting?.let { w -> item("waiting") {
        val t = LocalSmTokens.current
        val d = LocalSmDensity.current
        SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 6.dp) {
            SmText(w.title, weight = FontWeight.SemiBold, maxLines = 3)
            SmText(w.reason, color = t.tx2, size = d.small, maxLines = 6)
            SmButton("Cancel", actions::cancelWaiting)
        }
    } }
    (ui.busy ?: ui.planning)?.let { progress -> item("progress") {
        val t = LocalSmTokens.current
        val d = LocalSmDensity.current
        SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp), color = t.acText, strokeWidth = 2.dp)
                SmText(progress, size = d.small, maxLines = 4)
            }
        }
    } }
    ui.errorBanner?.let { banner -> item("error") {
        val t = LocalSmTokens.current
        val d = LocalSmDensity.current
        val shape = RoundedCornerShape(12.dp)
        Column(
            Modifier.fillMaxWidth().background(t.badBg, shape).border(1.dp, t.bad.copy(alpha = 0.5f), shape).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SmText(banner, size = d.small, maxLines = 12)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (ui.canRetryError) SmButton("Retry", actions::retryError, enabled = !ui.working, kind = SmButtonKind.Tonal)
                SmButton("Dismiss", actions::dismissError)
            }
        }
    } }
}

@Composable
private fun NoDevice(ui: PhoneDeviceUi, actions: PhoneDeviceActions) {
    val t = LocalSmTokens.current
    SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 10.dp) {
        SmText(
            when {
                !ui.scanned -> "Looking for devices…"
                ui.hiddenCount > 0 ->
                    "No DAC or dongle found. ${ui.hiddenCount} other USB device(s) are hidden; turn on \"Show all USB devices\" to list them."
                else -> "No device found. Plug in a USB DAC or dongle (an OTG adapter may be needed) and it will appear here." +
                    if (ui.bluetooth) " Paired FiiO Bluetooth devices are listed too." else ""
            },
            color = t.tx2, maxLines = 12,
        )
        if (ui.scanned && !ui.showAll) {
            SmButton(
                "Show all USB devices" + if (ui.hiddenCount > 0) " (${ui.hiddenCount})" else "",
                { actions.setShowAll(true) }, kind = SmButtonKind.Tonal, enabled = ui.busy == null,
            )
        }
    }
}

/** Name, how it is connected, the EQ switch, the switcher; and whatever stands between the user and the device. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceCard(ui: PhoneDeviceUi, actions: PhoneDeviceActions) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val dev = ui.device
    SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 8.dp) {
        if (dev == null) SmText("Choose a device", size = 17.sp, weight = FontWeight.SemiBold)
        else {
            val info = dev.info
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(44.dp).background(t.acs, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
                    Icon(
                        if (dev.bluetooth) Icons.Rounded.Bluetooth else Icons.Rounded.Usb,
                        contentDescription = if (dev.bluetooth) "Bluetooth" else "USB",
                        tint = t.onAcs, modifier = Modifier.size(24.dp),
                    )
                }
                Column(Modifier.weight(1f)) {
                    SmText(dev.title, size = 17.sp, weight = FontWeight.SemiBold, maxLines = 4)
                    val line = when {
                        !dev.permitted -> "Needs your permission"
                        !info.supported -> "Not supported"
                        else -> listOfNotNull(
                            info.model.takeIf { it.isNotBlank() },
                            if (dev.bluetooth) "Bluetooth" else "USB",
                            if (!dev.bluetooth || ui.read != null) "connected" else "paired",
                            "up to ${info.maxBands} bands",
                            gainRangeText(info),
                        ).joinToString(" · ")
                    }
                    SmText(line, color = if (dev.permitted && !info.supported) t.warn else t.tx2, size = d.small, maxLines = 5)
                }
                if (dev.permitted && info.supported && ui.read != null) {
                    val on = info.disabledSlot == null || ui.activeSlot != info.disabledSlot
                    val canDisable = info.canDisable ?: (info.disabledSlot != null)
                    SmSwitch(
                        checked = on, onCheckedChange = actions::setEnabled, enabled = !ui.working && (canDisable || !on),
                        contentDescription = "Turn the device's EQ on or off",
                    )
                }
            }
        }
        if (ui.devices.size > 1) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ui.devices.forEach { item ->
                    val supportedItem = !item.permitted || item.info.supported
                    val state = listOfNotNull("(not supported)".takeIf { !supportedItem }, "· off".takeIf { item.connected == false })
                        .joinToString(" ").takeIf { it.isNotEmpty() }
                    val spoken = devicePickerLabel(item.title, supportedItem) + if (item.connected == false) " · off" else ""
                    SmChip(
                        item.title,
                        Modifier.semantics { contentDescription = spoken },
                        suffix = state,
                        icon = if (item.bluetooth) Icons.Rounded.Bluetooth else Icons.Rounded.Usb,
                        selected = item.name == ui.selected,
                        enabled = ui.busy == null,
                        onClick = { actions.select(item.name) },
                    )
                }
            }
        }
        if (dev == null) return@SmPane
        when {
            !dev.permitted -> {
                SmText("${dev.idText}. SquigMatch needs your permission to talk to this device.", size = d.small, maxLines = 5)
                SmButton("Allow access", { actions.requestPermission(dev.name) }, Modifier.fillMaxWidth(), kind = SmButtonKind.Primary)
            }
            !dev.info.supported -> {
                SmText("${dev.idText}. Not supported yet.", size = d.small, maxLines = 4)
                if (dev.info.note.isNotBlank()) SmText(dev.info.note, color = t.tx2, size = d.small, maxLines = 12)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmButton("Copy device report", actions::copyReport)
                    if (!dev.bluetooth) SmButton("Dump for support", actions::dumpForSupport)
                }
            }
            else -> {
                if (dev.info.note.isNotBlank()) SmText(dev.info.note, color = t.tx2, size = d.small, maxLines = 12)
                if (dev.needsAudio) {
                    SmText(
                        "While it talks to the device, SquigMatch plays silence to it (it only answers then). Your music isn't interrupted.",
                        color = t.tx2, size = d.small, maxLines = 8,
                    )
                }
                if (ui.read == null) {
                    SmButton(
                        if (dev.bluetooth) "Connect & read EQ" else "Read EQ from device",
                        actions::read, Modifier.fillMaxWidth(), kind = SmButtonKind.Primary, enabled = !ui.working,
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------- slots

/** Every slot in one row, the writable ones first; built-in presets carry a lock. */
@Composable
private fun SlotChips(ui: PhoneDeviceUi, info: DeviceInfoDto, actions: PhoneDeviceActions) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val shown = ui.shownSlot ?: ui.activeSlot
    val ordered = info.slots.filter { it.writable } + info.slots.filter { !it.writable }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ordered.forEach { slot ->
            val on = slot.id == shown
            val name = slotLabel(slot, ui.names)
            val fg = if (on) t.onAc else t.tx
            val shape = RoundedCornerShape(24.dp)
            Row(
                Modifier.heightIn(min = d.target).widthIn(min = d.target, max = 280.dp).clip(shape)
                    .background(if (on) t.ac else t.s2).border(1.dp, if (on) Color.Transparent else t.line2, shape)
                    .selectable(on, role = Role.Tab) { actions.show(slot.id) }
                    .semantics {
                        contentDescription = "Slot $name" + (if (slot.writable) "" else ", built in") +
                            (if (slot.id == ui.activeSlot) ", playing" else "") + (if (slot.id in ui.compare) ", compared" else "")
                    }
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            ) {
                if (!slot.writable) Icon(Icons.Rounded.Lock, null, Modifier.size(15.dp), tint = fg)
                if (slot.id in ui.compare) Icon(Icons.Rounded.Visibility, null, Modifier.size(15.dp), tint = fg)
                SmText(name, Modifier.weight(1f, fill = false), color = fg, weight = FontWeight.SemiBold, maxLines = 3)
                if (slot.id == ui.activeSlot) SmText("PLAYING", color = fg, size = 10.sp, weight = FontWeight.Bold)
            }
        }
    }
}

private fun eqOff(ui: PhoneDeviceUi, info: DeviceInfoDto): Boolean {
    val shown = ui.shownSlot ?: ui.activeSlot
    return ui.activeSlot != null && info.disabledSlot != null && ui.activeSlot == info.disabledSlot && shown == ui.activeSlot
}

/** The shown slot's EQ and pre-gain; null while the EQ is off or the slot hasn't been read. */
private fun shownEq(ui: PhoneDeviceUi, info: DeviceInfoDto): Pair<EqDocument, Double>? =
    if (eqOff(ui, info)) null else (ui.shownSlot ?: ui.activeSlot)?.let { ui.eqOf(it) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GraphCard(ui: PhoneDeviceUi, info: DeviceInfoDto, actions: PhoneDeviceActions) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val shown = ui.shownSlot ?: ui.activeSlot
    val slot = info.slots.firstOrNull { it.id == shown }
    val off = eqOff(ui, info)
    val palette = comparePalette(t.dark)
    SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 8.dp) {
        val title = when {
            off -> "EQ off"
            slot == null -> info.model
            slot.writable -> "Slot ${slotNumber(info.slots, slot.id)} · ${slotLabel(slot, ui.names)}"
            else -> "${slotLabel(slot, ui.names)} · built-in preset"
        }
        SmText(title, size = 16.sp, weight = FontWeight.SemiBold, maxLines = 4)
        if (off) {
            SmText("Active · EQ bypassed on ${info.model}", color = t.tx2, size = d.small, maxLines = 3)
        } else if (slot != null) {
            val isActive = slot.id == ui.activeSlot
            val known = ui.known[slot.id]
            val caption = if (known == null && !(isActive && ui.read != null)) "Not read yet — activate it to read it"
            else slotCaption(isActive, ui.readAt, ui.read != null, known, ui.nowIso)
            SmText(caption, color = t.tx2, size = d.small, maxLines = 3)
        }
        val legend = if (off) emptyList() else legendEntries(
            shown, ui.activeSlot, ui.compare, { slotLabelOf(info, ui.names, it) }, { ui.curveOf(it).isNotEmpty() },
        )
        val colours = legend.filter { it.kind == LegendKind.COMPARED }.mapIndexed { i, e -> e.slot to palette[i % palette.size] }.toMap()
        fun colourOf(kind: LegendKind, id: Int) = when (kind) {
            LegendKind.SHOWN -> t.acText
            LegendKind.ACTIVE -> t.tx2
            LegendKind.COMPARED -> colours.getValue(id)
        }
        if (legend.size > 1) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                legend.forEach { e ->
                    DeviceLegendChip(
                        e, colourOf(e.kind, e.slot), if (e.kind == LegendKind.COMPARED) ({ actions.toggleCompare(e.slot) }) else null,
                        minTouch = d.target,
                    )
                }
            }
        }
        val lines = legend.reversed().map { e ->
            DeviceCurveLine(
                ui.curveOf(e.slot), colourOf(e.kind, e.slot), dashed = e.kind == LegendKind.ACTIVE,
                width = if (e.kind == LegendKind.SHOWN) 2.6.dp else 1.9.dp, label = e.label,
            )
        }
        val unread = !off && shown != null && ui.curveOf(shown).isEmpty()
        SharedDeviceChart(
            freqs = ui.freqs, lines = lines, height = 190.dp,
            empty = when {
                off -> "EQ is currently turned off on this device."
                ui.busy != null && ui.read == null -> "Reading…"
                ui.read == null && ui.known.isEmpty() -> "Press Read to see the EQ stored on the device."
                else -> "This slot hasn't been read yet."
            },
        )
        if (off) {
            SmButton("Turn EQ on", { actions.setEnabled(true) }, Modifier.fillMaxWidth(), kind = SmButtonKind.Primary, enabled = !ui.working)
        } else if (unread && slot != null) {
            SmText("Not read: use Read slot or Make active below.", color = t.tx2, size = d.small, maxLines = 3)
        }
        val eq = shownEq(ui, info)
        val tiles = statTiles(
            eq?.let { it.first.bands.size to it.second }, null, ui.activeSlot,
            ui.activeSlot?.let { slotLabelOf(info, ui.names, it) },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            DeviceStatTile("Pre-gain", tiles.pregain, Modifier.weight(1f))
            DeviceStatTile("Bands", tiles.bands, Modifier.weight(1f))
        }
        DeviceStatTile("Playing", tiles.active, Modifier.fillMaxWidth(), maxLines = 3)
        eq?.first?.warnings?.forEach { SmText(it, color = t.tx2, size = d.small, maxLines = 6) }
    }
}

/** What can be done with the shown slot, then every slot with its curve. */
@Composable
private fun SlotCard(ui: PhoneDeviceUi, info: DeviceInfoDto, actions: PhoneDeviceActions) {
    val t = LocalSmTokens.current
    val shown = ui.shownSlot ?: ui.activeSlot
    val slot = info.slots.firstOrNull { it.id == shown }
    val eq = shownEq(ui, info)
    val canWriteSlot = !ui.working && slot?.writable == true
    val unread = !eqOff(ui, info) && shown != null && ui.curveOf(shown).isEmpty()
    SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 8.dp) {
        DeviceSlotActions(
            canEdit = eq != null && !ui.working,
            canMakeActive = !ui.working && slot != null && slot.id != ui.activeSlot,
            canPaste = canWriteSlot,
            canReset = canWriteSlot,
            canCompare = false,
            compared = false,
            canRename = slot?.writable == true,
            canRead = !ui.working && slot != null && unread,
            onEdit = { eq?.let { actions.openInEditor(it.first, info.model) } },
            onMakeActive = { slot?.let { actions.activate(it.id) } },
            onCopy = actions::copyEq,
            onPaste = { actions.paste(slot?.id) },
            onReset = actions::reset,
            onCompare = {},
            onRename = { slot?.let { actions.rename(it.id) } },
            onRead = { slot?.let { actions.readSlot(it.id) } },
            title = "Slot actions" + (slot?.let { " · ${slotLabel(it, ui.names)}" } ?: ""),
            narrow = true,
        )
        ui.undoText?.let {
            SmButton(undoLabel(it), actions::undo, Modifier.fillMaxWidth(), enabled = !ui.working, icon = Icons.AutoMirrored.Rounded.Undo, maxLines = 4)
        }
        SmButton("Restore backup", actions::restore, Modifier.fillMaxWidth(), enabled = !ui.working, icon = Icons.Rounded.SettingsBackupRestore)
        HorizontalDivider(color = t.line)
        SlotList(ui, info, actions)
    }
}

@Composable
private fun SlotList(ui: PhoneDeviceUi, info: DeviceInfoDto, actions: PhoneDeviceActions) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val shown = ui.shownSlot ?: ui.activeSlot
    val palette = comparePalette(t.dark)
    val compared = ui.compare.sorted().filter { it != shown && it != ui.activeSlot && ui.curveOf(it).isNotEmpty() }
    val row: @Composable (DeviceSlotDto) -> Unit = { slot ->
        val curve = ui.curveOf(slot.id)
        val eq = ui.eqOf(slot.id)
        DeviceSlotRow(
            slot = slot, allSlots = info.slots, label = slotLabel(slot, ui.names),
            active = slot.id == ui.activeSlot, selected = slot.id == shown, compared = slot.id in ui.compare,
            read = curve.isNotEmpty(), freqs = ui.freqs, curveDb = curve,
            onShow = { actions.show(slot.id) }, onToggleCompare = { actions.toggleCompare(slot.id) },
            lineColour = compared.indexOf(slot.id).takeIf { it >= 0 }?.let { palette[it % palette.size] },
            detail = if (eq != null) bandsSummary(eq.first.bands.size, eq.second) else "Not read yet",
            canCompare = curve.isNotEmpty() && slot.id != shown, touch = d.target,
            eyeName = slotLabel(slot, ui.names),
        )
    }
    SmText("All slots", size = 13.sp, weight = FontWeight.SemiBold)
    info.slots.filter { it.writable }.forEach { row(it) }
    val presets = info.slots.filter { !it.writable }
    if (presets.isNotEmpty()) {
        val presetSelected = presets.any { it.id == ui.activeSlot || it.id == ui.shownSlot }
        var open by rememberSaveable(presetSelected) { mutableStateOf(presetSelected) }
        SmButton(
            (if (open) "Hide" else "Show") + " built-in presets (${presets.size})", { open = !open }, Modifier.fillMaxWidth(),
            maxLines = 2,
        )
        if (open) presets.forEach { row(it) }
    }
}

// ---------------------------------------------------------------------------------------------- quick load, bands, DAC

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickLoadCard(ui: PhoneDeviceUi, info: DeviceInfoDto, actions: PhoneDeviceActions) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val target = targetSlot(info, ui.shownSlot, ui.activeSlot)
    val targetName = target?.let { slotLabelOf(info, ui.names, it) }
    var tab by rememberSaveable { mutableStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 8.dp) {
        SmText("Load EQ to slot", size = 16.sp, weight = FontWeight.SemiBold)
        SmText(targetName?.let { "Target: $it" } ?: "Pick a USER slot", color = t.tx2, size = d.small, maxLines = 3)
        SmSegmented(
            options = listOf("Current", "Saved (${ui.savedPresets.size})", "Recent (${ui.recentHistory.size})"),
            selected = tab,
            onSelect = {
                tab = it
                if (it != 0) actions.refreshQuickLoad()
            },
            modifier = Modifier.fillMaxWidth(),
        )
        when (tab) {
            0 -> if (ui.sources.isEmpty()) {
                SmText("Nothing ready yet — run a match, edit an EQ, or pick Saved / Recent above.", color = t.tx2, size = d.small, maxLines = 6)
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ui.sources.forEach { s -> SmChip(s.label, selected = s == ui.source, onClick = { actions.setSource(s) }) }
                }
                SmText("The button at the bottom writes the chosen one.", color = t.tx2, size = d.small, maxLines = 3)
            }
            1 -> {
                if (ui.savedPresets.size > 4) {
                    SmSearchField(
                        value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(), hint = "Filter saved presets…",
                        leadingIcon = { Icon(Icons.Rounded.Search, null, Modifier.size(18.dp), tint = t.tx2) }, showClear = true,
                    )
                }
                val filtered = if (query.isBlank()) ui.savedPresets else ui.savedPresets.filter {
                    it.name.contains(query.trim(), ignoreCase = true) || it.details.contains(query.trim(), ignoreCase = true)
                }
                if (filtered.isEmpty()) {
                    SmText(
                        if (ui.savedPresets.isEmpty()) "No saved presets yet — save one in the EQ editor or Presets tab."
                        else "No saved presets match \"$query\".",
                        color = t.tx2, size = d.small, maxLines = 4,
                    )
                } else {
                    filtered.take(12).forEach { p ->
                        QuickLoadRow(p.name, bandsSummary(p.eq.bands.size, p.eq.preamp), targetName, !ui.working && target != null) { actions.writePreset(p, target) }
                    }
                }
            }
            else -> if (ui.recentHistory.isEmpty()) {
                SmText("No recent matches or DAC writes yet.", color = t.tx2, size = d.small, maxLines = 3)
            } else {
                ui.recentHistory.take(12).forEach { e ->
                    val from = when (e.source) {
                        "match" -> "Match"
                        "device_write" -> "DAC write"
                        "editor" -> "Editor"
                        else -> e.source
                    }
                    val meta = listOf(from, stampText(e.created, ui.nowIso), "${e.bandCount} band${if (e.bandCount == 1) "" else "s"}")
                        .filter { it.isNotBlank() }.joinToString(" · ")
                    QuickLoadRow(e.label, meta, targetName, !ui.working && target != null) { actions.writeHistory(e, target) }
                }
                SmButton("Clear history", actions::clearHistory, enabled = !ui.working)
            }
        }
    }
}

@Composable
private fun QuickLoadRow(title: String, subtitle: String, target: String?, enabled: Boolean, onWrite: () -> Unit) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val shape = RoundedCornerShape(d.radius)
    Row(
        Modifier.fillMaxWidth().background(t.s2, shape).border(1.dp, t.line, shape).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            SmText(title, weight = FontWeight.Medium, maxLines = 6)
            SmText(subtitle, color = t.tx2, size = d.small, maxLines = 3)
        }
        SmButton(
            target?.let { "Write to $it" } ?: "Write", onWrite, Modifier.widthIn(max = 150.dp),
            kind = SmButtonKind.Tonal, enabled = enabled, horizontalPadding = 12.dp, maxLines = 7,
            contentDescription = "Write $title" + (target?.let { " to $it" } ?: ""),
        )
    }
}

@Composable
private fun BandsCard(ui: PhoneDeviceUi) {
    val info = ui.device?.info ?: return
    SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 8.dp) {
        SmText("Bands", size = 16.sp, weight = FontWeight.SemiBold)
        DeviceBandTables(shownEq(ui, info)?.first?.bands.orEmpty(), twoColumns = false, compact = true)
    }
}

@Composable
private fun DacCard(ui: PhoneDeviceUi, actions: PhoneDeviceActions) {
    if (ui.dac.isEmpty()) return
    SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp) {
        DeviceDacSection(
            dacRows(ui.dac, ui.dacSpecs), enabled = !ui.working, onChange = actions::setDac,
            dropdowns = true, caption = "Stored in the device",
        )
    }
}

@Composable
private fun DiagnosticsCard(ui: PhoneDeviceUi, actions: PhoneDeviceActions) {
    val dev = ui.device
    SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 6.dp) {
        // an unsupported device has its two report buttons in its own card
        if (dev != null && dev.permitted && dev.info.supported) {
            SmText("Diagnostics", size = 16.sp, weight = FontWeight.SemiBold)
            SmButton("Read active slot", actions::read, Modifier.fillMaxWidth(), enabled = !ui.working)
            SmButton("Read all slots", actions::readAll, Modifier.fillMaxWidth(), enabled = !ui.working)
            SmButton("Copy device report", actions::copyReport, Modifier.fillMaxWidth())
            SmButton("Dump for support", actions::dumpForSupport, Modifier.fillMaxWidth(), enabled = !ui.working && !dev.bluetooth)
        }
        SmSwitchRow(label = "Show all USB devices", checked = ui.showAll, onCheckedChange = actions::setShowAll, enabled = ui.busy == null)
        SmSwitchRow(
            label = "Show Bluetooth devices",
            hint = "Paired FiiO devices. Pair them in Android's Bluetooth settings first.",
            checked = ui.bluetooth,
            onCheckedChange = actions::setBluetooth,
        )
    }
}

// ---------------------------------------------------------------------------------------------- the write button

/** The one write of the current fit, always on screen: it names the slot, and says why when it cannot run. */
@Composable
private fun WriteBar(ui: PhoneDeviceUi, actions: PhoneDeviceActions) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val dev = ui.device
    val target = dev?.takeIf { it.permitted && it.info.supported }
        ?.let { e -> targetSlot(e.info, ui.shownSlot, ui.activeSlot)?.let { slotLabelOf(e.info, ui.names, it) } }
    val block = writeBlock(ui)
    SmFloatingBar(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp)) {
        Column(Modifier.weight(1f)) {
            SmText("Load EQ", size = d.small, weight = FontWeight.Bold)
            SmText(block ?: ui.source?.label.orEmpty(), color = t.tx2, size = d.small, maxLines = 6)
        }
        SmButton(
            target?.let { "Write to $it" } ?: "Write",
            { ui.source?.let(actions::write) },
            Modifier.widthIn(max = 210.dp),
            kind = SmButtonKind.Primary,
            enabled = block == null,
            icon = Icons.Rounded.Download,
            horizontalPadding = 14.dp,
            maxLines = 5,
        )
    }
}
