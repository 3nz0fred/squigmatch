package app.squigmatch.shared.eq

import app.squigmatch.shared.BandColours
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.ExportedFile
import app.squigmatch.shared.Settings
import app.squigmatch.shared.platform.SettingsStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.round

data class SharedEqEditorUi(
    val eq: SharedEqState = SharedEqState(),
    val title: String = "Custom EQ",
    val subtitle: String = "0 bands",
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val canRestore: Boolean = false,
    val dragging: Boolean = false,
    val colourScheme: String = "Sunrise",
    /** Every scheme offered and its stops, in order: the engine's, the built-in ones until it has answered. */
    val colours: Map<String, List<String>> = EQ_BUILTIN_SCHEMES,
    val editingStops: List<String> = emptyList(),
    val viewMode: Int = 1, // 0 = Knobs, 1 = Faders, 2 = Table
    // EQ shapes (T2.5)
    val selectedShapes: Set<String> = emptySet(),
    val shapeAmount: Double = 4.0,
    val shapeReverse: Boolean = false,
    val shapeStackOnTop: Boolean = false,
    /** What the chosen device takes: it bounds the shapes added from here, never the bands already there. */
    val deviceLimits: EqShapeDeviceLimits = EqShapeDeviceLimits(),
    /** The "Avoid clipping" switch: while on, the preamp follows the curve's peak. */
    val autoClip: Boolean = false,
    /** A "Start from" action is the last change: the screen says "Replaced your EQ" and offers Undo. */
    val replaced: Boolean = false,
    /** A Wavelet curve is being fitted: File and Paste wait, and Cancel is offered. */
    val fitting: Boolean = false,
    /** Tone sliders that stay usable until the drag that is going on ends. */
    val heldTones: Set<String> = emptySet(),
    // One-off message
    val message: String? = null,
) {
    val peakDb: Double get() = eq.peakDb()
    val clippingDb: Double get() = eq.clippingOverDb()
}

