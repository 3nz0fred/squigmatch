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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import androidx.lifecycle.viewmodel.compose.viewModel
import app.squigmatch.android.MainViewModel
import app.squigmatch.android.match.MatchModels
import app.squigmatch.android.match.androidMatchSlots
import app.squigmatch.android.match.toCompareAdd
import app.squigmatch.shared.match.MatchEvent
import app.squigmatch.shared.match.Side
import app.squigmatch.shared.match.ui.MatchScreen
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.components.SmBottomBar
import app.squigmatch.shared.ui.components.SmNavItem
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import app.squigmatch.android.compare.SharedCompareHolder
import app.squigmatch.shared.compare.SharedCompareAdd
import app.squigmatch.shared.compare.ui.SharedCompareScreen
import app.squigmatch.shared.match.CompareRequest
import app.squigmatch.shared.match.ui.MatchLayout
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
    Route.Compare -> Icons.AutoMirrored.Rounded.ShowChart
    Route.Editor -> Icons.Rounded.Tune
    Route.Presets -> Icons.Rounded.LibraryMusic
    else -> Icons.Rounded.Usb
}

/** The tabs in the bottom bar, in the order of the reference design (phone.html): Device before Presets. */
private val BAR_TABS = listOf(Route.Match, Route.Compare, Route.Editor, Route.Device, Route.Presets)

