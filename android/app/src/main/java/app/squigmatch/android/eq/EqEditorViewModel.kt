package app.squigmatch.android.eq

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.squigmatch.android.Engine
import app.squigmatch.android.EqBandDto
import app.squigmatch.android.EqDocument
import app.squigmatch.android.ExportedFile
import app.squigmatch.android.presets.keepStrongest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.round

/** Export formats the engine writes, in menu order. */
val EQ_FORMATS: List<Pair<String, String>> = listOf(
    "apo" to "Equalizer APO",
    "autoeq" to "AutoEQ",
    "wavelet" to "Wavelet (GraphicEQ)",
)

/** What the editor screen shows. [message] is a one-off line for the snackbar (see [EqEditorViewModel.consumeMessage]). */
data class EqEditorUi(
    val eq: EqState = EqState(),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    /** Restore is possible: the EQ differs from the one last loaded. */
    val canRestore: Boolean = false,
    /** A drag or knob turn is running (slow work, like the clipping search, waits for it to end). */
    val dragging: Boolean = false,
    val format: String = "apo",
    val message: String? = null,
)

/**
 * The manual EQ editor's state, kept for the whole run of the app (so leaving the screen keeps the edits).
 *
 * Every change is one undo step, except while a drag is running: [beginEdit] takes one snapshot, the
 * changes in between are not recorded, and [endEdit] drops that snapshot again when nothing changed.
 * The curve maths runs in Kotlin; the text in and out goes through the engine bridge.
 */
class EqEditorViewModel(app: Application) : AndroidViewModel(app) {
    private val _ui = MutableStateFlow(EqEditorUi())
    val ui: StateFlow<EqEditorUi> = _ui.asStateFlow()

    private val session = EqSession()

    private fun publish() = _ui.update {
        it.copy(
            eq = session.state, canUndo = session.canUndo, canRedo = session.canRedo,
            canRestore = session.canRestore, dragging = session.editing,
        )
    }

    private inline fun act(change: EqSession.() -> Unit) { session.change(); publish() }

    // ------------------------------------------------------------------ history

    /** Starts one undo step for a drag or slider move. Repeated calls before [endEdit] do nothing. */
    fun beginEdit() = act { beginEdit() }

    /** Ends the drag. When nothing changed, its undo step is dropped. */
    fun endEdit() = act { endEdit() }

    fun undo() = act { undo() }

    fun redo() = act { redo() }

    /** Back to the EQ as last loaded (one undo step; does nothing when equal). */
    fun restore() {
        if (!session.canRestore) return
        act { restore() }
        say("Restored the EQ as it was when you loaded it. Undo brings your edits back.")
    }

    /** Every band to 0 dB with Q 1.0 and the preamp to 0 dB (the caller confirms first; one undo step). */
    fun resetAll() {
        act { resetAll() }
        say("Reset every band to 0 dB, Q 1.0 and the preamp to 0 dB.")
    }

    /** One band to 0 dB and Q 1.0 (one undo step). */
    fun resetBand(i: Int) = act { resetBand(i) }

    // ------------------------------------------------------------------ editing

    /** Selects band [i] (or none). Not an undo step. */
    fun select(i: Int) = act { select(i) }

    /** Changes band [i]. One step, unless a drag is running. */
    fun edit(i: Int, change: (EqBand) -> EqBand) = act { edit(i, change) }

    fun setPreamp(value: Double) = act { setPreamp(value) }

    fun avoidClipping() = act { avoidClipping() }

    /** The band removed last comes back at its old values; otherwise a flat band in the widest gap. */
    fun addBand() {
        val back = session.nextRemoved()
        when (session.addBand()) {
            AddResult.Full -> return say(fullMessage())
            AddResult.BroughtBack -> if (back != null) {
                say("Brought back the band you removed: ${shapeName(back.type)}, ${formatHz(back.fc)} Hz, ${formatDb(back.gain)} dB.")
            }
            AddResult.Added -> {}
        }
        publish()
    }

    /** A band at [freq] Hz with [gain] dB (double-tap on the graph). */
    fun addAt(freq: Double, gain: Double) {
        if (!session.addAt(freq.round1(), gain.round1())) return say(fullMessage())
        publish()
    }

    /** Removes band [i]; it is remembered for the next Add band. */
    fun remove(i: Int) = act { remove(i) }

