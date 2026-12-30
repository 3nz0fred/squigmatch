package app.squigmatch.shared.match

import app.squigmatch.shared.CurveEntry
import app.squigmatch.shared.CurveRef
import app.squigmatch.shared.Limits
import app.squigmatch.shared.Settings
import app.squigmatch.shared.settings.Defaults
import app.squigmatch.shared.settings.Profile
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.roundToInt

// Pure Kotlin (no Android imports) so the Fit page's rules can be unit-tested on the JVM. The ranges, the colour
// thresholds and the wording follow the PC app (squigmatch/ui/workspace.py); the engine clamps the same ranges again.

/** The ranges of the preference sliders and entry boxes (the PC app's spin boxes). */
object FitRanges {
    val TILT = -3.0..3.0
    val BASS = -12.0..12.0
    val TREBLE = -12.0..12.0
    val EAR_GAIN = -8.0..8.0
    const val MIN_BANDS = 1
    const val MAX_BANDS = 100
    val NORM_HZ = 100.0..5000.0
}

/** The number of in-between stops a Slider over [range] needs for a [step] (the PC app's spin-box steps). */
fun sliderSteps(range: ClosedFloatingPointRange<Double>, step: Double): Int =
    (((range.endInclusive - range.start) / step).roundToInt() - 1).coerceAtLeast(0)

/** Which Advanced limit a field edits; [key] is the engine's name for it. */
enum class LimitField(val key: String, val label: String, val unit: String, val integer: Boolean, val step: Double) {
    MIN("min", "Match from", " Hz", true, 10.0),
    MAX("max", "Match to", " Hz", true, 500.0),
    BOOST("boost", "Max boost", " dB", false, 1.0),
    CUT("cut", "Max cut", " dB", false, 1.0),
    Q("q", "Max Q", "", false, 0.5),
    ROLLOFF("rolloff", "Trust less above", " Hz", true, 500.0),
    CAP("cap", "Treble boost cap", " dB", false, 1.0),
}

/** The profile [name] saves from the engine's settings [s]: the user's own values (the wish), not what a device forced. */
fun profileFrom(s: Settings, name: String, id: Long): Profile = Profile(
    id = id, name = name.trim(), bands = s.wish.nBands, device = s.device,
    maxOut = s.maxOut, shelves = s.shelvesWish, layer = s.layerPrefs, prefs = s.prefs,
    limits = s.wish.limits, smoothing = s.smoothing, agreement = s.agreement, normMode = s.normMode,
    normHz = s.normHz, rigComp = s.rigComp, targetCurve = s.targetCurve,
)

/** The saved start-up defaults that differ from the engine's [current] settings (compared with the user's wish). */
fun startupDefaultChanges(d: Defaults, current: Settings): JsonObject = buildJsonObject {
    d.bands?.takeIf { it != current.wish.nBands }?.let { put("n_bands", it) }
    d.device?.takeIf { it.isNotBlank() && it != current.device }?.let { put("device", it) }
    d.maxOut?.takeIf { it != current.maxOut }?.let { put("max_out", it) }
    d.shelves?.takeIf { it != current.shelvesWish }?.let { put("use_shelves", it) }
    d.smooth?.takeIf { it != current.smoothing }?.let { put("smoothing", it) }
    d.layer?.takeIf { it != current.layerPrefs }?.let { put("layer_prefs", it) }
}

/** The device that fixes [field] (the control shows its value, greyed out), or null when the user may set it. */
fun lockedBy(set: Settings, field: LimitField): String? = set.locked[field.key]

/** "Set by <device>": the hint under a greyed-out control. */
fun lockedHint(device: String): String = "Set by $device"

/** Whether the band count [n] can be picked: not above what the device takes. */
fun bandChipEnabled(n: Int, bandCap: Int): Boolean = n <= bandCap

/** The most the Bands box takes: the app's own top, or the device's if lower. */
fun bandBoxMax(maxBands: Int, bandCap: Int): Int = minOf(maxBands, bandCap).coerceAtLeast(FitRanges.MIN_BANDS)

