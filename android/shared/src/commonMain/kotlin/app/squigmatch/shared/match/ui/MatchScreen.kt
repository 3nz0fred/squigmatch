package app.squigmatch.shared.match.ui

import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.Side
import app.squigmatch.shared.match.fitButtonLabel
import app.squigmatch.shared.match.sendLabel
import app.squigmatch.shared.match.thumbnailKeys
import app.squigmatch.shared.match.thumbnailPoints
import app.squigmatch.shared.match.thumbnailVisible

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import app.squigmatch.shared.ui.components.SmStepBadge
import app.squigmatch.shared.match.sendToLabel
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import app.squigmatch.shared.ui.components.SmChip
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.chart.ChartColors
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmDeviceChip
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmPhoneBar
import app.squigmatch.shared.ui.components.SmResultFigure
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmStepHeader
import app.squigmatch.shared.ui.components.SmSwapRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import kotlinx.coroutines.launch

/** The tooltip of every control whose feature arrives in phase 7 (applying EQ to the PC, sending to a device, A/B listening). */
const val PHASE7 = "Phase 7"

/**
 * How the Match page is laid out: [Narrow] is the phone's single scrolling column of cards with the floating Fit bar; [Wide] is the
 * desktop's panes side by side (Reference design 2, desktop): the two sides on the left, the result in the middle, the fit
 * settings on the right and an output bar under them. Both are made of the same cards.
 */
enum class MatchLayout { Narrow, Wide }

/** Wide with desktop sizing, narrow with phone sizing (Android's theme is always Phone). */
@Composable
fun matchLayoutFor(density: app.squigmatch.shared.ui.tokens.SmDensity = LocalSmDensity.current): MatchLayout =
    if (density.target < 48.dp) MatchLayout.Wide else MatchLayout.Narrow

/** The height of the one big action of a card (Fit EQ, Send): 56 dp on a phone, 44 dp with desktop sizing. */
internal val app.squigmatch.shared.ui.tokens.SmDensity.bigButton: androidx.compose.ui.unit.Dp get() = if (target >= 48.dp) 56.dp else 44.dp

/** The kinds the Match tab switches between: the engine's kind key and the label on the switch. */
val MATCH_KINDS = listOf("iem" to "IEMs", "headphone" to "Headphones")

