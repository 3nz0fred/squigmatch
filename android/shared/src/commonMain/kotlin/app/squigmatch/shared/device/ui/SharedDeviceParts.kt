package app.squigmatch.shared.device.ui

import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.platform.FilePicker
import app.squigmatch.shared.platform.SaveResult
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import app.squigmatch.shared.device.chosenSource
import app.squigmatch.shared.device.stampText
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material.icons.rounded.Lock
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.squigmatch.shared.DeviceInfoDto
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
import app.squigmatch.shared.ui.components.SmDropdown
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmSwitch
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import java.util.Locale

/** "±12 dB", or the two ends when they differ. */
internal fun gainRangeText(info: DeviceInfoDto): String =
    if (info.pregainMin == -info.pregainMax && info.pregainMax == info.pregainMax.toInt().toDouble()) "\u00b1${info.pregainMax.toInt()} dB"
    else "${signedDb(info.pregainMin)}..+${info.pregainMax.toInt()} dB"

/** Colours for compared slots on a phone: darker ones on a light theme, so none vanishes on white. */
internal fun comparePalette(dark: Boolean): List<Color> = if (dark) listOf(
    Color(0xFFFF9F43), Color(0xFF34D399), Color(0xFFF472B6), Color(0xFFC084FC), Color(0xFF22D3EE), Color(0xFFFECA57),
) else listOf(
    Color(0xFFC25400), Color(0xFF047857), Color(0xFFBE185D), Color(0xFF6D28D9), Color(0xFF0E7490), Color(0xFF9A6700),
)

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
                            val gainRange = gainRangeText(dev.info)
                            DevicePill("${dev.info.maxBands} bands \u00b7 $gainRange", t.s2, t.tx2)
                            if (dev.info.types.isNotEmpty()) DevicePill("${dev.info.types.size} filter types", t.s2, t.tx2)
                            qRangeText(dev.info.qMin, dev.info.qMax)?.let { DevicePill(it, t.s2, t.tx2) }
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
                                .clickable(enabled = ui.busy == null) { onSelectDevice(item.name) }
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
                SmSwitch(checked = ui.showAll, onCheckedChange = onShowAll, enabled = ui.busy == null, contentDescription = "Show all USB devices")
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
                        (dev.info.canDisable ?: (ui.offSlot != null)),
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
private fun PlayingBadge() {
    val t = LocalSmTokens.current
    Box(Modifier.background(t.ac, RoundedCornerShape(5.dp)).padding(horizontal = 5.dp, vertical = 1.dp)) {
        SmText("PLAYING", color = t.onAc, size = 9.5.sp, weight = FontWeight.Bold)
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
    /** This slot's line colour on the graph, when it is compared: the sparkline and the eye use it too. */
    lineColour: Color? = null,
    /** Narrow (phone): the second line ("10 bands · −4.0 dB"), and the name may wrap. */
    detail: String? = null,
    canCompare: Boolean = read,
    /** The eye's hit area. */
    touch: Dp = 26.dp,
    /** The slot's name in the eye's spoken label, where every row's eye would otherwise sound the same. */
    eyeName: String? = null,
) {
    val t = LocalSmTokens.current
    val shape = RoundedCornerShape(9.dp)
    val num = slotNumber(allSlots, slot.id)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) t.s3 else t.s2)
            .border(1.dp, if (selected) t.acText else Color.Transparent, shape)
            .clickable { onShow() }
            .padding(horizontal = 9.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (!slot.writable) Icon(Icons.Rounded.Lock, "Read only", Modifier.size(13.dp), tint = t.tx2)
                SmText(
                    if (num.isNotEmpty()) "$num  $label" else label,
                    if (detail != null) Modifier.weight(1f, fill = false) else Modifier,
                    size = 12.5.sp,
                    weight = FontWeight.SemiBold,
                    color = if (read || active || selected) t.tx else t.tx2,
                    maxLines = if (detail != null) 4 else 1,
                )
                // narrow: the badge goes on the second line, so the name has the whole first one
                if (active) {
                    if (detail == null) PlayingBadge()
                } else if (compared) {
                    Box(Modifier.background(t.s3, RoundedCornerShape(5.dp)).border(1.dp, t.line3, RoundedCornerShape(5.dp)).padding(horizontal = 5.dp, vertical = 1.dp)) {
                        SmText("CMP", color = t.tx, size = 9.5.sp, weight = FontWeight.Bold)
                    }
                }
            }
            if (detail != null && active) PlayingBadge()
            SmText(
                detail ?: when {
                    read -> if (slot.writable) "User slot \u00b7 read" else "Factory preset"
                    slot.writable -> "User slot \u00b7 not read"
                    else -> "Factory preset"
                },
                color = t.tx2, size = 10.5.sp, maxLines = if (detail != null) 3 else 1,
            )
        }
        SlotSparkline(
            freqs = freqs,
            db = curveDb,
            color = lineColour ?: if (selected || compared) t.acText else t.tx2.copy(alpha = 0.7f),
            modifier = Modifier.width(if (detail != null) 44.dp else 58.dp).height(24.dp),
        )
        Box(
            Modifier.size(touch).clip(RoundedCornerShape(6.dp)).clickable(enabled = canCompare) { onToggleCompare() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (compared) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                contentDescription = if (compared) "Remove ${eyeName?.let { "$it " }.orEmpty()}from chart"
                else "Compare ${eyeName?.let { "$it " }.orEmpty()}on chart",
                tint = if (compared) lineColour ?: t.acText else t.tx2.copy(alpha = if (canCompare) 0.85f else 0.3f),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
fun DeviceLegendChip(entry: LegendEntry, color: Color, onRemove: (() -> Unit)?, minTouch: Dp = 0.dp) {
    val t = LocalSmTokens.current
    // with a minimum touch size (a phone), the whole chip removes; else only its x
    val whole = minTouch > 0.dp && entry.kind == LegendKind.COMPARED && onRemove != null
    // the hit area is the outer box; the pill inside keeps its own size beside the other chips
    val hit = if (minTouch > 0.dp) Modifier.heightIn(min = minTouch) else Modifier
    Box(
        if (whole) hit.widthIn(min = minTouch).clip(RoundedCornerShape(12.dp)).clickable { onRemove!!() } else hit,
        contentAlignment = Alignment.Center,
    ) {
    Row(
        Modifier.background(t.s2, RoundedCornerShape(12.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(12.dp).height(3.dp).background(color, RoundedCornerShape(2.dp)))
        SmText(
            entry.label, if (minTouch > 0.dp) Modifier.widthIn(max = 250.dp) else Modifier,
            size = 11.5.sp, color = t.tx, maxLines = if (minTouch > 0.dp) 3 else 1,
        )
        if (entry.kind == LegendKind.COMPARED && onRemove != null) {
            Icon(
                Icons.Rounded.Close,
                contentDescription = "Hide ${entry.label}",
                tint = t.tx2,
                modifier = Modifier.size(13.dp).then(if (whole) Modifier else Modifier.clickable { onRemove() }),
            )
        }
    }
    }
}

@Composable
fun DeviceStatTile(label: String, value: String, modifier: Modifier = Modifier, maxLines: Int = 1) {
    val t = LocalSmTokens.current
    Column(
        modifier.background(t.s2, RoundedCornerShape(9.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        SmText(value, size = 15.5.sp, weight = FontWeight.Medium, mono = true, maxLines = maxLines)
        SmText(label, color = t.tx2, size = 11.sp, maxLines = 1)
    }
}

@Composable
fun DeviceBandTables(bands: List<EqBandDto>, twoColumns: Boolean, compact: Boolean = false) {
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
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // two tables only where each has room for "11.86 kHz"
        if (!twoColumns || bands.size <= 5 || maxWidth < 540.dp) {
            SingleBandTable(bands, startIndex = 1, modifier = Modifier.fillMaxWidth(), compact = compact)
        } else {
            val mid = (bands.size + 1) / 2
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SingleBandTable(bands.take(mid), startIndex = 1, modifier = Modifier.weight(1f))
                SingleBandTable(bands.drop(mid), startIndex = mid + 1, modifier = Modifier.weight(1f))
            }
        }
    }
}

/** "186 Hz", "1.28 kHz". */
internal fun hzText2(hz: Double): String =
    if (hz >= 1000) String.format(Locale.US, "%.2f kHz", hz / 1000) else String.format(Locale.US, "%.0f Hz", hz)

@Composable
private fun SingleBandTable(bands: List<EqBandDto>, startIndex: Int, modifier: Modifier, compact: Boolean = false) {
    val t = LocalSmTokens.current
    val shape = RoundedCornerShape(9.dp)
    Column(modifier.clip(shape).border(1.dp, t.line, shape)) {
        Row(Modifier.fillMaxWidth().background(t.s2).padding(horizontal = 8.dp, vertical = 5.dp)) {
            SmText("#", color = t.tx2, size = 10.5.sp, weight = FontWeight.SemiBold, modifier = Modifier.width(20.dp))
            SmText("Type", color = t.tx2, size = 10.5.sp, weight = FontWeight.SemiBold, modifier = Modifier.weight(1.4f))
            SmText(if (compact) "Hz" else "Frequency", color = t.tx2, size = 10.5.sp, weight = FontWeight.SemiBold, modifier = Modifier.weight(1.3f))
            SmText(if (compact) "dB" else "Gain", color = t.tx2, size = 10.5.sp, weight = FontWeight.SemiBold, modifier = Modifier.weight(1.2f))
            SmText("Q", color = t.tx2, size = 10.5.sp, weight = FontWeight.SemiBold, modifier = Modifier.weight(0.7f))
        }
        bands.forEachIndexed { idx, b ->
            Row(
                Modifier.fillMaxWidth().border(0.5.dp, t.line).padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // the phone's narrow table: a band that is off says so and its whole row is greyed
                val off = compact && !b.enabled
                val tone = if (off) t.tx2 else t.tx
                SmText("${startIndex + idx}", color = t.tx2, size = 11.5.sp, mono = true, modifier = Modifier.width(20.dp))
                SmText(if (compact) b.type + (if (off) " · off" else "") else filterTypeLabel(b.type), color = if (b.enabled) t.tx else t.tx2, size = 11.5.sp, maxLines = if (off) 2 else 1, modifier = Modifier.weight(1.4f))
                SmText(if (compact) hzText2(b.fc).removeSuffix("Hz").replace(" ", "") else hzText2(b.fc), mono = true, size = 11.5.sp, color = tone, modifier = Modifier.weight(1.3f))
                SmText(if (compact) signedDb(b.gain) else "${signedDb(b.gain)} dB", mono = true, size = 11.5.sp, color = if (b.gain == 0.0) t.tx2 else tone, modifier = Modifier.weight(1.2f))
                SmText(String.format(Locale.US, "%.2f", b.q), mono = true, size = 11.5.sp, color = tone, modifier = Modifier.weight(0.7f))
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
    query: String = "",
    onQuery: (String) -> Unit = {},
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
        if (tab == QuickLoadTab.Presets) {
            SmText("Search presets", color = t.tx2, size = 12.sp)
            SmField(query, onQuery, Modifier.fillMaxWidth(), mono = false,
                align = androidx.compose.ui.text.style.TextAlign.Start, label = "Search presets")
        }
        val chosen = chosenSource(items.take(6), selectedId)
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            if (items.isEmpty()) {
                SmText("Nothing here yet.", color = t.tx2, size = 12.sp)
            } else {
                items.take(6).forEach { src ->
                    val isSel = src.id == chosen?.id
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = LocalSmDensity.current.target)
                            .clip(RoundedCornerShape(9.dp))
                            .background(t.s2)
                            .border(1.dp, if (isSel) t.acText else Color.Transparent, RoundedCornerShape(9.dp))
                            .clickable(enabled = src.enabled) { onSelect(src.id) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        Box(
                            Modifier.size(15.dp)
                                .border(if (isSel) 4.5.dp else 1.5.dp, if (isSel) t.acText else t.tx2, CircleShape),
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
            kind = SmButtonKind.Primary,
            enabled = canWrite && chosen?.eq != null,
            icon = Icons.Rounded.Download,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** "Q 0.25–10": what the device's filters can be; nothing where the engine sent no limits. */
internal fun qRangeText(min: Double, max: Double): String? =
    if (max <= 0.0 || max < min) null else "Q ${plain(min)}\u2013${plain(max)}"

private fun plain(v: Double) = String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')

@Composable
fun DeviceDacSection(
    rows: List<DacRow>, enabled: Boolean, onChange: (String, String) -> Unit, none: String = "",
    /** Narrow (phone): every setting is a dropdown, so one with many choices can be changed too. */
    dropdowns: Boolean = false, caption: String = "",
) {
    val t = LocalSmTokens.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SmText("DAC settings", size = if (dropdowns) 16.sp else 12.5.sp, weight = FontWeight.SemiBold)
        if (caption.isNotEmpty()) SmText(caption, color = t.tx2, size = 12.sp)
        if (rows.isEmpty()) SmText(none, color = t.tx2, size = 12.sp, maxLines = 4)
        rows.forEach { row ->
            if (dropdowns) {
                SmDropdown(
                    value = row.choices[row.selected].label, options = row.choices, optionLabel = { it.label },
                    onSelect = { onChange(row.name, it.valueJson) }, label = row.label,
                    enabled = enabled && row.choices.size > 1, modifier = Modifier.fillMaxWidth(),
                )
            } else Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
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

/** What can be done with the shown slot. Nothing here writes by itself: Reset to flat asks, then previews. */
@Composable
fun DeviceSlotActions(
    canEdit: Boolean,
    canMakeActive: Boolean,
    canPaste: Boolean,
    canReset: Boolean,
    canCompare: Boolean,
    compared: Boolean,
    canRename: Boolean,
    canRead: Boolean,
    onEdit: () -> Unit,
    onMakeActive: () -> Unit,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onReset: () -> Unit,
    onCompare: () -> Unit,
    onRename: () -> Unit,
    onRead: () -> Unit,
    title: String = "Slot actions",
    /** Narrow (phone): labels may wrap, and there is no compare button (the slot list has the eye). */
    narrow: Boolean = false,
) {
    val lines = if (narrow) 3 else 1
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SmText(title, size = if (narrow) 16.sp else 12.5.sp, weight = FontWeight.SemiBold, maxLines = lines + 1)
        val pair: @Composable (@Composable RowScope.() -> Unit) -> Unit = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), content = it)
        }
        val key: @Composable RowScope.(String, () -> Unit, Boolean, ImageVector, SmButtonKind) -> Unit = { text, onClick, enabled, icon, kind ->
            SmButton(text, onClick, Modifier.weight(1f), kind = kind, enabled = enabled, icon = icon, horizontalPadding = 4.dp, maxLines = lines)
        }
        pair {
            key("Edit in EQ editor", onEdit, canEdit, Icons.Rounded.Tune, SmButtonKind.Tonal)
            key("Make active", onMakeActive, canMakeActive, Icons.Rounded.PlayCircleOutline, SmButtonKind.Plain)
        }
        pair {
            key("Copy EQ", onCopy, canEdit, Icons.Rounded.ContentCopy, SmButtonKind.Plain)
            key("Paste EQ", onPaste, canPaste, Icons.Rounded.ContentPaste, SmButtonKind.Plain)
        }
        pair {
            key("Reset to flat", onReset, canReset, Icons.Rounded.RestartAlt, SmButtonKind.Plain)
            if (narrow) key("Rename", onRename, canRename, Icons.Rounded.Edit, SmButtonKind.Plain)
            else key(if (compared) "Stop comparing" else "Compare slot", onCompare, canCompare, Icons.Rounded.Compare, SmButtonKind.Plain)
        }
        pair {
            if (!narrow) key("Rename", onRename, canRename, Icons.Rounded.Edit, SmButtonKind.Plain)
            key("Read slot", onRead, canRead, Icons.Rounded.Refresh, SmButtonKind.Plain)
        }
    }
}

@Composable
fun DevicePlanDialog(
    planUi: SharedPlanUi,
    model: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    onEdit: (() -> Unit)? = null,
) {
    val t = LocalSmTokens.current
    val p = planUi.plan
    var name by remember(planUi) { mutableStateOf("") }
    val valid = name.isEmpty() || p.naming?.accepts(name) == true
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
                contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                SmText(planHeading(p.exact, model), size = 16.sp, weight = FontWeight.SemiBold)
                SmText(
                    "${planUi.label} \u2192 ${planUi.slotName} on ${planUi.deviceTitle.ifBlank { model }}",
                    color = t.tx2, size = 12.5.sp, maxLines = 2,
                )
                SmText(planSummary(p.rmsDb, p.maxDb, p.maxAtHz), size = 13.sp)
                planUi.note?.let { SmText(it, color = t.tx2, size = 12.sp, maxLines = 3) }
                if (p.freqs.isNotEmpty() && p.deviceDb.isNotEmpty()) {
                    SharedDeviceChart(
                        freqs = p.freqs,
                        lines = listOf(
                            DeviceCurveLine(p.originalDb, t.tx2, dashed = true, width = 1.8.dp, label = "Your EQ"),
                            DeviceCurveLine(p.deviceDb, t.acText, width = 2.4.dp, label = "On device"),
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
                p.naming?.let { rule ->
                    val title = if (rule.kind == "local") "Name in SquigMatch" else "Name on device"
                    SmLabelled("$title (leave blank to keep the current name)") {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SmField(name, { name = it }, Modifier.weight(1f), mono = false, align = TextAlign.Start, label = title)
                            if (rule.suggestion.isNotEmpty() && rule.accepts(rule.suggestion)) {
                                SmButton("Suggest", { name = rule.suggestion }, kind = SmButtonKind.Tonal)
                            }
                        }
                    }
                    SmText(if (valid) rule.advice else "Check the name. ${rule.advice}. Use single spaces only.",
                        color = if (valid) t.tx2 else t.warn, size = 12.sp)
                }
                if (onEdit != null) SmButton("Edit in editor", onEdit)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    SmButton("Cancel", onDismiss)
                    Spacer(Modifier.width(8.dp))
                    SmButton("Write to ${planUi.slotName}", { onConfirm(name) }, enabled = valid, kind = SmButtonKind.Primary, icon = Icons.Rounded.Download)
                }
            }
        }
    }
}

@Composable
fun DeviceOutcomeDialog(outcome: SharedDeviceOutcome, onDismiss: () -> Unit, onRestore: () -> Unit = {}) {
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
                    SmText(outcome.title, size = 16.sp, weight = FontWeight.SemiBold, maxLines = 3)
                }
                if (outcome.detail.isNotBlank()) SmText(outcome.detail, color = t.tx2, size = LocalSmDensity.current.small, maxLines = 10)
                outcome.diffs.take(5).forEach { SmText("\u2022 $it", color = t.tx2, size = LocalSmDensity.current.small, maxLines = 2) }
                outcome.warnings.take(5).forEach { SmText("\u2022 $it", color = t.tx2, size = LocalSmDensity.current.small, maxLines = 2) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    // with a slot left half written, putting it back is the thing to do
                    if (outcome.restorePath != null) {
                        SmButton("Done", onDismiss)
                        Spacer(Modifier.width(8.dp))
                        SmButton(outcome.restoreLabel, onRestore, kind = SmButtonKind.Primary, icon = Icons.Rounded.SettingsBackupRestore)
                    } else SmButton("Done", onDismiss, kind = SmButtonKind.Primary)
                }
            }
        }
    }
}

@Composable
fun DeviceAskDialog(ask: SharedDeviceAsk.Reset, slotName: String, deviceName: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val t = LocalSmTokens.current
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 420.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                SmText("Reset $slotName on $deviceName to flat?", size = 16.sp, weight = FontWeight.SemiBold, maxLines = 3)
                SmText("A backup is saved before writing.", color = t.tx2, size = 12.5.sp, maxLines = 4)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    SmButton("Cancel", onDismiss)
                    Spacer(Modifier.width(8.dp))
                    SmButton("Preview flat", onConfirm, kind = SmButtonKind.Primary)
                }
            }
        }
    }
}

