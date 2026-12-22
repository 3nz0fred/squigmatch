package app.squigmatch.shared.compare.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.chart.FreqWindow
import app.squigmatch.shared.chart.SharedCompareChart
import app.squigmatch.shared.chart.toSharedChartData
import app.squigmatch.shared.chart.toSimilarChartData
import app.squigmatch.shared.compare.MAX_SIMILAR_SHOWN
import app.squigmatch.shared.compare.SIMILAR_PALETTE_DARK
import app.squigmatch.shared.compare.SIMILAR_PALETTE_LIGHT
import app.squigmatch.shared.compare.SharedCompareUi
import app.squigmatch.shared.compare.SharedCompareViewModel
import app.squigmatch.shared.compare.cmpParseHexColour
import app.squigmatch.shared.compare.cmpShortName
import app.squigmatch.shared.compare.similarRangeCaption
import app.squigmatch.shared.match.fileStem
import app.squigmatch.shared.match.ui.MatchLayout
import app.squigmatch.shared.match.ui.matchChartColors
import app.squigmatch.shared.match.ui.matchLayoutFor
import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.platform.OpenResult
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmChip
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmPhoneBar
import app.squigmatch.shared.ui.components.SmSearchField
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmStepHeader
import app.squigmatch.shared.ui.components.SmSwitchRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import kotlinx.coroutines.launch

private val Gap = 10.dp

/**
 * Shared Compare + Find similar screen (Reference design 2 `compare.html`).
 * Renders [CompareWidePage] on desktop and [CompareNarrowPage] on phone using the shared `Sm*` design system.
 */
