package app.squigmatch.android.eq

import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.eq.eqLayerFromJson
import app.squigmatch.shared.eq.toJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

// Pure Kotlin (no Android imports): the editor's full reset (bands spread across the range), the typed
// frequency check, and the files that keep the editor's EQ and colour scheme between runs of the app.
// Mirrors squigmatch/manual_eq.py (spread_bands, full_reset) and ui_settings' "manual_eq" entry.

private fun roundSig(x: Double, digits: Int): Double =
    BigDecimal(x).round(MathContext(digits, RoundingMode.HALF_EVEN)).toDouble()

/** The Q of a peak whose bandwidth is [octaves] wide (clamped to the editor's range): 1 octave gives 1.41. */
fun qForOctaves(octaves: Double): Double {
    val k = 2.0.pow(maxOf(1e-6, octaves))
    return (sqrt(k) / (k - 1.0)).coerceIn(Q_MIN, Q_MAX)
}

/**
 * [n] flat, enabled peaks spread evenly on a log scale across 20 Hz to 20 kHz, low to high: the centres of n equal
 * log segments, rounded to 2 significant figures (more when that would make two the same), each with the Q of a
 * filter one segment wide.
 */
fun spreadBands(n: Int): List<EqBand> {
    if (n <= 0) return emptyList()
    val lo = Math.log10(FC_MIN)
    val hi = Math.log10(FC_MAX)
    val seg = (hi - lo) / n
    val centres = List(n) { k -> 10.0.pow(lo + seg * (k + 0.5)) }
    var fcs = centres
    for (digits in intArrayOf(2, 3, 4, 6)) {
        fcs = centres.map { roundSig(it, digits).coerceIn(FC_MIN, FC_MAX) }
        if (fcs.toSet().size == n) break
    }
    val q = Math.rint(qForOctaves(seg * (ln(10.0) / ln(2.0))) * 100.0) / 100.0
    return fcs.map { EqBand("PK", it, 0.0, q, true).clamped() }
}

/** The full reset: the same number of bands, all flat enabled peaks spread across the range, preamp 0 dB. */
fun EqState.fullReset(): EqState =
    copy(bands = spreadBands(bands.size), preamp = 0.0, selected = if (bands.isEmpty()) -1 else 0, layer = app.squigmatch.shared.eq.EqLayer())

/** No bands, preamp 0 dB. */
fun EqState.cleared(): EqState = EqState(clipBase = clipBase?.let { 0.0 }, limits = limits)

/** True when [fullReset] would change nothing. */
val EqState.isFullyReset: Boolean get() = preamp == 0.0 && layer.isEmpty && bands == spreadBands(bands.size)

/** A typed frequency in Hz (a comma works as the decimal mark) when it is within 20 Hz to 20 kHz, else null. */
fun parseFrequency(text: String): Double? {
    val v = text.trim().replace(',', '.').removeSuffix("Hz").removeSuffix("hz").trim().toDoubleOrNull() ?: return null
    return if (v.isFinite() && v in FC_MIN..FC_MAX) v else null
}

// ------------------------------------------------------------------ keeping the EQ between runs

private val storeJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }

/**
 * What is saved: the PC's `manual_eq` shape, plus the layer and the "Avoid clipping" base (both missing in older saves;
 * read leniently, so a damaged one never loses the bands; an older app ignores them).
 */
@Serializable
private data class SavedEq(
    val preamp: Double = 0.0,
    val bands: List<EqBandDto> = emptyList(),
    val layer: JsonElement? = null,
    val clipBase: JsonElement? = null,
)

/** The EQ as JSON text: {"preamp", "bands": [{"type", "fc", "gain", "q", "enabled"}], "layer", "clipBase"}. */
fun EqState.toJson(): String = storeJson.encodeToString(
    SavedEq.serializer(),
    SavedEq(
        preamp, bands.map { EqBandDto(it.type, it.fc, it.gain, it.q, it.enabled) },
        layer.toJson(), clipBase?.let { JsonPrimitive(it) },
    ),
)

/** The EQ from [toJson]'s text (values clamped, at most [MAX_BANDS] bands), or null when it cannot be read. */
fun eqStateFromJson(text: String?): EqState? {
    if (text.isNullOrBlank()) return null
    val doc = runCatching { storeJson.decodeFromString(SavedEq.serializer(), text) }.getOrNull() ?: return null
    val base = (doc.clipBase as? JsonPrimitive)?.content?.toDoubleOrNull()?.takeIf { it.isFinite() }
    val bands = doc.bands.take(MAX_BANDS).map { EqBand(it.type, it.fc, it.gain, it.q, it.enabled).clamped() }
    return EqState(
        bands, doc.preamp.coerceIn(PREAMP_MIN, PREAMP_MAX), if (bands.isEmpty()) -1 else 0,
        clipBase = base?.coerceIn(PREAMP_MIN, PREAMP_MAX), layer = eqLayerFromJson(doc.layer),
    ).followingPeak()
}

/** Writes [text] to [file] through a temporary file, so a crash never leaves half a file. False when it fails. */
fun writeTextAtomically(file: File, text: String): Boolean = runCatching {
    file.parentFile?.mkdirs()
    val tmp = File(file.parentFile, file.name + ".tmp")
    tmp.writeText(text)
    if (!tmp.renameTo(file)) { file.writeText(text); tmp.delete() }
}.isSuccess

fun saveEqState(file: File, state: EqState): Boolean = writeTextAtomically(file, state.toJson())

fun loadEqState(file: File): EqState? = runCatching { eqStateFromJson(file.readText()) }.getOrNull()

/** A saved EQ that can't be read is copied aside (never over an earlier copy) before the next save replaces it. */
fun keepDamaged(file: File) {
    if (!file.exists() || loadEqState(file) != null) return
    val copy = generateSequence(1) { it + 1 }.map { File(file.path + if (it == 1) ".bad" else ".bad$it") }.first { !it.exists() }
    runCatching { file.copyTo(copy) }
}

fun saveBandColours(file: File, state: BandColourState): Boolean = writeTextAtomically(file, state.toJson())

fun loadBandColours(file: File): BandColourState = parseBandColourState(runCatching { file.readText() }.getOrNull())
