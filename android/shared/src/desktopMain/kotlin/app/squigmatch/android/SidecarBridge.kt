package app.squigmatch.android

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
 * - A call that takes longer than [timeoutMs] throws [Engine.EngineError] and the worker is killed (a hung Python call
 *   cannot be cancelled); the next call starts a fresh worker.
 * - If the worker dies, calls in flight fail with [Engine.EngineError]; the next call starts a new worker and replays `start(home)`.
 * - [home] is the engine's data folder: use a temp folder in tests, never the user's real one.
 */
class SidecarBridge(
    private val home: String,
    private val python: List<String> = listOf("py", "-3.10"),
    private val workingDir: File = File("."),
    private val timeoutMs: Long = 120_000,
) : EngineBridge, AutoCloseable {

    private class Worker(val process: Process) {
        val out: OutputStream = process.outputStream
        val pending = ConcurrentHashMap<Long, CompletableFuture<JsonObject>>()
        @Volatile var dead = false
    }

    private val lifecycle = Any()
    private val writeLock = Any()
    private val ids = AtomicLong()
    private var worker: Worker? = null

    override fun call(fn: String, args: List<Any?>): String {
        val w = ensureWorker()
        return request(w, fn, args)
    }

    /** Stops the worker (it starts again on the next call). */
    override fun close() {
        synchronized(lifecycle) { worker?.let { kill(it, "The engine was closed.") }; worker = null }
    }

    private fun ensureWorker(): Worker = synchronized(lifecycle) {
        worker?.takeIf { !it.dead && it.process.isAlive }?.let { return it }
        worker?.let { kill(it, "The engine stopped.") }
        val w = spawn()
        worker = w
        try {
            request(w, "start", listOf(home))   // replayed on every (re)start; waits until the engine is up
        } catch (e: Engine.EngineError) {
            kill(w, e.message ?: "The engine did not start."); worker = null
            throw e
        }
        w
    }

    private fun spawn(): Worker {
        val pb = ProcessBuilder(python + listOf("-m", "squigmatch_mobile.sidecar", "--home", home))
            .directory(workingDir)
        pb.environment()["PYTHONIOENCODING"] = "utf-8"
        pb.environment()["PYTHONUTF8"] = "1"
        pb.environment()["PYTHONUNBUFFERED"] = "1"
        val process = try {
            pb.start()
        } catch (e: IOException) {
            throw Engine.EngineError("Could not start the engine (${python.joinToString(" ")}): ${e.message}")
        }
        val w = Worker(process)
        Thread({ readReplies(w) }, "sidecar-stdout").apply { isDaemon = true }.start()
        Thread({ process.errorStream.bufferedReader(Charsets.UTF_8).forEachLine { System.err.println("[engine] $it") } }, "sidecar-stderr")
            .apply { isDaemon = true }.start()
        return w
    }

    private fun readReplies(w: Worker) {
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
            val failure = Engine.EngineError("The engine stopped unexpectedly.")
            w.pending.values.forEach { it.completeExceptionally(failure) }
            w.pending.clear()
        }
    }

    private fun request(w: Worker, fn: String, args: List<Any?>): String {
        val id = ids.incrementAndGet()
        val future = CompletableFuture<JsonObject>()
        w.pending[id] = future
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
            throw Engine.EngineError("The engine stopped unexpectedly.")
        }
        val reply = try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            w.pending.remove(id)
            synchronized(lifecycle) { kill(w, "The engine took too long."); if (worker === w) worker = null }
            throw Engine.EngineError("The engine took too long to answer ($fn).")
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
}
