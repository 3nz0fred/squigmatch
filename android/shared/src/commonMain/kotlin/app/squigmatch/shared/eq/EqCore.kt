package app.squigmatch.shared.eq

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

// Pure Kotlin (no Android imports): parametric EQ model, RBJ biquad maths (48 kHz, matching squigmatch/dsp.py),
// undo/redo session history, and band colour ramps.

const val EQ_FS = 48_000.0
/** A layered EQ gets a preamp that holds at each of these rates: near the top the curves differ between them. */
private val EQ_PEAK_RATES = listOf(44_100.0, EQ_FS, 96_000.0)
const val EQ_MAX_BANDS = 12
const val EQ_FC_MIN = 20.0
const val EQ_FC_MAX = 20_000.0
const val EQ_GAIN_LIMIT = 30.0
const val EQ_Q_MIN = 0.1
const val EQ_Q_MAX = 30.0
const val EQ_PREAMP_MIN = -30.0
const val EQ_PREAMP_MAX = 12.0
const val EQ_UNDO_STEPS = 100

val EQ_BAND_TYPES = listOf("PK", "LSC", "HSC")

val EQ_SET_POINTS: List<Double> = listOf(
    20.0, 32.0, 63.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 12000.0, 16000.0,
)
private const val COLLIDE_OCTAVES = 1.0 / 6.0
val EQ_Q_ONE_OCTAVE: Double = sqrt(2.0)

val EQ_BUILTIN_SCHEMES: Map<String, List<String>> = linkedMapOf(
    "Sunrise" to listOf("#5B3FD6", "#C026D3", "#FF4D8D", "#FF7A45", "#FFC93C"),
    "Spectrum" to listOf("#FF6B6B", "#FF9F43", "#FECA57", "#A3E635", "#34D399", "#22D3EE", "#60A5FA", "#818CF8", "#C084FC", "#F472B6"),
    "Ocean" to listOf("#1D4ED8", "#0284C7", "#06B6D4", "#14B8A6", "#6EE7B7"),
    "Sunset" to listOf("#7C3AED", "#DB2777", "#F43F5E", "#F97316", "#FACC15"),
    "Aurora" to listOf("#7C3AED", "#3B82F6", "#06B6D4", "#10B981", "#A3E635"),
    "Ember" to listOf("#B91C1C", "#EA580C", "#F59E0B", "#FDE047"),
    "Orchid" to listOf("#9333EA", "#C026D3", "#EC4899", "#FDA4AF"),
    "Mono accent" to listOf("#0A84FF"),
)

fun eqShapeName(type: String): String = when (type) {
    "LSC" -> "Low shelf"
    "HSC" -> "High shelf"
    else -> "Peak"
}

data class SharedEqBand(
    val type: String = "PK",
    val fc: Double = 1000.0,
    val gain: Double = 0.0,
    val q: Double = 1.0,
    val enabled: Boolean = true,
) {
    fun clamped(): SharedEqBand = copy(
        type = if (type in EQ_BAND_TYPES) type else "PK",
        fc = fc.coerceIn(EQ_FC_MIN, EQ_FC_MAX),
        gain = gain.coerceIn(-EQ_GAIN_LIMIT, EQ_GAIN_LIMIT),
        q = q.coerceIn(EQ_Q_MIN, EQ_Q_MAX),
    )
}

