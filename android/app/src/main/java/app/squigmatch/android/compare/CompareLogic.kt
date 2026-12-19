package app.squigmatch.android.compare

import app.squigmatch.shared.compare.COMPARE_CAP
import app.squigmatch.shared.compare.CmpCurve
import app.squigmatch.shared.compare.CmpNorm
import app.squigmatch.shared.compare.CmpRender
import app.squigmatch.shared.compare.CmpSeries
import app.squigmatch.shared.compare.CmpState
import app.squigmatch.shared.compare.CmpTilt
import app.squigmatch.shared.compare.REFERENCE_CAP

import app.squigmatch.shared.CurveRef
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

// The Compare tab's rules that need no Android classes: legend and series visibility, the cap message, the labels
// of the chips, colours on light and dark surfaces, and the readout of a touched frequency.

/** "Up to 10 curves on the phone": what is shown when a curve is refused at the cap. */
fun capMessage(cap: Int = COMPARE_CAP): String = "Up to $cap curves on the phone"

/** True when the engine's [message] is the soft-limit refusal ("Compare holds up to 10 curves: ..."). */
fun isCapRefusal(message: String?): Boolean = message?.contains("holds up to", ignoreCase = true) == true

/** What to tell the user about a failed add: the cap gets the phone wording, anything else the engine's own words. */
fun addErrorText(message: String?, cap: Int = COMPARE_CAP): String =
    if (isCapRefusal(message)) capMessage(cap) else message?.takeIf { it.isNotBlank() } ?: "That curve could not be added."

fun atCap(count: Int, cap: Int = COMPARE_CAP): Boolean = count >= cap

// ---- what the Match tab can hand over

/** What "Compare" on a Match side adds: an index entry (and variant), or a target curve by its reference. */
sealed interface CompareAdd {
    data class Entry(val kind: String, val id: Int, val variant: Int) : CompareAdd
    data class Target(val kind: String, val ref: CurveRef) : CompareAdd
}

// ---- legend and series

/** One legend chip: a colour dot and a short name; [visible] is false while the curve is hidden. */
data class LegendItem(val id: String, val name: String, val colour: String, val visible: Boolean, val dashed: Boolean)

/** The legend of a render: one chip per series, in list order. */
fun legendItems(render: CmpRender?): List<LegendItem> =
    render?.series.orEmpty().map { LegendItem(it.id, shortName(it.label), it.colour, !it.hidden, it.dashed) }

/** The series the chart draws: the ones that are not hidden. */
fun visibleSeries(render: CmpRender?): List<CmpSeries> = render?.series.orEmpty().filter { !it.hidden }

/** A chip-sized name: the part before the reviewer's " — ", shortened with an ellipsis past [max] characters. */
fun shortName(label: String, max: Int = 24): String {
    val head = label.substringBefore(" — ").ifBlank { label }.trim()
    return if (head.length <= max) head else head.take(max - 1).trimEnd() + "…"
}

/** The patch that hides or shows [id] (`cmp_set`). */
fun hiddenPatch(id: String, hidden: Boolean): String = """{"curves":{"${esc(id)}":{"hidden":$hidden}}}"""

fun pinnedPatch(id: String, pinned: Boolean): String = """{"curves":{"${esc(id)}":{"pinned":$pinned}}}"""

fun colourPatch(id: String, colour: String): String = """{"curves":{"${esc(id)}":{"colour":"${esc(colour)}"}}}"""

fun offsetPatch(id: String, offsetDb: Double): String =
    """{"curves":{"${esc(id)}":{"offset_db":${String.format(Locale.US, "%.1f", offsetDb)}}}}"""

/** A baseline patch: [id] null switches the baseline off. */
fun baselinePatch(id: String?): String = if (id == null) """{"baseline_id":null}""" else """{"baseline_id":"${esc(id)}"}"""

fun smoothingPatch(oct: Double): String = """{"smoothing_oct":${String.format(Locale.US, "%.6f", oct)}}"""

fun channelPatch(channel: String): String = """{"channel":"${esc(channel)}"}"""

/** A normalisation patch. [value] is Hz for "hz", the phon level for "phon" and unused for "band". */
fun normPatch(mode: String, value: Double? = null): String = when (mode) {
    "hz" -> """{"norm":{"mode":"hz","hz":${String.format(Locale.US, "%.1f", value ?: 500.0)}}}"""
    "phon" -> """{"norm":{"mode":"phon","phon":${String.format(Locale.US, "%.1f", value ?: 60.0)}}}"""
    else -> """{"norm":{"mode":"band"}}"""
}

private fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")

// ---- labels of the chip row

