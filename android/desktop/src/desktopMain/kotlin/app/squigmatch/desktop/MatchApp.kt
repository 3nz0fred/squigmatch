package app.squigmatch.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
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
import app.squigmatch.shared.eq.SharedEqEditorViewModel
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
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmMode
import app.squigmatch.shared.ui.tokens.SmTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay

/**
 * What only the desktop adds to the shared Match result: the rig converter control (pure engine work behind the same
 * acknowledgement as Android: Load while none is installed, Remove once one is), and nothing else yet. A/B listening is a disabled placeholder until phase 7, so there is no [MatchResultSlots.abCard].
 */
/** What the window answers to a hand-off it has no destination for. */
const val NOT_ON_DESKTOP = "Not on desktop yet"

private class Said(val seq: Long, val text: String)

fun desktopMatchSlots(engine: Engine): MatchResultSlots = MatchResultSlots(
    loadConverter = { onChanged -> ConverterControl(engine, onChanged) },
)

/**
 * The whole Match window: the title bar (with the IEMs and Headphones tabs), then the shared Match screen at desktop density in its
 * wide layout (Reference design 2, desktop). [mica]: the window is transparent over the system backdrop. The app collects each view model's
 * messages once here, and shows the latest in the output bar.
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
) {
    val scope = rememberCoroutineScope()
    val compareVm = compareViewModel ?: remember(engine) { SharedCompareViewModel(engine, scope, Dispatchers.IO) }
    val eqVm = eqEditorViewModel ?: remember(engine) { SharedEqEditorViewModel(engine, scope, Dispatchers.IO) }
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
    // Compare and EQ editor hand-offs are live on desktop; device/preset hand-offs wait for phases 6-7.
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
            else -> onSay(NOT_ON_DESKTOP)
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
    val slots = remember(engine) { desktopMatchSlots(engine) }

    CompositionLocalProvider(LocalPlatformServices provides services) {
        SmTheme(appearance.spec, appearance.mode, appearance.material, SmDensity.Desktop, DesktopFonts) {
            // Black means black: over Mica the glass panes would sit on the system's grey backdrop (sampled: the same grey as Dark), so Black
            // paints its own #000 base under the glass tint and leaves the Mica out
            val onMica = mica && appearance.mode != SmMode.Black
            SmBackdrop(
                Modifier.fillMaxSize().onPreviewKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && e.isCtrlPressed && e.key == Key.K) {
                        searchOpen = !searchOpen
                        true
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
                        deviceName = null,   // "No device": the title bar's chip until the device phase (no discovery yet)
                        onSearch = { searchOpen = true },
                        windowBacked = onMica && appearance.material == SmMaterial.Glass,
                    )
                    Box(Modifier.weight(1f)) {
                        when (tab) {
                            2 -> SharedCompareScreen(
                                vm = compareVm,
                                onUseInMatch = { curveId, side ->
                                    vm.useCompareCurve(curveId, if (side == "target") Side.Target else Side.Source)
                                    tab = MATCH_KINDS.indexOfFirst { it.first == kind }.coerceAtLeast(0)
                                },
                                onSettings = null,
                                modifier = Modifier.fillMaxSize(),
                                layout = MatchLayout.Wide,
                            )
                            3 -> SharedEqEditorScreen(
                                vm = eqVm,
                                onSettings = null,
                                onSendToDevice = null,
                                modifier = Modifier.fillMaxSize(),
                                layout = MatchLayout.Wide,
                            )
                            else -> MatchScreen(iem, headphones, kind, { kind = it; tab = MATCH_KINDS.indexOfFirst { p -> p.first == it }.coerceAtLeast(0) }, onSettings = null, Modifier.fillMaxSize(), slots, MatchLayout.Wide, message)
                        }
                    }
                }
                if (searchOpen) {
                    GlobalSearchDialog(
                        vm = vm,
                        kind = kind,
                        onKind = { kind = it },
                        onDismiss = { searchOpen = false },
                    )
                }
            }
        }
    }
}
