package app.squigmatch.shared.eq.ui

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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.eq.EQ_BAND_TYPES
import app.squigmatch.shared.eq.EQ_BUILTIN_SCHEMES
import app.squigmatch.shared.eq.EQ_PREAMP_MAX
import app.squigmatch.shared.eq.EQ_PREAMP_MIN
import app.squigmatch.shared.eq.SharedEqEditorUi
import app.squigmatch.shared.eq.SharedEqEditorViewModel
import app.squigmatch.shared.eq.eqBandColours
import app.squigmatch.shared.eq.eqInkForArgb
import app.squigmatch.shared.eq.eqShapeName
import app.squigmatch.shared.eq.toDocument
import app.squigmatch.shared.match.fileStem
import app.squigmatch.shared.match.ui.MatchLayout
import app.squigmatch.shared.match.ui.matchChartColors
import app.squigmatch.shared.match.ui.matchLayoutFor
import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.platform.OpenResult
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmPhoneBar
import app.squigmatch.shared.ui.components.SmRangeField
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmStepHeader
import app.squigmatch.shared.ui.components.SmSwitchRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import kotlinx.coroutines.launch
import java.util.Locale

private val Gap = 10.dp

@Composable
fun SharedEqEditorScreen(
    vm: SharedEqEditorViewModel,
    onSettings: (() -> Unit)? = null,
    onSendToDevice: (() -> Unit)? = null,
    onPushApo: ((EqDocument, String) -> Unit)? = null,
    onToggleListen: ((EqDocument) -> Unit)? = null,
    listenPlaying: Boolean = false,
    listenMode: String = "eq",
    onListenMode: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
    layout: MatchLayout = matchLayoutFor(),
) {
    val ui by vm.ui.collectAsState()
    val services = LocalPlatformServices.current
    val scope = rememberCoroutineScope()

    val importFile: () -> Unit = {
        scope.launch {
            when (val r = services.files.openText("Import EQ", listOf("txt"))) {
                is OpenResult.Picked -> vm.importFile(fileStem(r.value.name), r.value.text)
                is OpenResult.Failed -> vm.say(r.message)
                OpenResult.Cancelled -> Unit
            }
        }
    }
    val pasteClipboard: () -> Unit = {
        val text = services.clipboard.readText().orEmpty()
        vm.paste(text)
    }
    val copyFormat: (String) -> Unit = { fmt ->
        scope.launch {
            val file = vm.export(fmt) ?: return@launch
            services.clipboard.copyText(file.name, file.text)
            vm.say("Copied ${fmt.uppercase()} text to clipboard.")
        }
    }
    val saveFormat: (String) -> Unit = { fmt ->
        scope.launch {
            val file = vm.export(fmt) ?: return@launch
            val r = services.files.saveText(file.name, file.text, listOf("txt"))
            if (r.toString().contains("Saved")) vm.say("Saved ${file.name}.")
        }
    }

    if (layout == MatchLayout.Wide) {
        EqEditorWidePage(
            vm, ui, importFile, pasteClipboard, copyFormat, saveFormat, onSendToDevice,
            onPushApo, onToggleListen, listenPlaying, listenMode, onListenMode, modifier,
        )
    } else {
        EqEditorNarrowPage(vm, ui, importFile, pasteClipboard, copyFormat, saveFormat, onSettings, onSendToDevice, modifier)
    }
}

