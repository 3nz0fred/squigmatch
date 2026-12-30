package app.squigmatch.shared.eq.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import app.squigmatch.shared.chart.ChartData
import app.squigmatch.shared.ui.components.LocalSmInDialog
import app.squigmatch.shared.ui.components.SmField
import app.squigmatch.shared.ui.components.SmSwitch
import kotlinx.coroutines.delay
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.eq.EQ_BAND_TYPES
import app.squigmatch.shared.eq.EQ_PREAMP_MAX
import app.squigmatch.shared.eq.EQ_PREAMP_MIN
import app.squigmatch.shared.eq.SharedEqEditorUi
import app.squigmatch.shared.eq.SharedEqEditorViewModel
import app.squigmatch.shared.eq.EQ_MAX_BANDS
import app.squigmatch.shared.eq.eqInkForArgb
import app.squigmatch.shared.eq.eqShapeName
import app.squigmatch.shared.eq.toOutputDocument
import app.squigmatch.shared.match.fileStem
import app.squigmatch.shared.match.ui.MatchLayout
import app.squigmatch.shared.match.ui.listenTooltip
import app.squigmatch.shared.match.ui.matchChartColors
import app.squigmatch.shared.match.ui.matchLayoutFor
import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.platform.OpenResult
import app.squigmatch.shared.platform.SaveResult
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
import app.squigmatch.shared.ui.components.SmTooltipLayer
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import kotlinx.coroutines.launch
import java.util.Locale

private val Gap = 10.dp

/** The two side panes hold many rows: a little lower than the desktop's usual, so that all of them show at 1366x768. */
private val SideDensity = SmDensity.Desktop.let {
    SmDensity(it.name, 28.dp, 28.dp, it.radius, it.body, it.small, it.icon, it.switchWidth, it.switchHeight, it.sliderThumb, it.knob)
}