class SharedEqEditorViewModel(
    private val engine: Engine,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    initial: SharedEqState = eqBlankState(),
    /** Where the EQ and its name are kept between runs (null: nowhere). */
    private val store: SettingsStore? = null,
    /** Where [store] is written, off the window's thread (null: here). */
    private val writer: java.util.concurrent.Executor? = null,
) {
    private val savedText: String? = store?.getString(SAVED_KEY)
    private val saved: SavedEditor? = savedText?.let { text ->
        runCatching { Engine.json.decodeFromString(SavedEditor.serializer(), text) }.getOrNull()
    }
    /** What the store holds or is about to; null after a failed save, so the next change tries again. */
    @Volatile private var lastSaved: String? = savedText
    private val session = SharedEqSession(saved?.state() ?: initial)
    /** What the last "Start from" left; forgotten at the next change. */
    private var replacedBy: SharedEqState? = null
    /** Counts the "Start from" choices: a slow import gives way to a later one. */
    private var starts = 0
    private val _ui = MutableStateFlow(snapshot(scheme = "Sunrise"))

    init { keepDamaged() }
    val ui: StateFlow<SharedEqEditorUi> = _ui.asStateFlow()

    private fun snapshot(
        prev: SharedEqEditorUi? = null,
        scheme: String = prev?.colourScheme ?: "Sunrise",
    ): SharedEqEditorUi {
        val st = session.state
        val dirty = if (session.edited) " · edited, not saved" else ""
        val sub = "${st.bands.size} ${if (st.bands.size == 1) "band" else "bands"}$dirty"
        return (prev ?: SharedEqEditorUi()).copy(
            eq = st,
            title = st.title,
            subtitle = sub,
            canUndo = session.canUndo,
            canRedo = session.canRedo,
            canRestore = session.canRestore,
            dragging = session.editing,
            colourScheme = scheme,
            autoClip = session.autoClip,
            replaced = replacedBy != null,
            heldTones = session.heldTones,
        )
    }

    private fun publish(scheme: String? = null) {
        session.followPeak()
        replacedBy?.let { if (!it.sameContent(session.state) || it.clipBase != session.state.clipBase) replacedBy = null }
        _ui.update { snapshot(it, scheme = scheme ?: it.colourScheme) }
        save()
    }

    /** Kept after every finished change (not at each step of a drag), so closing the window loses nothing. */
    private fun save() {
        val into = store ?: return
        if (session.editing) return
        val text = Engine.json.encodeToString(SavedEditor.serializer(), SavedEditor(session.state.title, session.state.toDocument(), session.autoClip, session.state.clipBase, session.state.layer.toJson()))
        if (text == lastSaved) return
        lastSaved = text
        offThread {
            if (!put(into, SAVED_KEY, text)) {
                lastSaved = null
                say("Your EQ couldn't be saved to settings.json, so it may be lost when SquigMatch closes. Check the disk and the file.")
            }
        }
    }

    private fun offThread(work: () -> Unit) {
        writer?.execute(work) ?: work()
    }

    /** A file another program holds for a moment is tried again; a disk that can't be written never stops the editing. */
    private fun put(into: SettingsStore, key: String, value: String): Boolean {
        for (attempt in 1..3) {
            if (runCatching { into.putString(key, value) }.isSuccess) return true
            if (attempt < 3) Thread.sleep(150)
        }
        return false
    }

    /** Saved text that can't be read is kept under its own key (never over an earlier one) before it is overwritten. */
    private fun keepDamaged() {
        val into = store ?: return
        val text = savedText ?: return
        if (saved != null) return
        val key = generateSequence(1) { it + 1 }.map { if (it == 1) "${SAVED_KEY}_bad" else "${SAVED_KEY}_bad$it" }.first { !into.contains(it) }
        offThread { put(into, key, text) }
    }

    fun beginEdit() { session.beginEdit(); publish() }
    fun endEdit() { session.endEdit(); publish() }
    fun undo() { replacedBy = null; session.undo(); publish() }
    /** For a gesture that makes several changes and should be one undo step: mark before it, fold after it. */
    fun historyMark(): Any? = session.historyMark()
    fun oneStepSince(mark: Any?) { session.foldStepsSince(mark); publish() }
    fun redo() { session.redo(); publish() }
    fun restore() {
        session.restore(); publish()
        say("Restored EQ as last loaded.")
    }
    fun resetAll() { session.fullReset(); publish(); say("Reset bands to flat.") }
    fun clearAll() { val n = session.clearAll(); publish(); if (n > 0) say("Cleared $n bands.") }

    fun select(i: Int) { session.select(i); publish() }
    fun edit(i: Int, change: (SharedEqBand) -> SharedEqBand) { session.edit(i, change); publish() }
    fun setPreamp(db: Double) { session.setPreamp(db); publish() }
    fun setAutoClip(on: Boolean) { session.setAutoClip(on); publish() }
    fun avoidClipping() { session.avoidClipping(); publish() }
    fun setViewMode(mode: Int) = _ui.update { it.copy(viewMode = mode.coerceIn(0, 2)) }
    // ---- band colours (band-colours.json, shared with the PC app)
    /** One colour change at a time, so an earlier answer never lands on a later one. */
    private val colourLock = Mutex()

    fun loadColours() = colourCall { engine.bandColoursGet() }
    fun chooseScheme(name: String) {
        if (name !in _ui.value.colours) return
        _ui.update { it.copy(colourScheme = name) }   // shown at once, also if it can't be saved
        colourCall { engine.bandColoursChoose(name) }
    }
    /** [done] gets null, or why nothing was saved. */
    fun saveScheme(name: String, stops: List<String>, done: (String?) -> Unit) = colourCall(done) { engine.bandColoursSave(name, stops) }
    fun deleteScheme(name: String, done: (String?) -> Unit) = colourCall(done) { engine.bandColoursDelete(name) }

    /** The engine's ramp of [n] colours, or null when it gives none. */
    suspend fun colourRamp(stops: List<String>, n: Int, light: Boolean): List<Long>? = withContext(ioDispatcher) {
        runCatching { engine.bandColoursPreview(stops, n, light).map { 0xFF000000L or it.removePrefix("#").toLong(16) } }
            .getOrNull()?.takeIf { it.size == n }
    }

    private fun colourCall(done: (String?) -> Unit = {}, block: () -> BandColours) {
        scope.launch {
            colourLock.withLock {
                val answer = try {
                    withContext(ioDispatcher) { block() }
                } catch (e: Exception) {
                    val why = e.message ?: "The band colours couldn't be saved."
                    say(why)
                    done(why)
                    return@withLock
                }
                if (answer.names.isNotEmpty()) _ui.update {
                    it.copy(
                        colourScheme = answer.scheme,
                        colours = answer.names.associateWith { n -> answer.stops[n].orEmpty() },
                        editingStops = answer.editing,
                    )
                }
                done(null)
            }
        }
    }

    fun addBand() {
        if (!session.addBand()) say("The EQ holds up to $EQ_MAX_BANDS bands.")
        else publish()
    }

    fun addAt(fc: Double, gain: Double) {
        if (!session.addAt(round(fc * 10.0) / 10.0, round(gain * 10.0) / 10.0)) say("The EQ holds up to $EQ_MAX_BANDS bands.")
        else publish()
    }

    fun removeLastBand() { if (session.removeLast()) publish() }
    fun remove(i: Int) { session.remove(i); publish() }
    fun duplicate(i: Int) { if (!session.duplicate(i)) say("The EQ holds up to $EQ_MAX_BANDS bands.") else publish() }
    fun toggleBypass(i: Int) { session.toggleBypass(i); publish() }
    fun sort() { session.sort(); publish() }
    fun flatten() { session.flatten(); publish() }

    // ---- EQ shapes (T2.5)
    fun toggleShape(id: String) {
        _ui.update { u ->
            val next = u.selectedShapes.toMutableSet()
            if (id in next) next.remove(id) else next.add(id)
            u.copy(selectedShapes = next)
        }
    }

    fun setShapeAmount(db: Double) = _ui.update { it.copy(shapeAmount = db.coerceIn(0.5, 12.0)) }
    fun setShapeReverse(reverse: Boolean) = _ui.update { it.copy(shapeReverse = reverse) }
    fun setShapeStackOnTop(stack: Boolean) = _ui.update { it.copy(shapeStackOnTop = stack) }
    fun setDeviceLimits(limits: EqShapeDeviceLimits) {
        _ui.update { it.copy(deviceLimits = limits) }
        session.setLimits(limits)
        publish()
    }

    // ---- the layer: a shape and tone sliders on top of the own bands (read from ui.eq: layer, layerResult,
    // outputBands, bandsOver, shapeFits, toneFits, canTurnIntoBands). A slider drag goes between beginEdit and endEdit.
    fun chooseShape(id: String) { if (!session.setShape(id)) say(NO_FREE_BANDS) else publish() }
    fun setStrength(percent: Double) { session.setStrength(percent); publish() }
    fun setTone(id: String, value: Double) { if (!session.setTone(id, value)) say(NO_FREE_BANDS) else publish() }
    fun turnIntoBands() { if (!session.turnIntoBands()) say(NO_FREE_BANDS) else publish() }

    /** "Start from": [next] replaces the bands and the layer and becomes the Restore point, as one undo step. */
    private fun startFrom(next: SharedEqState, title: String, avoidClipping: Boolean = false) {
        starts++
        endFit()
        val before = session.state
        val switchOn = avoidClipping && !session.autoClip
        if (switchOn) session.beginEdit()
        session.load(next.copy(title = title))
        if (switchOn) { session.setAutoClip(true); session.endEdit() }
        replacedBy = session.state.takeIf { !it.sameContent(before) }
        publish()
    }

    /** "Start from: Blank" is a new EQ: Avoid clipping is on. The other starts keep the user's switch. */
    fun startBlank() = startFrom(eqBlankState(), "Custom EQ", avoidClipping = true)

    fun previewShapeBands(): List<SharedEqBand> {
        val u = _ui.value
        return EqShapes.buildBands(u.selectedShapes, u.shapeAmount, u.shapeReverse, u.deviceLimits)
    }

    /** How many bands the chosen shapes need, before the device's band count cuts them. */
    fun wantedShapeCount(): Int {
        val u = _ui.value
        return EqShapes.buildBands(u.selectedShapes, u.shapeAmount, u.shapeReverse, u.deviceLimits.copy(maxBands = 0)).size
    }

    /** What the device's band count made of [shapes], to say before the rest of a message ("" when all fitted). */
    private fun cutNote(shapes: Collection<String>, limits: EqShapeDeviceLimits): String {
        val (bands, labels) = EqShapes.leftOut(shapes, limits)
        if (bands == 0) return ""
        val why = if (limits.maxBands < EQ_MAX_BANDS) "the device takes ${limits.maxBands}" else "the EQ holds up to $EQ_MAX_BANDS"
        return "Left out ${labels.joinToString()} ($bands ${if (bands == 1) "band" else "bands"}): $why. "
    }

    fun applyShapes() {
        val u = _ui.value
        if (u.selectedShapes.isEmpty()) { say("Pick one or more shapes first."); return }
        val added = previewShapeBands()
        val base = if (u.shapeStackOnTop) session.state.bands else emptyList()
        val combined = (base + added).take(EQ_MAX_BANDS)
        val next = SharedEqState(combined, preamp = 0.0, selected = if (combined.isEmpty()) -1 else 0).avoidClipping()
        session.replaceBands(next.copy(title = if (u.shapeStackOnTop) "${u.title} + shapes" else "Shape preset"))
        publish()
        val clippedNote = if (base.size + added.size > EQ_MAX_BANDS) " (capped at $EQ_MAX_BANDS bands)" else ""
        val over = if (base.isNotEmpty() && combined.size > u.deviceLimits.maxBands) " The EQ now has ${combined.size} bands; the device takes ${u.deviceLimits.maxBands}." else ""
        say(cutNote(u.selectedShapes, u.deviceLimits) + "Applied ${added.size} shape ${if (added.size == 1) "band" else "bands"}$clippedNote.$over")
    }

    fun applyPreset(preset: EqShapePreset) {
        _ui.update {
            it.copy(
                selectedShapes = preset.shapes.toSet(),
                shapeAmount = preset.amount,
                shapeReverse = preset.reverse,
                shapeStackOnTop = false,
            )
        }
        val u = _ui.value
        val bands = EqShapes.buildBands(preset.shapes, preset.amount, preset.reverse, u.deviceLimits)
        val next = SharedEqState(bands.take(EQ_MAX_BANDS), preamp = 0.0, selected = if (bands.isEmpty()) -1 else 0).avoidClipping()
        session.load(next.copy(title = preset.label))
        publish()
        say(cutNote(preset.shapes, u.deviceLimits) + "Loaded “${preset.label}” preset.")
    }

    // ---- Engine load / export
    fun loadFromFit(kind: String) {
        scope.launch {
            val doc = io { engine.eqFromFit(kind) } ?: return@launch
            val noun = if (kind == "headphone") "headphone" else "IEM"
            if (doc.bands.isEmpty()) { say("No $noun fit yet: fit an EQ first."); return@launch }
            loadDocument(doc, "Loaded from $noun fit")
        }
    }

    fun paste(text: String) {
        if (text.isBlank()) { say("Clipboard has no EQ text."); return }
        readText(text, "Pasted EQ")
    }

    fun importFile(name: String, text: String) {
        if (text.isBlank()) { say("$name is empty."); return }
        readText(text, name)
    }

    /**
     * A Wavelet curve is fitted to bands, which takes a few seconds: a result that arrives after a later "Start from"
     * or after an edit is dropped. A text with nothing in it replaces nothing.
     */
    private fun readText(text: String, title: String) {
        val start = ++starts
        val before = session.state
        // a newer curve ends an older fit inside the engine; anything else has to ask for that
        if (text.contains("graphiceq", ignoreCase = true)) setFitting(true) else endFit()
        scope.launch {
            val doc = io { engine.eqFromText(text) }
            if (start != starts) return@launch
            setFitting(false)
            if (doc == null) return@launch
            if (session.editing || !session.state.sameContent(before)) return@launch say(EQ_CHANGED_MEANWHILE)
            if (doc.bands.isEmpty() && doc.preamp == 0.0) {
                return@launch say(doc.warnings.firstOrNull { it.startsWith("Wavelet") } ?: "No EQ filters found in the text.")
            }
            loadDocument(doc, title)
        }
    }

    /** The "Cancel" beside "Fitting…": the EQ stays as it is. */
    fun cancelFit() { starts++; endFit() }

    private fun setFitting(on: Boolean) = _ui.update { it.copy(fitting = on) }

    private fun endFit() {
        if (!_ui.value.fitting) return
        setFitting(false)
        scope.launch(ioDispatcher) { runCatching { engine.eqFitStop() } }
    }

    suspend fun export(format: String): ExportedFile? {
        val doc = session.state.toOutputDocument()
        val json = Engine.json.encodeToString(EqDocument.serializer(), doc)
        return io { engine.eqExport(json, format) }
    }

    fun loadDocument(doc: EqDocument, title: String) {
        val editable = doc.bands.filter { it.type in EQ_BAND_TYPES }.take(EQ_MAX_BANDS).map {
            SharedEqBand(it.type, it.fc, it.gain, it.q, it.enabled).clamped()
        }
        val next = SharedEqState(editable, doc.preamp.coerceIn(EQ_PREAMP_MIN, EQ_PREAMP_MAX), if (editable.isEmpty()) -1 else 0)
        startFrom(next, title)
        say(loadedMessage("Loaded “$title” (${editable.size} bands).", doc.warnings))
    }

    fun say(text: String) = _ui.update { it.copy(message = text) }
    fun consumeMessage() = _ui.update { it.copy(message = null) }

    private suspend fun <T> io(block: () -> T): T? = withContext(ioDispatcher) {
        try { block() } catch (e: Exception) { say(e.message ?: "Something went wrong."); null }
    }
}