/**
 * The Match tab on the shared design system (Reference design 2, phone layout): the kind and index status, one card with
 * 1 Source and 2 Target and the swap between them, the result and its big Fit EQ button, the chart, then 3 Fit settings
 * and 4 Shape the target, with Next steps and Export once there is a fit. Fit also floats above the tab bar. A finished fit
 * scrolls the page to the result.
 *
 * [iem] and [headphones] are the two kinds' view models; [kind] says which one the page shows ([onKind] switches). Each
 * kind keeps its own page and scroll position. The colours, the sizes and Flat or Glass come from the theme around it
 * (SmTheme: Phone density on Android). [onSettings] adds the gear in the bar (null leaves it out). The hand-offs to the other
 * tabs (Compare, the Editor, Send to device) and the snackbar messages are the view models' [MatchViewModel.events] and
 * [MatchViewModel.messages], which the app collects; [slots] hold the pieces only the platform has (A/B, the rig converter).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MatchScreen(
    iem: MatchViewModel,
    headphones: MatchViewModel,
    kind: String,
    onKind: (String) -> Unit,
    onSettings: (() -> Unit)?,
    modifier: Modifier = Modifier,
    slots: MatchResultSlots = MatchResultSlots(),
    layout: MatchLayout = matchLayoutFor(),
    /** The latest message the app showed (the view models' [MatchViewModel.messages]); the wide layout shows it in its output bar. */
    message: String? = null,
) {
    val iemList = rememberLazyListState()
    val headphoneList = rememberLazyListState()
    val vm = if (kind == "headphone") headphones else iem
    if (layout == MatchLayout.Wide) MatchWidePage(vm, slots, message, modifier)
    else MatchPage(vm, kind, onKind, if (kind == "headphone") headphoneList else iemList, onSettings, modifier, slots)
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun MatchPage(
    vm: MatchViewModel,
    kind: String,
    onKind: (String) -> Unit,
    listState: LazyListState,
    onSettings: (() -> Unit)?,
    modifier: Modifier,
    slots: MatchResultSlots,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val colors = matchChartColors()
    val engine = vm.state
    val chart = vm.chartData
    val hasResult = vm.hasResult
    val firstRun = vm.firstRun
    val showStatus = !vm.indexReady || vm.indexFailed
    var editingSide by remember { mutableStateOf<Side?>(null) }
    var menuOpen by remember { mutableStateOf(false) }

    // The page, top to bottom (the keys tell where the result starts, for the scroll after a fit).
    val keys = buildList {
        if (showStatus) add("status")
        if (engine != null) {
            if (firstRun) add("guide")
            add("pick"); add("summary")
            if (hasResult) add("chart")
            add("measure"); add("shape"); add("fit")
            if (hasResult) { add("next"); add("export") }
        }
    }
    val summaryAt = keys.indexOf("summary")
    val scrolledPastSummary by remember(summaryAt, listState) {
        derivedStateOf {
            summaryAt < 0 || listState.firstVisibleItemIndex > summaryAt
        }
    }
    val scope = rememberCoroutineScope()
    val scrollToResult: () -> Unit = {
        val at = keys.indexOf("summary")
        if (at >= 0) scope.launch { listState.animateScrollToItem(at) }
    }

    // A fit that has just finished: show its result.
    var wasFitting by remember { mutableStateOf(false) }
    LaunchedEffect(vm.fitting) {
        val resultAt = keys.indexOf("summary")
        if (wasFitting && !vm.fitting && resultAt >= 0 && vm.hasFit) {
            listState.animateScrollToItem(resultAt)
        }
        wasFitting = vm.fitting
    }

    val barVisible = engine != null && !(WindowInsets.ime.getBottom(LocalDensity.current) > 0)
    // The floating bar's real height (with the 12 dp under it and the navigation bar when the app's own bar is hidden): the page ends 16 dp above it.
    var barHeightPx by remember { mutableStateOf(0) }
    val barRoom = with(LocalDensity.current) { barHeightPx.toDp() }
    // the miniature graph is for when the graph itself is scrolled away
    val chartAt = keys.indexOf("chart")
    val graphGone by remember(chartAt, listState) { derivedStateOf { chartAt >= 0 && listState.firstVisibleItemIndex > chartAt } }
    val kindTitle = MATCH_KINDS.firstOrNull { it.first == kind }?.second ?: "Match"
    SmBackdrop(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            SmPhoneBar(
                kindTitle, Modifier.statusBarsPadding(),
                // the vendor's name is left off: the chip shares the bar with the kind switch. Once the graph is scrolled away its
                // miniature takes the chip's room (the Send button and the Fit settings still name the device).
                chip = engine?.connected?.takeUnless { graphGone && thumbnailVisible(chart) }?.let { name -> { SmDeviceChip(name.removePrefix("FiiO "), Modifier.widthIn(max = 108.dp)) } },
                // the kind switch is the title: it says what the page shows, and the graph moves up onto the first screen
                lead = {
                    SmSegmented(
                        MATCH_KINDS.map { it.second }, MATCH_KINDS.indexOfFirst { it.first == kind }.coerceAtLeast(0),
                        { onKind(MATCH_KINDS[it].first) },
                        enabled = engine != null,  // not before the engine has started
                    )
                },
                actions = {
                    if (graphGone && thumbnailVisible(chart)) GraphThumbnail(chart, colors, onClick = scrollToResult)
                    Box {
                        SmButton(null, { menuOpen = true }, icon = Icons.Rounded.MoreVert, contentDescription = "More options")
                        DropdownMenu(
                            expanded = menuOpen, onDismissRequest = { menuOpen = false },
                            containerColor = t.s3,
                        ) {
                            if (onSettings != null) {
                                DropdownMenuItem(
                                    text = { SmText("Settings") },
                                    leadingIcon = { Icon(Icons.Rounded.Settings, null, tint = t.tx2) },
                                    onClick = { menuOpen = false; onSettings() },
                                )
                            }
                            DropdownMenuItem(
                                text = { SmText("Re-index") },
                                leadingIcon = { Icon(Icons.Rounded.Refresh, null, tint = t.tx2) },
                                enabled = vm.canReindex,
                                onClick = { menuOpen = false; vm.reindex() },
                            )
                        }
                    }
                },
            )
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().imePadding(),  // the page ends above the keyboard
                // room under the last card for the floating bar, measured (see barHeightPx)
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = if (barVisible) barRoom + 16.dp else 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (showStatus) {
                    item(key = "status") {
                        SmPane(Modifier.animateItem()) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                AnimatedVisibility(visible = !vm.indexReady && !vm.indexFailed) { CircularProgressIndicator(Modifier.size(28.dp), color = t.acText, strokeWidth = 3.dp) }
                                SmText(vm.status, Modifier.weight(1f), maxLines = 4)
                                if (vm.indexFailed) SmButton("Try again", vm::reindex, enabled = vm.canReindex)
                            }
                        }
                    }
                }
                if (engine != null) {
                    if (firstRun) item(key = "guide") { GuideCard(Modifier.animateItem()) }

                    item(key = "pick") {
                        CompactPickCard(
                            engine = engine,
                            onVariant = vm::setVariant,
                            onEdit = { editingSide = it },
                            onSwap = vm::swap,
                            swapEnabled = !vm.fitting,
                            modifier = Modifier.animateItem(),
                        )
                    }
                    item(key = "summary") { SummaryCard(vm, engine, Modifier.animateItem()) }
                    if (hasResult) item(key = "chart") { ResultCard(vm, engine, Modifier.animateItem(), slots, chartHeight = 220.dp) }
                    item(key = "measure") { MeasurementCard(vm, engine, Modifier.animateItem()) }
                    item(key = "shape") { ShapeCard(engine, vm, Modifier.animateItem()) }
                    item(key = "fit") { FitCard(vm, engine, Modifier.animateItem()) }

                    if (hasResult) {
                        item(key = "next") { NextSteps(vm, engine, Modifier.animateItem()) }
                        item(key = "export") { ExportPanel(vm, engine, Modifier.animateItem()) }
                    }
                }
            }
        }
        if (engine != null) {
            // Flat: the page fades out under the bar, as in the reference; Glass shows the cards through the glass
            if (barVisible && !t.glass) {
                // solid page colour from the bar's top edge down, a short fade above it: no page text shows around or under the bar
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                    Box(Modifier.fillMaxWidth().height(40.dp).background(Brush.verticalGradient(listOf(Color.Transparent, t.bg))))
                    Box(Modifier.fillMaxWidth().height(barRoom).background(t.bg))
                }
            }
            if (barVisible) FitFloatingBar(
                vm, engine,
                Modifier.align(Alignment.BottomCenter).onSizeChanged { barHeightPx = it.height }
                    .windowInsetsPadding(WindowInsets.navigationBars).padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                showFitAction = scrolledPastSummary || !hasResult,
                onToggleListen = slots.onToggleListen,
                listenPlaying = slots.listenPlaying,
            )
            editingSide?.let { side ->
                val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                ModalBottomSheet(
                    onDismissRequest = { editingSide = null },
                    sheetState = sheet,
                    containerColor = t.s1,
                    contentColor = t.tx,
                ) {
                    Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                        Arrangement.spacedBy(10.dp),
                    ) {
                        SideBlock(
                            side = side,
                            step = if (side == Side.Source) 1 else 2,
                            vm = vm,
                            engine = engine,
                            dot = if (side == Side.Source) colors.source else colors.target,
                            onCompare = { s -> editingSide = null; vm.openInCompare(s) },
                        )
                    }
                }
            }
            BrowseScreen(vm, engine)
        }
        vm.pendingImport?.let { ImportQuestion(vm, it) }
    }
}

