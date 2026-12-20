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
import androidx.compose.material.icons.rounded.Send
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

// The output bar's waiting destinations: the full names (what a screen reader says, and the start of the tooltip) of the short visible labels.
// Each name starts with the visible label (WCAG 2.5.3, label in name).
internal const val PUSH_APO = "Push to APO \u2013 Equalizer APO"
internal const val SEND_DEVICE = "Send \u2013 to device"
internal const val EDIT_EQ = "Edit EQ \u2013 in the EQ editor"
internal const val SAVE_PRESET = "Save preset \u2013 as a preset"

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
            val chartHeight = (maxHeight * 0.42f).coerceIn(220.dp, 480.dp)
            Column(Modifier.fillMaxSize().padding(start = Gap, end = Gap, bottom = Gap), Arrangement.spacedBy(Gap)) {
                if (engine == null) StartingPane(vm, Modifier.weight(1f).fillMaxWidth())
                else {
                    HeroBand(vm, engine, colors)
                    Row(Modifier.weight(1f).fillMaxWidth(), Arrangement.spacedBy(Gap)) {
                        SmPane(Modifier.width(left).fillMaxHeight(), contentPadding = 0.dp) {
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), Arrangement.spacedBy(10.dp)) {
                                SmStepLabel(1, "Source: more")
                                SideMore(Side.Source, vm, engine)
                                Box(Modifier.fillMaxWidth().height(1.dp).background(LocalSmTokens.current.line))
                                SmStepLabel(2, "Target: more")
                                SideMore(Side.Target, vm, engine)
                            }
                        }
                        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), Arrangement.spacedBy(Gap)) {
                            if (vm.firstRun) GuideCard()
                            if (vm.hasResult) ResultCard(vm, engine, slots = slots, chartHeight = chartHeight, startExpanded = true)
                            else SmPane(Modifier.fillMaxWidth()) { SummaryFigure(engine) }
                        }
                        Column(Modifier.width(right).fillMaxHeight().verticalScroll(rememberScrollState()), Arrangement.spacedBy(Gap)) {
                            ToolsCard(vm, engine, slots, onProfiles = { profiles = true })
                            FitCard(vm, engine)
                            ShapeCard(engine, vm)
                        }
                    }
                }
                OutputBar(vm, message)
            }
            if (engine != null) BrowsePanel(vm, engine)
            vm.pendingImport?.let { ImportQuestion(vm, it) }
            if (profiles) ProfilesDialog(vm) { profiles = false }
        }
        }
    }
}

