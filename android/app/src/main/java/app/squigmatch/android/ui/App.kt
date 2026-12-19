package app.squigmatch.android.ui

import app.squigmatch.shared.match.NavStack
import app.squigmatch.shared.match.Route
import app.squigmatch.shared.match.WriteSource
import app.squigmatch.shared.match.fitSourceOf

import android.app.Activity
import android.hardware.usb.UsbManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.ShowChart
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import app.squigmatch.android.ui.theme.GlassBackdrop
import app.squigmatch.android.ui.theme.BarEdge
import app.squigmatch.android.ui.theme.GlassSurface
import app.squigmatch.android.ui.theme.LocalStyle
import app.squigmatch.android.ui.theme.containerFor
import app.squigmatch.android.ui.theme.isGlass
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import androidx.lifecycle.viewmodel.compose.viewModel
import app.squigmatch.android.MainViewModel
import app.squigmatch.android.compare.CompareScreen
import app.squigmatch.android.compare.CompareViewModel
import app.squigmatch.android.device.DeviceScreen
import app.squigmatch.android.device.DeviceViewModel
import app.squigmatch.android.eq.EqEditorScreen
import app.squigmatch.android.eq.EqEditorViewModel
import app.squigmatch.android.eq.toDocument
import app.squigmatch.android.presets.PresetLibraryScreen
import app.squigmatch.android.presets.PresetsViewModel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val NavSaver = Saver<NavStack, ArrayList<String>>(
    save = { ArrayList(it.encode()) },
    restore = { NavStack.decode(it) },
)

private fun iconOf(tab: Route): ImageVector = when (tab) {
    Route.Match -> Icons.Rounded.AutoFixHigh
    Route.Compare -> Icons.Rounded.ShowChart
    Route.Editor -> Icons.Rounded.Tune
    Route.Presets -> Icons.Rounded.LibraryMusic
    else -> Icons.Rounded.Usb
}

