package app.squigmatch.android.ui

import app.squigmatch.shared.match.canFit
import app.squigmatch.shared.match.fitButtonLabel
import app.squigmatch.shared.match.sendLabel
import app.squigmatch.shared.match.thumbnailKeys
import app.squigmatch.shared.match.thumbnailPoints
import app.squigmatch.shared.match.thumbnailVisible
import app.squigmatch.shared.settings.Defaults

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import app.squigmatch.android.KINDS
import app.squigmatch.android.MainViewModel
import app.squigmatch.android.SOURCE
import app.squigmatch.android.TARGET
import app.squigmatch.android.UiState
import app.squigmatch.android.presets.SavePresetDialog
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

/**
 * The Match tab on the shared design system (Reference design 2, phone layout): the kind and index status, one card with
 * 1 Source and 2 Target and the swap between them, the result and its big Fit EQ button, the chart, then 3 Fit settings
 * and 4 Shape the target, with Next steps and Export once there is a fit. Fit also floats above the tab bar. A finished fit
 * scrolls the page to the result.
 *
 * The colours, the sizes and Flat or Glass come from the app's theme setting ([SmAppTheme]).
 * [onLoadFit], [onSendToDevice] and [onSavePreset] are the hand-offs to the other tabs (the app does them).
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MatchScreen(
    state: UiState,
    vm: MainViewModel,
    defaults: Defaults,
    onSettings: () -> Unit,
    onLoadFit: () -> Unit,
    onSavePreset: (name: String, presetKind: String) -> Unit,
    onSendToDevice: () -> Unit,
    onCompare: (String) -> Unit = {},
    say: (String) -> Unit,
) = SmAppTheme {
    val t = LocalSmTokens.current
    val colors = matchChartColors()
    val engine = state.engine
    val listState = rememberLazyListState()

    val set = engine?.settings
    val sourceLoaded = engine?.side(SOURCE)?.loaded == true
    val targetLoaded = engine?.side(TARGET)?.loaded == true || set?.targetCurve != null
    val hasResult = state.chart != null && engine != null
    val firstRun = engine != null && !sourceLoaded && !targetLoaded && state.loading.isEmpty() && !hasResult

    // The page, top to bottom (the keys tell where the result starts, for the scroll after a fit).
    val keys = buildList {
        add("kind"); add("status")
        if (engine != null) {
            if (firstRun) add("guide")
            add("pick"); add("summary")
            if (hasResult) add("chart")
            add("fit"); add("shape")
            if (hasResult) { add("next"); add("export") }
        }
    }
    val scope = rememberCoroutineScope()
    val scrollToResult: () -> Unit = {
        val at = keys.indexOf("summary")
        if (at >= 0) scope.launch { listState.animateScrollToItem(at) }
    }

    // A fit that has just finished: show its result.
    var wasFitting by remember { mutableStateOf(false) }
    LaunchedEffect(state.fitting) {
        val resultAt = keys.indexOf("summary")
        if (wasFitting && !state.fitting && resultAt >= 0 && engine?.curves?.filters?.isNotEmpty() == true) {
            listState.animateScrollToItem(resultAt)
        }
        wasFitting = state.fitting
    }

    val barVisible = engine != null && !WindowInsets.isImeVisible
    // The floating bar's real height (with the 12 dp under it and the navigation bar when the app's own bar is hidden): the page ends 16 dp above it.
    var barHeightPx by remember { mutableStateOf(0) }
    val barRoom = with(LocalDensity.current) { barHeightPx.toDp() }
    SmBackdrop(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            SmPhoneBar(
                "Match", Modifier.statusBarsPadding(),
                chip = engine?.connected?.let { name -> { SmDeviceChip(name) } },
                actions = {
                    if (thumbnailVisible(state.chart)) GraphThumbnail(state.chart, colors, onClick = scrollToResult)
                    SmButton(null, onSettings, icon = Icons.Rounded.Settings, contentDescription = "Settings")
                },
            )
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().imePadding(),  // the page ends above the keyboard
                // room under the last card for the floating bar, measured (see barHeightPx)
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = if (barVisible) barRoom + 16.dp else if (engine != null) 24.dp else 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item(key = "kind") {
                    SmSegmented(
                        KINDS.map { it.second }, KINDS.indexOfFirst { it.first == state.kind }.coerceAtLeast(0),
                        { vm.setKind(KINDS[it].first) }, Modifier.fillMaxWidth(),
                        enabled = state.engine != null,  // not before the engine has started
                    )
                }
                item(key = "status") {
                    SmPane(Modifier.animateItem()) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            AnimatedVisibility(visible = !state.indexReady) { LoadingIndicator(Modifier.size(40.dp)) }
                            SmText(state.status, Modifier.weight(1f), maxLines = 4)
                            // The database re-index (it was in the overflow menu; it is a plain button now)
                            SmButton("Re-index", vm::reindex, enabled = state.indexReady)
                        }
                    }
                }
                if (engine != null) {
                    if (firstRun) item(key = "guide") { GuideCard(Modifier.animateItem()) }

                    item(key = "pick") {
                        SmPane(Modifier.animateItem(), spacing = 12.dp) {
                            SideBlock(SOURCE, 1, state, engine, vm, colors.source, onCompare = onCompare)
                            SmSwapRow(vm::swap)
                            SideBlock(TARGET, 2, state, engine, vm, colors.target, onCompare = onCompare)
                        }
                    }
                    item(key = "summary") { SummaryCard(state, engine, vm, Modifier.animateItem()) }
                    if (hasResult) item(key = "chart") { ResultCard(state, engine, Modifier.animateItem(), onConverterChanged = vm::refreshState) }
                    item(key = "fit") { FitCard(state, engine, vm, Modifier.animateItem()) }
                    item(key = "shape") { ShapeCard(engine, vm, Modifier.animateItem()) }

                    if (hasResult) {
                        item(key = "next") {
                            NextSteps(
                                enabled = engine.curves.filters.isNotEmpty() && !state.fitting,
                                engine = engine, say = say,
                                onLoadFit = onLoadFit, onSavePreset = onSavePreset, onSendToDevice = onSendToDevice,
                                modifier = Modifier.animateItem(),
                            )
                        }
                        item(key = "export") { ExportPanel(engine, vm, say, enabled = engine.curves.filters.isNotEmpty() && !state.fitting, Modifier.animateItem()) }
                    }
                }
            }
        }
        if (engine != null) {
            // Flat: the page fades out under the bar, as in the reference; Glass shows the cards through the glass
            if (barVisible && !t.glass) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(110.dp).background(Brush.verticalGradient(listOf(Color.Transparent, t.bg))))
            }
            if (barVisible) FitFloatingBar(
                state, engine, vm,
                Modifier.align(Alignment.BottomCenter).onSizeChanged { barHeightPx = it.height }
                    .windowInsetsPadding(WindowInsets.navigationBars).padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            )
        }
    }
}

/** The result at a glance and the big Fit EQ button: the error before and after, how many filters, and the Fit action. */
@Composable
private fun SummaryCard(state: UiState, engine: app.squigmatch.shared.EngineState, vm: MainViewModel, modifier: Modifier = Modifier) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    val set = engine.settings
    val curves = engine.curves
    val ready = canFit(engine.side(SOURCE).loaded, engine.side(TARGET).loaded, set.targetCurve != null, state.indexReady, state.fitting)
    SmPane(modifier, spacing = 12.dp) {
        val after = curves.errorAfter
        if (after != null && curves.filters.isNotEmpty()) {
            SmResultFigure(
                "Error up to 8 kHz", "%.2f dB".format(after), from = curves.errorBefore?.let { "from %.2f".format(it) },
                detail = "${curves.filters.size} filters · preamp %.1f dB".format(curves.preamp),
            )
        } else {
            SmText("No fit yet. Pick a source and a target, then Fit EQ.", color = t.tx2, size = d.small, maxLines = 3)
        }
        SmButton(
            if (state.fitting) "Fitting…" else fitButtonLabel(set.nBands, engine.placeboBands), vm::fit,
            Modifier.fillMaxWidth().height(56.dp), kind = SmButtonKind.Primary, enabled = ready, icon = Icons.Rounded.AutoFixHigh, textSize = 16.sp,
        )
    }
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

