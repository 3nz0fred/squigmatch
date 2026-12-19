package app.squigmatch.shared.match

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import app.squigmatch.shared.CurveEntry
import app.squigmatch.shared.CurveRef
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.FitProgress
import app.squigmatch.shared.SearchHit
import app.squigmatch.shared.browse.BrowseFilters
import app.squigmatch.shared.browse.BrowseResult
import app.squigmatch.shared.browse.BrowseRow
import app.squigmatch.shared.chart.ChartData
import app.squigmatch.shared.toChartData
import app.squigmatch.shared.withPreviewEq
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

/** The two sides of a match, as the engine names them. */
enum class Side(val key: String) {
    Source("source"), Target("target");

    val other: Side get() = if (this == Source) Target else Source
}

/** What the target side is: another IEM, or a target curve from the curve list. */
enum class TargetMode { Iem, Curve }

/**
 * One thing done to a side, kept so a restarted engine can be taken back to the same sides: what was loaded, stacked or
 * made the target curve, in order.
 */
sealed interface SideStep {
    data class Load(val id: Int, val variant: Int) : SideStep
    data class Stack(val id: Int, val variant: Int) : SideStep
    data object StackAll : SideStep
    data class Saved(val savedId: Int) : SideStep
    /** A target curve of the engine's list, until the engine says which curve it is (then [Ref]). */
    data class Curve(val id: Int) : SideStep
    data class Ref(val ref: CurveRef) : SideStep
}

/**
 * The Match screen's state (IEM or headphone session [kind]): Compose state read by the UI, engine calls made on [io]
 * (a hung Python call never blocks the UI thread). [uiScope] launches work and applies results; it is the ViewModel's
 * own scope, so it is cancelled when the ViewModel is cleared. Tests pass a single-threaded scope.
 */