@Composable
private fun EqEditorWidePage(
    vm: SharedEqEditorViewModel,
    ui: SharedEqEditorUi,
    onImportFile: () -> Unit,
    onPaste: () -> Unit,
    onCopyFormat: (String) -> Unit,
    onSaveFormat: (String) -> Unit,
    onSendToDevice: (() -> Unit)?,
    onPushApo: ((EqDocument, String) -> Unit)?,
    onToggleListen: ((EqDocument) -> Unit)?,
    listenPlaying: Boolean,
    listenMode: String,
    onListenMode: ((String) -> Unit)?,
    modifier: Modifier,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val colors = matchChartColors()
    val bandColours = remember(ui.colourScheme, ui.eq.bands.size) { eqBandColours(ui.colourScheme, ui.eq.bands.size) }
    val previewBands = remember(ui.selectedShapes, ui.shapeAmount, ui.shapeReverse, ui.deviceBandCap, ui.deviceShelves) {
        vm.previewShapeBands()
    }
    var leftTab by remember { mutableStateOf(0) } // 0 = Shapes, 1 = Files, 2 = Colours

    Column(modifier.fillMaxSize().padding(start = Gap, end = Gap, bottom = Gap), Arrangement.spacedBy(Gap)) {
        // ---- Hero bar
        SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    SmText(ui.title, size = 16.sp, weight = FontWeight.SemiBold, maxLines = 1)
                    SmText(ui.subtitle, color = t.tx2, size = d.small, maxLines = 1)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    SmButton("Undo", vm::undo, enabled = ui.canUndo, icon = Icons.AutoMirrored.Rounded.Undo, horizontalPadding = 8.dp)
                    SmButton("Redo", vm::redo, enabled = ui.canRedo, icon = Icons.AutoMirrored.Rounded.Redo, horizontalPadding = 8.dp)
                    SmButton("Reset", vm::resetAll, icon = Icons.Rounded.RestartAlt, horizontalPadding = 8.dp)
                    SmButton("Restore", vm::restore, enabled = ui.canRestore, icon = Icons.Rounded.History, horizontalPadding = 8.dp)
                }
                Box(Modifier.width(1.dp).height(28.dp).background(t.line2))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SmText("Preamp", color = t.tx2, size = d.small, weight = FontWeight.SemiBold)
                    SmRangeField(ui.eq.preamp, EQ_PREAMP_MIN..EQ_PREAMP_MAX, onCommit = vm::setPreamp, decimals = 1, unit = "dB", modifier = Modifier.width(88.dp))
                    SmButton("Avoid clip", vm::avoidClipping, kind = SmButtonKind.Tonal, horizontalPadding = 8.dp)
                }
            }
        }

        // ---- 3-column body
        Row(Modifier.weight(1f).fillMaxWidth(), Arrangement.spacedBy(Gap)) {
            // Left: Shapes / Files / Colours
            SmPane(Modifier.width(268.dp).fillMaxHeight(), contentPadding = 10.dp, spacing = 8.dp) {
                SmSegmented(listOf("Shapes", "Files", "Colours"), leftTab, { leftTab = it }, Modifier.fillMaxWidth())
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                    when (leftTab) {
                        0 -> EqShapesPanel(vm, ui)
                        1 -> {
                            SmStepHeader("Import")
                            SmButton("Load IEM fit", { vm.loadFromFit("iem") }, Modifier.fillMaxWidth(), kind = SmButtonKind.Tonal)
                            SmButton("Load headphone fit", { vm.loadFromFit("headphone") }, Modifier.fillMaxWidth(), kind = SmButtonKind.Tonal)
                            SmButton("Import file…", onImportFile, Modifier.fillMaxWidth(), icon = Icons.Rounded.FileOpen)
                            SmButton("Paste clipboard", onPaste, Modifier.fillMaxWidth(), icon = Icons.Rounded.ContentPaste)
                            Box(Modifier.fillMaxWidth().height(1.dp).background(t.line))
                            SmStepHeader("Copy & export")
                            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
                                SmButton("Copy APO", { onCopyFormat("apo") }, Modifier.weight(1f), icon = Icons.Rounded.ContentCopy, horizontalPadding = 6.dp)
                                SmButton("Copy AutoEQ", { onCopyFormat("autoeq") }, Modifier.weight(1f), icon = Icons.Rounded.ContentCopy, horizontalPadding = 6.dp)
                            }
                            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
                                SmButton("Save APO…", { onSaveFormat("apo") }, Modifier.weight(1f), icon = Icons.Rounded.Save, horizontalPadding = 6.dp)
                                SmButton("Save AutoEQ…", { onSaveFormat("autoeq") }, Modifier.weight(1f), icon = Icons.Rounded.Save, horizontalPadding = 6.dp)
                            }
                            SmButton("Save Wavelet…", { onSaveFormat("wavelet") }, Modifier.fillMaxWidth(), icon = Icons.Rounded.Save)
                        }
                        else -> {
                            SmStepHeader("Band colours")
                            EQ_BUILTIN_SCHEMES.forEach { (name, stops) ->
                                val on = ui.colourScheme == name
                                val shape = RoundedCornerShape(8.dp)
                                Row(
                                    Modifier.fillMaxWidth().clip(shape).background(t.s2, shape)
                                        .border(1.dp, if (on) t.acOutline else Color.Transparent, shape)
                                        .clickable { vm.chooseScheme(name) }
                                        .padding(horizontal = 9.dp, vertical = 7.dp),
                                    Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
                                ) {
                                    SmText(name, Modifier.weight(1f), weight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                        stops.take(5).forEach { hex ->
                                            val rgb = hex.trimStart('#').toLong(16)
                                            Box(Modifier.size(width = 10.dp, height = 14.dp).background(Color(0xFF000000L or rgb), RoundedCornerShape(3.dp)))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Middle: Interactive chart + Knobs / Faders / Table strip
            SmPane(Modifier.weight(1f).fillMaxHeight(), contentPadding = 10.dp, spacing = 8.dp) {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    SmText("Parametric EQ", Modifier.weight(1f), weight = FontWeight.SemiBold, size = 13.5.sp)
                    SmButton("Add band", vm::addBand, icon = Icons.Rounded.Add, horizontalPadding = 8.dp)
                    SmButton("Remove", vm::removeLastBand, enabled = ui.eq.bands.isNotEmpty(), icon = Icons.Rounded.Remove, horizontalPadding = 8.dp)
                }
                EqResponseChart(
                    eq = ui.eq,
                    bandColours = bandColours,
                    colors = colors,
                    onSelect = vm::select,
                    onBeginDrag = vm::beginEdit,
                    onDragBand = { i, fc, g -> vm.edit(i) { it.copy(fc = fc, gain = g) } },
                    onEndDrag = vm::endEdit,
                    onAdjustQ = { i, q -> vm.edit(i) { it.copy(q = q) } },
                    onAddAt = vm::addAt,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    previewBands = previewBands,
                )
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    SmSegmented(listOf("Knobs", "Faders", "Table"), ui.viewMode, vm::setViewMode)
                    SmText("Drag a ball: X = freq, Y = gain, wheel = Q. Double-tap to add.", color = t.tx2, size = d.small, maxLines = 1)
                }
                when (ui.viewMode) {
                    0 -> EqKnobStrip(ui.eq.bands, ui.eq.selected, bandColours, vm::select) { i, g -> vm.edit(i) { it.copy(gain = g) } }
                    2 -> Column(Modifier.height(144.dp).verticalScroll(rememberScrollState())) {
                        EqEditableTable(ui.eq.bands, ui.eq.selected, bandColours, vm::select, vm::edit, vm::remove)
                    }
                    else -> EqFaderStrip(
                        ui.eq.bands, ui.eq.selected, bandColours, vm::select, vm::beginEdit,
                        { i, g -> vm.edit(i) { it.copy(gain = g) } }, vm::endEdit,
                    )
                }
            }

            // Right: Selected band controls
            SmPane(Modifier.width(304.dp).fillMaxHeight(), contentPadding = 10.dp, spacing = 10.dp) {
                SmStepHeader("Band controls")
                val sel = ui.eq.selected
                val band = ui.eq.band(sel)
                if (band == null) {
                    SmText("Select a band on the graph or press Add band.", color = t.tx2)
                } else {
                    val col = Color(bandColours.getOrElse(sel) { 0xFF60A5FAL })
                    val ink = Color(eqInkForArgb(bandColours.getOrElse(sel) { 0xFF60A5FAL }))
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        SmButton(null, { vm.select((sel - 1).coerceAtLeast(0)) }, enabled = sel > 0, icon = Icons.Rounded.ChevronLeft, contentDescription = "Previous band")
                        Box(Modifier.size(26.dp).background(col, CircleShape), contentAlignment = Alignment.Center) {
                            SmText("${sel + 1}", color = ink, weight = FontWeight.Bold)
                        }
                        SmText(eqShapeName(band.type), Modifier.weight(1f), weight = FontWeight.SemiBold, size = 14.sp)
                        SmButton(null, { vm.select((sel + 1).coerceAtMost(ui.eq.bands.lastIndex)) }, enabled = sel < ui.eq.bands.lastIndex, icon = Icons.Rounded.ChevronRight, contentDescription = "Next band")
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        SmText("Shape", color = t.tx2, size = d.small, weight = FontWeight.SemiBold)
                        SmSegmented(
                            EQ_BAND_TYPES,
                            EQ_BAND_TYPES.indexOf(band.type).coerceAtLeast(0),
                            { idx -> vm.edit(sel) { it.copy(type = EQ_BAND_TYPES[idx]) } },
                            Modifier.fillMaxWidth(),
                        )
                    }
                    EqSelectedBandKnobs(band) { change -> vm.edit(sel, change) }
                    SmSwitchRow("Bypass", !band.enabled, { off -> vm.edit(sel) { it.copy(enabled = !off) } }, hint = "Leave this band out of the EQ")
                    SmButton("Duplicate band", { vm.duplicate(sel) }, Modifier.fillMaxWidth())
                    SmButton("Delete this band", { vm.remove(sel) }, Modifier.fillMaxWidth(), icon = Icons.Rounded.Delete)
                    Box(Modifier.fillMaxWidth().height(1.dp).background(t.line))
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
                        SmButton("Sort by freq", vm::sort, Modifier.weight(1f))
                        SmButton("Flatten", vm::flatten, Modifier.weight(1f))
                    }
                }
            }
        }

        // ---- Bottom output bar
        SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp) {
            val modeKeys = listOf("orig", "eq", "diff")
            val modeIdx = modeKeys.indexOf(listenMode).let { if (it < 0) 1 else it }
            val hasBands = ui.eq.bands.isNotEmpty()
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                SmText("Output", color = t.tx2, weight = FontWeight.SemiBold)
                SmButton(
                    "Push to APO",
                    { onPushApo?.invoke(ui.eq.toDocument(), ui.title.ifBlank { "EQ editor" }) },
                    enabled = onPushApo != null && hasBands,
                    kind = SmButtonKind.Primary,
                    icon = Icons.Rounded.DesktopWindows,
                    tooltip = if (onPushApo != null) "Push this EQ to Equalizer APO" else null,
                    horizontalPadding = 8.dp,
                )
                SmButton("Send to device", { onSendToDevice?.invoke() }, enabled = onSendToDevice != null, icon = Icons.AutoMirrored.Rounded.Send, horizontalPadding = 8.dp)
                Box(Modifier.width(1.dp).height(26.dp).background(t.line2))
                val peak = ui.peakDb
                val clip = ui.clippingDb
                SmText(
                    ui.message ?: if (clip > 0.05) String.format(Locale.US, "Clipping +%.1f dB — press Avoid clip", clip) else String.format(Locale.US, "Peak %.1f dB · no clipping", peak),
                    Modifier.weight(1f),
                    color = if (clip > 0.05 && ui.message == null) t.warn else t.tx2,
                    size = d.small,
                    mono = true,
                    maxLines = 1,
                )
                SmText("Listen", color = t.tx2, weight = FontWeight.SemiBold)
                SmButton(
                    null,
                    { onToggleListen?.invoke(ui.eq.toDocument()) },
                    enabled = onToggleListen != null && (listenPlaying || hasBands),
                    icon = if (listenPlaying) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    tooltip = if (listenPlaying) "Stop A/B preview" else "Listen to the EQ (level-matched)",
                    contentDescription = if (listenPlaying) "Stop A/B preview" else "Listen",
                )
                SmSegmented(
                    listOf("Original", "EQ", "Diff"),
                    modeIdx,
                    { onListenMode?.invoke(modeKeys[it]) },
                    enabled = onListenMode != null,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun EqEditorNarrowPage(
    vm: SharedEqEditorViewModel,
    ui: SharedEqEditorUi,
    onImportFile: () -> Unit,
    onPaste: () -> Unit,
    onCopyFormat: (String) -> Unit,
    onSaveFormat: (String) -> Unit,
    onSettings: (() -> Unit)?,
    onSendToDevice: (() -> Unit)?,
    modifier: Modifier,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val colors = matchChartColors()
    val bandColours = remember(ui.colourScheme, ui.eq.bands.size) { eqBandColours(ui.colourScheme, ui.eq.bands.size) }
    val previewBands = remember(ui.selectedShapes, ui.shapeAmount, ui.shapeReverse, ui.deviceBandCap, ui.deviceShelves) {
        vm.previewShapeBands()
    }
    var shapesOpen by remember { mutableStateOf(false) }

    SmBackdrop(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            SmPhoneBar(
                "EQ editor", Modifier.statusBarsPadding(),
                actions = {
                    SmButton(null, vm::undo, enabled = ui.canUndo, icon = Icons.AutoMirrored.Rounded.Undo, contentDescription = "Undo")
                    SmButton(null, vm::redo, enabled = ui.canRedo, icon = Icons.AutoMirrored.Rounded.Redo, contentDescription = "Redo")
                    if (onSettings != null) SmButton(null, onSettings, icon = Icons.Rounded.Settings, contentDescription = "Settings")
                },
            )
            // Pinned graph at top (phase 5 phone requirement)
            Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                EqResponseChart(
                    eq = ui.eq,
                    bandColours = bandColours,
                    colors = colors,
                    onSelect = vm::select,
                    onBeginDrag = vm::beginEdit,
                    onDragBand = { i, fc, g -> vm.edit(i) { it.copy(fc = fc, gain = g) } },
                    onEndDrag = vm::endEdit,
                    onAdjustQ = { i, q -> vm.edit(i) { it.copy(q = q) } },
                    onAddAt = vm::addAt,
                    modifier = Modifier.fillMaxWidth().height(210.dp),
                    previewBands = previewBands,
                )
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item("actions") {
                    SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp, spacing = 8.dp) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SmButton("Shapes", { shapesOpen = true }, kind = SmButtonKind.Primary, horizontalPadding = 10.dp)
                            SmButton("Add", vm::addBand, icon = Icons.Rounded.Add, horizontalPadding = 8.dp)
                            SmButton("Avoid clip", vm::avoidClipping, kind = SmButtonKind.Tonal, horizontalPadding = 8.dp)
                            SmButton("Import", onImportFile, icon = Icons.Rounded.FileOpen, horizontalPadding = 8.dp)
                            SmButton("Paste", onPaste, icon = Icons.Rounded.ContentPaste, horizontalPadding = 8.dp)
                            if (onSendToDevice != null) SmButton("Send", onSendToDevice, icon = Icons.AutoMirrored.Rounded.Send, horizontalPadding = 8.dp)
                        }
                    }
                }
                item("strip") {
                    SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp, spacing = 8.dp) {
                        SmSegmented(listOf("Knobs", "Faders", "Table"), ui.viewMode, vm::setViewMode, Modifier.fillMaxWidth())
                        when (ui.viewMode) {
                            0 -> EqKnobStrip(ui.eq.bands, ui.eq.selected, bandColours, vm::select) { i, g -> vm.edit(i) { it.copy(gain = g) } }
                            2 -> EqEditableTable(ui.eq.bands, ui.eq.selected, bandColours, vm::select, vm::edit, vm::remove)
                            else -> EqFaderStrip(
                                ui.eq.bands, ui.eq.selected, bandColours, vm::select, vm::beginEdit,
                                { i, g -> vm.edit(i) { it.copy(gain = g) } }, vm::endEdit,
                            )
                        }
                    }
                }
                val sel = ui.eq.selected
                val band = ui.eq.band(sel)
                if (band != null) {
                    item("selected") {
                        SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 8.dp) {
                            SmStepHeader("Band ${sel + 1} · ${eqShapeName(band.type)}")
                            SmSegmented(
                                EQ_BAND_TYPES,
                                EQ_BAND_TYPES.indexOf(band.type).coerceAtLeast(0),
                                { idx -> vm.edit(sel) { it.copy(type = EQ_BAND_TYPES[idx]) } },
                                Modifier.fillMaxWidth(),
                            )
                            EqSelectedBandKnobs(band) { change -> vm.edit(sel, change) }
                            SmSwitchRow("Bypass", !band.enabled, { off -> vm.edit(sel) { it.copy(enabled = !off) } })
                            SmButton("Delete band", { vm.remove(sel) }, Modifier.fillMaxWidth(), icon = Icons.Rounded.Delete)
                        }
                    }
                }
                item("export") {
                    SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 8.dp) {
                        SmStepHeader("Export")
                        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
                            SmButton("Copy APO", { onCopyFormat("apo") }, Modifier.weight(1f))
                            SmButton("Save APO", { onSaveFormat("apo") }, Modifier.weight(1f))
                            SmButton("Wavelet", { onSaveFormat("wavelet") }, Modifier.weight(1f))
                        }
                        SmText(String.format(Locale.US, "Preamp %.1f dB · Peak %.1f dB", ui.eq.preamp, ui.peakDb), color = t.tx2, size = d.small, mono = true)
                    }
                }
            }
        }
        if (shapesOpen) {
            ModalBottomSheet(
                onDismissRequest = { shapesOpen = false },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = t.s1,
                contentColor = t.tx,
            ) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
                    SmStepHeader("Presets & shapes")
                    EqShapesPanel(vm, ui)
                }
            }
        }
    }
}