data class SharedEqState(
    val bands: List<SharedEqBand> = emptyList(),
    val preamp: Double = 0.0,
    val selected: Int = -1,
    /**
     * Set while the "Avoid clipping" switch is on: the preamp in force when it was switched on (or when an EQ was loaded
     * with it on). The preamp may then go below it to stop clipping, never above. Null: the switch is off.
     */
    val clipBase: Double? = null,
    /** The shape and tone sliders on top of [bands]. */
    val layer: EqLayer = EqLayer(),
    /** What the chosen device takes: the layer is built within it. Not part of the EQ (undo and saving leave it out). */
    val limits: EqShapeDeviceLimits = EqShapeDeviceLimits(),
    /** The EQ's name. It goes with undo, redo and Restore; on its own it is not a change to the EQ. */
    val title: String = "Custom EQ",
) {
    /** The layer as bands, with whether it is approximate or held at +12 dB. */
    val layerResult: EqLayerBands by lazy { eqLayerBands(layer, limits) }
    /** What graph, listen, save, copy, export, push and send use: own bands and layer together (see [eqOutputBands]). */
    val outputBands: List<SharedEqBand> by lazy { eqOutputBands(bands, layerResult.bands) }
    /** How many bands [outputBands] is over the limit in force (0: it fits). */
    val bandsOver: Int get() = max(0, outputBands.size - limits.maxBands)

    /** Whether shape [id] can be chosen: it fits, or needs no more bands than what is chosen now. */
    fun shapeFits(id: String): Boolean = layer.withShape(id).let { it == layer || fits(it) }
    /** Whether slider [id] can be moved: it already takes its bands, or they still fit (in either direction). */
    fun toneFits(id: String): Boolean {
        val tone = EqShapes.library().tone(id) ?: return false
        return layer.tone(id) != 0.0 || fits(layer.withTone(id, tone.max))
    }
    // flat and switched-off own bands stay behind once there is a layer, so they take no room
    private val ownUsed: Int get() = bands.count { it.enabled && it.gain != 0.0 }
    /** How many own bands would have to go before shape [id] could be chosen (0: it can be). */
    fun shapeMissing(id: String): Int = if (shapeFits(id)) 0 else ownUsed + eqLayerCount(layer.withShape(id), limits) - limits.maxBands
    /** The same for tone slider [id]. */
    fun toneMissing(id: String): Int {
        val tone = EqShapes.library().tone(id) ?: return 0
        return if (toneFits(id)) 0 else ownUsed + eqLayerCount(layer.withTone(id, tone.max), limits) - limits.maxBands
    }
    private fun needs(bands: Int, free: Int): String =
        "Needs $bands ${if (bands == 1) "band" else "bands"}, ${max(0, free)} ${if (free == 1) "is" else "are"} free"
    /** "Needs 5 bands, 4 are free": why shape [id] is greyed. */
    fun shapeRoom(id: String): String = needs(eqLayerCount(layer.withShape(id), limits), limits.maxBands - ownUsed)
    /** The same for tone slider [id]: what it would add to the layer as it is. */
    fun toneRoom(id: String): String {
        val max = EqShapes.library().tone(id)?.max ?: 0.0
        val now = eqLayerCount(layer, limits)
        return needs(eqLayerCount(layer.withTone(id, max), limits) - now, limits.maxBands - ownUsed - now)
    }
    /** How many own bands must go before a slider at 0 works again: 0 unless every one of them is blocked. */
    fun slidersMissing(held: Set<String> = emptySet()): Int {
        val missing = EqShapes.library().tones.filter { layer.tone(it.id) == 0.0 && it.id !in held }.map { toneMissing(it.id) }
        return if (missing.any { it <= 0 }) 0 else missing.minOrNull() ?: 0
    }
    /** Why [turnIntoBands] can't be done although there is a layer; null when it can, or there is none. */
    fun turnRoom(): String? =
        if (layerResult.bands.isEmpty() || canTurnIntoBands) null else needs(layerResult.bands.size, EQ_MAX_BANDS - bands.size)

    private fun fits(next: EqLayer): Boolean {
        val own = ownUsed
        val after = own + eqLayerCount(next, limits)
        return after <= limits.maxBands || after <= own + layerResult.bands.size
    }

    /** Whether the layer can be copied into ordinary bands: there is one, and the editor holds them all. */
    val canTurnIntoBands: Boolean get() = layerResult.bands.isNotEmpty() && bands.size + layerResult.bands.size <= EQ_MAX_BANDS
    /** The layer's bands, as heard now, after the user's own, and no layer. Unchanged if [canTurnIntoBands] is false. */
    fun turnIntoBands(): SharedEqState = if (!canTurnIntoBands) this else copy(
        bands = bands + layerResult.bands, layer = EqLayer(), selected = if (selected < 0) 0 else selected,
    )

    val isFull: Boolean get() = bands.size >= EQ_MAX_BANDS
    val enabledCount: Int get() = bands.count { it.enabled }
    fun band(i: Int): SharedEqBand? = bands.getOrNull(i)
    fun sameContent(other: SharedEqState): Boolean = bands == other.bands && preamp == other.preamp && layer == other.layer

    fun select(i: Int): SharedEqState = copy(
        selected = if (i in bands.indices) i else if (bands.isEmpty()) -1 else selected.coerceIn(-1, bands.lastIndex),
    )

    fun setPreamp(value: Double): SharedEqState = copy(preamp = value.coerceIn(EQ_PREAMP_MIN, EQ_PREAMP_MAX))

    fun edit(i: Int, change: (SharedEqBand) -> SharedEqBand): SharedEqState {
        if (i !in bands.indices) return this
        return copy(bands = bands.mapIndexed { j, b -> if (j == i) change(b).clamped() else b })
    }

    fun add(fc: Double, gain: Double = 0.0, type: String = "PK", q: Double = 1.0): SharedEqState {
        if (isFull) return this
        val next = bands + SharedEqBand(type, fc, gain, q).clamped()
        return copy(bands = next, selected = next.lastIndex)
    }

    fun insertSorted(fc: Double, gain: Double = 0.0, type: String = "PK", q: Double = 1.0): SharedEqState {
        if (isFull) return this
        val band = SharedEqBand(type, fc, gain, q).clamped()
        val i = bands.indexOfFirst { it.fc > band.fc }.let { if (it < 0) bands.size else it }
        return copy(bands = bands.toMutableList().apply { add(i, band) }, selected = i)
    }

    fun remove(i: Int): SharedEqState {
        if (i !in bands.indices) return this
        val next = bands.filterIndexed { j, _ -> j != i }
        return copy(bands = next, selected = if (next.isEmpty()) -1 else minOf(i, next.lastIndex))
    }

    fun duplicate(i: Int): SharedEqState {
        if (i !in bands.indices || isFull) return this
        val next = bands.toMutableList().apply { add(i + 1, bands[i]) }
        return copy(bands = next, selected = i + 1)
    }

    fun toggleBypass(i: Int): SharedEqState = edit(i) { it.copy(enabled = !it.enabled) }

    fun sorted(): SharedEqState {
        val order = bands.indices.sortedBy { bands[it].fc }
        val sel = if (selected in bands.indices) order.indexOf(selected) else -1
        return copy(bands = order.map { bands[it] }, selected = sel)
    }

    fun flattened(): SharedEqState = copy(bands = bands.map { it.copy(gain = 0.0) })
    fun fullReset(): SharedEqState = copy(bands = eqSpreadBands(bands.size), preamp = 0.0, selected = if (bands.isEmpty()) -1 else 0, layer = EqLayer())
    fun cleared(): SharedEqState = SharedEqState(clipBase = clipBase?.let { 0.0 }, limits = limits, title = title)

    fun suggestFrequency(): Double {
        if (bands.isEmpty()) return 1000.0
        val edges = listOf(EQ_FC_MIN) + bands.map { it.fc }.sorted() + listOf(EQ_FC_MAX)
        var bestGap = -1.0
        var best = 1000.0
        for (i in 0 until edges.size - 1) {
            val gap = ln(edges[i + 1] / edges[i])
            if (gap > bestGap) { bestGap = gap; best = sqrt(edges[i] * edges[i + 1]) }
        }
        return best
    }

    /** The highest point of the combined curve, without the preamp. */
    fun curvePeak(): Double = if (layer.isEmpty) ownPeak else outputPeak
    private val ownPeak: Double by lazy { lastOwnPeak.get(bands) { eqCurvePeakDb(bands) } }
    private val outputPeak: Double by lazy { lastOutputPeak.get(outputBands) { EQ_PEAK_RATES.maxOf { eqCurvePeakDb(outputBands, it) } } }
    fun peakDb(): Double = curvePeak() + preamp
    fun clippingOverDb(): Double = max(0.0, peakDb())
    /** The preamp that puts the curve's peak at 0 dB. */
    fun avoidClipping(): SharedEqState = setPreamp(peakPreamp())
    /** The preamp that stops clipping without ever making anything louder than [base] (or than 0 dB). */
    fun safePreamp(base: Double): Double = minOf(base, peakPreamp(), 0.0).coerceIn(EQ_PREAMP_MIN, EQ_PREAMP_MAX)
    // 0.001 dB off the peak first: +5.0 gives -5.0, not -5.1 for a hair of rounding. + 0.0: never "-0.0"
    private fun peakPreamp(): Double = floor(-(curvePeak() - 0.001) * 10.0) / 10.0 + 0.0
    /** With the switch on, the preamp that goes with these bands. */
    fun followingPeak(): SharedEqState = clipBase?.let { copy(preamp = safePreamp(it)) } ?: this
}