class MatchViewModel(
    private val engine: Engine,
    private val uiScope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val kind: String = "iem",
) : ViewModel(uiScope) {
    var state by mutableStateOf<EngineState?>(null); private set
    var status by mutableStateOf("Starting the engine\u2026"); private set
    var notice by mutableStateOf<String?>(null); private set
    var error by mutableStateOf<String?>(null); private set
    var indexReady by mutableStateOf(false); private set
    var fitting by mutableStateOf(false); private set
    var fit by mutableStateOf(FitProgress()); private set
    /** Seconds the last fit took (null before the first one). */
    var fitSeconds by mutableStateOf<Double?>(null); private set

    private var sourceHits by mutableStateOf<List<SearchHit>>(emptyList())
    private var targetHits by mutableStateOf<List<SearchHit>>(emptyList())
    private var sourceQuery by mutableStateOf("")
    private var targetQuery by mutableStateOf("")

    fun hits(side: Side): List<SearchHit> = if (side == Side.Source) sourceHits else targetHits
    fun query(side: Side): String = if (side == Side.Source) sourceQuery else targetQuery

    /** What the target is: an IEM, or a curve. Follows what the engine says after a load; the user can switch it before picking. */
    var targetMode by mutableStateOf(TargetMode.Iem); private set
    var targetCurves by mutableStateOf<List<CurveEntry>>(emptyList()); private set
    var curvesLoading by mutableStateOf(false); private set

    /** The target curves matching what is typed in the target search box (all of them when it is empty). */
    val curveMatches: List<CurveEntry> by derivedStateOf {
        val words = targetQuery.trim().lowercase().split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) targetCurves else targetCurves.filter { c -> val text = c.label.lowercase(); words.all { it in text } }
    }

    // ---- the library browser
    /** The side the browser is picking for (null: closed). */
    var browsing by mutableStateOf<Side?>(null); private set
    var browseFilters by mutableStateOf(BrowseFilters()); private set
    var browseResult by mutableStateOf(BrowseResult()); private set
    var browseBusy by mutableStateOf(false); private set
    private var browseJob: Job? = null

    private val steps = ConcurrentHashMap<Side, List<SideStep>>()
    @Volatile private var lastSettings: JsonObject? = null
    private val searchJobs = HashMap<Side, Job>()
    private var pollJob: Job? = null

    /**
     * What the chart draws: the engine's curves, with the fit's live EQ while it runs. Memoised by construction: the
     * curves are converted to chart arrays once per engine state, and this value is only replaced when the state, the
     * live EQ or the fitting flag change (see [refreshChart]), never on a recomposition.
     */
    var chartData by mutableStateOf<ChartData?>(null); private set

    /** The curves as chart arrays, converted once per engine state (not on every fit-progress tick). */
    private var baseChart: ChartData? = null

    private var shownBase: ChartData? = null
    private var shownEq: List<Float?>? = null
    private var shownFitting = false

    private fun refreshChart() {
        val base = baseChart
        val eq = if (fitting) fit.eq else null
        // nothing to rebuild when the curves, the live EQ and the fitting flag are the ones already shown
        if (base === shownBase && eq == shownEq && fitting == shownFitting) return
        shownBase = base; shownEq = eq; shownFitting = fitting
        chartData = if (base != null && fitting) base.withPreviewEq(eq) else base
    }

    /** Loads the index (first run downloads it: about a minute), then the state. */
    fun start(force: Boolean = false) {
        uiScope.launch {
            if (force) { indexReady = false; error = null }
            val poll = launch { pollStatus() }
            try {
                withContext(io) { engine.loadIndex(kind, force) }
                val (first, chart) = withContext(io) { engine.state(kind).let { it to it.curves.toChartData() } }
                applyState(first, chart)
                indexReady = true
                status = "${state?.indexCount ?: 0} ${state?.nounPlural ?: "IEMs"}"
            } catch (e: Exception) {
                error = e.message ?: "Could not load the index."
                status = "Index not loaded"
            } finally { poll.cancel() }
        }
    }

    /** Downloads the index again (the Re-index button). */
    fun reindex() = start(force = true)

    private suspend fun pollStatus() {
        while (uiScope.isActive) {
            val text = try { withContext(io) { engine.progress(kind) } } catch (e: Exception) { "" }
            if (text.isNotBlank()) status = text
            delay(400)
        }
    }

    /** [chart] is the state's curves as chart arrays, made off the UI thread by the caller when it can. */
    private fun applyState(s: EngineState, chart: ChartData? = s.curves.toChartData()) {
        state = s
        baseChart = chart
        refreshChart()
        // a loaded target curve means the target is a curve, an IEM there means it is not
        val ref = s.settings.targetCurve
        if (ref != null) targetMode = TargetMode.Curve else if (s.side("target").loaded) targetMode = TargetMode.Iem
    }

    // ---- search

    fun onQuery(side: Side, text: String) {
        if (side == Side.Source) sourceQuery = text else targetQuery = text
        searchJobs[side]?.cancel()
        // a curve list is filtered locally: no engine search
        if (side == Side.Target && targetMode == TargetMode.Curve) return
        if (text.trim().length < 2 || !indexReady) { setHits(side, emptyList()); return }
        searchJobs[side] = uiScope.launch {
            delay(150)
            val hits = try { withContext(io) { engine.search(kind, text) } } catch (e: Exception) { emptyList() }
            setHits(side, hits)
        }
    }

    private fun setHits(side: Side, hits: List<SearchHit>) { if (side == Side.Source) sourceHits = hits else targetHits = hits }

    fun clearHits(side: Side) {
        setHits(side, emptyList())
        if (side == Side.Target && targetMode == TargetMode.Curve) targetQuery = ""
    }

    // ---- loading a side

    /** The sides whose next pick is added to the stack instead of replacing what is loaded (the Stack button). */
    var stackArmed by mutableStateOf<Set<Side>>(emptySet()); private set

    fun toggleStackMode(side: Side) { stackArmed = if (side in stackArmed) stackArmed - side else stackArmed + side }

    /** Loads [hit] on [side], or adds it to the stack when the side's Stack button is on. */
    fun pick(side: Side, hit: SearchHit, variant: Int = 0) {
        if (side in stackArmed) { stackArmed = stackArmed - side; stack(side, hit, variant) }
        else loadIndexEntry(side, hit.id, variant, hit.label)
    }

    private fun loadIndexEntry(side: Side, id: Int, variant: Int, label: String) {
        if (fitting) return
        setHits(side, emptyList()); clearQuery(side)
        if (side == Side.Target) targetMode = TargetMode.Iem
        run("Loading $label\u2026", { steps[side] = listOf(SideStep.Load(id, variant)) }) { engine.load(kind, side.key, id, variant, false) }
    }

    private fun clearQuery(side: Side) { if (side == Side.Source) sourceQuery = "" else targetQuery = "" }

    /** Another variant of what the side loaded (Default, Alt...): loads the same entry again. */
    fun setVariant(side: Side, variant: Int) {
        if (fitting) return
        val first = steps[side]?.firstOrNull() as? SideStep.Load ?: return
        run("Loading\u2026", { steps[side] = listOf(first.copy(variant = variant)) }) { engine.load(kind, side.key, first.id, variant, false) }
    }

    /** Adds an index entry to what the side already holds (the measurements are averaged). */
    fun stack(side: Side, hit: SearchHit, variant: Int = 0) = stackEntry(side, hit.id, variant, hit.label)

    private fun stackEntry(side: Side, id: Int, variant: Int, label: String) {
        if (fitting) return
        setHits(side, emptyList()); clearQuery(side)
        if (steps[side].isNullOrEmpty()) { loadIndexEntry(side, id, variant, label); return }
        run("Adding $label\u2026", { steps[side] = steps[side].orEmpty() + SideStep.Stack(id, variant) }) { engine.stackAdd(kind, side.key, id, variant) }
    }

    /** Replaces the side with every reviewer's measurement of the model it holds. */
    fun stackAll(side: Side) {
        if (fitting || steps[side].isNullOrEmpty()) return
        run("Loading every reviewer\u2026", { steps[side] = steps[side].orEmpty() + SideStep.StackAll }) { engine.stackAll(kind, side.key) }
    }

    fun swap() {
        if (fitting) return
        // the steps swap only once the engine has: a restart during the call replays them in the old order, then the swap itself runs
        run("Swapping\u2026", {
            val s = steps[Side.Source]; val t = steps[Side.Target]
            if (s != null) steps[Side.Target] = s else steps.remove(Side.Target)
            if (t != null) steps[Side.Source] = t else steps.remove(Side.Source)
        }) { engine.swap(kind) }
    }

    // ---- the target curve list

    /** Switches the target between an IEM and a target curve; the first time the curve list is fetched (it may need the network). */
    fun chooseTargetMode(mode: TargetMode) {
        if (mode == targetMode) return
        targetMode = mode
        targetQuery = ""; targetHits = emptyList()
        if (mode == TargetMode.Curve && targetCurves.isEmpty()) loadCurveList()
    }

    private fun loadCurveList() {
        curvesLoading = true
        uiScope.launch {
            try {
                targetCurves = withContext(io) { engine.targetCurves(kind) }
                error = null
            } catch (e: Exception) { error = e.message ?: "Could not load the target curves." }
            finally { curvesLoading = false }
        }
    }

    fun pickCurve(entry: CurveEntry) {
        if (fitting) return
        targetQuery = ""
        uiScope.launch {
            status = "Loading ${entry.label}\u2026"
            try {
                val (fresh, chart) = withContext(io) { engine.loadCurve(kind, entry.id).let { it to it.curves.toChartData() } }
                // from now on the curve is remembered by what it is, not by its place in the list
                steps[Side.Target] = listOf(fresh.settings.targetCurve?.let { SideStep.Ref(it) } ?: SideStep.Curve(entry.id))
                applyState(fresh, chart); error = null
                status = fresh.summary.lineSequence().firstOrNull().orEmpty().ifBlank { "${fresh.indexCount} ${fresh.nounPlural}" }
            } catch (e: Exception) { error = e.message ?: "Could not load the curve." }
        }
    }

    // ---- the library browser

    fun openBrowse(side: Side) {
        browsing = side
        browseJob?.cancel()
        runBrowse(0)
    }

    fun closeBrowse() { browsing = null; browseJob?.cancel() }

    /** Changes the filters and shows the rows again; typing waits a moment first. */
    fun updateBrowseFilters(filters: BrowseFilters) {
        val textOnly = filters.copy(text = browseFilters.text) == browseFilters
        browseFilters = filters
        runBrowse(if (textOnly) 200 else 0)
    }

    private fun runBrowse(delayMs: Long) {
        browseJob?.cancel()
        browseJob = uiScope.launch {
            if (delayMs > 0) delay(delayMs)
            browseBusy = true
            try { browseResult = withContext(io) { engine.browse(kind, browseFilters, BROWSE_LIMIT) } }
            catch (e: Exception) { error = e.message ?: "The library could not be listed." }
            finally { browseBusy = false }
        }
    }

    /** Uses a browser row for the side it was opened for: loads it, or adds it to the stack. The browser stays open when stacking. */
    fun pickRow(row: BrowseRow, stack: Boolean) {
        val side = browsing ?: return
        if (row.isSaved) {
            if (stack) return
            closeBrowse()
            if (fitting) return
            run("Loading ${row.label}\u2026", { steps[side] = listOf(SideStep.Saved(row.savedId)) }) { engine.loadSaved(kind, side.key, row.savedId) }
            return
        }
        if (row.id < 0) return
        if (stack) stackEntry(side, row.id, row.variant, row.label)
        else { closeBrowse(); loadIndexEntry(side, row.id, row.variant, row.label) }
    }

    // ---- settings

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
    fun setSetting(key: String, value: String) = setSettings(buildJsonObject { put(key, value) })
    fun setLimit(key: String, value: Double) = setSettings(buildJsonObject { put("limits", buildJsonObject { put(key, value) }) })
    fun setPref(key: String, value: Double) = setSettings(buildJsonObject { put("prefs", buildJsonObject { put(key, value) }) })

    /** Tilt, bass, treble and ear gain back to zero. */
    fun resetPrefs() = setSettings(buildJsonObject {
        put("prefs", buildJsonObject { put("tilt", 0.0); put("bass", 0.0); put("treble", 0.0); put("eargain", 0.0) })
    })

    /** Runs an engine call that returns the new state. [commit] records what it did (the side's steps) and runs only after the call succeeded, so a restart in the middle of the call replays the old steps and the call itself is not done twice. */
    private fun run(busy: String?, commit: () -> Unit = {}, block: () -> EngineState) {
        uiScope.launch {
            if (busy != null) status = busy
            try {
                val (fresh, chart) = withContext(io) { block().let { it to it.curves.toChartData() } }
                commit()
                applyState(fresh, chart)
                error = null
                status = fresh.summary.lineSequence().firstOrNull().orEmpty().ifBlank { "${fresh.indexCount} ${fresh.nounPlural}" }
            } catch (e: Exception) { error = e.message ?: "The engine reported an error." }
        }
    }

    // ---- the fit

    /** Fits the EQ off the UI thread and polls fit_progress every 200 ms for the live preview. */
    fun fitEq() {
        if (fitting) return
        fitting = true; fit = FitProgress(running = true, total = state?.settings?.nBands ?: 0); error = null
        refreshChart()
        val t0 = System.nanoTime()
        pollJob = uiScope.launch {
            while (isActive) {
                try { fit = withContext(io) { engine.fitProgress(kind) }; refreshChart() } catch (_: Exception) {}
                delay(200)
            }
        }
        uiScope.launch {
            try {
                val (outcome, chart) = withContext(io) { engine.fit(kind).let { it to it.state?.curves?.toChartData() } }
                if (outcome.ok) {
                    outcome.state?.let { applyState(it, chart) }
                    fitSeconds = (System.nanoTime() - t0) / 1e9
                    status = state?.summary?.lineSequence()?.firstOrNull().orEmpty()
                } else error = outcome.message.ifBlank { "Nothing could be fitted." }
            } catch (e: Exception) { error = e.message ?: "The fit failed." }
            finally { pollJob?.cancel(); fitting = false; refreshChart() }
        }
    }

    fun stopFit() { uiScope.launch { try { withContext(io) { engine.stop(kind) } } catch (_: Exception) {} } }

    // ---- restart recovery

    /**
     * The worker was restarted (it had died or hung): it has lost its index, models and fit. Called by the bridge on the
     * thread of the call that found it dead, and BLOCKS: that call only goes on once this has returned. Clears what the
     * screen showed, then loads the index, both sides and the settings again (these calls go straight through the bridge).
     */
    fun onEngineRestart() {
        pollJob?.cancel()
        uiScope.launch {
            notice = "Engine restarted, reloading your ${state?.nounPlural ?: "IEMs"}\u2026"
            fitting = false; fit = FitProgress()
            sourceHits = emptyList(); targetHits = emptyList(); state = null; baseChart = null; refreshChart(); indexReady = false
            closeBrowse()
        }
        try {
            engine.loadIndex(kind)
            for (side in Side.entries) for (step in steps[side].orEmpty()) replay(side, step)
            lastSettings?.let { engine.setSettings(kind, it) }
            val fresh = engine.state(kind)
            uiScope.launch {
                applyState(fresh); indexReady = true
                notice = "Engine restarted. Your ${fresh.nounPlural} and settings were reloaded; press Fit EQ again."
            }
        } catch (e: Exception) {
            uiScope.launch { notice = "Engine restarted, reload your IEMs (${e.message})" }
        }
    }

    private fun replay(side: Side, step: SideStep) {
        when (step) {
            is SideStep.Load -> engine.load(kind, side.key, step.id, step.variant, false)
            is SideStep.Stack -> engine.stackAdd(kind, side.key, step.id, step.variant)
            SideStep.StackAll -> engine.stackAll(kind, side.key)
            is SideStep.Saved -> engine.loadSaved(kind, side.key, step.savedId)
            is SideStep.Curve -> { engine.targetCurves(kind); engine.loadCurve(kind, step.id) }
            is SideStep.Ref -> engine.loadCurveRef(kind, step.ref)
        }
    }

    companion object {
        /** The most rows the browser lists at once. */
        const val BROWSE_LIMIT = 300
    }
}
