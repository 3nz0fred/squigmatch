package app.squigmatch.shared.compare.ui

import androidx.compose.material.icons.rounded.Close
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.foundation.background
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
import androidx.compose.ui.input.pointer.*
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
import app.squigmatch.shared.chart.scaleDb
import app.squigmatch.shared.chart.SharedCompareChart
import app.squigmatch.shared.chart.toSharedChartData
import app.squigmatch.shared.chart.toSimilarChartData
import app.squigmatch.shared.compare.MAX_SIMILAR_SHOWN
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
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import app.squigmatch.shared.compare.CmpState
import app.squigmatch.shared.compare.SimilarResult
import app.squigmatch.shared.compare.cmpColourForSurface
import app.squigmatch.shared.compare.cmpCurveFor
import app.squigmatch.shared.compare.cmpMatchPair
import app.squigmatch.shared.compare.cmpSimilarColours
import app.squigmatch.shared.platform.SaveResult
import app.squigmatch.shared.ui.components.SmFloatingBar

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
    onStack: ((List<String>, String) -> Unit)? = null,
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
    var editingCurveId by remember(ui.engineGeneration) { mutableStateOf<String?>(null) }

    val openFile: () -> Unit = {
        scope.launch {
            val results = services.files.openTexts("Import measurement", listOf("txt", "csv"))
            vm.importFiles(results)
        }
    }
    val exportCsv: () -> Unit = {
        scope.launch {
            val file = vm.csv() ?: return@launch
            when (val saved = services.files.saveText(file.name, file.text, listOf("csv"))) {
                SaveResult.Saved -> vm.say("Saved ${file.name}.")
                SaveResult.Cancelled -> vm.say("Export cancelled.")
                is SaveResult.Failed -> vm.say("Could not save ${file.name}: ${saved.message}")
            }
        }
    }

    val overlay = ui.similarResult?.takeIf { ui.similarOverlay }
    val chartData = remember(ui.render, ui.state, overlay, ui.similarShown, ui.similarResultBaseId, colors.background, t.tx, t.dark) {
        overlay?.toSimilarChartData(
            ui.similarShown, t.tx.toArgb(), t.dark, ui.render, ui.state, ui.similarResultBaseId, colors.background.toArgb(),
        ) ?: ui.render?.toSharedChartData(colors.background.toArgb())
    }

    // the PNG is drawn off screen, with its own text measurer at the picture's scale
    val fonts = LocalFontFamilyResolver.current
    val pngLabel = MaterialTheme.typography.labelSmall.copy(color = colors.label)
    // while a picture is being made the button says so and takes no second click
    var exporting by remember { mutableStateOf(false) }
    val exportPng: (FreqWindow, Float) -> Unit = { window, dbZoom ->
        if (!exporting) scope.launch {
            val data = chartData
            if (data == null || data.isEmpty) return@launch vm.say("There is nothing on the graph to export yet.")
            val sim = overlay
            val title = if (sim != null) "Sounds like ${sim.base.model}" else "SquigMatch comparison"
            val note = if (sim != null) similarRangeCaption(sim.rangeKey, sim.loHz, sim.hiHz, sim.trebleHalf)
            else ui.render?.rigWarning.orEmpty().ifBlank { "Made with SquigMatch" }
            exporting = true
            try {
                val bytes = try {
                    // drawn here (the text measurer belongs to this thread), read back and compressed away from it
                    val measurer = TextMeasurer(fonts, Density(CMP_PNG_SCALE.toFloat(), 1f), LayoutDirection.Ltr)
                    val picture = drawComparePng(data, colors, t.tx, measurer, pngLabel, window, dbZoom, title, note)
                    withContext(Dispatchers.Default) { encodeBitmapPng(picture) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@launch vm.say("Could not draw the picture: ${e.message ?: e.javaClass.simpleName}")
                } catch (e: OutOfMemoryError) {
                    return@launch vm.say("Not enough memory to draw the picture.")
                }
                when (val saved = services.files.saveBytes(CMP_PNG_NAME, bytes, listOf("png"))) {
                    SaveResult.Saved -> vm.say("Saved $CMP_PNG_NAME.")
                    SaveResult.Cancelled -> vm.say("Export cancelled.")
                    is SaveResult.Failed -> vm.say("Could not save the picture: ${saved.message}")
                }
            } finally {
                exporting = false
            }
        }
    }
    val copyLink: () -> Unit = { vm.squigLink { services.clipboard.copyText("squig.link", it) } }

    val content: @Composable () -> Unit = {
        if (layout == MatchLayout.Wide) {
            CompareWidePage(
                onStack = onStack,
                vm = vm, ui = ui, chartData = chartData, colors = colors,
                onBrowse = { browsing = true },
                onPickTarget = { vm.loadTargets(); targetOpen = true },
                onPickRef = { vm.loadTargets(); refTargetOpen = true },
                onImportFile = openFile,
                onOpenShare = { vm.openShare(); shareOpen = true },
                onOpenSets = { vm.refreshSets(); setsOpen = true },
                onExportCsv = exportCsv,
                onExportPng = exportPng,
                exporting = exporting,
                onCopyLink = copyLink,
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
                onExportPng = exportPng,
                exporting = exporting,
                onCopyLink = copyLink,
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
            CmpSetsDialog(ui.sets, onSave = vm::saveSet, onOpen = { setsOpen = false; vm.openSet(it) }, onDelete = vm::askDeleteSet) { setsOpen = false }
        }
        ui.setsConfirm?.let { CmpSetsConfirmDialog(it, vm::confirmSets, vm::cancelSetsConfirm) }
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

/** The saved comparison could not be brought back: what happens to it, and the two ways on. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CmpRestoreNotice(vm: SharedCompareViewModel) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp, spacing = 8.dp) {
        SmText("Your last comparison could not be restored. It is kept until you replace it: nothing is saved over it.", color = t.warn, size = d.small, maxLines = 4)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SmButton("Try again", vm::retryRestore, kind = SmButtonKind.Primary, horizontalPadding = 10.dp)
            SmButton("Start a new comparison", vm::startNewComparison, horizontalPadding = 10.dp)
        }
    }
}

/** Level, Smooth, L/R/Avg and Baseline: there whether or not Find similar results are on the graph. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompareGraphControls(vm: SharedCompareViewModel, ui: SharedCompareUi, state: CmpState, trailing: @Composable () -> Unit = {}) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    @Composable
    fun labelled(label: String, control: @Composable () -> Unit) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            SmText(label, color = t.tx2, size = d.small, weight = FontWeight.SemiBold)
            control()
        }
    }
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        labelled("Level") {
            SmSegmented(
                listOf("Loudness", "1 kHz", "Phon"),
                when (state.norm.mode) { "hz" -> 1; "phon" -> 2; else -> 0 },
                { idx -> when (idx) { 0 -> vm.setNorm("band"); 1 -> vm.setNorm("hz", 1000.0); 2 -> vm.setNorm("phon", 60.0) } },
            )
        }
        labelled("Smooth") {
            val options = listOf(0.0 to "Off", 1.0 / 12 to "1/12", 1.0 / 6 to "1/6", 1.0 / 3 to "1/3")
            SmSegmented(
                options.map { it.second },
                options.indexOfFirst { kotlin.math.abs(it.first - state.smoothingOct) < 0.01 }.coerceAtLeast(0),
                { vm.setSmoothing(options[it].first) },
            )
        }
        SmSegmented(
            listOf("L", "R", "Avg"),
            when (state.channel) { "L" -> 0; "R" -> 1; else -> 2 },
            { idx -> vm.setChannel(when (idx) { 0 -> "L"; 1 -> "R"; else -> "avg" }) },
            enabled = state.channelsAvailable,
        )
        CmpSwitch("Baseline", state.baselineId != null) { on ->
            val base = ui.similarResultBaseId?.takeIf { ui.similarResult != null && ui.similarOverlay }
                ?: ui.similarBaseId ?: state.curves.firstOrNull { it.loaded }?.id
            vm.setBaseline(if (on) base else null)
        }
        trailing()
    }
}

/** Hides the matches from the graph and brings them back; the results stay listed either way. */
@Composable
private fun OverlayButton(vm: SharedCompareViewModel, ui: SharedCompareUi) {
    if (ui.similarResult != null) {
        SmButton(
            if (ui.similarOverlay) "Back to Compare" else "Show matches",
            { vm.setSimilarOverlay(!ui.similarOverlay) },
            horizontalPadding = 8.dp,
        )
    }
}

private fun graphCaption(ui: SharedCompareUi): String? {
    val sim = ui.similarResult?.takeIf { ui.similarOverlay }
    val warning = ui.render?.rigWarning?.takeIf { it.isNotBlank() }
    if (sim == null) return warning
    val sides = if (ui.state?.channel?.let { it != "avg" } == true) " Matches are averages: L / R changes your own curves only." else ""
    return similarRangeCaption(sim.rangeKey, sim.loHz, sim.hiHz, sim.trebleHalf) + sides
}

/** The curve list: the comparison, and while results are on the graph the ticked matches too, in the graph's colours. */
@Composable
private fun CompareCurveList(vm: SharedCompareViewModel, ui: SharedCompareUi, state: CmpState, surfaceArgb: Int, onEditCurve: (String) -> Unit, onStack: ((List<String>, String) -> Unit)? = null) {
    val ids = state.curves.map { it.id }
    var selected by remember(ids, ui.engineGeneration) { mutableStateOf(emptySet<String>()) }
    var anchor by remember(ids, ui.engineGeneration) { mutableStateOf(0) }
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val sim = ui.similarResult?.takeIf { ui.similarOverlay }
    val apart = sim?.similar.orEmpty().mapNotNull { r -> cmpCurveFor(state, r)?.let { it.id to r.rms } }.toMap()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (onStack != null && selected.isNotEmpty()) {
            SmText("${selected.size} selected · Ctrl or Shift to select")
            if (selected.size >= 2) {
                SmButton("Stack to source", { onStack(ids.filter { it in selected }, "source") })
                SmButton("Stack to target", { onStack(ids.filter { it in selected }, "target") })
            }
            SmButton("Clear selection", { selected = emptySet() })
        }
        state.curves.forEachIndexed { index, c ->
            Box(if (onStack == null) Modifier else Modifier.pointerInput(ids, c.id, ui.engineGeneration) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.type != PointerEventType.Press) continue
                        val keys = event.keyboardModifiers
                        when {
                            event.buttons.isSecondaryPressed -> onEditCurve(c.id)
                            keys.isShiftPressed -> selected = ids.slice(minOf(anchor, index)..maxOf(anchor, index)).toSet()
                            keys.isCtrlPressed -> {
                                anchor = index
                                selected = if (c.id in selected) selected - c.id else selected + c.id
                            }
                            else -> { anchor = index; continue }
                        }
                        event.changes.forEach { it.consume() }
                    }
                }
            }) {
            CmpCurveRow(
                curve = c,
                series = ui.render?.series?.firstOrNull { it.id == c.id },
                isBaseline = state.baselineId == c.id,
                isSimilarBase = c.id == if (sim != null) ui.similarResultBaseId else ui.similarBaseId,
                surfaceArgb = surfaceArgb,
                onToggleHide = { vm.setHidden(c.id, !c.hidden) },
                onRemove = { vm.remove(c.id) },
                onOpen = { onEditCurve(c.id) },
                apart = apart[c.id],
                selected = c.id in selected,
            )
            }
            if (c.variants.size > 1) app.squigmatch.shared.ui.components.SmDropdown(
                c.variants.getOrNull(c.variantIndex).orEmpty(), c.variants.indices.toList(),
                { c.variants[it] }, { vm.setVariant(c.id, it) }, label = "Variant",
            )
        }
        if (sim != null) {
            val colours = cmpSimilarColours(sim, ui.similarShown, state, t.dark)
            val extra = sim.similar.filter { it.id in ui.similarShown && cmpCurveFor(state, it) == null }
            if (extra.isNotEmpty()) SmText("Matches on the graph", color = t.tx2, size = d.small, weight = FontWeight.SemiBold)
            extra.forEach { r -> CmpMatchRow(r, colours[r.id].orEmpty(), surfaceArgb) { vm.toggleSimilarShown(r.id) } }
        }
    }
}

