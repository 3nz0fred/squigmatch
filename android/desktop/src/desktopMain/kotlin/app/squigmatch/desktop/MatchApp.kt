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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import app.squigmatch.desktop.chrome.NativeChrome
import app.squigmatch.desktop.chrome.TitleBar
import app.squigmatch.shared.Engine
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ui.LoadConverterButton
import app.squigmatch.shared.match.ui.MATCH_KINDS
import app.squigmatch.shared.match.ui.MatchLayout
import app.squigmatch.shared.match.ui.MatchResultSlots
import app.squigmatch.shared.match.ui.MatchScreen
import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.platform.PlatformServices
import app.squigmatch.shared.ui.components.SmBackdrop
import app.squigmatch.shared.ui.tokens.SmDensity
import app.squigmatch.shared.ui.tokens.SmMaterial
import app.squigmatch.shared.ui.tokens.SmTheme
import kotlinx.coroutines.delay

/**
 * What only the desktop adds to the shared Match result: the rig converter loader (pure engine work behind the same
 * acknowledgement as Android), and nothing else yet. A/B listening is a disabled placeholder until phase 7, so there is no [MatchResultSlots.abCard].
 */
fun desktopMatchSlots(engine: Engine): MatchResultSlots = MatchResultSlots(
    loadConverter = { onChanged -> LoadConverterButton(engine, onChanged) },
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
) {
    var kind by remember { mutableStateOf(initialKind) }
    val vm = if (kind == "headphone") headphones else iem
    var message by remember { mutableStateOf<String?>(null) }
    // the kind on screen starts when it is first shown; the other one stays idle until its tab is used
    LaunchedEffect(kind) { vm.ensureStarted() }
    // each channel is collected exactly once. Hand-offs to the Compare tab, the editor and the device have no destination in this window yet
    // and their buttons are not shown, so the events are only taken off the queue.
    LaunchedEffect(iem) { iem.messages.collect { message = it } }
    LaunchedEffect(headphones) { headphones.messages.collect { message = it } }
    LaunchedEffect(iem) { iem.events.collect { } }
    LaunchedEffect(headphones) { headphones.events.collect { } }
    LaunchedEffect(message) { if (message != null) { delay(8000); message = null } }
    val slots = remember(engine) { desktopMatchSlots(engine) }

    CompositionLocalProvider(LocalPlatformServices provides services) {
        SmTheme(appearance.spec, appearance.mode, appearance.material, SmDensity.Desktop, DesktopFonts) {
            SmBackdrop(Modifier.fillMaxSize(), blur = false, windowBacked = mica) {
                Column(Modifier.fillMaxSize()) {
                    TitleBar(
                        vm.status, vm.error == null, chrome, selected = MATCH_KINDS.indexOfFirst { it.first == kind }.coerceAtLeast(0),
                        onSelect = { if (it in MATCH_KINDS.indices) kind = MATCH_KINDS[it].first },
                        deviceName = null,   // "No device": the title bar's chip until the device phase (no discovery yet)
                        windowBacked = mica && appearance.material == SmMaterial.Glass,
                    )
                    Box(Modifier.weight(1f)) {
                        MatchScreen(iem, headphones, kind, { kind = it }, onSettings = null, Modifier.fillMaxSize(), slots, MatchLayout.Wide, message)
                    }
                }
            }
        }
    }
}