private fun backupDate(saved: String, nowIso: String): String =
    stampText(saved, nowIso).let { if (it.length == 5) "Today $it" else it }

/** The device's backups, newest first: which slot, when, and what is in it. */
@Composable
fun DeviceRestoreDialog(
    ask: SharedDeviceAsk.Restore,
    nowIso: String,
    onSelect: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val t = LocalSmTokens.current
    val chosen = ask.backups.firstOrNull { it.path == ask.selected }
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 500.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                SmText("Restore a backup to ${ask.deviceName}", size = 16.sp, weight = FontWeight.SemiBold, maxLines = 2)
                if (ask.backups.isEmpty()) {
                    SmText("There are no backups of this device yet. One is saved before every write.", color = t.tx2, size = 12.5.sp, maxLines = 4)
                } else {
                    SmText("What the slot holds now is saved first.", color = t.tx2, size = 12.5.sp, maxLines = 3)
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        ask.backups.forEach { b ->
                            val sel = b.path == ask.selected
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = LocalSmDensity.current.target).clip(RoundedCornerShape(9.dp)).background(t.s2)
                                    .border(1.dp, if (sel) t.acText else Color.Transparent, RoundedCornerShape(9.dp))
                                    .selectable(selected = sel, role = Role.RadioButton) { onSelect(b.path) }
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                            ) {
                                Box(Modifier.size(15.dp).border(if (sel) 4.5.dp else 1.5.dp, if (sel) t.acText else t.tx2, CircleShape))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                    SmText(
                                        "${b.slotName} \u00b7 ${backupDate(b.saved, nowIso)}" +
                                            if (b.kind == "restore") " \u00b7 replaced by a restore" else "",
                                        size = 12.5.sp, weight = FontWeight.SemiBold, maxLines = 2,
                                    )
                                    SmText(b.summary, color = t.tx2, size = LocalSmDensity.current.small, maxLines = 3)
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    SmButton("Cancel", onDismiss)
                    if (chosen != null) {
                        Spacer(Modifier.width(8.dp))
                        SmButton("Restore to ${chosen.slotName}", onConfirm, kind = SmButtonKind.Primary)
                    }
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
                SmText("This name is saved in SquigMatch only. The name on the device stays the same.", size = 13.sp)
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

internal suspend fun saveDump(files: FilePicker, text: String): String? = try {
    val result = files.saveText("SquigMatch-dump.txt", text, listOf("txt"))
    (result as? SaveResult.Failed)?.message
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (e: Exception) {
    e.message ?: "File picker unavailable."
}

@Composable
fun DeviceDumpDialog(text: String, onCopy: () -> Unit, onDismiss: () -> Unit) {
    val files = LocalPlatformServices.current.files
    val scope = rememberCoroutineScope()
    var failure by remember(text) { mutableStateOf<String?>(null) }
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
                failure?.let { SmText("Could not save dump. $it", color = t.bad) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    SmButton("Save", {
                        scope.launch {
                            failure = saveDump(files, text)
                        }
                    })
                    SmButton("Copy", onCopy, icon = Icons.Rounded.ContentCopy)
                    Spacer(Modifier.width(8.dp))
                    SmButton("Close", onDismiss, kind = SmButtonKind.Primary)
                }
            }
        }
    }
}