/** Reference design 2's hero: Source | swap | Target | the result | Fit, in one pane across the top. */
@Composable
private fun HeroBand(vm: MatchViewModel, engine: EngineState, colors: app.squigmatch.shared.chart.ChartColors) {
    val t = LocalSmTokens.current
    SmPane(Modifier.fillMaxWidth(), contentPadding = 14.dp) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(7.dp)) { SideTop(Side.Source, 1, vm, engine, colors.source, hero = true) }
            Box(Modifier.width(44.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
                SmButton(null, vm::swap, Modifier.size(40.dp), enabled = !vm.fitting, icon = Icons.Rounded.SwapHoriz, tooltip = "Swap source and target", contentDescription = "Swap source and target")
            }
            Column(Modifier.weight(1f), Arrangement.spacedBy(7.dp)) { SideTop(Side.Target, 2, vm, engine, colors.target, hero = true) }
            Column(
                Modifier.width(260.dp).fillMaxHeight().drawBehind { drawRect(t.line, androidx.compose.ui.geometry.Offset(0f, 0f), androidx.compose.ui.geometry.Size(density, size.height)) }.padding(start = 16.dp),
                Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            ) { SummaryFigure(engine) }
            Column(Modifier.width(210.dp).fillMaxHeight(), Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
                FitButton(vm, engine, Modifier.fillMaxWidth(), height = 48.dp)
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

/** The library (every model, your own and favourites), saved profiles, the rig converter and a fresh index. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolsCard(vm: MatchViewModel, engine: EngineState, slots: MatchResultSlots, onProfiles: () -> Unit) {
    SmPane(Modifier.fillMaxWidth(), spacing = 10.dp) {
        SmStepHeader("Library and profiles")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SmButton(
                "Library", { vm.openBrowse(Side.Source) }, enabled = vm.indexReady, icon = Icons.Rounded.VideoLibrary,
                tooltip = "Every ${engine.noun}: all, your own and favourites",
            )
            SmButton("Profiles\u2026", onProfiles, icon = Icons.Rounded.Bookmarks, tooltip = "Saved fit settings")
            SmButton("Re-index", vm::reindex, enabled = vm.canReindex, icon = Icons.Rounded.Refresh, tooltip = "Download the index again")
            // the 711 / 5128 converter is for IEM measurements only
            if (vm.kind == "iem") slots.loadConverter?.invoke(vm::refreshState)
        }
    }
}

/** What the app does with the fit: export it now, or (phase 7) apply it to the PC, send it to a device and listen to it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OutputBar(vm: MatchViewModel, message: String?) {
    val t = LocalSmTokens.current
    val ready = vm.canUseFit && vm.exportFormats.isNotEmpty()
    val formats = vm.exportFormats
    val shown = vm.error ?: vm.notice ?: message
    SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp) {
        FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            // one row at 1440 px: the placeholders have short names (the tooltip and the reader get the long ones), padded tight
            SmText("Output", color = t.tx2, weight = FontWeight.SemiBold)
            SmButton("Push to APO", {}, enabled = false, kind = SmButtonKind.Primary, icon = Icons.Rounded.DesktopWindows, horizontalPadding = 8.dp,
                tooltip = "$PUSH_APO ($PHASE7)", contentDescription = PUSH_APO)
            SmButton("Send", {}, enabled = false, icon = Icons.Rounded.Send, horizontalPadding = 8.dp,
                tooltip = "$SEND_DEVICE ($PHASE7)", contentDescription = SEND_DEVICE)
            SmButton("Edit EQ", {}, enabled = false, icon = Icons.Rounded.Tune, horizontalPadding = 8.dp,
                tooltip = "$EDIT_EQ ($PHASE5)", contentDescription = EDIT_EQ)
            SmButton("Save preset", {}, enabled = false, icon = Icons.Rounded.BookmarkAdd, horizontalPadding = 8.dp,
                tooltip = "$SAVE_PRESET ($PHASE7)", contentDescription = SAVE_PRESET)
            Box(Modifier.width(1.dp).height(28.dp).background(t.line2))
            SmText("Export", color = t.tx2, weight = FontWeight.SemiBold)
            if (formats.isEmpty()) SmText("after a fit", color = t.tx2)
            else SmSegmented(formats.map { shortFormatLabel(it.key, it.label) }, formats.indexOfFirst { it.key == vm.exportFormat }.coerceAtLeast(0), { vm.chooseExportFormat(formats[it].key) }, enabled = ready)
            SmButton("Save\u2026", { vm.save() }, enabled = ready, icon = Icons.Rounded.Save, tooltip = "Save the EQ to a file: " + (formats.firstOrNull { it.key == vm.exportFormat }?.label ?: "pick a format"), horizontalPadding = 8.dp)
            SmButton(null, { vm.copy() }, enabled = ready, icon = Icons.Rounded.ContentCopy, tooltip = "Copy the EQ to the clipboard", contentDescription = "Copy to the clipboard")
            Box(Modifier.width(1.dp).height(28.dp).background(t.line2))
            SmText("Listen", color = t.tx2, weight = FontWeight.SemiBold)
            SmButton(null, {}, enabled = false, icon = Icons.Rounded.PlayArrow, tooltip = PHASE7, contentDescription = "Listen to the EQ")
            Box(Modifier.semantics { stateDescription = PHASE7 }) { SmSegmented(listOf("Original", "EQ", "Difference"), 1, {}, enabled = false); SmTooltipLayer(PHASE7) }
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
    "apo" -> "ParametricEQ"
    "device" -> "Device PEQ"
    else -> label
}