@Composable
fun SharedCompareScreen(
    vm: SharedCompareViewModel,
    onUseInMatch: (curveId: String, side: String) -> Unit,
    onSettings: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    layout: MatchLayout = matchLayoutFor(),
) {
    LaunchedEffect(vm) { vm.ensureStarted() }
    val ui by vm.ui.collectAsState()
    val services = LocalPlatformServices.current
    val scope = rememberCoroutineScope()
    val colors = matchChartColors()
    val t = LocalSmTokens.current

    var browsing by remember { mutableStateOf(false) }
    var targetOpen by remember { mutableStateOf(false) }
    var refTargetOpen by remember { mutableStateOf(false) }
    var shareOpen by remember { mutableStateOf(false) }
    var setsOpen by remember { mutableStateOf(false) }
    var editingCurveId by remember { mutableStateOf<String?>(null) }

    val openFile: () -> Unit = {
        scope.launch {
            when (val r = services.files.openText("Import measurement", listOf("txt", "csv"))) {
                is OpenResult.Picked -> vm.addLocal(fileStem(r.value.name), r.value.text)
                is OpenResult.Failed -> vm.say(r.message)
                OpenResult.Cancelled -> Unit
            }
        }
    }
    val exportCsv: () -> Unit = {
        scope.launch {
            val file = vm.csv() ?: return@launch
            val saved = services.files.saveText(file.name, file.text, listOf("csv"))
            vm.say(if (saved.toString().contains("Saved")) "Saved ${file.name}." else "Export cancelled.")
        }
    }

    val chartData = remember(ui.render, ui.similarResult, ui.similarShown, colors.background, t.tx, t.dark) {
        val sim = ui.similarResult
        if (sim != null) sim.toSimilarChartData(ui.similarShown, t.tx.toArgb(), t.dark)
        else ui.render?.toSharedChartData(colors.background.toArgb())
    }

    val content: @Composable () -> Unit = {
        if (layout == MatchLayout.Wide) {
            CompareWidePage(
                vm = vm, ui = ui, chartData = chartData, colors = colors,
                onBrowse = { browsing = true },
                onPickTarget = { vm.loadTargets(); targetOpen = true },
                onPickRef = { vm.loadTargets(); refTargetOpen = true },
                onImportFile = openFile,
                onOpenShare = { vm.openShare(); shareOpen = true },
                onOpenSets = { vm.refreshSets(); setsOpen = true },
                onExportCsv = exportCsv,
                onEditCurve = { editingCurveId = it },
                onUseInMatch = onUseInMatch,
                modifier = modifier,
            )
        } else {
            CompareNarrowPage(
                vm = vm, ui = ui, chartData = chartData, colors = colors,
                onBrowse = { browsing = true },
                onPickTarget = { vm.loadTargets(); targetOpen = true },
                onPickRef = { vm.loadTargets(); refTargetOpen = true },
                onImportFile = openFile,
                onOpenShare = { vm.openShare(); shareOpen = true },
                onOpenSets = { vm.refreshSets(); setsOpen = true },
                onExportCsv = exportCsv,
                onEditCurve = { editingCurveId = it },
                onUseInMatch = onUseInMatch,
                onSettings = onSettings,
                modifier = modifier,
            )
        }
    }

    Box(modifier.fillMaxSize()) {
        content()
        if (browsing) {
            CmpBrowseDialog(vm, ui.addKind, onPick = { row ->
                vm.addEntry(ui.addKind, if (row.isSaved) -row.savedId - 1 else row.id, row.variant, row.label.ifBlank { row.model })
            }, onDismiss = { browsing = false })
        }
        if (targetOpen) {
            CmpTargetDialog(vm, ui.targets, ui.targetsLoading, onPick = { vm.addTarget(ui.addKind, it) }, title = "Add a target curve") { targetOpen = false }
        }
        if (refTargetOpen) {
            CmpTargetDialog(vm, ui.targets, ui.targetsLoading, onPick = { vm.addReferenceTarget(ui.addKind, it) }, title = "Add a reference target") { refTargetOpen = false }
        }
        if (shareOpen) {
            CmpShareDialog(ui.share, onImport = { txt, rep -> shareOpen = false; vm.importShare(txt, rep) }) { shareOpen = false; vm.closeShare() }
        }
        if (setsOpen) {
            CmpSetsDialog(ui.sets, onSave = vm::saveSet, onOpen = { setsOpen = false; vm.openSet(it) }, onDelete = vm::deleteSet) { setsOpen = false }
        }
        editingCurveId?.let { cid ->
            val st = ui.state
            val curve = st?.curve(cid)
            if (st == null || curve == null) editingCurveId = null
            else CmpCurveDialog(
                curve = curve,
                series = ui.render?.series?.firstOrNull { it.id == curve.id },
                state = st,
                surfaceArgb = colors.background.toArgb(),
                onDismiss = { editingCurveId = null },
                onColour = { vm.setColour(curve.id, it) },
                onOffset = { vm.setOffset(curve.id, it) },
                onPin = { vm.setPinned(curve.id, it) },
                onHide = { vm.setHidden(curve.id, it) },
                onBaseline = { vm.setBaseline(if (st.baselineId == curve.id) null else curve.id) },
                onSetSimilarBase = { vm.setSimilarBase(curve.id); editingCurveId = null },
                onUse = { side -> editingCurveId = null; onUseInMatch(curve.id, side) },
                onRemove = { editingCurveId = null; vm.remove(curve.id) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompareWidePage(
    vm: SharedCompareViewModel,
    ui: SharedCompareUi,
    chartData: app.squigmatch.shared.chart.CompareChartData?,
    colors: app.squigmatch.shared.chart.ChartColors,
    onBrowse: () -> Unit,
    onPickTarget: () -> Unit,
    onPickRef: () -> Unit,
    onImportFile: () -> Unit,
    onOpenShare: () -> Unit,
    onOpenSets: () -> Unit,
    onExportCsv: () -> Unit,
    onEditCurve: (String) -> Unit,
    onUseInMatch: (curveId: String, side: String) -> Unit,
    modifier: Modifier,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val state = ui.state
    val sim = ui.similarResult
    val baseCurve = state?.curve(ui.similarBaseId) ?: state?.curves?.firstOrNull { !it.isTarget && it.loaded }
    val surfaceArgb = colors.background.toArgb()
    var view by remember { mutableStateOf(FreqWindow.FULL) }
    var dbZoom by remember { mutableFloatStateOf(1f) }
    val palette = if (t.dark) SIMILAR_PALETTE_DARK else SIMILAR_PALETTE_LIGHT

    Column(modifier.fillMaxSize().padding(start = Gap, end = Gap, bottom = Gap), Arrangement.spacedBy(Gap)) {
        // ---- Hero band
        SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                // Add a curve
                Column(Modifier.weight(1.05f), Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        SmStepHeader("Add a curve")
                        SmButton("Browse\u2026", onBrowse, enabled = ui.indexReady, icon = Icons.Rounded.FolderOpen, horizontalPadding = 8.dp)
                    }
                    SmSearchField(
                        ui.searchText, vm::search, Modifier.fillMaxWidth(), enabled = ui.indexReady,
                        hint = if (ui.indexReady) "Search ${if (ui.addKind == "headphone") "headphones" else "IEMs"} or brand…" else "Loading index…",
                        onEnter = { ui.hits.firstOrNull()?.let { vm.addEntry(ui.addKind, it.id, 0, it.label); vm.search("") } },
                    )
                    if (ui.hits.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
                            ui.hits.take(3).forEach { h ->
                                SmChip(cmpShortName(h.label, 20), onClick = { vm.addEntry(ui.addKind, h.id, 0, h.label); vm.search("") })
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        SmSegmented(
                            listOf("IEM", "Headphone", "Target", "File"),
                            if (ui.addKind == "headphone") 1 else 0,
                            { idx ->
                                when (idx) {
                                    0 -> vm.setAddKind("iem")
                                    1 -> vm.setAddKind("headphone")
                                    2 -> onPickTarget()
                                    3 -> onImportFile()
                                }
                            },
                        )
                        SmButton("Saved sets", onOpenSets, icon = Icons.Rounded.Bookmarks, horizontalPadding = 8.dp)
                    }
                }
                Box(Modifier.width(1.dp).fillMaxHeight().background(t.line2))
                // Find similar options
                Column(Modifier.weight(1.35f), Arrangement.spacedBy(6.dp)) {
                    SmStepHeader("Find ${if (ui.addKind == "headphone") "headphones" else "IEMs"} that sound like")
                    FindSimilarOptionsPanel(ui = ui, vm = vm, surfaceArgb = surfaceArgb, compact = true)
                }
                // Action button
                Column(Modifier.width(184.dp), Arrangement.spacedBy(5.dp), Alignment.CenterHorizontally) {
                    SmButton(
                        if (ui.similarLoading) "Finding…" else "Find similar",
                        vm::findSimilar,
                        Modifier.fillMaxWidth().height(44.dp),
                        kind = SmButtonKind.Primary,
                        enabled = baseCurve != null && !ui.similarLoading,
                        icon = Icons.Rounded.AutoAwesome,
                        textSize = 14.5.sp,
                    )
                    val note = when {
                        ui.similarLoading -> ui.similarProgress.stage.ifBlank { "Scanning curves…" }
                        sim != null -> {
                            val online = if (sim.fetchedOnline > 0) " (${sim.fetchedOnline} online)" else ""
                            "${sim.similar.size} closest of ${sim.checked} checked$online"
                        }
                        else -> "Up to 25 ranked matches"
                    }
                    SmText(note, color = t.tx2, size = d.small, maxLines = 2)
                }
            }
        }

        // ---- 3-column body
        Row(Modifier.weight(1f).fillMaxWidth(), Arrangement.spacedBy(Gap)) {
            // Left: curves + references + typed Tilt
            SmPane(Modifier.width(276.dp).fillMaxHeight(), contentPadding = 10.dp, spacing = 10.dp) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
                    SmStepHeader(
                        "Curves on the graph",
                        trailing = { SmText("${state?.count ?: 0} of ${state?.cap ?: 10}", color = t.tx2, size = d.small, mono = true) },
                    )
                    if (state == null || state.curves.isEmpty()) {
                        SmText("Search above or click Browse… to add curves.", color = t.tx2, size = d.small, maxLines = 2)
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            state.curves.forEach { c ->
                                CmpCurveRow(
                                    curve = c,
                                    series = ui.render?.series?.firstOrNull { it.id == c.id },
                                    isBaseline = state.baselineId == c.id,
                                    isSimilarBase = c.id == ui.similarBaseId,
                                    surfaceArgb = surfaceArgb,
                                    onToggleHide = { vm.setHidden(c.id, !c.hidden) },
                                    onRemove = { vm.remove(c.id) },
                                    onOpen = { onEditCurve(c.id) },
                                )
                            }
                        }
                    }
                    ui.pending.forEach { p ->
                        SmText(if (p.error == null) "Downloading ${p.title}…" else "${p.title}: ${p.error}", color = if (p.error != null) t.bad else t.tx2, size = d.small)
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(t.line))
                    SmStepHeader(
                        "References",
                        trailing = { SmButton(null, onPickRef, icon = Icons.Rounded.Add, tooltip = "Add reference target", contentDescription = "Add reference") },
                    )
                    state?.references.orEmpty().forEach { r ->
                        CmpReferenceRow(r, ui.render?.series?.firstOrNull { it.id == r.id }, surfaceArgb, { vm.setRefHidden(r.id, !r.hidden) }, { vm.removeReference(r.id) })
                    }
                    if (state != null) {
                        Box(Modifier.fillMaxWidth().height(1.dp).background(t.line))
                        CmpTiltPanel(state, onChange = vm::setTilt, onReset = vm::resetTilt, compact = true)
                    }
                }
            }

            // Middle: chart & toolbar
            SmPane(Modifier.weight(1f).fillMaxHeight(), contentPadding = 10.dp, spacing = 6.dp) {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                    if (sim != null) {
                        SmText("Showing Find similar overlay", color = t.acText, size = d.small, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        SmButton("Back to Compare", vm::clearSimilar, horizontalPadding = 8.dp)
                    } else if (state != null) {
                        SmText("Level", color = t.tx2, size = d.small, weight = FontWeight.SemiBold)
                        SmSegmented(
                            listOf("Loudness", "1 kHz", "Phon"),
                            when (state.norm.mode) { "hz" -> 1; "phon" -> 2; else -> 0 },
                            { idx -> when (idx) { 0 -> vm.setNorm("band"); 1 -> vm.setNorm("hz", 1000.0); 2 -> vm.setNorm("phon", 60.0) } },
                        )
                        SmText("Smooth", color = t.tx2, size = d.small, weight = FontWeight.SemiBold)
                        val smoothOpts = listOf(0.0 to "Off", 1.0 / 12 to "1/12", 1.0 / 6 to "1/6", 1.0 / 3 to "1/3")
                        SmSegmented(
                            smoothOpts.map { it.second },
                            smoothOpts.indexOfFirst { kotlin.math.abs(it.first - state.smoothingOct) < 0.01 }.coerceAtLeast(0),
                            { vm.setSmoothing(smoothOpts[it].first) },
                        )
                        Box(Modifier.weight(1f))
                        SmSegmented(
                            listOf("L", "R", "Avg"),
                            when (state.channel) { "L" -> 0; "R" -> 1; else -> 2 },
                            { idx -> vm.setChannel(when (idx) { 0 -> "L"; 1 -> "R"; else -> "avg" }) },
                            enabled = state.channelsAvailable,
                        )
                    }
                    SmButton(null, { view = FreqWindow.FULL; dbZoom = 1f }, icon = Icons.Rounded.RestartAlt, tooltip = "Reset zoom", contentDescription = "Reset zoom")
                }
                SharedCompareChart(
                    data = chartData,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    colors = colors,
                    freqWindow = view.toPair(),
                    onZoomGesture = { anchor, pan, zoom -> view = view.transformed(zoom, anchor, pan) },
                    onDoubleTap = { view = FreqWindow.FULL; dbZoom = 1f },
                    dbZoom = dbZoom,
                )
                SmText(
                    if (sim != null) similarRangeCaption(sim.rangeKey, sim.loHz, sim.hiHz, sim.trebleHalf)
                    else ui.render?.rigWarning?.takeIf { it.isNotBlank() } ?: "Click any curve in the list to change colour, offset, baseline, or send to Match.",
                    color = if (ui.render?.rigWarning?.isNotBlank() == true && sim == null) t.warn else t.tx2,
                    size = d.small,
                    maxLines = 2,
                )
            }

            // Right: Find similar ranked list
            SmPane(Modifier.width(386.dp).fillMaxHeight(), contentPadding = 10.dp, spacing = 6.dp) {
                SmStepHeader(
                    if (sim != null) "Sounds like ${cmpShortName(sim.base.model, 18)}" else "Find similar",
                    trailing = {
                        if (sim != null) SmText("${ui.similarShown.size} of $MAX_SIMILAR_SHOWN on graph", color = t.tx2, size = d.small, mono = true)
                    },
                )
                if (ui.similarLoading) {
                    FindSimilarProgressCard(
                        progress = ui.similarProgress,
                        onStop = vm::stopFindSimilar,
                    )
                } else if (sim == null) {
                    SmText("Pick a base measurement and press Find similar to see up to 25 closest models with an 8-band EQ preview for each.", color = t.tx2, size = d.small, maxLines = 4)
                } else {
                    val onlineNote = if (sim.fetchedOnline > 0) " (${sim.fetchedOnline} fetched online)" else ""
                    val stoppedNote = if (sim.stopped) " · Stopped early" else ""
                    SmText("${sim.checked} checked$onlineNote$stoppedNote", color = t.tx2, size = d.small, mono = true)
                    if (sim.note.isNotBlank()) {
                        SmText(sim.note, color = t.warn, size = d.small, maxLines = 3)
                    }
                    if (sim.similar.isEmpty()) {
                        if (sim.note.isBlank()) {
                            SmText("No similar curves found.", color = t.tx2, size = d.small, maxLines = 4)
                        }
                    } else {
                        SmText("Closest first · tick up to $MAX_SIMILAR_SHOWN to overlay on the graph", color = t.tx2, size = d.small)
                        val mn = sim.similar.minOf { it.rms }
                        val mx = sim.similar.maxOf { it.rms }
                        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            itemsIndexed(sim.similar, key = { _, r -> r.id }) { i, row ->
                                val slot = ui.similarShown[row.id]
                                val colHex = palette[(slot ?: 0) % palette.size]
                                val col = Color(cmpParseHexColour(colHex) ?: t.acText.toArgb())
                                val frac = (1.0 - (row.rms - mn) / (mx - mn + 1e-6) * 0.72).toFloat()
                                SimilarListRow(
                                    rank = i + 1,
                                    row = row,
                                    freqs = sim.freqs,
                                    onGraph = slot != null,
                                    swatchColour = col,
                                    closenessFrac = frac,
                                    onToggle = { vm.toggleSimilarShown(row.id) },
                                    onUseTarget = { vm.useSimilarAsTarget(row, onUseInMatch) },
                                    onAddCompare = { vm.addSimilarToCompare(row) },
                                )
                            }
                        }
                    }
                }
            }
        }

        // ---- Bottom bar
        SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                SmText("Share", color = t.tx2, weight = FontWeight.SemiBold)
                SmButton("sm2 code", onOpenShare, icon = Icons.Rounded.Link, horizontalPadding = 8.dp)
                Box(Modifier.width(1.dp).height(26.dp).background(t.line2))
                SmText("Export", color = t.tx2, weight = FontWeight.SemiBold)
                SmButton("CSV", onExportCsv, enabled = ui.count > 0, icon = Icons.Rounded.TableChart, horizontalPadding = 8.dp)
                SmButton("Save set", onOpenSets, icon = Icons.Rounded.BookmarkAdd, horizontalPadding = 8.dp)
                SmButton("Clear", { vm.clear(keepPinned = true) }, enabled = ui.count > 0, horizontalPadding = 8.dp)
                Box(Modifier.weight(1f)) {
                    ui.message?.let { SmText(it, color = t.tx2, size = d.small, maxLines = 1) }
                }
                val targetId = state?.curves?.getOrNull(1)?.id
                SmButton(
                    "Match A \u2192 B",
                    {
                        val a = state?.curves?.firstOrNull { !it.isTarget && it.loaded }
                        val b = targetId?.let { state.curve(it) }
                        if (a != null) onUseInMatch(a.id, "source")
                        if (b != null) onUseInMatch(b.id, "target")
                    },
                    enabled = (state?.curves?.size ?: 0) >= 2,
                    kind = SmButtonKind.Primary,
                    icon = Icons.AutoMirrored.Rounded.CompareArrows,
                    horizontalPadding = 12.dp,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompareNarrowPage(
    vm: SharedCompareViewModel,
    ui: SharedCompareUi,
    chartData: app.squigmatch.shared.chart.CompareChartData?,
    colors: app.squigmatch.shared.chart.ChartColors,
    onBrowse: () -> Unit,
    onPickTarget: () -> Unit,
    onPickRef: () -> Unit,
    onImportFile: () -> Unit,
    onOpenShare: () -> Unit,
    onOpenSets: () -> Unit,
    onExportCsv: () -> Unit,
    onEditCurve: (String) -> Unit,
    onUseInMatch: (curveId: String, side: String) -> Unit,
    onSettings: (() -> Unit)?,
    modifier: Modifier,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val state = ui.state
    val sim = ui.similarResult
    val surfaceArgb = colors.background.toArgb()
    var view by remember { mutableStateOf(FreqWindow.FULL) }
    var dbZoom by remember { mutableFloatStateOf(1f) }
    val palette = if (t.dark) SIMILAR_PALETTE_DARK else SIMILAR_PALETTE_LIGHT
    val eligibleBases = state?.curves.orEmpty().filter { !it.isTarget && it.loaded }

    SmBackdrop(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            SmPhoneBar(
                "Compare", Modifier.statusBarsPadding(),
                actions = {
                    SmButton(null, onOpenShare, icon = Icons.Rounded.Share, contentDescription = "Share")
                    SmButton(null, onOpenSets, icon = Icons.Rounded.Bookmarks, contentDescription = "Saved sets")
                    if (onSettings != null) SmButton(null, onSettings, icon = Icons.Rounded.Settings, contentDescription = "Settings")
                },
            )
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ui.busy?.let { busyText ->
                    item("busy") {
                        SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(18.dp), color = t.acText, strokeWidth = 2.dp)
                                SmText(busyText, color = t.tx2, size = d.small)
                            }
                        }
                    }
                }
                ui.message?.let { msg ->
                    item("message") {
                        SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp) {
                            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                                SmText(msg, Modifier.weight(1f), color = t.tx, size = d.small, maxLines = 3)
                                SmButton("OK", vm::messageShown, horizontalPadding = 8.dp)
                            }
                        }
                    }
                }
                item("add") {
                    SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 8.dp) {
                        SmStepHeader("Add a curve")
                        SmSegmented(
                            listOf("IEM", "Headphone"),
                            if (ui.addKind == "headphone") 1 else 0,
                            { idx -> vm.setAddKind(if (idx == 1) "headphone" else "iem") },
                        )
                        SmSearchField(
                            ui.searchText,
                            vm::search,
                            Modifier.fillMaxWidth(),
                            enabled = ui.indexReady,
                            hint = if (ui.indexReady) "Search ${if (ui.addKind == "headphone") "headphones" else "IEMs"} or brand…" else "Loading index…",
                        )
                        if (ui.hits.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                ui.hits.take(6).forEach { h ->
                                    Row(
                                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(t.s2)
                                            .clickable(role = Role.Button) { vm.addEntry(ui.addKind, h.id, 0, h.label); vm.search("") }
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                    ) { SmText(h.label, maxLines = 1) }
                                }
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SmButton("Browse", onBrowse, enabled = ui.indexReady, icon = Icons.Rounded.FolderOpen, horizontalPadding = 10.dp)
                            SmButton("Target", onPickTarget, icon = Icons.Rounded.Add, horizontalPadding = 10.dp)
                            SmButton("File", onImportFile, icon = Icons.Rounded.FileOpen, horizontalPadding = 10.dp)
                            SmButton("CSV", onExportCsv, enabled = ui.count > 0, icon = Icons.Rounded.TableChart, horizontalPadding = 10.dp)
                        }
                    }
                }
                if (ui.pending.isNotEmpty()) {
                    item("pending") {
                        SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp, spacing = 6.dp) {
                            ui.pending.forEach { p ->
                                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                                    SmText(
                                        if (p.error == null) "Downloading ${p.title}…" else "${p.title}: ${p.error}",
                                        Modifier.weight(1f),
                                        color = if (p.error != null) t.bad else t.tx2,
                                        size = d.small,
                                        maxLines = 2,
                                    )
                                    if (p.error != null) {
                                        SmButton("Retry", { vm.retry(p.key) }, horizontalPadding = 8.dp)
                                        SmButton("Dismiss", { vm.dismissPending(p.key) }, horizontalPadding = 8.dp)
                                    }
                                }
                            }
                        }
                    }
                }
                if (chartData != null && !chartData.isEmpty) {
                    item("chart") {
                        SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp, spacing = 6.dp) {
                            if (sim != null) {
                                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                                    SmText("Showing Find similar overlay", Modifier.weight(1f), color = t.acText, size = d.small, weight = FontWeight.SemiBold)
                                    SmButton("Back to Compare", vm::clearSimilar, horizontalPadding = 8.dp)
                                }
                            } else if (state != null) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    itemVerticalAlignment = Alignment.CenterVertically,
                                ) {
                                    SmSegmented(
                                        listOf("Loudness", "1 kHz", "Phon"),
                                        when (state.norm.mode) { "hz" -> 1; "phon" -> 2; else -> 0 },
                                        { idx -> when (idx) { 0 -> vm.setNorm("band"); 1 -> vm.setNorm("hz", 1000.0); 2 -> vm.setNorm("phon", 60.0) } },
                                    )
                                    val smoothOpts = listOf(0.0 to "Off", 1.0 / 12 to "1/12", 1.0 / 6 to "1/6", 1.0 / 3 to "1/3")
                                    SmSegmented(
                                        smoothOpts.map { it.second },
                                        smoothOpts.indexOfFirst { kotlin.math.abs(it.first - state.smoothingOct) < 0.01 }.coerceAtLeast(0),
                                        { vm.setSmoothing(smoothOpts[it].first) },
                                    )
                                    SmSegmented(
                                        listOf("L", "R", "Avg"),
                                        when (state.channel) { "L" -> 0; "R" -> 1; else -> 2 },
                                        { idx -> vm.setChannel(when (idx) { 0 -> "L"; 1 -> "R"; else -> "avg" }) },
                                        enabled = state.channelsAvailable,
                                    )
                                }
                            }
                            SharedCompareChart(
                                data = chartData,
                                modifier = Modifier.fillMaxWidth().height(if (sim != null) 380.dp else 280.dp),
                                colors = colors,
                                freqWindow = view.toPair(),
                                onZoomGesture = { anchor, pan, zoom -> view = view.transformed(zoom, anchor, pan) },
                                onDoubleTap = { view = FreqWindow.FULL; dbZoom = 1f },
                                dbZoom = dbZoom,
                            )
                            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                                SmText("%.1f×".format(view.zoom), Modifier.weight(1f), color = t.tx2, size = d.small, mono = true)
                                SmButton(null, { view = view.transformed(2f, 0.5f) }, icon = Icons.Rounded.ZoomIn, contentDescription = "Zoom in")
                                SmButton(null, { view = view.transformed(0.5f, 0.5f) }, icon = Icons.Rounded.ZoomOut, contentDescription = "Zoom out")
                                SmButton(null, { view = FreqWindow.FULL; dbZoom = 1f }, icon = Icons.Rounded.RestartAlt, contentDescription = "Reset zoom")
                            }
                            val caption = if (sim != null) {
                                similarRangeCaption(sim.rangeKey, sim.loHz, sim.hiHz, sim.trebleHalf)
                            } else {
                                ui.render?.rigWarning?.takeIf { it.isNotBlank() }
                            }
                            if (!caption.isNullOrBlank()) {
                                SmText(
                                    caption,
                                    color = if (sim == null && !ui.render?.rigWarning.isNullOrBlank()) t.warn else t.tx2,
                                    size = d.small,
                                    maxLines = 3,
                                )
                            }
                        }
                    }
                }
                if (state != null) {
                    item("curves") {
                        SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 8.dp) {
                            SmStepHeader("Curves (${state.count})", trailing = { SmButton("Clear", { vm.clear(true) }, enabled = ui.count > 0, horizontalPadding = 8.dp) })
                            state.curves.forEach { c ->
                                CmpCurveRow(
                                    c, ui.render?.series?.firstOrNull { it.id == c.id },
                                    state.baselineId == c.id, c.id == ui.similarBaseId, surfaceArgb,
                                    { vm.setHidden(c.id, !c.hidden) }, { vm.remove(c.id) }, { onEditCurve(c.id) },
                                )
                            }
                            SmStepHeader("References", trailing = { SmButton("Add", onPickRef, icon = Icons.Rounded.Add, horizontalPadding = 8.dp) })
                            state.references.forEach { r ->
                                CmpReferenceRow(r, ui.render?.series?.firstOrNull { it.id == r.id }, surfaceArgb, { vm.setRefHidden(r.id, !r.hidden) }, { vm.removeReference(r.id) })
                            }
                        }
                    }
                    item("similar") {
                        SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 8.dp) {
                            SmStepHeader(
                                if (sim != null) "Sounds like ${cmpShortName(sim.base.model, 18)}" else "Find similar",
                                trailing = {
                                    if (sim != null) SmButton("Back to Compare", vm::clearSimilar, horizontalPadding = 8.dp)
                                },
                            )
                            FindSimilarOptionsPanel(ui = ui, vm = vm, surfaceArgb = surfaceArgb, compact = false)
                            SmButton(
                                if (ui.similarLoading) "Finding…" else "Find similar",
                                vm::findSimilar, Modifier.fillMaxWidth(),
                                kind = SmButtonKind.Primary, enabled = eligibleBases.isNotEmpty() && !ui.similarLoading,
                                icon = Icons.Rounded.AutoAwesome,
                            )
                            if (ui.similarLoading) {
                                FindSimilarProgressCard(
                                    progress = ui.similarProgress,
                                    onStop = vm::stopFindSimilar,
                                )
                            } else if (sim != null) {
                                val onlineNote = if (sim.fetchedOnline > 0) " (${sim.fetchedOnline} fetched online)" else ""
                                val stoppedNote = if (sim.stopped) " · Stopped early" else ""
                                SmText("${sim.checked} checked$onlineNote$stoppedNote", color = t.tx2, size = d.small, mono = true)
                                if (sim.note.isNotBlank()) {
                                    SmText(sim.note, color = t.warn, size = d.small, maxLines = 3)
                                }
                                if (sim.similar.isEmpty()) {
                                    if (sim.note.isBlank()) {
                                        SmText("No similar curves found.", color = t.tx2, size = d.small, maxLines = 3)
                                    }
                                } else {
                                    val mn = sim.similar.minOf { it.rms }
                                    val mx = sim.similar.maxOf { it.rms }
                                    sim.similar.forEachIndexed { i, row ->
                                        val slot = ui.similarShown[row.id]
                                        val col = Color(cmpParseHexColour(palette[(slot ?: 0) % palette.size]) ?: t.acText.toArgb())
                                        SimilarListRow(
                                            rank = i + 1, row = row, freqs = sim.freqs, onGraph = slot != null, swatchColour = col,
                                            closenessFrac = (1.0 - (row.rms - mn) / (mx - mn + 1e-6) * 0.72).toFloat(),
                                            onToggle = { vm.toggleSimilarShown(row.id) },
                                            onUseTarget = { vm.useSimilarAsTarget(row, onUseInMatch) },
                                            onAddCompare = { vm.addSimilarToCompare(row) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    item("tilt") {
                        SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 6.dp) {
                            CmpTiltPanel(state, onChange = vm::setTilt, onReset = vm::resetTilt, compact = false)
                        }
                    }
                }
            }
        }
    }
}