fun normLabel(n: CmpNorm): String = when (n.mode) {
    "hz" -> "At ${formatHz(n.hz)}"
    "phon" -> "${n.phon.roundToInt()} phon"
    else -> "Loudness"
}

fun formatHz(hz: Double): String =
    if (hz >= 1000) String.format(Locale.US, "%s kHz", trimZero(hz / 1000)) else String.format(Locale.US, "%s Hz", trimZero(hz))

private fun trimZero(v: Double): String = String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')

/** "Off", "1/24 oct", ... for an engine smoothing value (0 or 1/N octave). */
fun smoothingLabel(oct: Double): String =
    if (oct <= 0.0) "Off" else "1/${(1.0 / oct).roundToInt()} oct"

fun channelLabel(channel: String): String = when (channel) {
    "L" -> "Left"
    "R" -> "Right"
    else -> "Average"
}

/** The baseline chip's text: "None" or the baseline curve's short name. */
fun baselineLabel(state: CmpState): String = state.curve(state.baselineId)?.let { shortName(it.title(), 16) } ?: "None"

/** L and R are offered only when some curve has both channels. */
fun channelEnabled(channel: String, state: CmpState): Boolean = channel == "avg" || state.channelsAvailable

/** The second line of a curve row: "Reviewer · rig · +1.5 dB", leaving out what is blank or zero. */
fun curveSubtitle(c: CmpCurve): String = buildList {
    if (c.isTarget) add("Target")
    if (c.reviewer.isNotBlank()) add(c.reviewer)
    if (c.rig.isNotBlank()) add(c.rig)
    if (c.variant.isNotBlank() && !c.isTarget) add(c.variant)
    if (abs(c.offsetDb) >= 0.05) add(offsetText(c.offsetDb))
}.joinToString(" · ")

fun offsetText(db: Double): String = String.format(Locale.US, "%+.1f dB", db)

/** The slider's value snapped to the 0.5 dB step and kept inside ±[range]. */
fun snapOffset(v: Double, range: Double = 20.0): Double = ((v * 2).roundToInt() / 2.0).coerceIn(-range, range)

/** The imbalance note for the curve sheet, or null when the curve is balanced (or has one channel). */
fun imbalanceText(s: CmpSeries?): String? {
    val i = s?.imbalance ?: return null
    if (!i.flag) return null
    return String.format(
        Locale.US, "Left and right differ by about %.1f dB between %s and %s: check the seating, or look at one channel.",
        i.worstDb, formatHz(i.loHz), formatHz(i.hiHz),
    )
}

// ---- hover readout

/** One line of the readout: a curve's value at the touched frequency (relative to the baseline when one is set). */
data class ReadoutRow(val id: String, val label: String, val colour: String, val db: Float)

/** The visible series' values at sample [index] of the render's grid; series with no value there are left out. */
fun readoutRows(render: CmpRender, index: Int): List<ReadoutRow> =
    visibleSeries(render).mapNotNull { s ->
        val v = s.db.getOrNull(index) ?: return@mapNotNull null
        if (v.isNaN()) null else ReadoutRow(s.id, shortName(s.label), s.colour, v)
    }

/** The readout's heading: "1.00 kHz", plus " vs Name" when a baseline is on. */
fun readoutHeading(freq: Float, render: CmpRender, state: CmpState?): String {
    val base = render.baselineId?.let { id -> state?.curve(id)?.title() ?: render.series.firstOrNull { it.id == id }?.label }
    val f = if (freq >= 1000f) String.format(Locale.US, "%.2f kHz", freq / 1000f) else String.format(Locale.US, "%.0f Hz", freq)
    return if (base != null) "$f vs ${shortName(base, 18)}" else f
}

// ---- colours

/** "#RRGGBB" as opaque ARGB, or null when it is not that. */
fun parseHexColour(hex: String): Int? {
    val t = hex.trim().removePrefix("#")
    if (t.length != 6) return null
    val rgb = t.toIntOrNull(16) ?: return null
    return 0xFF000000.toInt() or rgb
}

fun toHex(argb: Int): String = String.format(Locale.US, "#%06X", argb and 0xFFFFFF)

private fun channelLinear(c: Int): Double {
    val v = c / 255.0
    return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
}

/** WCAG relative luminance of an ARGB colour. */
fun luminance(argb: Int): Double =
    0.2126 * channelLinear((argb shr 16) and 0xFF) + 0.7152 * channelLinear((argb shr 8) and 0xFF) + 0.0722 * channelLinear(argb and 0xFF)

fun contrastRatio(a: Int, b: Int): Double {
    val la = luminance(a)
    val lb = luminance(b)
    return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
}

