package app.squigmatch.desktop

import androidx.compose.runtime.LaunchedEffect
import app.squigmatch.desktop.chrome.ChromeRegions
import app.squigmatch.desktop.chrome.NativeChrome
import app.squigmatch.desktop.chrome.micaSupported
import kotlinx.coroutines.delay
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.unit.DpSize
import java.awt.Toolkit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.squigmatch.shared.Engine
import app.squigmatch.shared.SidecarBridge
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
import app.squigmatch.shared.platform.desktopPlatformServices
import app.squigmatch.shared.settings.appSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/** DWM system backdrop behind the transparent window: 4 is Mica Alt (the default: a flatter, more neutral base under the panels), 2 is Mica (`-Dsquigmatch.backdrop=2` to compare). */
val MICA_BACKDROP: Int = System.getProperty("squigmatch.backdrop")?.toIntOrNull() ?: 4

/** The data folder of the desktop trial window: not the user's real ~/.squigmatch (override with -Dsquigmatch.home=<dir>). */
fun trialHome(): String {
    System.getProperty("squigmatch.home")?.takeIf { it.isNotBlank() }?.let { return File(it).also { d -> d.mkdirs() }.path }
    return File(System.getenv("APPDATA") ?: System.getProperty("user.home"), "SquigMatch-desktop-trial").also { it.mkdirs() }.path
}

fun main() {
    val t0 = System.nanoTime()
    val home = trialHome()
    val bridge = SidecarBridge(home)
    val engine = Engine(bridge)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val services = desktopPlatformServices(File(home, "settings.json"))
    // one view model per kind over the one settings repository; the headphone one is idle until its tab is used
    val settings = services.settings.appSettings()
    val saved = settings.settings.value
    val model = MatchViewModel(engine, CoroutineScope(SupervisorJob() + Dispatchers.Main), kind = "iem", replay = ReplayPolicy.Replay, services = services, settings = settings)
    val headphones = MatchViewModel(engine, CoroutineScope(SupervisorJob() + Dispatchers.Main), kind = "headphone", replay = ReplayPolicy.Replay, services = services, settings = settings)
    Runtime.getRuntime().addShutdownHook(Thread { settings.flush() })
    bridge.onRestart = { model.onEngineRestart(); headphones.onEngineRestart() }   // both kinds lose their models; one that never started does nothing
    val savedAppearance = Appearance(
        spec = Appearance.spec(saved.themeId.takeIf { it.isNotBlank() && it != "default" } ?: "ocean"),
        mode = when (saved.theme.lowercase()) {
            "black" -> app.squigmatch.shared.ui.tokens.SmMode.Black
            "light" -> app.squigmatch.shared.ui.tokens.SmMode.Light
            else -> app.squigmatch.shared.ui.tokens.SmMode.Dark
        },
        material = if (saved.style.lowercase() in setOf("current", "flat")) app.squigmatch.shared.ui.tokens.SmMaterial.Flat else app.squigmatch.shared.ui.tokens.SmMaterial.Glass,
    )
    val appearance = Appearance(
        spec = System.getProperty("squigmatch.theme")?.let { Appearance.spec(it) } ?: savedAppearance.spec,
        mode = when (System.getProperty("squigmatch.mode")?.lowercase()) {
            "black" -> app.squigmatch.shared.ui.tokens.SmMode.Black
            "light" -> app.squigmatch.shared.ui.tokens.SmMode.Light
            "dark" -> app.squigmatch.shared.ui.tokens.SmMode.Dark
            else -> savedAppearance.mode
        },
        material = when (System.getProperty("squigmatch.material")?.lowercase()) {
            "flat" -> app.squigmatch.shared.ui.tokens.SmMaterial.Flat
            "glass" -> app.squigmatch.shared.ui.tokens.SmMaterial.Glass
            else -> savedAppearance.material
        },
    )
    // the tab the window opens on: the saved start-up default, or `-Dsquigmatch.kind=headphone` (dev)
    val initialKind = (System.getProperty("squigmatch.kind") ?: model.defaults.tab).let { if (it == "headphone") "headphone" else "iem" }
    val shown = if (initialKind == "headphone") headphones else model
    val micaTry = micaSupported()
    application {
        val state = rememberWindowState(size = Toolkit.getDefaultToolkit().screenSize.let { screen ->
            DpSize(minOf(1440, screen.width - 40).dp, minOf(900, screen.height - 100).dp)   // 1440x900, smaller on a small screen
        })
        Window(onCloseRequest = { bridge.close(); settings.flush(); exitApplication() }, state = state, title = "SquigMatch", undecorated = true, transparent = micaTry) {
            window.minimumSize = java.awt.Dimension(1000, 640)
            val chrome = remember { NativeChrome(window, ChromeRegions()) }
            LaunchedEffect(Unit) {
                withFrameNanos { }
                if (chrome.install(micaTry)) { chrome.setDarkTitle(!appearance.mode.isLight); if (micaTry) chrome.setBackdrop(MICA_BACKDROP).let { if (it != 0) System.err.println("[desktop] mica backdrop refused: 0x${it.toString(16)}") }; delay(1000); chrome.rescan() }
            }
            remember {
                shown.start()   // the other kind starts when its tab is first shown
                if (System.getProperty("squigmatch.debug.startboth") == "true") (if (shown === model) headphones else model).start()   // memory runs: both kinds loaded, as after a visit to each tab
                if (System.getProperty("squigmatch.demo") == "true") {
                    val (a, b) = if (shown.kind == "headphone") "HD 650" to "HD 800" else "Blessing 2 Adri" to "Monarch MkIV Bass Audio"
                    runDemo(scope, engine, shown, a, b, System.getProperty("squigmatch.fits")?.toIntOrNull() ?: 1)
                }
                System.err.println("[desktop] first composition ${(System.nanoTime() - t0) / 1_000_000} ms after main()")
            }
            LaunchedEffect(Unit) { capGpuCache(window) }
            LaunchedEffect(Unit) {
                withFrameNanos { }
                System.err.println("[desktop] first frame: JVM uptime ${java.lang.management.ManagementFactory.getRuntimeMXBean().uptime} ms, ${(System.nanoTime() - t0) / 1_000_000} ms after main()")
            }
            MatchApp(model, headphones, engine, services, appearance, mica = micaTry, chrome = chrome, initialKind = initialKind, settings = settings)
        }
    }
}