@Composable
fun SharedEqEditorScreen(
    vm: SharedEqEditorViewModel,
    onSettings: (() -> Unit)? = null,
    onSendToDevice: (() -> Unit)? = null,
    onPushApo: ((EqDocument, String) -> Unit)? = null,
    onToggleListen: ((EqDocument) -> Unit)? = null,
    listenPlaying: Boolean = false,
    listenLevelMatched: Boolean = true,
    listenMode: String = "eq",
    onListenMode: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
    layout: MatchLayout = matchLayoutFor(),
    /** The current match's curves for "Show pair"; null when there is no match. */
    pair: ChartData? = null,
    /** The Send button's words ("Send to KA15" with a connected device). */
    sendLabel: String = "Send to device",
    onOpenPresets: (() -> Unit)? = null,
    /** Saves this EQ to the preset library under the name the user typed. */
    onSavePreset: ((EqDocument, String) -> Unit)? = null,
    /** The fits "My fit" offers (none: it is greyed out). */
    fits: List<EqFitChoice> = emptyList(),
    /** What the device "Send" goes to takes; null: the limit in force. */
    sendMaxBands: Int? = null,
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
            when (val r = services.files.saveText(file.name, file.text, listOf("txt"))) {
                SaveResult.Saved -> vm.say("Saved ${file.name}.")
                is SaveResult.Failed -> vm.say("${file.name} wasn't saved: ${r.message}")
                SaveResult.Cancelled -> Unit
            }
        }
    }

    // the PC app may have changed the schemes since the editor was last open
    LaunchedEffect(vm) { vm.loadColours() }

    // a message makes way again; the peak and clipping status stays beside it
    LaunchedEffect(ui.message) {
        val text = ui.message ?: return@LaunchedEffect
        delay(4_000L + 60L * text.length)
        vm.consumeMessage()
    }

    // sending is never blocked: the engine re-fits a longer EQ and shows the result before anything is written
    val refit = (sendMaxBands ?: ui.eq.limits.maxBands).takeIf { ui.eq.outputBands.size > it }
        ?.let { "The device takes $it bands: it will be re-fitted, and you see the result first." }
    if (layout == MatchLayout.Wide) {
        EqEditorWidePage(
            vm, ui, importFile, pasteClipboard, copyFormat, saveFormat, onSendToDevice,
            onPushApo, onToggleListen, listenPlaying, listenLevelMatched, listenMode, onListenMode, modifier,
            pair?.takeIf { it.src != null && it.tgt != null }, sendLabel, onOpenPresets, onSavePreset, fits, refit,
        )
    } else {
        EqEditorNarrowPage(
            vm, ui, importFile, pasteClipboard, copyFormat, saveFormat, onSettings, onSendToDevice, onPushApo,
            onToggleListen, listenPlaying, listenLevelMatched, listenMode, onListenMode, modifier, sendLabel,
            onOpenPresets, onSavePreset, fits, refit,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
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
    listenLevelMatched: Boolean,
    listenMode: String,
    onListenMode: ((String) -> Unit)?,
    modifier: Modifier,
    pair: ChartData?,
    sendLabel: String,
    onOpenPresets: (() -> Unit)?,
    onSavePreset: ((EqDocument, String) -> Unit)?,
    fits: List<EqFitChoice>,
    refit: String?,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val colors = matchChartColors()
    val bandColours = rememberBandColours(vm, ui)
    var showPair by rememberSaveable { mutableStateOf(true) }
    var saveName by remember { mutableStateOf<String?>(null) }
    var bandMenu by remember { mutableStateOf<BandMenuAt?>(null) }
    var menuOrigin by remember { mutableStateOf(Offset.Zero) }
    val openMenu: (Int, Offset) -> Unit = { i, at -> vm.select(i); bandMenu = BandMenuAt(i, at - menuOrigin) }
    // the graph first, what is in the side panes one frame later: all at once holds the window up when the tab opens
    var sides by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { withFrameNanos { }; sides = true }
    val hasOutput = ui.eq.outputBands.isNotEmpty()
    val modeKeys = listOf("orig", "eq", "diff")
    val modeIdx = modeKeys.indexOf(listenMode).let { if (it < 0) 1 else it }

    BoxWithConstraints(modifier.fillMaxSize().onGloballyPositioned { menuOrigin = it.positionInRoot() }) {
    val roomy = maxWidth >= 1300.dp
    Row(Modifier.fillMaxSize().padding(start = Gap, end = Gap, bottom = Gap), Arrangement.spacedBy(Gap)) {
        // ---- Left: start from, shape, tone; the whole height, so that nothing needs scrolling
        SmPane(Modifier.width(if (roomy) 296.dp else 264.dp).fillMaxHeight(), contentPadding = 10.dp) {
            if (sides) CompositionLocalProvider(LocalSmDensity provides SideDensity) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp)) {
                    EqStartBlock(vm, ui, fits, onOpenPresets, onImportFile, onPaste)
                    EqRule()
                    EqShapeBlock(vm, ui)
                    EqRule()
                    EqToneBlock(vm, ui)
                }
            }
        }

        Column(Modifier.weight(1f).fillMaxHeight(), Arrangement.spacedBy(Gap)) {
        // ---- Hero bar
        SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp) {
            val title: @Composable (Modifier) -> Unit = { mod ->
                Box(mod) {
                    Column {
                        SmText(ui.title, size = 16.sp, weight = FontWeight.SemiBold, maxLines = 1)
                        // said here, beside Undo, so that nothing on the page moves when it comes and goes
                        if (ui.replaced) SmText("Replaced your EQ", color = t.acText, weight = FontWeight.SemiBold, size = d.small, maxLines = 1)
                        else SmText(ui.subtitle, color = t.tx2, size = d.small, maxLines = 1)
                    }
                    SmTooltipLayer(ui.title)   // a long name is cut short
                }
            }
            val history: @Composable () -> Unit = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    SmButton("Undo", vm::undo, enabled = ui.canUndo, icon = Icons.AutoMirrored.Rounded.Undo, horizontalPadding = 8.dp)
                    SmButton("Redo", vm::redo, enabled = ui.canRedo, icon = Icons.AutoMirrored.Rounded.Redo, horizontalPadding = 8.dp)
                    SmButton("Reset all", vm::resetAll, icon = Icons.Rounded.RestartAlt, horizontalPadding = 8.dp, tooltip = "Flat bands, no shape or tone")
                    SmButton("Restore", vm::restore, enabled = ui.canRestore, icon = Icons.Rounded.History, horizontalPadding = 8.dp, tooltip = "Back to what you started from")
                }
            }
            val preamp: @Composable () -> Unit = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SmText("Preamp", color = t.tx2, size = d.small, weight = FontWeight.SemiBold)
                    SmRangeField(ui.eq.preamp, EQ_PREAMP_MIN..EQ_PREAMP_MAX, onCommit = vm::setPreamp, decimals = 1, unit = "dB", modifier = Modifier.width(84.dp))
                    SmText("Avoid clipping", size = d.small)
                    SmSwitch(ui.autoClip, vm::setAutoClip, contentDescription = "Avoid clipping switch")
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (maxWidth >= 880.dp) {
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                        title(Modifier.weight(1f))
                        history()
                        Box(Modifier.width(1.dp).height(28.dp).background(t.line2))
                        preamp()
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                            title(Modifier.weight(1f)); history()
                        }
                        preamp()
                    }
                }
            }
        }

        Row(Modifier.weight(1f).fillMaxWidth(), Arrangement.spacedBy(Gap)) {
            // Middle: Interactive chart + Knobs / Faders / Table strip
            SmPane(Modifier.weight(1f).fillMaxHeight(), contentPadding = 10.dp) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                // in the smallest window the graph keeps its height and this column scrolls instead
                val short = maxHeight < 500.dp
                Column(if (short) Modifier.fillMaxSize().verticalScroll(rememberScrollState()) else Modifier.fillMaxSize(), Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        FlowRow(Modifier.weight(1f), Arrangement.spacedBy(12.dp), Arrangement.spacedBy(2.dp)) {
                            EqLegend(ui, colors.post)
                            if (showPair && pair != null) {
                                LegendKey("Source + EQ", colors.target)
                                LegendKey("Target", colors.label, dashed = true)
                            }
                        }
                        SmText(if (pair != null) "Show pair" else "Show pair: no match yet", size = d.small, color = if (pair != null) t.tx else t.tx2)
                        SmSwitch(showPair && pair != null, { showPair = it }, enabled = pair != null, contentDescription = "Show pair switch")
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
                        modifier = if (short) Modifier.height(200.dp).fillMaxWidth() else Modifier.weight(1f).fillMaxWidth(),
                        pair = pair.takeIf { showPair },
                        onMenu = openMenu,
                    )
                    SmText(
                        "Drag a ball on the graph: left/right = frequency, up/down = gain, wheel = width (Q). Double-tap to add.",
                        Modifier.fillMaxWidth(), color = t.tx2, size = d.small, maxLines = 2,
                    )
                    FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp)) {
                        SmSegmented(listOf("Knobs", "Faders", "Table"), ui.viewMode, vm::setViewMode)
                        SmButton("Add band", vm::addBand, icon = Icons.Rounded.Add, horizontalPadding = 8.dp)
                        SmButton("Remove", vm::removeLastBand, enabled = ui.eq.bands.isNotEmpty(), icon = Icons.Rounded.Remove, horizontalPadding = 8.dp)
                        SmButton("Sort by freq", vm::sort, enabled = ui.eq.bands.size > 1, horizontalPadding = 8.dp)
                        EqWholeButtons(vm, ui.eq.bands.size)
                    }
                    when (ui.viewMode) {
                        0 -> EqKnobStrip(ui.eq.bands, ui.eq.selected, bandColours, vm::select, openMenu) { i, g -> vm.edit(i) { it.copy(gain = g) } }
                        2 -> Column(Modifier.height(if (roomy) 168.dp else 144.dp).verticalScroll(rememberScrollState())) {
                            EqEditableTable(ui.eq.bands, ui.eq.selected, bandColours, vm::select, vm::edit, vm::remove, openMenu)
                        }
                        else -> EqFaderStrip(
                            ui.eq.bands, ui.eq.selected, bandColours, vm::select, vm::beginEdit,
                            { i, g -> vm.edit(i) { it.copy(gain = g) } }, vm::endEdit, openMenu,
                        )
                    }
                }
                }
            }

            // Right: band controls, then save and share, then band colours
            SmPane(Modifier.width(284.dp).fillMaxHeight(), contentPadding = 10.dp) {
                if (sides) CompositionLocalProvider(LocalSmDensity provides SideDensity) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
                    val sel = ui.eq.selected
                    val band = ui.eq.band(sel)
                    if (band == null) {
                        SmStepHeader("Band controls")
                        SmText("Select a band on the graph or press Add band.", color = t.tx2, maxLines = 3)
                    } else {
                        val argb = bandColours.getOrElse(sel) { 0xFF60A5FAL }
                        val col = Color(argb)
                        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                            SmButton(null, { vm.select((sel - 1).coerceAtLeast(0)) }, enabled = sel > 0, icon = Icons.Rounded.ChevronLeft, contentDescription = "Previous band")
                            Box(Modifier.size(26.dp).background(col, CircleShape), contentAlignment = Alignment.Center) {
                                SmText("${sel + 1}", color = Color(eqInkForArgb(argb)), weight = FontWeight.Bold)
                            }
                            SmText("Band ${sel + 1} of ${ui.eq.bands.size}", Modifier.weight(1f), weight = FontWeight.SemiBold, size = 14.sp)
                            SmButton(null, { vm.select((sel + 1).coerceAtMost(ui.eq.bands.lastIndex)) }, enabled = sel < ui.eq.bands.lastIndex, icon = Icons.Rounded.ChevronRight, contentDescription = "Next band")
                        }
                        SmSegmented(
                            EQ_BAND_TYPES,
                            EQ_BAND_TYPES.indexOf(band.type).coerceAtLeast(0),
                            { idx -> vm.edit(sel) { it.copy(type = EQ_BAND_TYPES[idx]) } },
                            Modifier.fillMaxWidth(),
                            tooltips = EQ_BAND_TYPES.map(::eqShapeName),
                        )
                        EqSelectedBandKnobs(band, col) { change -> vm.edit(sel, change) }
                        SmSwitchRow("Bypass", !band.enabled, { off -> vm.edit(sel) { it.copy(enabled = !off) } })
                        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
                            SmButton("Duplicate band", { vm.duplicate(sel) }, Modifier.weight(1f), horizontalPadding = 4.dp)
                            SmButton("Delete band", { vm.remove(sel) }, Modifier.weight(1f), icon = Icons.Rounded.Delete, horizontalPadding = 4.dp)
                        }
                    }
                    EqRule()
                    EqSaveBlock(
                        ui, onCopyFormat, onSaveFormat,
                        onSaveAs = if (onSavePreset != null) ({ saveName = ui.title }) else null,
                    )
                    EqRule()
                    EqColoursBlock(vm, ui)
                }
                }
            }
        }

        // ---- Bottom output bar
        SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                SmButton(
                    "Push to APO",
                    { onPushApo?.invoke(ui.eq.toOutputDocument(), ui.title.ifBlank { "EQ editor" }) },
                    enabled = onPushApo != null && hasOutput,
                    kind = SmButtonKind.Primary,
                    icon = Icons.Rounded.DesktopWindows,
                    tooltip = if (onPushApo != null) "Push this EQ to Equalizer APO" else null,
                    horizontalPadding = 8.dp,
                )
                SmButton(
                    sendLabel, { onSendToDevice?.invoke() }, enabled = onSendToDevice != null,
                    icon = Icons.AutoMirrored.Rounded.Send, horizontalPadding = 8.dp,
                )
                Box(Modifier.width(1.dp).height(26.dp).background(t.line2))
                val clipping = ui.clippingDb > 0.05
                Icon(
                    if (clipping) Icons.Rounded.WarningAmber else Icons.Rounded.CheckCircle, null,
                    tint = if (clipping) t.warn else t.ok, modifier = Modifier.size(d.icon),
                )
                Column(Modifier.weight(1f)) {
                    SmText(peakStatus(ui), color = if (clipping) t.warn else t.tx, size = d.small, maxLines = 2)
                    if (onSendToDevice != null) refit?.let { SmText(it, size = d.small, maxLines = 2) }
                    ui.message?.let { SmText(it, color = t.tx2, size = d.small, maxLines = 2) }
                }
                app.squigmatch.shared.listen.SignalPicker()
                if (roomy) SmText("Listen", color = t.tx2, weight = FontWeight.SemiBold)
                EqPlayButton(ui, onToggleListen, listenPlaying, listenLevelMatched)
                SmSegmented(listOf("Original", "EQ", "Diff"), modeIdx, { onListenMode?.invoke(modeKeys[it]) }, enabled = onListenMode != null)
            }
        }
        }
    }
    }

    bandMenu?.let { at -> EqBandMenu(vm, ui, at) { bandMenu = null } }

    saveName?.let { initial ->
        EqSaveDialog(initial, onSave = { name -> onSavePreset?.invoke(ui.eq.toOutputDocument(), name); saveName = null }) { saveName = null }
    }
}

