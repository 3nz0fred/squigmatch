package app.squigmatch.desktop

import app.squigmatch.shared.compare.matchRouteFor
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import app.squigmatch.desktop.chrome.GlobalSearchDialog
import app.squigmatch.desktop.chrome.NativeChrome
import app.squigmatch.desktop.chrome.TitleBar
import app.squigmatch.shared.Engine
import app.squigmatch.shared.about.AboutViewModel
import app.squigmatch.shared.about.ui.AboutSection
import app.squigmatch.shared.apo.ApoOutputsSection
import app.squigmatch.shared.apo.ApoOutputsViewModel
import app.squigmatch.shared.apo.ApoPushDialog
import app.squigmatch.shared.apo.ApoRemoveDialog
import app.squigmatch.shared.apo.ApoPushViewModel
import app.squigmatch.shared.listen.ListenController
import app.squigmatch.shared.compare.SharedCompareAdd
import app.squigmatch.shared.compare.SharedCompareViewModel
import app.squigmatch.shared.compare.ui.SharedCompareScreen
import app.squigmatch.shared.device.QuickLoadSource
import app.squigmatch.shared.device.SharedDeviceOutcome
import app.squigmatch.shared.device.SharedDeviceUi
import app.squigmatch.shared.device.SharedDeviceViewModel
import app.squigmatch.shared.device.SidecarDeviceClient
import app.squigmatch.shared.device.ui.DeviceOutcomeDialog
import app.squigmatch.shared.device.ui.SharedDeviceScreen
import app.squigmatch.shared.eq.EDITOR_STORE
import app.squigmatch.shared.eq.SharedEqEditorViewModel
import app.squigmatch.shared.eq.shapeLimitsFor
import app.squigmatch.shared.eq.toOutputDocument
import app.squigmatch.shared.eq.ui.EqFitChoice
import app.squigmatch.shared.eq.ui.SharedEqEditorScreen
import app.squigmatch.shared.match.CompareRequest
import app.squigmatch.shared.match.MatchEvent
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.sendToLabel
import app.squigmatch.shared.match.ui.ConverterControl
import app.squigmatch.shared.match.ui.MATCH_KINDS
import app.squigmatch.shared.match.ui.MatchLayout
import app.squigmatch.shared.match.ui.MatchResultSlots
import app.squigmatch.shared.match.ui.MatchScreen
import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.platform.PlatformServices
import app.squigmatch.shared.presets.SharedPresetsViewModel
import app.squigmatch.shared.presets.ui.SharedPresetsScreen
import app.squigmatch.shared.settings.Defaults
import app.squigmatch.shared.settings.SettingsRepository
import app.squigmatch.shared.settings.appSettings
import app.squigmatch.shared.settings.ui.ProfileAsk
import app.squigmatch.shared.settings.ui.ProfileDialog
import app.squigmatch.shared.settings.ui.ProfilesSection
import app.squigmatch.shared.settings.ui.StartupDefaultsSection
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import app.squigmatch.shared.ui.theme.CUSTOM_PREFIX
import app.squigmatch.shared.ui.theme.ThemeController
import app.squigmatch.shared.ui.theme.ThemeEditorDialog
import app.squigmatch.shared.ui.theme.ThemeSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class Said(val seq: Long, val text: String)

/** A fit's EQ and the screen state it was read for. */
internal class LoadedFit(val of: Any?, val doc: app.squigmatch.shared.EqDocument?)

internal fun LoadedFit?.ifStill(of: Any?, fitting: Boolean): app.squigmatch.shared.EqDocument? =
    this?.takeIf { it.of === of && !fitting }?.doc

/**
 * The whole Match window: the title bar (IEMs, Headphones, Compare, EQ editor, Device EQ, Presets) and the active
 * shared screen at desktop density in its wide layout. [mica]: the window is transparent over the system backdrop.
 */
