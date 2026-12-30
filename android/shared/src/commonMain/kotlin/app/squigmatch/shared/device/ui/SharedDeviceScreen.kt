package app.squigmatch.shared.device.ui

import androidx.compose.foundation.background
import androidx.compose.material.icons.rounded.SettingsBackupRestore
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import app.squigmatch.shared.device.stampText
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.DeviceSlotDto
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.device.LegendKind
import app.squigmatch.shared.device.QuickLoadSource
import app.squigmatch.shared.device.QuickLoadTab
import app.squigmatch.shared.device.SharedDeviceAsk
import app.squigmatch.shared.device.SharedDeviceViewModel
import app.squigmatch.shared.device.bandsSummary
import app.squigmatch.shared.device.catalogueLine
import app.squigmatch.shared.device.chosenSource
import app.squigmatch.shared.device.firstChoice
import app.squigmatch.shared.device.dacRows
import app.squigmatch.shared.device.legendEntries
import app.squigmatch.shared.device.slotCaption
import app.squigmatch.shared.device.slotLabel
import app.squigmatch.shared.device.statTiles
import app.squigmatch.shared.device.targetSlot
import app.squigmatch.shared.device.undoLabel
import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmStepHeader
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private val COMPARE_PALETTE = listOf(
    Color(0xFF9E8CFF), Color(0xFFF59E0B), Color(0xFF34D399), Color(0xFFF472B6), Color(0xFF38BDF8),
)

/**
 * Shared Device EQ screen for Desktop (Wide, Reference design 2 `device.html`) and Phone (Narrow).
 */