    fun duplicate(i: Int) {
        if (!session.duplicate(i)) return say(fullMessage())
        publish()
    }

    fun toggleBypass(i: Int) = act { toggleBypass(i) }

    fun sort() = act { sort() }

    fun flatten() = act { flatten() }

    fun setFormat(key: String) = _ui.update { it.copy(format = key) }

    private fun fullMessage() = "The EQ holds up to $MAX_BANDS bands."

    // ------------------------------------------------------------------ messages

    fun say(text: String) = _ui.update { it.copy(message = text) }

    fun consumeMessage() = _ui.update { it.copy(message = null) }

    // ------------------------------------------------------------------ engine (load and export)

    /** Replaces the EQ with the one the engine fitted for [kind] (an undo step). */
    fun loadFromFit(kind: String) {
        viewModelScope.launch {
            val doc = bridge { it.eqFromFit(kind) } ?: return@launch
            loadDocument(doc, "Loaded the fitted EQ.")
        }
    }

    /** Replaces the EQ with the one in [text] (Equalizer APO / AutoEQ text). */
    fun paste(text: String) {
        if (text.isBlank()) return say("The clipboard has no EQ text.")
        viewModelScope.launch {
            val doc = bridge { it.eqFromText(text) } ?: return@launch
            loadDocument(doc, "Pasted the EQ.")
        }
    }

    /**
     * Loads a preset's EQ (one undo step). A preset with more bands than the editor holds keeps its
     * [MAX_BANDS] strongest, and the message says how many were dropped. [savedCopy] adds a note that
     * an online preset was copied to My Library on the way.
     */
    fun loadPreset(doc: EqDocument, name: String, savedCopy: Boolean = false) {
        val kept = doc.bands.keepStrongest(MAX_BANDS)
        val message = listOfNotNull(
            "Opened $name.",
            if (kept.size < doc.bands.size) "Kept the $MAX_BANDS strongest of ${doc.bands.size} bands." else null,
            if (savedCopy) "Saved a copy to My Library." else null,
        ).joinToString(" ")
        loadDocument(doc.copy(bands = kept), message)
    }

    /** Saves the current EQ to My Library as a preset named [name] ([kind] "", "iem" or "headphone"). */
    fun saveAsPreset(name: String, kind: String) {
        val json = Engine.json.encodeToString(EqDocument.serializer(), session.state.toDocument())
        viewModelScope.launch {
            val saved = bridge { it.presetsSave(name, json, kind) } ?: return@launch
            say("Saved ${saved.name} to My Library.")
        }
    }

    private fun loadDocument(doc: EqDocument, message: String) {
        val bands = doc.bands.map { it.toBand() }
        val kept = bands.take(MAX_BANDS)
        act {
            load(
                EqState(
                    bands = kept,
                    preamp = doc.preamp.coerceIn(PREAMP_MIN, PREAMP_MAX),
                    selected = if (kept.isEmpty()) -1 else 0,
                ),
            )
        }
        val notes = doc.warnings.toMutableList()
        if (bands.size > MAX_BANDS) notes += "Only the first $MAX_BANDS bands were kept."
        say(if (notes.isEmpty()) message else "$message ${notes.joinToString(" ")}")
    }

    /** The file text for the chosen format, or null (with a message) when the engine could not write it. */
    suspend fun export(format: String): ExportedFile? {
        val json = Engine.json.encodeToString(EqDocument.serializer(), session.state.toDocument())
        return bridge { it.eqExport(json, format) }
    }

    /** Runs an engine call on the IO dispatcher; failures become a message and null. */
    private suspend fun <T> bridge(block: (Engine) -> T): T? = withContext(Dispatchers.IO) {
        try {
            block(Engine.get(getApplication()))
        } catch (e: Engine.EngineError) {
            say(e.message ?: "Something went wrong.")
            null
        } catch (e: Exception) {
            say(e.message ?: "Something went wrong.")
            null
        }
    }
}

// ------------------------------------------------------------------ conversions

private fun EqBandDto.toBand(): EqBand = EqBand(type, fc, gain, q, enabled).clamped()

/** The EQ as the engine's JSON document (warnings are the engine's, so none are sent). */
fun EqState.toDocument(): EqDocument = EqDocument(
    preamp = preamp,
    bands = bands.map { EqBandDto(it.type, it.fc, it.gain, it.q, it.enabled) },
)

private fun Double.round1(): Double = round(this * 10.0) / 10.0