fun Limits.valueOf(field: LimitField): Double = when (field) {
    LimitField.MIN -> min
    LimitField.MAX -> max
    LimitField.BOOST -> boost
    LimitField.CUT -> cut
    LimitField.Q -> q
    LimitField.ROLLOFF -> rolloff
    LimitField.CAP -> cap
}

/**
 * A number typed by the user: tolerates spaces, a trailing unit, and a comma as the decimal mark. Null when it
 * isn't a finite number (empty, "abc", "-", "1e999").
 */
fun parseNumber(text: String): Double? {
    val cleaned = text.trim().replace(',', '.').takeWhile { it.isDigit() || it in "+-." }
    val v = cleaned.toDoubleOrNull() ?: return null
    return v.takeIf { it.isFinite() }
}

/** What an entry box commits: the typed [text] limited to [range] (rounded when [integer]), or null if unreadable. */
fun clampEntry(text: String, range: ClosedFloatingPointRange<Double>, integer: Boolean = false): Double? {
    val v = parseNumber(text) ?: return null
    val clamped = v.coerceIn(range.start, range.endInclusive)
    return if (integer) clamped.roundToInt().toDouble() else clamped
}

/** A number as an entry box shows it: whole numbers without decimals, otherwise [decimals] places. */
fun formatEntry(value: Double, decimals: Int): String =
    if (decimals == 0 || value == value.roundToInt().toDouble()) value.roundToInt().toString() else "%.${decimals}f".format(java.util.Locale.US, value)

/** The range of limit [field] for this device ([bounds] is Settings.limitBounds); a wide default before the engine answers. */
fun limitRange(field: LimitField, bounds: Map<String, List<Double>>): ClosedFloatingPointRange<Double> {
    val b = bounds[field.key]
    if (b != null && b.size == 2 && b[0] <= b[1]) return b[0]..b[1]
    return when (field) {
        LimitField.MIN -> 20.0..1000.0
        LimitField.MAX -> 2000.0..20000.0
        LimitField.BOOST -> 1.0..30.0
        LimitField.CUT -> -30.0..-1.0
        LimitField.Q -> 1.0..30.0
        LimitField.ROLLOFF -> 4000.0..20000.0
        LimitField.CAP -> 0.0..30.0
    }
}

/** How good an error is: under 1 dB, under 2 dB, or worse (the PC app's green, yellow and orange). */
enum class Quality { GOOD, FAIR, POOR }

fun errorQuality(db: Double): Quality = when {
    db < 1.0 -> Quality.GOOD
    db < 2.0 -> Quality.FAIR
    else -> Quality.POOR
}

/** A frequency the PC app's way: 16000 -> "16k", 100 -> "100", 2500 -> "2.5k". */
fun hzLabel(f: Double): String = if (f >= 1000) "${trim(f / 1000)}k" else trim(f)

private fun trim(v: Double): String = if (v == v.roundToInt().toDouble()) v.roundToInt().toString() else "%.1f".format(java.util.Locale.US, v).trimEnd('0').trimEnd('.')

/** The title of the whole-range error tile, e.g. "Error 20 Hz – 16 kHz". */
fun errorTileTitle(rangeHz: List<Double>): String {
    val lo = rangeHz.getOrNull(0) ?: 20.0
    val hi = rangeHz.getOrNull(1) ?: 16000.0
    return "Error ${hzLabel(lo)} Hz – ${hzLabel(hi)} Hz"
}

/** Text of the Fit button: the PC app's, with its placebo label past [placeboBands]. */
fun fitButtonLabel(nBands: Int, placeboBands: Int): String = if (nBands > placeboBands) "Fit EQ  ·  placebo strength" else "Fit EQ"

/** What Max out really uses, as a caption (the device's limits narrow Max out's own). */
fun maxOutCaption(l: Limits): String =
    "Fits ${hzLabel(l.min)} – ${hzLabel(l.max)} Hz, boost up to ${trimDb(l.boost)} dB, cut up to ${trimDb(-l.cut)} dB, " +
        "Q up to ${trimDb(l.q)}, every frequency trusted equally."

