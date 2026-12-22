package app.squigmatch.shared.device.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SettingsBackupRestore
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.squigmatch.shared.DeviceSlotDto
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.ui.components.LocalSmInDialog
import app.squigmatch.shared.ui.components.SmField
import app.squigmatch.shared.ui.components.SmLabelled
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.device.DacRow
import app.squigmatch.shared.device.LegendEntry
import app.squigmatch.shared.device.LegendKind
import app.squigmatch.shared.device.QuickLoadSource
import app.squigmatch.shared.device.QuickLoadTab
import app.squigmatch.shared.device.SLOT_NAME_MAX
import app.squigmatch.shared.device.SharedDeviceAsk
import app.squigmatch.shared.device.SharedDeviceEntry
import app.squigmatch.shared.device.SharedDeviceOutcome
import app.squigmatch.shared.device.SharedDeviceUi
import app.squigmatch.shared.device.SharedPlanUi
import app.squigmatch.shared.device.dacRows
import app.squigmatch.shared.device.filterTypeLabel
import app.squigmatch.shared.device.planHeading
import app.squigmatch.shared.device.planSummary
import app.squigmatch.shared.device.signedDb
import app.squigmatch.shared.device.slotLabel
import app.squigmatch.shared.device.slotNumber
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmSwitch
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import java.util.Locale

