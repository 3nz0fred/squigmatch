package app.squigmatch.android.eq

import kotlin.math.abs
import kotlin.math.ln

// Pure Kotlin (no Android imports): the editor's history and memory, so it can be unit tested.
// Mirrors squigmatch/ui/eq_editor.py: undo / redo, the "removed bands" stack behind Add band,
// Restore (back to the EQ as last loaded) and Reset (every band flat).

/** Undo / redo depth. */
const val UNDO_STEPS = 100

/** A removed band is not brought back when an existing band sits within this many octaves of it. */
const val COLLIDE_OCTAVES = 1.0 / 6.0

/** How many removed bands are remembered. */
const val REMOVED_MEMORY = 24

/** What [EqSession.addBand] did. */
enum class AddResult { Added, BroughtBack, Full }

private fun octavesBetween(a: Double, b: Double): Double = abs(ln(a / b) / ln(2.0))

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
 * snapshot again when nothing changed. Removed bands are remembered for [addBand].
 */
class EqSession(initial: EqState = EqState()) {
    var state: EqState = initial
        private set

    /** The EQ as last loaded (preset, fit, device, file, app start): what [restore] goes back to. */
    var loaded: EqState = initial
        private set

    private val past = ArrayDeque<EqState>()
    private val future = ArrayDeque<EqState>()
    private val removed = ArrayDeque<EqBand>()
    var editing: Boolean = false
        private set

    val canUndo: Boolean get() = past.isNotEmpty()
    val canRedo: Boolean get() = future.isNotEmpty()
    /** Restore does something only when the EQ differs from the loaded one. */
    val canRestore: Boolean get() = !state.sameContent(loaded)
    val removedCount: Int get() = removed.size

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
     * Adds the band removed last (skipped when its frequency is within 1/6 octave of an existing band, in
     * which case an older one is tried), else a flat peak in the middle of the widest gap. One undo step.
     */
    fun addBand(): AddResult {
        if (state.isFull) return AddResult.Full
        val fcs = state.bands.map { it.fc }
        for (k in removed.indices.reversed()) {
            val r = removed[k]
            if (fcs.all { octavesBetween(r.fc, it) >= COLLIDE_OCTAVES }) {
                removed.removeAt(k)
                commit(state.add(r.fc, r.gain, r.type, r.q).edit(state.bands.size) { it.copy(enabled = r.enabled) })
                return AddResult.BroughtBack
            }
        }
        commit(state.add(state.suggestFrequency()))
        return AddResult.Added
    }

    /** The band that [addBand] would bring back, or null when it would add a new one. */
    fun nextRemoved(): EqBand? {
        val fcs = state.bands.map { it.fc }
        return removed.lastOrNull { r -> fcs.all { octavesBetween(r.fc, it) >= COLLIDE_OCTAVES } }
    }

    fun addAt(freq: Double, gain: Double): Boolean {
        if (state.isFull) return false
        commit(state.add(freq, gain))
        return true
    }

    fun remove(i: Int) {
        val band = state.band(i) ?: return
        removed.addLast(band)
        while (removed.size > REMOVED_MEMORY) removed.removeFirst()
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
     * No bands, preamp 0 dB (one undo step). The cleared bands are remembered so that [addBand] brings them
     * back one at a time, lowest frequency first. Returns how many bands were cleared.
     */
    fun clearAll(): Int {
        val n = state.bands.size
        state.bands.sortedByDescending { it.fc }.forEach { removed.addLast(it) }
        while (removed.size > REMOVED_MEMORY) removed.removeFirst()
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
