package app.squigmatch.shared

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.ArrayDeque
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

/**
 * The desktop engine: the Python engine in a worker process (`python -m squigmatch_mobile.sidecar --home <home>`),
 * one JSON line per request on stdin and per reply on stdout (UTF-8; see squigmatch_mobile/sidecar.py).
 *
 * - Calls block the calling thread (call from a background dispatcher) and may overlap, so progress polling works beside a
 *   long fit; replies are matched to calls by id.
 * - Timeouts are per function ([timeoutFor]): long calls (loads, fits, downloads) 30 minutes, polls and cheap calls 15 s,
 *   anything else [defaultTimeoutMs]. On a timeout the worker is pinged (`progress`, 5 s); if it answers, only that call fails
 *   ("<fn> took too long"); if not, the worker is killed and the next call starts a fresh one.
 * - If the worker dies, calls in flight fail with [Engine.EngineError] (with the worker's last stderr lines); the next call
 *   starts a new worker and replays `start(home)` (its own 60 s timeout, no lock held while waiting). [generation] goes up on
 *   every (re)start and [onRestart] is called after a restart (not the first start), so the UI can reload its state (the new
 *   worker has lost its loaded models and fits). Recovery is ordered: [onRestart] runs on the thread of the call that found the
 *   worker dead, and returns before that call (or any other waiting call) reaches the new worker. Calls made by [onRestart]
 *   itself go straight through.
 * - [home] is the engine's data folder: use a temp folder in tests, never the user's real one.
 * - [workingDir] must be the repo root (it holds `squigmatch_mobile/bridge.py`); null looks for it upward from `user.dir`.
 */
