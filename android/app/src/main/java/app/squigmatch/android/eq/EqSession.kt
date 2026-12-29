package app.squigmatch.android.eq

import app.squigmatch.shared.eq.EqLayer
import app.squigmatch.shared.eq.EqShapeDeviceLimits

// Pure Kotlin (no Android imports): the editor's history and memory, so it can be unit tested.
// Mirrors squigmatch/ui/eq_editor.py: undo / redo, Add band (set points) and Remove band,
// Restore (back to the EQ as last loaded) and Reset (every band flat).

/** Undo / redo depth. */
const val UNDO_STEPS = 100

/** What [EqSession.addBand] did. */
enum class AddResult { Added, Full }

/** Every band to 0 dB and Q 1.0, preamp 0 dB, no shape or tone; frequencies, band types and bypass stay. */
fun EqState.resetFlat(): EqState = copy(
    bands = bands.map { it.copy(gain = 0.0, q = 1.0) },
    preamp = 0.0,
    layer = EqLayer(),
)

/** True when every band already has 0 dB and Q 1.0 and the preamp is 0. */
val EqState.isFlat: Boolean get() = preamp == 0.0 && layer.isEmpty && bands.all { it.gain == 0.0 && it.q == 1.0 }

/** True when band [i] already has 0 dB and Q 1.0 (also for a bad index). */
fun EqState.bandIsFlat(i: Int): Boolean = band(i)?.let { it.gain == 0.0 && it.q == 1.0 } ?: true

/** Band [i] back to 0 dB and Q 1.0. */
fun EqState.resetBand(i: Int): EqState = edit(i) { it.copy(gain = 0.0, q = 1.0) }

/** An import that has started: which one it is, and the EQ it was to replace. */
class EqImport(val number: Int, val before: EqState)

/** What to do with a finished import: load it, drop it for a later one, or leave the user's edits alone. */
enum class LateImport { Fine, Superseded, Edited }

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
    /**
     * Restore is offered when the bands, the layer or what the user set for the preamp differ from [loaded]. The preamp
     * that follows the peak is left out, so another device alone never offers it.
     */
    val canRestore: Boolean get() = state.bands != loaded.bands || state.layer != loaded.layer ||
        if (autoClip) state.clipBase != ceiling else state.preamp != loaded.preamp

    /** The most "Avoid clipping" may use after Restore: a reopened app has it saved apart from the lowered preamp. */
    private val ceiling: Double get() = loaded.clipBase ?: loaded.preamp

    /** [loaded] with the switch as it is now: on, the preamp follows the peak under [ceiling]. */
    private fun restored(): EqState = loaded.copy(
        clipBase = ceiling.takeIf { autoClip }, limits = state.limits,
        selected = loaded.selected.coerceIn(-1, loaded.bands.lastIndex),
    ).followingPeak()

    // ---- history

    private fun same(a: EqState, b: EqState) = a.sameContent(b) && a.clipBase == b.clipBase

    private fun commit(changed: EqState) {
        val next = changed.followingPeak()   // compared as it will be shown
        if (same(next, state)) {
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
        if (past.isNotEmpty() && same(past.last(), state)) past.removeLast()
    }

    fun undo() {
        if (editing || past.isEmpty()) return
        future.addLast(state)
        state = past.removeLast().within(state.limits)
    }

    fun redo() {
        if (editing || future.isEmpty()) return
        past.addLast(state)
        trim()
        state = future.removeLast().within(state.limits)
    }

    private fun EqState.within(limits: EqShapeDeviceLimits) =
        if (this.limits == limits) this else copy(limits = limits).followingPeak()

    /** Another device (or none): the layer is rebuilt for it. No undo step. */
    fun setLimits(limits: EqShapeDeviceLimits) { state = state.within(limits) }

    // ---- the layer. A shape or slider never moves the Restore point.

    /** False (nothing changed) when its bands don't fit. */
    fun setShape(id: String): Boolean {
        if (!state.core.shapeFits(id)) return false
        commit(state.copy(layer = state.layer.withShape(id)))
        return true
    }

    fun setStrength(percent: Double) = commit(state.copy(layer = state.layer.withStrength(percent)))

    /** False (nothing changed) when the slider's bands don't fit. */
    fun setTone(id: String, value: Double): Boolean {
        // a slider that had its bands when the drag began may cross 0 and come back
        val held = editing && past.last().layer.tone(id) != 0.0
        if (value != 0.0 && !held && !state.core.toneFits(id)) return false
        commit(state.copy(layer = state.layer.withTone(id, value)))
        return true
    }

    /** Every tone slider back to 0 (one undo step); the shape stays. */
    fun resetTones() = commit(state.copy(layer = state.layer.copy(tones = emptyMap())))

    /** The layer copied into ordinary bands (one undo step). False when there is nothing to copy or no room. */
    fun turnIntoBands(): Boolean {
        val core = state.core
        if (!core.canTurnIntoBands) return false
        val next = core.turnIntoBands()
        commit(state.copy(bands = next.bands.map { it.toAppBand() }, layer = EqLayer(), selected = next.selected))
        return true
    }

    // ---- editing

    fun select(i: Int) { state = state.select(i) }

    fun edit(i: Int, change: (EqBand) -> EqBand) = commit(state.edit(i, change))

    /** A typed or dragged preamp turns "Avoid clipping" off. */
    fun setPreamp(value: Double) = commit(state.setPreamp(value).copy(clipBase = null))

    val autoClip: Boolean get() = state.clipBase != null

    /** The "Avoid clipping" switch. Switching it off leaves the preamp where it is. */
    fun setAutoClip(on: Boolean) {
        if (on == autoClip) return
        commit(state.copy(clipBase = if (on) state.preamp else null))
    }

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

    private var imports = 0

    /** A slow import (a Wavelet curve is fitted to bands) asks [check] before it loads. */
    fun startImport(): EqImport = EqImport(++imports, state)

    fun check(import: EqImport): LateImport = when {
        import.number != imports -> LateImport.Superseded
        editing || !state.sameContent(import.before) -> LateImport.Edited
        else -> LateImport.Fine
    }

    /**
     * Replaces the EQ (one undo step) and makes it the one [restore] goes back to. With [clip] on, [next]'s preamp is
     * the most "Avoid clipping" may use. False when nothing changed (so there is nothing to undo).
     */
    fun load(next: EqState, clip: Boolean = autoClip): Boolean {
        imports++
        val before = state
        commit(next.copy(clipBase = next.preamp.takeIf { clip }, limits = state.limits))
        loaded = next.copy(clipBase = null, limits = state.limits)
        return !same(before, state)
    }

    /** Back to the EQ as last loaded; one undo step; does nothing when equal. */
    fun restore() {
        if (canRestore) commit(restored())
    }
}