@Composable
fun DevicePill(text: String, bg: Color, fg: Color, dot: Color? = null) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.background(bg, shape).padding(horizontal = 8.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot != null) Box(Modifier.size(7.dp).background(dot, CircleShape))
        SmText(text, color = fg, size = 11.5.sp, weight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
fun DeviceStatusDot(online: Boolean, size: Int = 8) {
    val t = LocalSmTokens.current
    val ok = if (t.dark) Color(0xFF4ADE80) else Color(0xFF16A34A)
    Box(Modifier.size(size.dp).background(if (online) ok else t.tx2.copy(alpha = 0.6f), CircleShape))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceHeroCard(
    ui: SharedDeviceUi,
    onSelectDevice: (String) -> Unit,
    onRefresh: () -> Unit,
    onShowAll: (Boolean) -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onWritePrimary: () -> Unit,
    primaryLabel: String,
    primaryEnabled: Boolean,
    wide: Boolean,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val dev = ui.device
    val online = dev != null && dev.connected != false
    val okColor = if (t.dark) Color(0xFF4ADE80) else Color(0xFF16A34A)

    val identity: @Composable (Modifier) -> Unit = { mod ->
        Row(mod, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(if (wide) 52.dp else 44.dp).background(t.acs, RoundedCornerShape(13.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (dev?.bluetooth == true) Icons.Rounded.Bluetooth else Icons.Rounded.Usb,
                    contentDescription = null,
                    tint = t.onAcs,
                    modifier = Modifier.size(if (wide) 28.dp else 24.dp),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                SmText(
                    dev?.title ?: "No device selected",
                    size = if (wide) 19.sp else 17.sp,
                    weight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (dev != null) {
                        val modeText = when {
                            dev.bluetooth && online -> "Bluetooth \u00b7 connected"
                            dev.bluetooth -> "Bluetooth \u00b7 offline"
                            else -> "USB \u00b7 connected"
                        }
                        DevicePill(modeText, if (online) t.acs else t.s2, if (online) t.onAcs else t.tx2, if (online) okColor else t.tx2)
                        if (dev.info.supported) {
                            val gainRange = if (dev.info.pregainMin == -dev.info.pregainMax && dev.info.pregainMax == dev.info.pregainMax.toInt().toDouble()) {
                                "\u00b1${dev.info.pregainMax.toInt()} dB"
                            } else {
                                "${signedDb(dev.info.pregainMin)}..+${dev.info.pregainMax.toInt()} dB"
                            }
                            DevicePill("${dev.info.maxBands} bands \u00b7 $gainRange", t.s2, t.tx2)
                            if (dev.info.types.isNotEmpty()) DevicePill("${dev.info.types.size} filter types", t.s2, t.tx2)
                        } else {
                            DevicePill("Not supported", t.s2, t.tx2)
                        }
                    } else {
                        DevicePill("Plug in a USB DAC or connect Bluetooth", t.s2, t.tx2)
                    }
                }
            }
        }
    }

    val picker: @Composable (Modifier) -> Unit = { mod ->
        Column(mod, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmText("Your devices", color = t.tx2, size = 12.sp, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                SmButton(
                    text = null, onClick = onRefresh, enabled = !ui.working,
                    icon = Icons.Rounded.Refresh, tooltip = "Look for devices again",
                )
            }
            if (ui.visible.isEmpty()) {
                SmText("No matching devices found.", color = t.tx2, size = d.small)
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ui.visible.forEach { item ->
                        val isSel = item.name == ui.selected
                        val isOn = item.connected != false
                        Row(
                            Modifier
                                .height(30.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSel) t.acs else t.s2)
                                .border(1.dp, if (isSel) Color.Transparent else t.line2, RoundedCornerShape(8.dp))
                                .clickable { onSelectDevice(item.name) }
                                .padding(horizontal = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                if (item.bluetooth) Icons.Rounded.Bluetooth else Icons.Rounded.Usb,
                                null,
                                tint = if (isSel) t.onAcs else t.tx2,
                                modifier = Modifier.size(14.dp),
                            )
                            SmText(
                                item.title,
                                color = if (isSel) t.onAcs else if (isOn) t.tx else t.tx2,
                                size = 12.sp,
                                weight = if (isSel) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                            )
                            DeviceStatusDot(isOn, size = 7)
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmText("Show all USB devices", color = t.tx2, size = 11.5.sp)
                SmSwitch(checked = ui.showAll, onCheckedChange = onShowAll, contentDescription = "Show all USB devices")
            }
        }
    }

    val controls: @Composable (Modifier) -> Unit = { mod ->
        Column(mod, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                SmText("Device EQ", color = t.tx2, size = 12.sp)
                SmSwitch(
                    checked = ui.eqEnabled(),
                    onCheckedChange = { onToggleEnabled(it) },
                    enabled = dev?.info?.supported == true && online && !ui.working &&
                        (dev.info.canDisable ?: (dev.info.disabledSlot != null)),
                    contentDescription = "Turn the device's EQ on or off",
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                SmText("Playing now", color = t.tx2, size = 12.sp)
                SmText(ui.activeSlot?.let { ui.slotName(it) } ?: "\u2013", size = 14.sp, weight = FontWeight.SemiBold, maxLines = 1)
            }
            SmButton(
                text = primaryLabel,
                onClick = onWritePrimary,
                kind = SmButtonKind.Primary,
                enabled = primaryEnabled && !ui.working,
                icon = Icons.Rounded.Download,
                modifier = Modifier.fillMaxWidth().height(if (wide) 40.dp else 44.dp),
            )
        }
    }

    if (wide) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            identity(Modifier.weight(1.25f))
            Box(Modifier.width(1.dp).height(64.dp).background(t.line2))
            picker(Modifier.weight(1f))
            Box(Modifier.width(1.dp).height(64.dp).background(t.line2))
            controls(Modifier.width(240.dp))
        }
    } else {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            identity(Modifier.fillMaxWidth())
            Box(Modifier.fillMaxWidth().height(1.dp).background(t.line))
            picker(Modifier.fillMaxWidth())
            Box(Modifier.fillMaxWidth().height(1.dp).background(t.line))
            controls(Modifier.fillMaxWidth())
        }
    }
}

@Composable
fun DeviceSlotRow(
    slot: DeviceSlotDto,
    allSlots: List<DeviceSlotDto>,
    label: String,
    active: Boolean,
    selected: Boolean,
    compared: Boolean,
    read: Boolean,
    freqs: List<Double>,
    curveDb: List<Double>,
    onShow: () -> Unit,
    onToggleCompare: () -> Unit,
) {
    val t = LocalSmTokens.current
    val shape = RoundedCornerShape(9.dp)
    val num = slotNumber(allSlots, slot.id)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) t.s3 else t.s2)
            .border(1.dp, if (selected) t.ac else Color.Transparent, shape)
            .clickable { onShow() }
            .padding(horizontal = 9.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                SmText(
                    if (num.isNotEmpty()) "$num  $label" else label,
                    size = 12.5.sp,
                    weight = FontWeight.SemiBold,
                    color = if (read || active || selected) t.tx else t.tx2,
                    maxLines = 1,
                )
                if (active) {
                    Box(Modifier.background(t.ac, RoundedCornerShape(5.dp)).padding(horizontal = 5.dp, vertical = 1.dp)) {
                        SmText("ACTIVE", color = t.onAc, size = 9.5.sp, weight = FontWeight.Bold)
                    }
                } else if (compared) {
                    Box(Modifier.background(t.s3, RoundedCornerShape(5.dp)).border(1.dp, t.line3, RoundedCornerShape(5.dp)).padding(horizontal = 5.dp, vertical = 1.dp)) {
                        SmText("CMP", color = t.tx, size = 9.5.sp, weight = FontWeight.Bold)
                    }
                }
            }
            SmText(
                when {
                    read -> if (slot.writable) "User slot \u00b7 read" else "Factory preset"
                    slot.writable -> "User slot \u00b7 not read"
                    else -> "Factory preset"
                },
                color = t.tx2, size = 10.5.sp, maxLines = 1,
            )
        }
        SlotSparkline(
            freqs = freqs,
            db = curveDb,
            color = if (selected) t.ac else if (compared) t.acText else t.tx2.copy(alpha = 0.7f),
            modifier = Modifier.width(58.dp).height(24.dp),
        )
        Box(
            Modifier.size(26.dp).clip(RoundedCornerShape(6.dp)).clickable(enabled = read) { onToggleCompare() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (compared) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                contentDescription = if (compared) "Remove from chart" else "Compare on chart",
                tint = if (compared) t.acText else t.tx2.copy(alpha = if (read) 0.85f else 0.3f),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
fun DeviceLegendChip(entry: LegendEntry, color: Color, onRemove: (() -> Unit)?) {
    val t = LocalSmTokens.current
    Row(
        Modifier.background(t.s2, RoundedCornerShape(12.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(12.dp).height(3.dp).background(color, RoundedCornerShape(2.dp)))
        SmText(entry.label, size = 11.5.sp, color = t.tx, maxLines = 1)
        if (entry.kind == LegendKind.COMPARED && onRemove != null) {
            Icon(
                Icons.Rounded.Close,
                contentDescription = "Hide ${entry.label}",
                tint = t.tx2,
                modifier = Modifier.size(13.dp).clickable { onRemove() },
            )
        }
    }
}

@Composable
fun DeviceStatTile(label: String, value: String, modifier: Modifier = Modifier) {
    val t = LocalSmTokens.current
    Column(
        modifier.background(t.s2, RoundedCornerShape(9.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        SmText(value, size = 15.5.sp, weight = FontWeight.Medium, mono = true, maxLines = 1)
        SmText(label, color = t.tx2, size = 11.sp, maxLines = 1)
    }
}

@Composable
fun DeviceBandTables(bands: List<EqBandDto>, twoColumns: Boolean) {
    if (bands.isEmpty()) {
        val t = LocalSmTokens.current
        Box(
            Modifier.fillMaxWidth().background(t.s2, RoundedCornerShape(9.dp)).padding(12.dp),
            contentAlignment = Alignment.Center,
        ) {
            SmText("No band data for this slot yet.", color = t.tx2, size = 12.sp)
        }
        return
    }
    if (!twoColumns || bands.size <= 5) {
        SingleBandTable(bands, startIndex = 1, modifier = Modifier.fillMaxWidth())
    } else {
        val mid = (bands.size + 1) / 2
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SingleBandTable(bands.take(mid), startIndex = 1, modifier = Modifier.weight(1f))
            SingleBandTable(bands.drop(mid), startIndex = mid + 1, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun SingleBandTable(bands: List<EqBandDto>, startIndex: Int, modifier: Modifier) {
    val t = LocalSmTokens.current
    val shape = RoundedCornerShape(9.dp)
    Column(modifier.clip(shape).border(1.dp, t.line, shape)) {
        Row(Modifier.fillMaxWidth().background(t.s2).padding(horizontal = 8.dp, vertical = 5.dp)) {
            SmText("#", color = t.tx2, size = 10.5.sp, weight = FontWeight.SemiBold, modifier = Modifier.width(20.dp))
            SmText("Type", color = t.tx2, size = 10.5.sp, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            SmText("Hz", color = t.tx2, size = 10.5.sp, weight = FontWeight.SemiBold, modifier = Modifier.width(48.dp))
            SmText("Gain", color = t.tx2, size = 10.5.sp, weight = FontWeight.SemiBold, modifier = Modifier.width(48.dp))
            SmText("Q", color = t.tx2, size = 10.5.sp, weight = FontWeight.SemiBold, modifier = Modifier.width(36.dp))
        }
        bands.forEachIndexed { idx, b ->
            Row(
                Modifier.fillMaxWidth().border(0.5.dp, t.line).padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SmText("${startIndex + idx}", color = t.tx2, size = 11.5.sp, mono = true, modifier = Modifier.width(20.dp))
                SmText(filterTypeLabel(b.type), color = if (b.enabled) t.tx else t.tx2, size = 11.5.sp, maxLines = 1, modifier = Modifier.weight(1f))
                SmText(String.format(Locale.US, "%.0f", b.fc), mono = true, size = 11.5.sp, modifier = Modifier.width(48.dp))
                SmText(signedDb(b.gain), mono = true, size = 11.5.sp, color = if (b.gain == 0.0) t.tx2 else t.tx, modifier = Modifier.width(48.dp))
                SmText(String.format(Locale.US, "%.2f", b.q), mono = true, size = 11.5.sp, modifier = Modifier.width(36.dp))
            }
        }
    }
}

@Composable
fun DeviceQuickLoadPanel(
    tab: QuickLoadTab,
    onTab: (QuickLoadTab) -> Unit,
    items: List<QuickLoadSource>,
    selectedId: String?,
    onSelect: (String) -> Unit,
    onWriteSelected: (QuickLoadSource) -> Unit,
    canWrite: Boolean,
) {
    val t = LocalSmTokens.current
    val segIdx = tab.ordinal
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SmSegmented(
            options = listOf("Current", "Presets", "Recent"),
            selected = segIdx,
            onSelect = { onTab(QuickLoadTab.entries[it]) },
            modifier = Modifier.fillMaxWidth(),
        )
        val chosen = items.firstOrNull { it.id == selectedId && it.enabled } ?: items.firstOrNull { it.enabled }
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            if (items.isEmpty()) {
                SmText("Nothing here yet.", color = t.tx2, size = 12.sp)
            } else {
                items.take(6).forEach { src ->
                    val isSel = src.id == chosen?.id
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(9.dp))
                            .background(t.s2)
                            .border(1.dp, if (isSel) t.ac else Color.Transparent, RoundedCornerShape(9.dp))
                            .clickable(enabled = src.enabled) { onSelect(src.id) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        Box(
                            Modifier.size(15.dp)
                                .border(if (isSel) 4.5.dp else 1.5.dp, if (isSel) t.ac else t.tx2, CircleShape),
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            SmText(src.title, size = 12.5.sp, weight = FontWeight.SemiBold, color = if (src.enabled) t.tx else t.tx2, maxLines = 1)
                            SmText(src.subtitle, color = t.tx2, size = 11.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
        SmButton(
            text = if (chosen != null) "Preview & write \u201c${chosen.title}\u201d" else "Select an EQ to write",
            onClick = { if (chosen != null) onWriteSelected(chosen) },
            kind = SmButtonKind.Tonal,
            enabled = canWrite && chosen?.eq != null,
            icon = Icons.Rounded.Download,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
fun DeviceDacSection(rows: List<DacRow>, enabled: Boolean, onChange: (String, String) -> Unit) {
    if (rows.isEmpty()) return
    val t = LocalSmTokens.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SmText("DAC settings", size = 12.5.sp, weight = FontWeight.SemiBold)
        rows.forEach { row ->
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                SmText(row.label, color = t.tx2, size = 11.5.sp)
                if (row.choices.size in 2..4) {
                    SmSegmented(
                        options = row.choices.map { it.label },
                        selected = row.selected.coerceIn(0, row.choices.lastIndex),
                        onSelect = { idx -> onChange(row.name, row.choices[idx].valueJson) },
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    SmText(row.choices.getOrNull(row.selected)?.label ?: "\u2013", size = 12.sp)
                }
            }
        }
    }
}

@Composable
fun DeviceActionGrid(
    hasDevice: Boolean,
    supported: Boolean,
    online: Boolean,
    shownWritable: Boolean,
    working: Boolean,
    onReadAll: () -> Unit,
    onRename: () -> Unit,
    onResetFlat: () -> Unit,
    onRestore: () -> Unit,
    onCopyReport: () -> Unit,
    onDump: () -> Unit,
) {
    val active = hasDevice && supported && online && !working
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SmButton("Read all", onReadAll, enabled = active, icon = Icons.Rounded.Refresh, modifier = Modifier.weight(1f))
            SmButton("Rename", onRename, enabled = hasDevice && supported && !working, icon = Icons.Rounded.Edit, modifier = Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SmButton("Reset flat", onResetFlat, enabled = active && shownWritable, icon = Icons.Rounded.RestartAlt, modifier = Modifier.weight(1f))
            SmButton("Restore", onRestore, enabled = active, icon = Icons.Rounded.SettingsBackupRestore, modifier = Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SmButton("Copy report", onCopyReport, enabled = hasDevice, icon = Icons.Rounded.ContentCopy, modifier = Modifier.weight(1f))
            SmButton("Support dump", onDump, enabled = hasDevice && online && !working, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
fun DevicePlanDialog(
    planUi: SharedPlanUi,
    model: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val t = LocalSmTokens.current
    val p = planUi.plan
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 520.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                SmText(planHeading(p.exact, model), size = 16.sp, weight = FontWeight.SemiBold)
                SmText("${planUi.label} \u2192 ${planUi.slotName}", color = t.tx2, size = 12.5.sp)
                SmText(planSummary(p.rmsDb, p.maxDb, p.maxAtHz), size = 13.sp)
                if (p.freqs.isNotEmpty() && p.deviceDb.isNotEmpty()) {
                    SharedDeviceChart(
                        freqs = p.freqs,
                        lines = listOf(
                            DeviceCurveLine(p.originalDb, t.tx2, dashed = true, width = 1.8.dp, label = "Your EQ"),
                            DeviceCurveLine(p.deviceDb, t.ac, width = 2.4.dp, label = "On device"),
                        ),
                        height = 170.dp,
                    )
                }
                (p.reasons + p.warnings).take(4).forEach { line ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Top) {
                        Icon(Icons.Rounded.WarningAmber, null, tint = t.warn, modifier = Modifier.size(16.dp))
                        SmText(line, color = t.tx2, size = 12.sp, maxLines = 3)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    SmButton("Cancel", onDismiss)
                    Spacer(Modifier.width(8.dp))
                    SmButton("Write to ${planUi.slotName}", onConfirm, kind = SmButtonKind.Primary, icon = Icons.Rounded.Download)
                }
            }
        }
    }
}

@Composable
fun DeviceOutcomeDialog(outcome: SharedDeviceOutcome, onDismiss: () -> Unit) {
    val t = LocalSmTokens.current
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 460.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (outcome.verified) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                        null,
                        tint = if (outcome.verified) t.ok else t.warn,
                    )
                    SmText(outcome.title, size = 16.sp, weight = FontWeight.SemiBold)
                }
                if (outcome.detail.isNotBlank()) SmText(outcome.detail, color = t.tx2, size = 12.sp, maxLines = 3)
                outcome.diffs.take(5).forEach { SmText("\u2022 $it", color = t.tx2, size = 12.sp, maxLines = 2) }
                outcome.warnings.take(5).forEach { SmText("\u2022 $it", color = t.tx2, size = 12.sp, maxLines = 2) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    SmButton("Done", onDismiss, kind = SmButtonKind.Primary)
                }
            }
        }
    }
}

@Composable
fun DeviceAskDialog(ask: SharedDeviceAsk, slotName: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val t = LocalSmTokens.current
    val (title, body, ok) = when (ask) {
        is SharedDeviceAsk.Reset -> Triple("Reset $slotName to flat?", "A backup is saved before writing.", "Preview flat")
        SharedDeviceAsk.Restore -> Triple("Restore last backup?", "This writes the most recent backup back to the device and verifies it.", "Restore backup")
    }
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 420.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                SmText(title, size = 16.sp, weight = FontWeight.SemiBold)
                SmText(body, color = t.tx2, size = 12.5.sp, maxLines = 4)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    SmButton("Cancel", onDismiss)
                    Spacer(Modifier.width(8.dp))
                    SmButton(ok, onConfirm, kind = SmButtonKind.Primary)
                }
            }
        }
    }
}

@Composable
fun DeviceRenameDialog(initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember(initial) { mutableStateOf(initial) }
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 400.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                SmText("Rename slot", size = 16.sp, weight = FontWeight.SemiBold)
                SmLabelled("Custom name (blank = device default)") {
                    SmField(
                        value = text,
                        onValueChange = { text = it.take(SLOT_NAME_MAX) },
                        modifier = Modifier.fillMaxWidth(),
                        mono = false,
                        align = TextAlign.Start,
                        label = "Custom slot name",
                        onEnter = { onSave(text) },
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    SmButton("Cancel", onDismiss)
                    Spacer(Modifier.width(8.dp))
                    SmButton("Save", { onSave(text) }, kind = SmButtonKind.Primary)
                }
            }
        }
    }
}

@Composable
fun DeviceDumpDialog(text: String, onCopy: () -> Unit, onDismiss: () -> Unit) {
    val t = LocalSmTokens.current
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 600.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                SmText("Support dump (read-only)", size = 16.sp, weight = FontWeight.SemiBold)
                Box(
                    Modifier.fillMaxWidth().height(260.dp)
                        .background(t.s2, RoundedCornerShape(8.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(10.dp),
                ) {
                    SmText(text, mono = true, size = 11.sp, maxLines = Int.MAX_VALUE)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    SmButton("Copy", onCopy, icon = Icons.Rounded.ContentCopy)
                    Spacer(Modifier.width(8.dp))
                    SmButton("Close", onDismiss, kind = SmButtonKind.Primary)
                }
            }
        }
    }
}
