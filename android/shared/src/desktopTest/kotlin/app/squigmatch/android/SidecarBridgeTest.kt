package app.squigmatch.android

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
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

    private fun newBridge(timeoutMs: Long = 120_000): SidecarBridge {
        val root = repoRoot()
        assumeTrue(root != null, "SKIPPED: the repo root with squigmatch_mobile/sidecar.py was not found")
        assumeTrue(pythonAvailable(), "SKIPPED: Python 3.10 (py -3.10) is not available")
        val home = Files.createTempDirectory("squigmatch-sidecar-test").toString()
        return SidecarBridge(home, workingDir = root!!, timeoutMs = timeoutMs)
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

    @Test fun aDeadWorkerIsRestarted() {
        newBridge().use { bridge ->
            val engine = Engine(bridge)
            engine.progress("iem")
            // simulate a crash: ask the worker to exit through an invalid call path is not possible, so kill it
            val f = SidecarBridge::class.java.getDeclaredField("worker").apply { isAccessible = true }
            ((f.get(bridge)) as Any).let { w ->
                w.javaClass.getDeclaredField("process").apply { isAccessible = true }.get(w).let { (it as Process).destroyForcibly().waitFor() }
            }
            Thread.sleep(300)
            assertEquals("", engine.progress("iem"))
        }
    }
}
