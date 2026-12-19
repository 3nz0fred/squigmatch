package app.squigmatch.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.squigmatch.android.Engine
import app.squigmatch.android.EngineState
import app.squigmatch.android.FitProgress
import app.squigmatch.android.SearchHit
import app.squigmatch.android.chart.ChartData
import app.squigmatch.android.toChartData
import app.squigmatch.android.withPreviewEq
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Bisecting a memory problem: `-Dsquigmatch.debug.no<part>=true` (wash, chart, preview) switches that part off. Off by default. */
internal fun debugOff(part: String): Boolean = System.getProperty("squigmatch.debug.no$part") == "true"

/**
 * The Match screen's state, as a plain Kotlin holder (no Android ViewModel): Compose state read by the UI, engine calls made
 * on [io] (a hung Python call never blocks the UI thread). One IEM session ("iem"). [uiScope] launches work; results are applied
 * on it too, so tests can pass a single-threaded scope.
 */
class MatchModel(
    private val engine: Engine,
    private val uiScope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val kind: String = "iem",
) {
    var state by mutableStateOf<EngineState?>(null); private set
    var status by mutableStateOf("Starting the engine…"); private set
    var notice by mutableStateOf<String?>(null); private set
    var error by mutableStateOf<String?>(null); private set
    var indexReady by mutableStateOf(false); private set
    var fitting by mutableStateOf(false); private set
    var fit by mutableStateOf(FitProgress()); private set

    var sourceHits by mutableStateOf<List<SearchHit>>(emptyList()); private set
    var targetHits by mutableStateOf<List<SearchHit>>(emptyList()); private set
    var sourceQuery by mutableStateOf("")
    var targetQuery by mutableStateOf("")

    private val picks = java.util.concurrent.ConcurrentHashMap<String, Pair<SearchHit, Int>>()
    @Volatile private var lastSettings: JsonObject? = null
    private var searchJobs = HashMap<String, Job>()
    private var pollJob: Job? = null

    private var cachedCurves: Any? = null
    private var cachedEq: Any? = null
    private var cachedFitting = false
    private var cachedChart: ChartData? = null

    /**
     * What the chart draws: the engine's curves, with the fit's live EQ while it runs. Rebuilt only when the curves, the live EQ
     * or the fitting flag change (by identity), not on every recomposition.
     */
    val chartData: ChartData?
        get() {
            val curves = state?.curves
            val eq = if (fitting) fit.eq else null
            if (curves === cachedCurves && eq === cachedEq && fitting == cachedFitting) return cachedChart
            val base = curves?.toChartData()
            cachedChart = if (base != null && fitting) base.withPreviewEq(eq) else base
            cachedCurves = curves; cachedEq = eq; cachedFitting = fitting
            return cachedChart
        }

    /** Loads the index (first run downloads it: about a minute), then the state. */
    fun start() {
        uiScope.launch {
            val poll = launch { pollStatus() }
            try {
                withContext(io) { engine.loadIndex(kind) }
                state = withContext(io) { engine.state(kind) }
                indexReady = true
                status = "${state?.indexCount ?: 0} IEMs"
            } catch (e: Exception) {
                error = e.message ?: "Could not load the index."
                status = "Index not loaded"
            } finally { poll.cancel() }
        }
    }

    /** For a demo or a screenshot run (`-Dsquigmatch.demo=true`): picks the first hit of two searches, then fits. */
    fun demo(source: String, target: String, fits: Int = 1) {
        uiScope.launch {
            while (!indexReady && isActive) delay(200)
            for ((side, text) in listOf("source" to source, "target" to target)) {
                val hit = withContext(io) { engine.search(kind, text) }.firstOrNull() ?: continue
                pick(side, hit)
                delay(1500)
            }
            repeat(fits) { k ->
                fitEq()
                delay(300)
                while (fitting && isActive) delay(200)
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

    private suspend fun pollStatus() {
        while (uiScope.isActive) {
            val text = try { withContext(io) { engine.progress(kind) } } catch (e: Exception) { "" }
            if (text.isNotBlank()) status = text
            delay(400)
        }
    }

    fun onQuery(side: String, text: String) {
        if (side == "source") sourceQuery = text else targetQuery = text
        searchJobs[side]?.cancel()
        if (text.trim().length < 2 || !indexReady) { setHits(side, emptyList()); return }
        searchJobs[side] = uiScope.launch {
            delay(150)
            val hits = try { withContext(io) { engine.search(kind, text) } } catch (e: Exception) { emptyList() }
            setHits(side, hits)
        }
    }

    private fun setHits(side: String, hits: List<SearchHit>) { if (side == "source") sourceHits = hits else targetHits = hits }

    fun clearHits(side: String) = setHits(side, emptyList())

    fun pick(side: String, hit: SearchHit, variant: Int = 0) {
        setHits(side, emptyList())
        if (side == "source") sourceQuery = "" else targetQuery = ""
        picks[side] = hit to variant
        run("Loading ${hit.label}…") { engine.load(kind, side, hit.id, variant, false) }
    }

    fun swap() {
        picks["source"]?.let { s -> picks["target"]?.let { t -> picks["source"] = t; picks["target"] = s } }
        run("Swapping…") { engine.swap(kind) }
    }

    fun setSettings(settings: JsonObject) {
        lastSettings = merge(lastSettings, settings)
        run(null) { engine.setSettings(kind, settings) }
    }

    private fun merge(a: JsonObject?, b: JsonObject): JsonObject {
        if (a == null) return b
        val out = LinkedHashMap(a)
        for ((k, v) in b) out[k] = if (v is JsonObject && a[k] is JsonObject) merge(a[k] as JsonObject, v) else v
        return JsonObject(out)
    }

    fun setSetting(key: String, value: Boolean) = setSettings(buildJsonObject { put(key, value) })
    fun setSetting(key: String, value: Int) = setSettings(buildJsonObject { put(key, value) })
    fun setLimit(key: String, value: Double) =
        setSettings(buildJsonObject { put("limits", buildJsonObject { put(key, value) }) })
    fun setPref(key: String, value: Double) =
        setSettings(buildJsonObject { put("prefs", buildJsonObject { put(key, value) }) })

    private fun run(busy: String?, block: () -> EngineState) {
        uiScope.launch {
            if (busy != null) status = busy
            try {
                state = withContext(io) { block() }
                error = null
                status = state?.summary?.lineSequence()?.firstOrNull().orEmpty().ifBlank { "${state?.indexCount ?: 0} IEMs" }
            } catch (e: Exception) { error = e.message ?: "The engine reported an error." }
        }
    }

    /** Fits the EQ off the UI thread and polls fit_progress every 200 ms for the live preview. */
    fun fitEq() {
        if (fitting) return
        fitting = true; fit = FitProgress(running = true, total = state?.settings?.nBands ?: 0); error = null
        pollJob = uiScope.launch {
            while (isActive) {
                try { withContext(io) { engine.fitProgress(kind) }.let { if (!debugOff("preview")) fit = it } } catch (_: Exception) {}
                delay(200)
            }
        }
        uiScope.launch {
            try {
                val outcome = withContext(io) { engine.fit(kind) }
                if (outcome.ok) outcome.state?.let { state = it } else error = outcome.message.ifBlank { "Nothing could be fitted." }
                if (outcome.ok) status = state?.summary?.lineSequence()?.firstOrNull().orEmpty()
            } catch (e: Exception) { error = e.message ?: "The fit failed." }
            finally { pollJob?.cancel(); fitting = false }
        }
    }

    fun stopFit() { uiScope.launch { try { withContext(io) { engine.stop(kind) } } catch (_: Exception) {} } }

    /**
     * The worker was restarted (it had died or hung): it has lost its index, models and fit. Called by the bridge on the thread of
     * the call that found it dead, and BLOCKS: that call only goes on once this has returned. Clears what the screen showed, then
     * loads the index, both sides and the settings again (these calls go straight through the bridge).
     */
    fun onEngineRestart() {
        pollJob?.cancel()
        uiScope.launch {
            notice = "Engine restarted, reloading your IEMs\u2026"
            fitting = false; fit = FitProgress()
            sourceHits = emptyList(); targetHits = emptyList(); state = null; indexReady = false
        }
        try {
            engine.loadIndex(kind)
            picks.forEach { (side, p) -> engine.load(kind, side, p.first.id, p.second, false) }
            lastSettings?.let { engine.setSettings(kind, it) }
            val fresh = engine.state(kind)
            uiScope.launch {
                state = fresh; indexReady = true
                notice = "Engine restarted. Your IEMs and settings were reloaded; press Fit EQ again."
            }
        } catch (e: Exception) {
            uiScope.launch { notice = "Engine restarted, reload your IEMs (${e.message})" }
        }
    }
}
