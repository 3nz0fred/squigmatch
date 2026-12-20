package app.squigmatch.desktop

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
import app.squigmatch.shared.platform.inMemoryPlatformServices
import app.squigmatch.shared.settings.appSettings
import app.squigmatch.shared.match.Side
import app.squigmatch.shared.match.TargetMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.Assertions.assertEquals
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
        val model = testModel(Engine(bridge), scope)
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
        val model = testModel(Engine(bridge), scope)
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

/** The Match ViewModel's side-specific behaviour: stacking, the target curve list, the library browser and restart recovery of both. */
class MatchViewModelTest {
    private class Recording : EngineBridge {
        val calls = mutableListOf<Pair<String, List<Any?>>>()
        /** Runs inside a call, as the real bridge does when it finds the worker dead and restarts it (on the calling thread). */
        var during: ((String) -> Unit)? = null
        override fun call(fn: String, args: List<Any?>): String {
            calls += fn to args
            during?.invoke(fn)
            return when (fn) {
                "load_index" -> """{"count":1}"""; "progress" -> ""; "search" -> "[]"
                "target_curves" -> """[{"id":7,"label":"Harman IE 2019","name":"Harman IE 2019"},{"id":9,"label":"Diffuse field","name":"Diffuse field"}]"""
                "browse" -> """{"total":2,"matched":2,"rows":[{"label":"A","model":"A","id":3,"variant":0},{"label":"B","model":"B","id":4,"variant":1}]}"""
                else -> syntheticStateJson()
            }
        }
        fun names() = calls.map { it.first }
    }

    private fun model(bridge: Recording, scope: CoroutineScope) = testModel(Engine(bridge), scope).also { it.start() }