/** The preset library cannot take every band: say so; nothing is dropped for the user. */
private fun tooMany(over: Int): String = "$over ${if (over == 1) "band" else "bands"} too many: remove some"

@Composable
private fun EqRule() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(LocalSmTokens.current.line))
}

/** "Result" (the thick line), and the thin "Your bands" while the shape or tone makes them differ. */
@Composable
private fun EqLegend(ui: SharedEqEditorUi, colour: Color) {
    LegendKey("Result", colour)
    if (ui.eq.layerResult.bands.isNotEmpty()) LegendKey("Your bands", colour.copy(alpha = 0.7f), thin = true)
}

@Composable
private fun EqPlayButton(ui: SharedEqEditorUi, onToggleListen: ((EqDocument) -> Unit)?, playing: Boolean, levelMatched: Boolean) {
    SmButton(
        null,
        { onToggleListen?.invoke(ui.eq.toOutputDocument()) },
        enabled = onToggleListen != null && (playing || ui.eq.outputBands.isNotEmpty()),
        icon = if (playing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
        tooltip = if (playing) "Stop A/B preview" else listenTooltip(levelMatched),
        contentDescription = if (playing) "Stop A/B preview" else "Listen",
    )
}

/** The status that never gives way: the peak after the preamp, and whether it clips. */
fun peakStatus(ui: SharedEqEditorUi): String = when {
    ui.clippingDb > 0.05 -> String.format(Locale.US, "Clipping by %.1f dB: turn on Avoid clipping", ui.clippingDb)
    ui.eq.preamp < -0.05 -> String.format(Locale.US, "Peak %+.1f dB, preamp %.1f dB keeps it from clipping", ui.peakDb - ui.eq.preamp, ui.eq.preamp)
    else -> String.format(Locale.US, "Peak %.1f dB, no clipping", ui.peakDb)
}

@Composable
private fun LegendKey(label: String, colour: Color, dashed: Boolean = false, thin: Boolean = false) {
    val d = LocalSmDensity.current
    Row(Modifier.height(d.control), Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
        if (dashed) Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            repeat(2) { Box(Modifier.width(5.dp).height(2.dp).background(colour)) }
        } else Box(Modifier.width(12.dp).height(if (thin) 1.dp else 3.dp).background(colour, RoundedCornerShape(2.dp)))
        SmText(label, size = d.small)
    }
}