/** The chosen device's limits, from the engine's settings (its band cap, limit bounds and shelf lock). */
fun shapeLimitsFor(s: Settings): EqShapeDeviceLimits {
    fun bound(key: String, end: Int, unknown: Double) = s.limitBounds[key]?.getOrNull(end) ?: unknown
    val device = s.shapeLimits
    val boost = device?.maxBoostDb ?: bound("boost", 1, EQ_GAIN_LIMIT)
    val cut = device?.maxCutDb ?: bound("cut", 0, -EQ_GAIN_LIMIT)
    val minQ = device?.minQ ?: EQ_Q_MIN
    val maxQ = device?.maxQ ?: bound("q", 1, EQ_Q_MAX)
    return EqShapeDeviceLimits(
        shelves = !s.shelvesLocked && "shelves" !in s.locked && device?.shelves != false,
        minFreq = bound("min", 0, EQ_FC_MIN).coerceIn(EQ_FC_MIN, EQ_FC_MAX),
        maxFreq = bound("max", 1, EQ_FC_MAX).coerceIn(EQ_FC_MIN, EQ_FC_MAX),
        maxBoostDb = boost,
        maxCutDb = cut,
        minQ = minQ,
        maxQ = maxQ,
        maxBands = s.bandCap.coerceIn(1, EQ_MAX_BANDS),
        shelfMaxBoostDb = device?.shelfMaxBoostDb ?: boost,
        shelfMaxCutDb = device?.shelfMaxCutDb ?: cut,
        shelfMinQ = device?.shelfMinQ ?: minQ,
        shelfMaxQ = device?.shelfMaxQ ?: maxQ,
    )
}