/** One ranked row, in the colour the graph and the curve list use for it. */
@Composable
private fun RankedRow(
    vm: SharedCompareViewModel, ui: SharedCompareUi, sim: SimilarResult, colours: Map<Int, String>, index: Int,
    surfaceArgb: Int, onUseInMatch: (curveId: String, side: String) -> Unit,
) {
    val t = LocalSmTokens.current
    val row = sim.similar[index]
    val hex = colours[row.id]
    val colour = hex?.let { cmpParseHexColour(it) }?.let { Color(cmpColourForSurface(it, surfaceArgb)) } ?: t.acText
    val mn = sim.similar.minOf { it.rms }
    val mx = sim.similar.maxOf { it.rms }
    SimilarListRow(
        rank = index + 1, row = row, freqs = sim.freqs, onGraph = row.id in ui.similarShown, swatchColour = colour,
        closenessFrac = (1.0 - (row.rms - mn) / (mx - mn + 1e-6) * 0.72).toFloat(),
        onToggle = { vm.toggleSimilarShown(row.id) },
        onUseTarget = { vm.useSimilarAsTarget(row, hex, onUseInMatch) },
        onAddCompare = { vm.addSimilarToCompare(row, hex) },
    )
}

private fun matchAB(state: CmpState?, onUseInMatch: (curveId: String, side: String) -> Unit) {
    val (a, b) = cmpMatchPair(state) ?: return
    onUseInMatch(a.id, "source")
    onUseInMatch(b.id, "target")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompareWidePage(
    onStack: ((List<String>, String) -> Unit)?,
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
    onExportPng: (FreqWindow, Float) -> Unit,
    exporting: Boolean,
    onCopyLink: () -> Unit,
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

    BoxWithConstraints(modifier.fillMaxSize()) {
    val roomy = maxWidth >= 1300.dp
    Column(Modifier.fillMaxSize().padding(start = Gap, end = Gap, bottom = Gap), Arrangement.spacedBy(Gap)) {
        if (ui.unrestored) CmpRestoreNotice(vm)

        // ---- Hero band
        SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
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
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            ui.hits.take(3).forEach { h ->
                                SmChip(cmpShortName(h.label, 34), onClick = { vm.addEntry(ui.addKind, h.id, 0, h.label); vm.search("") })
                            }
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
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
                // Find similar options, with a rule before them
                val rule = t.line2
                Column(
                    Modifier.weight(1.35f).drawBehind {
                        drawLine(rule, Offset(-7.dp.toPx(), 0f), Offset(-7.dp.toPx(), size.height), 1.dp.toPx())
                    },
                    Arrangement.spacedBy(6.dp),
                ) {
                    SmStepHeader("Find ${if (ui.addKind == "headphone") "headphones" else "IEMs"} that sound like")
                    FindSimilarOptionsPanel(ui, vm, surfaceArgb, onBrowse, compact = true)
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
            SmPane(Modifier.width(if (roomy) 280.dp else 236.dp).fillMaxHeight(), contentPadding = 10.dp, spacing = 10.dp) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
                    SmStepHeader(
                        "Curves on the graph",
                        trailing = { SmText("${state?.count ?: 0} of ${state?.cap ?: 10}", color = t.tx2, size = d.small, mono = true) },
                    )
                    if (state == null || state.curves.isEmpty()) {
                        SmText("Search above or click Browse… to add curves.", color = t.tx2, size = d.small, maxLines = 3)
                    } else {
                        CompareCurveList(vm, ui, state, surfaceArgb, onEditCurve, onStack)
                    }
                    ui.pending.forEach { p ->
                        SmText(if (p.error == null) "Downloading ${p.title}…" else "${p.title}: ${p.error}", color = if (p.error != null) t.bad else t.tx2, size = d.small, maxLines = 3)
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
                val tools: @Composable () -> Unit = {
                    OverlayButton(vm, ui)
                    SmButton(null, { view = FreqWindow.FULL; dbZoom = 1f }, icon = Icons.Rounded.RestartAlt, tooltip = "Reset zoom", contentDescription = "Reset zoom")
                }
                if (state != null) CompareGraphControls(vm, ui, state, tools)
                SharedCompareChart(
                    data = chartData,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    colors = colors,
                    freqWindow = view.toPair(),
                    onZoomGesture = { anchor, pan, zoom -> view = view.transformed(zoom, anchor, pan) },
                    onDoubleTap = { view = FreqWindow.FULL; dbZoom = 1f },
                    dbZoom = dbZoom,
                    onDbScale = { dbZoom = scaleDb(dbZoom, it) },
                )
                if (ui.render?.rigWarning?.isNotBlank() == true)
                    app.squigmatch.shared.match.ui.ConverterControl(vm.converterEngine, vm::converterChanged)
                SmText(
                    graphCaption(ui) ?: "Click any curve in the list to change colour, offset, baseline, or send to Match.",
                    color = if (ui.render?.rigWarning?.isNotBlank() == true && !(sim != null && ui.similarOverlay)) t.warn else t.tx2,
                    size = d.small,
                    maxLines = 3,
                )
            }

            // Right: Find similar ranked list
            SmPane(Modifier.width(if (roomy) 420.dp else 356.dp).fillMaxHeight(), contentPadding = 10.dp, spacing = 5.dp) {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    SmText(if (sim != null) "Sounds like ${sim.base.model}" else "Find similar", Modifier.weight(1f), size = 13.5.sp, weight = FontWeight.SemiBold, maxLines = 2)
                    if (sim != null && !ui.similarLoading) SmButton("Clear results", vm::clearSimilar, icon = Icons.Rounded.Close, horizontalPadding = 8.dp)
                }
                if (ui.similarLoading) {
                    FindSimilarProgressCard(
                        progress = ui.similarProgress,
                        onStop = vm::stopFindSimilar,
                    )
                } else if (sim == null) {
                    SmText("Pick a base measurement and press Find similar to see up to 25 closest models with an 8-band EQ preview for each.", color = t.tx2, size = d.small, maxLines = 6)
                } else {
                    val notes = listOfNotNull(
                        "${sim.fetchedOnline} fetched online".takeIf { sim.fetchedOnline > 0 },
                        "Stopped early".takeIf { sim.stopped },
                    ).joinToString(" · ")
                    if (notes.isNotBlank()) SmText(notes, color = t.tx2, size = d.small, maxLines = 2)
                    if (sim.note.isNotBlank()) {
                        SmText(sim.note, color = t.warn, size = d.small, maxLines = 3)
                    }
                    if (sim.similar.isEmpty()) {
                        if (sim.note.isBlank()) {
                            SmText("No similar curves found.", color = t.tx2, size = d.small, maxLines = 4)
                        }
                    } else {
                        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                            SmText("Closest first · tick to show on the graph", Modifier.weight(1f), color = t.tx2, size = d.small, maxLines = 2)
                            SmText("${ui.similarShown.size} of $MAX_SIMILAR_SHOWN", color = t.tx2, size = d.small, mono = true)
                        }
                        val colours = cmpSimilarColours(sim, ui.similarShown, state, t.dark)
                        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            itemsIndexed(sim.similar, key = { _, r -> r.id }) { i, _ ->
                                RankedRow(vm, ui, sim, colours, i, surfaceArgb, onUseInMatch)
                            }
                        }
                    }
                }
            }
        }

        // ---- Bottom bar
        SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(if (roomy) 8.dp else 6.dp), Alignment.CenterVertically) {
                if (roomy) SmText("Share", color = t.tx2, weight = FontWeight.SemiBold)
                SmButton("sm2 code", onOpenShare, icon = Icons.Rounded.Link, horizontalPadding = 8.dp)
                SmButton("squig.link", onCopyLink, enabled = ui.count > 0, horizontalPadding = 8.dp, tooltip = "Copy a squig.link address of this comparison")
                Box(Modifier.width(1.dp).height(26.dp).background(t.line2))
                if (roomy) SmText("Export", color = t.tx2, weight = FontWeight.SemiBold)
                SmButton(if (exporting) "Saving\u2026" else "PNG", { onExportPng(view, dbZoom) }, enabled = chartData?.isEmpty == false && !exporting, icon = Icons.Rounded.Image, horizontalPadding = 8.dp, contentDescription = "Export PNG")
                SmButton("CSV", onExportCsv, enabled = ui.count > 0, icon = Icons.Rounded.TableChart, horizontalPadding = 8.dp)
                SmButton("Save set", onOpenSets, icon = Icons.Rounded.BookmarkAdd, horizontalPadding = 8.dp)
                SmButton("Clear", { vm.clear(keepPinned = true) }, enabled = ui.count > 0, horizontalPadding = 8.dp)
                Box(Modifier.weight(1f)) {
                    ui.message?.let { SmText(it, color = t.tx2, size = d.small, maxLines = 2) }
                }
                val pair = cmpMatchPair(state)
                Column(Modifier.widthIn(max = 320.dp)) {
                    if (pair == null) {
                        SmText("Add two curves to match them", color = t.tx2, size = d.small)
                    } else {
                        SmText("A = ${pair.first.title()}", color = t.tx2, size = d.small)
                        SmText("B = ${pair.second.title()}", color = t.tx2, size = d.small)
                    }
                }
                SmButton(
                    "Match A \u2192 B",
                    { matchAB(state, onUseInMatch) },
                    enabled = pair != null,
                    kind = SmButtonKind.Primary,
                    icon = Icons.AutoMirrored.Rounded.CompareArrows,
                    horizontalPadding = 12.dp,
                )
            }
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
    onExportPng: (FreqWindow, Float) -> Unit,
    exporting: Boolean,
    onCopyLink: () -> Unit,
    onEditCurve: (String) -> Unit,
    onUseInMatch: (curveId: String, side: String) -> Unit,
    onSettings: (() -> Unit)?,
    modifier: Modifier,
) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val state = ui.state
    val sim = ui.similarResult
    val overlaid = sim != null && ui.similarOverlay
    val surfaceArgb = colors.background.toArgb()
    var view by remember { mutableStateOf(FreqWindow.FULL) }
    var dbZoom by remember { mutableFloatStateOf(1f) }
    val eligibleBases = state?.curves.orEmpty().filter { !it.isTarget && it.loaded }
    // with nothing to compare yet, adding a curve comes first; after that Find similar does
    val addFirst = eligibleBases.isEmpty()

    fun LazyListScope.add() = item("add") {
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
                            Modifier.fillMaxWidth().heightIn(min = d.target).clip(RoundedCornerShape(8.dp)).background(t.s2)
                                .clickable(role = Role.Button) { vm.addEntry(ui.addKind, h.id, 0, h.label); vm.search("") }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) { SmText(h.label, maxLines = 2) }
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SmButton("Browse", onBrowse, enabled = ui.indexReady, icon = Icons.Rounded.FolderOpen, horizontalPadding = 10.dp)
                SmButton("Target", onPickTarget, icon = Icons.Rounded.Add, horizontalPadding = 10.dp)
                SmButton("File", onImportFile, icon = Icons.Rounded.FileOpen, horizontalPadding = 10.dp)
                SmButton("CSV", onExportCsv, enabled = ui.count > 0, icon = Icons.Rounded.TableChart, horizontalPadding = 10.dp)
                SmButton(if (exporting) "Saving\u2026" else "PNG", { onExportPng(view, dbZoom) }, enabled = chartData?.isEmpty == false && !exporting, icon = Icons.Rounded.Image, horizontalPadding = 10.dp, contentDescription = "Export PNG")
                SmButton("squig.link", onCopyLink, enabled = ui.count > 0, icon = Icons.Rounded.Link, horizontalPadding = 10.dp)
            }
        }
    }

    fun LazyListScope.find() = item("find") {
        SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 8.dp) {
            SmStepHeader("Find ${if (ui.addKind == "headphone") "headphones" else "IEMs"} that sound like")
            FindSimilarOptionsPanel(ui, vm, surfaceArgb, onBrowse) {
                SmButton(
                    if (ui.similarLoading) "Finding…" else "Find similar",
                    vm::findSimilar, Modifier.fillMaxWidth(),
                    kind = SmButtonKind.Primary, enabled = eligibleBases.isNotEmpty() && !ui.similarLoading,
                    icon = Icons.Rounded.AutoAwesome,
                )
                if (ui.similarLoading) FindSimilarProgressCard(progress = ui.similarProgress, onStop = vm::stopFindSimilar)
            }
        }
    }

    SmBackdrop(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            SmPhoneBar(
                "Compare", Modifier.statusBarsPadding(),
                actions = {
                    SmButton(null, onBrowse, enabled = ui.indexReady, icon = Icons.Rounded.Add, contentDescription = "Add a curve from the library")
                    SmButton(null, onOpenShare, icon = Icons.Rounded.Share, contentDescription = "Share")
                    SmButton(null, onOpenSets, icon = Icons.Rounded.Bookmarks, contentDescription = "Saved sets")
                    if (onSettings != null) SmButton(null, onSettings, icon = Icons.Rounded.Settings, contentDescription = "Settings")
                },
            )
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ui.busy?.let { busyText ->
                    item("busy") {
                        SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(18.dp), color = t.acText, strokeWidth = 2.dp)
                                SmText(busyText, color = t.tx2, size = d.small, maxLines = 2)
                            }
                        }
                    }
                }
                if (ui.unrestored) item("unrestored") { CmpRestoreNotice(vm) }
                ui.message?.let { msg ->
                    item("message") {
                        SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp) {
                            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                                SmText(msg, Modifier.weight(1f), color = t.tx, size = d.small, maxLines = 4)
                                SmButton("OK", vm::messageShown, horizontalPadding = 8.dp)
                            }
                        }
                    }
                }
                if (addFirst) add()
                find()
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
                                        maxLines = 3,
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
                            SharedCompareChart(
                                data = chartData,
                                modifier = Modifier.fillMaxWidth().height(if (overlaid) 360.dp else 280.dp),
                                colors = colors,
                                freqWindow = view.toPair(),
                                onZoomGesture = { anchor, pan, zoom -> view = view.transformed(zoom, anchor, pan) },
                                onDoubleTap = { view = FreqWindow.FULL; dbZoom = 1f },
                                dbZoom = dbZoom,
                                onDbScale = { dbZoom = scaleDb(dbZoom, it) },
                            )
                            if (state != null) CompareGraphControls(vm, ui, state) { OverlayButton(vm, ui) }
                            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                                SmText("%.1f×".format(view.zoom), Modifier.weight(1f), color = t.tx2, size = d.small, mono = true)
                                SmButton(null, { view = view.transformed(2f, 0.5f) }, icon = Icons.Rounded.ZoomIn, contentDescription = "Zoom in")
                                SmButton(null, { view = view.transformed(0.5f, 0.5f) }, icon = Icons.Rounded.ZoomOut, contentDescription = "Zoom out")
                                SmButton(null, { view = FreqWindow.FULL; dbZoom = 1f }, icon = Icons.Rounded.RestartAlt, contentDescription = "Reset zoom")
                            }
                            graphCaption(ui)?.let {
                                SmText(it, color = if (!overlaid) t.warn else t.tx2, size = d.small, maxLines = 4)
                            }
                        }
                    }
                }
                if (sim != null && !ui.similarLoading) {
                    item("similar") {
                        SmPane(Modifier.fillMaxWidth(), contentPadding = 10.dp, spacing = 6.dp) {
                            SmText("Sounds like ${sim.base.model}", size = 16.sp, weight = FontWeight.SemiBold, maxLines = 3)
                            SmButton("Clear results", vm::clearSimilar, icon = Icons.Rounded.Close, horizontalPadding = 10.dp)
                            val online = if (sim.fetchedOnline > 0) " (${sim.fetchedOnline} fetched online)" else ""
                            val stopped = if (sim.stopped) " · Stopped early" else ""
                            SmText("${sim.similar.size} closest of ${sim.checked} checked$online$stopped · tick to show", color = t.tx2, size = d.small, maxLines = 3)
                            if (sim.note.isNotBlank()) SmText(sim.note, color = t.warn, size = d.small, maxLines = 4)
                            if (sim.similar.isEmpty()) {
                                if (sim.note.isBlank()) SmText("No similar curves found.", color = t.tx2, size = d.small, maxLines = 3)
                            } else {
                                val colours = cmpSimilarColours(sim, ui.similarShown, state, t.dark)
                                sim.similar.indices.forEach { i -> RankedRow(vm, ui, sim, colours, i, surfaceArgb, onUseInMatch) }
                            }
                        }
                    }
                }
                if (state != null) {
                    item("curves") {
                        SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 8.dp) {
                            SmStepHeader("Curves (${state.count})", trailing = { SmButton("Clear", { vm.clear(true) }, enabled = ui.count > 0, horizontalPadding = 8.dp) })
                            CompareCurveList(vm, ui, state, surfaceArgb, onEditCurve)
                            SmStepHeader("References", trailing = { SmButton("Add", onPickRef, icon = Icons.Rounded.Add, horizontalPadding = 8.dp) })
                            state.references.forEach { r ->
                                CmpReferenceRow(r, ui.render?.series?.firstOrNull { it.id == r.id }, surfaceArgb, { vm.setRefHidden(r.id, !r.hidden) }, { vm.removeReference(r.id) })
                            }
                        }
                    }
                }
                if (!addFirst) add()
                if (state != null) {
                    item("tilt") {
                        SmPane(Modifier.fillMaxWidth(), contentPadding = 12.dp, spacing = 6.dp) {
                            CmpTiltPanel(state, onChange = vm::setTilt, onReset = vm::resetTilt, compact = false)
                        }
                    }
                }
            }
            // Match A -> B, floating above the tabs
            val pair = cmpMatchPair(state)
            SmFloatingBar(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp)) {
                Column(Modifier.weight(1f)) {
                    if (pair == null) {
                        SmText("Add two curves to match them", color = t.tx2, size = d.small, maxLines = 2)
                    } else {
                        SmText("A ${pair.first.title()}", size = d.small, weight = FontWeight.SemiBold, maxLines = 2)
                        SmText("B ${pair.second.title()}", size = d.small, weight = FontWeight.SemiBold, maxLines = 2)
                    }
                }
                SmButton(
                    "Match A \u2192 B",
                    { matchAB(state, onUseInMatch) },
                    enabled = pair != null,
                    kind = SmButtonKind.Primary,
                    icon = Icons.AutoMirrored.Rounded.CompareArrows,
                    horizontalPadding = 12.dp,
                )
            }
        }
    }
}
