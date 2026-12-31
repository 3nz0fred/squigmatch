package app.squigmatch.shared.compare

import app.squigmatch.shared.CurveRef
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.SidecarBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/**
 * The comparison against the real Python worker, in a temporary home with a saved "Last comparison" and its curves
 * already in the download cache (no network). Skipped when `py -3.10` is not available.
 */
class CompareSidecarTest {
    private fun repoRoot(): File? = generateSequence(File("").absoluteFile) { it.parentFile }
        .firstOrNull { File(it, "squigmatch_mobile/sidecar.py").exists() }

    private fun pythonAvailable(): Boolean = try {
        ProcessBuilder("py", "-3.10", "-c", "pass").redirectErrorStream(true).start().let { it.inputStream.readBytes(); it.waitFor() == 0 }
    } catch (e: Exception) { false }

    /** A saved target curve, its file cached as squig.cached_get_text keeps it. */
    private fun target(home: File, id: String, name: String): String {
        val url = "https://example.invalid/data/$id.txt"
        val sha = MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
        val points = (1..40).joinToString("\n") { "${it * 500} 75.0" }.let { "20 75.0\n100 75.0\n$it" }
        File(home, "measurements").apply { mkdirs() }.resolve("$sha.txt").writeText(points)
        return """{"id":"$id","kind":"target","name":"$name","label":"$name","base_url":"https://example.invalid/","url":"$url"}"""
    }

    /** A temporary home holding "Last comparison" of the two target curves "a" and "b". */
    private fun savedHome(): File {
        val home = Files.createTempDirectory("squigmatch-compare-sidecar").toFile()
        val curves = listOf(target(home, "a", "Old A"), target(home, "b", "Old B")).joinToString(",")
        File(home, "compare-sets.json").writeText(
            """{"sets":[{"id":"last","name":"$LAST_SET_NAME","created":1766500000.25,"updated":1766500001.5,"set":{"curves":[$curves]}}]}""",
        )
        return home
    }

    @Test fun noRigOrNoChannelDifferenceStillProducesAChart() {
        val empty = parseCmpRender("""{"rig_target":null,"series":[]}""")
        assertEquals(null, empty.rigTarget)
        val chart = parseCmpRender(
            """{"rig_target":"711","series":[
                {"id":"a","db":[1,2],"imbalance":{"flag":false,"lo_hz":null,"hi_hz":null}},
                {"id":"b","db":[3,4],"imbalance":{"flag":true,"worst_db":6,"lo_hz":100,"hi_hz":500}}
            ]}""",
        )
        assertEquals(listOf(1f, 2f), chart.series.first().db)
        assertEquals(null, cmpImbalanceText(chart.series.first()))
        assertEquals(true, cmpImbalanceText(chart.series.last())?.contains("100 Hz and 500 Hz"))
    }

    @Test fun tryingAgainKeepsAnAddedCurveWithTheRealEngine() {
        val root = repoRoot()
        assumeTrue(root != null && pythonAvailable(), "SKIPPED: Python 3.10 or the repo root is not available")
        val home = savedHome()
        target(home, "c", "New C")   // only for its cached file
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            SidecarBridge(home.path, workingDir = root!!).use { bridge ->
                var failLoad = true
                val engine = Engine(object : EngineBridge {
                    override fun call(fn: String, args: List<Any?>): String {
                        if (fn == "cmp_sets_load" && failLoad) throw Engine.EngineError("offline")
                        return bridge.call(fn, args)
                    }
                })
                val vm = SharedCompareViewModel(engine, scope, Dispatchers.Unconfined)
                vm.ensureStarted()
                await { vm.ui.value.unrestored }
                vm.addTargetRef("iem", CurveRef("New C", baseUrl = "https://example.invalid/", url = "https://example.invalid/data/c.txt"))
                await { vm.ui.value.state?.curves?.size == 1 }
                failLoad = false
                vm.retryRestore()
                await { vm.ui.value.state?.curves?.size == 3 }
                assertEquals(3, engine.cmpGet(COMPARE_CAP).curves.size, vm.ui.value.message)
                await { engine.cmpSetsList().single().curves == 3 }
                assertEquals(3, engine.cmpSetsList().single().curves)
            }
        } finally { scope.cancel(); home.deleteRecursively() }
    }

    @Test fun theSavedComparisonSurvivesKillingTheRealEngine() {
        val root = repoRoot()
        assumeTrue(root != null && pythonAvailable(), "SKIPPED: Python 3.10 or the repo root is not available")
        val home = savedHome()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            SidecarBridge(home.path, workingDir = root!!).use { bridge ->
                val engine = Engine(bridge)
                val vm = SharedCompareViewModel(engine, scope, Dispatchers.Unconfined)
                bridge.onRestart = { vm.onEngineRestart() }
                fun ids() = engine.cmpGet(COMPARE_CAP).curves.map { it.id }

                vm.ensureStarted()
                await { vm.ui.value.state?.curves?.size == 2 || vm.ui.value.unrestored }
                assertFalse(vm.ui.value.unrestored, vm.ui.value.message)
                assertEquals(listOf(true, true), vm.ui.value.state?.curves?.map { it.loaded }, vm.ui.value.message)
                vm.setOffset("a", 3.0)
                await { vm.ui.value.state?.curve("a")?.offsetDb == 3.0 }
                Thread.sleep(2_500)                      // past the save delay
                bridge.killWorkerForTest()
                vm.setOffset("b", 2.0)
                await { vm.ui.value.state?.curve("b")?.offsetDb == 2.0 }
                Thread.sleep(2_500)
                bridge.killWorkerForTest()
                assertEquals(listOf("a", "b"), ids())
                assertEquals(listOf(3.0, 2.0), engine.cmpGet(COMPARE_CAP).curves.map { it.offsetDb })
                vm.remove("a")
                await { vm.ui.value.state?.curves?.size == 1 }
                Thread.sleep(2_500)
                bridge.killWorkerForTest()
                assertEquals(listOf("b"), ids())
            }
        } finally { scope.cancel(); home.deleteRecursively() }
    }

    private fun await(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 60_000
        while (!done() && System.currentTimeMillis() < end) Thread.sleep(100)
    }
}
