package app.squigmatch.shared.compare

import app.squigmatch.shared.match.Side

import app.squigmatch.shared.CurveRef
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

// Shared Compare rules (no Android imports): legend & series visibility, cap wording, chip labels,
// surface-contrast curve colours, hover readout, and Find similar colours / range labels.

fun cmpCapMessage(cap: Int = COMPARE_CAP, phone: Boolean = true): String =
    if (phone) "Up to $cap curves on the phone" else "Up to $cap curves"

fun isCmpCapRefusal(message: String?): Boolean = message?.contains("holds up to", ignoreCase = true) == true

fun cmpAddErrorText(message: String?, cap: Int = COMPARE_CAP): String =
    if (isCmpCapRefusal(message)) cmpCapMessage(cap) else message?.takeIf { it.isNotBlank() } ?: "That curve could not be added."

fun cmpAtCap(count: Int, cap: Int = COMPARE_CAP): Boolean = count >= cap

sealed interface SharedCompareAdd {
    data class Entry(val kind: String, val id: Int, val variant: Int) : SharedCompareAdd
    data class Target(val kind: String, val ref: CurveRef) : SharedCompareAdd
}

data class CmpLegendItem(val id: String, val name: String, val colour: String, val visible: Boolean, val dashed: Boolean)

fun cmpLegendItems(render: CmpRender?): List<CmpLegendItem> =
    render?.series.orEmpty().map { CmpLegendItem(it.id, cmpShortName(it.label), it.colour, !it.hidden, it.dashed) }

fun cmpVisibleSeries(render: CmpRender?): List<CmpSeries> = render?.series.orEmpty().filter { !it.hidden }

fun cmpShortName(label: String, max: Int = 24): String {
    val head = label.substringBefore(" — ").ifBlank { label }.trim()
    return if (head.length <= max) head else head.take(max - 1).trimEnd() + "…"
}

fun cmpHiddenPatch(id: String, hidden: Boolean): String = """{"curves":{"${esc(id)}":{"hidden":$hidden}}}"""
fun cmpPinnedPatch(id: String, pinned: Boolean): String = """{"curves":{"${esc(id)}":{"pinned":$pinned}}}"""
fun cmpColourPatch(id: String, colour: String): String = """{"curves":{"${esc(id)}":{"colour":"${esc(colour)}"}}}"""
fun cmpOffsetPatch(id: String, offsetDb: Double): String =
    """{"curves":{"${esc(id)}":{"offset_db":${String.format(Locale.US, "%.1f", offsetDb)}}}}"""

fun cmpBaselinePatch(id: String?): String = if (id == null) """{"baseline_id":null}""" else """{"baseline_id":"${esc(id)}"}"""
fun cmpSmoothingPatch(oct: Double): String = """{"smoothing_oct":${String.format(Locale.US, "%.6f", oct)}}"""
fun cmpChannelPatch(channel: String): String = """{"channel":"${esc(channel)}"}"""

fun cmpNormPatch(mode: String, value: Double? = null): String = when (mode) {
    "hz" -> """{"norm":{"mode":"hz","hz":${String.format(Locale.US, "%.1f", value ?: 500.0)}}}"""
    "phon" -> """{"norm":{"mode":"phon","phon":${String.format(Locale.US, "%.1f", value ?: 60.0)}}}"""
    else -> """{"norm":{"mode":"band"}}"""
}

private fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")

fun cmpNormLabel(n: CmpNorm): String = when (n.mode) {
    "hz" -> "At ${cmpFormatHz(n.hz)}"
    "phon" -> "${n.phon.roundToInt()} phon"
    else -> "Loudness"
}

fun cmpFormatHz(hz: Double): String =
    if (hz >= 1000) String.format(Locale.US, "%s kHz", trimZero(hz / 1000)) else String.format(Locale.US, "%s Hz", trimZero(hz))

private fun trimZero(v: Double): String = String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')

fun cmpSmoothingLabel(oct: Double): String =
    if (oct <= 0.0) "Off" else "1/${(1.0 / oct).roundToInt()} oct"

fun cmpChannelLabel(channel: String): String = when (channel) {
    "L" -> "Left"
    "R" -> "Right"
    else -> "Average"
}

fun cmpBaselineLabel(state: CmpState): String = state.curve(state.baselineId)?.let { cmpShortName(it.title(), 16) } ?: "None"
fun cmpChannelEnabled(channel: String, state: CmpState): Boolean = channel == "avg" || state.channelsAvailable

fun cmpCurveSubtitle(c: CmpCurve): String = buildList {
    if (c.isTarget) add("Target")
    if (c.reviewer.isNotBlank()) add(c.reviewer)
    if (c.rig.isNotBlank()) add(c.rig)
    if (c.variant.isNotBlank() && !c.isTarget) add(c.variant)
    if (abs(c.offsetDb) >= 0.05) add(cmpOffsetText(c.offsetDb))
}.joinToString(" · ")

fun cmpOffsetText(db: Double): String = String.format(Locale.US, "%+.1f dB", db)
fun cmpSnapOffset(v: Double, range: Double = 20.0): Double = ((v * 2).roundToInt() / 2.0).coerceIn(-range, range)