/**
 * Compact phone card showing both Source and Target at a glance with Swap on the right edge: what each side holds, who
 * measured it, on which rig, and the variant switch. Tapping a side opens the bottom sheet with all its actions (search,
 * browse, import, stack, saved lists, variants).
 */
@Composable
private fun CompactPickCard(
    engine: app.squigmatch.shared.EngineState,
    onVariant: (Side, Int) -> Unit,
    onEdit: (Side) -> Unit,
    onSwap: () -> Unit,
    swapEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val t = LocalSmTokens.current
    val src = engine.side("source")
    val tgt = engine.side("target")
    SmPane(modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 0.dp) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                CompactSideRow(1, "Source: what you have", src, engine.noun, { onVariant(Side.Source, it) }) { onEdit(Side.Source) }
                Box(Modifier.fillMaxWidth().height(1.dp).background(t.line))
                CompactSideRow(2, "Target: what you want", tgt, engine.noun, { onVariant(Side.Target, it) }) { onEdit(Side.Target) }
            }
            SmButton(
                null, onSwap, enabled = swapEnabled, kind = SmButtonKind.Tonal,
                icon = Icons.Rounded.SwapVert, contentDescription = "Swap source and target",
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompactSideRow(
    step: Int,
    roleLabel: String,
    side: app.squigmatch.shared.SideState,
    noun: String,
    onVariant: (Int) -> Unit,
    onClick: () -> Unit,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val name = side.describe.ifBlank { if (step == 1) "Pick source $noun" else "Pick target $noun" }
    Column(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick),
        Arrangement.spacedBy(2.dp),
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            SmStepBadge(step)
            SmText(roleLabel, Modifier.weight(1f), color = t.tx2, size = d.small, weight = FontWeight.SemiBold, maxLines = 2)
            if (side.favourite) Icon(Icons.Rounded.Star, "Favourite", Modifier.size(18.dp), tint = t.warn)
            Icon(Icons.Rounded.ChevronRight, null, Modifier.size(20.dp), tint = t.tx2)
        }
        SmText(heroModelName(name), size = 15.sp, weight = FontWeight.SemiBold, maxLines = 2)
        if (side.loaded) FlowRow(
            horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            SideFacts(side, counts = false)
            if (side.mine) SmChip("Mine", icon = Icons.Rounded.Check)
            if (side.variants.size in 2..3) VariantChoice(side.variants, side.variant, onVariant) { VariantListChip(side.variants, side.variant, onVariant) }
            else if (side.variants.size > 3) VariantListChip(side.variants, side.variant, onVariant)
        }
    }
}