class SidecarBridge(
    private val home: String,
    private val python: List<String> = listOf("py", "-3.10"),
    private val workingDir: File? = null,
    private val defaultTimeoutMs: Long = 120_000,
    private val timeoutsMs: Map<String, Long> = DEFAULT_TIMEOUTS,
    /** The replayed `start(home)` of every (re)start. */
    private val startTimeoutMs: Long = START_TIMEOUT_MS,
    /** How long a worker has to answer the ping that tells a hung worker from a slow call. */
    private val pingTimeoutMs: Long = PING_TIMEOUT_MS,
    /** The Python module run as the worker (tests use a fake one). */
    private val module: String = "squigmatch_mobile.sidecar",
) : EngineBridge, AutoCloseable {

    private class Worker(val process: Process) {
        val out: OutputStream = process.outputStream
        val pending = ConcurrentHashMap<Long, CompletableFuture<JsonObject>>()
        private val tail = ArrayDeque<String>()
        @Volatile var dead = false
        /** Done once `start(home)` was replayed and [onRestart] returned; calls from other threads wait for it. */
        val ready = CompletableFuture<Unit>()
        @Volatile var starter: Thread? = null
        fun addStderr(line: String) { synchronized(tail) { if (tail.size >= STDERR_LINES) tail.removeFirst(); tail.addLast(line) } }
        fun stderrTail(): String = synchronized(tail) { tail.joinToString("\n") }
    }

    private val lifecycle = Any()
    private val writeLock = Any()
    private val ids = AtomicLong()
    @Volatile private var worker: Worker? = null
    private val recovering = ThreadLocal<Boolean>()
    /** For tests: the process of the most recent worker. */
    @Volatile internal var lastProcess: Process? = null
    private var resolvedPython: List<String>? = null

    /** Goes up by one on every (re)start of the worker. 0 before the first call. */
    @Volatile var generation: Int = 0
        private set

    /**
     * Called (with the new [generation]) after the worker was restarted and `start(home)` replayed; not for the first start.
     * It blocks: it runs on the thread of the call that found the worker dead, and that call (and every other waiting one)
     * only goes on once it has returned. Engine calls made from inside it are fine (they do not wait).
     */
    @Volatile var onRestart: ((Int) -> Unit)? = null

    override fun call(fn: String, args: List<Any?>): String = request(ensureWorker(), fn, args, timeoutFor(fn))

    /** The timeout of [fn]: the exact name in [timeoutsMs], else the longest matching prefix entry (ending in `*`), else the default. */
    fun timeoutFor(fn: String): Long = timeoutsMs[fn]
        ?: timeoutsMs.entries.filter { it.key.endsWith("*") && fn.startsWith(it.key.dropLast(1)) }.maxByOrNull { it.key.length }?.value
        ?: defaultTimeoutMs

    /** Stops the worker (it starts again on the next call). Gives stdin EOF a brief moment for Bluetooth/audio cleanup. */
    override fun close() {
        val w = worker
        worker = null
        live.remove(this)
        if (w != null) {
            runCatching { synchronized(writeLock) { w.out.close() } }
            runCatching { w.process.waitFor(300, TimeUnit.MILLISECONDS) }
            kill(w, "The engine was closed.")
        }
    }

    /** For tests: kills the worker process as if it had crashed. */
    internal fun killWorkerForTest() {
        worker?.process?.destroyForcibly()?.waitFor()
    }

    private fun ensureWorker(): Worker {
        val mine: Worker
        val restart: Boolean
        val gen: Int
        val waitFor: Worker?
        synchronized(lifecycle) {   // short: spawning only, never waiting for a reply
            val cur = worker
            if (cur != null && !cur.dead && cur.process.isAlive) {
                if (cur.starter === Thread.currentThread()) return cur
                waitFor = cur
                mine = cur; restart = false; gen = generation
            } else {
                waitFor = null
                if (recovering.get() == true) throw Engine.EngineError("The engine stopped again while it was being restored.")
                cur?.let { kill(it, "The engine stopped.") }
                mine = spawn()
                mine.starter = Thread.currentThread()
                worker = mine
                restart = generation > 0
                generation += 1
                gen = generation
            }
        }
        // Wait OUTSIDE synchronized(lifecycle) so onRestart() calls on the starter thread never deadlock.
        if (waitFor != null) return waitReady(waitFor)
        live.add(this)
        try {
            try {
                request(mine, "start", listOf(home), startTimeoutMs)   // replayed on every (re)start (home never changes); waits until the engine is up
            } catch (e: Engine.EngineError) {
                val msg = listOfNotNull(e.message, mine.stderrTail().takeIf { it.isNotBlank() }).joinToString("\n")
                kill(mine, msg)
                if (worker === mine) worker = null
                throw Engine.EngineError(msg)
            }
            if (restart) {
                recovering.set(true)
                try { runCatching { onRestart?.invoke(gen) } } finally { recovering.remove() }
            }
            mine.ready.complete(Unit)
            return mine
        } catch (t: Throwable) {
            mine.ready.completeExceptionally(t)
            throw t
        }
    }

    private fun waitReady(w: Worker): Worker {
        try {
            w.ready.get()
        } catch (e: ExecutionException) {
            throw (e.cause as? Engine.EngineError) ?: Engine.EngineError(e.cause?.message ?: "The engine failed to start.")
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw Engine.EngineError("Cancelled.")
        }
        return w
    }

    private fun repoRoot(): File {
        workingDir?.let { return it }
        val start = File(System.getProperty("user.dir") ?: ".").absoluteFile
        return generateSequence(start) { it.parentFile }.firstOrNull { File(it, "squigmatch_mobile/bridge.py").exists() }
            ?: throw Engine.EngineError("Could not find the SquigMatch folder (squigmatch_mobile/bridge.py) above ${start.path}.")
    }

    /** The real interpreter (`py` is a launcher, and killing it would leave python.exe running); falls back to [python]. */
    private fun interpreter(dir: File): List<String> = resolvedPython ?: run {
        val real = try {
            val p = ProcessBuilder(python + listOf("-c", "import sys;print(sys.executable)")).directory(dir).redirectErrorStream(true).start()
            val finished = p.waitFor(30, TimeUnit.SECONDS)
            val text = p.inputStream.readBytes().toString(Charsets.UTF_8)
            if (!finished) { p.destroyForcibly(); null } else text.lines().map { it.trim() }.lastOrNull { it.isNotEmpty() }?.takeIf { File(it).isFile }
        } catch (e: Exception) { null }
        (if (real != null) listOf(real) else python).also { resolvedPython = it }
    }

    private fun spawn(): Worker {
        val bundled = findBundledSidecar()
        val pb = if (bundled != null) {
            ProcessBuilder(bundled.absolutePath, "--home", home).directory(bundled.parentFile)
        } else {
            val dir = repoRoot()
            ProcessBuilder(interpreter(dir) + listOf("-m", module, "--home", home)).directory(dir)
        }
        pb.environment()["PYTHONIOENCODING"] = "utf-8"
        pb.environment()["PYTHONUTF8"] = "1"
        pb.environment()["PYTHONUNBUFFERED"] = "1"
        val process = try {
            pb.start()
        } catch (e: IOException) {
            val what = bundled?.path ?: python.joinToString(" ")
            throw Engine.EngineError("Could not start the engine ($what): ${e.message}")
        }
        val w = Worker(process)
        lastProcess = process
        val err = Thread({
            try { process.errorStream.bufferedReader(Charsets.UTF_8).forEachLine { w.addStderr(it); System.err.println("[engine] $it") } } catch (_: IOException) {}
        }, "sidecar-stderr").apply { isDaemon = true; start() }
        Thread({ readReplies(w, err) }, "sidecar-stdout").apply { isDaemon = true }.start()
        return w
    }

    private fun stoppedMessage(w: Worker): String {
        val tail = w.stderrTail()
        return "The engine stopped unexpectedly." + if (tail.isBlank()) "" else "\n$tail"
    }

    private fun readReplies(w: Worker, err: Thread) {
        try {
            w.process.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                val reply = try { EngineJson.json.parseToJsonElement(line).jsonObject } catch (e: Exception) { return@forEachLine }
                val id = reply["id"]?.jsonPrimitive?.longOrNull ?: return@forEachLine
                w.pending.remove(id)?.complete(reply)
            }
        } catch (_: IOException) {
        } finally {
            w.dead = true
            err.join(500)   // let the last stderr lines arrive
            val failure = Engine.EngineError(stoppedMessage(w))
            w.pending.values.forEach { it.completeExceptionally(failure) }
            w.pending.clear()
        }
    }

    private fun request(w: Worker, fn: String, args: List<Any?>, timeout: Long, isPing: Boolean = false): String {
        val id = ids.incrementAndGet()
        val future = CompletableFuture<JsonObject>()
        w.pending[id] = future
        if (w.dead) {   // the worker died between ensureWorker and here: the reader has already drained pending
            w.pending.remove(id)
            throw Engine.EngineError(stoppedMessage(w))
        }
        val line = buildJsonObject {
            put("id", id)
            put("fn", fn)
            put("args", JsonArray(args.map(::toJson)))
        }.toString() + "\n"
        try {
            synchronized(writeLock) { w.out.write(line.toByteArray(Charsets.UTF_8)); w.out.flush() }
        } catch (e: IOException) {
            w.pending.remove(id)
            w.dead = true
            throw Engine.EngineError(stoppedMessage(w))
        }
        val reply = try {
            future.get(timeout, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            w.pending.remove(id)
            if (isPing || !responsive(w)) { kill(w, "The engine took too long."); if (worker === w) worker = null }
            throw Engine.EngineError("$fn took too long.")
        } catch (e: ExecutionException) {
            throw (e.cause as? Engine.EngineError) ?: Engine.EngineError(e.cause?.message ?: "The engine failed.")
        } catch (e: InterruptedException) {
            w.pending.remove(id)
            Thread.currentThread().interrupt()
            throw Engine.EngineError("Cancelled.")
        }
        if (reply["ok"]?.jsonPrimitive?.booleanOrNull == true) return reply["result"]?.jsonPrimitive?.contentOrNull ?: "null"
        throw Engine.EngineError(reply["error"]?.jsonPrimitive?.contentOrNull ?: "Something went wrong.")
    }

    /** Does the worker still answer a cheap call? (A slow download is not a hung worker.) */
    private fun responsive(w: Worker): Boolean = !w.dead && try { request(w, "progress", listOf("iem"), pingTimeoutMs, isPing = true); true } catch (e: Engine.EngineError) { false }

    private fun kill(w: Worker, why: String) {
        w.dead = true
        w.process.destroyForcibly()
        val failure = Engine.EngineError(why)
        w.pending.values.forEach { it.completeExceptionally(failure) }
        w.pending.clear()
    }

    private fun toJson(v: Any?): JsonElement = when (v) {
        null -> JsonNull
        is JsonElement -> v
        is Boolean -> JsonPrimitive(v)
        is Number -> JsonPrimitive(v)
        is String -> JsonPrimitive(v)
        else -> throw IllegalArgumentException("The engine cannot take a ${v::class.simpleName} on the desktop.")
    }

    companion object {
        private const val STDERR_LINES = 50
        private const val PING_TIMEOUT_MS = 5_000L
        private const val START_TIMEOUT_MS = 60_000L

        /** One shutdown hook for every bridge with a live worker (no hook per bridge, nothing to remove). */
        private val live = java.util.concurrent.ConcurrentHashMap.newKeySet<SidecarBridge>()

        /**
         * Resolves a packaged Python sidecar binary (zero system Python required) from:
         * 1. `-Dsquigmatch.sidecar=<exe-path>`
         * 2. `<compose.application.resources.dir>/sidecar/squigmatch-sidecar[.exe]`
         * Returns null in dev/test runs where the repo checkout is launched via Python.
         */
        fun findBundledSidecar(
            overrideProp: String? = System.getProperty("squigmatch.sidecar"),
            resourcesDir: String? = System.getProperty("compose.application.resources.dir"),
            isWindows: Boolean = System.getProperty("os.name")?.lowercase()?.contains("win") == true,
        ): File? {
            if (!overrideProp.isNullOrBlank()) {
                val f = File(overrideProp)
                if (f.isFile) return f
            }
            if (!resourcesDir.isNullOrBlank()) {
                val exeName = if (isWindows) "squigmatch-sidecar.exe" else "squigmatch-sidecar"
                val candidate = File(File(resourcesDir, "sidecar"), exeName)
                if (candidate.isFile) return candidate
            }
            return null
        }
        init {
            runCatching { Runtime.getRuntime().addShutdownHook(Thread({ live.toList().forEach { runCatching { it.close() } } }, "sidecar-shutdown")) }
        }
        private const val LONG_MS = 30 * 60_000L
        private const val SHORT_MS = 15_000L

        /** Per-function timeouts (ms); a key ending in `*` is a prefix; exact names win. Anything else gets the default (120 s). */
        val DEFAULT_TIMEOUTS: Map<String, Long> = buildMap {
            for (f in listOf("load_index", "load", "load_saved", "load_local", "stack_all", "stack_add", "target_curves", "load_curve",
                "load_curve_ref", "fit", "browse", "rig_converter_import", "eq_from_fit", "export", "hw_catalogue_refresh",
                "cmp_add", "cmp_add_target", "cmp_add_local", "cmp_import_share", "cmp_sets_load", "cmp_ref_add_target", "cmp_to_match",
                "find_similar", "presets_*", "online_*")) put(f, LONG_MS)
            for (f in listOf("progress", "online_progress", "fit_progress", "find_similar_progress", "find_similar_stop",
                "state", "cmp_get", "set_settings", "stop", "set_connected_device",
                "swap", "toggle_list", "target_curve_list", "shape_bands",
                "hw_desk_presence", "hw_known", "hw_names", "hw_rename", "hw_dac_labels", "hw_catalogue_status", "hw_report", "hw_audio",
                "eq_history_list", "eq_history_clear",
                "apo_desk_status", "apo_desk_push", "ab_desk_state", "ab_desk_start", "ab_desk_set", "ab_desk_stop", "ab_desk_load_file")) put(f, SHORT_MS)
            put("hw_desk_list", 30_000L)
        }
    }
}
