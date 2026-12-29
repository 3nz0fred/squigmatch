package app.squigmatch.shared

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

/** Runs the real Python worker (squigmatch_mobile/sidecar.py) with a temp home. Skipped when `py -3.10` is not available. */
class SidecarBridgeTest {
    private fun repoRoot(): File? = generateSequence(File("").absoluteFile) { it.parentFile }
        .firstOrNull { File(it, "squigmatch_mobile/sidecar.py").exists() }

    private fun pythonAvailable(): Boolean = try {
        ProcessBuilder("py", "-3.10", "-c", "pass").redirectErrorStream(true).start().let { it.inputStream.readBytes(); it.waitFor() == 0 }
    } catch (e: Exception) { false }

    private val homes = mutableListOf<File>()

    @AfterEach fun cleanUp() { homes.forEach { it.deleteRecursively() }; homes.clear() }

    private fun newBridge(): SidecarBridge {
        val root = repoRoot()
        assumeTrue(root != null, "SKIPPED: the repo root with squigmatch_mobile/sidecar.py was not found")
        assumeTrue(pythonAvailable(), "SKIPPED: Python 3.10 (py -3.10) is not available")
        val home = Files.createTempDirectory("squigmatch-sidecar-test").toFile().also { homes += it }
        return SidecarBridge(home.path, workingDir = root!!)
    }

    @Test fun startAndSearchThroughTheTypedEngine() {
        newBridge().use { bridge ->
            val engine = Engine(bridge)
            assertEquals(emptyList<SearchHit>(), engine.search("iem", "Blessing 2"))   // a fresh home has no index
            assertEquals("", engine.progress("iem"))
        }
    }

    @Test fun nonAsciiAndErrorsRoundTrip() {
        newBridge().use { bridge ->
            val engine = Engine(bridge)
            val name = "Thieaudio Monarch MkIV \u2014 [Bass Audio]"
            val doc = engine.eqFromText("Preamp: -2.0 dB\nFilter 1: ON PK Fc 100 Hz Gain 2.0 dB Q 1.0\n")
            assertEquals(1, doc.bands.size)
            val saved = engine.call("presets_save", name, Engine.json.encodeToString(EqDocument.serializer(), doc), "iem")
            assertTrue(saved.contains("Monarch MkIV \u2014 [Bass Audio]"), saved)
            val e = assertThrows(Engine.EngineError::class.java) { engine.search("toaster", "x") }
            assertTrue(e.message!!.contains("unknown kind"), e.message)
        }
    }

    @Test fun aDeadWorkerIsRestartedAndTheUiIsTold() {
        newBridge().use { bridge ->
            val engine = Engine(bridge)
            var told = 0
            bridge.onRestart = { told = it }
            engine.progress("iem")
            assertEquals(1, bridge.generation)
            bridge.killWorkerForTest()
            assertEquals("", engine.progress("iem"))
            assertEquals(2, bridge.generation)
            assertEquals(2, told)
        }
    }

    @Test fun noneComesBackAsNullText() {
        newBridge().use { bridge -> assertEquals("null", Engine(bridge).call("stop", "iem")) }
    }

    @Test fun timeoutsArePerFunction() {
        val b = SidecarBridge("unused", workingDir = File("."))
        assertEquals(15_000L, b.timeoutFor("progress"))
        assertEquals(15_000L, b.timeoutFor("online_progress"))
        assertEquals(1_800_000L, b.timeoutFor("fit"))
        assertEquals(1_800_000L, b.timeoutFor("presets_save"))
        assertEquals(1_800_000L, b.timeoutFor("ab_desk_load_file"))   // decoding a long song takes a while
        assertEquals(120_000L, b.timeoutFor("something_else"))
    }
}
