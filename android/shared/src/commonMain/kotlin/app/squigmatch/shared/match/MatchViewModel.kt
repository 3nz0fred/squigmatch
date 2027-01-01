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
import app.squigmatch.shared.ExportedFile
import app.squigmatch.shared.Format
import app.squigmatch.shared.FitProgress
import app.squigmatch.shared.SavedItem
import app.squigmatch.shared.SearchHit
import app.squigmatch.shared.browse.BrowseFilters
import app.squigmatch.shared.browse.BrowseResult
import app.squigmatch.shared.browse.BrowseRow
import app.squigmatch.shared.chart.ChartData
import app.squigmatch.shared.platform.OpenResult
import app.squigmatch.shared.platform.PlatformServices
import app.squigmatch.shared.platform.SaveResult
import app.squigmatch.shared.platform.ShareOutcome
import app.squigmatch.shared.settings.AppSettings
import app.squigmatch.shared.settings.Defaults
import app.squigmatch.shared.settings.Profile
import app.squigmatch.shared.settings.SettingsRepository
import app.squigmatch.shared.toChartData
import app.squigmatch.shared.withPreviewEq
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

/** The two sides of a match, as the engine names them. */
enum class Side(val key: String) {
    Source("source"), Target("target");

    val other: Side get() = if (this == Source) Target else Source
}

/**
 * One thing done to a side, kept so a restarted engine can be taken back to the same sides: what was loaded, stacked or
 * made the target curve, in order. Recorded only under [ReplayPolicy.Replay].
 */
sealed interface SideStep {
    data class Load(val id: Int, val variant: Int, val every: Boolean = false) : SideStep
    data class Stack(val id: Int, val variant: Int) : SideStep
    data object StackAll : SideStep
    data class StackRemove(val index: Int) : SideStep
    /** A picked measurement file, kept in full (it was never in the index) so it can be loaded or stacked again. */
    data class Local(val name: String, val text: String, val stack: Boolean) : SideStep
    data class Saved(val savedId: Int) : SideStep
    /** A target curve of the engine's list, until the engine says which curve it is (then [Ref]). */
    data class Curve(val id: Int) : SideStep
    data class Ref(val ref: CurveRef) : SideStep
}

/** What a side was loaded from, so Variant, Every reviewer and Compare can find it again: an index id, or a saved item. */
private sealed interface Loaded {
    data class Hit(val id: Int) : Loaded
    data class Saved(val label: String, val list: String) : Loaded
}

/**
 * The Match screen's state (IEM or headphone session [kind]), with everything Android's Match screen does: Compose state
 * read by the UI, engine calls made on [io] (a hung Python call never blocks the UI thread). [uiScope] (dedicated to this view model: clearing it cancels the scope) launches work and
 * applies results; it is the ViewModel's own scope, so it is cancelled when the ViewModel is cleared. Tests pass a
 * single-threaded scope.
 *
 * There is one view model per kind; [settings] is the one app-settings repository both share (profiles, start-up
 * defaults), over the platform's settings store. [services] carry the file picker, clipboard and share sheet for import and
 * export. [replay] says whether a restarted engine is replayed (desktop) or never touched (Android).
 *
 * Hand-offs to other screens (Compare, the Editor, Send to device) are one-shot [events]; the platform's navigation
 * collects them. A/B and the device write stay with the platforms (they only need the state this exposes).
 */