/** The result at a glance and the big Fit EQ button: the error before and after, how many filters, and the Fit action. */
@Composable
internal fun SummaryCard(vm: MatchViewModel, engine: app.squigmatch.shared.EngineState, modifier: Modifier = Modifier) {
    SmPane(modifier, spacing = 12.dp) {
        SummaryFigure(engine, fitSeconds = vm.fitSeconds?.takeIf { !vm.fitting })
        FitButton(vm, engine, Modifier.fillMaxWidth())
    }
}

/** The error before and after the fit and what it took, or what to do first. */
@Composable
internal fun SummaryFigure(engine: app.squigmatch.shared.EngineState, modifier: Modifier = Modifier, fitSeconds: Double? = null) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val curves = engine.curves
    val after = curves.errorAfter
    Column(modifier, Arrangement.spacedBy(2.dp)) {
        if (after != null && curves.filters.isNotEmpty()) {
            val fullLine = if (curves.errorFullBefore != null && curves.errorFullAfter != null) {
                "20 Hz \u2013 16 kHz: %.2f from %.2f dB".format(java.util.Locale.US, curves.errorFullAfter, curves.errorFullBefore)
            } else null
            val timePart = fitSeconds?.let { " \u00b7 fitted in %.1f s".format(java.util.Locale.US, it) }.orEmpty()
            SmResultFigure(
                "Error up to 8 kHz", "%.2f dB".format(java.util.Locale.US, after), from = curves.errorBefore?.let { "from %.2f".format(java.util.Locale.US, it) },
                detail = "${curves.filters.size} filters \u00b7 preamp %.1f dB$timePart".format(java.util.Locale.US, curves.preamp),
            )
            if (fullLine != null) SmText(fullLine, color = t.tx2, size = d.small, mono = true, maxLines = 2)
        } else {
            SmText("No fit yet. Pick a source and a target, then Fit EQ.", color = t.tx2, size = d.small, maxLines = 3)
        }
    }
}

/** The big Fit EQ button (its label says what it will do; "Fitting..." while one runs). */
@Composable
internal fun FitButton(vm: MatchViewModel, engine: app.squigmatch.shared.EngineState, modifier: Modifier = Modifier, height: androidx.compose.ui.unit.Dp = LocalSmDensity.current.bigButton) {
    SmButton(
        if (vm.fitting) "Fitting\u2026" else fitButtonLabel(engine.settings.nBands, engine.placeboBands), vm::fitEq,
        modifier.height(height), kind = SmButtonKind.Primary, enabled = vm.canFit, icon = Icons.Rounded.AutoFixHigh, textSize = 16.sp,
    )
}

