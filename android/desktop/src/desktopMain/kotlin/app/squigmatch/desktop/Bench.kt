package app.squigmatch.desktop

import app.squigmatch.shared.Engine
import app.squigmatch.shared.SearchHit
import app.squigmatch.shared.SidecarBridge
import java.io.File
import java.lang.management.ManagementFactory

/**
 * Timings through the real SidecarBridge and Engine (needs `py -3.10` and the network for a first index download).
 * Args: [state.json out] [home]. Prints one `bench: ...` line per measurement. Fits Blessing 2 [Adri-N 711] -> Thieaudio Monarch MkIV, 10 bands.
 */
object BenchMain {
    private fun ms(block: () -> Unit): Long { val t = System.nanoTime(); block(); return (System.nanoTime() - t) / 1_000_000 }

    private fun powershell(script: String): String {
        val p = ProcessBuilder("powershell", "-NoProfile", "-Command", script).redirectErrorStream(true).start()
        val out = p.inputStream.readBytes().toString(Charsets.UTF_8); p.waitFor(); return out.trim()
    }

    private fun pick(hits: List<SearchHit>, model: String, reviewer: String) =
        hits.firstOrNull { it.model.contains(model, true) && it.reviewer.equals(reviewer, true) && it.rig.contains("711") }
            ?: hits.firstOrNull { it.model.contains(model, true) && it.reviewer.equals(reviewer, true) }
            ?: hits.firstOrNull { it.model.contains(model, true) } ?: error("no hit for $model: ${hits.map { it.label }}")

    @JvmStatic fun main(args: Array<String>) {
        val stateOut = args.getOrNull(0)?.let { File(it) }
        val home = args.getOrNull(1) ?: dataFolder().dir.path
        val jvmStart = ManagementFactory.getRuntimeMXBean().startTime
        println("bench: home=$home")
        SidecarBridge(home).use { bridge ->
            val engine = Engine(bridge)
            println("bench: engine start (spawn python + start) ${ms { engine.progress("iem") }} ms")
            var count = 0
            println("bench: load_index ${ms { count = engine.loadIndex("iem")["count"].toString().toInt() }} ms ($count entries)")
            val blessing = pick(engine.search("iem", "Blessing 2"), "Blessing 2", "Adri-N")
            val monarch = pick(engine.search("iem", "Monarch MkIV"), "Monarch MkIV", "Bass Audio")
            println("bench: source ${blessing.label} | target ${monarch.label}")
            println("bench: load source ${ms { engine.load("iem", "source", blessing.id, 0, false) }} ms")
            println("bench: load target ${ms { engine.load("iem", "target", monarch.id, 0, false) }} ms")
            engine.setSettings("iem", Engine.settings { put("n_bands", kotlinx.serialization.json.JsonPrimitive(10)) })
            var ok = false
            println("bench: fit (10 bands) ${ms { ok = engine.fit("iem").ok }} ms ok=$ok")
            val state = engine.call("state", "iem")
            stateOut?.let { it.parentFile?.mkdirs(); it.writeText(state, Charsets.UTF_8); println("bench: state saved to ${it.path}") }
            val pid = ProcessHandle.current().pid()
            println("bench: JVM (this harness, no UI) RSS " + powershell("[math]::Round((Get-Process -Id $pid).WorkingSet64/1MB,1)") + " MB")
            println("bench: Python RSS (MB) " + powershell("Get-CimInstance Win32_Process | Where-Object { \$_.Name -like 'python*' -and \$_.CommandLine -like '*squigmatch_mobile.sidecar*' } | ForEach-Object { \$_.Name + ' pid ' + \$_.ProcessId + ' parent ' + \$_.ParentProcessId + ' ' + [math]::Round(\$_.WorkingSetSize/1MB,1) + ' MB' }"))
        }
        // warm index: a new worker on the same home reads the cached index
        SidecarBridge(args.getOrNull(1) ?: dataFolder().dir.path).use { bridge ->
            val engine = Engine(bridge)
            engine.progress("iem")
            println("bench: load_index warm (cached) ${ms { engine.loadIndex("iem") }} ms")
        }
        println("bench: jvm uptime at end ${System.currentTimeMillis() - jvmStart} ms")
    }
}