/** A new EQ, and "Blank": five flat bands with Avoid clipping on. */
fun eqBlankState(): SharedEqState = SharedEqState(bands = eqSpreadBands(5), selected = 0, clipBase = 0.0)

fun eqSpreadBands(count: Int): List<SharedEqBand> {
    if (count <= 0) return emptyList()
    if (count == 1) return listOf(SharedEqBand("PK", 1000.0, 0.0, 1.0))
    val ratio = EQ_FC_MAX / EQ_FC_MIN
    val stepOct = ln(ratio) / ln(2.0) / (count - 1)
    val q = (1.0 / (2.0 * kotlin.math.sinh(ln(2.0) / 2.0 * stepOct))).coerceIn(0.4, 8.0)
    val qr = round(q * 100.0) / 100.0
    return List(count) { i ->
        val fc = EQ_FC_MIN * ratio.pow(i.toDouble() / (count - 1))
        SharedEqBand("PK", round(fc * 10.0) / 10.0, 0.0, qr)
    }
}

private fun nextSetPoint(fcs: List<Double>): Double? =
    EQ_SET_POINTS.firstOrNull { sp -> fcs.all { f -> f <= 0.0 || abs(ln(sp / f) / ln(2.0)) >= COLLIDE_OCTAVES } }

class SharedBiquadCoeffs(
    val b0: Double, val b1: Double, val b2: Double,
    val a0: Double, val a1: Double, val a2: Double,
)

