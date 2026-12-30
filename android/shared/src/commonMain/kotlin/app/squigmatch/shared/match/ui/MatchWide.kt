package app.squigmatch.shared.match.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import app.squigmatch.shared.match.sendToLabel
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.draw.drawBehind
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.Side
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens

/** The tooltip of the controls that wait for the editor tab. */
const val PHASE5 = "Phase 5"

// Output bar accessible names (WCAG 2.5.3 label-in-name).
internal const val PUSH_APO = "Push to Equalizer APO"
internal const val SEND_DEVICE = "Send to device"
internal const val EDIT_EQ = "Edit in EQ editor"
internal const val SAVE_PRESET = "Save as preset"

/** The space between the panes, and from the window's edge (Reference design 2: 10). */
private val Gap = 10.dp

/**
 * The Match page with desktop sizing (Reference design 2, desktop): the same cards as the phone page, arranged as the reference
 * does. A hero band across the top holds the match itself: 1 Source, the swap, 2 Target, the result at a glance and the Fit
 * and Send buttons. Under it three columns: 3 Measurement and 4 Shape the target, the result chart with its tiles and filters,
 * and 5 Fit settings. Under them the output bar. The sides' other choices (stack list, saved lists, variants, Every reviewer,
 * the target curve) are behind each side's More button in the hero. The kind (IEMs or Headphones)
 * is the window's tabs, the status the title bar's, so neither is here. [message] is the latest thing the app said (the view
 * models' messages); it shows at the end of the output bar.
 */
@Composable
internal fun MatchWidePage(vm: MatchViewModel, slots: MatchResultSlots, message: String?, modifier: Modifier = Modifier) {
    key(vm) {
        val engine = vm.state
        val colors = matchChartColors()
        var profiles by remember { mutableStateOf(false) }
        var targetCurvesOpen by remember { mutableStateOf(false) }
        BoxWithConstraints(modifier.fillMaxSize()) {
            val left = (maxWidth * 0.22f).coerceIn(280.dp, 340.dp)
            val right = (maxWidth * 0.24f).coerceIn(300.dp, 360.dp)
            val chartHeight = (maxHeight * 0.28f).coerceIn(210.dp, 380.dp)
            Column(Modifier.fillMaxSize().padding(start = Gap, end = Gap, bottom = Gap), Arrangement.spacedBy(Gap)) {
                if (engine == null) StartingPane(vm, Modifier.weight(1f).fillMaxWidth())
                else {
                    HeroBand(vm, engine, colors, onOpenTargetCurves = { vm.loadCurveList(); targetCurvesOpen = true })
                    Row(Modifier.weight(1f).fillMaxWidth(), Arrangement.spacedBy(Gap)) {
                        FillScrollColumn(Modifier.width(left).fillMaxHeight()) {
                            MeasurementCard(
                                vm, engine,
                                onLibrary = { vm.openBrowse(Side.Source) },
                                loadConverter = slots.loadConverter,
                                showReindex = true,
                            )
                            ShapeCard(engine, vm)
                        }
                        FillScrollColumn(Modifier.weight(1f).fillMaxHeight()) {
                            if (vm.firstRun) GuideCard()
                            if (vm.hasResult) ResultCard(vm, engine, slots = slots, chartHeight = chartHeight, startExpanded = false, compact = true)
                            else SmPane(Modifier.fillMaxWidth()) { SummaryFigure(engine, fitSeconds = vm.fitSeconds?.takeIf { !vm.fitting }) }
                        }
                        FillScrollColumn(Modifier.width(right).fillMaxHeight()) {
                            FitCard(
                                vm, engine,
                                step = 5,
                                headerTrailing = { SmButton("Profiles\u2026", { profiles = true }, icon = Icons.Rounded.Bookmarks, tooltip = "Saved fit settings") },
                            )
                        }
                    }
                }
                OutputBar(vm, slots, message)
            }
            if (engine != null) BrowsePanel(vm, engine)
            vm.pendingImport?.let { ImportQuestion(vm, it) }
            if (profiles) ProfilesDialog(vm) { profiles = false }
            if (targetCurvesOpen) TargetCurveDialog(vm) { targetCurvesOpen = false }
        }
    }
}

/**
 * A column that scrolls, whose last card is stretched down to the bottom when the cards are shorter than the column, so the
 * three columns end on the same line above the output bar.
 */
