package app.squigmatch.shared.eq

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.ExportedFile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
    val viewMode: Int = 1, // 0 = Knobs, 1 = Faders, 2 = Table
    // EQ shapes (T2.5)
    val selectedShapes: Set<String> = emptySet(),
    val shapeAmount: Double = 4.0,
    val shapeReverse: Boolean = false,
    val shapeStackOnTop: Boolean = false,
    val deviceBandCap: Int = EQ_MAX_BANDS,
    val deviceShelves: Boolean = true,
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
    initial: SharedEqState = SharedEqState(bands = eqSpreadBands(5), selected = 0),
) {
    private val session = SharedEqSession(initial)
    private val _ui = MutableStateFlow(snapshot(title = "Custom EQ", scheme = "Sunrise"))
    val ui: StateFlow<SharedEqEditorUi> = _ui.asStateFlow()

    private fun snapshot(
        prev: SharedEqEditorUi? = null,
        title: String = prev?.title ?: "Custom EQ",
        scheme: String = prev?.colourScheme ?: "Sunrise",
    ): SharedEqEditorUi {
        val st = session.state
        val dirty = if (session.canRestore) " · edited, not saved" else ""
        val sub = "${st.bands.size} ${if (st.bands.size == 1) "band" else "bands"}$dirty"
        return (prev ?: SharedEqEditorUi()).copy(
            eq = st,
            title = title,
            subtitle = sub,
            canUndo = session.canUndo,
            canRedo = session.canRedo,
            canRestore = session.canRestore,
            dragging = session.editing,
            colourScheme = scheme,
        )
    }

    private fun publish(title: String? = null, scheme: String? = null) {
        _ui.update { snapshot(it, title = title ?: it.title, scheme = scheme ?: it.colourScheme) }
    }

    fun beginEdit() { session.beginEdit(); publish() }
    fun endEdit() { session.endEdit(); publish() }
    fun undo() { session.undo(); publish() }
    fun redo() { session.redo(); publish() }
    fun restore() { session.restore(); publish(); say("Restored EQ as last loaded.") }
    fun resetAll() { session.fullReset(); publish(); say("Reset bands to flat.") }
    fun clearAll() { val n = session.clearAll(); publish(); if (n > 0) say("Cleared $n bands.") }

    fun select(i: Int) { session.select(i); publish() }
    fun edit(i: Int, change: (SharedEqBand) -> SharedEqBand) { session.edit(i, change); publish() }
    fun setPreamp(db: Double) { session.setPreamp(db); publish() }
    fun avoidClipping() { session.avoidClipping(); publish() }
    fun setViewMode(mode: Int) = _ui.update { it.copy(viewMode = mode.coerceIn(0, 2)) }
    fun chooseScheme(name: String) { if (name in EQ_BUILTIN_SCHEMES) publish(scheme = name) }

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
    fun setDeviceLimits(bandCap: Int, shelves: Boolean) = _ui.update { it.copy(deviceBandCap = bandCap, deviceShelves = shelves) }

    fun previewShapeBands(): List<SharedEqBand> {
        val u = _ui.value
        val limits = EqShapeDeviceLimits(shelves = u.deviceShelves, maxBands = u.deviceBandCap)
        return EqShapes.buildBands(u.selectedShapes, u.shapeAmount, u.shapeReverse, limits)
    }

    fun applyShapes() {
        val u = _ui.value
        if (u.selectedShapes.isEmpty()) { say("Pick one or more shapes first."); return }
        val added = previewShapeBands()
        val base = if (u.shapeStackOnTop) session.state.bands else emptyList()
        val combined = (base + added).take(EQ_MAX_BANDS)
        val next = SharedEqState(combined, preamp = 0.0, selected = if (combined.isEmpty()) -1 else 0).avoidClipping()
        session.replaceBands(next)
        publish(title = if (u.shapeStackOnTop) "${u.title} + shapes" else "Shape preset")
        val clippedNote = if (base.size + added.size > EQ_MAX_BANDS) " (capped at $EQ_MAX_BANDS bands)" else ""
        say("Applied ${added.size} shape ${if (added.size == 1) "band" else "bands"}$clippedNote.")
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
        val bands = EqShapes.buildBands(preset.shapes, preset.amount, preset.reverse, EqShapeDeviceLimits(shelves = u.deviceShelves, maxBands = u.deviceBandCap))
        val next = SharedEqState(bands.take(EQ_MAX_BANDS), preamp = 0.0, selected = if (bands.isEmpty()) -1 else 0).avoidClipping()
        session.load(next)
        publish(title = preset.label)
        say("Loaded “${preset.label}” preset.")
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
        scope.launch {
            val doc = io { engine.eqFromText(text) } ?: return@launch
            loadDocument(doc, "Pasted EQ")
        }
    }

    fun importFile(name: String, text: String) {
        if (text.isBlank()) { say("$name is empty."); return }
        scope.launch {
            val doc = io { engine.eqFromText(text) } ?: return@launch
            loadDocument(doc, name)
        }
    }

    suspend fun export(format: String): ExportedFile? {
        val doc = session.state.toDocument()
        val json = Engine.json.encodeToString(EqDocument.serializer(), doc)
        return io { engine.eqExport(json, format) }
    }

    private fun loadDocument(doc: EqDocument, title: String) {
        val editable = doc.bands.filter { it.type in EQ_BAND_TYPES }.take(EQ_MAX_BANDS).map {
            SharedEqBand(it.type, it.fc, it.gain, it.q, it.enabled).clamped()
        }
        val next = SharedEqState(editable, doc.preamp.coerceIn(EQ_PREAMP_MIN, EQ_PREAMP_MAX), if (editable.isEmpty()) -1 else 0)
        session.load(next)
        publish(title = title)
        say("Loaded “$title” (${editable.size} bands).")
    }

    fun say(text: String) = _ui.update { it.copy(message = text) }
    fun consumeMessage() = _ui.update { it.copy(message = null) }

    private suspend fun <T> io(block: () -> T): T? = withContext(ioDispatcher) {
        try { block() } catch (e: Exception) { say(e.message ?: "Something went wrong."); null }
    }
}

fun SharedEqState.toDocument(): EqDocument = EqDocument(
    preamp = preamp,
    bands = bands.map { EqBandDto(it.type, it.fc, it.gain, it.q, it.enabled) },
)