object SharedBiquad {
    fun coefficients(band: SharedEqBand, fs: Double = EQ_FS): SharedBiquadCoeffs {
        val w0 = 2.0 * PI / fs * band.fc
        val cw = cos(w0)
        val sw = sin(w0)
        val a = 10.0.pow(band.gain / 40.0)
        val alpha = sw / (2.0 * band.q)
        return when (band.type) {
            "LSC" -> {
                val s = 2.0 * sqrt(a) * alpha
                val ap1 = a + 1.0; val am1 = a - 1.0
                SharedBiquadCoeffs(
                    a * (ap1 - am1 * cw + s), 2.0 * a * (am1 - ap1 * cw), a * (ap1 - am1 * cw - s),
                    ap1 + am1 * cw + s, -2.0 * (am1 + ap1 * cw), ap1 + am1 * cw - s,
                )
            }
            "HSC" -> {
                val s = 2.0 * sqrt(a) * alpha
                val ap1 = a + 1.0; val am1 = a - 1.0
                SharedBiquadCoeffs(
                    a * (ap1 + am1 * cw + s), -2.0 * a * (am1 + ap1 * cw), a * (ap1 + am1 * cw - s),
                    ap1 - am1 * cw + s, 2.0 * (am1 - ap1 * cw), ap1 - am1 * cw - s,
                )
            }
            else -> SharedBiquadCoeffs(
                1.0 + alpha * a, -2.0 * cw, 1.0 - alpha * a,
                1.0 + alpha / a, -2.0 * cw, 1.0 - alpha / a,
            )
        }
    }