@Composable
fun SharedDeviceScreen(
    vm: SharedDeviceViewModel,
    currentSources: List<QuickLoadSource> = emptyList(),
    modifier: Modifier = Modifier,
    /** "Edit in EQ editor": opens the shown slot's EQ there (null: the button is disabled). */
    onEditInEditor: ((EqDocument, String) -> Unit)? = null,
) {
    val ui by vm.ui.collectAsState()
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val clipboard = LocalPlatformServices.current.clipboard

    LaunchedEffect(ui.clipboardOut) {
        ui.clipboardOut?.let {
            clipboard.copyText("SquigMatch device report", it)
            vm.clipboardDone()
        }
    }

    val dev = ui.device
    val online = dev != null && dev.connected != false
    val slots = ui.resolvedSlots()
    val factorySlots = slots.filter { !it.writable }
    val userSlots = slots.filter { it.writable }
    val shownId = ui.shownSlot ?: ui.activeSlot ?: slots.firstOrNull()?.id
    val shownEq = shownId?.let { ui.eqOf(it) }
    val shownCurve = shownId?.let { ui.curveOf(it) }.orEmpty()
    val shownName = shownId?.let { ui.slotName(it) } ?: "No slot"
    val shownWritable = shownId != null && slots.any { it.id == shownId && it.writable }
    val writeTargetId = ui.info?.let { targetSlot(it, ui.shownSlot, ui.activeSlot) }
    val writeTargetName = writeTargetId?.let { ui.slotName(it) }
    val nowIso = remember { SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date()) }

    var query by remember(ui.quickLoadTab) { mutableStateOf("") }
    val quickItems = when (ui.quickLoadTab) {
        QuickLoadTab.Current -> listOfNotNull(ui.handed) + currentSources
        QuickLoadTab.Presets -> ui.savedPresets.filter { it.name.contains(query.trim(), ignoreCase = true) }.map { p ->
            QuickLoadSource("preset:${p.id}", p.name, "${p.eq.bands.size} bands \u00b7 ${p.kind}", p.eq)
        }
        QuickLoadTab.Recent -> ui.recentHistory.map { h ->
            QuickLoadSource("hist:${h.id}", h.label, "${h.bandCount} bands \u00b7 ${h.source}", h.eq)
        }
    }
    val chosenQuick = chosenSource(quickItems.take(6), ui.selectedQuickId)
    // before the user has picked anything, one row is taken, once: a selection is never moved afterwards
    val firstUsable = if (query.isBlank()) firstChoice(quickItems.take(6)) else null
    LaunchedEffect(ui.selectedQuickId, firstUsable) {
        if (ui.selectedQuickId == null && firstUsable != null) vm.selectQuickLoad(firstUsable, byUser = false)
    }
    val canWrite = dev?.info?.supported == true && online && writeTargetId != null

    val legend = legendEntries(
        shown = shownId,
        active = ui.activeSlot,
        compare = ui.compare,
        nameOf = { ui.slotName(it) },
        hasCurve = { ui.curveOf(it).isNotEmpty() },
    )
    // one colour per slot on the graph, its legend chip and its row
    val lineColours = legend.mapIndexed { idx, entry ->
        entry.slot to when (entry.kind) {
            LegendKind.SHOWN -> t.acText
            LegendKind.ACTIVE -> t.tx2
            LegendKind.COMPARED -> COMPARE_PALETTE[idx % COMPARE_PALETTE.size]
        }
    }.toMap()
    val chartLines = legend.map { entry ->
        val colour = lineColours.getValue(entry.slot)
        when (entry.kind) {
            LegendKind.SHOWN -> DeviceCurveLine(
                ui.curveOf(entry.slot), colour, dashed = false, width = 2.6.dp, label = entry.label,
                dots = shownEq?.first?.bands?.map { it.fc }.orEmpty(),
            )
            LegendKind.ACTIVE -> DeviceCurveLine(ui.curveOf(entry.slot), colour, dashed = true, width = 2.0.dp, label = entry.label)
            LegendKind.COMPARED -> DeviceCurveLine(ui.curveOf(entry.slot), colour, dashed = true, width = 1.9.dp, label = entry.label)
        }
    }
    fun rowColour(slot: Int) = lineColours[slot].takeIf { slot in ui.compare }
    val lastRead = shownId?.let { id ->
        if (id == ui.activeSlot && ui.read != null) ui.readAt
        else ui.known[id]?.saved?.let { stampText(it, nowIso) }
    }?.takeIf { it.isNotBlank() } ?: "\u2013"
    val canUseSlot = dev?.info?.supported == true && online && !ui.working
    val slotRow: @Composable (DeviceSlotDto) -> Unit = { slot ->
        DeviceSlotRow(
            slot = slot, allSlots = slots, label = slotLabel(slot, ui.names),
            active = ui.activeSlot == slot.id, selected = shownId == slot.id,
            compared = slot.id in ui.compare,
            read = ui.curveOf(slot.id).isNotEmpty() || ui.known.containsKey(slot.id),
            freqs = ui.freqs, curveDb = ui.curveOf(slot.id),
            onShow = { vm.showSlot(slot.id) },
            onToggleCompare = { vm.toggleCompare(slot.id) },
            lineColour = rowColour(slot.id),
        )
    }
    val slotGroups: @Composable () -> Unit = {
        // the writable slots first: they are what gets written to
        if (userSlots.isNotEmpty()) {
            SlotGroupTitle(Icons.Rounded.Edit, "Your slots \u2014 writable")
            userSlots.forEach { slotRow(it) }
        }
        if (factorySlots.isNotEmpty()) {
            SlotGroupTitle(Icons.Rounded.Lock, "Factory presets \u2014 read only")
            factorySlots.forEach { slotRow(it) }
        }
    }
    val slotActions: @Composable () -> Unit = {
        DeviceSlotActions(
            canEdit = shownEq != null && onEditInEditor != null,
            canMakeActive = canUseSlot && shownId != null && shownId != ui.activeSlot,
            canPaste = dev != null && !ui.working && ui.reading == null,
            canReset = canUseSlot && shownWritable,
            canCompare = shownId != null && (shownId in ui.compare || shownCurve.isNotEmpty()),
            compared = shownId in ui.compare,
            canRename = dev?.info?.supported == true && !ui.working && shownId != null,
            canRead = canUseSlot && shownId != null && shownId == ui.activeSlot,
            onEdit = { shownEq?.let { onEditInEditor?.invoke(it.first, "${dev?.title ?: "Device"} \u00b7 $shownName") } },
            onMakeActive = { shownId?.let { vm.selectSlot(it) } },
            onCopy = vm::copyShownEq,
            onPaste = { vm.pasteEq(clipboard.readText().orEmpty()) },
            onReset = { shownId?.let(vm::askResetSlot) },
            onCompare = { shownId?.let(vm::toggleCompare) },
            onRename = { shownId?.let(vm::openRename) },
            onRead = { shownId?.let { vm.readSlot(it) } },
        )
    }
    val undoButton: @Composable (Modifier) -> Unit = { mod ->
        SmButton(
            ui.undoTop?.let { undoLabel(it.text) } ?: "Undo", vm::undoLast, mod,
            enabled = ui.undoTop != null && !ui.working, icon = Icons.AutoMirrored.Rounded.Undo,
        )
    }
    val restoreButton: @Composable () -> Unit = {
        SmButton("Restore backup", vm::askRestore, enabled = canUseSlot, icon = Icons.Rounded.SettingsBackupRestore)
    }
    val reportButtons: @Composable () -> Unit = {
        SmButton("Dump for support", vm::dumpForSupport, enabled = dev != null && online && !ui.working, icon = Icons.Rounded.BugReport)
        SmButton("Copy device report", vm::copyReport, enabled = dev != null, icon = Icons.Rounded.ContentCopy)
    }
    val noDac = when {
        dev == null -> "Connect a device to see its DAC settings."
        ui.read == null -> "Shown once the device has been read."
        else -> "The ${dev.title} reports no DAC settings to change."
    }
    val peakDb = shownCurve.maxByOrNull { abs(it) }
    val tiles = statTiles(
        shown = shownEq?.let { it.first.bands.size to it.second },
        peakDb = peakDb,
        activeSlot = ui.activeSlot,
        activeName = ui.activeSlot?.let { ui.slotName(it) },
    )
    val primaryLabel = when {
        chosenQuick != null && writeTargetName != null -> "Write to $writeTargetName"
        writeTargetName != null -> "Select EQ for $writeTargetName"
        else -> "Connect device"
    }
    val dacList = dacRows(ui.dac, ui.dacSpecs)

    BoxWithConstraints(modifier.fillMaxSize()) {
        val wide = maxWidth >= 900.dp
        val roomy = maxWidth >= 1300.dp

        if (wide) {
            Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 0.dp).padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // Hero band (Reference design 2 `dhero`)
                SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp) {
                    DeviceHeroCard(
                        ui = ui,
                        onSelectDevice = vm::selectDevice,
                        onRefresh = { vm.refresh(reread = true) },
                        onShowAll = vm::setShowAll,
                        onToggleEnabled = vm::setEnabled,
                        onWritePrimary = { chosenQuick?.eq?.let { vm.planWrite(it, chosenQuick.title, writeTargetId) } },
                        primaryLabel = primaryLabel,
                        primaryEnabled = canWrite && chosenQuick?.eq != null,
                        wide = true,
                    )
                }

                // Inline error banner (only when present)
                ui.errorBanner?.let { err ->
                    Row(
                        Modifier.fillMaxWidth().background(t.badBg, RoundedCornerShape(9.dp))
                            .border(1.dp, t.bad.copy(alpha = 0.5f), RoundedCornerShape(9.dp))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SmText(err, color = t.tx, size = 12.sp, modifier = Modifier.weight(1f), maxLines = 2)
                        SmButton("Dismiss", vm::dismissError)
                    }
                }

                // Main 3 columns: 292dp | 1fr | 332dp
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Left: Your slots
                    SmPane(Modifier.width(if (roomy) 292.dp else 260.dp).fillMaxHeight(), contentPadding = 12.dp, spacing = 6.dp) {
                        SmStepHeader(
                            title = "Your slots",
                            trailing = {
                                SmButton(
                                    "Read all", { vm.readAll() },
                                    enabled = dev?.info?.supported == true && online && !ui.working,
                                    icon = Icons.Rounded.Sync,
                                )
                            },
                        )
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (slots.isEmpty()) {
                                SmText(
                                    if (dev == null) "Connect a DAC or Bluetooth device to inspect its slots."
                                    else if (!dev.info.supported) dev.info.note.ifBlank { "This device isn't supported yet." }
                                    else "No slots reported yet.",
                                    color = t.tx2, size = 12.sp, maxLines = 5,
                                )
                            } else {
                                slotGroups()
                            }
                        }
                    }

                    // Center: Chart + 4 tiles + 2-column band table
                    SmPane(Modifier.weight(1f).fillMaxHeight(), contentPadding = 12.dp, spacing = 8.dp) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SmText(shownName, size = 15.sp, weight = FontWeight.SemiBold)
                                    if (shownId != null && shownId == ui.activeSlot) {
                                        Box(Modifier.background(t.ac, RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 1.dp)) {
                                            SmText("PLAYING", color = t.onAc, size = 10.sp, weight = FontWeight.Bold)
                                        }
                                    }
                                    if (shownEq != null) SmText(bandsSummary(shownEq.first.bands.size, shownEq.second), color = t.tx2, size = 12.sp)
                                }
                                SmText(
                                    slotCaption(
                                        isActive = shownId != null && shownId == ui.activeSlot,
                                        readAt = ui.readAt,
                                        haveActiveEq = ui.read != null,
                                        known = shownId?.let { ui.known[it] },
                                        nowIso = nowIso,
                                    ),
                                    color = t.tx2, size = 11.sp,
                                )
                            }
                            legend.forEach { entry ->
                                DeviceLegendChip(entry, lineColours.getValue(entry.slot), if (entry.kind == LegendKind.COMPARED) ({ vm.toggleCompare(entry.slot) }) else null)
                            }
                        }

                        SharedDeviceChart(
                            freqs = ui.freqs,
                            lines = chartLines,
                            height = 235.dp,
                            empty = if (dev == null) "No device connected" else "No curve read for $shownName yet",
                        )

                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DeviceStatTile("Pre-gain", tiles.pregain, Modifier.weight(1f))
                            DeviceStatTile("Bands", tiles.bands, Modifier.weight(1f))
                            DeviceStatTile("Peak", tiles.peak, Modifier.weight(1f))
                            DeviceStatTile("Playing", tiles.active, Modifier.weight(1f))
                            DeviceStatTile("Last read", lastRead, Modifier.weight(1f))
                        }

                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                            DeviceBandTables(shownEq?.first?.bands.orEmpty(), twoColumns = true)
                        }
                    }

                    // Right: Quick-Load + Actions + DAC settings
                    SmPane(Modifier.width(if (roomy) 332.dp else 300.dp).fillMaxHeight(), contentPadding = 12.dp, spacing = 12.dp) {
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SmStepHeader("Load EQ to slot")
                            DeviceQuickLoadPanel(
                                tab = ui.quickLoadTab,
                                onTab = vm::setQuickLoadTab,
                                query = query, onQuery = { query = it }, items = quickItems,
                                selectedId = chosenQuick?.id,
                                onSelect = { vm.selectQuickLoad(it) },
                                onWriteSelected = { src -> src.eq?.let { vm.planWrite(it, src.title, writeTargetId) } },
                                canWrite = canWrite && !ui.working,
                            )
                            Box(Modifier.fillMaxWidth().height(1.dp).background(t.line))
                            slotActions()
                            Box(Modifier.fillMaxWidth().height(1.dp).background(t.line))
                            DeviceDacSection(dacList, enabled = online && !ui.working, onChange = vm::setDacSetting, none = noDac)
                        }
                    }
                }

                // Bottom bar (`dbar`)
                SmPane(Modifier.fillMaxWidth().height(52.dp), contentPadding = 9.dp) {
                    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val working = ui.busy ?: ui.planning ?: ui.reading
                        if (working == null && ui.message != null) Icon(Icons.Rounded.CheckCircle, null, Modifier.size(d.icon), tint = t.ok)
                        SmText(
                            working ?: ui.message ?: if (dev != null) "${dev.title} (${dev.idText})" else "Ready",
                            color = if (working != null) t.acText else t.tx2,
                            size = 12.sp,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                        )
                        undoButton(Modifier.widthIn(max = if (roomy) 300.dp else 200.dp))
                        restoreButton()
                        Box(Modifier.width(1.dp).height(26.dp).background(t.line2))
                        if (roomy) SmText("Diagnostics", color = t.tx2, size = 11.5.sp, weight = FontWeight.SemiBold)
                        reportButtons()
                        if (roomy) SmText(catalogueLine(ui.catalogue), color = t.tx2, size = 11.5.sp)
                        SmButton(text = null, onClick = { vm.refreshCatalogue(true) }, icon = Icons.Rounded.Refresh, tooltip = "Check device list updates (${catalogueLine(ui.catalogue)})")
                    }
                }
            }
        } else {
            // Narrow (phone) scrollable layout
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp) {
                    DeviceHeroCard(
                        ui = ui,
                        onSelectDevice = vm::selectDevice,
                        onRefresh = { vm.refresh(reread = true) },
                        onShowAll = vm::setShowAll,
                        onToggleEnabled = vm::setEnabled,
                        onWritePrimary = { chosenQuick?.eq?.let { vm.planWrite(it, chosenQuick.title, writeTargetId) } },
                        primaryLabel = primaryLabel,
                        primaryEnabled = canWrite && chosenQuick?.eq != null,
                        wide = false,
                    )
                }

                SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 8.dp) {
                    SmStepHeader(shownName)
                    SharedDeviceChart(ui.freqs, chartLines, height = 190.dp, empty = "No curve yet")
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        DeviceStatTile("Pre-gain", tiles.pregain, Modifier.weight(1f))
                        DeviceStatTile("Bands", tiles.bands, Modifier.weight(1f))
                        DeviceStatTile("Playing", tiles.active, Modifier.weight(1f))
                    }
                }

                SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 6.dp) {
                    SmStepHeader("Your slots")
                    slotGroups()
                }

                SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 8.dp) {
                    SmStepHeader("Load EQ to slot")
                    DeviceQuickLoadPanel(
                        tab = ui.quickLoadTab, onTab = vm::setQuickLoadTab,
                        query = query, onQuery = { query = it }, items = quickItems, selectedId = chosenQuick?.id,
                        onSelect = { vm.selectQuickLoad(it) },
                        onWriteSelected = { src -> src.eq?.let { vm.planWrite(it, src.title, writeTargetId) } },
                        canWrite = canWrite && !ui.working,
                    )
                }

                SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 8.dp) {
                    slotActions()
                    undoButton(Modifier.fillMaxWidth())
                    restoreButton()
                    reportButtons()
                }

                SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp) {
                    DeviceDacSection(dacList, enabled = online && !ui.working, onChange = vm::setDacSetting, none = noDac)
                }
                Spacer(Modifier.height(d.control))
            }
        }
    }

    // Dialogs
    ui.plan?.let { p ->
        DevicePlanDialog(p, dev?.info?.model ?: "device", vm::confirmWrite, vm::dismissPlan,
            onEdit = onEditInEditor?.let { edit -> { vm.editPlan(p, edit) } })
    }
    ui.ask?.let { a ->
        when (a) {
            is SharedDeviceAsk.Reset -> DeviceAskDialog(a, ui.slotName(a.slot), dev?.title ?: "the device", vm::confirmAsk, vm::dismissAsk)
            is SharedDeviceAsk.Restore -> DeviceRestoreDialog(a, nowIso, vm::selectBackup, vm::confirmAsk, vm::dismissAsk)
        }
    }
    ui.renameSlot?.let { sid ->
        DeviceRenameDialog(ui.names[sid].orEmpty(), { vm.renameSlot(sid, it) }, vm::dismissRename)
    }
    ui.dump?.let { txt ->
        DeviceDumpDialog(txt, { clipboard.copyText("SquigMatch dump", txt) }, vm::dismissDump)
    }
}

@Composable
private fun SlotGroupTitle(icon: ImageVector, text: String) {
    val t = LocalSmTokens.current
    Row(Modifier.padding(top = 4.dp, bottom = 2.dp), Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(13.dp), tint = t.tx2)
        SmText(text, color = t.tx2, size = 11.sp, weight = FontWeight.SemiBold)
    }
}
