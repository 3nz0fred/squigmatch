package app.squigmatch.android.eq

// Pure Kotlin (no Android imports): the editor's history and memory, so it can be unit tested.
// Mirrors squigmatch/ui/eq_editor.py: undo / redo, Add band (set points) and Remove band,
// Restore (back to the EQ as last loaded) and Reset (every band flat).

/** Undo / redo depth. */
const val UNDO_STEPS = 100

/** What [EqSession.addBand] did. */
enum class AddResult { Added, Full }

/** Every band to 0 dB and Q 1.0, preamp 0 dB; frequencies, shapes and bypass stay. */
fun EqState.resetFlat(): EqState = copy(
    bands = bands.map { it.copy(gain = 0.0, q = 1.0) },
    preamp = 0.0,
)

/** True when every band already has 0 dB and Q 1.0 and the preamp is 0. */
val EqState.isFlat: Boolean get() = preamp == 0.0 && bands.all { it.gain == 0.0 && it.q == 1.0 }

/** True when band [i] already has 0 dB and Q 1.0 (also for a bad index). */
fun EqState.bandIsFlat(i: Int): Boolean = band(i)?.let { it.gain == 0.0 && it.q == 1.0 } ?: true

/** Band [i] back to 0 dB and Q 1.0. */
fun EqState.resetBand(i: Int): EqState = edit(i) { it.copy(gain = 0.0, q = 1.0) }

/**
 * The editor's EQ with its history. Every change is one undo step, except while a drag is running:
 * [beginEdit] takes one snapshot, the changes in between are not recorded, and [endEdit] drops that
 * snapshot again when nothing changed.
 */
class EqSession(initial: EqState = EqState()) {
    var state: EqState = initial
        private set

    /** The EQ as last loaded (preset, fit, device, file, app start): what [restore] goes back to. */
    var loaded: EqState = initial
        private set

    private val past = ArrayDeque<EqState>()
    private val future = ArrayDeque<EqState>()
    var editing: Boolean = false
        private set

    val canUndo: Boolean get() = past.isNotEmpty()
    val canRedo: Boolean get() = future.isNotEmpty()
    /** Restore does something only when the EQ differs from the loaded one. */
    val canRestore: Boolean get() = !state.sameContent(loaded)

    // ---- history

    private fun commit(next: EqState) {
        if (next.sameContent(state)) {
            state = next
            return
        }
        if (!editing) {
            past.addLast(state)
            trim()
            future.clear()
        }
        state = next
    }

    private fun trim() {
        while (past.size > UNDO_STEPS) past.removeFirst()
    }

    fun beginEdit() {
        if (editing) return
        editing = true
        past.addLast(state)
        trim()
        future.clear()
    }

    fun endEdit() {
        if (!editing) return
        editing = false
        if (past.isNotEmpty() && past.last().sameContent(state)) past.removeLast()
    }

    fun undo() {
        if (editing || past.isEmpty()) return
        future.addLast(state)
        state = past.removeLast()
    }

    fun redo() {
        if (editing || future.isEmpty()) return
        past.addLast(state)
        trim()
        state = future.removeLast()
    }

    // ---- editing

    fun select(i: Int) { state = state.select(i) }

    fun edit(i: Int, change: (EqBand) -> EqBand) = commit(state.edit(i, change))

    fun setPreamp(value: Double) = commit(state.setPreamp(value))

    fun avoidClipping() = commit(state.avoidClipping())

    /**
     * Adds a flat peak (0 dB, Q 1.41) at the lowest set point that has no band within 1/6 octave, in frequency
     * order, and selects it; when every set point is taken, in the middle of the widest gap. One undo step.
     */
    fun addBand(): AddResult {
        if (state.isFull) return AddResult.Full
        val fc = nextSetPoint(state.bands.map { it.fc }) ?: state.suggestFrequency()
        commit(state.insertSorted(fc, q = Q_ONE_OCTAVE))
        return AddResult.Added
    }

    /** Removes the highest-numbered band (the last one). False when there are no bands. One undo step. */
    fun removeLast(): Boolean {
        if (state.bands.isEmpty()) return false
        commit(state.remove(state.bands.lastIndex))
        return true
    }

    fun addAt(freq: Double, gain: Double): Boolean {
        if (state.isFull) return false
        commit(state.add(freq, gain))
        return true
    }

    fun remove(i: Int) {
        if (state.band(i) == null) return
        commit(state.remove(i))
    }

    fun duplicate(i: Int): Boolean {
        if (state.isFull) return false
        commit(state.duplicate(i))
        return true
    }

    fun toggleBypass(i: Int) = commit(state.toggleBypass(i))

    fun sort() = commit(state.sorted())

    fun flatten() = commit(state.flattened())

    fun resetAll() = commit(state.resetFlat())

    /** The full reset: the same number of bands, flat peaks spread across the range, preamp 0 dB. One undo step. */
    fun fullReset() = commit(state.fullReset())

    /**
     * No bands, preamp 0 dB (one undo step). Returns how many bands were cleared.
     */
    fun clearAll(): Int {
        val n = state.bands.size
        commit(state.cleared())
        return n
    }

    /** A flat band at [fc] (appended and selected). False when the EQ is full. One undo step. */
    fun insertAt(fc: Double): Boolean {
        if (state.isFull) return false
        commit(state.add(fc))
        return true
    }

    fun resetBand(i: Int) = commit(state.resetBand(i))

    // ---- loading

    /** Replaces the EQ (one undo step) and makes it the one [restore] goes back to. */
    fun load(next: EqState) {
        commit(next)
        loaded = next
    }

    /** Back to the EQ as last loaded; one undo step; does nothing when equal. */
    fun restore() {
        if (!canRestore) return
        commit(loaded.copy(selected = loaded.selected.coerceIn(-1, loaded.bands.lastIndex)))
    }
}