    fun responseDb(c: SharedBiquadCoeffs, freq: Double, fs: Double = EQ_FS): Double {
        val w = 2.0 * PI * freq / fs
        val c1 = cos(w); val s1 = sin(w); val c2 = cos(2.0 * w); val s2 = sin(2.0 * w)
        val nr = c.b0 + c.b1 * c1 + c.b2 * c2
        val ni = -(c.b1 * s1 + c.b2 * s2)
        val dr = c.a0 + c.a1 * c1 + c.a2 * c2
        val di = -(c.a1 * s1 + c.a2 * s2)
        return 10.0 * log10(max(nr * nr + ni * ni, 1e-300) / max(dr * dr + di * di, 1e-300))
    }

    fun bandDb(band: SharedEqBand, freqs: FloatArray): FloatArray {
        val c = coefficients(band)
        return FloatArray(freqs.size) { i -> responseDb(c, freqs[i].toDouble()).toFloat() }
    }

    fun curveDb(bands: List<SharedEqBand>, freqs: FloatArray): FloatArray {
        val out = FloatArray(freqs.size)
        for (band in bands) {
            if (!band.enabled) continue
            val c = coefficients(band)
            for (i in freqs.indices) out[i] += responseDb(c, freqs[i].toDouble()).toFloat()
        }
        return out
    }

    fun logGrid(points: Int = 256, lo: Float = 20f, hi: Float = 20_000f): FloatArray {
        val ratio = hi / lo
        return FloatArray(points) { i -> lo * ratio.toDouble().pow(i / (points - 1.0)).toFloat() }
    }
}

/** The highest point from DC to Nyquist: a dense grid and each centre, then the best 8 refined (as dsp.peak_gain_db). */
fun eqCurvePeakDb(bands: List<SharedEqBand>, fs: Double = EQ_FS): Double {
    val enabled = bands.filter { it.enabled }
    return if (enabled.isEmpty()) 0.0 else eqSearchPeakDb(enabled, fs)
}

// a change makes a new state, often with the same bands: the last answers are kept
private val lastOwnPeak = EqLast<List<SharedEqBand>, Double>()
private val lastOutputPeak = EqLast<List<SharedEqBand>, Double>()

class SharedEqSession(initial: SharedEqState = SharedEqState()) {
    var state: SharedEqState = initial
        private set
    /** The Restore point. From a saved EQ it brings its ceiling ([SharedEqState.clipBase]): its preamp is the lowered one. */
    var loaded: SharedEqState = initial
        private set
    private val loadedCeiling: Double get() = loaded.clipBase ?: loaded.preamp

    private val past = ArrayDeque<SharedEqState>()
    private val future = ArrayDeque<SharedEqState>()
    var editing: Boolean = false
        private set

    val canUndo: Boolean get() = past.isNotEmpty()
    val canRedo: Boolean get() = future.isNotEmpty()
    /** Whether [restore] would change anything. With the switch on, the preamp it leaves follows the peak. */
    val canRestore: Boolean get() = state.bands != loaded.bands || state.layer != loaded.layer || state.title != loaded.title ||
        state.preamp != (if (autoClip) state.safePreamp(loadedCeiling) else loaded.preamp)
    /** Whether the user changed the EQ: a preamp that only follows the peak is not a change. */
    val edited: Boolean get() = state.bands != loaded.bands || state.layer != loaded.layer || (state.clipBase == null && state.preamp != loaded.preamp)
    val autoClip: Boolean get() = state.clipBase != null

    private fun commit(changed: SharedEqState) {
        val next = changed.followingPeak()   // compared as it will be shown
        if (next.sameContent(state) && next.clipBase == state.clipBase) { state = next; return }
        if (!editing) {
            past.addLast(state)
            while (past.size > EQ_UNDO_STEPS) past.removeFirst()
        }
        future.clear()
        state = next
    }