fun cmpImbalanceText(s: CmpSeries?): String? {
    val i = s?.imbalance ?: return null
    if (!i.flag || i.loHz == null || i.hiHz == null) return null
    return String.format(
        Locale.US, "Left and right differ by about %.1f dB between %s and %s: check the seating, or look at one channel.",
        i.worstDb, cmpFormatHz(i.loHz), cmpFormatHz(i.hiHz),
    )
}

fun cmpParseHexColour(hex: String): Int? {
    val t = hex.trim().removePrefix("#")
    if (t.length != 6) return null
    val rgb = t.toIntOrNull(16) ?: return null
    return 0xFF000000.toInt() or rgb
}

private fun channelLinear(c: Int): Double {
    val v = c / 255.0
    return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
}

fun cmpLuminance(argb: Int): Double =
    0.2126 * channelLinear((argb shr 16) and 0xFF) + 0.7152 * channelLinear((argb shr 8) and 0xFF) + 0.0722 * channelLinear(argb and 0xFF)

fun cmpContrastRatio(a: Int, b: Int): Double {
    val la = cmpLuminance(a)
    val lb = cmpLuminance(b)
    return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
}

fun cmpColourForSurface(argb: Int, surface: Int, minContrast: Double = 3.0): Int {
    if (cmpContrastRatio(argb, surface) >= minContrast) return argb
    val toward = if (cmpLuminance(surface) > 0.5) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    var step = 1
    while (step <= 20) {
        val t = step / 20f
        val mixed = mixArgb(argb, toward, t)
        if (cmpContrastRatio(mixed, surface) >= minContrast) return mixed
        step++
    }
    return toward
}

private fun mixArgb(a: Int, b: Int, t: Float): Int {
    fun ch(shift: Int): Int {
        val x = (a shr shift) and 0xFF
        val y = (b shr shift) and 0xFF
        return (x + (y - x) * t).roundToInt().coerceIn(0, 255)
    }
    return 0xFF000000.toInt() or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
}

data class CmpTiltField(val key: String, val title: String, val unit: String, val step: Double, val decimals: Int)

val CMP_TILT_FIELDS = listOf(
    CmpTiltField("tilt_db_oct", "Tilt", "dB/oct", 0.1, 1),
    CmpTiltField("bass_db", "Bass", "dB", 0.5, 1),
    CmpTiltField("treble_db", "Treble", "dB", 0.5, 1),
    CmpTiltField("ear_db", "Ear gain", "dB", 0.5, 1),
)

fun CmpTilt.cmpValue(key: String): Double = when (key) {
    "tilt_db_oct" -> tiltDbOct
    "bass_db" -> bassDb
    "treble_db" -> trebleDb
    "ear_db" -> earDb
    else -> 0.0
}

fun cmpTiltPatch(key: String, value: Double): String = """{"tilt":{"$key":${String.format(Locale.US, "%.2f", value)}}}"""
fun cmpTiltResetPatch(): String = """{"tilt":{"reset":true}}"""
fun cmpRefHiddenPatch(id: String, hidden: Boolean): String = """{"references":{"${esc(id)}":{"hidden":$hidden}}}"""

fun cmpSnapTilt(v: Double, step: Double, range: List<Double>?): Double {
    val lo = range?.getOrNull(0) ?: -Double.MAX_VALUE
    val hi = range?.getOrNull(1) ?: Double.MAX_VALUE
    return ((v / step).roundToInt() * step).coerceIn(lo, hi)
}

fun cmpReferencesFull(state: CmpState?, pending: Int = 0): Boolean = (state?.references?.size ?: 0) + pending >= (state?.refCap ?: REFERENCE_CAP)
fun cmpReferenceCapMessage(cap: Int = REFERENCE_CAP): String = "Up to $cap references"
fun cmpConvertedBadge(s: CmpSeries?): String? = s?.converted?.takeIf { it.isNotBlank() }?.let { "converted $it" }

fun cmpReferenceSubtitle(c: CmpCurve, s: CmpSeries?): String = buildList {
    if (c.reviewer.isNotBlank()) add(c.reviewer)
    if (c.rig.isNotBlank()) add("${c.rig} rig")
    cmpConvertedBadge(s)?.let { add(it) }
}.joinToString(" · ")

// ---- Find similar palettes (Reference design 2 compare.html)
val SIMILAR_PALETTE_DARK = listOf(
    "#5AA9FF", "#FFA857", "#6FD49A", "#FF7A7A", "#C792EA",
    "#FFD45C", "#4FD6E8", "#F78FC4", "#B9C46A", "#9FA8FF",
)
val SIMILAR_PALETTE_LIGHT = listOf(
    "#1A6FD1", "#C25E00", "#1F8A4C", "#C62F2F", "#8340B8",
    "#9A7400", "#00838F", "#B3307A", "#6B7A00", "#4B57C8",
)

val SIMILAR_SCOPES = listOf(
    "entire" to "Entire range",
    "band" to "Specific band",
    "custom" to "Custom Hz",
)

