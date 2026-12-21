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
) {
    val isFull: Boolean get() = bands.size >= EQ_MAX_BANDS
    val enabledCount: Int get() = bands.count { it.enabled }
    fun band(i: Int): SharedEqBand? = bands.getOrNull(i)
    fun sameContent(other: SharedEqState): Boolean = bands == other.bands && preamp == other.preamp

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
    fun fullReset(): SharedEqState = copy(bands = eqSpreadBands(bands.size), preamp = 0.0, selected = if (bands.isEmpty()) -1 else 0)
    fun cleared(): SharedEqState = SharedEqState()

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

    fun curvePeak(): Double = eqCurvePeakDb(bands)
    fun peakDb(): Double = curvePeak() + preamp
    fun clippingOverDb(): Double = max(0.0, peakDb())
    fun avoidClipping(): SharedEqState = setPreamp(floor(-curvePeak() * 10.0) / 10.0)
}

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
    fun coefficients(band: SharedEqBand): SharedBiquadCoeffs {
        val w0 = 2.0 * PI / EQ_FS * band.fc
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

    fun responseDb(c: SharedBiquadCoeffs, freq: Double): Double {
        val w = 2.0 * PI * freq / EQ_FS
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

private val PEAK_FREQS = SharedBiquad.logGrid(600, 10f, (EQ_FS / 2.0).toFloat())

fun eqCurvePeakDb(bands: List<SharedEqBand>): Double {
    val enabled = bands.filter { it.enabled }
    if (enabled.isEmpty()) return 0.0
    val coeffs = enabled.map { SharedBiquad.coefficients(it) }
    var best = Double.NEGATIVE_INFINITY
    for (f in PEAK_FREQS) {
        var sum = 0.0
        for (c in coeffs) sum += SharedBiquad.responseDb(c, f.toDouble())
        if (sum > best) best = sum
    }
    for (b in enabled) {
        var sum = 0.0
        for (c in coeffs) sum += SharedBiquad.responseDb(c, b.fc)
        if (sum > best) best = sum
    }
    return best
}

class SharedEqSession(initial: SharedEqState = SharedEqState()) {
    var state: SharedEqState = initial
        private set
    var loaded: SharedEqState = initial
        private set

    private val past = ArrayDeque<SharedEqState>()
    private val future = ArrayDeque<SharedEqState>()
    var editing: Boolean = false
        private set

    val canUndo: Boolean get() = past.isNotEmpty()
    val canRedo: Boolean get() = future.isNotEmpty()
    val canRestore: Boolean get() = !state.sameContent(loaded)

    private fun commit(next: SharedEqState) {
        if (next.sameContent(state)) { state = next; return }
        if (!editing) {
            past.addLast(state)
            while (past.size > EQ_UNDO_STEPS) past.removeFirst()
            future.clear()
        }
        state = next
    }

    fun beginEdit() {
        if (editing) return
        editing = true
        past.addLast(state)
        while (past.size > EQ_UNDO_STEPS) past.removeFirst()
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
        state = future.removeLast()
    }

    fun select(i: Int) { state = state.select(i) }
    fun edit(i: Int, change: (SharedEqBand) -> SharedEqBand) = commit(state.edit(i, change))
    fun setPreamp(v: Double) = commit(state.setPreamp(v))
    fun avoidClipping() = commit(state.avoidClipping())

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

    fun load(next: SharedEqState) { commit(next); loaded = next }
    fun replaceBands(next: SharedEqState) = commit(next)
    fun restore() { if (canRestore) commit(loaded.copy(selected = loaded.selected.coerceIn(-1, loaded.bands.lastIndex))) }
}

/** Smooth RGB interpolation along the chosen colour scheme's stops (dark/light readable). */
fun eqBandColours(scheme: String, count: Int): List<Long> {
    if (count <= 0) return emptyList()
    val stops = (EQ_BUILTIN_SCHEMES[scheme] ?: EQ_BUILTIN_SCHEMES.getValue("Sunrise")).map { h ->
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