/** Save as preset, copy and save as a file: all carry the result (own bands, shape and tone). */
@Composable
private fun EqSaveBlock(
    ui: SharedEqEditorUi,
    onCopyFormat: (String) -> Unit,
    onSaveFormat: (String) -> Unit,
    onSaveAs: (() -> Unit)?,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val count = ui.eq.outputBands.size
    val over = count - EQ_MAX_BANDS   // the preset library holds no more than the editor
    SmStepHeader("Save and share")
    SmButton("Save as preset\u2026", { onSaveAs?.invoke() }, Modifier.fillMaxWidth(), enabled = onSaveAs != null && count > 0 && over <= 0, icon = Icons.Rounded.BookmarkAdd)
    if (over > 0) SmText(tooMany(over), color = t.warn, size = d.small, maxLines = 2)
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        SmText("Copy", Modifier.width(34.dp), color = t.tx2, size = d.small)
        SmButton("APO", { onCopyFormat("apo") }, Modifier.weight(1f), icon = Icons.Rounded.ContentCopy, horizontalPadding = 4.dp, contentDescription = "Copy APO")
        SmButton("AutoEQ", { onCopyFormat("autoeq") }, Modifier.weight(1f), icon = Icons.Rounded.ContentCopy, horizontalPadding = 4.dp, contentDescription = "Copy AutoEQ")
    }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        SmText("File", Modifier.width(34.dp), color = t.tx2, size = d.small)
        SmButton("APO\u2026", { onSaveFormat("apo") }, Modifier.weight(1f), horizontalPadding = 2.dp, contentDescription = "Save APO")
        SmButton("AutoEQ\u2026", { onSaveFormat("autoeq") }, Modifier.weight(1.25f), horizontalPadding = 2.dp, contentDescription = "Save AutoEQ")
        SmButton("Wavelet\u2026", { onSaveFormat("wavelet") }, Modifier.weight(1.35f), horizontalPadding = 2.dp, contentDescription = "Save Wavelet")
    }
}

