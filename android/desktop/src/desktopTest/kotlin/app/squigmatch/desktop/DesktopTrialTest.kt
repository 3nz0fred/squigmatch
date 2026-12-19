package app.squigmatch.desktop

import app.squigmatch.android.Engine
import app.squigmatch.android.EngineBridge
import app.squigmatch.android.readBundledText
import app.squigmatch.android.ui.theme.StyleSpecs
import app.squigmatch.android.ui.theme.ThemeSpecs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.log10
import kotlin.math.sin

/** The state the real engine would return (ENGINE_API.md), with synthetic curves, so the window can be rendered without Python. */
internal fun syntheticStateJson(): String {
    val freqs = (0 until 256).map { 20.0 * Math.pow(1000.0, it / 255.0) }
    fun curve(a: Double, b: Double) = freqs.joinToString(",", "[", "]") { String.format(java.util.Locale.US, "%.2f", a * sin(log10(it) * 3) + b) }
    val filters = (1..10).joinToString(",", "[", "]") { """{"type":"PK","fc":${100.0 * it},"gain":1.5,"q":2.0,"role":"fitted"}""" }
    fun side(name: String, rev: String) = """{"loaded":true,"describe":"$name","short":"$name","rig":"711","reviewers":1,"mine":true,"stack":[{"index":0,"name":"$name","reviewer":"$rev","rig":"711"}]}"""
    return """{"kind":"iem","index_count":23613,"sides":{"source":${side("Moondrop Blessing 2", "Adri-N")},"target":${side("Thieaudio Monarch MkIV \u2014 [Bass Audio]", "Bass Audio")}},
        "settings":{"n_bands":10},"presets":[5,8,10,15,20,30,50,100],
        "curves":{"freqs":${freqs.joinToString(",", "[", "]")},"src":${curve(4.0, 60.0)},"tgt":${curve(5.0, 61.0)},"post":${curve(5.0, 61.0)},"eq":${curve(3.0, 0.0)},"err":${curve(0.5, 0.0)},
        "filters":$filters,"preamp":-5.2,"error_before":1.46,"error_after":0.12,"error_full_before":2.1,"error_full_after":0.3}}"""
}

class DesktopTrialTest {
    @Test fun bundledThemeAndStyleFilesLoadFromTheClasspath() {
        assertTrue(ThemeSpecs.presets(readBundledText("themes.json")).any { it.id == "ocean" })
        assertNotNull(StyleSpecs.parse(readBundledText("styles.json")))
    }

    @Test fun tokensAreSteppedAndDark() {
        val t = Tokens.load()
        assertTrue(t.bg.red < t.s1.red + 0.2f)
        val l = { c: androidx.compose.ui.graphics.Color -> c.red + c.green + c.blue }
        assertTrue(l(t.bg) < l(t.s1) && l(t.s1) < l(t.s2) && l(t.s2) < l(t.s3), "window < panel < control < hover")
    }

    @Test fun theWindowRendersAtFullSizeWithContent() {
        val png = renderMatchPng(syntheticStateJson())
        val img = ImageIO.read(ByteArrayInputStream(png))
        assertEquals(1440, img.width); assertEquals(900, img.height)
        val colours = HashSet<Int>()
        for (y in 0 until img.height step 7) for (x in 0 until img.width step 7) colours += img.getRGB(x, y)
        assertTrue(colours.size > 200, "expected a drawn window, got ${colours.size} colours")
        val out = File("build/desktop-trial-test.png"); out.parentFile.mkdirs(); out.writeBytes(png)
    }

    private class Recording : EngineBridge {
        val calls = mutableListOf<Pair<String, List<Any?>>>()
        override fun call(fn: String, args: List<Any?>): String {
            calls += fn to args
            return when (fn) { "load_index" -> """{"count":1}"""; "progress" -> ""; "search" -> "[]"; "fit" -> """{"ok":true,"state":${syntheticStateJson()}}"""; "fit_progress" -> """{"running":true,"bands":3,"total":10}"""; else -> syntheticStateJson() }
        }
    }

    @Test fun settingsAndFitGoThroughTheEngine() {
        val bridge = Recording()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val model = MatchModel(Engine(bridge), scope, io = Dispatchers.Unconfined)
        model.start()
        assertTrue(model.indexReady)
        model.setSetting("n_bands", 15)
        model.setLimit("boost", 9.0)
        assertTrue(bridge.calls.any { it.first == "set_settings" && it.second[1].toString() == """{"n_bands":15}""" })
        assertTrue(bridge.calls.any { it.first == "set_settings" && it.second[1].toString() == """{"limits":{"boost":9.0}}""" })
        model.fitEq()
        assertTrue(bridge.calls.any { it.first == "fit" })
        assertEquals(false, model.fitting)
        assertEquals(0.12, model.state!!.curves.errorAfter!!, 1e-9)
        scope.cancel()
    }

    @Test fun anEngineRestartReloadsTheIndexAndSettings() {
        val bridge = Recording()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val model = MatchModel(Engine(bridge), scope, io = Dispatchers.Unconfined)
        model.start()
        model.setSetting("max_out", true)
        bridge.calls.clear()
        model.onEngineRestart()
        assertTrue(bridge.calls.any { it.first == "load_index" })
        assertTrue(bridge.calls.any { it.first == "set_settings" && it.second[1].toString() == """{"max_out":true}""" })
        assertTrue(model.indexReady)
        assertTrue(model.notice!!.startsWith("Engine restarted"))
        scope.cancel()
    }

    @Test fun systemFontsAreFound() {
        println("fonts: text=${Fonts.textName} mono=${Fonts.monoName}")
    }
}
