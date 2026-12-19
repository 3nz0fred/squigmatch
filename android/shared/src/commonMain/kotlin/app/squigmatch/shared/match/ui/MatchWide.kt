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
import androidx.compose.material.icons.rounded.Bookmarks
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

/** The space between the panes, and from the window's edge (Reference design 2: 10). */
private val Gap = 10.dp

/**
 * The Match page with desktop sizing (Reference design 2, desktop): the same cards as the phone page, in panes side by side.
 * Left: 1 Source, the swap and 2 Target. Middle: the result at a glance with Fit EQ, then the chart, error tiles and filters.
 * Right: the library, profiles and converter tools, 3 Fit settings and 4 Shape the target. Under them the output bar:
 * export to a file or the clipboard, and the disabled placeholders for what arrives in phase 7 (Equalizer APO, sending to a
 * device, A/B listening). The kind (IEMs or Headphones) is the window's tabs, the status the title bar's, so neither is here.
 * [message] is the latest thing the app said (the view models' messages); it shows at the end of the output bar.
 */
@Composable
internal fun MatchWidePage(vm: MatchViewModel, slots: MatchResultSlots, message: String?, modifier: Modifier = Modifier) {
    key(vm) {
        val engine = vm.state
        val colors = matchChartColors()
        var profiles by remember { mutableStateOf(false) }
        BoxWithConstraints(modifier.fillMaxSize()) {
            val side = (maxWidth * 0.26f).coerceIn(300.dp, 400.dp)
            val chartHeight = (maxHeight * 0.46f).coerceIn(260.dp, 520.dp)
            Column(Modifier.fillMaxSize().padding(start = Gap, end = Gap, bottom = Gap), Arrangement.spacedBy(Gap)) {
                Row(Modifier.weight(1f).fillMaxWidth(), Arrangement.spacedBy(Gap)) {
                    if (engine == null) StartingPane(vm, Modifier.weight(1f).fillMaxHeight())
                    else {
                        SmPane(Modifier.width(side).fillMaxHeight(), contentPadding = 0.dp) {
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), Arrangement.spacedBy(12.dp)) {
                                SideBlock(Side.Source, 1, vm, engine, colors.source)
                                SmSwapRow(vm::swap)
                                SideBlock(Side.Target, 2, vm, engine, colors.target)
                            }
                        }
                        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), Arrangement.spacedBy(Gap)) {
                            if (vm.firstRun) GuideCard()
                            SummaryCard(vm, engine, progress = true, wide = true)
                            if (vm.hasResult) ResultCard(vm, engine, slots = slots, chartHeight = chartHeight, startExpanded = true)
                        }
                        Column(Modifier.width(side).fillMaxHeight().verticalScroll(rememberScrollState()), Arrangement.spacedBy(Gap)) {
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

/** Before the engine has answered: what it is doing, or what went wrong. */
@Composable
private fun StartingPane(vm: MatchViewModel, modifier: Modifier) {
    val t = LocalSmTokens.current
    SmPane(modifier, contentPadding = 24.dp, spacing = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (vm.error == null) CircularProgressIndicator(Modifier.height(28.dp).width(28.dp), color = t.acText, strokeWidth = 3.dp)
            SmText(vm.error ?: vm.status, color = if (vm.error != null) t.bad else t.tx, maxLines = 4)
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
            SmButton("Re-index", vm::reindex, enabled = vm.indexReady, icon = Icons.Rounded.Refresh, tooltip = "Download the index again")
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
        FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            SmText("Output", color = t.tx2, weight = FontWeight.SemiBold)
            SmButton("Push to Equalizer APO", {}, enabled = false, kind = SmButtonKind.Primary, icon = Icons.Rounded.DesktopWindows, tooltip = PHASE7)
            SmButton("Send to device", {}, enabled = false, icon = Icons.Rounded.Send, tooltip = PHASE7)
            Box(Modifier.width(1.dp).height(28.dp).background(t.line2))
            SmText("Export", color = t.tx2, weight = FontWeight.SemiBold)
            if (formats.isEmpty()) SmText("after a fit", color = t.tx2)
            else SmSegmented(formats.map { shortFormatLabel(it.key, it.label) }, formats.indexOfFirst { it.key == vm.exportFormat }.coerceAtLeast(0), { vm.chooseExportFormat(formats[it].key) }, enabled = ready)
            SmButton("Save\u2026", { vm.save() }, enabled = ready, icon = Icons.Rounded.Save, tooltip = "Save the EQ to a file: " + (formats.firstOrNull { it.key == vm.exportFormat }?.label ?: "pick a format"))
            SmButton(null, { vm.copy() }, enabled = ready, icon = Icons.Rounded.ContentCopy, tooltip = "Copy the EQ to the clipboard", contentDescription = "Copy to the clipboard")
            Box(Modifier.width(1.dp).height(28.dp).background(t.line2))
            SmText("Listen", color = t.tx2, weight = FontWeight.SemiBold)
            SmButton(null, {}, enabled = false, icon = Icons.Rounded.PlayArrow, tooltip = PHASE7, contentDescription = "Listen to the EQ")
            Box { SmSegmented(listOf("Original", "EQ", "Difference"), 1, {}, enabled = false); SmTooltipLayer(PHASE7) }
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