@Composable
private fun FillScrollColumn(modifier: Modifier, content: @Composable () -> Unit) {
    BoxWithConstraints(modifier) {
        val room = constraints.maxHeight
        Layout(content, Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) { cards, c ->
            val gap = Gap.roundToPx()
            val width = Constraints(minWidth = c.maxWidth, maxWidth = c.maxWidth)
            val head = cards.dropLast(1).map { it.measure(width) }
            val used = head.sumOf { it.height + gap }
            val last = cards.lastOrNull()?.measure(width.copy(minHeight = (room - used).coerceAtLeast(0)))
            val all = head + listOfNotNull(last)
            layout(c.maxWidth, used + (last?.height ?: 0)) {
                var y = 0
                all.forEach { it.placeRelative(0, y); y += it.height + gap }
            }
        }
    }
}

/**
 * Reference design 2's hero: Source | swap | Target | the result | Fit, in one pane across the top. Under 1300 dp the result
 * and Fit columns get narrower so the two sides keep their room.
 */
@Composable
private fun HeroBand(
    vm: MatchViewModel,
    engine: EngineState,
    colors: app.squigmatch.shared.chart.ChartColors,
    onOpenTargetCurves: () -> Unit,
) {
    val t = LocalSmTokens.current
    SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp) {
        BoxWithConstraints {
            val tight = maxWidth < 1300.dp
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f), Arrangement.spacedBy(5.dp)) { SideTop(Side.Source, 1, vm, engine, colors.source, hero = true) }
                SmButton(null, vm::swap, Modifier.size(34.dp).align(Alignment.CenterVertically), enabled = !vm.fitting, icon = Icons.Rounded.SwapHoriz, tooltip = "Swap source and target", contentDescription = "Swap source and target")
                Column(Modifier.weight(1f), Arrangement.spacedBy(5.dp)) { SideTop(Side.Target, 2, vm, engine, colors.target, hero = true, onOpenTargetCurves = onOpenTargetCurves) }
                Column(
                    Modifier.width(if (tight) 214.dp else 276.dp).align(Alignment.CenterVertically).heightIn(min = 108.dp)
                        .drawBehind { drawRect(t.line, androidx.compose.ui.geometry.Offset.Zero, androidx.compose.ui.geometry.Size(density, size.height)) }
                        .padding(start = 14.dp),
                    Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                ) { SummaryFigure(engine, fitSeconds = vm.fitSeconds?.takeIf { !vm.fitting }) }
                Column(Modifier.width(if (tight) 212.dp else 232.dp).align(Alignment.CenterVertically), Arrangement.spacedBy(6.dp)) {
                    FitButton(vm, engine, Modifier.fillMaxWidth(), height = 42.dp)
                    if (vm.fitting) {
                        val p = vm.fit
                        if (p.total > 0) LinearProgressIndicator(progress = { (p.bands.toFloat() / p.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = t.acText, trackColor = t.s3)
                        else LinearProgressIndicator(Modifier.fillMaxWidth(), color = t.acText, trackColor = t.s3)
                        SmText(if (p.total > 0) "band ${p.bands} of ${p.total}" else "Fitting\u2026", color = t.tx2, size = LocalSmDensity.current.small)
                    }
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
                        SmButton("Stop", vm::stopFit, enabled = vm.fitting, icon = Icons.Rounded.Stop, horizontalPadding = 8.dp)
                        SendButton(vm, engine, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** Send the fit on, naming the connected device while it is the selected one. */
@Composable
private fun SendButton(vm: MatchViewModel, engine: EngineState?, modifier: Modifier = Modifier) {
    SmButton(
        sendToLabel(engine?.connected, engine?.settings?.deviceConnected == true), { vm.sendToDevice() }, modifier,
        enabled = vm.canUseFit, icon = Icons.AutoMirrored.Rounded.Send, horizontalPadding = 8.dp,
    )
}

/** Before the engine has answered: what it is doing, or what went wrong. */
@Composable
private fun StartingPane(vm: MatchViewModel, modifier: Modifier) {
    val t = LocalSmTokens.current
    SmPane(modifier, contentPadding = 24.dp, spacing = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (vm.error == null) CircularProgressIndicator(Modifier.height(28.dp).width(28.dp), color = t.acText, strokeWidth = 3.dp)
            SmText(vm.error ?: vm.status, color = if (vm.error != null) t.bad else t.tx, maxLines = 4)
            if (vm.indexFailed) SmButton("Try again", vm::reindex)
        }
    }
}

/**
 * What the app does with the fit: apply it to the PC, send it to a device, export it and listen to it. Listen stays at the
 * right end; the rest wraps to a second line when it doesn't fit. Long labels are used when the window is wide enough.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OutputBar(vm: MatchViewModel, slots: MatchResultSlots, message: String?) {
    val t = LocalSmTokens.current
    val ready = vm.canUseFit && vm.exportFormats.isNotEmpty()
    val formats = vm.exportFormats
    val shown = vm.error ?: vm.notice ?: message
    val modeKeys = listOf("orig", "eq", "diff")
    val modeIdx = modeKeys.indexOf(slots.listenMode).let { if (it < 0) 1 else it }
    SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp) {
        BoxWithConstraints {
            val full = maxWidth >= 1800.dp
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(if (full) 8.dp else 3.dp), Alignment.CenterVertically) {
                FlowRow(Modifier.weight(1f), Arrangement.spacedBy(if (full) 8.dp else 3.dp), Arrangement.spacedBy(if (full) 8.dp else 3.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    SmText("Output", color = t.tx2, weight = FontWeight.SemiBold)
                    SmButton(
                        if (full) PUSH_APO else "Push to APO",
                        { slots.onPushApo?.invoke(vm) },
                        enabled = vm.canUseFit && slots.onPushApo != null,
                        kind = SmButtonKind.Primary,
                        icon = if (full) Icons.Rounded.DesktopWindows else null,
                        horizontalPadding = if (full) 8.dp else 5.dp,
                        tooltip = PUSH_APO,
                        contentDescription = PUSH_APO,
                    )
                    SendButton(vm, vm.state)
                    SmButton(
                        if (full) EDIT_EQ else "Edit EQ", { vm.editFit() }, enabled = vm.canUseFit, icon = if (full) Icons.Rounded.Tune else null,
                        horizontalPadding = if (full) 8.dp else 5.dp, tooltip = EDIT_EQ, contentDescription = EDIT_EQ,
                    )
                    SmButton(
                        if (full) SAVE_PRESET else "Save preset",
                        { slots.onSavePreset?.invoke(vm) },
                        enabled = vm.canUseFit && slots.onSavePreset != null,
                        icon = if (full) Icons.Rounded.BookmarkAdd else null,
                        horizontalPadding = if (full) 8.dp else 5.dp,
                        tooltip = SAVE_PRESET,
                        contentDescription = SAVE_PRESET,
                    )
                    Box(Modifier.width(1.dp).height(28.dp).background(t.line2))
                    SmText("Export", color = t.tx2, weight = FontWeight.SemiBold)
                    if (formats.isEmpty()) SmText("after a fit", color = t.tx2)
                    else SmSegmented(formats.map { shortFormatLabel(it.key, it.label) }, formats.indexOfFirst { it.key == vm.exportFormat }.coerceAtLeast(0), { vm.chooseExportFormat(formats[it].key) }, enabled = ready)
                    SmButton("Save\u2026", { vm.save() }, enabled = ready, icon = if (full) Icons.Rounded.Save else null, tooltip = "Save the EQ to a file: " + (formats.firstOrNull { it.key == vm.exportFormat }?.label ?: "pick a format"), horizontalPadding = if (full) 8.dp else 5.dp)
                    SmButton(null, { vm.copy() }, enabled = ready, icon = Icons.Rounded.ContentCopy, tooltip = "Copy the EQ to the clipboard", contentDescription = "Copy to the clipboard")
                    if (shown != null) SmText(shown, color = if (vm.error != null) t.bad else t.tx2, maxLines = 2)
                }
                Row(Modifier, Arrangement.spacedBy(if (full) 8.dp else 3.dp), Alignment.CenterVertically) {
                    SmText("Listen", color = t.tx2, weight = FontWeight.SemiBold)
                    SmButton(
                        null,
                        { slots.onToggleListen?.invoke(vm) },
                        enabled = vm.canUseFit && slots.onToggleListen != null,
                        icon = if (slots.listenPlaying) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                        tooltip = if (slots.listenPlaying) "Stop A/B preview" else listenTooltip(slots.listenLevelMatched),
                        contentDescription = if (slots.listenPlaying) "Stop A/B preview" else "Listen to the EQ",
                    )
                    SmSegmented(
                        listOf("Original", "EQ", "Difference"),
                        modeIdx,
                        { slots.onListenMode?.invoke(modeKeys[it]) },
                        enabled = slots.onListenMode != null,
                    )
                    app.squigmatch.shared.listen.SignalPicker()
                    if (slots.listenLevelMatched) SmText("level-matched", color = t.tx2, size = LocalSmDensity.current.small)
                }
            }
        }
    }
}

/** The format's name on the segmented switch: the engine's menu labels ("ParametricEQ: Poweramp, Equalizer APO, Peace") are too long for a row. */
internal fun shortFormatLabel(key: String, label: String): String = when (key) {
    "wavelet" -> "Wavelet"
    "wavelet-clone" -> "Wavelet clone"
    "apo" -> "APO"
    "device" -> "Device PEQ"
    else -> label
}

/** The Listen button's tooltip: "level-matched" only while that is on. */
fun listenTooltip(levelMatched: Boolean): String = "Listen to the EQ" + if (levelMatched) " (level-matched)" else ""
