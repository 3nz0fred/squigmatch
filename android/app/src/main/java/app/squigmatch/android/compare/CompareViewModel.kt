package app.squigmatch.android.compare

import app.squigmatch.android.browse
import app.squigmatch.android.AndroidEngine
import app.squigmatch.android.cmpGet
import app.squigmatch.android.cmpAdd
import app.squigmatch.android.cmpAddTarget
import app.squigmatch.android.cmpRefAddTarget
import app.squigmatch.android.cmpRefRemove
import app.squigmatch.android.cmpRefSet
import app.squigmatch.android.cmpAddLocal
import app.squigmatch.android.cmpSet
import app.squigmatch.android.cmpRemove
import app.squigmatch.android.cmpClear
import app.squigmatch.android.cmpRender
import app.squigmatch.android.cmpShare
import app.squigmatch.android.cmpImportShare
import app.squigmatch.android.cmpSetsList
import app.squigmatch.android.cmpSetsSave
import app.squigmatch.android.cmpSetsLoad
import app.squigmatch.android.cmpSetsDelete

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.squigmatch.android.CurveEntry
import app.squigmatch.android.Engine
import app.squigmatch.android.ExportedFile
import app.squigmatch.android.SearchHit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A curve being added: [title] until the download finishes, then it joins the list; [error] (with a retry) if it fails. */
data class PendingRow(val key: Long, val title: String, val error: String? = null)

/** What the Compare tab shows. */
data class CompareUi(
    val state: CmpState? = null,
    val render: CmpRender? = null,
    val pending: List<PendingRow> = emptyList(),
    /** References being downloaded (their own count: they do not use the curve cap). */
    val refPending: Int = 0,
    val refPendingTitles: List<String> = emptyList(),
    /** A whole-set job (restoring, opening a share code or a saved set): the text to show, or null. */
    val busy: String? = null,
    val restoring: Boolean = false,
    // the "+ Add" sheet
    val addKind: String = "iem",
    val searchText: String = "",
    val hits: List<SearchHit> = emptyList(),
    val searching: Boolean = false,
    val indexReady: Boolean = false,
    val targets: List<CurveEntry>? = null,
    val targetsLoading: Boolean = false,
    // sets, sharing
    val sets: List<CmpSetRow> = emptyList(),
    val share: CmpShare? = null,
    /** One-off text for a snackbar. */
    val message: String? = null,
) {
    val count: Int get() = state?.count ?: 0
    val isEmpty: Boolean get() = count == 0 && pending.isEmpty()
}

/**
 * The Compare tab's state, for the whole run of the app. The engine holds the comparison; this keeps its last
 * `cmp_get` and `cmp_render`. Every engine call runs on [Dispatchers.IO] and one at a time (the engine's blocking
 * calls download), and the set is saved as [LAST_SET_NAME] a moment after it changes so it survives a restart.
 */
class CompareViewModel(app: Application) : AndroidViewModel(app) {
    private val _ui = MutableStateFlow(CompareUi())
    val ui: StateFlow<CompareUi> = _ui.asStateFlow()

    private var engine: Engine? = null
    private var searchJob: Job? = null
    private var saveJob: Job? = null
    private var nextKey = 0L
    private val retries = mutableMapOf<Long, () -> Unit>()

    init {
        viewModelScope.launch {
            engine = io(report = false) { AndroidEngine.get(getApplication()) }
            restoreLast()
        }
    }

    // ------------------------------------------------------------------ start-up and persistence