@Composable
private fun EqColoursBlock(vm: SharedEqEditorViewModel, ui: SharedEqEditorUi) {
    val t = LocalSmTokens.current
    var editColours by remember { mutableStateOf(false) }
    if (editColours) EqColourEditor(vm, ui) { editColours = false }
    val half: @Composable (@Composable RowScope.() -> Unit) -> Unit = {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), content = it)
    }
    SmStepHeader("Band colours")
    // three to a row, two where the column is narrow: the name over its colours
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val perRow = if (maxWidth >= 240.dp) 3 else 2
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ui.colours.entries.toList().chunked(perRow).forEach { rowOf ->
                half {
                    rowOf.forEach { (name, stops) ->
                        val on = ui.colourScheme == name
                        val shape = RoundedCornerShape(8.dp)
                        Box(
                            Modifier.weight(1f).clip(shape).background(t.s2, shape)
                                .border(1.dp, if (on) t.acOutline else Color.Transparent, shape)
                                .clickable { vm.chooseScheme(name) },
                        ) {
                            Column(Modifier.padding(horizontal = 6.dp, vertical = 2.dp), Arrangement.spacedBy(1.dp)) {
                                SmText(name, size = 11.sp, weight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    stops.take(5).forEach { hex ->
                                        Box(Modifier.size(width = 9.dp, height = 4.dp).background(colourOf(hex), RoundedCornerShape(2.dp)))
                                    }
                                }
                            }
                            SmTooltipLayer(name)   // a long name is cut short on the button
                        }
                    }
                    repeat(perRow - rowOf.size) { Box(Modifier.weight(1f)) }
                }
            }
        }
    }
    SmButton("Edit colours\u2026", { editColours = true }, Modifier.fillMaxWidth(), icon = Icons.Rounded.Palette)
}