    fun beginEdit() {
        if (editing) return
        editing = true
        past.addLast(state)
        while (past.size > EQ_UNDO_STEPS) past.removeFirst()
    }

    /** The tone sliders that had bands when the drag began: they stay usable until it ends. */
    val heldTones: Set<String> get() = if (editing) past.lastOrNull()?.layer?.tones?.keys.orEmpty() else emptySet()

    /** Where the history is now, for [foldStepsSince]. */
    fun historyMark(): Any? = past.lastOrNull()

    /** Makes everything done since [mark] one undo step (a double-click is two presses and a reset). */
    fun foldStepsSince(mark: Any?) {
        if (editing) return
        var first: SharedEqState? = null
        while (past.isNotEmpty() && past.last() !== mark) first = past.removeLast()
        first?.let { if (!(it.sameContent(state) && it.clipBase == state.clipBase)) past.addLast(it) }
    }

    fun endEdit() {
        if (!editing) return
        editing = false
        if (past.isNotEmpty() && past.last().let { it.sameContent(state) && it.clipBase == state.clipBase }) past.removeLast()
    }

    fun undo() {
        if (editing || past.isEmpty()) return
        future.addLast(state)
        state = past.removeLast().within(state.limits)
    }

    fun redo() {
        if (editing || future.isEmpty()) return
        past.addLast(state)
        state = future.removeLast().within(state.limits)
    }

    private fun SharedEqState.within(limits: EqShapeDeviceLimits) =
        if (this.limits == limits) this else copy(limits = limits).followingPeak()

    /** Another device (or none): the layer is rebuilt for it. No undo step. */
    fun setLimits(limits: EqShapeDeviceLimits) { state = state.within(limits) }

    // ---- the layer. A shape or slider never moves the Restore point.
    /** False (nothing changed) when its bands don't fit. */
    fun setShape(id: String): Boolean {
        if (!state.shapeFits(id)) return false
        commit(state.copy(layer = state.layer.withShape(id)))
        return true
    }

    fun setStrength(percent: Double) = commit(state.copy(layer = state.layer.withStrength(percent)))

    /** False (nothing changed) when the slider's bands don't fit. */
    fun setTone(id: String, value: Double): Boolean {
        if (value != 0.0 && !state.toneFits(id) && id !in heldTones) return false
        commit(state.copy(layer = state.layer.withTone(id, value)))
        return true
    }

    /** One undo step. False when there is nothing to copy or no room for it. */
    fun turnIntoBands(): Boolean {
        if (!state.canTurnIntoBands) return false
        commit(state.turnIntoBands())
        return true
    }

    fun select(i: Int) { state = state.select(i) }
    fun edit(i: Int, change: (SharedEqBand) -> SharedEqBand) = commit(state.edit(i, change))
    /** A typed preamp turns the "Avoid clipping" switch off. */
    fun setPreamp(v: Double) = commit(state.setPreamp(v).copy(clipBase = null))
    /** Once: lowers the preamp until nothing clips; it never raises it. */
    fun avoidClipping() = commit(state.copy(preamp = state.safePreamp(state.preamp)))

    /** The "Avoid clipping" switch. Switching it on is one undo step; switching it off leaves the preamp where it is. */
    fun setAutoClip(on: Boolean) {
        if (on == autoClip) return
        commit(if (on) state.copy(clipBase = state.preamp).followingPeak() else state.copy(clipBase = null))
    }

    /** With the switch on, the preamp follows the curve's peak: no undo step of its own. */
    fun followPeak() { state = state.followingPeak() }

    fun addBand(): Boolean {
        if (state.isFull) return false
        val fc = nextSetPoint(state.bands.map { it.fc }) ?: state.suggestFrequency()
        commit(state.insertSorted(fc, q = EQ_Q_ONE_OCTAVE))
        return true
    }

