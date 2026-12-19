package app.squigmatch.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.settings.appSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

/** An engine that answers from one saved state (a real `state` reply), for rendering the window without Python or a network. */
class CannedBridge(private val stateJson: String) : EngineBridge {
    override fun call(fn: String, args: List<Any?>): String = when (fn) {
        "load_index" -> """{"count": 0}"""
        "progress" -> ""
        "search" -> "[]"
        else -> stateJson
    }
}

/** Renders the Match window (no visible window) at [width]x[height] with the state in [stateJson] and returns the PNG bytes. */
fun renderMatchPng(stateJson: String, width: Int = 1440, height: Int = 900, fitting: Boolean = false): ByteArray {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    val model = inMemoryPlatformServices().let { MatchViewModel(Engine(CannedBridge(stateJson)), scope, Dispatchers.Unconfined, replay = ReplayPolicy.None, services = it, settings = it.settings.appSettings()) }
    model.start()
    val scene = ImageComposeScene(width, height, Density(1f)) { MatchApp(model, Appearance.fromProperties()) }
    try {
        var t = 0L
        repeat(40) { scene.render(t); t += 50_000_000L }   // let the chart's animation settle
        val image = scene.render(t)
        return image.encodeToData(EncodedImageFormat.PNG)!!.bytes
    } finally { scene.close(); scope.cancel() }
}

/** `renderScreenshot <state.json> <out.png>`: for the design review picture. */
object ScreenshotMain {
    @JvmStatic fun main(args: Array<String>) {
        val png = renderMatchPng(File(args[0]).readText(Charsets.UTF_8), height = args.getOrNull(2)?.toInt() ?: 900)
        File(args[1]).apply { parentFile.mkdirs() }.writeBytes(png)
        println("wrote ${args[1]} (${png.size} bytes)")
    }
}
