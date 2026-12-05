package app.squigmatch.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import app.squigmatch.android.KINDS
import app.squigmatch.android.MainViewModel
import app.squigmatch.android.SOURCE
import app.squigmatch.android.TARGET
import app.squigmatch.android.UiState
import app.squigmatch.android.chart.ChartColors
import app.squigmatch.android.presets.SavePresetDialog

/**
 * The Match tab: the three steps on one page. 1 Pick what you have and what you want, 2 Fit, 3 Result and what to do
 * with it. Fit sits in a bar above the tab bar, and a finished fit scrolls the page to step 3.
 *
 * [onLoadFit], [onSendToDevice] and [onSavePreset] are the hand-offs to the other tabs (the app does them).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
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
) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val colors = ChartColors.fromScheme()
    val engine = state.engine
    val listState = rememberLazyListState()
    var menu by remember { mutableStateOf(false) }
    val baseline = remember(defaults) { baselineSettings(defaults) }

    val set = engine?.settings
    val sourceLoaded = engine?.side(SOURCE)?.loaded == true
    val targetLoaded = engine?.side(TARGET)?.loaded == true || set?.targetCurve != null
    val hasResult = state.chart != null && engine != null
    val firstRun = engine != null && !sourceLoaded && !targetLoaded && state.loading.isEmpty() && !hasResult
    val summary = if (engine == null || set == null) null else pickSummary(
        engine.side(SOURCE).short.takeIf { sourceLoaded }.orEmpty(),
        (set.targetCurve?.name ?: engine.side(TARGET).short).takeIf { targetLoaded }.orEmpty(),
    )

    // The page, top to bottom: the key of each item (also tells where step 3 starts for the scroll after a fit).
    val keys = buildList {
        add("kind"); add("status")
        if (engine != null) {
            if (firstRun) add("guide")
            add("step1"); add("source"); add("swap"); add("target")
            add("step2"); add("fit")
            if (hasResult) { add("step3"); add("result"); add("next") }
        }
    }

    // A fit that has just finished: show its result.
    var wasFitting by remember { mutableStateOf(false) }
    LaunchedEffect(state.fitting) {
        val resultAt = keys.indexOf("step3")
        if (wasFitting && !state.fitting && resultAt >= 0 && engine?.curves?.filters?.isNotEmpty() == true) {
            listState.animateScrollToItem(resultAt)
        }
        wasFitting = state.fitting
    }

    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("Match") },
                subtitle = { Text("Make one sound like another") },
                actions = {
                    IconButton(onClick = onSettings) { Icon(Icons.Rounded.Settings, contentDescription = "Settings") }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text("Re-index the database") },
                                enabled = state.indexReady,
                                onClick = { menu = false; vm.reindex() },
                            )
                        }
                    }
                },
                scrollBehavior = scroll,
            )
        },
        bottomBar = { if (engine != null) FitBar(state, engine, vm) },
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().imePadding(),  // the page ends above the keyboard
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "kind") {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    KINDS.forEachIndexed { i, (key, label) ->
                        SegmentedButton(
                            selected = state.kind == key,
                            onClick = { vm.setKind(key) },
                            enabled = state.engine != null,  // not before the engine has started
                            shape = SegmentedButtonDefaults.itemShape(index = i, count = KINDS.size),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(label) }
                    }
                }
            }
            item(key = "status") {
                Surface(
                    shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth().animateItem(),
                ) {
                    Row(
                        Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AnimatedVisibility(visible = !state.indexReady) { LoadingIndicator(Modifier.size(40.dp)) }
                        Text(state.status, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    }
                }
            }
            if (engine != null) {
                if (firstRun) item(key = "guide") { GuideCard(Modifier.animateItem()) }

                item(key = "step1") { StepHeader(1, "Pick what you have and what you want", summary, done = summary != null, Modifier.animateItem()) }
                item(key = "source") { SideCard(SOURCE, state, engine, vm, colors.source, Modifier.animateItem(), onCompare = onCompare) }
                item(key = "swap") { SwapButton(vm::swap, Modifier.animateItem()) }
                item(key = "target") { SideCard(TARGET, state, engine, vm, colors.target, Modifier.animateItem(), onCompare = onCompare) }
                // Slot for the local measurement import / stacking (step 1 extras) goes here.

                item(key = "step2") { StepHeader(2, "Fit", if (summary != null) "${engine.settings.nBands} bands" else null, done = hasResult, Modifier.animateItem()) }
                item(key = "fit") { FitCard(state, engine, vm, baseline, Modifier.animateItem()) }

                if (hasResult) {
                    item(key = "step3") { StepHeader(3, "Result", engine.curves.errorSummary(), done = engine.curves.filters.isNotEmpty(), Modifier.animateItem()) }
                    item(key = "result") { ResultCard(state, engine, Modifier.animateItem(), onConverterChanged = vm::refreshState) }
                    item(key = "next") {
                        NextSteps(
                            enabled = engine.curves.filters.isNotEmpty() && !state.fitting,
                            engine = engine, vm = vm, say = say,
                            onLoadFit = onLoadFit, onSavePreset = onSavePreset, onSendToDevice = onSendToDevice,
                            modifier = Modifier.animateItem(),
                        )
                    }
                }
            }
        }
    }
}

/** "1.20 → 0.45 dB" for the step 3 header, or null before there is an EQ. */
private fun app.squigmatch.android.Curves.errorSummary(): String? {
    val before = errorFullBefore ?: return null
    val after = errorFullAfter ?: return null
    return "%.2f → %.2f dB".format(before, after)
}

