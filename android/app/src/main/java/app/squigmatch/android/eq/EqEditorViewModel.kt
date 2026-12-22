package app.squigmatch.android.eq

import app.squigmatch.android.AndroidEngine

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.ExportedFile
import app.squigmatch.android.presets.keepStrongest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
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
    /** The band colour scheme (chosen, custom and saved ones); kept between runs. */
    val colours: BandColourState = BandColourState(),
    val message: String? = null,
    /** The message replaced an EQ that had bands: its snackbar offers Undo. */
    val messageUndo: Boolean = false,
)

/**
 * The manual EQ editor's state, kept for the whole run of the app (so leaving the screen keeps the edits).
 *
 * Every change is one undo step, except while a drag is running: [beginEdit] takes one snapshot, the
 * changes in between are not recorded, and [endEdit] drops that snapshot again when nothing changed.
 * The curve maths runs in Kotlin; the text in and out goes through the engine bridge.
 */
class EqEditorViewModel(app: Application) : AndroidViewModel(app) {
    private val eqFile = File(app.filesDir, "manual-eq.json")
    private val coloursFile = File(app.filesDir, "band-colours.json")

    // The EQ and the colour scheme come back as they were when the app last ran (the EQ is also what Restore
    // goes back to, as on the PC).
    private val session = EqSession(loadEqState(eqFile) ?: EqState())

    private val _ui = MutableStateFlow(
        EqEditorUi(
            eq = session.state, canUndo = session.canUndo, canRedo = session.canRedo,
            canRestore = session.canRestore, colours = loadBandColours(coloursFile),
        ),
    )
    val ui: StateFlow<EqEditorUi> = _ui.asStateFlow()

    private var saveJob: Job? = null

    private fun publish() {
        _ui.update {
            it.copy(
                eq = session.state, canUndo = session.canUndo, canRedo = session.canRedo,
                canRestore = session.canRestore, dragging = session.editing,
            )
        }
        if (!session.editing) scheduleSave()
    }

