package app.squigmatch.android

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.squigmatch.android.chart.ChartData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val SOURCE = "source"
const val TARGET = "target"
val SIDES = listOf(SOURCE, TARGET)
val KINDS = listOf("iem" to "IEMs", "headphone" to "Headphones")

/** Per-side search box state (the engine only knows what's loaded). */
data class SearchState(val text: String = "", val hits: List<SearchHit> = emptyList(), val searching: Boolean = false)

data class UiState(
    val kind: String = "iem",
    val engine: EngineState? = null,
    val indexReady: Boolean = false,
    val status: String = "Starting…",
    val search: Map<String, SearchState> = SIDES.associateWith { SearchState() },
    val loading: Set<String> = emptySet(),          // sides downloading right now
    val fitting: Boolean = false,
    val fitProgress: FitProgress? = null,
    val error: String? = null,                      // shown once as a snackbar
    val chart: ChartData? = null,
) {
    fun searchOf(side: String) = search[side] ?: SearchState()
}

/**
 * Everything the screen shows and does. Engine calls block (downloads, fits), so they run on
 * [Dispatchers.IO]; the screen only ever reads [state].
 */
class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var engine: Engine? = null
    private val searchJobs = mutableMapOf<String, Job>()
    private val loadJobs = mutableMapOf<String, Job>()

    init {
        viewModelScope.launch {
            val e = io { Engine.get(getApplication()) } ?: return@launch
            engine = e
            refresh()
            loadIndex()
        }
    }

    private val kind get() = _state.value.kind

    // ------------------------------------------------------------------ index
    private fun loadIndex(force: Boolean = false) {
        val k = kind
        viewModelScope.launch {
            _state.update { it.copy(indexReady = false) }
            val poll = pollStatus(k)
            val result = io { engine!!.loadIndex(k, force) }
            poll.cancel()
            if (k != kind) return@launch
            if (result != null) {
                val s = io { engine!!.state(k) }
                _state.update {
                    it.copy(indexReady = true, engine = s ?: it.engine,
                        status = "${"%,d".format(s?.indexCount ?: 0)} ${s?.nounPlural ?: "IEMs"} ready. Search below.")
                }
                SIDES.forEach { side -> if (_state.value.searchOf(side).text.length >= 2) search(side, _state.value.searchOf(side).text) }
            }
        }
    }

    fun reindex() = loadIndex(force = true)

    fun setKind(newKind: String) {
        if (newKind == kind) return
        _state.update { UiState(kind = newKind, status = "Loading…") }
        viewModelScope.launch { refresh(); loadIndex() }
    }

    // ------------------------------------------------------------------ choosing
    fun search(side: String, text: String) {
        _state.update { s -> s.copy(search = s.search + (side to s.searchOf(side).copy(text = text))) }
        searchJobs[side]?.cancel()
        if (text.trim().length < 2) {
            setHits(side, emptyList())
            return
        }
        searchJobs[side] = viewModelScope.launch {
            delay(250)  // wait for typing to pause
            if (!_state.value.indexReady) return@launch
            setSearching(side, true)
            val hits = io(report = false) { engine!!.search(kind, text) } ?: emptyList()
            if (isActive) setHits(side, hits)
        }
    }

    private fun setHits(side: String, hits: List<SearchHit>) = _state.update { s ->
        s.copy(search = s.search + (side to s.searchOf(side).copy(hits = hits, searching = false)))
    }

    private fun setSearching(side: String, on: Boolean) = _state.update { s ->
        s.copy(search = s.search + (side to s.searchOf(side).copy(searching = on)))
    }

    /** Load a search hit (variant 0, or every reviewer's median when [every]). */
    fun pick(side: String, hit: SearchHit) {
        _state.update { s -> s.copy(search = s.search + (side to SearchState())) }
        lastHit[side] = hit
        load(side) { engine!!.load(kind, side, hit.id, 0, currentEvery(side)) }
    }

    private val lastHit = mutableMapOf<String, SearchHit>()

    fun setVariant(side: String, index: Int) {
        val hit = lastHit[side] ?: return
        load(side) { engine!!.load(kind, side, hit.id, index, currentEvery(side)) }
    }

    fun setEvery(side: String, every: Boolean) {
        val hit = lastHit[side] ?: return
        val variant = _state.value.engine?.side(side)?.variant ?: 0
        load(side) { engine!!.load(kind, side, hit.id, variant, every) }
    }

    fun loadSaved(side: String, item: SavedItem) {
        lastHit.remove(side)
        load(side) { engine!!.loadSaved(kind, side, item.id) }
    }

    private fun currentEvery(side: String) = _state.value.engine?.side(side)?.every ?: false

    private fun load(side: String, call: () -> EngineState) {
        loadJobs[side]?.cancel()
        val k = kind
        loadJobs[side] = viewModelScope.launch {
            _state.update { it.copy(loading = it.loading + side) }
            val poll = pollStatus(k)
            val s = io { call() }
            poll.cancel()
            _state.update { it.copy(loading = it.loading - side) }
            if (s != null && k == kind) apply(s, "${side.replaceFirstChar { it.uppercase() }} loaded.")
        }
    }

    fun swap() = mutate("Swapped.") { engine!!.swap(kind) }.also {
        val a = lastHit[SOURCE]; val b = lastHit[TARGET]
        lastHit.clear(); a?.let { lastHit[TARGET] = it }; b?.let { lastHit[SOURCE] = it }
    }

    fun toggleList(side: String, list: String) = mutate(null) { engine!!.toggleList(kind, side, list) }

    // ------------------------------------------------------------------ settings
    fun setBands(n: Int) = settings { put("n_bands", n) }
    fun setDevice(name: String) = settings { put("device", name) }
    fun setShelves(on: Boolean) = settings { put("use_shelves", on) }
    fun setMaxOut(on: Boolean) = settings { put("max_out", on) }
    fun setLayer(on: Boolean) = settings { put("layer_prefs", on) }
    fun setPref(key: String, value: Double) = settings {
        put("prefs", buildJsonObject { put(key, JsonPrimitive(value)) })
    }

    private fun settings(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) {
        val json = buildJsonObject(block)
        mutate(null) { engine!!.setSettings(kind, json) }
    }

    // ------------------------------------------------------------------ fitting
    fun fit() {
        if (_state.value.fitting) return
        val k = kind
        viewModelScope.launch {
            _state.update { it.copy(fitting = true, fitProgress = null) }
            val poll = launch {
                while (isActive) {
                    val p = io(report = false) { engine!!.fitProgress(k) }
                    if (p != null) _state.update { it.copy(fitProgress = p, status = fitStatus(p)) }
                    delay(200)
                }
            }
            val outcome = io { engine!!.fit(k) }
            poll.cancel()
            _state.update { it.copy(fitting = false) }
            if (outcome == null || k != kind) return@launch
            outcome.state?.let { apply(it, outcome.message) }
            if (!outcome.ok) _state.update { it.copy(error = outcome.message, status = outcome.message) }
        }
    }

    private fun fitStatus(p: FitProgress) =
        if (p.rmse != null) "Fitting: band ${p.bands} of ${p.total}, error %.2f dB".format(p.rmse) else "Fitting…"

    fun stop() {
        viewModelScope.launch { io { engine!!.stop(kind) } }
        _state.update { it.copy(status = "Stopping…") }
    }

    /** The EQ file for [format], or null (with a message) when there's nothing to export yet. */
    suspend fun export(format: String): ExportedFile? = io { engine!!.export(kind, format) }

    fun say(text: String) = _state.update { it.copy(status = text) }
    fun errorShown() = _state.update { it.copy(error = null) }

    // ------------------------------------------------------------------ plumbing
    private fun mutate(message: String?, call: () -> EngineState) {
        val k = kind
        viewModelScope.launch {
            val s = io { call() }
            if (s != null && k == kind) apply(s, message)
        }
    }

    private suspend fun refresh() {
        val s = io { engine!!.state(kind) } ?: return
        apply(s, null)
    }

    private fun apply(s: EngineState, message: String?) = _state.update {
        it.copy(engine = s, chart = s.curves.toChartData(), status = message ?: it.status)
    }

    private fun pollStatus(k: String): Job = viewModelScope.launch {
        while (isActive) {
            val msg = io(report = false) { engine!!.progress(k) }
            if (!msg.isNullOrBlank() && k == kind) _state.update { it.copy(status = msg) }
            delay(300)
        }
    }

    /** Run a blocking engine call off the main thread; errors become a snackbar (unless [report] is false). */
    private suspend fun <T> io(report: Boolean = true, block: () -> T): T? = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: Exception) {
            if (report) _state.update { it.copy(error = e.message ?: "Something went wrong.", status = e.message ?: "") }
            null
        }
    }
}

/** Engine curves (lists with nulls) -> the chart's arrays (NaN for gaps). */
fun Curves.toChartData(): ChartData? {
    if (freqs.isEmpty() || (src == null && tgt == null)) return null
    fun arr(l: List<Float?>?) = l?.let { list -> FloatArray(list.size) { i -> list[i] ?: Float.NaN } }
    return ChartData(
        freqs = freqs.toFloatArray(), src = arr(src), tgt = arr(tgt), tgtRaw = arr(tgtRaw), post = arr(post),
        eq = arr(eq), err = arr(err), filterFreqs = filters.map { it.fc.toFloat() }.toFloatArray(),
    )
}
