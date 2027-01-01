package app.squigmatch.desktop

import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.squigmatch.desktop.chrome.ChromeRegions
import app.squigmatch.desktop.chrome.MIN_WINDOW_WIDTH_DP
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
import app.squigmatch.shared.DesktopErrorLog
import app.squigmatch.shared.Engine
import app.squigmatch.shared.SidecarBridge
import app.squigmatch.shared.about.AboutViewModel
import app.squigmatch.shared.compare.SharedCompareViewModel
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
import app.squigmatch.shared.platform.desktopPlatformServices
import app.squigmatch.shared.settings.appSettings
import app.squigmatch.shared.ui.theme.ThemeController
import app.squigmatch.shared.ui.theme.ThemeStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/** DWM system backdrop behind the transparent window: 4 is Mica Alt (the default: a flatter, more neutral base under the panels), 2 is Mica (`-Dsquigmatch.backdrop=2` to compare). */
val MICA_BACKDROP: Int = System.getProperty("squigmatch.backdrop")?.toIntOrNull() ?: 4

private val trace = System.getenv("SQUIGMATCH_STARTUP_TRACE")?.let { File(it) }

private fun mark(stage: String) {
    trace?.let { runCatching { it.appendText("${System.currentTimeMillis()} $stage\n") } }
}

internal fun resumeTimer(delay: Int = 450, refresh: () -> Unit) =
    javax.swing.Timer(delay) { refresh() }.apply { isRepeats = false }

fun main() {
    var logHome: File? = null
    try {
        launchDesktop { home ->
            logHome = home
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                DesktopErrorLog.record(home, DesktopErrorLog.Stage.Application, error)
                if (previous != null) previous.uncaughtException(thread, error) else error.printStackTrace()
            }
        }
    } catch (error: Throwable) {
        logHome?.let { DesktopErrorLog.record(it, DesktopErrorLog.Stage.Startup, error) }
        runCatching {
            javax.swing.JOptionPane.showMessageDialog(null,
                "SquigMatch could not start. Check the data folder permissions and the installation. " +
                    "If the problem continues, check error.log in the data folder.",
                "SquigMatch", javax.swing.JOptionPane.ERROR_MESSAGE)
        }
        throw error
    }
}

