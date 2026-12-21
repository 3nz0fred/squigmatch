package app.squigmatch.shared.compare

import app.squigmatch.shared.CurveEntry
import app.squigmatch.shared.CurveRef
import app.squigmatch.shared.Engine
import app.squigmatch.shared.ExportedFile
import app.squigmatch.shared.SearchHit
import app.squigmatch.shared.browse.BrowseFilters
import app.squigmatch.shared.browse.BrowseResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A curve being downloaded into the comparison. */
data class SharedPendingRow(val key: Long, val title: String, val error: String? = null)

/** Shared Compare UI state (both Android and Desktop). */
data class SharedCompareUi(
    val state: CmpState? = null,
    val render: CmpRender? = null,
    val pending: List<SharedPendingRow> = emptyList(),
    val refPending: Int = 0,
    val refPendingTitles: List<String> = emptyList(),
    val busy: String? = null,
    val restoring: Boolean = false,
    // Add / browse
    val addKind: String = "iem",
    val searchText: String = "",
    val hits: List<SearchHit> = emptyList(),
    val searching: Boolean = false,
    val indexReady: Boolean = false,
    val targets: List<CurveEntry>? = null,
    val targetsLoading: Boolean = false,
    // Sets & share
    val sets: List<CmpSetRow> = emptyList(),
    val share: CmpShare? = null,
    // Find similar (T2.1)
    val similarBaseId: String? = null,
    val similarRange: String = "10k",
    val similarRigPolicy: String = "same",
    val similarTrebleHalf: Boolean = true,
    val similarLoading: Boolean = false,
    val similarResult: SimilarResult? = null,
    /** Selected row ids (up to [MAX_SIMILAR_SHOWN]) mapped to stable palette slot 0..9. */
    val similarShown: Map<Int, Int> = emptyMap(),
    // One-off toast/status message
    val message: String? = null,
) {
    val count: Int get() = state?.count ?: 0
    val isEmpty: Boolean get() = count == 0 && pending.isEmpty() && similarResult == null
}

/**
 * Shared Compare + Find similar view model for both Android and Desktop.
 * All engine calls run on [ioDispatcher] (never the UI thread).
 */
