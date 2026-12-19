package app.squigmatch.android

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

/** Restart ordering and the hung-worker path, against a tiny fake worker (a Python script that logs the calls it gets). */
class SidecarRecoveryTest {
    private val dirs = mutableListOf<File>()
    @AfterEach fun cleanUp() { dirs.forEach { it.deleteRecursively() }; dirs.clear() }

    private val fake = """
import sys, json, os
home = sys.argv[sys.argv.index('--home') + 1]
log = open(os.path.join(home, 'calls.log'), 'a', buffering=1)
for line in sys.stdin:
    req = json.loads(line)
    log.write(req['fn'] + '\n')
    if os.path.exists(os.path.join(home, 'hang')):
        continue
    sys.stdout.write(json.dumps({'id': req['id'], 'ok': True, 'result': 'null'}) + '\n')
    sys.stdout.flush()
"""

    private fun python(): Boolean = try {
        ProcessBuilder("py", "-3.10", "-c", "pass").redirectErrorStream(true).start().let { it.inputStream.readBytes(); it.waitFor() == 0 }
    } catch (e: Exception) { false }

    private fun setup(): Pair<File, SidecarBridge> {
        assumeTrue(python(), "SKIPPED: Python 3.10 (py -3.10) is not available")
        val dir = Files.createTempDirectory("squigmatch-fake-sidecar").toFile().also { dirs += it }
        File(dir, "fake_sidecar.py").writeText(fake)
        val bridge = SidecarBridge(dir.path, workingDir = dir, startTimeoutMs = 600, pingTimeoutMs = 400, module = "fake_sidecar")
        return dir to bridge
    }

    private fun calls(dir: File) = File(dir, "calls.log").readLines()

    @Test fun onRestartFinishesBeforeTheTriggeringCallReachesTheNewWorker() {
        val (dir, bridge) = setup()
        bridge.use {
            val engine = Engine(it)
            var doneAfterReload = false
            it.onRestart = { _ ->
                Thread.sleep(300)             // a slow reload
                engine.call("reload")         // a call made from inside onRestart goes straight through
                doneAfterReload = true
            }
            engine.call("first")
            it.killWorkerForTest()
            engine.call("triggering")
            assertTrue(doneAfterReload)
            // log of both workers: start, first, [killed], start, reload, triggering
            assertEquals(listOf("start", "first", "start", "reload", "triggering"), calls(dir))
        }
    }

    @Test fun aWorkerThatNeverAnswersIsKilledAfterTheStartTimesOutAndThePingFails() {
        val (dir, bridge) = setup()
        File(dir, "hang").writeText("1")
        bridge.use {
            val t0 = System.nanoTime()
            val e = assertThrows(Engine.EngineError::class.java) { it.call("state", listOf("iem")) }
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue(ms < 10_000, "took $ms ms")
            assertTrue(e.message!!.contains("took too long"), e.message)
            val p = it.lastProcess!!
            assertTrue(p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS), "the hung worker must be killed")
            assertFalse(p.isAlive)
        }
    }

    @Test fun closeDoesNotWaitForARecoveringCall() {
        val (dir, bridge) = setup()
        File(dir, "hang").writeText("1")
        val t = Thread { runCatching { bridge.call("state", listOf("iem")) } }.apply { start() }
        Thread.sleep(150)    // the start replay is waiting for a reply
        val t0 = System.nanoTime()
        bridge.close()
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 1000)
        t.join(10_000)
        assertFalse(t.isAlive)
    }
}
