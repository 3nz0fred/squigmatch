package app.squigmatch.desktop

import app.squigmatch.shared.Engine
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.Side
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * For a demo or a screenshot run (`-Dsquigmatch.demo=true`): picks the first hit of two searches, then fits [fits] times,
 * logging this process's memory after each fit (`-Dsquigmatch.fits=20` is the memory run).
 */
fun runDemo(scope: CoroutineScope, engine: Engine, model: MatchViewModel, source: String, target: String, fits: Int = 1) {
    scope.launch {
        while (!model.indexReady && isActive) delay(200)
        for ((side, text) in listOf(Side.Source to source, Side.Target to target)) {
            val hit = withContext(Dispatchers.IO) { engine.search(model.kind, text) }.firstOrNull() ?: continue
            model.pick(side, hit)
            delay(1500)
        }
        repeat(fits) { k ->
            model.fitEq()
            delay(300)
            while (model.fitting && isActive) delay(200)
            System.gc()                                   // memory runs: a forced GC between fits
            System.err.println("[demo] fit ${k + 1} of $fits done, RSS ${residentMb()}")
        }
    }
}

/** This process's working set and private bytes in MB (memory runs only). */
private fun residentMb(): String = try {
    val pid = ProcessHandle.current().pid()
    val cmd = "\$p = Get-Process -Id $pid; '{0} / {1}' -f [int](\$p.WorkingSet64 / 1MB), [int](\$p.PrivateMemorySize64 / 1MB)"
    ProcessBuilder("powershell", "-NoProfile", "-Command", cmd).redirectErrorStream(true).start().inputStream.bufferedReader().readText().trim() + " (working set / private)"
} catch (e: Exception) { "?" }

// Called only by the guarded package test. Exercise the live chart without the demo's forced GC.
internal suspend fun exerciseChart(engine: Engine, model: MatchViewModel, cycles: Int, mark: (String) -> Unit) {
    require(cycles in 1..100 && model.kind == "iem")
    suspend fun awaitState(done: () -> Boolean) {
        kotlinx.coroutines.withTimeout(30_000) {
            while (!done()) {
                check(model.error == null) { model.error.orEmpty() }
                delay(25)
            }
            check(model.error == null) { model.error.orEmpty() }
        }
    }
    for ((side, id) in listOf(Side.Source to 743, Side.Target to 786)) {
        val hit = withContext(Dispatchers.IO) { engine.search(model.kind, "Test $id") }.first { it.id == id }
        model.pick(side, hit)
        awaitState { model.state?.side(side.key)?.loaded == true }
    }
    model.setBands(10)
    model.setShelves(false)
    awaitState { model.canFit && model.state?.settings?.let { it.nBands == 10 && !it.useShelves } == true }
    repeat(cycles) { cycle ->
        mark("start$cycle")
        model.fitEq()
        awaitState { !model.fitting }
        check(model.state?.curves?.filters?.size == 10)
        mark("fitted$cycle")
        for (gain in listOf("1.5", "-1.5", "0.5")) {
            val revision = checkNotNull(model.state).curves.fitRevision
            model.editFit(0, "gain", gain, revision)
            awaitState { model.state?.curves?.fitRevision != revision }
            check(model.state?.curves?.filters?.first()?.gain == gain.toDouble())
            delay(200)
        }
        mark("edited$cycle")
        delay(1500)
    }
    mark("idle")
    delay(45_000)
    mark("settled")
}