private fun launchDesktop(onHome: (File) -> Unit) {
    mark("main")
    setPreviewIdentity()
    val t0 = System.nanoTime()
    val folder = dataFolder()
    onHome(folder.dir)
    val home = folder.dir.path
    // one window per home folder; the lock is held until the process ends
    val instance = openHome(File(home)) {
        javax.swing.JOptionPane.showMessageDialog(null, it, "SquigMatch", javax.swing.JOptionPane.INFORMATION_MESSAGE)
    } ?: return
    val ready = prepareDataFolder(
        folder.dir, System.getProperty("squigmatch.version") ?: "development", folder.trial,
        say = { javax.swing.JOptionPane.showMessageDialog(null, it, "SquigMatch", javax.swing.JOptionPane.WARNING_MESSAGE) },
        ask = { javax.swing.JOptionPane.showConfirmDialog(null, it, "SquigMatch", javax.swing.JOptionPane.YES_NO_OPTION) == javax.swing.JOptionPane.YES_OPTION },
    )
    if (!ready) return instance.close()
    mark("lock")
    val bridge = SidecarBridge(home, importFrom = folder.qt?.takeIf { it.isDirectory }?.path)
    val engine = Engine(bridge)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    // Decode the title icon and resolve the two system typefaces while the window starts.
    // The UI uses the same synchronised caches. Keep composition and drawing on the UI thread.
    scope.launch(Dispatchers.IO) {
        appIconImages()
        Fonts.text
        Fonts.mono
    }
    val services = desktopPlatformServices(File(home, "settings.json"))
    // before anything reads the settings or the themes, so the first window already has the user's own
    val importMessage = folder.qt?.let { importQtSettings(it, File(home), services.settings) }
    // one view model per kind over the one settings repository; the headphone one is idle until its tab is used
    val settings = services.settings.appSettings()
    val saved = settings.settings.value
    val themes = ThemeController(ThemeStore(File(home, "themes.json")), settings, fallbackId = "ocean")
    val model = MatchViewModel(engine, CoroutineScope(SupervisorJob() + Dispatchers.Main), kind = "iem", replay = ReplayPolicy.Replay, services = services, settings = settings)
    val headphones = MatchViewModel(engine, CoroutineScope(SupervisorJob() + Dispatchers.Main), kind = "headphone", replay = ReplayPolicy.Replay, services = services, settings = settings)
    Runtime.getRuntime().addShutdownHook(Thread { settings.flush() })
    // made here, not by the window, so a restarted engine gets the comparison back before any waiting call runs
    val compare = SharedCompareViewModel(engine, CoroutineScope(SupervisorJob() + Dispatchers.Main), Dispatchers.IO)
    // checks for a newer version and device list when the saved switch is on; nothing is installed by itself
    val about = AboutViewModel(engine, CoroutineScope(SupervisorJob() + Dispatchers.Main), Dispatchers.IO, settings, services.urls, installedIn = installedFolder(System.getProperty("jpackage.app-path"))?.path)
    val engineRestarts = mutableStateOf(0)
    // each loses what the old engine held; one that never started does nothing
    bridge.onRestart = { engineRestarts.value++; model.onEngineRestart(); headphones.onEngineRestart(); compare.onEngineRestart() }
    // Start only the selected model after locking the home and installing replay hooks.
    // Its state/index requests already run on IO. The other kind stays lazy.
    val initialKind = (System.getProperty("squigmatch.kind") ?: model.defaults.tab).let { if (it == "headphone") "headphone" else "iem" }
    val shown = if (initialKind == "headphone") headphones else model
    shown.startDuringWindowCreation()
    about.onStart()
    val savedAppearance = Appearance(
        spec = themeFor(startThemeId(saved), themes.state.value).spec,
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
    val micaTry = micaSupported()
    application {
        val state = rememberWindowState(size = Toolkit.getDefaultToolkit().screenSize.let { screen ->
            DpSize(minOf(1440, screen.width - 40).dp, minOf(900, screen.height - 100).dp)   // 1440x900, smaller on a small screen
        })
        var closing by remember { mutableStateOf(false) }
        // off the window's thread: closing may wait for a write, and the window must go on painting meanwhile
        val appScope = rememberCoroutineScope()
        var quitting by remember { mutableStateOf(false) }
        val quit: () -> Unit = {
            if (!quitting) {
                quitting = true
                appScope.launch {
                    val started = !about.ui.value.installing || withContext(Dispatchers.IO) { about.install() }
                    if (!started) {     // nothing was installed: stay open and say why
                        quitting = false
                        closing = false
                        return@launch
                    }
                    withContext(Dispatchers.IO) { lastWork(bridge::shutDown, services.settings, settings) }
                    exitApplication()
                }
            }
        }
        LaunchedEffect(Unit) { about.ui.collect { if (it.installing) closing = true } }
        Window(onCloseRequest = { closing = true }, state = state, title = "SquigMatch", undecorated = true, transparent = micaTry) {
            window.minimumSize = java.awt.Dimension(MIN_WINDOW_WIDTH_DP, 640)
            var resumes by remember { mutableStateOf(0) }
            val resumeTimer = remember { resumeTimer { resumes++ } }
            androidx.compose.runtime.DisposableEffect(resumeTimer) { onDispose { resumeTimer.stop() } }
            val chrome = remember { NativeChrome(window, ChromeRegions()) { resumeTimer.restart() } }
            LaunchedEffect(Unit) {
                withFrameNanos { }
                if (chrome.install(micaTry)) { chrome.setDarkTitle(!appearance.mode.isLight); if (micaTry) chrome.setBackdrop(MICA_BACKDROP).let { if (it != 0) System.err.println("[desktop] mica backdrop refused: 0x${it.toString(16)}") }; delay(1000); chrome.rescan() }
            }
            remember {
                mark("composition")
                if (System.getProperty("squigmatch.debug.startboth") == "true") (if (shown === model) headphones else model).start()   // memory runs: both kinds loaded, as after a visit to each tab
                if (System.getProperty("squigmatch.demo") == "true") {
                    val (a, b) = if (shown.kind == "headphone") "HD 650" to "HD 800" else "Blessing 2 Adri" to "Monarch MkIV Bass Audio"
                    runDemo(scope, engine, shown, a, b, System.getProperty("squigmatch.fits")?.toIntOrNull() ?: 1)
                }
                System.err.println("[desktop] first composition ${(System.nanoTime() - t0) / 1_000_000} ms after main()")
            }
            LaunchedEffect(Unit) {
                while (true) {
                    delay(400)
                    if (instance.showWasRequested()) {   // a second launch: come to the front instead
                        state.isMinimized = false
                        window.isAlwaysOnTop = true
                        window.isAlwaysOnTop = false
                        window.requestFocus()
                    }
                }
            }
            if (trace != null) LaunchedEffect(shown) {
                androidx.compose.runtime.snapshotFlow { shown.indexReady }.first { it }
                mark("index")
                withFrameNanos { }
                mark("usable")
                // The external package check supplies a disposable home with cached measurements.
                if (System.getenv("SQUIGMATCH_PACKAGE_TEST") == "1") {
                    require(System.getenv("SQUIGMATCH_NO_DEVICE_SCAN") == "1")
                    require(File(home).name.startsWith("squigmatch-test-") && home == System.getenv("SQUIGMATCH_HOME"))
                    System.getProperty("squigmatch.profileFits")?.let {
                        exerciseChart(engine, shown, it.toInt(), ::mark)
                    }
                    withContext(Dispatchers.IO) {
                        fun call(fn: String, vararg args: Any) = bridge.call(fn, listOf("iem", *args))
                        call("load", "source", 743, 0, false)
                        call("load", "target", 786, 0, false)
                        call("set_settings", """{"n_bands":10,"use_shelves":false}""")
                        File(home, "fit.json").writeText(call("fit"))
                    }
                    mark("fit")
                    quit()
                }
            }
            LaunchedEffect(resumes) { capGpuCache(window) }
            LaunchedEffect(Unit) { window.setAppIcon() }   // the window and taskbar icon
            LaunchedEffect(Unit) {
                withFrameNanos { }
                mark("frame")
                System.err.println("[desktop] first frame: JVM uptime ${java.lang.management.ManagementFactory.getRuntimeMXBean().uptime} ms, ${(System.nanoTime() - t0) / 1_000_000} ms after main()")
            }
            MatchApp(
                model, headphones, engine, services, appearance, mica = micaTry, chrome = chrome, initialKind = initialKind, settings = settings,
                resumes = resumes, backupHome = folder.dir, themes = themes, startMessage = importMessage, importing = folder.qt != null, about = about, engineRestarts = engineRestarts.value, compareViewModel = compare, closeRequested = closing, onClose = quit, onKeepOpen = { closing = false; about.forgetInstall() },
            )
        }
    }
}