    fun addAt(fc: Double, gain: Double): Boolean {
        if (state.isFull) return false
        commit(state.add(fc, gain))
        return true
    }

    fun removeLast(): Boolean {
        if (state.bands.isEmpty()) return false
        commit(state.remove(state.bands.lastIndex))
        return true
    }

    fun remove(i: Int) { if (state.band(i) != null) commit(state.remove(i)) }
    fun duplicate(i: Int): Boolean { if (state.isFull) return false; commit(state.duplicate(i)); return true }
    fun toggleBypass(i: Int) = commit(state.toggleBypass(i))
    fun sort() = commit(state.sorted())
    fun flatten() = commit(state.flattened())
    fun fullReset() = commit(state.fullReset())
    fun clearAll(): Int { val n = state.bands.size; commit(state.cleared()); return n }

    /** [next] as it came; with the switch on it stays on, and [next]'s preamp is the most it may use. */
    fun load(next: SharedEqState) {
        val base = next.preamp.takeIf { autoClip }
        commit(next.copy(clipBase = base, limits = state.limits).followingPeak())
        loaded = next.copy(clipBase = null, limits = state.limits)
    }
    /** New bands for the same EQ: the switch and what it may not go above stay. */
    fun replaceBands(next: SharedEqState) = commit(next.copy(clipBase = state.clipBase, limits = state.limits).followingPeak())
    /**
     * The loaded EQ. "Avoid clipping" stays as the user has it: on, the loaded preamp is the most it may be and it follows
     * the peak; off, the loaded preamp comes back as it was.
     */
    fun restore() {
        if (!canRestore) return
        val clipBase = loadedCeiling.takeIf { autoClip }
        commit(loaded.copy(selected = loaded.selected.coerceIn(-1, loaded.bands.lastIndex), limits = state.limits, clipBase = clipBase))
    }
}

/** [ramp] (lowest frequency first) handed out to bands in their own order, by frequency rank, as the PC app does. */
fun eqColoursByRank(ramp: List<Long>, fcs: List<Double>): List<Long> {
    val out = MutableList(fcs.size) { 0xFF60A5FAL }
    fcs.indices.sortedBy { fcs[it] }.forEachIndexed { rank, i -> out[i] = ramp.getOrElse(rank) { out[i] } }
    return out
}

/** Smooth RGB interpolation along [scheme]'s stops: what is drawn until the engine's ramp is there. */
fun eqBandColours(scheme: List<String>, count: Int): List<Long> {
    if (count <= 0) return emptyList()
    val stops = scheme.ifEmpty { EQ_BUILTIN_SCHEMES.getValue("Sunrise") }.map { h ->
        val s = h.trimStart('#')
        Triple(s.substring(0, 2).toInt(16), s.substring(2, 4).toInt(16), s.substring(4, 6).toInt(16))
    }
    return List(count) { i ->
        val t = if (count == 1) 0.5 else i.toDouble() / (count - 1)
        val x = min(1.0, max(0.0, t)) * (stops.size - 1)
        val k = min(x.toInt(), max(0, stops.size - 2))
        val f = x - k
        val a = stops[k]
        val b = stops[min(k + 1, stops.lastIndex)]
        val r = (a.first + (b.first - a.first) * f).toInt().coerceIn(0, 255)
        val g = (a.second + (b.second - a.second) * f).toInt().coerceIn(0, 255)
        val bl = (a.third + (b.third - a.third) * f).toInt().coerceIn(0, 255)
        0xFF000000L or (r.toLong() shl 16) or (g.toLong() shl 8) or bl.toLong()
    }
}

fun eqInkForArgb(argb: Long): Long {
    val r = ((argb shr 16) and 0xFF) / 255.0
    val g = ((argb shr 8) and 0xFF) / 255.0
    val b = (argb and 0xFF) / 255.0
    val luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
    return if (luma > 0.58) 0xFF16161AL else 0xFFFFFFFFL
}
