package app.squigmatch.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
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
        "search", "target_curves", "target_curve_list", "browse_brands" -> "[]"
        "browse" -> """{"total":0,"matched":0,"rows":[]}"""
        else -> stateJson
    }
}

/** Renders the Match window (no visible window, so no Mica behind it) at [width]x[height] with the state in [stateJson] and returns the PNG bytes. [kind] is the tab shown. */
fun renderMatchPng(
    stateJson: String, width: Int = 1440, height: Int = 900, kind: String = "iem", appearance: Appearance = Appearance.fromProperties(),
    scrollAt: Offset? = null, scrollBy: Float = 0f,
): ByteArray {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    val services = inMemoryPlatformServices()
    val settings = services.settings.appSettings()
    val engine = Engine(CannedBridge(stateJson))
    fun vm(k: String) = MatchViewModel(engine, scope, Dispatchers.Unconfined, k, ReplayPolicy.None, services, settings)
    val iem = vm("iem"); val headphones = vm("headphone")
    val scene = ImageComposeScene(width, height, Density(1f)) { MatchApp(iem, headphones, engine, services, appearance, initialKind = kind) }
    try {
        var t = 0L
        repeat(40) { scene.render(t); t += 50_000_000L }   // let the page start and the chart's animation settle
        if (scrollAt != null) { scene.sendPointerEvent(PointerEventType.Scroll, scrollAt, scrollDelta = Offset(0f, scrollBy)); repeat(20) { scene.render(t); t += 50_000_000L } }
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
