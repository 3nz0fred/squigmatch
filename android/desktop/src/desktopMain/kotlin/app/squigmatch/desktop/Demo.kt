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