/**
 * The engine's colour, nudged towards white or black until it has at least [minContrast] against [surface], so a
 * curve stays visible on a light or a dark chart. A colour that already contrasts well is returned unchanged.
 */
fun colourForSurface(argb: Int, surface: Int, minContrast: Double = 3.0): Int {
    if (contrastRatio(argb, surface) >= minContrast) return argb
    val toward = if (luminance(surface) > 0.5) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    var step = 1
    while (step <= 20) {
        val t = step / 20f
        val mixed = mix(argb, toward, t)
        if (contrastRatio(mixed, surface) >= minContrast) return mixed
        step++
    }
    return toward
}

private fun mix(a: Int, b: Int, t: Float): Int {
    fun ch(shift: Int): Int {
        val x = (a shr shift) and 0xFF
        val y = (b shr shift) and 0xFF
        return (x + (y - x) * t).roundToInt().coerceIn(0, 255)
    }
    return 0xFF000000.toInt() or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
}

// ---- references, tilt and the rig converter

/** The tilt fields in the order the panel shows them: engine key, title, unit, step. */
data class TiltField(val key: String, val title: String, val unit: String, val step: Double)

val TILT_FIELDS = listOf(
    TiltField("tilt_db_oct", "Tilt", "dB/oct", 0.1),
    TiltField("bass_db", "Bass", "dB", 0.5),
    TiltField("treble_db", "Treble", "dB", 0.5),
    TiltField("ear_db", "Ear gain", "dB", 0.5),
)

/** The value of [key] in [t]. */
fun CmpTilt.value(key: String): Double = when (key) {
    "tilt_db_oct" -> tiltDbOct
    "bass_db" -> bassDb
    "treble_db" -> trebleDb
    "ear_db" -> earDb
    else -> 0.0
}

/** The patch that sets one tilt field (`cmp_ref_set`). */
fun tiltPatch(key: String, value: Double): String =
    """{"tilt":{"$key":${String.format(Locale.US, "%.2f", value)}}}"""

/** The patch that sets every tilt field back to 0. */
fun tiltResetPatch(): String = """{"tilt":{"reset":true}}"""

fun refHiddenPatch(id: String, hidden: Boolean): String = """{"references":{"${esc(id)}":{"hidden":$hidden}}}"""
fun refColourPatch(id: String, colour: String): String = """{"references":{"${esc(id)}":{"colour":"${esc(colour)}"}}}"""

/** A tilt value as the panel shows it: "−0.8 dB/oct", "+6 dB" (a real minus sign, one decimal at most). */
fun tiltValueText(v: Double, unit: String): String {
    val sign = if (v < 0) "−" else if (v > 0) "+" else ""
    return sign + String.format(Locale.US, "%.1f", abs(v)).trimEnd('0').trimEnd('.').ifEmpty { "0" } + " " + unit
}

/** Rounds a slider value to the field's step and keeps it in the engine's range. */
fun snapTilt(v: Double, step: Double, range: List<Double>?): Double {
    val lo = range?.getOrNull(0) ?: -Double.MAX_VALUE
    val hi = range?.getOrNull(1) ?: Double.MAX_VALUE
    return ((v / step).roundToInt() * step).coerceIn(lo, hi)
}

/** True when another reference would be refused (the phone shows the cap instead of starting a download). */
fun referencesFull(state: CmpState?, pending: Int = 0): Boolean = (state?.references?.size ?: 0) + pending >= (state?.refCap ?: REFERENCE_CAP)

fun referenceCapMessage(cap: Int = REFERENCE_CAP): String = "Up to $cap references"

/** The "converted 711→5128" badge text for a series, or null. */
fun convertedBadge(s: CmpSeries?): String? = s?.converted?.takeIf { it.isNotBlank() }?.let { "converted $it" }

/** One-line subtitle of a reference row: who made it, its rig, and the converter badge. */
fun referenceSubtitle(c: CmpCurve, s: CmpSeries?): String = buildList {
    if (c.reviewer.isNotBlank()) add(c.reviewer)
    if (c.rig.isNotBlank()) add("${c.rig} rig")
    convertedBadge(s)?.let { add(it) }
}.joinToString(" · ")

/** What the converter screens say before a conversion is switched on; the engine's own text when it is known. */
const val CONVERTER_ACK_FALLBACK =
    "A 711 → 5128 conversion is an average difference between two rigs. It can be several dB off for a particular " +
        "IEM, especially above about 5 kHz and with deep insertion. Use it for rough matching, not as a measurement."
const val CONVERTER_ACK_BUTTON = "I understand, use it"
