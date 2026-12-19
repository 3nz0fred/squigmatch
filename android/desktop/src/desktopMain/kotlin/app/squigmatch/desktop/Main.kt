package app.squigmatch.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.unit.DpSize
import java.awt.Toolkit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.squigmatch.android.Engine
import app.squigmatch.android.SidecarBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/** The data folder of the desktop trial window: not the user's real ~/.squigmatch. */
fun trialHome(): String = File(System.getenv("APPDATA") ?: System.getProperty("user.home"), "SquigMatch-desktop-trial").also { it.mkdirs() }.path

fun main() {
    val t0 = System.nanoTime()
    val bridge = SidecarBridge(trialHome())
    val engine = Engine(bridge)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val model = MatchModel(engine, scope)
    bridge.onRestart = { model.onEngineRestart() }
    val tokens = Tokens.load()
    application {
        val state = rememberWindowState(size = Toolkit.getDefaultToolkit().screenSize.let { screen ->
            DpSize(minOf(1440, screen.width - 40).dp, minOf(900, screen.height - 100).dp)   // 1440x900, smaller on a small screen
        })
        Window(onCloseRequest = { bridge.close(); exitApplication() }, state = state, title = "SquigMatch") {
            remember {
                model.start()
                if (System.getProperty("squigmatch.demo") == "true") model.demo("Blessing 2 Adri", "Monarch MkIV Bass Audio", System.getProperty("squigmatch.fits")?.toIntOrNull() ?: 1)
                System.err.println("[desktop] first composition ${(System.nanoTime() - t0) / 1_000_000} ms after main()")
            }
            LaunchedEffect(Unit) { capGpuCache(window) }
            LaunchedEffect(Unit) {
                withFrameNanos { }
                System.err.println("[desktop] first frame: JVM uptime ${java.lang.management.ManagementFactory.getRuntimeMXBean().uptime} ms, ${(System.nanoTime() - t0) / 1_000_000} ms after main()")
            }
            // Mica: ComposeWindowStyler resolves, but a Mica backdrop needs a transparent window, and Compose only allows that
            // undecorated (custom title bar, caption buttons and resize edges: not part of the trial). Solid window colour for now.
            MatchApp(model, tokens, mica = false)
        }
    }
}