@Composable
fun MatchApp(
    iem: MatchViewModel,
    headphones: MatchViewModel,
    engine: Engine,
    services: PlatformServices,
    appearance: Appearance = Appearance.fromProperties(),
    mica: Boolean = false,
    chrome: NativeChrome? = null,
    /** The tab the window opens on ("iem" or "headphone"). */
    initialKind: String = "iem",
    /** Optional initial tab (0 = IEMs, 1 = Headphones, 2 = Compare). Defaults to [initialKind]. */
    initialTab: Int? = null,
    /** The Compare view model: Main.kt's, which is told of engine restarts; tests and renders may leave it out. */
    compareViewModel: SharedCompareViewModel? = null,
    /** Optional pre-built EQ editor view model (used by tests/renders). */
    eqEditorViewModel: SharedEqEditorViewModel? = null,
    /** Optional pre-built Device EQ view model (used by tests/renders). */
    deviceViewModel: SharedDeviceViewModel? = null,
    /** Optional pre-built Presets view model (used by tests/renders). */
    presetsViewModel: SharedPresetsViewModel? = null,
    /** Optional pre-built Push to APO view model (used by tests). */
    apoViewModel: ApoPushViewModel? = null,
    /** Optional pre-built list of APO profiles in use (used by tests/renders). */
    apoOutputsViewModel: ApoOutputsViewModel? = null,
    /** Asks for Equalizer APO's config folder, starting at the given one; null when cancelled. */
    chooseFolder: suspend (String?) -> String? = ::chooseApoFolder,
    /** Goes up when the engine was restarted: what it was playing is gone. */
    resumes: Int = 0,
    engineRestarts: Int = 0,
    /** Start with Settings dialog open (used by tests/renders). */
    initialSettingsOpen: Boolean = false,
    /** Optional shared settings repository (Main.kt passes the single instance shared with MatchViewModels). */
    settings: SettingsRepository? = null,
    /** The user asked to close the window; [onClose] follows once no device operation is running. */
    closeRequested: Boolean = false,
    onClose: () -> Unit = {},
    onKeepOpen: () -> Unit = {},
    /** The colour themes (Main.kt's, over themes.json); without it the settings window offers the presets only. */
    themes: ThemeController? = null,
    /** Something to tell once the window is up. */
    startMessage: String? = null,
    /** The engine may have copied something from the Qt app: ask it once it is up, and add that to [startMessage]. */
    importing: Boolean = false,
    /** About and the update check (Main.kt's, which starts it); without it there is no About section. */
    about: AboutViewModel? = null,
    backupHome: java.io.File? = null,
) {
    val scope = rememberCoroutineScope()
    val settingsRepo = settings ?: remember(services) { services.settings.appSettings() }
    val savedSettings by settingsRepo.settings.collectAsState()
    var liveAppearance by remember(appearance) { mutableStateOf(appearance) }
    var settingsOpen by remember { mutableStateOf(initialSettingsOpen) }
    var profileAsk by remember { mutableStateOf<ProfileAsk?>(null) }
    val themeState = themes?.let { val state by it.state.collectAsState(); state }
    // the theme editor: null when closed, else whether it began a new theme, and what was chosen when it opened
    var editingTheme by remember { mutableStateOf<ThemeEditing?>(null) }
    var themePreview by remember { mutableStateOf<ThemeSpec?>(null) }   // only drawn, never saved
    var listenMode by remember { mutableStateOf("eq") }
    var abSource by remember { mutableStateOf("pink_noise") }
    var abLoudnessMatch by remember { mutableStateOf(true) }
    val compareVm = compareViewModel ?: remember(engine) { SharedCompareViewModel(engine, scope, Dispatchers.IO) }
    val eqVm = eqEditorViewModel ?: remember(engine) { SharedEqEditorViewModel(engine, scope, Dispatchers.IO, store = services.settings.open(EDITOR_STORE), writer = services.settings.writeExecutor) }
    // a drag still going on is finished first, so that it is saved before the last write
    val close = { eqVm.endEdit(); onClose() }
    val deviceVm = deviceViewModel ?: remember(engine) {
        SharedDeviceViewModel(engine, SidecarDeviceClient(engine), scope, Dispatchers.IO,
            initialState = SharedDeviceUi(showAll = savedSettings.showAllUsb),
            onShowAllChanged = { on -> settingsRepo.update { it.copy(showAllUsb = on) } },
        )
    }
    val presetsVm = presetsViewModel ?: remember(engine) {
        SharedPresetsViewModel(engine, scope, Dispatchers.IO)
    }
    val deviceUi by deviceVm.ui.collectAsState()
    val eqUi by eqVm.ui.collectAsState()
    var kind by remember { mutableStateOf(initialKind) }
    var tab by remember { mutableStateOf(initialTab ?: MATCH_KINDS.indexOfFirst { it.first == initialKind }.coerceAtLeast(0)) }
    val apoFolder = { settingsRepo.settings.value.apoFolder }
    val apoVm = apoViewModel ?: remember(engine) { ApoPushViewModel(engine, scope, Dispatchers.IO, configDir = apoFolder) }
    val apoUi by apoVm.ui.collectAsState()
    val apoListVm = apoOutputsViewModel ?: remember(engine) { ApoOutputsViewModel(engine, scope, Dispatchers.IO, apoFolder) }
    val apoList by apoListVm.ui.collectAsState()
    val apoAsksWindows = apoUi.admin || apoList.admin
    // the window waits for what would be left half done: a change to the device, or the APO profile being written
    var waitedToClose by remember { mutableStateOf(false) }
    var forcedClose by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }   // onClose was called: it may wait for a running read
    val holding = deviceUi.change?.line
        ?: (if (apoAsksWindows) "Waiting for Windows permission to write to Equalizer APO…"
            else if (apoList.removing) "Removing the Equalizer APO profile…" else "Writing the Equalizer APO profile…")
            .takeIf { apoUi.pushing || apoList.removing }
    LaunchedEffect(closeRequested, holding) {
        if (forcedClose) return@LaunchedEffect
        if (!closeRequested) { waitedToClose = false; leaving = false; return@LaunchedEffect }
        // something left on screen to read or answer; a failed push has its own dialog below
        val failed = deviceUi.errorBanner != null || deviceUi.outcome?.verified == false || apoUi.failed || apoUi.askReplace || apoUi.askAdmin != null || apoUi.notice != null ||
            apoList.failed || apoList.askAdmin != null
        when (closeStep(waitedToClose, holding, failed)) {
            CloseStep.Wait -> waitedToClose = true
            CloseStep.Close -> { leaving = true; close() }
            CloseStep.Stay -> {
                if (deviceUi.errorBanner != null) tab = 4   // the banner is on the Device EQ tab
                onKeepOpen()
            }
        }
    }
    var searchOpen by remember { mutableStateOf(false) }
    val vm = if (kind == "headphone") headphones else iem
    // the editor's shapes fit the device chosen on the Match tab last seen
    LaunchedEffect(vm.state?.settings) { vm.state?.settings?.let { eqVm.setDeviceLimits(shapeLimitsFor(it)) } }
    // one message per kind (a headphone message does not show on the IEM tab); the sequence number restarts the timer when the same text comes again
    var iemSaid by remember { mutableStateOf<Said?>(null) }
    var headphoneSaid by remember { mutableStateOf<Said?>(null) }
    val seq = remember { java.util.concurrent.atomic.AtomicLong() }
    // the kind on screen starts when it is first shown; the other one stays idle until its tab is used
    LaunchedEffect(kind, tab) { if (tab < 2) vm.ensureStarted() }
    // a chosen theme that is gone, or an unreadable themes file, is told once at start-up (and stays in Settings)
    LaunchedEffect(Unit) {
        val theme = themes?.state?.value?.let { themeNotice(it.message, themeFor(startThemeId(settingsRepo.settings.value), it).missing) }
        fun tell(vararg parts: String?) {
            val text = parts.filterNotNull().joinToString(" ").ifEmpty { return }
            if (kind == "headphone") headphoneSaid = Said(seq.incrementAndGet(), text) else iemSaid = Said(seq.incrementAndGet(), text)
        }
        tell(startMessage, theme)
        if (importing) withContext(Dispatchers.IO) { runCatching { engine.qtImportMessage() }.getOrNull() }?.let { tell(startMessage, it, theme) }
    }
    var iemFit by remember { mutableStateOf<LoadedFit?>(null) }
    var hpFit by remember { mutableStateOf<LoadedFit?>(null) }
    LaunchedEffect(tab, iem.canUseFit, iem.state, headphones.canUseFit, headphones.state) {
        if (tab == 4) {
            suspend fun load(kind: String, of: Any?) =
                LoadedFit(of, withContext(Dispatchers.IO) { runCatching { engine.eqFromFitFull(kind) }.getOrNull() })   // null: it failed
            iemFit = if (iem.canUseFit) load("iem", iem.state) else null
            hpFit = if (headphones.canUseFit) load("headphone", headphones.state) else null
        }
    }
    // never the fit from before under the new summary
    val iemFitDoc = iemFit.ifStill(iem.state, iem.fitting)
    val hpFitDoc = hpFit.ifStill(headphones.state, headphones.fitting)
    // Keep Match Fit settings locked to the currently offered connected device (skipped when injected by tests unless offer changes).
    val offerRaw = deviceUi.offer?.raw
    LaunchedEffect(offerRaw) {
        iem.setConnectedDevice(offerRaw)
        headphones.setConnectedDevice(offerRaw)
    }
    // Load Quick-Load presets/history & quietly poll device presence only in the real app and while NOT on the Device EQ tab
    // (tab 4 does descriptor-aware list refreshes).
    val currentTab by androidx.compose.runtime.rememberUpdatedState(tab)
    val deviceWorking by androidx.compose.runtime.rememberUpdatedState(deviceUi.working)
    LaunchedEffect(deviceViewModel) {
        if (deviceViewModel != null) return@LaunchedEffect
        val initial = if (initialKind == "headphone") headphones else iem
        awaitStartupIndex { initial.indexReady || initial.indexFailed }
        // Opening Device EQ explicitly already requests both the catalogue and descriptors.
        if (currentTab != 4) {
            deviceVm.loadQuickLoadAndCatalogue()
            if (!deviceWorking) deviceVm.refresh(presenceOnly = true)
        }
        while (true) {
            delay(5_000)
            if (currentTab != 4 && !deviceWorking) deviceVm.refresh(presenceOnly = true)
        }
    }
    // a restarted engine has forgotten the devices it listed
    LaunchedEffect(engineRestarts) { if (engineRestarts > 0) deviceVm.refresh(reread = false, presenceOnly = false) }
    // Refresh device list with descriptors once when opening the Device EQ tab.
    LaunchedEffect(tab, deviceViewModel) {
        if (tab == 4 && deviceViewModel == null) {
            deviceVm.loadQuickLoadAndCatalogue()
            deviceVm.refresh(reread = false, presenceOnly = false)
        }
    }
    // Load Presets library when tab 5 opens (skip in injected render tests).
    LaunchedEffect(tab, presetsViewModel) {
        if (tab == 5 && presetsViewModel == null) presetsVm.load()
    }
    // Read the Equalizer APO folder again each time Settings opens.
    LaunchedEffect(settingsOpen) { if (settingsOpen) apoListVm.load() }
    // Compare, EQ editor, Device EQ, and Presets hand-offs are all live on desktop.
    fun handleMatchEvent(event: MatchEvent, onSay: (String) -> Unit) {
        when (event) {
            is MatchEvent.OpenCompare -> {
                val req = when (val r = event.request) {
                    is CompareRequest.Entry -> SharedCompareAdd.Entry(r.kind, r.id, r.variant)
                    is CompareRequest.Target -> SharedCompareAdd.Target(r.kind, r.ref)
                }
                compareVm.add(req, event.title)
                tab = 2
            }
            is MatchEvent.EditFit -> {
                eqVm.loadFromFit(event.kind)
                tab = 3
            }
            is MatchEvent.SavePreset -> {
                presetsVm.saveFromFit(event.kind, event.name, event.presetKind) { _, msg -> onSay(msg) }
            }
            is MatchEvent.SendToDevice -> {
                scope.launch {
                    val doc = runCatching { withContext(Dispatchers.IO) { engine.eqFromFitFull(event.kind) } }.getOrNull()
                    if (doc == null || doc.bands.isEmpty()) {
                        onSay("No fit yet — run Fit EQ first.")
                    } else {
                        val noun = if (event.kind == "headphone") "Headphone fit" else "IEM fit"
                        deviceVm.receiveFromMatch(doc, noun, event.toConnected)
                        tab = 4
                    }
                }
            }
        }
    }
    val sayMsg: (String) -> Unit = { s ->
        if (kind == "headphone") headphoneSaid = Said(seq.incrementAndGet(), s)
        else iemSaid = Said(seq.incrementAndGet(), s)
    }
    // the preview's messages show on the screen that is up
    val listenSay by androidx.compose.runtime.rememberUpdatedState<(String) -> Unit> { text -> if (tab == 3) eqVm.say(text) else sayMsg(text) }
    val listen = remember(engine) { ListenController(engine, scope, Dispatchers.IO) { listenSay(it) } }
    val listenUi by listen.ui.collectAsState()
    var audioName by remember { mutableStateOf<String?>(null) }
    var loadingAudio by remember { mutableStateOf(false) }
    val signal = app.squigmatch.shared.listen.SignalChoice(abSource, audioName, loadingAudio) { choice ->
        if (choice != "pick") {
            abSource = choice
            listen.set(sound = choice)
        } else scope.launch {
            loadingAudio = true
            try {
                val file = listen.loadSignal {
                    val chooser = javax.swing.JFileChooser()
                    chooser.dialogTitle = "Your audio file"
                    if (chooser.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) chooser.selectedFile.absolutePath else null
                }
                if (file != null) { audioName = file; abSource = "custom_file" }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { listenSay(e.message ?: "Could not load audio.") }
            finally { loadingAudio = false }
        }
    }
    LaunchedEffect(resumes) {
        if (resumes > 0) {
            listen.afterResume()
            deviceVm.refresh(reread = false, presenceOnly = true)
        }
    }
    LaunchedEffect(engineRestarts) {
        if (engineRestarts > 0) {
            audioName = null
            if (abSource == "custom_file") abSource = "pink_noise"
            listen.engineRestarted()
        }
    }
    LaunchedEffect(iem) { iem.messages.collect { iemSaid = Said(seq.incrementAndGet(), it) } }
    LaunchedEffect(headphones) { headphones.messages.collect { headphoneSaid = Said(seq.incrementAndGet(), it) } }
    LaunchedEffect(iem) { iem.events.collect { handleMatchEvent(it) { s -> iemSaid = Said(seq.incrementAndGet(), s) } } }
    LaunchedEffect(headphones) { headphones.events.collect { handleMatchEvent(it) { s -> headphoneSaid = Said(seq.incrementAndGet(), s) } } }
    LaunchedEffect(iemSaid?.seq) { if (iemSaid != null) { delay(8000); iemSaid = null } }
    LaunchedEffect(headphoneSaid?.seq) { if (headphoneSaid != null) { delay(8000); headphoneSaid = null } }
    LaunchedEffect(iem.notice) { if (iem.notice != null) { delay(12000); iem.noticeShown() } }
    LaunchedEffect(headphones.notice) { if (headphones.notice != null) { delay(12000); headphones.noticeShown() } }
    val message = (if (kind == "headphone") headphoneSaid else iemSaid)?.text
    // what is playing follows the screen: the fit of the IEM or headphone tab, or the editor's EQ; other tabs leave it
    val listenTarget = when (tab) { 0 -> "iem"; 1 -> "headphone"; 3 -> "editor"; else -> listenUi.source }
    LaunchedEffect(listenUi.playing, listenTarget, iem.canUseFit, iem.state, headphones.canUseFit, headphones.state, eqUi.eq) {
        if (!listenUi.playing) return@LaunchedEffect
        val eq = if (listenTarget == "editor") eqUi.eq.toOutputDocument().takeIf { it.bands.isNotEmpty() } else {
            val fitVm = if (listenTarget == "headphone") headphones else iem
            if (fitVm.fitting) return@LaunchedEffect   // the new fit is sent when it is done
            if (!fitVm.canUseFit) null
            else withContext(Dispatchers.IO) { runCatching { engine.eqFromFitFull(listenTarget) }.getOrNull() }
        }
        listen.follow(listenTarget, eq)
    }
    val slots = remember(engine, listenUi.playing, listenMode, abSource, abLoudnessMatch) {
        MatchResultSlots(
            loadConverter = { onChanged -> ConverterControl(engine, onChanged) },
            onPushApo = { mvm ->
                val src = mvm.state?.side("source")?.short?.ifBlank { "Fit" } ?: "Fit"
                val tgt = mvm.state?.side("target")?.short?.ifBlank { "Target" } ?: "Target"
                apoVm.request("$src to $tgt", say = sayMsg) { engine.eqFromFitFull(mvm.kind) }
            },
            onSavePreset = { mvm ->
                val src = mvm.state?.side("source")?.short?.ifBlank { "Fit" } ?: "Fit"
                val tgt = mvm.state?.side("target")?.short?.ifBlank { "Target" } ?: "Target"
                val name = "$src to $tgt"
                presetsVm.saveFromFit(mvm.kind, name, mvm.kind) { _, msg -> sayMsg(msg) }
            },
            onToggleListen = { mvm ->
                if (listenUi.playing) listen.stop()
                else scope.launch {
                    try {
                        val doc = withContext(Dispatchers.IO) { engine.eqFromFitFull(mvm.kind) }
                        listen.start(mvm.kind, doc, listenMode, abSource, abLoudnessMatch)
                    } catch (e: Engine.EngineError) {
                        sayMsg(e.message ?: "Audio preview unavailable.")
                    }
                }
            },
            listenPlaying = listenUi.playing,
            listenLevelMatched = abLoudnessMatch,
            listenMode = listenMode,
            onListenMode = { mode ->
                listenMode = mode
                if (listenUi.playing) {
                    listen.set(mode = mode)
                }
            },
        )
    }

    CompositionLocalProvider(LocalPlatformServices provides services, app.squigmatch.shared.listen.LocalSignalChoice provides signal) {
        SmTheme(themePreview ?: liveAppearance.spec, liveAppearance.mode, liveAppearance.material, SmDensity.Desktop, DesktopFonts) {
            val onMica = mica && liveAppearance.mode != SmMode.Black
            // keys reach only what is under the focus: the window holds it whenever nothing else does
            val keys = remember { FocusRequester() }
            var focusInside by remember { mutableStateOf(false) }
            LaunchedEffect(focusInside) { if (!focusInside) keys.requestFocus() }
            SmBackdrop(
                Modifier.fillMaxSize().onPreviewKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && e.isCtrlPressed) {
                        when (e.key) {
                            Key.K -> {
                                searchOpen = !searchOpen
                                true
                            }
                            Key.One -> { tab = 0; kind = MATCH_KINDS[0].first; true }
                            Key.Two -> { tab = 1; kind = MATCH_KINDS[1].first; true }
                            Key.Three -> { tab = 2; true }
                            Key.Four -> { tab = 3; true }
                            Key.Five -> { tab = 4; true }
                            Key.Six -> { tab = 5; true }
                            else -> false
                        }
                    } else false
                }.onKeyEvent { e ->
                    // after the focused part had its turn: a text field keeps its own undo
                    val redo = e.isCtrlPressed && (e.key == Key.Y || e.key == Key.Z && e.isShiftPressed)
                    val undo = e.isCtrlPressed && e.key == Key.Z && !e.isShiftPressed
                    if (tab != 3 || e.type != KeyEventType.KeyDown || !(undo || redo)) false
                    else { if (redo) eqVm.redo() else eqVm.undo(); true }
                }.focusRequester(keys).onFocusChanged { focusInside = it.hasFocus }.focusTarget(),
                blur = false,
                windowBacked = onMica,
            ) {
                Column(Modifier.fillMaxSize()) {
                    val aboutUi = about?.let { val state by it.ui.collectAsState(); state }
                    // the update, or a browser that would not open its page
                    LaunchedEffect(aboutUi?.reveal, aboutUi?.linkError) { if (aboutUi?.reveal == true || aboutUi?.linkError != null) settingsOpen = true }
                    TitleBar(
                        vm.status, vm.error == null, chrome, selected = tab,
                        onSelect = {
                            tab = it
                            if (it in MATCH_KINDS.indices) kind = MATCH_KINDS[it].first
                        },
                        deviceName = deviceUi.offer?.title,
                        onDevice = { tab = 4 },
                        onSearch = { searchOpen = true },
                        onSettings = { settingsOpen = true },
                        windowBacked = onMica && liveAppearance.material == SmMaterial.Glass,
                        update = aboutUi?.update?.version,
                        // what there is to say or do about it is in Settings: see the effect below
                        onUpdate = { about?.showUpdate() },
                    )
                    Box(Modifier.weight(1f)) {
                        when (tab) {
                            2 -> SharedCompareScreen(
                                vm = compareVm,
                                onStack = { ids, side ->
                                    val known = ids.mapNotNull { compareVm.ui.value.curveKinds[it] }.distinct()
                                    val target = known.firstOrNull() ?: kind
                                    val model = if (target == "headphone") headphones else iem
                                    model.ensureStarted()
                                    model.stackCompare(ids, if (side == "source") app.squigmatch.shared.match.Side.Source else app.squigmatch.shared.match.Side.Target)
                                    kind = target
                                    tab = MATCH_KINDS.indexOfFirst { it.first == target }.coerceAtLeast(0)
                                },
                                onUseInMatch = { curveId, side ->
                                    val (targetKind, matchSide) = matchRouteFor(compareVm.ui.value.curveKinds, curveId, side, kind)
                                    kind = targetKind
                                    val targetVm = if (targetKind == "headphone") headphones else iem
                                    targetVm.ensureStarted()
                                    targetVm.useCompareCurve(curveId, matchSide)
                                    tab = MATCH_KINDS.indexOfFirst { it.first == targetKind }.coerceAtLeast(0)
                                },
                                onSettings = null,
                                modifier = Modifier.fillMaxSize(),
                                layout = MatchLayout.Wide,
                            )
                            3 -> SharedEqEditorScreen(
                                vm = eqVm,
                                onSettings = null,
                                onSendToDevice = {
                                    val doc = eqUi.eq.toOutputDocument()
                                    deviceVm.receiveFromMatch(doc, eqUi.title, deviceUi.offer != null)
                                    tab = 4
                                },
                                onPushApo = { doc, name -> apoVm.request(name, say = eqVm::say) { doc } },
                                onToggleListen = { doc ->
                                    if (listenUi.playing) listen.stop()
                                    else listen.start("editor", doc, listenMode, abSource, abLoudnessMatch)
                                },
                                listenPlaying = listenUi.playing,
                                listenLevelMatched = abLoudnessMatch,
                                listenMode = listenMode,
                                onListenMode = { mode ->
                                    listenMode = mode
                                    if (listenUi.playing) {
                                        listen.set(mode = mode)
                                    }
                                },
                                modifier = Modifier.fillMaxSize(),
                                layout = MatchLayout.Wide,
                                // the match on screen last, else the other kind's
                                pair = vm.chartData?.takeIf { it.src != null && it.tgt != null }
                                    ?: (if (vm === iem) headphones else iem).chartData,
                                sendLabel = sendToLabel(deviceUi.offer?.title, true),
                                sendMaxBands = deviceUi.offer?.info?.maxBands?.takeIf { it > 0 },
                                fits = listOfNotNull(fitChoice(iem, "iem"), fitChoice(headphones, "headphone")),
                                onOpenPresets = { tab = 5 },
                                onSavePreset = { doc, name -> presetsVm.saveDocument(name, doc, eqVm::say) },
                            )
                            4 -> {
                                val editorDoc = eqUi.eq.toOutputDocument()
                                val currentSources = buildList {
                                    add(QuickLoadSource(
                                        id = "editor",
                                        title = "EQ editor \u00b7 ${eqUi.title}",
                                        subtitle = "${editorDoc.bands.size} bands \u00b7 preamp ${String.format(java.util.Locale.US, "%+.1f", editorDoc.preamp)} dB",
                                        eq = editorDoc.takeIf { it.bands.isNotEmpty() },
                                    ))
                                    val iemHas = iem.canUseFit
                                    add(QuickLoadSource(
                                        id = "iem",
                                        title = "IEM fit",
                                        subtitle = if (iemHas) (iem.state?.summary ?: "Ready") else "No IEM fit yet",
                                        eq = iemFitDoc,
                                        enabled = iemHas && iemFitDoc != null,
                                        pending = iem.fitting || (iemHas && iemFit?.of !== iem.state),
                                    ))
                                    val hpHas = headphones.canUseFit
                                    add(QuickLoadSource(
                                        id = "headphone",
                                        title = "Headphone fit",
                                        subtitle = if (hpHas) (headphones.state?.summary ?: "Ready") else "No headphone fit yet",
                                        eq = hpFitDoc,
                                        enabled = hpHas && hpFitDoc != null,
                                        pending = headphones.fitting || (hpHas && hpFit?.of !== headphones.state),
                                    ))
                                }
                                SharedDeviceScreen(
                                    vm = deviceVm,
                                    currentSources = currentSources,
                                    modifier = Modifier.fillMaxSize(),
                                    onEditInEditor = { doc, name ->
                                        eqVm.loadDocument(doc, name)
                                        tab = 3
                                    },
                                )
                            }
                            5 -> SharedPresetsScreen(
                                vm = presetsVm,
                                onOpenInEditor = { doc, name ->
                                    eqVm.loadDocument(doc, name)
                                    tab = 3
                                },
                                onSendToDevice = { doc, name ->
                                    deviceVm.receiveFromMatch(doc, name, deviceUi.offer != null)
                                    tab = 4
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                            else -> MatchScreen(iem, headphones, kind, { kind = it; tab = MATCH_KINDS.indexOfFirst { p -> p.first == it }.coerceAtLeast(0) }, onSettings = { settingsOpen = true }, Modifier.fillMaxSize(), slots, MatchLayout.Wide, message)
                        }
                    }
                }
                // what the window draws, looked up again after the themes or the saved choice changed
                fun showChosenTheme() {
                    if (themes == null) return
                    liveAppearance = liveAppearance.copy(spec = themeFor(startThemeId(settingsRepo.settings.value), themes.state.value).spec)
                }
                fun useTheme(spec: ThemeSpec) {
                    settingsRepo.update { it.withTheme(spec) }
                    liveAppearance = liveAppearance.copy(spec = spec)
                }
                val chosen = themeState?.let { themeFor(startThemeId(savedSettings), it) }
                val chosenId = chosen?.spec?.storedId ?: liveAppearance.spec.storedId
                // a themes file that was locked before is read again when Settings opens, and the chosen theme drawn
                LaunchedEffect(settingsOpen) { if (settingsOpen && themes?.reload() == true) showChosenTheme() }
                if (settingsOpen) {
                    val shownMatch = if (kind == "headphone") headphones else iem
                    fun edit(new: Boolean) {
                        editingTheme = ThemeEditing(new, startThemeId(settingsRepo.settings.value), themes!!.state.value.custom)
                        settingsOpen = false   // the window behind the editor shows the theme being made
                    }
                    DesktopSettingsDialog(
                        appearance = liveAppearance,
                        onAppearanceChange = { next ->
                            liveAppearance = next
                            chrome?.setDarkTitle(!next.mode.isLight)
                            settingsRepo.update { it.withLook(next.mode, next.material) }
                        },
                        onThemeChosen = ::useTheme,
                        themes = themeState,
                        themeId = chosenId,
                        themeNotice = themeNotice(themeState?.message, chosen?.missing),
                        themeActions = themes?.let { controller ->
                            ThemeActions(
                                new = { edit(true) },
                                edit = { edit(false) },
                                duplicate = {
                                    val spec = themeFor(chosenId, controller.state.value).spec
                                    controller.duplicate(spec.name, spec, spec.level)?.let { name ->
                                        controller.state.value.find(CUSTOM_PREFIX + name)?.let(::useTheme)
                                    }
                                },
                                delete = { name -> if (controller.delete(name)) showChosenTheme() },
                            )
                        },
                        backupHome = backupHome,
                        startup = listOf(
                            { app.squigmatch.shared.match.ui.ConverterCard(engine) { iem.refreshState(); headphones.refreshState(); compareVm.converterChanged() } },
                            { StartupDefaultsSection(savedSettings.defaults, shownMatch.state, shownMatch) },
                            { ProfilesSection(savedSettings.profiles, shownMatch, onAsk = { profileAsk = it }, said = message) },
                        ),
                        abSource = abSource,
                        abLoudnessMatch = abLoudnessMatch,
                        onAbSourceChange = { src ->
                            abSource = src
                            listen.set(sound = src)
                        },
                        onAbLoudnessChange = { lm ->
                            abLoudnessMatch = lm
                            listen.set(loudnessMatch = lm)
                        },
                        apoSection = {
                            fun use(folder: String?) {
                                settingsRepo.update { it.copy(apoFolder = folder) }
                                apoListVm.load()
                            }
                            ApoOutputsSection(
                                apoList, savedSettings.apoFolder,
                                onChooseFolder = { scope.launch { chooseFolder(savedSettings.apoFolder ?: apoList.configDir.ifEmpty { null })?.let(::use) } },
                                onUseInstalled = { use(null) },
                                onRemove = apoListVm::ask,
                            )
                        },
                        onDismiss = {
                            settingsOpen = false
                            profileAsk = null
                            about?.dismissLinkError()
                        },
                        about = about?.let { vm -> { AboutSection(vm) } },
                    )
                    profileAsk?.let { ProfileDialog(it, shownMatch, onDone = { profileAsk = null }) }
                }
                editingTheme?.let { editing ->
                    val controller = themes ?: return@let
                    ThemeEditorDialog(
                        state = themeState ?: return@let,
                        controller = controller,
                        currentId = chosenId,
                        showModeFields = false,
                        onUse = { id ->
                            controller.state.value.find(id)?.let(::useTheme)
                        },
                        onDismiss = {
                            editingTheme = null
                            themePreview = null
                            // closing without using a theme leaves the look as it was, unless the chosen one was saved over
                            if (startThemeId(settingsRepo.settings.value) != editing.themeId || controller.state.value.custom != editing.custom) showChosenTheme()
                            controller.dismissMessage()
                            settingsOpen = true
                        },
                        fullScreen = false,
                        startNew = editing.new,
                        onPreview = { themePreview = it },
                    )
                }
                ApoPushDialog(apoUi, apoVm::confirm, apoVm::confirmReplace, apoVm::confirmAdmin, apoVm::cancel, apoVm::chooseOutput, apoVm::rename)
                ApoRemoveDialog(apoList, apoListVm::confirm, apoListVm::confirmAdmin, apoListVm::cancel)
                // here, not on the Device EQ screen: a failed write is told on whatever tab is up
                deviceUi.outcome?.let { DeviceOutcomeDialog(it, deviceVm::dismissOutcome, onRestore = deviceVm::restoreFromOutcome) }
                apoUi.failure?.let { DeviceOutcomeDialog(SharedDeviceOutcome("Problem updating Equalizer APO", false, detail = it), apoVm::dismissFailure) }
                apoList.failure?.let { DeviceOutcomeDialog(SharedDeviceOutcome("Problem updating Equalizer APO", false, detail = it), apoListVm::dismissFailure) }
                if (forcedClose || leaving) CloseWaitDialog("", onKeepOpen, closing = true, permission = apoAsksWindows)
                else holding?.takeIf { closeRequested }?.let { line ->
                    CloseWaitDialog(
                        line, onKeepOpen, overdue = deviceUi.change?.overdue == true, backup = deviceUi.change?.backup == true,
                        waiting = deviceUi.change?.waiting == true, permission = apoAsksWindows && deviceUi.change == null,
                        onCloseAnyway = { about?.forgetInstall(); forcedClose = true; close() },
                    )
                }
                if (searchOpen) {
                    GlobalSearchDialog(
                        vm = vm,
                        kind = kind,
                        onKind = {
                            kind = it
                            tab = MATCH_KINDS.indexOfFirst { p -> p.first == it }.coerceAtLeast(0)
                        },
                        onDismiss = { searchOpen = false },
                    )
                }
            }
        }
    }
}

/** The fit "My fit" on the EQ tab can start from, by the name it was made under; null without one. */
private fun fitChoice(vm: MatchViewModel, kind: String): EqFitChoice? {
    if (!vm.canUseFit) return null
    return EqFitChoice(kind, vm.fitName ?: "last fit")
}

/** What is wrong with the themes file or the last save, and with the chosen theme: both, when there are both. */
private fun themeNotice(file: String?, missing: String?): String? = listOfNotNull(file, missing).joinToString(" ").ifEmpty { null }

/** An open theme editor: a new theme or not, and the chosen id and own themes as they were when it opened. */
private class ThemeEditing(val new: Boolean, val themeId: String, val custom: List<ThemeSpec>)

// An offline or slow first download must not indefinitely block background discovery.
internal suspend fun awaitStartupIndex(timeoutMs: Long = 5_000, settled: () -> Boolean) {
    withTimeoutOrNull(timeoutMs) { androidx.compose.runtime.snapshotFlow(settled).first { it } }
}