class SharedCompareViewModel(
    private val engine: Engine,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val cap: Int = COMPARE_CAP,
) {
    private val _ui = MutableStateFlow(SharedCompareUi())
    val ui: StateFlow<SharedCompareUi> = _ui.asStateFlow()

    private var started = false
    private var searchJob: Job? = null
    private var saveJob: Job? = null
    private var nextKey = 0L
    private val retries = mutableMapOf<Long, () -> Unit>()

    fun ensureStarted() {
        if (started) return
        started = true
        scope.launch {
            restoreLast()
            prepareIndex()
        }
    }

    private suspend fun restoreLast() {
        val state = io(report = false) { engine.cmpGet(cap) } ?: return
        if (state.count > 0) { applyState(state, save = false); return }
        val last = io(report = false) { engine.cmpSetsList().firstOrNull { it.name == LAST_SET_NAME } }
        if (last == null) { applyState(state, save = false); return }
        _ui.update { it.copy(restoring = true, busy = "Restoring your last comparison…") }
        val result = io(report = false) { engine.cmpSetsLoad(last.id, cap) }
        _ui.update { it.copy(restoring = false, busy = null) }
        applyState(result?.state ?: state, save = false)
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(SAVE_DELAY_MS)
            val count = _ui.value.count
            io(report = false) {
                if (count > 0) engine.cmpSetsSave(LAST_SET_NAME)
                else engine.cmpSetsList().firstOrNull { it.name == LAST_SET_NAME }?.let { engine.cmpSetsDelete(it.id) }
            }
        }
    }

    private suspend fun applyState(state: CmpState, save: Boolean = true) {
        _ui.update { u ->
            val validBase = u.similarBaseId?.takeIf { id -> state.curves.any { it.id == id } }
                ?: state.curves.firstOrNull { !it.isTarget && it.loaded }?.id
            u.copy(state = state, similarBaseId = validBase)
        }
        refreshRender()
        if (save) scheduleSave()
    }

    private suspend fun refreshRender() {
        val render = io(report = false) { engine.cmpRender(RENDER_POINTS, cap) } ?: return
        _ui.update { it.copy(render = render) }
    }

    private fun mutate(block: (Engine) -> CmpState) {
        scope.launch {
            val s = io { block(engine) } ?: return@launch
            applyState(s)
        }
    }

    // ---- settings & curves
    fun patch(json: String) = mutate { it.cmpSet(json, cap) }
    fun setHidden(id: String, hidden: Boolean) = patch(cmpHiddenPatch(id, hidden))
    fun setPinned(id: String, pinned: Boolean) = patch(cmpPinnedPatch(id, pinned))
    fun setColour(id: String, colour: String) = patch(cmpColourPatch(id, colour))
    fun setOffset(id: String, db: Double) = patch(cmpOffsetPatch(id, db))
    fun setBaseline(id: String?) = patch(cmpBaselinePatch(id))
    fun setSmoothing(oct: Double) = patch(cmpSmoothingPatch(oct))
    fun setChannel(channel: String) = patch(cmpChannelPatch(channel))
    fun setNorm(mode: String, value: Double? = null) = patch(cmpNormPatch(mode, value))
    fun remove(id: String) = mutate { it.cmpRemove(id, cap) }
    fun clear(keepPinned: Boolean = true) {
        _ui.update { it.copy(similarResult = null, similarShown = emptyMap()) }
        mutate { it.cmpClear(keepPinned, cap) }
    }

    // ---- references, tilt & converter
    fun refPatch(json: String) = mutate { it.cmpRefSet(json, cap) }
    fun setRefHidden(id: String, hidden: Boolean) = refPatch(cmpRefHiddenPatch(id, hidden))
    fun setTilt(key: String, value: Double) = refPatch(cmpTiltPatch(key, value))
    fun resetTilt() = refPatch(cmpTiltResetPatch())
    fun removeReference(id: String) = mutate { it.cmpRefRemove(id, cap) }

    fun addReferenceTarget(kind: String, curve: CurveEntry) {
        if (cmpReferencesFull(_ui.value.state, _ui.value.refPending)) return say(cmpReferenceCapMessage())
        _ui.update { it.copy(refPending = it.refPending + 1, refPendingTitles = it.refPendingTitles + curve.name.ifBlank { curve.label }) }
        scope.launch {
            val r = withContext(ioDispatcher) { runCatching { engine.cmpRefAddTarget(curve.id, kind, cap) } }
            _ui.update { it.copy(refPending = (it.refPending - 1).coerceAtLeast(0), refPendingTitles = it.refPendingTitles.drop(1)) }
            r.onSuccess { applyState(it) }.onFailure { say(it.message ?: "That reference could not be added.") }
        }
    }

    fun converterChanged() {
        scope.launch {
            val s = io(report = false) { engine.cmpGet(cap) } ?: return@launch
            applyState(s, save = false)
        }
    }

    // ---- adding curves
    private fun addPending(title: String, call: (Engine) -> CmpState) {
        val state = _ui.value.state
        if (state != null && cmpAtCap(state.count + _ui.value.pending.count { it.error == null }, cap)) {
            return say(cmpCapMessage(cap))
        }
        val key = nextKey++
        val run = {
            _ui.update { u -> u.copy(pending = u.pending.map { if (it.key == key) it.copy(error = null) else it }) }
            scope.launch {
                val result = withContext(ioDispatcher) { runCatching { call(engine) } }
                result.onSuccess { s ->
                    retries.remove(key)
                    _ui.update { u -> u.copy(pending = u.pending.filterNot { it.key == key }) }
                    applyState(s)
                }.onFailure { err ->
                    val text = cmpAddErrorText(err.message, cap)
                    if (isCmpCapRefusal(err.message)) {
                        retries.remove(key)
                        _ui.update { u -> u.copy(pending = u.pending.filterNot { it.key == key }, message = text) }
                    } else {
                        _ui.update { u -> u.copy(pending = u.pending.map { if (it.key == key) it.copy(error = text) else it }) }
                    }
                }
            }
        }
        retries[key] = { run() }
        _ui.update { it.copy(pending = it.pending + SharedPendingRow(key, title)) }
        run()
    }

    fun retry(key: Long) { retries[key]?.invoke() }
    fun dismissPending(key: Long) {
        retries.remove(key)
        _ui.update { u -> u.copy(pending = u.pending.filterNot { it.key == key }) }
    }

    fun addEntry(kind: String, id: Int, variant: Int, title: String) =
        addPending(title) { it.cmpAdd(kind, id, variant, cap) }

    fun addTarget(kind: String, curve: CurveEntry) =
        addPending(curve.name.ifBlank { curve.label }) { it.cmpAddTarget(curve.id, kind, cap) }

    fun addTargetRef(kind: String, ref: CurveRef) =
        addPending(ref.name) { it.cmpAddTarget(Engine.json.encodeToString(CurveRef.serializer(), ref), kind, cap) }

    fun addLocal(name: String, text: String) = addPending(name) { it.cmpAddLocal(name, text, cap) }

    fun add(request: SharedCompareAdd, title: String) = when (request) {
        is SharedCompareAdd.Entry -> addEntry(request.kind, request.id, request.variant, title)
        is SharedCompareAdd.Target -> addTargetRef(request.kind, request.ref)
    }

    // ---- search / browse / targets
    fun setAddKind(kind: String) {
        if (kind == _ui.value.addKind) return
        searchJob?.cancel()
        _ui.update { it.copy(addKind = kind, hits = emptyList(), targets = null, indexReady = false) }
        prepareIndex()
    }

    fun prepareIndex() {
        val kind = _ui.value.addKind
        if (_ui.value.indexReady) return
        scope.launch {
            val ok = io(report = false) { engine.loadIndex(kind) } != null
            if (_ui.value.addKind == kind) _ui.update { it.copy(indexReady = ok) }
            if (ok && _ui.value.searchText.trim().length >= 2) search(_ui.value.searchText)
        }
    }

    fun search(text: String) {
        _ui.update { it.copy(searchText = text) }
        searchJob?.cancel()
        if (text.trim().length < 2) { _ui.update { it.copy(hits = emptyList(), searching = false) }; return }
        searchJob = scope.launch {
            delay(220)
            if (!_ui.value.indexReady) return@launch
            val kind = _ui.value.addKind
            _ui.update { it.copy(searching = true) }
            val hits = io(report = false) { engine.search(kind, text) } ?: emptyList()
            _ui.update { if (it.addKind == kind) it.copy(hits = hits, searching = false) else it }
        }
    }

    suspend fun browse(filters: BrowseFilters, limit: Int): BrowseResult? =
        io(report = false) { engine.browse(_ui.value.addKind, filters, limit) }

    suspend fun browseBrands(scope: String): List<String> =
        io(report = false) { engine.browseBrands(_ui.value.addKind, scope) } ?: emptyList()

    fun loadTargets(force: Boolean = false) {
        val kind = _ui.value.addKind
        if (_ui.value.targetsLoading || (!force && _ui.value.targets != null)) return
        scope.launch {
            _ui.update { it.copy(targetsLoading = true) }
            val list = io { engine.targetCurves(kind, force) }
            _ui.update { if (it.addKind == kind) it.copy(targetsLoading = false, targets = list ?: it.targets ?: emptyList()) else it }
        }
    }

    // ---- Find similar (T2.1)
    fun setSimilarBase(curveId: String) = _ui.update { it.copy(similarBaseId = curveId) }
    fun setSimilarRange(rangeKey: String) = _ui.update { it.copy(similarRange = rangeKey) }
    fun setSimilarRigPolicy(policy: String) = _ui.update { it.copy(similarRigPolicy = policy) }
    fun setSimilarTrebleHalf(enabled: Boolean) = _ui.update { it.copy(similarTrebleHalf = enabled) }

    fun findSimilar() {
        val u = _ui.value
        val baseId = u.similarBaseId ?: u.state?.curves?.firstOrNull { !it.isTarget && it.loaded }?.id
        if (baseId == null) { say("Add a measurement curve first to find similar ones."); return }
        _ui.update { it.copy(similarLoading = true, similarBaseId = baseId) }
        scope.launch {
            val res = io {
                engine.findSimilar(
                    kind = u.addKind,
                    curveId = baseId,
                    n = 25,
                    rangeKey = u.similarRange,
                    rigPolicy = u.similarRigPolicy,
                    trebleHalf = u.similarTrebleHalf,
                )
            }
            if (res != null) {
                val initial = res.similar.take(5).mapIndexed { i, row -> row.id to i }.toMap()
                _ui.update { it.copy(similarLoading = false, similarResult = res, similarShown = initial) }
                if (res.note.isNotBlank()) say(res.note)
            } else {
                _ui.update { it.copy(similarLoading = false) }
            }
        }
    }

    fun toggleSimilarShown(rowId: Int) {
        _ui.update { u ->
            val cur = u.similarShown.toMutableMap()
            if (rowId in cur) {
                cur.remove(rowId)
            } else if (cur.size < MAX_SIMILAR_SHOWN) {
                val used = cur.values.toSet()
                val slot = (0 until MAX_SIMILAR_SHOWN).firstOrNull { it !in used } ?: 0
                cur[rowId] = slot
            } else {
                return@update u.copy(message = "Up to $MAX_SIMILAR_SHOWN similar curves on the graph.")
            }
            u.copy(similarShown = cur)
        }
    }

    fun clearSimilar() = _ui.update { it.copy(similarResult = null, similarShown = emptyMap()) }

    // ---- share, sets, CSV
    fun openShare() {
        scope.launch {
            val s = io { engine.cmpShare() } ?: return@launch
            _ui.update { it.copy(share = s) }
        }
    }

    fun closeShare() = _ui.update { it.copy(share = null) }

    fun importShare(text: String, replace: Boolean) {
        scope.launch {
            _ui.update { it.copy(busy = "Opening the comparison…") }
            val r = io { engine.cmpImportShare(text.trim(), if (replace) "replace" else "add", cap) }
            _ui.update { it.copy(busy = null) }
            if (r != null) {
                applyState(r.state)
                if (r.notes.isNotEmpty()) say(r.notes.joinToString("\n"))
            }
        }
    }

    fun refreshSets() {
        scope.launch {
            val list = io(report = false) { engine.cmpSetsList() } ?: return@launch
            _ui.update { it.copy(sets = list.filter { s -> s.name != LAST_SET_NAME }) }
        }
    }

    fun saveSet(name: String) {
        val clean = name.trim()
        if (clean.isEmpty() || clean == LAST_SET_NAME) return say("Choose another name.")
        scope.launch {
            if (io { engine.cmpSetsSave(clean) } != null) say("Saved “$clean”.")
            refreshSets()
        }
    }

    fun openSet(id: String) {
        scope.launch {
            _ui.update { it.copy(busy = "Opening the saved set…") }
            val r = io { engine.cmpSetsLoad(id, cap) }
            _ui.update { it.copy(busy = null) }
            if (r != null) {
                applyState(r.state)
                if (r.notes.isNotEmpty()) say(r.notes.joinToString("\n"))
            }
        }
    }

    fun deleteSet(id: String) {
        scope.launch {
            val list = io { engine.cmpSetsDelete(id) } ?: return@launch
            _ui.update { it.copy(sets = list.filter { s -> s.name != LAST_SET_NAME }) }
        }
    }

    suspend fun csv(): ExportedFile? = io { engine.cmpCsv() }

    fun say(text: String) = _ui.update { it.copy(message = text) }
    fun messageShown() = _ui.update { it.copy(message = null) }

    private suspend fun <T> io(report: Boolean = true, block: () -> T): T? = withContext(ioDispatcher) {
        try {
            block()
        } catch (e: Exception) {
            if (report) {
                val text = if (isCmpCapRefusal(e.message)) cmpCapMessage(cap) else e.message ?: "Something went wrong."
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