    /** Opens the "Last comparison" set if the engine's list is empty and one was saved. */
    private suspend fun restoreLast() {
        val e = engine ?: return
        val state = io(report = false) { e.cmpGet(COMPARE_CAP) } ?: return
        if (state.count > 0) { applyState(state, save = false); return }
        val last = io(report = false) { e.cmpSetsList().firstOrNull { it.name == LAST_SET_NAME } }
        if (last == null) { applyState(state, save = false); return }
        _ui.update { it.copy(restoring = true, busy = "Restoring your last comparison…") }
        val result = io(report = false) { e.cmpSetsLoad(last.id, COMPARE_CAP) }
        _ui.update { it.copy(restoring = false, busy = null) }
        if (result != null) applyState(result.state, save = false) else applyState(state, save = false)
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(SAVE_DELAY_MS)
            val e = engine ?: return@launch
            val count = _ui.value.count
            io(report = false) {
                if (count > 0) {
                    e.cmpSetsSave(LAST_SET_NAME)
                } else {
                    e.cmpSetsList().firstOrNull { it.name == LAST_SET_NAME }?.let { e.cmpSetsDelete(it.id) }
                }
            }
        }
    }

    // ------------------------------------------------------------------ state and render

    /** Takes a new `cmp_get`, redraws, and (unless [save] is false) saves the set. */
    private suspend fun applyState(state: CmpState, save: Boolean = true) {
        _ui.update { it.copy(state = state) }
        refreshRender()
        if (save) scheduleSave()
    }

    private suspend fun refreshRender() {
        val e = engine ?: return
        val render = io(report = false) { e.cmpRender(RENDER_POINTS, COMPARE_CAP) } ?: return
        _ui.update { it.copy(render = render) }
    }

    /** Runs a state-changing engine call and applies its result; failures are said once. */
    private fun mutate(block: (Engine) -> CmpState) {
        val e = engine ?: return
        viewModelScope.launch {
            val s = io { block(e) } ?: return@launch
            applyState(s)
        }
    }

    // ------------------------------------------------------------------ the chips and the curve sheet

    fun patch(json: String) = mutate { it.cmpSet(json, COMPARE_CAP) }

    fun setHidden(id: String, hidden: Boolean) = patch(hiddenPatch(id, hidden))
    fun setPinned(id: String, pinned: Boolean) = patch(pinnedPatch(id, pinned))
    fun setColour(id: String, colour: String) = patch(colourPatch(id, colour))
    fun setOffset(id: String, db: Double) = patch(offsetPatch(id, db))
    fun setBaseline(id: String?) = patch(baselinePatch(id))
    fun setSmoothing(oct: Double) = patch(smoothingPatch(oct))
    fun setChannel(channel: String) = patch(channelPatch(channel))
    fun setNorm(mode: String, value: Double? = null) = patch(normPatch(mode, value))

    fun remove(id: String) = mutate { it.cmpRemove(id, COMPARE_CAP) }
    fun clear(keepPinned: Boolean = true) = mutate { it.cmpClear(keepPinned, COMPARE_CAP) }

    // ------------------------------------------------------------------ references, tilt, converter

    /** Hide / show, recolour a reference, or change the tilt (`cmp_ref_set`). */
    fun refPatch(json: String) = mutate { it.cmpRefSet(json, COMPARE_CAP) }
    fun setRefHidden(id: String, hidden: Boolean) = refPatch(refHiddenPatch(id, hidden))
    fun setTilt(key: String, value: Double) = refPatch(tiltPatch(key, value))
    fun resetTilt() = refPatch(tiltResetPatch())
    fun removeReference(id: String) = mutate { it.cmpRefRemove(id, COMPARE_CAP) }

    /** A target curve as a reference. Not counted toward the curve cap; at most [REFERENCE_CAP]. */
    fun addReferenceTarget(kind: String, curve: CurveEntry) {
        val e = engine ?: return
        if (referencesFull(_ui.value.state, _ui.value.refPending)) return say(referenceCapMessage())
        _ui.update { it.copy(refPending = it.refPending + 1, refPendingTitles = it.refPendingTitles + curve.name.ifBlank { curve.label }) }
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { e.cmpRefAddTarget(curve.id, kind, COMPARE_CAP) } }
            _ui.update { it.copy(refPending = (it.refPending - 1).coerceAtLeast(0), refPendingTitles = it.refPendingTitles.drop(1)) }
            r.onSuccess { applyState(it) }.onFailure { say(it.message ?: "That reference could not be added.") }
        }
    }

    /** Called after the converter was installed or removed: the curves are drawn again, and the Match tab (via the caller). */
    fun converterChanged() {
        val e = engine ?: return
        viewModelScope.launch {
            val s = io(report = false) { e.cmpGet(COMPARE_CAP) } ?: return@launch
            applyState(s, save = false)
        }
    }

    // ------------------------------------------------------------------ adding

    /** Runs an add as a pending row: it shows a spinner, becomes a list row, or shows its error with Retry. */
    private fun addPending(title: String, call: (Engine) -> CmpState) {
        val e = engine ?: return
        val state = _ui.value.state
        if (state != null && atCap(state.count + _ui.value.pending.count { it.error == null })) {
            return say(capMessage())
        }
        val key = nextKey++
        val run = {
            _ui.update { u -> u.copy(pending = u.pending.map { if (it.key == key) it.copy(error = null) else it }) }
            viewModelScope.launch {
                val result = withContext(Dispatchers.IO) { runCatching { call(e) } }
                result.onSuccess { s ->
                    retries.remove(key)
                    _ui.update { u -> u.copy(pending = u.pending.filterNot { it.key == key }) }
                    applyState(s)
                }.onFailure { err ->
                    val text = addErrorText(err.message)
                    if (isCapRefusal(err.message)) {
                        retries.remove(key)
                        _ui.update { u -> u.copy(pending = u.pending.filterNot { it.key == key }, message = text) }
                    } else {
                        _ui.update { u -> u.copy(pending = u.pending.map { if (it.key == key) it.copy(error = text) else it }) }
                    }
                }
            }
        }
        retries[key] = { run() }
        _ui.update { it.copy(pending = it.pending + PendingRow(key, title)) }
        run()
    }

    fun retry(key: Long) { retries[key]?.invoke() }

    fun dismissPending(key: Long) {
        retries.remove(key)
        _ui.update { u -> u.copy(pending = u.pending.filterNot { it.key == key }) }
    }

    /** An index entry (a search or browse result) and variant. */
    fun addEntry(kind: String, id: Int, variant: Int, title: String) =
        addPending(title) { it.cmpAdd(kind, id, variant, COMPARE_CAP) }

    fun addTarget(kind: String, curve: CurveEntry) =
        addPending(curve.name.ifBlank { curve.label }) { it.cmpAddTarget(curve.id, kind, COMPARE_CAP) }

    /** A target curve by its saved reference (the Match hand-off when the target there is a curve). */
    fun addTargetRef(kind: String, ref: app.squigmatch.android.CurveRef) =
        addPending(ref.name) { it.cmpAddTarget(Engine.json.encodeToString(app.squigmatch.android.CurveRef.serializer(), ref), kind, COMPARE_CAP) }

    fun addLocal(name: String, text: String) = addPending(name) { it.cmpAddLocal(name, text, COMPARE_CAP) }

    /** The hand-off from Match's "Compare" button. */
    fun add(request: CompareAdd, title: String) = when (request) {
        is CompareAdd.Entry -> addEntry(request.kind, request.id, request.variant, title)
        is CompareAdd.Target -> addTargetRef(request.kind, request.ref)
    }

    // ---- the add sheet's search

    fun setAddKind(kind: String) {
        if (kind == _ui.value.addKind) return
        searchJob?.cancel()
        _ui.update { it.copy(addKind = kind, hits = emptyList(), targets = null, indexReady = false) }
        prepareIndex()
    }

    /** Makes sure the index of the sheet's kind is loaded (cached on the engine after the first time). */
    fun prepareIndex() {
        val e = engine ?: return
        val kind = _ui.value.addKind
        if (_ui.value.indexReady) return
        viewModelScope.launch {
            val ok = io { e.loadIndex(kind) } != null
            if (_ui.value.addKind == kind) _ui.update { it.copy(indexReady = ok) }
            if (ok && _ui.value.searchText.trim().length >= 2) search(_ui.value.searchText)
        }
    }

    fun search(text: String) {
        _ui.update { it.copy(searchText = text) }
        searchJob?.cancel()
        if (text.trim().length < 2) { _ui.update { it.copy(hits = emptyList(), searching = false) }; return }
        searchJob = viewModelScope.launch {
            delay(250)
            val e = engine ?: return@launch
            if (!_ui.value.indexReady) return@launch
            val kind = _ui.value.addKind
            _ui.update { it.copy(searching = true) }
            val hits = io(report = false) { e.search(kind, text) } ?: emptyList()
            _ui.update { if (it.addKind == kind) it.copy(hits = hits, searching = false) else it }
        }
    }

    suspend fun browse(filters: app.squigmatch.android.ui.BrowseFilters, limit: Int) =
        io(report = false) { engine!!.browse(_ui.value.addKind, filters, limit) }

    suspend fun browseBrands(scope: String): List<String> =
        io(report = false) { engine!!.browseBrands(_ui.value.addKind, scope) } ?: emptyList()

    fun loadTargets(force: Boolean = false) {
        val e = engine ?: return
        val kind = _ui.value.addKind
        if (_ui.value.targetsLoading || (!force && _ui.value.targets != null)) return
        viewModelScope.launch {
            _ui.update { it.copy(targetsLoading = true) }
            val list = io { e.targetCurves(kind, force) }
            _ui.update { if (it.addKind == kind) it.copy(targetsLoading = false, targets = list ?: it.targets ?: emptyList()) else it }
        }
    }

    // ------------------------------------------------------------------ share, sets, CSV

    /** Builds the share code and link for the Share sheet. */
    fun openShare() {
        val e = engine ?: return
        viewModelScope.launch {
            val s = io { e.cmpShare() } ?: return@launch
            _ui.update { it.copy(share = s) }
        }
    }

    fun closeShare() = _ui.update { it.copy(share = null) }

    /** Opens a pasted code or squig link; [replace] false adds its curves to the list. Blocks while it downloads. */
    fun importShare(text: String, replace: Boolean) {
        val e = engine ?: return
        viewModelScope.launch {
            _ui.update { it.copy(busy = "Opening the comparison…") }
            val r = io { e.cmpImportShare(text.trim(), if (replace) "replace" else "add", COMPARE_CAP) }
            _ui.update { it.copy(busy = null) }
            if (r != null) {
                applyState(r.state)
                if (r.notes.isNotEmpty()) say(r.notes.joinToString("\n"))
            }
        }
    }

    fun refreshSets() {
        val e = engine ?: return
        viewModelScope.launch {
            val list = io(report = false) { e.cmpSetsList() } ?: return@launch
            _ui.update { it.copy(sets = list.filter { s -> s.name != LAST_SET_NAME }) }
        }
    }

    fun saveSet(name: String) {
        val e = engine ?: return
        val clean = name.trim()
        if (clean.isEmpty() || clean == LAST_SET_NAME) return say("Choose another name.")
        viewModelScope.launch {
            if (io { e.cmpSetsSave(clean) } != null) say("Saved “$clean”.")
            refreshSets()
        }
    }

    fun openSet(id: String) {
        val e = engine ?: return
        viewModelScope.launch {
            _ui.update { it.copy(busy = "Opening the saved set…") }
            val r = io { e.cmpSetsLoad(id, COMPARE_CAP) }
            _ui.update { it.copy(busy = null) }
            if (r != null) {
                applyState(r.state)
                if (r.notes.isNotEmpty()) say(r.notes.joinToString("\n"))
            }
        }
    }

    fun deleteSet(id: String) {
        val e = engine ?: return
        viewModelScope.launch {
            val list = io { e.cmpSetsDelete(id) } ?: return@launch
            _ui.update { it.copy(sets = list.filter { s -> s.name != LAST_SET_NAME }) }
        }
    }

    /** The CSV of the visible curves, or null (with a message) when the engine refuses. */
    suspend fun csv(): ExportedFile? = io { engine!!.cmpCsv() }

    // ------------------------------------------------------------------ misc

    fun say(text: String) = _ui.update { it.copy(message = text) }
    fun messageShown() = _ui.update { it.copy(message = null) }

    private suspend fun <T> io(report: Boolean = true, block: () -> T): T? = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: Exception) {
            if (report) {
                val text = if (isCapRefusal(e.message)) capMessage() else e.message ?: "Something went wrong."
                _ui.update { it.copy(message = text) }
            }
            null
        }
    }

    companion object {
        private const val SAVE_DELAY_MS = 1500L
        private const val RENDER_POINTS = 256
    }
}