private fun trimDb(v: Double) = trim(abs(v))

/** The dropdown's entries that match [query]: every word of it must appear in the label (any case). */
fun filterCurves(curves: List<CurveEntry>, query: String): List<CurveEntry> {
    val words = query.lowercase().split(' ').filter { it.isNotBlank() }
    if (words.isEmpty()) return curves
    return curves.filter { c -> words.all { it in c.label.lowercase() } }
}

/** Where a target-curve list switches from starred to standard to reviewer entries, for the list's headings. */
fun curveHeading(c: CurveEntry): String = when {
    c.starred -> "Starred"
    c.category == "standard" -> "Standard targets"
    else -> "Reviewer targets"
}

/** A profile's line in the list, as the PC app shows it: "10 bands · device" (plus Max out and the target curve). */
fun profileSummary(p: Profile): String = buildList {
    add("${p.bands} bands")
    if (p.device.isNotBlank()) add(p.device)
    if (p.maxOut) add("Max out")
    p.targetCurve?.let { add("◎ ${it.name}") }
}.joinToString(" · ")

/** Whether two target-curve references name the same curve (same name and rig, any case). */
fun sameCurve(a: CurveRef?, b: CurveRef?): Boolean =
    a != null && b != null && a.name.equals(b.name, ignoreCase = true) && a.rig == b.rig

/**
 * The engine settings a profile applies, in one call so the result is consistent. Fields an older profile
 * doesn't have (null) are left out, so loading it leaves those settings as they are.
 */
fun profileSettings(p: Profile): JsonObject = buildJsonObject {
    put("n_bands", p.bands.coerceIn(FitRanges.MIN_BANDS, FitRanges.MAX_BANDS))
    if (p.device.isNotBlank()) put("device", p.device)
    put("max_out", p.maxOut)
    put("use_shelves", p.shelves)
    put("layer_prefs", p.layer)
    put("prefs", buildJsonObject {
        put("tilt", JsonPrimitive(p.prefs.tilt)); put("bass", JsonPrimitive(p.prefs.bass))
        put("treble", JsonPrimitive(p.prefs.treble)); put("eargain", JsonPrimitive(p.prefs.eargain))
    })
    p.smoothing?.let { put("smoothing", it) }
    p.agreement?.let { put("agreement", it) }
    p.rigComp?.let { put("rig_comp", it) }
    p.normMode?.let { put("norm_mode", it) }
    p.normHz?.let { put("norm_hz", it) }
    p.limits?.let { l ->
        put("limits", buildJsonObject {
            LimitField.entries.forEach { put(it.key, JsonPrimitive(l.valueOf(it))) }
        })
    }
}

private const val CONNECTED_SUFFIX = " (connected)"

/** The Device list as shown: the engine's names, the connected one (always first) with "(connected)" after it. */
fun deviceOptions(devices: List<String>, connected: String?): List<String> =
    devices.mapIndexed { i, n -> if (i == 0 && connected != null && n == connected) n + CONNECTED_SUFFIX else n }

/** One device name as shown (see [deviceOptions]). */
fun deviceLabel(name: String, connected: String?): String = if (connected != null && name == connected) name + CONNECTED_SUFFIX else name

/** What is stored, saved or sent to the engine for a shown device: the plain name, never with "(connected)". */
fun deviceName(label: String): String = label.removeSuffix(CONNECTED_SUFFIX)

/**
 * The Send button names the connected device while it is the selected one ("Send to KA15"): that is where the fit goes.
 */
fun sendToLabel(connected: String?, connectedSelected: Boolean): String =
    if (connectedSelected && connected != null) "Send to ${connected.removePrefix("FiiO ")}" else "Send to device"

/** The Next steps button: "Send to device" while the connected device is the selected one, else "Send to DAC". */
fun sendLabel(connectedSelected: Boolean): String = if (connectedSelected) "Send to device" else "Send to DAC"

/** A file name without its extension ("IEM left.txt" -> "IEM left"). */
fun fileStem(name: String): String = name.substringBeforeLast('.', name).ifBlank { name }