/** The settings store the PC's editor keeps its EQ in. */
const val EDITOR_STORE = "eq_editor"
private const val SAVED_KEY = "state"

/** Puts [eq] where the editor finds it at its next start, unless [store] holds an EQ already. True when it is there now. */
fun putEditorEq(store: SettingsStore, eq: EqDocument, title: String): Boolean {
    if (store.contains(SAVED_KEY)) return false
    store.putString(SAVED_KEY, Engine.json.encodeToString(SavedEditor.serializer(), SavedEditor(title, eq)))
    return true
}

/** [done] and the engine's notes. How close a fitted Wavelet curve came goes first: a narrow bar cuts the end. */
fun loadedMessage(done: String, notes: List<String>): String =
    (if (notes.firstOrNull()?.startsWith("Wavelet") == true) notes + done else listOf(done) + notes).joinToString(" ")

/** Said when an import arrives after the EQ was edited. */
const val EQ_CHANGED_MEANWHILE = "Not imported: you changed the EQ while it was being read. Import it again to replace your changes."
private const val NO_FREE_BANDS = "No free bands: remove one"

@Serializable
private data class SavedEditor(
    val title: String = "Custom EQ", val eq: EqDocument = EqDocument(), val autoClip: Boolean = false, val clipBase: Double? = null,
    /** Read leniently (see [eqLayerFromJson]): a damaged layer never loses the bands. Missing in older saves. */
    val layer: JsonElement? = null,
) {
    fun state(): SharedEqState {
        val bands = eq.bands.filter { it.type in EQ_BAND_TYPES }.take(EQ_MAX_BANDS)
            .map { SharedEqBand(it.type, it.fc, it.gain, it.q, it.enabled).clamped() }
        val preamp = eq.preamp.coerceIn(EQ_PREAMP_MIN, EQ_PREAMP_MAX)
        return SharedEqState(bands, preamp, if (bands.isEmpty()) -1 else 0, clipBase = if (autoClip) clipBase ?: preamp else null, layer = eqLayerFromJson(layer), title = title).followingPeak()
    }
}

/** The combined result, for everything that leaves the editor. */
fun SharedEqState.toOutputDocument(): EqDocument = EqDocument(
    preamp = preamp,
    bands = outputBands.map { EqBandDto(it.type, it.fc, it.gain, it.q, it.enabled) },
)

/** The user's own bands as they are in the editor. */
fun SharedEqState.toDocument(): EqDocument = EqDocument(
    preamp = preamp,
    bands = bands.map { EqBandDto(it.type, it.fc, it.gain, it.q, it.enabled) },
)
