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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A curve being downloaded into the comparison. */
data class SharedPendingRow(val key: Long, val title: String, val error: String? = null)

/**
 * A question before a saved set is lost: delete [name], or (with [saveAs]) replace it with the current comparison, or
 * (with [openId] or [shareText]) open another comparison in place of a last one that could not be restored.
 */
data class SetsConfirm(
    val name: String,
    val deleteId: String? = null,
    val saveAs: String? = null,
    val openId: String? = null,
    val shareText: String? = null,
)

/** Shared Compare UI state (both Android and Desktop). */
data class SharedCompareUi(
    val engineGeneration: Int = 0,
    val state: CmpState? = null,
    val render: CmpRender? = null,
    val pending: List<SharedPendingRow> = emptyList(),
    val refPending: Int = 0,
    val refPendingTitles: List<String> = emptyList(),
    val busy: String? = null,
    val setsConfirm: SetsConfirm? = null,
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
    // Find similar
    val similarBaseId: String? = null,
    val similarScope: String = "entire", // "entire" | "band" | "custom"
    val similarRange: String = "10k",
    val similarCustomLoHz: Double = 60.0,
    val similarCustomHiHz: Double = 250.0,
    val similarRigPolicy: String = "same",
    val similarTrebleHalf: Boolean = true,
    val similarFetchOnline: Boolean = true,
    val similarLoading: Boolean = false,
    val similarProgress: SimilarProgressDto = SimilarProgressDto(),
    val similarResult: SimilarResult? = null,
    val similarKind: String? = null,
    /** Curve id -> "iem" | "headphone" for curves added through this session. */
    val curveKinds: Map<String, String> = emptyMap(),
    /** Selected row ids (up to [MAX_SIMILAR_SHOWN]) mapped to stable palette slot 0..9. */
    val similarShown: Map<Int, Int> = emptyMap(),
    /** The curve [similarResult] was searched from (the base picker may have moved on since). */
    val similarResultBaseId: String? = null,
    /** False: the results stay listed but the graph shows only the comparison ("Back to Compare"). */
    val similarOverlay: Boolean = true,
    /** The saved comparison could not be brought back: nothing is saved over it until it is, or a new one is started. */
    val unrestored: Boolean = false,
    // One-off toast/status message
    val message: String? = null,
) {
    val count: Int get() = state?.count ?: 0
    val isEmpty: Boolean get() = count == 0 && pending.isEmpty() && similarResult == null
    val similarLog: List<String> get() = similarProgress.log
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
    private var similarPollJob: Job? = null
    private var nextKey = 0L
    private val retries = mutableMapOf<Long, () -> Unit>()

    fun ensureStarted() {
        if (started) return
        started = true
        val restore = scope.launch { restoreAtStart() }
        restoreJob = restore
        scope.launch {
            restore.join()
            prepareIndex()
        }
    }

    // ---- the comparison outlives a restart of the app and of the engine
    private var restoreJob: Job? = null
    private val restoreLock = Mutex()
    /** What the engine should be holding, kept while bringing it back fails. */
    @Volatile private var pendingReplay: CmpState? = null
    /** A curve joined or left and no save has recorded it yet: the next save does not wait. */
    @Volatile private var membershipUnsaved = false
    /** The user removed or cleared the last curve: only then is "$LAST_SET_NAME" deleted. */
    @Volatile private var userEmptied = false

    /** Every change waits for this: a curve handed over before the tab was opened must not replace the saved ones. */
    private suspend fun restored() {
        ensureStarted()
        restoreJob?.join()
    }

    private suspend fun restoreAtStart() {
        restoreLock.withLock {
            withContext(ioDispatcher) {
                if (!bringBack(null)) keepUnrestored(null, message = null)   // the screen's notice says it
            }
        }
    }

    /**
     * Blocks. The engine was restarted and holds nothing: puts the comparison on screen back into it. Runs on the thread
     * of the call that found the engine gone, before that call (and any other) reaches the new one.
     */
    fun onEngineRestart() {
        reloadLists()
        if (!started) return
        _ui.update { it.copy(engineGeneration = it.engineGeneration + 1) }
        val u = _ui.value
        val memory = if (u.unrestored) pendingReplay else u.state
        val late = !u.unrestored && membershipUnsaved
        if (!bringBack(memory)) {
            keepUnrestored(
                memory,
                "The engine restarted and your comparison could not be restored. It is still saved." +
                    if (late) " Changes made just before the restart may not be in it." else "",
            )
        }
    }

    /**
     * Blocks. The new engine has no index and no target list: what Compare was using is loaded again, so the ids on
     * screen mean something to it. What fails is marked as not loaded, to be asked for again.
     */
    private fun reloadLists() {
        val u = _ui.value
        val kinds = buildSet {
            if (u.indexReady) add(u.addKind)
            addAll(u.curveKinds.values)
            if (u.similarResult != null) u.similarKind?.let { add(it) }
        }
        for (kind in kinds) {
            val ok = runCatching { engine.loadIndex(kind) }.isSuccess
            if (!ok && kind == u.addKind) _ui.update { it.copy(indexReady = false) }
        }
        if (u.targets != null) {
            val list = runCatching { engine.targetCurves(u.addKind) }.getOrNull()
            _ui.update { if (it.addKind == u.addKind) it.copy(targets = list) else it }
        }
    }

    /** Tries once more to bring the saved comparison back; what has been added since stays with it. */
    fun retryRestore() {
        scope.launch {
            restoreLock.withLock {
                val ok = withContext(ioDispatcher) { !_ui.value.unrestored || bringBack(pendingReplay) }
                if (ok) scheduleSave() else say("Your comparison still could not be restored.")
            }
        }
    }

    /** The user gives the saved comparison up: what is added from now on is saved in its place. */
    fun startNewComparison() {
        forgetUnrestored()
        scheduleSave()
    }

    private fun forgetUnrestored() {
        pendingReplay = null
        _ui.update { it.copy(unrestored = false) }
    }

    /** The engine holds nothing now; [memory] is what a later try puts back, the other curves on screen are gone. */
    private fun keepUnrestored(memory: CmpState?, message: String?) {
        pendingReplay = memory?.takeUnless { it.holdsNothing() }
        val kept = pendingReplay?.all().orEmpty().map { it.id }.toSet()
        val gone = _ui.value.state?.all().orEmpty().filterNot { it.id in kept }.map { it.title() }
        val lost = if (gone.isEmpty()) "" else " Not saved, and gone: ${gone.joinToString(", ")}. Add them again."
        _ui.update {
            val empty = it.state?.copy(curves = emptyList(), references = emptyList(), count = 0, baselineId = null)
            it.copy(state = empty, render = null, unrestored = true, restoring = false, busy = null, message = message?.plus(lost) ?: it.message)
        }
    }

    private fun CmpState.holdsNothing() = curves.isEmpty() && references.isEmpty()
    private fun CmpState.all() = curves + references

    /**
     * Blocks. Loads "$LAST_SET_NAME" into the engine and puts [memory] (what was on screen) on top: its settings, its
     * removals, and the names of curves that did not come back. Curves added since a failed restore are added to it.
     * False when the engine could not do it.
     */
    private fun bringBack(memory: CmpState?): Boolean = try {
        var now = engine.cmpGet(cap)
        var notes = emptyList<String>()
        // loading the set replaces what the engine holds: curves added since a failed restore are carried over
        val added = if (_ui.value.unrestored && !now.holdsNothing()) runCatching { engine.cmpShare().code }.getOrNull() else null
        // an engine that already holds a comparison (the app's screen was rebuilt) is left as it is
        val wanted = if (memory != null) !memory.holdsNothing() else now.holdsNothing() || _ui.value.unrestored
        if (wanted) {
            val last = engine.cmpSetsList().firstOrNull { it.name == LAST_SET_NAME }
            if (last != null) {
                _ui.update { it.copy(restoring = true, busy = "Restoring your last comparison\u2026") }
                val loaded = engine.cmpSetsLoad(last.id, cap)
                now = loaded.state
                notes = loaded.notes
            }
        }
        val shown = _ui.value.state
        if (memory != null) {
            now = replay(memory, now)
            // by name from what was on screen, which also covers what was never saved
            notes = notes.filterNot { it.endsWith("is not in the saved set.") }
        }
        if (added != null) {
            runCatching { engine.cmpImportShare(added, "add", cap) }   // what does not fit is named below
            now = engine.cmpGet(cap)
        }
        val lost = (memory?.all().orEmpty() + shown?.all().orEmpty()).distinctBy { it.id }.filterNot { c ->
            now.all().any { it.id == c.id || (c.kind != "local" && it.kind == c.kind && it.title() == c.title()) }
        }
        val (files, others) = lost.partition { it.kind == "local" }
        fun names(of: List<CmpCurve>) = of.joinToString(", ") { it.title() }
        notes = listOfNotNull(
            files.takeIf { it.isNotEmpty() }?.let { "Not restored: ${names(it)}. Add them again; saved comparisons do not keep your own files." },
            others.takeIf { it.isNotEmpty() }?.let { "Not restored: ${names(it)}. They had not been saved yet; add them again." },
        ) + notes
        forgetUnrestored()
        _ui.update { it.copy(restoring = false, busy = null) }
        show(now)
        if (notes.isNotEmpty()) say(notes.joinToString("\n"))
        true
    } catch (e: Exception) {
        _ui.update { it.copy(restoring = false, busy = null) }
        false
    }

    /** The engine's [now], made to match [memory]: curves removed since the last save, and every setting. */
    private fun replay(memory: CmpState, now: CmpState): CmpState {
        var state = now
        val keep = (memory.curves + memory.references).map { it.id }.toSet()
        for (c in now.curves + now.references) if (c.id !in keep) state = engine.cmpRemove(c.id, cap)
        fun edits(wanted: List<CmpCurve>, there: List<CmpCurve>, pins: Boolean): JsonObject {
            val ids = there.map { it.id }.toSet()
            return JsonObject(wanted.filter { it.id in ids }.associate { c ->
                c.id to JsonObject(buildMap {
                    if (c.colour.isNotBlank()) put("colour", JsonPrimitive(c.colour))
                    if (c.label.isNotBlank()) put("label", JsonPrimitive(c.label))
                    put("offset_db", JsonPrimitive(c.offsetDb))
                    put("hidden", JsonPrimitive(c.hidden))
                    if (pins) put("pinned", JsonPrimitive(c.pinned))
                })
            })
        }
        val patch = buildMap {
            put("norm", JsonObject(mapOf(
                "mode" to JsonPrimitive(memory.norm.mode), "hz" to JsonPrimitive(memory.norm.hz), "phon" to JsonPrimitive(memory.norm.phon),
            )))
            put("smoothing_oct", JsonPrimitive(memory.smoothingOct))
            put("channel", JsonPrimitive(memory.channel))
            put("tilt", JsonObject(mapOf(
                "tilt_db_oct" to JsonPrimitive(memory.tilt.tiltDbOct), "bass_db" to JsonPrimitive(memory.tilt.bassDb),
                "treble_db" to JsonPrimitive(memory.tilt.trebleDb), "ear_db" to JsonPrimitive(memory.tilt.earDb),
            )))
            val baseline = memory.baselineId
            if (baseline == null) put("baseline_id", JsonNull)
            else if (state.curve(baseline) != null) put("baseline_id", JsonPrimitive(baseline))
            put("curves", edits(memory.curves, state.curves, pins = true))
            put("references", edits(memory.references, state.references, pins = false))
        }
        return engine.cmpSet(JsonObject(patch).toString(), cap)
    }

    private fun scheduleSave() {
        if (_ui.value.unrestored) return
        saveJob?.cancel()
        saveJob = scope.launch {
            if (!membershipUnsaved) delay(SAVE_DELAY_MS)
            io(report = false) {
                engine.cmpGet(cap)   // a restarted engine gets the comparison back here, before anything is saved over it
                val state = _ui.value.state
                if (_ui.value.unrestored || state == null) return@io
                membershipUnsaved = false
                if (!state.holdsNothing()) engine.cmpSetsSave(LAST_SET_NAME)
                else if (userEmptied) engine.cmpSetsList().firstOrNull { it.name == LAST_SET_NAME }?.let { engine.cmpSetsDelete(it.id) }
            }
        }
    }

    /** Puts [state] on screen and redraws it. Blocks. */
    private fun show(state: CmpState) {
        _ui.update { u ->
            val validBase = u.similarBaseId?.takeIf { id -> state.curves.any { it.id == id } }
                ?: state.curves.firstOrNull { !it.isTarget && it.loaded }?.id
            u.copy(state = state, similarBaseId = validBase)
        }
        runCatching { engine.cmpRender(RENDER_POINTS, cap) }.onSuccess { render -> _ui.update { it.copy(render = render) } }
    }

    /** [userRemoved]: the change is the user's own remove or clear. */
    private suspend fun applyState(state: CmpState, save: Boolean = true, userRemoved: Boolean = false) {
        fun ids(s: CmpState?) = s?.let { (it.curves + it.references).map { c -> c.id }.toSet() }.orEmpty()
        val changed = ids(_ui.value.state) != ids(state)
        withContext(ioDispatcher) { show(state) }
        if (!state.holdsNothing()) userEmptied = false else if (userRemoved) userEmptied = true
        if (save) {
            if (changed) membershipUnsaved = true
            scheduleSave()
        }
    }

    private fun mutate(userRemoved: Boolean = false, block: (Engine) -> CmpState) {
        scope.launch {
            restored()
            val s = io { block(engine) } ?: return@launch
            applyState(s, userRemoved = userRemoved)
        }
    }

    /** Before an add: when nothing has been added since a restore failed, it is tried once more first. */
    private suspend fun readyToAdd() {
        restored()
        restoreLock.withLock {
            val u = _ui.value
            if (u.unrestored && u.state?.holdsNothing() != false) withContext(ioDispatcher) { bringBack(pendingReplay) }
        }
    }

    // ---- settings & curves
    fun setVariant(id: String, variant: Int) = mutate { it.cmpSetVariant(id, variant, cap) }
    internal val converterEngine get() = engine
    fun patch(json: String) = mutate { it.cmpSet(json, cap) }
    fun setHidden(id: String, hidden: Boolean) = patch(cmpHiddenPatch(id, hidden))
    fun setPinned(id: String, pinned: Boolean) = patch(cmpPinnedPatch(id, pinned))
    fun setColour(id: String, colour: String) = patch(cmpColourPatch(id, colour))
    fun setOffset(id: String, db: Double) = patch(cmpOffsetPatch(id, db))
    fun setBaseline(id: String?) = patch(cmpBaselinePatch(id))
    fun setSmoothing(oct: Double) = patch(cmpSmoothingPatch(oct))
    fun setChannel(channel: String) = patch(cmpChannelPatch(channel))
    fun setNorm(mode: String, value: Double? = null) = patch(cmpNormPatch(mode, value))
    fun remove(id: String) = mutate(userRemoved = true) { it.cmpRemove(id, cap) }
    fun clear(keepPinned: Boolean = true) {
        _ui.update { it.copy(similarResult = null, similarShown = emptyMap()) }
        mutate(userRemoved = true) { it.cmpClear(keepPinned, cap) }
    }

    // ---- references, tilt & converter
    fun refPatch(json: String) = mutate { it.cmpRefSet(json, cap) }
    fun setRefHidden(id: String, hidden: Boolean) = refPatch(cmpRefHiddenPatch(id, hidden))
    fun setTilt(key: String, value: Double) = refPatch(cmpTiltPatch(key, value))
    fun resetTilt() = refPatch(cmpTiltResetPatch())
    fun removeReference(id: String) = mutate(userRemoved = true) { it.cmpRefRemove(id, cap) }

    fun addReferenceTarget(kind: String, curve: CurveEntry) {
        if (cmpReferencesFull(_ui.value.state, _ui.value.refPending)) return say(cmpReferenceCapMessage())
        _ui.update { it.copy(refPending = it.refPending + 1, refPendingTitles = it.refPendingTitles + curve.name.ifBlank { curve.label }) }
        scope.launch {
            readyToAdd()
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
    private fun addPending(title: String, onAdded: ((CmpState) -> Unit)? = null, call: (Engine) -> CmpState) {
        val state = _ui.value.state
        if (state != null && cmpAtCap(state.count + _ui.value.pending.count { it.error == null }, cap)) {
            return say(cmpCapMessage(cap))
        }
        val key = nextKey++
        val run = {
            _ui.update { u -> u.copy(pending = u.pending.map { if (it.key == key) it.copy(error = null) else it }) }
            scope.launch {
                readyToAdd()
                val result = withContext(ioDispatcher) { runCatching { call(engine) } }
                result.onSuccess { s ->
                    retries.remove(key)
                    _ui.update { u -> u.copy(pending = u.pending.filterNot { it.key == key }) }
                    onAdded?.invoke(s)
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

    fun addEntry(kind: String, id: Int, variant: Int, title: String, colour: String? = null) {
        val before = _ui.value.state?.curves?.map { it.id }?.toSet().orEmpty()
        addPending(title, onAdded = { s ->
            val addedIds = s.curves.map { it.id }.filterNot { it in before }
            if (addedIds.isNotEmpty()) {
                _ui.update { u -> u.copy(curveKinds = u.curveKinds + addedIds.associateWith { kind }) }
                if (colour != null) addedIds.forEach { setColour(it, colour) }
            }
        }) { it.cmpAdd(kind, id, variant, cap) }
    }

    fun addTarget(kind: String, curve: CurveEntry) =
        addPending(curve.name.ifBlank { curve.label }) { it.cmpAddTarget(curve.id, kind, cap) }

    fun addTargetRef(kind: String, ref: CurveRef) =
        addPending(ref.name) { it.cmpAddTarget(Engine.json.encodeToString(CurveRef.serializer(), ref), kind, cap) }

    fun importFiles(results: List<app.squigmatch.shared.platform.OpenResult<app.squigmatch.shared.platform.PickedText>>) {
        if (results.isEmpty()) return
        scope.launch {
            readyToAdd()
            val errors = mutableListOf<String>()
            for (result in results) when (result) {
                is app.squigmatch.shared.platform.OpenResult.Picked -> {
                    val file = result.value
                    try {
                        val state = withContext(ioDispatcher) { engine.cmpAddLocal(file.name.substringBeforeLast('.'), file.text, cap) }
                        applyState(state)
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { errors += "${file.name}: ${e.message}" }
                }
                is app.squigmatch.shared.platform.OpenResult.Failed -> errors += result.message
                else -> Unit
            }
            if (errors.isNotEmpty()) say(errors.joinToString("\n"))
        }
    }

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
            if (!_ui.value.indexReady) return@launch prepareIndex()   // it searches again once loaded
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

    // ---- Find similar
    fun setSimilarBase(curveId: String) = _ui.update { it.copy(similarBaseId = curveId) }
    fun setSimilarScope(scope: String) = _ui.update { u ->
        val nextRange = when (scope) {
            "entire" -> if (SIMILAR_ENTIRE_RANGES.any { it.first == u.similarRange }) u.similarRange else "10k"
            "band" -> if (SIMILAR_BAND_RANGES.any { it.first == u.similarRange }) u.similarRange else "bass"
            else -> u.similarRange
        }
        u.copy(similarScope = scope, similarRange = nextRange)
    }
    fun setSimilarRange(rangeKey: String) = _ui.update { u ->
        val nextScope = when {
            SIMILAR_ENTIRE_RANGES.any { it.first == rangeKey } -> "entire"
            SIMILAR_BAND_RANGES.any { it.first == rangeKey } -> "band"
            else -> u.similarScope
        }
        u.copy(similarRange = rangeKey, similarScope = nextScope)
    }
    fun setSimilarCustomRange(loHz: Double, hiHz: Double) = _ui.update { u ->
        val lo = loHz.coerceIn(20.0, 19999.0)
        val hi = hiHz.coerceIn(lo + 1.0, 20000.0)
        u.copy(similarScope = "custom", similarCustomLoHz = lo, similarCustomHiHz = hi)
    }
    fun setSimilarRigPolicy(policy: String) = _ui.update { it.copy(similarRigPolicy = policy) }
    fun setSimilarTrebleHalf(enabled: Boolean) = _ui.update { it.copy(similarTrebleHalf = enabled) }
    fun setSimilarFetchOnline(enabled: Boolean) = _ui.update { it.copy(similarFetchOnline = enabled) }

    fun stopFindSimilar() {
        if (!_ui.value.similarLoading) return
        _ui.update { u ->
            u.copy(
                similarProgress = u.similarProgress.copy(
                    stage = "Stopping…",
                    log = (u.similarProgress.log + "Stopping…").takeLast(60),
                ),
            )
        }
        scope.launch { io(report = false) { engine.findSimilarStop() } }
    }

    fun findSimilar() {
        val u = _ui.value
        val baseId = u.similarBaseId ?: u.state?.curves?.firstOrNull { !it.isTarget && it.loaded }?.id
        if (baseId == null) { say("Add a measurement curve first to find similar ones."); return }
        val baseKind = u.curveKinds[baseId] ?: u.addKind
        val isCustom = u.similarScope == "custom"
        val loHz = if (isCustom) u.similarCustomLoHz else null
        val hiHz = if (isCustom) u.similarCustomHiHz else null
        val rangeKey = if (isCustom) "custom" else u.similarRange

        similarPollJob?.cancel()
        _ui.update {
            it.copy(
                similarLoading = true,
                similarBaseId = baseId,
                similarKind = baseKind,
                similarProgress = SimilarProgressDto(running = true, fraction = 0.0, stage = "Starting…", log = listOf("Starting similarity search…")),
            )
        }
        similarPollJob = scope.launch {
            while (_ui.value.similarLoading) {
                val p = io(report = false) { engine.findSimilarProgress() }
                if (p != null && _ui.value.similarLoading) {
                    _ui.update { cur -> cur.copy(similarProgress = p) }
                }
                delay(200)
            }
        }
        scope.launch {
            val res = try {
                io {
                    engine.findSimilar(
                        kind = baseKind,
                        curveId = baseId,
                        n = 25,
                        rangeKey = rangeKey,
                        rigPolicy = u.similarRigPolicy,
                        trebleHalf = u.similarTrebleHalf,
                        loHz = loHz,
                        hiHz = hiHz,
                        fetchOnline = u.similarFetchOnline,
                    )
                }
            } finally {
                similarPollJob?.cancel()
                similarPollJob = null
            }
            val finalProg = io(report = false) { engine.findSimilarProgress() }
            if (res != null) {
                val initial = res.similar.take(5).mapIndexed { i, row -> row.id to i }.toMap()
                _ui.update {
                    it.copy(
                        similarLoading = false,
                        similarResult = res,
                        similarShown = initial,
                        similarResultBaseId = baseId,
                        similarOverlay = true,
                        similarProgress = (finalProg ?: it.similarProgress).copy(running = false, fraction = if (res.stopped) it.similarProgress.fraction else 1.0),
                    )
                }
                if (res.note.isNotBlank()) say(res.note)
            } else {
                _ui.update {
                    it.copy(
                        similarLoading = false,
                        similarProgress = (finalProg ?: it.similarProgress).copy(running = false),
                    )
                }
            }
        }
    }

    /** [colour] is the one the row is drawn in among the results: the added curve keeps it. */
    fun useSimilarAsTarget(row: SimilarRow, colour: String? = null, onUseInMatch: (curveId: String, side: String) -> Unit) {
        val kind = _ui.value.similarKind ?: _ui.value.addKind
        val beforeIds = _ui.value.state?.curves?.map { it.id }?.toSet().orEmpty()
        scope.launch {
            readyToAdd()
            val state = io { engine.cmpAdd(kind, row.id, row.variant, cap) } ?: return@launch
            val matched = state.curves.firstOrNull { it.id !in beforeIds }
                ?: state.curves.lastOrNull {
                    !it.isTarget && it.model.equals(row.model, ignoreCase = true) &&
                        (row.reviewer.isBlank() || it.reviewer.equals(row.reviewer, ignoreCase = true))
                }
                ?: state.curves.firstOrNull { !it.isTarget && it.model.equals(row.model, ignoreCase = true) }
            if (matched != null) {
                _ui.update { u -> u.copy(curveKinds = u.curveKinds + (matched.id to kind)) }
            }
            applyState(state)
            if (matched != null && colour != null && matched.id !in beforeIds) setColour(matched.id, colour)
            if (matched != null) {
                onUseInMatch(matched.id, "target")
            } else {
                say("Added ${row.model} to Compare.")
            }
        }
    }

    fun addSimilarToCompare(row: SimilarRow, colour: String? = null) {
        val kind = _ui.value.similarKind ?: _ui.value.addKind
        addEntry(kind, row.id, row.variant, row.model, colour)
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
            u.copy(similarShown = cur, similarOverlay = true)
        }
    }

    fun setSimilarOverlay(on: Boolean) = _ui.update { it.copy(similarOverlay = on) }

    /** The squig.link address of the comparison, to copy; says why when there is none. */
    fun squigLink(copy: (String) -> Unit) {
        scope.launch {
            val link = io { engine.cmpShare() }?.squigLink
            if (link == null) say("No squig.link for this comparison: it needs every measurement from one site. Use the sm2 code.")
            else { copy(link); say("squig.link copied.") }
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
            if (replace) restored() else readyToAdd()
            if (replace && _ui.value.unrestored) askReplaceLast(SetsConfirm(LAST_SET_NAME, shareText = text))
            else loadShare(text, replace)
        }
    }

    private suspend fun loadShare(text: String, replace: Boolean) {
        _ui.update { it.copy(busy = "Opening the comparison…") }
        val r = io { engine.cmpImportShare(text.trim(), if (replace) "replace" else "add", cap) }
        _ui.update { it.copy(busy = null) }
        if (r != null) {
            if (replace) forgetUnrestored()
            applyState(r.state)
            if (r.notes.isNotEmpty()) say(r.notes.joinToString("\n"))
        }
    }

    private fun askReplaceLast(ask: SetsConfirm) = _ui.update { it.copy(setsConfirm = ask) }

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
            val sets = io(report = false) { engine.cmpSetsList() }
                ?: return@launch say("Couldn't check your saved sets, so nothing was saved. Try again.")
            val old = sets.firstOrNull { it.name.equals(clean, ignoreCase = true) }
            if (old != null) _ui.update { it.copy(setsConfirm = SetsConfirm(old.name, saveAs = clean)) }
            else save(clean)
        }
    }

    private suspend fun save(name: String) {
        if (io { engine.cmpSetsSave(name) } != null) say("Saved “$name”.")
        refreshSets()
    }

    fun askDeleteSet(id: String) {
        val set = _ui.value.sets.firstOrNull { it.id == id } ?: return
        _ui.update { it.copy(setsConfirm = SetsConfirm(set.name, deleteId = id)) }
    }

    fun cancelSetsConfirm() = _ui.update { it.copy(setsConfirm = null) }

    fun confirmSets() {
        val ask = _ui.value.setsConfirm ?: return
        cancelSetsConfirm()
        when {
            ask.deleteId != null -> deleteSet(ask.deleteId)
            ask.saveAs != null -> scope.launch { save(ask.saveAs) }
            ask.openId != null -> scope.launch { loadSet(ask.openId) }
            ask.shareText != null -> scope.launch { loadShare(ask.shareText, replace = true) }
        }
    }

    fun openSet(id: String) {
        scope.launch {
            restored()
            if (_ui.value.unrestored) askReplaceLast(SetsConfirm(LAST_SET_NAME, openId = id))
            else loadSet(id)
        }
    }

    private suspend fun loadSet(id: String) {
        _ui.update { it.copy(busy = "Opening the saved set…") }
        val r = io { engine.cmpSetsLoad(id, cap) }
        _ui.update { it.copy(busy = null) }
        if (r != null) {
            forgetUnrestored()
            applyState(r.state)
            if (r.notes.isNotEmpty()) say(r.notes.joinToString("\n"))
        }
    }

    private fun deleteSet(id: String) {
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