/** Export formats, all visible: Wavelet, Wavelet clone, ParametricEQ, Device PEQ, then Save / Share / Copy. */
@Composable
private fun ExportPanel(engine: app.squigmatch.shared.EngineState, vm: MainViewModel, say: (String) -> Unit, enabled: Boolean, modifier: Modifier = Modifier) {
    var formatKey by rememberSaveable { mutableStateOf("") }
    val formats = engine.formats.map { it.key to it.label }
    SmPane(modifier, spacing = 12.dp) {
        SmStepHeader("Export")
        SmText("Take the EQ to your player", color = LocalSmTokens.current.tx2, size = LocalSmDensity.current.small)
        ExportActions(
            formats = formats,
            format = formatKey.ifBlank { formats.firstOrNull()?.first.orEmpty() },
            onFormat = { formatKey = it },
            ready = enabled,
            export = { vm.export(it) },
            say = say,
        )
    }
}

/** First launch: what the page is for, in three lines. Gone once something is chosen. */
@Composable
private fun GuideCard(modifier: Modifier = Modifier) {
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
private fun NextSteps(
    enabled: Boolean,
    engine: app.squigmatch.shared.EngineState,
    say: (String) -> Unit,
    onLoadFit: () -> Unit,
    onSavePreset: (name: String, presetKind: String) -> Unit,
    onSendToDevice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var saving by rememberSaveable { mutableStateOf(false) }
    SmPane(modifier, spacing = 10.dp) {
        SmStepHeader("Next steps")
        SmText("Use the EQ you just made", color = LocalSmTokens.current.tx2, size = LocalSmDensity.current.small)
        SmButton(
            sendLabel(engine.settings.deviceConnected), onSendToDevice, Modifier.fillMaxWidth().height(56.dp),
            kind = SmButtonKind.Primary, enabled = enabled, icon = Icons.Rounded.Usb,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmButton("Edit in editor", onLoadFit, Modifier.weight(1f).height(56.dp), kind = SmButtonKind.Tonal, enabled = enabled, icon = Icons.Rounded.Tune)
            SmButton("Save as preset", { saving = true }, Modifier.weight(1f).height(56.dp), kind = SmButtonKind.Tonal, enabled = enabled, icon = Icons.Rounded.BookmarkAdd)
        }
    }
    if (saving) {
        SavePresetDialog(
            onDismiss = { saving = false },
            onSave = { name, presetKind -> saving = false; onSavePreset(name, presetKind) },
        )
    }
}
