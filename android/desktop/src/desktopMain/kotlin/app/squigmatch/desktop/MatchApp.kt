package app.squigmatch.desktop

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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import app.squigmatch.desktop.chrome.GlobalSearchDialog
import app.squigmatch.desktop.chrome.NativeChrome
import app.squigmatch.desktop.chrome.TitleBar
import app.squigmatch.shared.Engine
import app.squigmatch.shared.compare.SharedCompareAdd
import app.squigmatch.shared.compare.SharedCompareViewModel
import app.squigmatch.shared.compare.ui.SharedCompareScreen
import app.squigmatch.shared.device.QuickLoadSource
import app.squigmatch.shared.device.SharedDeviceViewModel
import app.squigmatch.shared.device.SidecarDeviceClient
import app.squigmatch.shared.device.ui.SharedDeviceScreen
import app.squigmatch.shared.eq.SharedEqEditorViewModel
import app.squigmatch.shared.eq.toDocument
import app.squigmatch.shared.eq.ui.SharedEqEditorScreen
import app.squigmatch.shared.match.CompareRequest
import app.squigmatch.shared.match.MatchEvent
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.Side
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
import app.squigmatch.shared.ui.components.SmBackdrop
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class Said(val seq: Long, val text: String)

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
    /** Optional pre-built Compare view model (used by tests/renders). */
    compareViewModel: SharedCompareViewModel? = null,
    /** Optional pre-built EQ editor view model (used by tests/renders). */
    eqEditorViewModel: SharedEqEditorViewModel? = null,
    /** Optional pre-built Device EQ view model (used by tests/renders). */
    deviceViewModel: SharedDeviceViewModel? = null,
    /** Optional pre-built Presets view model (used by tests/renders). */
    presetsViewModel: SharedPresetsViewModel? = null,
    /** Start with Settings dialog open (used by tests/renders). */
    initialSettingsOpen: Boolean = false,
    /** Optional shared settings repository (Main.kt passes the single instance shared with MatchViewModels). */
    settings: SettingsRepository? = null,
) {
    val scope = rememberCoroutineScope()
    val settingsRepo = settings ?: remember(services) { services.settings.appSettings() }
    val savedSettings by settingsRepo.settings.collectAsState()
    var liveAppearance by remember(appearance) { mutableStateOf(appearance) }
    var settingsOpen by remember { mutableStateOf(initialSettingsOpen) }
    var listenPlaying by remember { mutableStateOf(false) }
    var listenMode by remember { mutableStateOf("eq") }
    var abSource by remember { mutableStateOf("pink_noise") }
    var abLoudnessMatch by remember { mutableStateOf(true) }
    var apoStatusText by remember { mutableStateOf("Checking Equalizer APO…") }
    val compareVm = compareViewModel ?: remember(engine) { SharedCompareViewModel(engine, scope, Dispatchers.IO) }
    val eqVm = eqEditorViewModel ?: remember(engine) { SharedEqEditorViewModel(engine, scope, Dispatchers.IO) }
    val deviceVm = deviceViewModel ?: remember(engine) {
        SharedDeviceViewModel(engine, SidecarDeviceClient(engine), scope, Dispatchers.IO)
    }
    val presetsVm = presetsViewModel ?: remember(engine) {
        SharedPresetsViewModel(engine, scope, Dispatchers.IO)
    }
    val deviceUi by deviceVm.ui.collectAsState()
    val eqUi by eqVm.ui.collectAsState()
    var kind by remember { mutableStateOf(initialKind) }
    var tab by remember { mutableStateOf(initialTab ?: MATCH_KINDS.indexOfFirst { it.first == initialKind }.coerceAtLeast(0)) }
    var searchOpen by remember { mutableStateOf(false) }
    val vm = if (kind == "headphone") headphones else iem
    // one message per kind (a headphone message does not show on the IEM tab); the sequence number restarts the timer when the same text comes again
    var iemSaid by remember { mutableStateOf<Said?>(null) }
    var headphoneSaid by remember { mutableStateOf<Said?>(null) }
    val seq = remember { java.util.concurrent.atomic.AtomicLong() }
    // the kind on screen starts when it is first shown; the other one stays idle until its tab is used
    LaunchedEffect(kind, tab) { if (tab < 2) vm.ensureStarted() }
    var iemFitDoc by remember { mutableStateOf<app.squigmatch.shared.EqDocument?>(null) }
    var hpFitDoc by remember { mutableStateOf<app.squigmatch.shared.EqDocument?>(null) }
    LaunchedEffect(tab, iem.canUseFit, headphones.canUseFit) {
        if (tab == 4) {
            iemFitDoc = if (iem.canUseFit) withContext(Dispatchers.IO) { runCatching { engine.eqFromFit("iem") }.getOrNull() } else null
            hpFitDoc = if (headphones.canUseFit) withContext(Dispatchers.IO) { runCatching { engine.eqFromFit("headphone") }.getOrNull() } else null
        }
    }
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
        deviceVm.loadQuickLoadAndCatalogue()
        deviceVm.refresh(presenceOnly = true)
        while (true) {
            delay(5_000)
            if (currentTab != 4 && !deviceWorking) deviceVm.refresh(presenceOnly = true)
        }
    }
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
    // Check Equalizer APO status when Settings opens.
    LaunchedEffect(settingsOpen) {
        if (settingsOpen) {
            apoStatusText = withContext(Dispatchers.IO) {
                runCatching {
                    val obj = engine.apoDeskStatus()
                    if (obj["found"]?.jsonPrimitive?.booleanOrNull == true) {
                        "Found at ${obj["config_dir"]?.jsonPrimitive?.contentOrNull.orEmpty()}"
                    } else "Equalizer APO config folder not found on this PC."
                }.getOrElse { "Couldn't check Equalizer APO." }
            }
        }
    }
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
                    val doc = runCatching { withContext(Dispatchers.IO) { engine.eqFromFit(event.kind) } }.getOrNull()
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
    LaunchedEffect(iem) { iem.messages.collect { iemSaid = Said(seq.incrementAndGet(), it) } }
    LaunchedEffect(headphones) { headphones.messages.collect { headphoneSaid = Said(seq.incrementAndGet(), it) } }
    LaunchedEffect(iem) { iem.events.collect { handleMatchEvent(it) { s -> iemSaid = Said(seq.incrementAndGet(), s) } } }
    LaunchedEffect(headphones) { headphones.events.collect { handleMatchEvent(it) { s -> headphoneSaid = Said(seq.incrementAndGet(), s) } } }
    LaunchedEffect(iemSaid?.seq) { if (iemSaid != null) { delay(8000); iemSaid = null } }
    LaunchedEffect(headphoneSaid?.seq) { if (headphoneSaid != null) { delay(8000); headphoneSaid = null } }
    LaunchedEffect(iem.notice) { if (iem.notice != null) { delay(12000); iem.noticeShown() } }
    LaunchedEffect(headphones.notice) { if (headphones.notice != null) { delay(12000); headphones.noticeShown() } }
    val message = (if (kind == "headphone") headphoneSaid else iemSaid)?.text
    val slots = remember(engine, listenPlaying, listenMode, abSource, abLoudnessMatch) {
        MatchResultSlots(
            loadConverter = { onChanged -> ConverterControl(engine, onChanged) },
            onPushApo = { mvm ->
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        runCatching {
                            val doc = engine.eqFromFit(mvm.kind)
                            val json = Engine.json.encodeToString(app.squigmatch.shared.EqDocument.serializer(), doc)
                            val src = mvm.state?.side("source")?.short?.ifBlank { "Fit" } ?: "Fit"
                            val tgt = mvm.state?.side("target")?.short?.ifBlank { "Target" } ?: "Target"
                            engine.apoDeskPush(json, "$src to $tgt")
                        }
                    }
                    sayMsg(res.getOrNull()?.get("message")?.jsonPrimitive?.contentOrNull ?: res.exceptionOrNull()?.message ?: "Push to APO failed.")
                }
            },
            onSavePreset = { mvm ->
                val src = mvm.state?.side("source")?.short?.ifBlank { "Fit" } ?: "Fit"
                val tgt = mvm.state?.side("target")?.short?.ifBlank { "Target" } ?: "Target"
                val name = "$src to $tgt"
                presetsVm.saveFromFit(mvm.kind, name, mvm.kind) { _, msg -> sayMsg(msg) }
            },
            onToggleListen = { mvm ->
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        runCatching {
                            if (listenPlaying) {
                                engine.abDeskStop()
                                false
                            } else {
                                val doc = engine.eqFromFit(mvm.kind)
                                val json = Engine.json.encodeToString(app.squigmatch.shared.EqDocument.serializer(), doc)
                                engine.abDeskStart(json, listenMode, abSource, abLoudnessMatch)
                                true
                            }
                        }
                    }
                    res.onSuccess { listenPlaying = it }
                        .onFailure { sayMsg(it.message ?: "Audio preview unavailable.") }
                }
            },
            listenPlaying = listenPlaying,
            listenMode = listenMode,
            onListenMode = { mode ->
                listenMode = mode
                if (listenPlaying) {
                    scope.launch { withContext(Dispatchers.IO) { runCatching { engine.abDeskSet(mode = mode) } } }
                }
            },
        )
    }

    CompositionLocalProvider(LocalPlatformServices provides services) {
        SmTheme(liveAppearance.spec, liveAppearance.mode, liveAppearance.material, SmDensity.Desktop, DesktopFonts) {
            val onMica = mica && liveAppearance.mode != SmMode.Black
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
                },
                blur = false,
                windowBacked = onMica,
            ) {
                Column(Modifier.fillMaxSize()) {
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
                    )
                    Box(Modifier.weight(1f)) {
                        when (tab) {
                            2 -> SharedCompareScreen(
                                vm = compareVm,
                                onUseInMatch = { curveId, side ->
                                    val targetKind = when (compareVm.ui.value.curveKinds[curveId]) {
                                        "headphone" -> "headphone"
                                        "iem" -> "iem"
                                        else -> kind
                                    }
                                    kind = targetKind
                                    val targetVm = if (targetKind == "headphone") headphones else iem
                                    targetVm.ensureStarted()
                                    targetVm.useCompareCurve(curveId, if (side == "target") Side.Target else Side.Source)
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
                                    val doc = eqUi.eq.toDocument()
                                    deviceVm.receiveFromMatch(doc, eqUi.title, deviceUi.offer != null)
                                    tab = 4
                                },
                                onPushApo = { doc, name ->
                                    scope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            runCatching {
                                                val json = Engine.json.encodeToString(app.squigmatch.shared.EqDocument.serializer(), doc)
                                                engine.apoDeskPush(json, name)
                                            }
                                        }
                                        eqVm.say(res.getOrNull()?.get("message")?.jsonPrimitive?.contentOrNull ?: res.exceptionOrNull()?.message ?: "Push to APO failed.")
                                    }
                                },
                                onToggleListen = { doc ->
                                    scope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            runCatching {
                                                if (listenPlaying) {
                                                    engine.abDeskStop()
                                                    false
                                                } else {
                                                    val json = Engine.json.encodeToString(app.squigmatch.shared.EqDocument.serializer(), doc)
                                                    engine.abDeskStart(json, listenMode, abSource, abLoudnessMatch)
                                                    true
                                                }
                                            }
                                        }
                                        res.onSuccess { listenPlaying = it }
                                            .onFailure { eqVm.say(it.message ?: "Audio preview unavailable.") }
                                    }
                                },
                                listenPlaying = listenPlaying,
                                listenMode = listenMode,
                                onListenMode = { mode ->
                                    listenMode = mode
                                    if (listenPlaying) {
                                        scope.launch { withContext(Dispatchers.IO) { runCatching { engine.abDeskSet(mode = mode) } } }
                                    }
                                },
                                modifier = Modifier.fillMaxSize(),
                                layout = MatchLayout.Wide,
                            )
                            4 -> {
                                val editorDoc = eqUi.eq.toDocument()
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
                                    ))
                                    val hpHas = headphones.canUseFit
                                    add(QuickLoadSource(
                                        id = "headphone",
                                        title = "Headphone fit",
                                        subtitle = if (hpHas) (headphones.state?.summary ?: "Ready") else "No headphone fit yet",
                                        eq = hpFitDoc,
                                        enabled = hpHas && hpFitDoc != null,
                                    ))
                                }
                                SharedDeviceScreen(
                                    vm = deviceVm,
                                    currentSources = currentSources,
                                    modifier = Modifier.fillMaxSize(),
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
                if (settingsOpen) {
                    DesktopSettingsDialog(
                        appearance = liveAppearance,
                        onAppearanceChange = { next ->
                            liveAppearance = next
                            chrome?.setDarkTitle(!next.mode.isLight)
                            settingsRepo.update {
                                it.copy(
                                    themeId = next.spec.id ?: "ocean",
                                    theme = when (next.mode) { SmMode.Black -> "black"; SmMode.Light -> "light"; SmMode.Dark -> "dark" },
                                    style = if (next.material == SmMaterial.Glass) "glass" else "current",
                                )
                            }
                        },
                        defaults = savedSettings.defaults,
                        onDefaultsChange = { d -> settingsRepo.update { it.copy(defaults = d) } },
                        abSource = abSource,
                        abLoudnessMatch = abLoudnessMatch,
                        onAbSourceChange = { src ->
                            abSource = src
                            if (listenPlaying) scope.launch { withContext(Dispatchers.IO) { runCatching { engine.abDeskSet(source = src) } } }
                        },
                        onAbLoudnessChange = { lm ->
                            abLoudnessMatch = lm
                            if (listenPlaying) scope.launch { withContext(Dispatchers.IO) { runCatching { engine.abDeskSet(loudnessMatch = lm) } } }
                        },
                        apoStatusText = apoStatusText,
                        onDismiss = { settingsOpen = false },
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
