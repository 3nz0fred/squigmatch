package app.squigmatch.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import app.squigmatch.android.device.DeviceScreen
import app.squigmatch.android.device.DeviceViewModel
import app.squigmatch.android.eq.toDocument
import android.app.Activity
import android.hardware.usb.UsbManager
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import app.squigmatch.android.eq.EqEditorScreen
import app.squigmatch.android.eq.EqEditorViewModel
import app.squigmatch.android.presets.PresetLibraryScreen
import app.squigmatch.android.presets.PresetsViewModel
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.squigmatch.android.KINDS
import app.squigmatch.android.MainViewModel
import app.squigmatch.android.SOURCE
import app.squigmatch.android.TARGET
import app.squigmatch.android.UiState
import app.squigmatch.android.chart.ChartColors

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SquigMatchApp(vm: MainViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var inSettings by rememberSaveable { mutableStateOf(false) }
    var jumpToAbout by rememberSaveable { mutableStateOf(false) }
    var inEditor by rememberSaveable { mutableStateOf(false) }
    var inPresets by rememberSaveable { mutableStateOf(false) }
    var inDevice by rememberSaveable { mutableStateOf(false) }
    var usbIntentHandled by rememberSaveable { mutableStateOf(false) }
    // Launched by plugging a supported USB device in: open Device EQ once.
    val launchIntent = (LocalContext.current as? Activity)?.intent
    LaunchedEffect(Unit) {
        if (!usbIntentHandled && launchIntent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) inDevice = true
        usbIntentHandled = true
    }

    LaunchedEffect(state.error) {
        val e = state.error ?: return@LaunchedEffect
        snackbar.showSnackbar(e)
        vm.errorShown()
    }

    LaunchedEffect(state.startupUpdate) {
        val update = state.startupUpdate ?: return@LaunchedEffect
        val result = snackbar.showSnackbar(
            message = "SquigMatch ${update.version} is available",
            actionLabel = "Update",
            withDismissAction = true,
        )
        vm.startupUpdateSeen()
        if (result == SnackbarResult.ActionPerformed) {
            inSettings = true
            jumpToAbout = true
        }
    }

    BackHandler(enabled = inSettings) { inSettings = false }

    // The EQ editor's state lives in its own ViewModel for the whole run of the app.
    val eqVm: EqEditorViewModel = viewModel()
    // The preset library's state (My Library, search, the Discover results) lives for the whole run too.
    val presetsVm: PresetsViewModel = viewModel()
    // Attached USB devices and what was read from them live for the whole run too.
    val deviceVm: DeviceViewModel = viewModel()

    when {
        // Device EQ comes first: "Open in EQ editor" leaves it for the editor, and Back from there returns to the main page.
        inDevice -> DeviceScreen(
            vm = deviceVm,
            fitKind = if (state.chart != null) state.kind else null,
            editorEq = { eqVm.ui.value.eq.toDocument() },
            onBack = { inDevice = false },
            onOpenInEditor = { doc, name ->
                eqVm.loadPreset(doc, name)
                inDevice = false
                inEditor = true
            },
        )
        // Presets come first: from the editor, Back returns to the editor (inEditor stays on underneath).
        inPresets -> PresetLibraryScreen(
            vm = presetsVm,
            onBack = { inPresets = false },
            onOpenInEditor = { preset, savedCopy ->
                eqVm.loadPreset(preset.eq, preset.name, savedCopy)
                inPresets = false
                inEditor = true
            },
        )
        inEditor -> EqEditorScreen(
            vm = eqVm, kind = state.kind, chart = state.chart,
            onBack = { inEditor = false },
            onPresets = { inPresets = true },
        )
        inSettings -> SettingsScreen(
            state = state, settings = settings, vm = vm, snackbar = snackbar,
            jumpToAbout = jumpToAbout, onAboutShown = { jumpToAbout = false },
            onBack = { inSettings = false },
        )
        else -> MainScreen(
            state = state, vm = vm, snackbar = snackbar,
            onSettings = { inSettings = true },
            onEditor = { inEditor = true },
            onPresets = { inPresets = true },
            onDevice = { inDevice = true },
            onEditByHand = {
                eqVm.loadFromFit(state.kind)
                inEditor = true
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MainScreen(
    state: UiState,
    vm: MainViewModel,
    snackbar: SnackbarHostState,
    onSettings: () -> Unit,
    onEditor: () -> Unit,
    onPresets: () -> Unit,
    onDevice: () -> Unit,
    onEditByHand: () -> Unit,
) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val colors = ChartColors.fromScheme()
    val engine = state.engine

    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("SquigMatch") },
                subtitle = { Text("Make one sound like another") },
                actions = {
                    IconButton(onClick = onPresets) {
                        Icon(Icons.Rounded.LibraryMusic, contentDescription = "Presets")
                    }
                    IconButton(onClick = onDevice) {
                        Icon(Icons.Rounded.Usb, contentDescription = "Device EQ")
                    }
                    IconButton(onClick = onEditor) {
                        Icon(Icons.Rounded.Tune, contentDescription = "EQ editor")
                    }
                    IconButton(onClick = vm::reindex, enabled = state.indexReady) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Re-index the database")
                    }
                    IconButton(onClick = onSettings) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Settings")
                    }
                },
                scrollBehavior = scroll,
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().imePadding(),  // the page ends above the keyboard
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "kind") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    KINDS.forEach { (key, label) ->
                        ToggleButton(
                            checked = state.kind == key, onCheckedChange = { vm.setKind(key) },
                            enabled = state.engine != null,  // not before the engine has started
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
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
                item(key = "source") { SideCard(SOURCE, state, engine, vm, colors.source, Modifier.animateItem()) }
                item(key = "swap") { SwapButton(vm::swap, Modifier.animateItem()) }
                item(key = "target") { SideCard(TARGET, state, engine, vm, colors.target, Modifier.animateItem()) }
                item(key = "fit") { FitCard(state, engine, vm, Modifier.animateItem()) }
                if (state.chart != null) {
                    item(key = "result") { ResultCard(state, engine, onEditByHand, Modifier.animateItem()) }
                    item(key = "export") { ExportCard(engine, vm, Modifier.animateItem()) }
                }
            }
        }
    }
}