/** A numbered step's heading: the number, the title and a one-line summary once there is something to say. */
@Composable
private fun StepHeader(n: Int, title: String, summary: String?, done: Boolean, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(
            shape = CircleShape, modifier = Modifier.size(32.dp),
            color = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    "$n", style = MaterialTheme.typography.titleSmall,
                    color = if (done) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (summary != null) {
                Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

/** First launch: what the page is for, in three lines. Gone once something is chosen. */
@Composable
private fun GuideCard(modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("How it works", style = MaterialTheme.typography.titleMedium)
            listOf(
                "1  Pick what you have and what you want to sound like.",
                "2  Fit: SquigMatch builds the EQ that gets you there.",
                "3  Send it to your DAC, or export it for your player.",
            ).forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

/** What to do with the fit: load it in the editor, save it as a preset, export it, or send it to a DAC. */
@Composable
private fun NextSteps(
    enabled: Boolean,
    engine: app.squigmatch.android.EngineState,
    vm: MainViewModel,
    say: (String) -> Unit,
    onLoadFit: () -> Unit,
    onSavePreset: (name: String, presetKind: String) -> Unit,
    onSendToDevice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var exporting by rememberSaveable { mutableStateOf(false) }
    var saving by rememberSaveable { mutableStateOf(false) }
    var formatKey by rememberSaveable { mutableStateOf("") }
    val formats = engine.formats.map { it.key to it.label }
    SectionCard(
        title = "Next steps", subtitle = "Use the EQ you just made", modifier = modifier,
        container = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Button(onClick = onSendToDevice, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Icon(Icons.Rounded.Usb, null, Modifier.size(ButtonDefaults.IconSize))
            Text("Send to DAC", Modifier.padding(start = 8.dp))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = onLoadFit, enabled = enabled, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                Icon(Icons.Rounded.Tune, null, Modifier.size(ButtonDefaults.IconSize))
                Text("Edit in editor", Modifier.padding(start = 6.dp), maxLines = 1)
            }
            FilledTonalButton(onClick = { saving = true }, enabled = enabled, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                Icon(Icons.Rounded.BookmarkAdd, null, Modifier.size(ButtonDefaults.IconSize))
                Text("Save as preset", Modifier.padding(start = 6.dp), maxLines = 1)
            }
        }
        FilledTonalButton(onClick = { exporting = true }, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Icon(Icons.Rounded.FileDownload, null, Modifier.size(ButtonDefaults.IconSize))
            Text("Export", Modifier.padding(start = 8.dp))
        }
    }
    if (exporting) {
        ExportSheet(
            title = "Export the fit",
            formats = formats,
            format = formatKey.ifBlank { formats.firstOrNull()?.first.orEmpty() },
            onFormat = { formatKey = it },
            ready = enabled,
            export = { vm.export(it) },
            say = say,
            onDismiss = { exporting = false },
        )
    }
    if (saving) {
        SavePresetDialog(
            onDismiss = { saving = false },
            onSave = { name, presetKind -> saving = false; onSavePreset(name, presetKind) },
        )
    }
}