/**
 * The app: five tabs in a bottom bar (Match, Compare, Editor, Device, Presets) and Settings behind a gear. Each tab keeps its
 * state while another is shown. Hand-offs between tabs ("Edit in editor", "Open in editor", "Send to DAC") push on
 * a small back stack, so Back returns to where they started.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SquigMatchApp(vm: MainViewModel, models: MatchModels, usbAttachedEvent: Int = 0) {
    val state by vm.state.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    // The kind the Match tab shows (IEMs or Headphones), first the one the saved start-up default names. Settings and the Editor follow it.
    var kind by rememberSaveable { mutableStateOf(settings.defaults.tab ?: "iem") }
    val match = models.of(kind)
    LaunchedEffect(kind) { match.ensureStarted() }
    // The kinds that have a fitted EQ right now (the Device screen offers their "last fit" as a source to write).
    val fitKinds = buildSet { if (models.iem.hasFit) add("iem"); if (models.headphones.hasFit) add("headphone") }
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
    // The comparison (curves, chart data, saved sets, Find similar) lives in the shared ViewModel for the whole run too.
    val compareHolder: SharedCompareHolder = viewModel()
    val compareVm = compareHolder.vm
    val eqUi by eqVm.ui.collectAsStateWithLifecycle()

    // The Device tab's supported, writable device is offered in the Fit device list (and taken away again).
    // Only a change of (key, writable) is sent; the engine puts back the previous choice when it goes.
    val deviceUi by deviceVm.ui.collectAsStateWithLifecycle()
    val offer = connectedOffer(deviceUi.device)
    // Each Match view model waits for its own start-up defaults before it pushes (the device wins over them).
    LaunchedEffect(offer) {
        models.iem.setConnectedDevice(offer?.raw)
        models.headphones.setConnectedDevice(offer?.raw)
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

    // A Match view model's error shows once as a snackbar, then is cleared.
    LaunchedEffect(models) {
        for (m in listOf(models.iem, models.headphones)) launch {
            snapshotFlow { m.error }.filterNotNull().collect { e ->
                snackbar.showSnackbar(e)
                m.errorShown()
            }
        }
    }
    // The Match messages ("Saved profile X.", "Copied ... to the clipboard.") show here, whichever tab is open. Each view
    // model's messages are collected in this one place only.
    LaunchedEffect(models) {
        launch { models.iem.messages.collect { snackbar.showSnackbar(it) } }
        launch { models.headphones.messages.collect { snackbar.showSnackbar(it) } }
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
    LaunchedEffect(compareVm) {
        compareVm.ui.map { it.message }.filterNotNull().collect { text ->
            compareVm.messageShown()
            snackbar.showSnackbar(text)
        }
    }
    LaunchedEffect(presetsVm) {
        presetsVm.ui.map { it.message }.filterNotNull().collect { text ->
            presetsVm.consumeMessage()
            snackbar.showSnackbar(text)
        }
    }
    val appContext = LocalContext.current
    LaunchedEffect(deviceVm) {
        launch {
            deviceVm.ui.map { it.message }.filterNotNull().collect { text ->
                deviceVm.consumeMessage()
                snackbar.showSnackbar(text)
            }
        }
        launch {
            deviceVm.ui.map { it.clipboardOut }.filterNotNull().collect { text ->
                val cm = appContext.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("SquigMatch", text))
                deviceVm.clipboardDone()
                snackbar.showSnackbar("Copied to the clipboard.")
            }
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

    // The hand-offs Match asks for (each view model's events are collected here and nowhere else).
    val onMatchEvent by rememberUpdatedState<(MatchEvent) -> Unit> { event ->
        when (event) {
            // "Compare" on a side: add what it holds to the Compare tab and open it (Back returns here).
            is MatchEvent.OpenCompare -> {
                val req = when (val r = event.request) {
                    is CompareRequest.Entry -> SharedCompareAdd.Entry(r.kind, r.id, r.variant)
                    is CompareRequest.Target -> SharedCompareAdd.Target(r.kind, r.ref)
                }
                compareVm.add(req, event.title)
                nav = nav.go(Route.Compare)
            }
            is MatchEvent.EditFit -> {
                eqVm.loadFromFit(event.kind)
                nav = nav.go(Route.Editor)
            }
            is MatchEvent.SavePreset -> eqVm.saveFitAsPreset(event.kind, event.name, event.presetKind)
            is MatchEvent.SendToDevice -> {
                toDevice(fitSourceOf(event.kind), true)
                if (event.toConnected) autoWriteKey = offer?.key ?: NO_DEVICE
            }
        }
    }
    LaunchedEffect(models) {
        launch { models.iem.events.collect { onMatchEvent(it) } }
        launch { models.headphones.events.collect { onMatchEvent(it) } }
    }
    val matchSlots = remember { androidMatchSlots() }

    val holder = rememberSaveableStateHolder()
    val imeVisible = WindowInsets.isImeVisible
    val barVisible = nav.current != Route.Settings && !imeVisible

    SmAppTheme {
        SmBackdrop(Modifier.fillMaxSize()) {
            Scaffold(
                containerColor = Color.Transparent,
                snackbarHost = {
                    SnackbarHost(snackbar, if (barVisible) Modifier else Modifier.navigationBarsPadding())
                },
                bottomBar = {
                    if (barVisible) {
                        // The design system's bar (phone.html): the five tabs in the reference's order, a tonal pill under the chosen one.
                        SmBottomBar(
                            items = BAR_TABS.map { SmNavItem(it.name, it.label, iconOf(it)) },
                            selected = nav.selectedTab.name,
                            onSelect = { key -> BAR_TABS.firstOrNull { it.name == key }?.let { nav = nav.selectTab(it) } },
                        )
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
                                iem = models.iem, headphones = models.headphones, kind = kind, onKind = { kind = it },
                                onSettings = { nav = nav.go(Route.Settings) }, slots = matchSlots,
                            )
                            Route.Compare -> SharedCompareScreen(
                                vm = compareVm,
                                onUseInMatch = { curveId, side ->
                                    match.useCompareCurve(curveId, if (side == "target") Side.Target else Side.Source)
                                    nav = nav.go(Route.Match)
                                },
                                onSettings = { nav = nav.go(Route.Settings) },
                                layout = MatchLayout.Narrow,
                            )
                            Route.Editor -> EqEditorScreen(
                                vm = eqVm, kind = kind, chart = match.chartData,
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
                                state = state, settings = settings, vm = vm, match = match,
                                onConverterChanged = {
                                    models.iem.refreshState()
                                    models.headphones.refreshState()
                                    compareVm.converterChanged()
                                }, snackbar = snackbar,
                                jumpToAbout = jumpToAbout, onAboutShown = { jumpToAbout = false },
                                onBack = { nav.pop()?.let { nav = it } },
                            )
                        }
                    }
                }
            }
        }
    }
}