/**
 * The app: five tabs in a bottom bar (Match, Compare, Editor, Presets, Device) and Settings behind a gear. Each tab keeps its
 * state while another is shown. Hand-offs between tabs ("Edit in editor", "Open in editor", "Send to DAC") push on
 * a small back stack, so Back returns to where they started.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SquigMatchApp(vm: MainViewModel, usbAttachedEvent: Int = 0) {
    val state by vm.state.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val fitKinds by vm.fitKinds.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var nav by rememberSaveable(stateSaver = NavSaver) { mutableStateOf(NavStack()) }
    var jumpToAbout by rememberSaveable { mutableStateOf(false) }
    var usbIntentHandled by rememberSaveable { mutableStateOf(false) }
    // What the Device tab writes (a choice, or what the tab before handed over) and a "Send to DAC" waiting for a device.
    var writeSourceName by rememberSaveable { mutableStateOf<String?>(null) }
    var autoWriteName by rememberSaveable { mutableStateOf<String?>(null) }
    var autoWriteKey by rememberSaveable { mutableStateOf<String?>(null) }   // the connected device a Fit "Send to device" was for

    // The EQ editor's state lives in its own ViewModel for the whole run of the app.
    val eqVm: EqEditorViewModel = viewModel()
    // The preset library's state (My Library, search, the Discover results) lives for the whole run too.
    val presetsVm: PresetsViewModel = viewModel()
    // Attached USB devices and what was read from them live for the whole run too.
    val deviceVm: DeviceViewModel = viewModel()
    // The comparison (curves, chart data, saved sets) lives for the whole run too.
    val compareVm: CompareViewModel = viewModel()
    val eqUi by eqVm.ui.collectAsStateWithLifecycle()

    // The Device tab's supported, writable device is offered in the Fit device list (and taken away again).
    // Only a change of (key, writable) is sent; the engine puts back the previous choice when it goes.
    val deviceUi by deviceVm.ui.collectAsStateWithLifecycle()
    val offer = connectedOffer(deviceUi.device)
    LaunchedEffect(offer, state.engine != null) {
        if (state.engine != null) vm.setConnectedDevice(offer?.raw)
    }
    // A Bluetooth device switched off drops out of Fit's list within a few seconds, whichever tab is open: the connect and
    // disconnect broadcasts already look again, and this slow look (only while the app is on screen) catches a late one.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(deviceUi.bluetooth) {
        if (!deviceUi.bluetooth) return@LaunchedEffect
        while (true) {
            delay(BT_PRESENCE_POLL_MS)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) deviceVm.refresh(background = true)
        }
    }

    // Launched by plugging a supported USB device in: open Device once (and on warm-plug via onNewIntent).
    val launchIntent = (LocalContext.current as? Activity)?.intent
    LaunchedEffect(Unit) {
        if (!usbIntentHandled && launchIntent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) nav = nav.selectTab(Route.Device)
        usbIntentHandled = true
    }
    LaunchedEffect(usbAttachedEvent) {
        if (usbAttachedEvent > 0) {
            nav = nav.selectTab(Route.Device)
            deviceVm.refresh()
        }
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
            nav = nav.go(Route.Settings)
            jumpToAbout = true
        }
    }

    // Every editor message shows here, whichever tab the user is on; a load that replaced a non-empty EQ offers Undo.
    LaunchedEffect(eqVm) {
        eqVm.ui.map { u -> u.message?.let { it to u.messageUndo } }.filterNotNull().collect { (text, undo) ->
            eqVm.consumeMessage()
            val result = snackbar.showSnackbar(
                message = text, actionLabel = if (undo) "Undo" else null, withDismissAction = undo,
            )
            if (result == SnackbarResult.ActionPerformed) eqVm.undo()
        }
    }

    // A "Send to DAC" that never found a device is dropped when the user leaves the Device tab.
    LaunchedEffect(nav.current) { if (nav.current != Route.Device) { autoWriteName = null; autoWriteKey = null } }

    BackHandler(enabled = nav.pop() != null) { nav.pop()?.let { nav = it } }

    // ---- hand-offs between tabs
    val writeSource = writeSourceName?.let { n -> WriteSource.entries.firstOrNull { it.name == n } }
    val toDevice: (WriteSource, Boolean) -> Unit = { source, autoStart ->
        writeSourceName = source.name
        autoWriteName = if (autoStart) source.name else null
        autoWriteKey = null
        nav = nav.go(Route.Device)
    }

    val holder = rememberSaveableStateHolder()
    val imeVisible = WindowInsets.isImeVisible
    val barVisible = nav.current != Route.Settings && !imeVisible

    val style = LocalStyle.current
    GlassBackdrop {
    Scaffold(
        containerColor = containerFor(style, MaterialTheme.colorScheme.background),
        snackbarHost = {
            // Settings shows this same snackbar in its own scaffold.
            if (nav.current != Route.Settings) {
                SnackbarHost(snackbar, if (barVisible) Modifier else Modifier.navigationBarsPadding())
            }
        },
        bottomBar = {
            if (barVisible) {
                val items: @Composable RowScope.() -> Unit = {
                    Route.entries.filter { it.isTab }.forEach { tab ->
                        NavigationBarItem(
                            selected = nav.selectedTab == tab,
                            onClick = { nav = nav.selectTab(tab) },
                            icon = { Icon(iconOf(tab), contentDescription = null) },
                            label = { Text(tab.label) },
                        )
                    }
                }
                if (style.isGlass) {
                    // the bar's own Surface stays (it keeps the insets) but is clear; the frosted panel is behind it
                    GlassSurface(shape = RectangleShape, barEdge = BarEdge.Top) { NavigationBar(containerColor = Color.Transparent, content = items) }
                } else {
                    NavigationBar(content = items)
                }
            }
        },
        // Each screen has its own top bar and handles the status bar itself; only the bottom bar's room is taken here.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { outer ->
        val bottom = outer.calculateBottomPadding()
        Box(Modifier.padding(bottom = bottom).consumeWindowInsets(PaddingValues(bottom = bottom))) {
            holder.SaveableStateProvider(nav.current.name) {
                when (nav.current) {
                    Route.Match -> MatchScreen(
                        state = state, vm = vm, defaults = settings.defaults,
                        onSettings = { nav = nav.go(Route.Settings) },
                        onLoadFit = {
                            eqVm.loadFromFit(state.kind)
                            nav = nav.go(Route.Editor)
                        },
                        onSavePreset = { name, presetKind -> eqVm.saveFitAsPreset(state.kind, name, presetKind) },
                        onSendToDevice = {
                            toDevice(fitSourceOf(state.kind), true)
                            if (state.engine?.settings?.deviceConnected == true) autoWriteKey = offer?.key ?: NO_DEVICE
                        },
                        say = { text -> scope.launch { snackbar.showSnackbar(text) } },
                        // "Compare" on a side: add what it holds to the Compare tab and open it (Back returns here).
                        onCompare = { side ->
                            val request = vm.compareRequest(side)
                            if (request == null) {
                                scope.launch { snackbar.showSnackbar("Pick this from search or Browse to compare it.") }
                            } else {
                                compareVm.add(request, state.engine?.side(side)?.short.orEmpty())
                                nav = nav.go(Route.Compare)
                            }
                        },
                    )
                    Route.Compare -> CompareScreen(
                        vm = compareVm,
                        onSettings = { nav = nav.go(Route.Settings) },
                        // Use as source / target: load it into Match and go there (Back returns to Compare).
                        onUse = { curveId, side ->
                            vm.useCompareCurve(curveId, side)
                            nav = nav.go(Route.Match)
                        },
                        onMessage = { text -> scope.launch { snackbar.showSnackbar(text) } },
                    )
                    Route.Editor -> EqEditorScreen(
                        vm = eqVm, kind = state.kind, chart = state.chart,
                        onPresets = { nav = nav.go(Route.Presets) },
                        onSendToDevice = { toDevice(WriteSource.EditorEq, false) },
                    )
                    Route.Presets -> PresetLibraryScreen(
                        vm = presetsVm,
                        onOpenInEditor = { preset, savedCopy ->
                            eqVm.loadPreset(preset.eq, preset.name, savedCopy)
                            nav = nav.go(Route.Editor)
                        },
                        onSendToDevice = { preset, savedCopy ->
                            eqVm.loadPreset(preset.eq, preset.name, savedCopy)
                            toDevice(WriteSource.EditorEq, false)
                        },
                    )
                    Route.Device -> DeviceScreen(
                        vm = deviceVm,
                        fitKinds = fitKinds,
                        editorHasBands = eqUi.eq.bands.isNotEmpty(),
                        writeSource = writeSource,
                        onWriteSource = { writeSourceName = it.name },
                        autoWrite = autoWriteName?.let { n -> WriteSource.entries.firstOrNull { it.name == n } },
                        autoWriteKey = autoWriteKey,
                        onAutoWriteHandled = { autoWriteName = null; autoWriteKey = null },
                        editorEq = { eqVm.ui.value.eq.toDocument() },
                        onOpenInEditor = { doc, name ->
                            eqVm.loadPreset(doc, name)
                            nav = nav.go(Route.Editor)
                        },
                    )
                    Route.Settings -> SettingsScreen(
                        state = state, settings = settings, vm = vm, snackbar = snackbar,
                        jumpToAbout = jumpToAbout, onAboutShown = { jumpToAbout = false },
                        onBack = { nav.pop()?.let { nav = it } },
                    )
                }
            }
        }
    }
    }
}
