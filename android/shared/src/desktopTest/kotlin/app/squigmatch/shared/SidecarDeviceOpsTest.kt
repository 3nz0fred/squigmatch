package app.squigmatch.shared

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Device calls are never given up on, and closing never cuts a running write off: against a fake worker. */
class SidecarDeviceOpsTest {
    private val dirs = mutableListOf<File>()
    private val bridges = mutableListOf<SidecarBridge>()

    @AfterEach fun cleanUp() {
        bridges.forEach { it.close() }
        dirs.forEach { it.deleteRecursively() }
    }

    /**
     * Like the real engine it takes input while a call runs, and at end of input exits at once unless a call it finishes
     * first is running: a write, restore or APO push, or a read that switches slots (which stops early and puts the
     * playing slot back). `args[0]` seconds of work; with a second arg a write replies (that many bytes) after input ended.
     */
    private val fake = """
import sys, json, os, time, threading
home = sys.argv[sys.argv.index('--home') + 1]
out = threading.Lock()
ending = threading.Event()
finishes = ('hw_desk_write', 'hw_desk_restore', 'apo_desk_push', 'apo_desk_remove', 'hw_desk_read_all', 'hw_desk_read_slot')
def mark(name):
    open(os.path.join(home, name), 'w').close()
def reply(i, result):
    with out:
        sys.stdout.write(json.dumps({'id': i, 'ok': True, 'result': result}) + '\n')
        sys.stdout.flush()
def device(i, fn, args):
    if fn == 'hw_desk_restore':
        os._exit(1)
    if fn in ('hw_desk_read_all', 'hw_desk_read_slot'):
        if ending.wait(args[0]):
            time.sleep(1.0)
            mark('put-back')
        reply(i, 'done')
    elif fn == 'hw_desk_write' and len(args) > 1:
        ending.wait()
        time.sleep(0.6)
        reply(i, 'x' * args[1])
        mark('finished')
    else:
        time.sleep(args[0])
        reply(i, 'done')
running = []
while True:
    line = sys.stdin.readline()
    if not line:
        break
    req = json.loads(line)
    fn, args = req['fn'], req['args']
    mark('got-' + fn)
    if fn == 'deaf':
        time.sleep(60)
    if fn.startswith('hw_desk') or fn.startswith('apo_desk_'):
        t = threading.Thread(target=device, args=(req['id'], fn, args), daemon=True)
        t.start()
        if fn in finishes:
            running.append(t)
    else:
        if args and isinstance(args[0], (int, float)):
            time.sleep(args[0])
        reply(req['id'], 'null')
ending.set()
for t in running:
    t.join(30)
os._exit(0)
"""

    private fun python(): Boolean = try {
        ProcessBuilder("py", "-3.10", "-c", "pass").redirectErrorStream(true).start().let { it.inputStream.readBytes(); it.waitFor() == 0 }
    } catch (e: Exception) { false }

    private fun setup(pingMs: Long = 300, writeGraceMs: Long = 35_000): Pair<File, SidecarBridge> {
        assumeTrue(python(), "SKIPPED: Python 3.10 (py -3.10) is not available")
        val dir = Files.createTempDirectory("squigmatch-fake-sidecar").toFile().also { dirs += it }
        File(dir, "fake_device.py").writeText(fake)
        val bridge = SidecarBridge(
            dir.path, workingDir = dir, module = "fake_device", pingTimeoutMs = pingMs, defaultTimeoutMs = 200,
            timeoutsMs = mapOf("apo_desk_push" to 10_000L, "apo_desk_remove" to 10_000L), writeGraceMs = writeGraceMs,
        ).also { bridges += it }
        bridge.call("warm", emptyList())
        return dir to bridge
    }

    private fun inBackground(bridge: SidecarBridge, dir: File, fn: String, vararg args: Any?): CompletableFuture<String> {
        val f = CompletableFuture.supplyAsync { bridge.call(fn, args.asList()) }
        val got = File(dir, "got-$fn")
        val end = System.currentTimeMillis() + 5000
        while (!got.exists()) { assertTrue(System.currentTimeMillis() < end); Thread.sleep(10) }
        return f
    }

    @Test fun aDeviceCallIsWaitedForHoweverLongItTakes() {
        val (_, bridge) = setup()
        assertEquals("done", bridge.call("hw_desk_write", listOf(1.0)))
    }

    @Test fun theWorkerIsNotKilledWhileADeviceCallRuns() {
        val (dir, bridge) = setup()
        val write = inBackground(bridge, dir, "hw_desk_write", 2.0)
        assertThrows(Engine.EngineError::class.java) { bridge.call("state", listOf(1.0)) }   // times out, and so does the ping
        assertEquals("done", write.get(10, TimeUnit.SECONDS))
        assertTrue(bridge.lastProcess!!.isAlive)
    }

