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
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import app.squigmatch.shared.ui.components.SmStepLabel
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.VideoLibrary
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.Side
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmStepHeader
import app.squigmatch.shared.ui.components.SmSwapRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.components.SmTooltipLayer
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens

/** The tooltip of the controls that wait for the editor tab. */
const val PHASE5 = "Phase 5"

// Output bar accessible names (WCAG 2.5.3 label-in-name).
internal const val PUSH_APO = "Push to Equalizer APO"
internal const val SEND_DEVICE = "Send to device"
internal const val EDIT_EQ = "Edit in EQ editor"
internal const val SAVE_PRESET = "Save as preset"

/**
 * Where the last mouse press landed on the wide page (in the page's own coordinates), so a dropdown that does not take focus (the
 * hero's search hits) can close on a press outside itself. [seq] changes with every press.
 */
@androidx.compose.runtime.Stable
internal class PagePress {
    var seq by mutableStateOf(0)
        private set
    var at by mutableStateOf(androidx.compose.ui.geometry.Offset.Zero)
        private set
    fun press(position: androidx.compose.ui.geometry.Offset) { at = position; seq++ }
}

internal val LocalPagePress = androidx.compose.runtime.staticCompositionLocalOf<PagePress?> { null }

/** The space between the panes, and from the window's edge (Reference design 2: 10). */
private val Gap = 10.dp

/**
 * The Match page with desktop sizing (Reference design 2, desktop): the same cards as the phone page, arranged as the reference
 * does. A hero band across the top holds the match itself: 1 Source, the swap, 2 Target, the result at a glance and the Fit
 * button. Under it three columns: the sides' details (stack list, saved lists, variants, Every reviewer, the target curve), the
 * result chart with its tiles and filters, and the library and profile tools with 3 Fit settings and 4 Shape the target. Under
 * them the output bar: export to a file or the clipboard, and the disabled placeholders for what arrives later (the editor in
 * phase 5; applying to the PC, sending to a device, saving a preset and A/B listening in phase 7). The kind (IEMs or Headphones)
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
        val presses = remember { PagePress() }
        var origin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
        androidx.compose.runtime.CompositionLocalProvider(LocalPagePress provides presses) {
        BoxWithConstraints(
            modifier.fillMaxSize()
                .onGloballyPositioned { origin = it.positionInRoot() }
                // watches every press on the page without taking it (the initial pass), for the hero's search hits
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val e = awaitPointerEvent(PointerEventPass.Initial)
                            if (e.type == PointerEventType.Press) e.changes.firstOrNull()?.let { presses.press(origin + it.position) }
                        }
                    }
                },
        ) {
            val left = (maxWidth * 0.22f).coerceIn(280.dp, 340.dp)
            val right = (maxWidth * 0.24f).coerceIn(300.dp, 360.dp)
            val chartHeight = (maxHeight * 0.34f).coerceIn(220.dp, 380.dp)
            Column(Modifier.fillMaxSize().padding(start = Gap, end = Gap, bottom = Gap), Arrangement.spacedBy(Gap)) {
                if (engine == null) StartingPane(vm, Modifier.weight(1f).fillMaxWidth())
                else {
                    HeroBand(vm, engine, colors, onOpenTargetCurves = { vm.loadCurveList(); targetCurvesOpen = true })
                    Row(Modifier.weight(1f).fillMaxWidth(), Arrangement.spacedBy(Gap)) {
                        Column(Modifier.width(left).fillMaxHeight().verticalScroll(rememberScrollState()), Arrangement.spacedBy(Gap)) {
                            MeasurementCard(
                                vm, engine,
                                onLibrary = { vm.openBrowse(Side.Source) },
                                loadConverter = slots.loadConverter,
                                showReindex = true,
                            )
                            ShapeCard(engine, vm)
                            SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp, spacing = 6.dp) {
                                SmStepLabel(1, "Source: more")
                                SideMore(Side.Source, vm, engine)
                                Box(Modifier.fillMaxWidth().height(1.dp).background(LocalSmTokens.current.line))
                                SmStepLabel(2, "Target: more")
                                SideMore(Side.Target, vm, engine)
                            }
                        }
                        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), Arrangement.spacedBy(Gap)) {
                            if (vm.firstRun) GuideCard()
                            if (vm.hasResult) ResultCard(vm, engine, slots = slots, chartHeight = chartHeight, startExpanded = false, compact = true)
                            else SmPane(Modifier.fillMaxWidth()) { SummaryFigure(engine, fitSeconds = vm.fitSeconds?.takeIf { !vm.fitting }) }
                        }
                        Column(Modifier.width(right).fillMaxHeight().verticalScroll(rememberScrollState()), Arrangement.spacedBy(Gap)) {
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
}

/** Reference design 2's hero: Source | swap | Target | the result | Fit, in one pane across the top. */
@Composable
private fun HeroBand(
    vm: MatchViewModel,
    engine: EngineState,
    colors: app.squigmatch.shared.chart.ChartColors,
    onOpenTargetCurves: () -> Unit,
) {
    val t = LocalSmTokens.current
    SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) { SideTop(Side.Source, 1, vm, engine, colors.source, hero = true) }
            Box(Modifier.width(36.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
                SmButton(null, vm::swap, Modifier.size(34.dp), enabled = !vm.fitting, icon = Icons.Rounded.SwapHoriz, tooltip = "Swap source and target", contentDescription = "Swap source and target")
            }
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) { SideTop(Side.Target, 2, vm, engine, colors.target, hero = true, onOpenTargetCurves = onOpenTargetCurves) }
            Column(
                Modifier.width(276.dp).fillMaxHeight().drawBehind { drawRect(t.line, androidx.compose.ui.geometry.Offset(0f, 0f), androidx.compose.ui.geometry.Size(density, size.height)) }.padding(start = 14.dp),
                Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
            ) { SummaryFigure(engine, fitSeconds = vm.fitSeconds?.takeIf { !vm.fitting }) }
            Column(Modifier.width(184.dp).fillMaxHeight(), Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
                FitButton(vm, engine, Modifier.fillMaxWidth(), height = 42.dp)
                if (vm.fitting) {
                    val p = vm.fit
                    if (p.total > 0) LinearProgressIndicator(progress = { (p.bands.toFloat() / p.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = t.acText, trackColor = t.s3)
                    else LinearProgressIndicator(Modifier.fillMaxWidth(), color = t.acText, trackColor = t.s3)
                    SmText(if (p.total > 0) "band ${p.bands} of ${p.total}" else "Fitting\u2026", color = t.tx2, size = LocalSmDensity.current.small)
                }
                SmButton("Stop", vm::stopFit, Modifier.fillMaxWidth(), enabled = vm.fitting, icon = Icons.Rounded.Stop)
            }
        }
    }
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