    /** Writes the EQ a moment after the last change (never during a drag). */
    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(SAVE_DELAY_MS)
            val state = session.state
            withContext(Dispatchers.IO) { saveEqState(eqFile, state) }
        }
    }

    override fun onCleared() {
        saveEqState(eqFile, session.state)
        super.onCleared()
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
    fun zeroGains() {
        act { resetAll() }
        say("Reset every band to 0 dB, Q 1.0 and the preamp to 0 dB.")
    }

    /**
     * The full reset (the PC's Reset): the same number of bands, flat peaks spread evenly from 20 Hz to 20 kHz
     * with a matching Q, preamp 0 dB. The caller confirms first; one undo step.
     */
    fun resetAll() {
        val n = session.state.bands.size
        act { fullReset() }
        val q = session.state.bands.firstOrNull()?.let { ", Q ${formatQ(it.q)}" }.orEmpty()
        say("Reset $n ${bandsWord(n)}: flat peaks spread from 20 Hz to 20 kHz$q, preamp 0 dB. Undo brings your settings back.")
    }

    /** No bands, preamp 0 dB (one undo step). */
    fun clearAll() {
        var n = 0
        act { n = clearAll() }
        if (n > 0) say("Cleared $n ${bandsWord(n)}. Undo brings them back.")
    }

    /** A flat band at the typed [text] (Hz, 20 to 20 000). Says why when it cannot. */
    fun insertAtFrequency(text: String): Boolean {
        val fc = parseFrequency(text)
        if (fc == null) {
            say("Type a frequency from ${formatHz(FC_MIN)} to ${formatHz(FC_MAX)} Hz.")
            return false
        }
        if (!session.insertAt(fc.round1())) {
            say(fullMessage())
            return false
        }
        publish()
        return true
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

    /** A flat peak at the lowest empty set point (20, 32, 63 ... 16 000 Hz). */
    fun addBand() {
        if (session.addBand() == AddResult.Full) return say(fullMessage())
        publish()
    }

    /** Removes the highest-numbered band (one undo step). */
    fun removeLastBand() {
        if (session.removeLast()) publish()
    }

    /** A band at [freq] Hz with [gain] dB (double-tap on the graph). */
    fun addAt(freq: Double, gain: Double) {
        if (!session.addAt(freq.round1(), gain.round1())) return say(fullMessage())
        publish()
    }

    /** Removes band [i] (one undo step). */
    fun remove(i: Int) = act { remove(i) }

    fun duplicate(i: Int) {
        if (!session.duplicate(i)) return say(fullMessage())
        publish()
    }

    fun toggleBypass(i: Int) = act { toggleBypass(i) }

    fun sort() = act { sort() }

    fun flatten() = act { flatten() }

    /** Applies EQ Shape bands (either replacing the EQ or adding on top), as a single undo step. */
    fun applyShapeBands(newBands: List<EqBand>, stackOnTop: Boolean, label: String = "EQ shapes") {
        if (newBands.isEmpty()) return
        val replaced = !stackOnTop && session.state.bands.isNotEmpty()
        val combined = if (stackOnTop) {
            (session.state.bands + newBands.map { it.clamped() }).take(MAX_BANDS)
        } else {
            newBands.map { it.clamped() }.take(MAX_BANDS)
        }
        val preamp = if (stackOnTop) session.state.preamp else 0.0
        act {
            load(
                EqState(
                    bands = combined,
                    preamp = preamp.coerceIn(PREAMP_MIN, PREAMP_MAX),
                    selected = if (combined.isEmpty()) -1 else 0,
                ),
            )
        }
        val verb = if (stackOnTop) "Added" else "Applied"
        val note = when {
            !stackOnTop && newBands.size > MAX_BANDS -> " Kept the first $MAX_BANDS bands."
            stackOnTop && combined.size == MAX_BANDS -> " Band limit ($MAX_BANDS) reached."
            else -> ""
        }
        say("$verb $label (${newBands.size} ${bandsWord(newBands.size)}).$note", undo = replaced || stackOnTop)
    }

    fun setFormat(key: String) = _ui.update { it.copy(format = key) }

    private fun fullMessage() = "The EQ holds up to $MAX_BANDS bands."

    // ------------------------------------------------------------------ messages

    fun say(text: String, undo: Boolean = false) = _ui.update { it.copy(message = text, messageUndo = undo) }

    fun consumeMessage() = _ui.update { it.copy(message = null, messageUndo = false) }

    // ------------------------------------------------------------------ engine (load and export)

    /**
     * Replaces the EQ with the one the engine fitted for [kind] ("iem" or "headphone"; an undo step). The fit
     * of either side can be loaded, like the PC's two Load fit entries; with no fit yet it says so.
     */
    fun loadFromFit(kind: String) {
        viewModelScope.launch {
            val doc = bridge { it.eqFromFit(kind) } ?: return@launch
            val noun = fitNoun(kind)
            if (doc.bands.isEmpty()) return@launch say("No $noun fit yet: fit an EQ for $noun first.")
            loadDocument(doc, "Loaded the $noun fit.")
        }
    }

    // ------------------------------------------------------------------ band colours

    /** Chooses the scheme [name] (a built-in, a saved one or Custom). Kept between runs. */
    fun chooseScheme(name: String) = setColours(_ui.value.colours.choose(name))

    /** Custom colours: 2 to 5 '#RRGGBB' stops, low frequencies first. Chooses Custom. */
    fun setCustomColours(stops: List<String>) {
        val next = runCatching { _ui.value.colours.withCustom(stops) }.getOrElse { return say(it.message.orEmpty()) }
        setColours(next)
    }

    /** A random pleasant gradient (never brown) as the Custom colours; shown live, Save colours keeps it. */
    fun randomiseColours() = setCustomColours(randomStops())

    /** Saves the current colours (the chosen scheme's, or the custom ones) as [name] and chooses them. */
    fun saveColours(name: String) {
        val colours = _ui.value.colours
        val next = runCatching { colours.withSaved(name, colours.stopsForEditing()) }
            .getOrElse { return say(it.message.orEmpty()) }
        setColours(next)
        say("Saved the colours as ${next.scheme}.")
    }

    fun deleteScheme(name: String) = setColours(_ui.value.colours.without(name))

    private fun setColours(next: BandColourState) {
        if (next == _ui.value.colours) return
        _ui.update { it.copy(colours = next) }
        viewModelScope.launch(Dispatchers.IO) { saveBandColours(coloursFile, next) }
    }

    /** Replaces the EQ with the one in [text] (Equalizer APO / AutoEQ text). */
    fun paste(text: String) {
        if (text.isBlank()) return say("The clipboard has no EQ text.")
        viewModelScope.launch {
            val doc = bridge { it.eqFromText(text) } ?: return@launch
            loadDocument(doc, "Pasted the EQ.")
        }
    }

    /** Replaces the EQ with the one in a picked file ([name] is the file's name, for the message). */
    fun importFile(name: String, text: String) {
        if (text.isBlank()) return say("$name is empty.")
        viewModelScope.launch {
            val doc = bridge { it.eqFromText(text) } ?: return@launch
            if (doc.bands.isEmpty() && doc.preamp == 0.0) return@launch say("No EQ filters found in $name.")
            loadDocument(doc, "Imported $name.")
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

    /** Saves the last fit of [fitKind] to My Library as a preset, without touching the editor's EQ. */
    fun saveFitAsPreset(fitKind: String, name: String, presetKind: String) {
        viewModelScope.launch {
            val doc = bridge { it.eqFromFit(fitKind) } ?: return@launch
            if (doc.bands.isEmpty()) return@launch say("No ${fitNoun(fitKind)} fit yet: fit an EQ for ${fitNoun(fitKind)} first.")
            val json = Engine.json.encodeToString(EqDocument.serializer(), doc.copy(warnings = emptyList()))
            val saved = bridge { it.presetsSave(name, json, presetKind) } ?: return@launch
            say("Saved ${saved.name} to My Library.")
        }
    }

    private fun loadDocument(doc: EqDocument, message: String) {
        // Replacing an EQ that has bands: the message offers Undo.
        val replaced = session.state.bands.isNotEmpty()
        // Low-pass, high-pass and other shapes (a device may hold them) cannot be edited here: leave them out.
        val editable = doc.bands.filter { it.type in BAND_TYPES }
        val bands = editable.map { it.toBand() }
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
        val left = doc.bands.size - editable.size
        if (left > 0) notes += "$left low-pass, high-pass or other ${bandsWord(left)} can't be edited here and were left out."
        if (bands.size > MAX_BANDS) notes += "Only the first $MAX_BANDS bands were kept."
        say(if (notes.isEmpty()) message else "$message ${notes.joinToString(" ")}", undo = replaced)
    }

    /** The file text for the chosen format, or null (with a message) when the engine could not write it. */
    suspend fun export(format: String): ExportedFile? {
        val json = Engine.json.encodeToString(EqDocument.serializer(), session.state.toDocument())
        return bridge { it.eqExport(json, format) }
    }

    /** Runs an engine call on the IO dispatcher; failures become a message and null. */
    private suspend fun <T> bridge(block: (Engine) -> T): T? = withContext(Dispatchers.IO) {
        try {
            block(AndroidEngine.get(getApplication()))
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

private const val SAVE_DELAY_MS = 500L

private fun bandsWord(n: Int) = if (n == 1) "band" else "bands"

/** "IEM" or "headphone": what the user calls the fit of [kind]. */
fun fitNoun(kind: String): String = if (kind == "headphone") "headphone" else "IEM"