    @Test fun aWorkerThatDiesDuringACallIsReportedAsLost() {
        val (_, bridge) = setup()
        assertThrows(Engine.EngineLost::class.java) { bridge.call("hw_desk_restore", listOf(0)) }
    }

    @Test fun aWriteStartedWhileTheHungWorkerIsBeingPingedIsNotKilled() {
        val (dir, bridge) = setup(pingMs = 1_500)
        val slow = CompletableFuture.supplyAsync { runCatching { bridge.call("state", listOf(3.0)) } }
        Thread.sleep(700)   // timed out at 200 ms, now waiting for the ping
        val write = inBackground(bridge, dir, "hw_desk_write", 0.2)
        slow.get(10, TimeUnit.SECONDS)
        assertEquals("done", write.get(10, TimeUnit.SECONDS))
    }

    @Test fun anApoPushOutlastsTheEnginesOwnWaitAndCloseWaitsForIt() {
        val (dir, bridge) = setup()
        assertTrue(SidecarBridge(dir.path).timeoutFor("apo_desk_push") > 20_000)
        val push = inBackground(bridge, dir, "apo_desk_push", 1.5)
        bridge.close()
        assertEquals("done", push.get(5, TimeUnit.SECONDS))
    }

    @Test fun closeWaitsForWindowsPermissionLongerThanForADevice() {
        for (fn in listOf("apo_desk_push", "apo_desk_remove")) {
            val (dir, bridge) = setup(writeGraceMs = 100)
            val call = inBackground(bridge, dir, fn, 1.5)
            bridge.close()
            assertEquals("done", call.get(5, TimeUnit.SECONDS), fn)
        }
    }

    @Test fun apoWritesAreOutsideTheMinuteLimit() {
        val bridge = SidecarBridge("unused")   // no worker is started
        // Windows' own question (about 2 minutes) and then the elevated copy (2 more)
        for (fn in listOf("apo_desk_push", "apo_desk_remove")) assertTrue(bridge.timeoutFor(fn) > 5 * 60_000L, fn)
    }

    @Test fun aCallThatTimedOutHasAnUnknownResult() {
        val (_, bridge) = setup()
        assertThrows(Engine.EngineLost::class.java) { bridge.call("state", listOf(1.0)) }
    }

    @Test fun aShutDownBridgeStartsNoNewWorker() {
        val (_, bridge) = setup()
        bridge.shutDown()
        val old = bridge.lastProcess
        assertThrows(Engine.EngineError::class.java) { bridge.call("state", emptyList()) }
        assertTrue(bridge.lastProcess === old)
    }

    @Test fun closeWaitsForARunningWrite() {
        val (dir, bridge) = setup()
        val write = inBackground(bridge, dir, "hw_desk_write", 1.5)
        bridge.close()
        assertEquals("done", write.get(5, TimeUnit.SECONDS))
    }

    @Test fun closeDoesNotWaitForARead() {
        val (dir, bridge) = setup()
        inBackground(bridge, dir, "hw_desk_read", 20.0)
        val t0 = System.nanoTime()
        bridge.close()
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 5_000)
    }

    @Test fun closeKeepsReadingWhileTheWorkerFinishes() {
        val (dir, bridge) = setup()
        val write = inBackground(bridge, dir, "hw_desk_write", 0, 4_000_000)
        bridge.close()
        assertEquals(4_000_000, write.get(10, TimeUnit.SECONDS).length)
        assertTrue(File(dir, "finished").exists(), "the worker finished by itself, not killed with its reply unread")
    }

    @Test fun closeGivesAReadThatSwitchesSlotsTimeToPutThePlayingSlotBack() {
        for (fn in listOf("hw_desk_read_all", "hw_desk_read_slot")) {
            val (dir, bridge) = setup()
            val read = inBackground(bridge, dir, fn, 20.0)
            bridge.close()
            assertTrue(File(dir, "put-back").exists(), "$fn: killed before the playing slot was put back")
            assertEquals("done", read.get(5, TimeUnit.SECONDS))
        }
    }

    @Test fun shutDownIsBoundedWhenTheWorkerStopsReading() {
        val (dir, bridge) = setup(writeGraceMs = 1_000)
        inBackground(bridge, dir, "hw_desk_write", 60.0)
        inBackground(bridge, dir, "deaf")
        CompletableFuture.supplyAsync { runCatching { bridge.call("state", listOf("x".repeat(4_000_000))) } }   // fills the pipe
        Thread.sleep(500)
        val done = CompletableFuture.runAsync { bridge.shutDown() }
        try {
            done.get(8, TimeUnit.SECONDS)
        } finally {
            bridge.lastProcess!!.destroyForcibly()
        }
    }
}