/** What the app does with the fit: export it now, or (phase 7) apply it to the PC, send it to a device and listen to it. */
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
        FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            SmText("Output", color = t.tx2, weight = FontWeight.SemiBold)
            SmButton(
                "Push to APO",
                { slots.onPushApo?.invoke(vm) },
                enabled = vm.canUseFit && slots.onPushApo != null,
                kind = SmButtonKind.Primary,
                icon = Icons.Rounded.DesktopWindows,
                horizontalPadding = 8.dp,
                tooltip = PUSH_APO,
                contentDescription = PUSH_APO,
            )
            SmButton(
                "Send", { vm.sendToDevice() }, enabled = vm.canUseFit, icon = Icons.AutoMirrored.Rounded.Send,
                horizontalPadding = 8.dp, tooltip = SEND_DEVICE, contentDescription = SEND_DEVICE,
            )
            SmButton(
                "Edit EQ", { vm.editFit() }, enabled = vm.canUseFit, icon = Icons.Rounded.Tune,
                horizontalPadding = 8.dp, tooltip = EDIT_EQ, contentDescription = EDIT_EQ,
            )
            SmButton(
                "Save preset",
                { slots.onSavePreset?.invoke(vm) },
                enabled = vm.canUseFit && slots.onSavePreset != null,
                icon = Icons.Rounded.BookmarkAdd,
                horizontalPadding = 8.dp,
                tooltip = SAVE_PRESET,
                contentDescription = SAVE_PRESET,
            )
            Box(Modifier.width(1.dp).height(28.dp).background(t.line2))
            SmText("Export", color = t.tx2, weight = FontWeight.SemiBold)
            if (formats.isEmpty()) SmText("after a fit", color = t.tx2)
            else SmSegmented(formats.map { shortFormatLabel(it.key, it.label) }, formats.indexOfFirst { it.key == vm.exportFormat }.coerceAtLeast(0), { vm.chooseExportFormat(formats[it].key) }, enabled = ready)
            SmButton("Save\u2026", { vm.save() }, enabled = ready, icon = Icons.Rounded.Save, tooltip = "Save the EQ to a file: " + (formats.firstOrNull { it.key == vm.exportFormat }?.label ?: "pick a format"), horizontalPadding = 8.dp)
            SmButton(null, { vm.copy() }, enabled = ready, icon = Icons.Rounded.ContentCopy, tooltip = "Copy the EQ to the clipboard", contentDescription = "Copy to the clipboard")
            Box(Modifier.width(1.dp).height(28.dp).background(t.line2))
            SmText("Listen", color = t.tx2, weight = FontWeight.SemiBold)
            SmButton(
                null,
                { slots.onToggleListen?.invoke(vm) },
                enabled = vm.canUseFit && slots.onToggleListen != null,
                icon = if (slots.listenPlaying) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                tooltip = if (slots.listenPlaying) "Stop A/B preview" else "Listen to the EQ (level-matched)",
                contentDescription = if (slots.listenPlaying) "Stop A/B preview" else "Listen to the EQ",
            )
            SmSegmented(
                listOf("Original", "EQ", "Difference"),
                modeIdx,
                { slots.onListenMode?.invoke(modeKeys[it]) },
                enabled = slots.onListenMode != null,
            )
            if (shown != null) {
                SmText(
                    shown, Modifier.weight(1f), color = if (vm.error != null) t.bad else t.tx2, align = TextAlign.End, maxLines = 2,
                )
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