/** A ~56x28dp live miniature of the chart (target, source, result; no axes). Tapping it jumps to the result. */
@Composable
private fun GraphThumbnail(chart: app.squigmatch.shared.chart.ChartData?, colors: ChartColors, onClick: () -> Unit) {
    if (chart == null) return
    val keys = thumbnailKeys(chart)
    val outline = LocalSmTokens.current.line2
    Box(
        Modifier.height(LocalSmDensity.current.target).clickable(role = Role.Button, onClickLabel = "Jump to the graph", onClick = onClick)
            .semantics { contentDescription = "Jump to the graph" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.padding(horizontal = 4.dp).size(width = 56.dp, height = 28.dp).clip(MaterialTheme.shapes.extraSmall)) {
            val curves = keys.mapNotNull { chart.curve(it)?.let { v -> it to v } }
            val finite = curves.flatMap { (_, v) -> v.filter { it.isFinite() } }
            if (finite.isEmpty()) return@Canvas
            val lo = finite.min()
            val hi = finite.max()
            drawRect(outline, style = Stroke(1f))
            curves.forEach { (key, v) ->
                val pts = thumbnailPoints(chart.freqs, v, lo, hi, size.width, size.height)
                if (pts.size < 2) return@forEach
                val path = Path().apply {
                    moveTo(pts.first().first, pts.first().second)
                    pts.drop(1).forEach { lineTo(it.first, it.second) }
                }
                drawPath(path, colors.forKey(key), style = Stroke(width = 1.5.dp.toPx()))
            }
        }
    }
}

/** Compact Export panel: one chip row of short format names, then Save / Share / Copy (D5). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExportPanel(vm: MatchViewModel, engine: app.squigmatch.shared.EngineState, modifier: Modifier = Modifier) {
    val ready = vm.canUseFit && vm.exportFormats.isNotEmpty()
    SmPane(modifier, contentPadding = 12.dp, spacing = 8.dp) {
        SmStepHeader("Export")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            vm.exportFormats.forEach { f ->
                SmChip(shortFormatLabel(f.key, f.label), selected = vm.exportFormat == f.key, onClick = { vm.chooseExportFormat(f.key) })
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmButton("Save", { vm.save() }, Modifier.weight(1f).height(48.dp), kind = SmButtonKind.Primary, enabled = ready, icon = Icons.Rounded.Save, horizontalPadding = 8.dp)
            SmButton("Share", { vm.share() }, Modifier.weight(1f).height(48.dp), kind = SmButtonKind.Tonal, enabled = ready, icon = Icons.Rounded.Share, horizontalPadding = 8.dp)
            SmButton("Copy", { vm.copy() }, Modifier.weight(1f).height(48.dp), kind = SmButtonKind.Tonal, enabled = ready, icon = Icons.Rounded.ContentCopy, horizontalPadding = 8.dp)
        }
    }
}

/** First launch: what the page is for, in three lines. Gone once something is chosen. */
@Composable
internal fun GuideCard(modifier: Modifier = Modifier) {
    val t = LocalSmTokens.current
    SmPane(modifier, spacing = 6.dp) {
        SmText("How it works", weight = FontWeight.SemiBold)
        listOf(
            "1  Pick what you have and what you want to sound like.",
            "2  Fit: SquigMatch builds the EQ that gets you there.",
            "3  Send it to your DAC, or export it for your player.",
        ).forEach { SmText(it, color = t.tx2, maxLines = 3) }
    }
}

/** What to do with the fit: load it in the editor, save it as a preset, export it, or send it to a DAC. */
@Composable
private fun NextSteps(vm: MatchViewModel, engine: app.squigmatch.shared.EngineState, modifier: Modifier = Modifier) {
    var saving by rememberSaveable { mutableStateOf(false) }
    val enabled = vm.canUseFit
    SmPane(modifier, contentPadding = 12.dp, spacing = 8.dp) {
        SmStepHeader("Next steps")
        SmButton(
            // the connected device by name while it is the one selected
            if (engine.settings.deviceConnected) sendToLabel(engine.connected, true) else vm.sendLabel, vm::sendToDevice, Modifier.fillMaxWidth().height(48.dp),
            kind = SmButtonKind.Primary, enabled = enabled, icon = Icons.Rounded.Usb,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmButton("Edit in editor", vm::editFit, Modifier.weight(1f).height(48.dp), kind = SmButtonKind.Tonal, enabled = enabled, icon = Icons.Rounded.Tune, horizontalPadding = 8.dp)
            SmButton("Save as preset", { saving = true }, Modifier.weight(1f).height(48.dp), kind = SmButtonKind.Tonal, enabled = enabled, icon = Icons.Rounded.BookmarkAdd, horizontalPadding = 8.dp)
        }
    }
    if (saving) {
        SavePresetDialog(
            onDismiss = { saving = false },
            onSave = { name, presetKind -> saving = false; vm.saveFitAsPreset(name, presetKind) },
        )
    }
}