/** "Zero all gains" and "Clear all bands" (which asks first): each is one undo step. */
@Composable
private fun EqWholeButtons(vm: SharedEqEditorViewModel, bands: Int) {
    var asking by remember { mutableStateOf(false) }
    SmButton("Zero all gains", vm::flatten, enabled = bands > 0, horizontalPadding = 8.dp)
    SmButton("Clear all bands", { asking = true }, enabled = bands > 0, icon = Icons.Rounded.Delete, horizontalPadding = 8.dp)
    if (asking) Dialog(onDismissRequest = { asking = false }) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 400.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                SmText("Clear all bands?", size = 16.sp, weight = FontWeight.SemiBold)
                SmText("All bands are removed and the preamp goes to 0 dB. Undo brings them back.", maxLines = 4)
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp, Alignment.End)) {
                    SmButton("Cancel", { asking = false })
                    SmButton("Clear all", { asking = false; vm.clearAll() }, kind = SmButtonKind.Primary)
                }
            }
        }
    }
}

@Composable
private fun EqSaveDialog(initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initial) }
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 400.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                SmText("Save as preset", size = 16.sp, weight = FontWeight.SemiBold)
                SmField(
                    value = name, onValueChange = { name = it }, modifier = Modifier.fillMaxWidth(),
                    mono = false, align = TextAlign.Start, label = "Preset name",
                    onEnter = { if (name.isNotBlank()) onSave(name.trim()) },
                )
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp, Alignment.End)) {
                    SmButton("Cancel", onDismiss)
                    SmButton("Save", { onSave(name.trim()) }, kind = SmButtonKind.Primary, enabled = name.isNotBlank())
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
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
    onPushApo: ((EqDocument, String) -> Unit)?,
    onToggleListen: ((EqDocument) -> Unit)?,
    listenPlaying: Boolean,
    listenLevelMatched: Boolean,
    listenMode: String,
    onListenMode: ((String) -> Unit)?,
    modifier: Modifier,
    sendLabel: String,
    onOpenPresets: (() -> Unit)?,
    onSavePreset: ((EqDocument, String) -> Unit)?,
    fits: List<EqFitChoice>,
    refit: String?,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val colors = matchChartColors()
    val bandColours = rememberBandColours(vm, ui)
    var saveName by remember { mutableStateOf<String?>(null) }
    val block: @Composable (@Composable ColumnScope.() -> Unit) -> Unit = {
        SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 8.dp, content = it)
    }

    SmBackdrop(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            SmPhoneBar(
                if (ui.replaced) "Replaced your EQ" else "EQ editor", Modifier.statusBarsPadding(),
                actions = {
                    SmButton(null, vm::undo, enabled = ui.canUndo, icon = Icons.AutoMirrored.Rounded.Undo, contentDescription = "Undo")
                    SmButton(null, vm::redo, enabled = ui.canRedo, icon = Icons.AutoMirrored.Rounded.Redo, contentDescription = "Redo")
                    SmButton(null, vm::restore, enabled = ui.canRestore, icon = Icons.Rounded.History, contentDescription = "Restore")
                    if (onSettings != null) SmButton(null, onSettings, icon = Icons.Rounded.Settings, contentDescription = "Settings")
                },
            )
            // the graph stays on top while the rest scrolls
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), Arrangement.spacedBy(4.dp)) {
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
                    modifier = Modifier.fillMaxWidth().height(200.dp),
                )
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    EqLegend(ui, colors.post)
                }
                SmText(peakStatus(ui), color = if (ui.clippingDb > 0.05) t.warn else t.tx2, size = d.small, maxLines = 2)
                if (ui.fitting) EqFittingRow(vm::cancelFit)
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item("start") { block { EqStartBlock(vm, ui, fits, onOpenPresets, onImportFile, onPaste, showFitting = false) } }
                item("shape") { block { EqShapeBlock(vm, ui) } }
                item("tone") { block { EqToneBlock(vm, ui) } }
                item("strip") {
                    block {
                        SmStepHeader("Bands")
                        SmSegmented(listOf("Knobs", "Faders", "Table"), ui.viewMode, vm::setViewMode, Modifier.fillMaxWidth())
                        when (ui.viewMode) {
                            0 -> EqKnobStrip(ui.eq.bands, ui.eq.selected, bandColours, vm::select) { i, g -> vm.edit(i) { it.copy(gain = g) } }
                            2 -> EqEditableTable(ui.eq.bands, ui.eq.selected, bandColours, vm::select, vm::edit, vm::remove)
                            else -> EqFaderStrip(
                                ui.eq.bands, ui.eq.selected, bandColours, vm::select, vm::beginEdit,
                                { i, g -> vm.edit(i) { it.copy(gain = g) } }, vm::endEdit,
                            )
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SmButton("Add band", vm::addBand, icon = Icons.Rounded.Add, horizontalPadding = 8.dp)
                            EqWholeButtons(vm, ui.eq.bands.size)
                        }
                    }
                }
                val sel = ui.eq.selected
                val band = ui.eq.band(sel)
                if (band != null) {
                    item("selected") {
                        block {
                            SmStepHeader("Band ${sel + 1} \u00b7 ${eqShapeName(band.type)}")
                            SmSegmented(
                                EQ_BAND_TYPES,
                                EQ_BAND_TYPES.indexOf(band.type).coerceAtLeast(0),
                                { idx -> vm.edit(sel) { it.copy(type = EQ_BAND_TYPES[idx]) } },
                                Modifier.fillMaxWidth(),
                                tooltips = EQ_BAND_TYPES.map(::eqShapeName),
                            )
                            EqSelectedBandKnobs(band) { change -> vm.edit(sel, change) }
                            SmSwitchRow("Bypass", !band.enabled, { off -> vm.edit(sel) { it.copy(enabled = !off) } })
                            SmButton("Delete band", { vm.remove(sel) }, Modifier.fillMaxWidth(), icon = Icons.Rounded.Delete)
                        }
                    }
                }
                item("output") {
                    block {
                        SmStepHeader("Listen and send")
                        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                            SmText("Preamp", color = t.tx2, size = d.small, weight = FontWeight.SemiBold)
                            SmRangeField(ui.eq.preamp, EQ_PREAMP_MIN..EQ_PREAMP_MAX, onCommit = vm::setPreamp, decimals = 1, unit = "dB", modifier = Modifier.width(92.dp))
                            SmText("Avoid clipping", Modifier.weight(1f), size = d.small, maxLines = 2)
                            SmSwitch(ui.autoClip, vm::setAutoClip, contentDescription = "Avoid clipping switch")
                        }
                        if (onToggleListen != null) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                            EqPlayButton(ui, onToggleListen, listenPlaying, listenLevelMatched)
                            val keys = listOf("orig", "eq", "diff")
                            SmSegmented(
                                listOf("Original", "EQ", "Diff"), keys.indexOf(listenMode).let { if (it < 0) 1 else it },
                                { onListenMode?.invoke(keys[it]) }, Modifier.weight(1f), enabled = onListenMode != null,
                            )
                        }
                        if (onPushApo != null) SmButton(
                            "Push to APO", { onPushApo.invoke(ui.eq.toOutputDocument(), ui.title.ifBlank { "EQ editor" }) },
                            Modifier.fillMaxWidth(), kind = SmButtonKind.Primary, enabled = ui.eq.outputBands.isNotEmpty(), icon = Icons.Rounded.DesktopWindows,
                        )
                        if (onSendToDevice != null) SmButton(sendLabel, onSendToDevice, Modifier.fillMaxWidth(), icon = Icons.AutoMirrored.Rounded.Send)
                        if (onSendToDevice != null) refit?.let { SmText(it, color = t.tx2, size = d.small, maxLines = 3) }
                        ui.message?.let { SmText(it, color = t.tx2, size = d.small, maxLines = 3) }
                    }
                }
                item("save") {
                    block {
                        EqSaveBlock(ui, onCopyFormat, onSaveFormat, onSaveAs = if (onSavePreset != null) ({ saveName = ui.title }) else null)
                    }
                }
                item("colours") { block { EqColoursBlock(vm, ui) } }
            }
        }
    }
    saveName?.let { initial ->
        EqSaveDialog(initial, onSave = { name -> onSavePreset?.invoke(ui.eq.toOutputDocument(), name); saveName = null }) { saveName = null }
    }
}