class MatchViewModel(
    private val engine: Engine,
    private val uiScope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    val kind: String = "iem",
    private val replay: ReplayPolicy,
    private val services: PlatformServices,
    private val settings: SettingsRepository,
    private val now: () -> Long = { System.currentTimeMillis() },
) : ViewModel(uiScope) {
    var state by mutableStateOf<EngineState?>(null); private set
    var status by mutableStateOf("Starting the engine\u2026"); private set
    var notice by mutableStateOf<String?>(null); private set
    var error by mutableStateOf<String?>(null); private set
    var indexReady by mutableStateOf(false); private set
    /** The index (or the first state read) failed: the Re-index button is on again so it can be tried once more. */
    var indexFailed by mutableStateOf(false); private set
    /** Re-index can be pressed: the index is ready, or its load failed. */
    val canReindex: Boolean get() = indexReady || indexFailed
    var fitting by mutableStateOf(false); private set
    /** What the fit was made from and for, kept from when it was made: a later choice on the tab does not rename it. */
    var fitName by mutableStateOf<String?>(null); private set
    var fit by mutableStateOf(FitProgress()); private set
    /** Seconds the last fit took (null before the first one). */
    var fitSeconds by mutableStateOf<Double?>(null); private set

    /** What this kind's models are called when the engine has not said yet. */
    private val kindNoun: String get() = state?.nounPlural ?: if (kind == "headphone") "headphones" else "IEMs"

    private val recording get() = replay == ReplayPolicy.Replay

    // ---- one-shot outputs
    private val handOffs = Channel<MatchEvent>(Channel.UNLIMITED)
    /**
     * Hand-offs to other screens, each delivered once. Collect in exactly ONE place (the platform's navigation): the
     * events queue up while nothing collects, so none is lost, and a second collector would take events from the first.
     */
    val events: Flow<MatchEvent> = handOffs.receiveAsFlow()

    /** The next hand-off if one is waiting, without suspending (for tests: no timeout to guess). */
    internal fun pollEvent(): MatchEvent? = handOffs.tryReceive().getOrNull()

    private val messageQueue = Channel<String>(Channel.UNLIMITED)
    /**
     * Short messages for a snackbar ("Saved profile X.", "Copied ... to the clipboard."); the status line shows them too.
     * Collect in exactly ONE place (the screen's snackbar host): messages queue up while nothing collects, so none is lost.
     */
    val messages: Flow<String> = messageQueue.receiveAsFlow()

    // ---- app settings: profiles and start-up defaults (the same store and keys Android has always used)
    /** The app's settings, with the saved profiles and start-up defaults. */
    val appSettings: StateFlow<AppSettings> get() = settings.settings
    val defaults: Defaults get() = settings.settings.value.defaults
    val profiles: List<Profile> get() = settings.settings.value.profiles

    // written at once (SharedPreferences applies in the background itself; the desktop file is a few bytes), so [profiles]
    // shows a save immediately and nothing is queued that a cleared view model could lose
    private fun updateSettings(change: (AppSettings) -> AppSettings) { settings.update(change) }

    private var sourceHits by mutableStateOf<List<SearchHit>>(emptyList())
    private var targetHits by mutableStateOf<List<SearchHit>>(emptyList())
    private var sourceQuery by mutableStateOf("")
    private var targetQuery by mutableStateOf("")

    fun hits(side: Side): List<SearchHit> = if (side == Side.Source) sourceHits else targetHits
    fun query(side: Side): String = if (side == Side.Source) sourceQuery else targetQuery

    /** Sides whose search is waiting for the engine. */
    var searching by mutableStateOf<Set<Side>>(emptySet()); private set

    /** Sides downloading or loading right now. */
    var loading by mutableStateOf<Set<Side>>(emptySet()); private set
    private val loadingCounts = HashMap<Side, Int>()

    var targetCurves by mutableStateOf<List<CurveEntry>>(emptyList()); private set
    var curvesLoading by mutableStateOf(false); private set

    // ---- the library browser
    /** The side the browser is picking for (null: closed). */
    var browsing by mutableStateOf<Side?>(null); private set
    var browseFilters by mutableStateOf(BrowseFilters()); private set
    var browseResult by mutableStateOf(BrowseResult()); private set
    var browseBusy by mutableStateOf(false); private set
    var browseOffset by mutableStateOf(0); private set
    private var browseRequest = 0L
    private var browseJob: Job? = null

    private val steps = ConcurrentHashMap<Side, List<SideStep>>()
    private val loaded = ConcurrentHashMap<Side, Loaded>()
    @Volatile private var lastSettings: JsonObject? = null
    @Volatile private var lastConnected: String? = null
    private val searchJobs = HashMap<Side, Job>()
    /** The polling of the fit now running (cancelled by a restart); each fit also keeps its own handle. */
    private var pollJob: Job? = null
    /** Counts the fits started: a fit that was overtaken (a restart, then a new fit) must not touch the newer one's state. */
    private var fitToken = 0

    // ---- what the page needs to know, derived from the engine's state

    val sourceLoaded: Boolean get() = state?.side(Side.Source.key)?.loaded == true
    /** A target curve counts as a target. */
    val targetLoaded: Boolean get() = state?.let { it.side(Side.Target.key).loaded || it.settings.targetCurve != null } == true
    /** The Fit button can run: both sides are chosen, the index is ready, nothing runs. */
    val canFit: Boolean get() = canFit(sourceLoaded, state?.side(Side.Target.key)?.loaded == true, state?.settings?.targetCurve != null, indexReady, fitting)
    /** There is an EQ from a fit: Next steps and Export are on offer. */
    val hasFit: Boolean get() = state?.curves?.filters?.isNotEmpty() == true
    /** The chart and the result are shown. */
    val hasResult: Boolean get() = chartData != null && state != null
    /** Nothing is chosen yet: the page shows its three-line guide. */
    val firstRun: Boolean get() = state != null && !sourceLoaded && !targetLoaded && loading.isEmpty() && !hasResult
    /** Next steps and Export can be used: there is a fit and none is running. */
    val canUseFit: Boolean get() = hasFit && !fitting
    /** The Next steps button's text: "Send to device" while the connected device is the selected one. */
    val sendLabel: String get() = sendLabel(state?.settings?.deviceConnected == true)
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

    /**
     * The view model is going away: the settings are written first, then everything that could still be waiting is released
     * (the connected-device waiters of a view model that never started, a call in flight), so nothing runs or calls the engine after.
     * This cancels [uiScope], so the scope must belong to this view model alone (one per kind, never shared).
     */
    override fun onCleared() {
        settings.flush()
        startupDone.cancel()
        uiScope.cancel()
    }

    // ---- start-up

    private val startupDone = CompletableDeferred<Unit>()

    @Volatile private var started = false

    /**
     * Reads the state and applies the saved start-up defaults (so the connected device's lock does not wait for a first-run
     * index download), then loads the index (first run downloads it: about a minute) and reads the state again.
     */
    fun start(force: Boolean = false) = startInternal(force, overlapIndex = false)

    /** Desktop only. During initial window construction the UI dispatcher can be busy for seconds. */
    fun startDuringWindowCreation() {
        if (!started) startInternal(force = false, overlapIndex = true)
    }

    private fun startInternal(force: Boolean, overlapIndex: Boolean) {
        started = true
        uiScope.launch {
            indexFailed = false
            if (force) { indexReady = false; error = null }
            try {
                var pendingIndex: Deferred<Result<Unit>>? = null
                if (!startupDone.isCompleted) {
                    try {
                        val first = serial {
                            fetchState { state ->
                                // Only overlap when there is no settings write to order before the index.
                                // Keep the initial state visible even if the offline index load fails.
                                if (overlapIndex && startupDefaultChanges(defaults, state.settings).isEmpty()) {
                                    pendingIndex = async(io) {
                                        runCatching { engine.loadIndex(kind, false); Unit }
                                    }
                                }
                            }
                        }
                        applyStartupDefaults(first)
                    } finally { startupDone.complete(Unit) }   // the connected device is pushed only after the defaults, so it wins
                }
                val poll = launch { pollStatus() }
                try {
                    val pending = pendingIndex
                    if (pending != null) pending.await().getOrThrow()
                    else withContext(io) { engine.loadIndex(kind, force) }
                } finally { poll.cancel() }
                serial { fetchState() }
                indexReady = true
                status = "${"%,d".format(state?.indexCount ?: 0)} ${kindNoun} ready."
                // what was typed while the index loaded is searched now
                for (side in Side.entries) if (query(side).trim().length >= 2) onQuery(side, query(side))
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                error = e.message ?: "Could not load the index."
                indexFailed = true
                status = "Index not loaded"
            }
        }
    }

    /** Starts the view model the first time and does nothing after (the app calls this whenever the page is shown, on every recomposition's effect). */
    fun ensureStarted() { if (!started) start() }

    /** Reads the engine's state and shows it (the chart arrays are made off the UI thread). Call inside [serial]. */
    private suspend fun fetchState(onRead: (EngineState) -> Unit = {}): EngineState {
        val (fresh, chart) = withContext(io) {
            val state = engine.state(kind)
            onRead(state)
            state to state.curves.toChartData()
        }
        applyState(fresh, chart)
        return fresh
    }

    /** Downloads the index again (the Re-index button). */
    fun reindex() = start(force = true)

    /** Once, when the engine has loaded: the saved defaults that differ from the engine's settings. */
    private suspend fun applyStartupDefaults(first: EngineState) {
        val changes = startupDefaultChanges(defaults, first.settings)
        if (changes.isEmpty()) return
        try {
            serial {
                val (fresh, chart) = withContext(io) { engine.setSettings(kind, changes).let { it to it.curves.toChartData() } }
                if (recording) lastSettings = merge(lastSettings, changes)
                applyState(fresh, chart)
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { /* the defaults are a convenience: the engine keeps its own settings */ }
    }

    private suspend fun pollStatus() {
        while (currentCoroutineContext().isActive) {
            val text = try { withContext(io) { engine.progress(kind) } } catch (e: CancellationException) { throw e } catch (e: Exception) { "" }
            if (text.isNotBlank()) status = text
            delay(400)
        }
    }

    /** [chart] is the state's curves as chart arrays, made off the UI thread by the caller when it can. */
    private fun applyState(s: EngineState, chart: ChartData? = s.curves.toChartData()) {
        stateGeneration++
        val filters = s.curves.filters
        if (filters.isEmpty()) fitName = null
        else if (fitName == null || filters != state?.curves?.filters) {
            fitName = listOf("source", "target").map { s.side(it).short }.filter { it.isNotBlank() }.joinToString(" to ").ifEmpty { null }
        }
        state = s
        baseChart = chart
        refreshChart()
    }

    /** Re-reads the Match state (after the rig converter was installed or removed, or the connected device changed). */
    fun refreshState() {
        uiScope.launch {
            try {
                serial { fetchState() }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { /* the next call shows the problem */ }
        }
    }

    // ---- messages

    /** Shows [text] in the status line and as a snackbar message. */
    fun say(text: String) { status = text; messageQueue.trySend(text) }

    fun errorShown() { error = null }
    fun noticeShown() { notice = null }

    // ---- search

    fun onQuery(side: Side, text: String) {
        if (side == Side.Source) sourceQuery = text else targetQuery = text
        searchJobs[side]?.cancel()
        if (text.trim().length < 2 || !indexReady) { setHits(side, emptyList()); return }
        searchJobs[side] = uiScope.launch {
            delay(150)
            searching = searching + side
            val hits = try { withContext(io) { engine.search(kind, text) } } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
            searching = searching - side
            setHits(side, hits)
        }
    }

    private fun setHits(side: Side, hits: List<SearchHit>) { if (side == Side.Source) sourceHits = hits else targetHits = hits }

    fun clearHits(side: Side) {
        setHits(side, emptyList())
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

    private fun currentEvery(side: Side): Boolean = state?.side(side.key)?.every == true

    private fun loadIndexEntry(side: Side, id: Int, variant: Int, label: String) {
        if (fitting) return
        setHits(side, emptyList()); clearQuery(side)
        val every = currentEvery(side)
        run("Loading $label\u2026", side, replaces = true, commit = { loaded[side] = Loaded.Hit(id); record(side, listOf(SideStep.Load(id, variant, every))) }) {
            engine.load(kind, side.key, id, variant, every)
        }
    }

    private fun clearQuery(side: Side) { if (side == Side.Source) sourceQuery = "" else targetQuery = "" }

    /** The id the engine's load() takes for [side]'s source (negative = saved item -(id + 1)), or null. */
    private fun loadId(side: Side): Int? = when (val l = loaded[side]) {
        is Loaded.Hit -> l.id
        is Loaded.Saved -> state?.saved?.firstOrNull { it.label == l.label && it.list == l.list }?.let { -it.id - 1 }
        null -> null
    }

    /** Another variant of what the side loaded (Default, Alt...): loads the same entry again. */
    fun setVariant(side: Side, variant: Int) {
        if (fitting) return
        val id = loadId(side) ?: return
        val every = currentEvery(side)
        run("Loading\u2026", side, replaces = true, commit = { record(side, listOf(SideStep.Load(id, variant, every))) }) { engine.load(kind, side.key, id, variant, every) }
    }

    /** Every reviewer's median of the loaded model on or off. */
    fun setEvery(side: Side, every: Boolean) {
        if (fitting) return
        val id = loadId(side) ?: return
        val variant = state?.side(side.key)?.variant ?: 0
        run(if (every) "Loading every reviewer\u2026" else "Loading\u2026", side, replaces = true, commit = { record(side, listOf(SideStep.Load(id, variant, every))) }) {
            engine.load(kind, side.key, id, variant, every)
        }
    }

    /** Loads a saved item (Favourites or Mine) on the side. */
    fun loadSaved(side: Side, item: SavedItem) {
        if (fitting) return
        run("Loading ${item.label}\u2026", side, replaces = true, commit = { loaded[side] = Loaded.Saved(item.label, item.list); record(side, listOf(SideStep.Saved(item.id))) }) {
            engine.loadSaved(kind, side.key, item.id)
        }
    }

    /** Adds an index entry to what the side already holds (the measurements are averaged). */
    fun stack(side: Side, hit: SearchHit, variant: Int = 0) = stackEntry(side, hit.id, variant, hit.label)

    private fun stackEntry(side: Side, id: Int, variant: Int, label: String) {
        if (fitting) return
        setHits(side, emptyList()); clearQuery(side)
        // on an empty side a stack is just a load
        if (state?.side(side.key)?.loaded != true) { loadIndexEntry(side, id, variant, label); return }
        run("Adding $label\u2026", side, commit = { record(side, steps[side].orEmpty() + SideStep.Stack(id, variant)) }) { engine.stackAdd(kind, side.key, id, variant) }
    }

    /** Replaces the side with every reviewer's measurement of the model it holds. */
    fun stackAll(side: Side) {
        if (fitting || state?.side(side.key)?.loaded != true) return
        run("Loading every reviewer\u2026", side, commit = { record(side, steps[side].orEmpty() + SideStep.StackAll) }) { engine.stackAll(kind, side.key) }
    }

    /** Takes one measurement ([index]: the stack member's index) out of the side's average. */
    fun stackRemove(side: Side, index: Int) {
        if (fitting) return
        run("Removing\u2026", side, commit = { record(side, steps[side].orEmpty() + SideStep.StackRemove(index)) }) { engine.stackRemove(kind, side.key, index) }
    }

    /** Empties the side. */
    fun stackClear(side: Side) {
        if (fitting) return
        run("Clearing\u2026", side, replaces = true, commit = { loaded.remove(side); record(side, emptyList()) }) { engine.stackClear(kind, side.key) }
    }

    fun swap() {
        if (fitting) return
        val s = state
        if (s?.settings?.targetCurve != null) {   // a target curve can't be the source (there is no IEM to EQ)
            say("Not swapped: the target is a target curve, which can't be the source (there is no ${s.noun} to EQ).")
            return
        }
        // the steps swap only once the engine has: a restart during the call replays them in the old order, then the swap itself runs
        run("Swapping\u2026", commit = {
            val a = steps[Side.Source]; val b = steps[Side.Target]
            if (a != null) steps[Side.Target] = a else steps.remove(Side.Target)
            if (b != null) steps[Side.Source] = b else steps.remove(Side.Source)
            val x = loaded[Side.Source]; val y = loaded[Side.Target]
            loaded.clear(); x?.let { loaded[Side.Target] = it }; y?.let { loaded[Side.Source] = it }
        }) { engine.swap(kind) }
    }

    /** Favourite or Mine on the side's loaded model ([list]: "favourites" or "owned"). */
    fun toggleList(side: Side, list: String) {
        run(null) { engine.toggleList(kind, side.key, list) }
        if (side == Side.Target) refreshCurveList()
    }

    fun toggleFavourite(side: Side) = toggleList(side, "favourites")
    fun toggleMine(side: Side) = toggleList(side, "owned")

    // ---- import a measurement file

    /** A picked file that has to be asked about (replace the side, or add it to its average); null when nothing waits. */
    var pendingImport by mutableStateOf<PendingImport?>(null); private set

    /**
     * Asks for a .txt or .csv measurement and puts it on [side]. A side that already holds a measurement asks first
     * ([pendingImport]: answer with [confirmImport] or [cancelImport]); an empty one (or a target curve) is replaced.
     */
    fun importFile(side: Side) {
        if (fitting) { say(FINISH_FIT_FIRST); return }
        uiScope.launch {
            val result = try { services.files.openText("Import a measurement", listOf("txt", "csv")) }
                catch (e: CancellationException) { throw e } catch (e: Exception) { OpenResult.Failed(e.message ?: "") }
            val file = when (result) {
                OpenResult.Cancelled -> return@launch
                is OpenResult.Failed -> { say("Could not read that file."); return@launch }
                is OpenResult.Picked -> result.value
            }
            val averaged = state?.side(side.key)?.loaded == true && !(side == Side.Target && state?.settings?.targetCurve != null)
            if (averaged) pendingImport = PendingImport(side, file.name, file.text)
            else importLocal(side, file.name, file.text, stack = false)
        }
    }

    /** Answers the question: [stack] true adds the file to the side's average, false replaces the side. */
    fun confirmImport(stack: Boolean) {
        val p = pendingImport ?: return
        pendingImport = null
        importLocal(p.side, p.name, p.text, stack)
    }

    fun cancelImport() { pendingImport = null }

    /** A measurement file's text as the side ([stack] false) or added to the side's average ([stack] true). */
    fun importLocal(side: Side, fileName: String, text: String, stack: Boolean) {
        if (fitting) { say(FINISH_FIT_FIRST); return }
        val stem = fileStem(fileName)
        run("Importing $stem\u2026", side, replaces = !stack, commit = {
            loaded.remove(side)
            val step = SideStep.Local(stem, text, stack)
            record(side, if (stack) steps[side].orEmpty() + step else listOf(step))
        }) { engine.loadLocal(kind, side.key, stem, text, if (stack) "stack" else "replace") }
    }

    // ---- the target curve list

    /** Asks for the target-curve list again, downloading it when [force]. */
    fun loadCurveList(force: Boolean = false) {
        if (curvesLoading || (!force && targetCurves.isNotEmpty())) return
        curvesLoading = true
        uiScope.launch {
            val poll = launch { pollStatus() }
            try {
                targetCurves = withContext(io) { engine.targetCurves(kind, force) }
                error = null
            } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.message ?: "Could not load the target curves." }
            finally { poll.cancel(); curvesLoading = false }
        }
    }

    /** After a star changes: the same list with the starred curves first. */
    private fun refreshCurveList() {
        if (targetCurves.isEmpty()) return
        uiScope.launch {
            try { targetCurves = withContext(io) { engine.targetCurveList(kind) } } catch (e: CancellationException) { throw e } catch (e: Exception) { /* the old order stays */ }
        }
    }

    fun pickCurve(entry: CurveEntry) {
        if (fitting) return
        targetQuery = ""
        launchFor(Side.Target, replaces = true) { current ->
            // from now on the curve is remembered by what it is, not by its place in the list
            var step: SideStep = SideStep.Curve(entry.id)
            val fresh = call("Loading ${entry.label}\u2026", Side.Target, true, current, commit = { loaded.remove(Side.Target); record(Side.Target, listOf(step)) }) {
                engine.loadCurve(kind, entry.id).also { step = it.settings.targetCurve?.let { ref -> SideStep.Ref(ref) } ?: SideStep.Curve(entry.id) }
            }
            if (fresh == null) error = error ?: "Could not load the curve."
        }
    }

    // ---- the library browser

    fun openBrowse(side: Side) {
        browsing = side
        runBrowse(0)
    }

    fun closeBrowse() {
        browsing = null
        browseRequest++
        browseJob?.cancel()
        browseBusy = false
    }

    fun browsePage(next: Boolean) {
        if (browsing == null || browseBusy) return
        val offset = browseOffset + if (next) BROWSE_LIMIT else -BROWSE_LIMIT
        if (offset in 0 until browseResult.matched) runBrowse(0, offset)
    }

    /** Changes the filters and shows the rows again; typing waits a moment first. */
    fun updateBrowseFilters(filters: BrowseFilters) {
        val textOnly = filters.copy(text = browseFilters.text) == browseFilters
        browseFilters = filters
        runBrowse(if (textOnly) 200 else 0)
    }

    private fun runBrowse(delayMs: Long, offset: Int = 0) {
        val request = ++browseRequest
        val filters = browseFilters
        browseJob?.cancel()
        browseBusy = true
        browseJob = uiScope.launch {
            try {
                if (delayMs > 0) delay(delayMs)
                var start = offset
                var page = withContext(io) { engine.browse(kind, filters, BROWSE_LIMIT, start) }
                // Removing the final favourite on a page can leave that page empty.
                if (start > 0 && start >= page.matched) {
                    start = (page.matched - 1).coerceAtLeast(0) / BROWSE_LIMIT * BROWSE_LIMIT
                    if (page.matched > 0) page = withContext(io) { engine.browse(kind, filters, BROWSE_LIMIT, start) }
                }
                if (request == browseRequest) {
                    browseResult = page
                    browseOffset = start
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                error = e.message ?: "The library could not be listed."
            } finally { if (request == browseRequest) browseBusy = false }
        }
    }

    /** The brands the browser's brand filter offers for [scope] (a BrowseScope value); empty when the engine fails. */
    suspend fun browseBrands(scope: String): List<String> =
        try { withContext(io) { engine.browseBrands(kind, scope) } } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }

    /** Toggle list membership without loading a measurement or changing the fit. */
    fun toggleRow(row: BrowseRow, name: String) {
        val id = if (row.isSaved) -row.savedId - 1 else row.id
        run(null, commit = { if (browsing != null) runBrowse(0, browseOffset) }) { engine.toggleEntry(kind, id, row.variant, row.whole, row.label, name) }
    }

    fun pickRow(row: BrowseRow, stack: Boolean, destination: Side? = null) {
        val side = destination ?: browsing ?: return
        if (row.isSaved) {
            val item = state?.saved?.firstOrNull { it.id == row.savedId } ?: return
            if (stack) say("Stack from the index: saved items can only replace the ${side.key}.")
            closeBrowse()
            loadSaved(side, item)
            return
        }
        if (row.id < 0) return
        if (stack) stackEntry(side, row.id, row.variant, row.label)
        else { closeBrowse(); loadIndexEntry(side, row.id, row.variant, row.label) }
    }

    // ---- hand-offs

    /**
     * What Compare can add for [side] as it is now: an index entry with its variant, or the target curve. Null when the
     * side holds nothing Compare can find again (empty, a local file): the caller says so.
     */
    fun compareRequest(side: Side): CompareRequest? {
        val s = state ?: return null
        if (side == Side.Target) s.settings.targetCurve?.let { return CompareRequest.Target(kind, it) }
        val id = loadId(side) ?: return null       // negative = a saved item, which cmp_add takes too
        return CompareRequest.Entry(kind, id, s.side(side.key).variant)
    }

    /** "Compare" on a side: hands what it holds to the Compare tab (an [MatchEvent.OpenCompare]), or says why it can't. */
    fun openInCompare(side: Side) {
        val request = compareRequest(side)
        if (request == null) say("Pick this from search or Browse to compare it.")
        else handOffs.trySend(MatchEvent.OpenCompare(request, state?.side(side.key)?.short.orEmpty()))
    }

    /** "Use as source / target" on a Compare curve: puts it on [side] of this kind's Match. */
    fun stackCompare(ids: List<String>, side: Side) {
        run("Stacking…", side, replaces = true, commit = { loaded.remove(side); steps.remove(side) }) {
            engine.cmpStack(ids, kind, side.key)
        }
    }

    fun useCompareCurve(curveId: String, side: Side) {
        // the Compare set is not replayed with a restarted engine, so what this side held before has nothing to go back to
        run("Loading\u2026", side, replaces = true, commit = { loaded.remove(side); steps.remove(side) }) { engine.cmpToMatch(curveId, kind, side.key) }
    }

    /** "Edit in editor": the fit goes to the editor (platform navigation does it). */
    fun editFit() { if (canUseFit) handOffs.trySend(MatchEvent.EditFit(kind)) }

    /** "Save as preset" with the name and preset kind the dialog gave. */
    fun saveFitAsPreset(name: String, presetKind: String) {
        if (canUseFit) handOffs.trySend(MatchEvent.SavePreset(kind, name, presetKind))
    }

    /** "Send to device" / "Send to DAC": the platform writes the fit (A/B and the device write are not in this view model). */
    fun sendToDevice() {
        if (canUseFit) handOffs.trySend(MatchEvent.SendToDevice(kind, state?.settings?.deviceConnected == true))
    }

    /** The connected USB/Bluetooth EQ device's own JSON ([raw]: its hw_identify output; null clears it), pushed after the start-up defaults, one at a time. */
    private val connectedLock = Mutex()

    fun setConnectedDevice(raw: String?) {
        uiScope.launch {
            startupDone.await()
            connectedLock.withLock {
                try {
                    withContext(io) { engine.setConnectedDevice(raw) }
                    if (recording) lastConnected = raw
                } catch (e: CancellationException) { throw e } catch (e: Exception) { return@withLock }
                refreshState()
            }
        }
    }

    // ---- settings

    fun editFit(row: Int, field: String, value: String, revision: Int) {
        run(null) { engine.editFit(kind, row, field, value, revision) }
    }

    fun setSettings(settings: JsonObject) {
        run(null, commit = { if (recording) lastSettings = merge(lastSettings, settings) }) { engine.setSettings(kind, settings) }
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
    fun setLimit(field: LimitField, value: Double) = setLimit(field.key, value)
    fun setPref(key: String, value: Double) = setSettings(buildJsonObject { put("prefs", buildJsonObject { put(key, value) }) })

    fun setBands(n: Int) = setSetting("n_bands", n)
    /** [label] as the list shows it (a connected device has "(connected)" after its name). */
    fun setDevice(label: String) = setSetting("device", deviceName(label))
    fun setShelves(on: Boolean) = setSetting("use_shelves", on)
    fun setMaxOut(on: Boolean) = setSetting("max_out", on)
    fun setLayer(on: Boolean) = setSetting("layer_prefs", on)
    fun setSmoothing(on: Boolean) = setSetting("smoothing", on)
    fun setAgreement(on: Boolean) = setSetting("agreement", on)
    fun setRigComp(on: Boolean) = setSetting("rig_comp", on)
    /** Level match: "average" or "frequency". */
    fun setNormMode(mode: String) = setSetting("norm_mode", mode)
    fun setNormHz(hz: Int) = setSetting("norm_hz", hz)

    /** Tilt, bass, treble and ear gain back to zero. */
    fun resetPrefs() = setSettings(buildJsonObject {
        put("prefs", buildJsonObject { put("tilt", 0.0); put("bass", 0.0); put("treble", 0.0); put("eargain", 0.0) })
    })

    // ---- profiles and start-up defaults (saved in the app settings store)

    /** Saves the engine's current settings under [name]. */
    fun saveProfile(name: String) {
        val s = state?.settings ?: return
        val profile = profileFrom(s, name, now())
        updateSettings { cur -> cur.copy(profiles = cur.profiles + profile) }
        say("Saved profile ${profile.name}.")
    }

    fun renameProfile(id: Long, name: String) = updateSettings { s ->
        s.copy(profiles = s.profiles.map { if (it.id == id) it.copy(name = name.trim()) else it })
    }

    fun deleteProfile(id: Long) = updateSettings { s -> s.copy(profiles = s.profiles.filterNot { it.id == id }) }

    /** Applies a saved profile to the engine (one settings call, so the result is consistent), then its target curve. */
    fun loadProfile(p: Profile) {
        if (fitting) return
        uiScope.launch {
            val changes = profileSettings(p)
            val fresh = call("Loading ${p.name}\u2026", null, false, commit = { if (recording) lastSettings = merge(lastSettings, changes) }) { engine.setSettings(kind, changes) }
                ?: run { say("${p.name} wasn't loaded. ${error.orEmpty()}"); return@launch }
            say("Loaded ${p.name}.")
            // The target curve comes after the settings (it downloads); a profile from before curves has none.
            val ref = p.targetCurve
            if (ref != null && !sameCurve(fresh.settings.targetCurve, ref)) {
                call("Loading ${ref.name}\u2026", Side.Target, true, commit = { loaded.remove(Side.Target); record(Side.Target, listOf(SideStep.Ref(ref))) }) {
                    engine.loadCurveRef(kind, ref)
                } ?: say("Loaded ${p.name}, but not its target curve ${ref.name}. ${error.orEmpty()}")
            }
        }
    }

    fun setDefaultTab(tab: String) = updateSettings { s -> s.copy(defaults = s.defaults.copy(tab = tab)) }
    fun setDefaultSmooth(on: Boolean) = updateSettings { s -> s.copy(defaults = s.defaults.copy(smooth = on)) }
    fun setDefaultBands(n: Int) = updateSettings { s -> s.copy(defaults = s.defaults.copy(bands = n)) }
    /** null: no default device, the engine takes the first in its list. */
    fun setDefaultDevice(name: String?) = updateSettings { s -> s.copy(defaults = s.defaults.copy(device = name)) }
    fun setDefaultMaxOut(on: Boolean) = updateSettings { s -> s.copy(defaults = s.defaults.copy(maxOut = on)) }
    fun setDefaultShelves(on: Boolean) = updateSettings { s -> s.copy(defaults = s.defaults.copy(shelves = on)) }
    fun setDefaultLayer(on: Boolean) = updateSettings { s -> s.copy(defaults = s.defaults.copy(layer = on)) }

    // ---- engine calls

    /**
     * Every engine call that changes what the screen shows goes through here, one at a time and in the order it was asked
     * for (the lock is fair): a result is shown as it arrives and a later call can never be overtaken by an earlier one.
     * A caller that is cancelled while it waits for its turn never starts; one that has started runs to the end (its
     * engine call cannot be taken back, so its record and its result must be kept).
     */
    private val engineLock = Mutex()

    /** Counts the states shown; the fit compares it before and after to tell whether another call changed the state meanwhile. */
    private var stateGeneration = 0

    private suspend fun <T> serial(block: suspend () -> T): T = engineLock.withLock { withContext(NonCancellable) { block() } }

    /** Returns once every engine call that was already waiting for its turn has finished and shown its result (a drain barrier for tests). */
    internal suspend fun awaitIdle() = serial { }

    private val loadJobs = HashMap<Side, MutableList<Job>>()
    private val sideGeneration = HashMap<Side, Int>()
    private var noticeGeneration = 0

    /**
     * One engine call that returns the new state, made off the UI thread and in turn (see [serial]). [busy] is the status
     * text meanwhile; [side] shows that side as loading and [progress] polls the engine's download text. [commit] records
     * what the call did (the side's steps, what it was loaded from, the last settings) and runs only after the call
     * succeeded, so a restart in the middle of the call replays the old steps and the call itself is not done twice.
     * Returns the state, or null (with [error] set) when the call failed.
     */
    private suspend fun call(busy: String?, side: Side?, progress: Boolean, current: () -> Boolean = { true }, commit: () -> Unit = {}, block: () -> EngineState): EngineState? {
        if (busy != null) status = busy
        if (side != null) { loadingCounts[side] = (loadingCounts[side] ?: 0) + 1; loading = loading + side }
        var poll: Job? = null
        val startNoticeGen = noticeGeneration
        try {
            return serial {
                if (progress) poll = uiScope.launch { pollStatus() }
                val (fresh, chart) = withContext(io) { block().let { it to it.curves.toChartData() } }
                commit()
                // a call a newer replacing call has superseded still ran (and is recorded) but its result is not shown
                if (current()) {
                    applyState(fresh, chart)
                    status = fresh.summary.lineSequence().firstOrNull().orEmpty().ifBlank { "${fresh.indexCount} ${fresh.nounPlural}" }
                }
                error = null
                if (noticeGeneration == startNoticeGen) notice = null   // don't wipe a restart notice raised during this call
                fresh
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "The engine reported an error."
            return null
        } finally {
            poll?.cancel()
            if (side != null) {
                val n = (loadingCounts[side] ?: 1) - 1
                if (n <= 0) { loadingCounts.remove(side); loading = loading - side } else loadingCounts[side] = n
            }
        }
    }

    /**
     * Starts [block] as a call on [side] (null: no side). A call that [replaces] the side (a load, a saved item, a variant,
     * a replacing import, clear, a curve) first cancels the calls of that side still waiting for their turn and makes the
     * ones already running stale: they finish and are recorded, but their result is not shown. An additive call (stack add,
     * stack all, stack remove, stack import) cancels nothing, so "+ Stack B" then "+ Stack C" does both. [block] is given a
     * test for "no replacing call has come since I started".
     */
    private fun launchFor(side: Side?, replaces: Boolean, block: suspend (current: () -> Boolean) -> Unit) {
        var gen = 0
        val jobs = side?.let { loadJobs.getOrPut(it) { mutableListOf() } }
        if (side != null) {
            jobs!!.removeAll { !it.isActive }
            if (replaces) { jobs.forEach { it.cancel() }; jobs.clear(); sideGeneration[side] = (sideGeneration[side] ?: 0) + 1 }
            gen = sideGeneration[side] ?: 0
        }
        val job = uiScope.launch { block { side == null || (sideGeneration[side] ?: 0) == gen } }
        jobs?.add(job)
    }

    private fun run(busy: String?, side: Side? = null, replaces: Boolean = false, commit: () -> Unit = {}, block: () -> EngineState) {
        launchFor(side, replaces) { current -> call(busy, side, side != null, current, commit, block) }
    }

    /** Replaces what is remembered for [side], when restart replay is on. */
    private fun record(side: Side, list: List<SideStep>) {
        if (!recording) return
        if (list.isEmpty()) steps.remove(side) else steps[side] = list
    }

    // ---- the fit

    /** Fits the EQ off the UI thread and polls fit_progress every 200 ms for the live preview. */
    fun fitEq() {
        if (fitting) return
        fitting = true; fit = FitProgress(running = true, total = state?.settings?.nBands ?: 0); error = null
        refreshChart()
        val t0 = System.nanoTime()
        val myFit = ++fitToken
        val myPoll = uiScope.launch {
            while (isActive) {
                try {
                    val p = withContext(io) { engine.fitProgress(kind) }
                    fit = p
                    if (p.rmse != null) status = "Fitting: ${p.stage}, error ${"%.2f".format(java.util.Locale.US, p.rmse)} dB (${"%.1f".format(java.util.Locale.US, p.elapsed)} s)"
                    refreshChart()
                } catch (e: CancellationException) { throw e } catch (_: Exception) {}
                delay(200)
            }
        }
        pollJob = myPoll
        uiScope.launch {
            var superseded = false
            try {
                // the fit itself runs outside the lock (it takes tens of seconds): settings, stars and state reads go on meanwhile
                val startGeneration = serial { stateGeneration }
                val (outcome, chart) = withContext(io) { engine.fit(kind).let { it to it.state?.curves?.toChartData() } }
                serial {
                    if (myFit != fitToken) return@serial       // overtaken by a restart and a newer fit: this result is not for the screen
                    if (stateGeneration == startGeneration) outcome.state?.let { applyState(it, chart) }
                    else superseded = true          // another call changed the state meanwhile: re-read the true combined state below
                    if (outcome.ok) {
                        notice = null
                        fitSeconds = (System.nanoTime() - t0) / 1e9
                        status = (outcome.state ?: state)?.summary?.lineSequence()?.firstOrNull().orEmpty()
                    } else {
                        error = outcome.message.ifBlank { "Nothing could be fitted." }
                        status = error.orEmpty()
                    }
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { if (myFit == fitToken) error = e.message ?: "The fit failed." }
            finally { myPoll.cancel(); if (myFit == fitToken) { fitting = false; refreshChart() } }
            if (superseded && myFit == fitToken) try { serial { fetchState() } } catch (e: CancellationException) { throw e } catch (e: Exception) { /* the next call shows the problem */ }
        }
    }

    fun stopFit() {
        status = "Stopping\u2026"
        uiScope.launch { try { withContext(io) { engine.stop(kind) } } catch (e: CancellationException) { throw e } catch (_: Exception) {} }
    }

    // ---- export

    /** The export formats the engine offers (APO, ParametricEQ, Wavelet, Wavelet clone, ...), in its order. */
    val exportFormats: List<Format> get() = state?.formats.orEmpty()

    private var pickedFormat by mutableStateOf("")

    /** The chosen format's key: the user's pick if the engine still offers it, else the first one. */
    val exportFormat: String get() = pickedFormat.takeIf { k -> exportFormats.any { it.key == k } } ?: exportFormats.firstOrNull()?.key.orEmpty()

    fun chooseExportFormat(key: String) { pickedFormat = key }

    /** The EQ file for [format], or null (with [error] set) when there is nothing to export yet. */
    suspend fun export(format: String = exportFormat): ExportedFile? =
        try { withContext(io) { engine.export(kind, format) } } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.message ?: "Nothing to export yet."; null }

    /** Qt parity (`_export_device`): warning text when exporting Device PEQ with filters that exceed the chosen device. */
    fun deviceExportWarning(format: String = exportFormat): String? {
        if (format != "device") return null
        val problems = state?.problems.orEmpty().filter { it.isNotBlank() }
        if (problems.isEmpty()) return null
        return "Doesn't fit this device: ${problems.joinToString(" ")} " +
            "Turn off 'Add as separate filters' or lower the band count, then re-fit."
    }

    /**
     * Export in [format] to a file the user picks. True when it was saved (the export sheet closes on that); a cancelled
     * picker says nothing and gives false, a failed write says "Could not save ..." and gives false.
     */
    suspend fun saveExport(format: String = exportFormat): Boolean {
        val f = export(format) ?: return false
        val warn = deviceExportWarning(format)
        val result = try { services.files.saveText(f.name, f.text, listOf("txt")) }
            catch (e: CancellationException) { throw e } catch (e: Exception) { SaveResult.Failed(e.message ?: "") }
        return when (result) {
            SaveResult.Saved -> { error = null; say(if (warn != null) "Saved ${f.name}. $warn" else "Saved ${f.name}."); true }
            SaveResult.Cancelled -> false
            is SaveResult.Failed -> { say("Could not save ${f.name}."); false }
        }
    }

    /** Export in [format] to the clipboard. True when it was copied. */
    suspend fun copyExport(format: String = exportFormat): Boolean {
        val f = export(format) ?: return false
        val warn = deviceExportWarning(format)
        return try { services.clipboard.copyText(f.name, f.text); error = null; say(if (warn != null) "Copied ${f.name}. $warn" else "Copied ${f.name} to the clipboard."); true }
            catch (e: CancellationException) { throw e } catch (e: Exception) { say("Could not copy ${f.name}."); false }
    }

    /** Export in [format] to the share sheet (the clipboard where there is none). True when it was shared or copied. */
    suspend fun shareExport(format: String = exportFormat): Boolean {
        val f = export(format) ?: return false
        val warn = deviceExportWarning(format)
        val outcome = try { services.sharer.shareText(f.name, f.text) }
            catch (e: CancellationException) { throw e } catch (e: Exception) { ShareOutcome.Failed }
        return when (outcome) {
            ShareOutcome.Shared -> { error = null; say(if (warn != null) "Shared ${f.name}. $warn" else "Shared ${f.name}."); true }
            ShareOutcome.CopiedInstead -> { error = null; say(if (warn != null) "Copied ${f.name} to the clipboard. $warn" else "There is no share sheet here: copied ${f.name} to the clipboard."); true }
            ShareOutcome.Failed -> { say("Could not share ${f.name}."); false }
        }
    }

    /**
     * [saveExport], [shareExport] and [copyExport] started in this view model's own scope, so a rotation in the middle of a
     * save does not abandon it: the file is still written and the message still shown. [onDone] gets the result (true: the
     * sheet that asked can close).
     */
    fun save(format: String = exportFormat, onDone: (Boolean) -> Unit = {}) { uiScope.launch { onDone(saveExport(format)) } }
    fun share(format: String = exportFormat, onDone: (Boolean) -> Unit = {}) { uiScope.launch { onDone(shareExport(format)) } }
    fun copy(format: String = exportFormat, onDone: (Boolean) -> Unit = {}) { uiScope.launch { onDone(copyExport(format)) } }

    // ---- restart recovery

    /**
     * The worker was restarted (it had died or hung): it has lost its index, models and fit. Called by the bridge on the
     * thread of the call that found it dead, and BLOCKS: that call only goes on once this has returned. Clears what the
     * screen showed, then loads the index, both sides and the settings again (these calls go straight through the bridge).
     * Does nothing at all under [ReplayPolicy.None] (Android: Python runs in-process and is never restarted).
     */
    fun onEngineRestart() {
        if (replay != ReplayPolicy.Replay || !started) return   // a view model that was never started has nothing to bring back
        pollJob?.cancel()
        uiScope.launch {
            noticeGeneration++
            notice = "Engine restarted, reloading your ${kindNoun}\u2026"
            fitting = false; fit = FitProgress()
            sourceHits = emptyList(); targetHits = emptyList(); state = null; baseChart = null; refreshChart(); indexReady = false
            closeBrowse()
        }
        try {
            engine.loadIndex(kind)
            for (side in Side.entries) for (step in steps[side].orEmpty()) replayStep(side, step)
            lastConnected?.let { engine.setConnectedDevice(it) }
            lastSettings?.let { engine.setSettings(kind, it) }
            val fresh = engine.state(kind)
            val chart = fresh.curves.toChartData()   // made here, on the engine's thread, not on the UI thread
            uiScope.launch {
                applyState(fresh, chart); indexReady = true; indexFailed = false
                noticeGeneration++
                notice = "Engine restarted. Your ${fresh.nounPlural} and settings were reloaded; press Fit EQ again."
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            uiScope.launch {
                indexFailed = true
                noticeGeneration++
                notice = "Engine restarted, reload your $kindNoun (${e.message})"
            }
        }
    }

    private fun replayStep(side: Side, step: SideStep) {
        when (step) {
            is SideStep.Load -> engine.load(kind, side.key, step.id, step.variant, step.every)
            is SideStep.Stack -> engine.stackAdd(kind, side.key, step.id, step.variant)
            SideStep.StackAll -> engine.stackAll(kind, side.key)
            is SideStep.StackRemove -> engine.stackRemove(kind, side.key, step.index)
            is SideStep.Local -> engine.loadLocal(kind, side.key, step.name, step.text, if (step.stack) "stack" else "replace")
            is SideStep.Saved -> engine.loadSaved(kind, side.key, step.savedId)
            is SideStep.Curve -> { engine.targetCurves(kind); engine.loadCurve(kind, step.id) }
            is SideStep.Ref -> engine.loadCurveRef(kind, step.ref)
        }
    }

    companion object {
        /** The most rows the browser lists at once. */
        const val BROWSE_LIMIT = 300
        private const val FINISH_FIT_FIRST = "Finish or stop the fit first."
    }
}