    @Test fun stackingAndStackAllGoThroughTheEngine() {
        val bridge = Recording(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val m = model(bridge, scope)
        val hit = app.squigmatch.shared.SearchHit(id = 5, label = "X")
        m.pick(Side.Source, hit)
        m.toggleStackMode(Side.Source)
        m.pick(Side.Source, app.squigmatch.shared.SearchHit(id = 6, label = "Y"))
        assertTrue(bridge.names().contains("stack_add"))
        assertTrue(Side.Source !in m.stackArmed, "the Stack button turns off after one pick")
        m.stackAll(Side.Source)
        assertTrue(bridge.names().contains("stack_all"))
        scope.cancel()
    }

    @Test fun theTargetCurveSegmentLoadsTheListAndTheChosenCurve() {
        val bridge = Recording(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val m = model(bridge, scope)
        m.chooseTargetMode(TargetMode.Curve)
        assertEquals(2, m.targetCurves.size)
        m.onQuery(Side.Target, "harman")
        assertEquals(listOf(7), m.curveMatches.map { it.id })
        m.pickCurve(m.curveMatches.first())
        assertTrue(bridge.calls.any { it.first == "load_curve" && it.second.last() == 7 })
        scope.cancel()
    }

    @Test fun theBrowserListsAndPicksRows() {
        val bridge = Recording(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val m = model(bridge, scope)
        m.openBrowse(Side.Target)
        assertEquals(2, m.browseResult.rows.size)
        m.pickRow(m.browseResult.rows[1], stack = false)
        assertEquals(null, m.browsing)
        assertTrue(bridge.calls.any { it.first == "load" && it.second.contains(4) })
        scope.cancel()
    }

    @Test fun anEngineRestartReloadsStacksAndCurvesInOrder() {
        val bridge = Recording(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val m = model(bridge, scope)
        m.pick(Side.Source, app.squigmatch.shared.SearchHit(id = 5, label = "X"))
        m.stackAll(Side.Source)
        m.chooseTargetMode(TargetMode.Curve)
        m.pickCurve(m.targetCurves.first())
        bridge.calls.clear()
        m.onEngineRestart()
        val order = bridge.names()
        assertTrue(order.indexOf("load_index") < order.indexOf("load"), "index first")
        assertTrue(order.indexOf("load") < order.indexOf("stack_all"), "the source's steps in order")
        assertTrue(order.contains("target_curves") && order.contains("load_curve"), "the curve target comes back")
        assertTrue(m.indexReady)
        scope.cancel()
    }

    @Test fun chartDataIsMemoisedAndFollowsTheLiveFit() {
        val bridge = Recording(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val m = model(bridge, scope)
        val a = m.chartData
        assertTrue(a != null, "curves give chart data")
        m.setSetting("n_bands", 12)   // the same curves again: the chart data is not rebuilt
        assertTrue(a === m.chartData, "the same object while the curves do not change")
        m.fitEq()
        assertEquals(false, m.fitting)
        assertTrue(m.chartData != null)
        scope.cancel()
    }

    @Test fun theLibraryPanelAndTheCurveSegmentRender() {
        val bridge = Recording(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val m = model(bridge, scope)
        m.chooseTargetMode(TargetMode.Curve)
        m.openBrowse(Side.Source)
        val headphonesModel = testModel(Engine(bridge), scope, kind = "headphone")
        val scene = androidx.compose.ui.ImageComposeScene(1440, 900, androidx.compose.ui.unit.Density(1f)) { MatchApp(m, headphonesModel, Engine(bridge), inMemoryPlatformServices(), Appearance.fromProperties()) }
        try {
            var t = 0L
            repeat(10) { scene.render(t); t += 50_000_000L }
            val png = scene.render(t).encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.bytes
            File("build/desktop-browse-test.png").apply { parentFile.mkdirs() }.writeBytes(png)
            assertTrue(png.size > 20_000)
        } finally { scene.close(); scope.cancel() }
    }

    private fun loadsOf(bridge: Recording) = bridge.calls.filter { it.first == "load" }.map { (it.second[1] as String) to (it.second[2] as Int) }

    @Test fun anEngineThatDiesDuringAStackAddsExactlyOneMeasurement() {
        val bridge = Recording(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val m = model(bridge, scope)
        m.pick(Side.Source, app.squigmatch.shared.SearchHit(id = 5, label = "X"))
        var dead = true
        bridge.calls.clear()
        bridge.during = { fn -> if (fn == "stack_add" && dead) { dead = false; bridge.during = null; m.onEngineRestart() } }
        m.stack(Side.Source, app.squigmatch.shared.SearchHit(id = 6, label = "Y"))
        assertEquals(1, bridge.names().count { it == "stack_add" }, "the restart's replay does not stack it, only the call itself")
        // and the record is right: another restart stacks it once
        bridge.calls.clear()
        m.onEngineRestart()
        assertEquals(1, bridge.names().count { it == "stack_add" })
        assertEquals(1, bridge.names().count { it == "load" })
        scope.cancel()
    }

    @Test fun anEngineThatDiesDuringASwapLeavesTheSidesSwappedExactlyOnce() {
        val bridge = Recording(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val m = model(bridge, scope)
        m.pick(Side.Source, app.squigmatch.shared.SearchHit(id = 5, label = "A"))
        m.pick(Side.Target, app.squigmatch.shared.SearchHit(id = 6, label = "B"))
        bridge.calls.clear()
        bridge.during = { fn -> if (fn == "swap") { bridge.during = null; m.onEngineRestart() } }
        m.swap()
        // the restart reloaded the sides as they were; the swap itself then ran once
        assertEquals(listOf("source" to 5, "target" to 6), loadsOf(bridge))
        assertEquals(1, bridge.names().count { it == "swap" })
        bridge.calls.clear()
        m.onEngineRestart()   // the record now says swapped
        assertEquals(listOf("source" to 6, "target" to 5), loadsOf(bridge))
        scope.cancel()
    }
}

/** A view model over in-memory services with desktop restart replay, as the desktop app builds it. */
internal fun testModel(engine: Engine, scope: CoroutineScope, io: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Unconfined, kind: String = "iem"): MatchViewModel {
    val services = inMemoryPlatformServices()
    return MatchViewModel(engine, scope, io, kind = kind, replay = ReplayPolicy.Replay, services = services, settings = services.settings.appSettings())
}