val SIMILAR_ENTIRE_RANGES = listOf(
    "10k" to "20 Hz – 10 kHz",
    "full" to "Full (20 Hz – 20 kHz)",
)

val SIMILAR_BAND_RANGES = listOf(
    "sub_bass" to "Sub-bass",
    "bass" to "Bass",
    "low_mids" to "Low mids",
    "mids" to "Mids",
    "presence" to "Presence",
    "treble" to "Treble",
    "air" to "Air",
)

val SIMILAR_RANGES = SIMILAR_ENTIRE_RANGES + SIMILAR_BAND_RANGES

val SIMILAR_RIG_POLICIES = listOf(
    "same" to "Same rig",
    "compensated" to "Compensated",
)

fun similarRangeCaption(rangeKey: String, loHz: Double, hiHz: Double, trebleHalf: Boolean): String {
    val label = SIMILAR_RANGES.firstOrNull { it.first == rangeKey }?.second
    val bounds = "${cmpFormatHz(loHz)} – ${cmpFormatHz(hiHz)}"
    val rangeText = if (label != null && rangeKey !in listOf("10k", "full")) "$label ($bounds)" else bounds
    val trebleNote = if (trebleHalf && hiHz > 6000.0) ", treble above 6 kHz half weight" else ""
    return "Closeness is the level-matched RMS difference ($rangeText$trebleNote). Lower is closer."
}

const val MAX_SIMILAR_SHOWN = 10

/** What "Match A -> B" loads: A is the first measurement (the source), B the next curve (the target). Null until both exist. */
fun cmpMatchPair(state: CmpState?): Pair<CmpCurve, CmpCurve>? {
    val curves = state?.curves.orEmpty().filter { it.loaded }
    val a = curves.firstOrNull { !it.isTarget } ?: return null
    val b = curves.firstOrNull { it.id != a.id } ?: return null
    return a to b
}

/** The curve of the comparison that is the measurement of a Find similar row, if it has been added. */
fun cmpCurveFor(state: CmpState?, row: SimilarRow): CmpCurve? = state?.curves?.firstOrNull {
    !it.isTarget && it.model.ifBlank { it.title() }.equals(row.model, ignoreCase = true) &&
        (row.reviewer.isBlank() || it.reviewer.equals(row.reviewer, ignoreCase = true))
}

/** Two colours that read as the same curve: nearly equal, or the same hue (a light theme deepens a curve's colour). */
private fun tooClose(a: Int, b: Int): Boolean {
    fun d(shift: Int) = ((a shr shift) and 0xFF) - ((b shr shift) and 0xFF)
    if (d(16) * d(16) + d(8) * d(8) + d(0) * d(0) < 60 * 60) return true
    val x = hue(a) ?: return false
    val y = hue(b) ?: return false
    val apart = abs(x - y)
    return min(apart, 360f - apart) < 18f
}

/** The hue in degrees; null for a grey. */
private fun hue(argb: Int): Float? {
    val r = (argb shr 16) and 0xFF
    val g = (argb shr 8) and 0xFF
    val b = argb and 0xFF
    val hi = max(r, max(g, b))
    val span = hi - min(r, min(g, b))
    if (span < 40) return null
    val sixth = when (hi) {
        r -> (g - b).toFloat() / span
        g -> (b - r).toFloat() / span + 2f
        else -> (r - g).toFloat() / span + 4f
    }
    return (sixth * 60f + 360f) % 360f
}

/**
 * The one colour of each Find similar row that is on the graph or in the comparison, used by the curve list, the graph
 * and the result rows: a row already in the comparison has its curve's colour; the others take palette colours that no
 * curve of the comparison is wearing.
 */
fun cmpSimilarColours(result: SimilarResult, shown: Map<Int, Int>, state: CmpState?, dark: Boolean): Map<Int, String> {
    val palette = if (dark) SIMILAR_PALETTE_DARK else SIMILAR_PALETTE_LIGHT
    val worn = state?.curves.orEmpty().mapNotNull { cmpParseHexColour(it.colour) }
    fun free(hex: String) = cmpParseHexColour(hex)?.let { c -> worn.none { tooClose(it, c) } } ?: false
    val out = HashMap<Int, String>()
    val added = HashSet<Int>()
    for (row in result.similar) cmpCurveFor(state, row)?.let { out[row.id] = it.colour; added += row.id }
    // by slot: a row keeps its colour while others are ticked and unticked
    for ((id, slot) in shown.entries.sortedBy { it.value }) {
        if (id in added) continue
        val order = (0 until palette.size).map { palette[(slot + it) % palette.size] }
        out[id] = order.firstOrNull { free(it) && it !in out.values } ?: order.first()
    }
    return out
}

/**
 * Where "use in Match" sends a Compare curve: the Match of the curve's own kind ([current] when it has none, as a file
 * or a target has not), and its Target when [side] is "target", else its Source.
 */
fun matchRouteFor(curveKinds: Map<String, String>, curveId: String, side: String, current: String): Pair<String, Side> =
    (curveKinds[curveId]?.takeIf { it == "iem" || it == "headphone" } ?: current) to (if (side == "target") Side.Target else Side.Source)
