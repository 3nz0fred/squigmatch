package app.squigmatch.shared.compare

import app.squigmatch.shared.Engine
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// The Compare tab's data, as the engine's cmp_* calls return it (android/ENGINE_API.md, "Compare").
// Pure Kotlin so the parsing can be tested on the JVM.

/** The phone's soft limit on curves in a comparison; every cmp_* call that takes `cap` is given this. */
const val COMPARE_CAP = 10

/** References are a separate list on the phone: they do not count toward [COMPARE_CAP]; at most this many. */
const val REFERENCE_CAP = 4

/** The reserved name the app saves the working comparison under, so it survives a restart. */
const val LAST_SET_NAME = "Last comparison"

/** One curve of the list (`cmp_get().curves[i]`). */
@Serializable
data class CmpCurve(
    val id: String,
    val kind: String = "measurement",            // measurement | target | local
    val label: String = "",
    val colour: String = "",                     // "#RRGGBB"
    @SerialName("offset_db") val offsetDb: Double = 0.0,
    val hidden: Boolean = false,
    val pinned: Boolean = false,
    val rig: String = "",
    @SerialName("base_url") val baseUrl: String = "",
    val model: String = "",
    val variants: List<String> = emptyList(),
    @SerialName("variant_index") val variantIndex: Int = 0,
    val variant: String = "",
    val file: String = "",
    val name: String = "",
    val reviewer: String = "",
    val url: String = "",
    val loaded: Boolean = true,
    val channels: Int = 0,
    @SerialName("channels_available") val channelsAvailable: Boolean = false,
) {
    val isTarget: Boolean get() = kind == "target"

    /** The curve's name for chips and readouts: the label, else what identifies it. */
    fun title(): String = label.ifBlank { name.ifBlank { model.ifBlank { id } } }
}

@Serializable
data class CmpNorm(val mode: String = "band", val hz: Double = 500.0, val phon: Double = 60.0)

/** squig.link's tilt adjustments for references and target curves (`cmp_get().tilt`). */
@Serializable
data class CmpTilt(
    @SerialName("tilt_db_oct") val tiltDbOct: Double = 0.0,
    @SerialName("bass_db") val bassDb: Double = 0.0,
    @SerialName("treble_db") val trebleDb: Double = 0.0,
    @SerialName("ear_db") val earDb: Double = 0.0,
) {
    val active: Boolean get() = listOf(tiltDbOct, bassDb, trebleDb, earDb).any { kotlin.math.abs(it) >= 0.005 }
}

/** The rig converter (`cmp_get().converter`, `rig_converter()`): installed, where it came from, whether the user acknowledged. */
@Serializable
data class CmpConverter(
    val installed: Boolean = false,
    val source: String = "",
    val points: Int = 0,
    val acknowledged: Boolean = false,
    @SerialName("ack_text") val ackText: String = "",
)

/** `cmp_get()`. */
@Serializable
data class CmpState(
    val curves: List<CmpCurve> = emptyList(),
    /** Target curves drawn dashed behind the compared curves; their own list and cap, never touched by Clear. */
    val references: List<CmpCurve> = emptyList(),
    @SerialName("ref_cap") val refCap: Int = REFERENCE_CAP,
    val tilt: CmpTilt = CmpTilt(),
    @SerialName("tilt_ranges") val tiltRanges: Map<String, List<Double>> = emptyMap(),
    @SerialName("ref_palette") val refPalette: List<String> = emptyList(),
    val converter: CmpConverter = CmpConverter(),
    val norm: CmpNorm = CmpNorm(),
    @SerialName("baseline_id") val baselineId: String? = null,
    @SerialName("smoothing_oct") val smoothingOct: Double = 0.0,
    val channel: String = "avg",
    val count: Int = 0,
    val cap: Int? = null,
    @SerialName("channels_available") val channelsAvailable: Boolean = false,
    val smoothings: List<Double> = emptyList(),
    val palette: List<String> = emptyList(),
    @SerialName("norm_hz_range") val normHzRange: List<Double> = listOf(20.0, 20000.0),
    @SerialName("norm_phon_range") val normPhonRange: List<Double> = listOf(10.0, 100.0),
    @SerialName("offset_range") val offsetRange: Double = 20.0,
) {
    fun curve(id: String?): CmpCurve? = curves.firstOrNull { it.id == id } ?: references.firstOrNull { it.id == id }
}

@Serializable
data class CmpImbalance(
    val flag: Boolean = false,
    @SerialName("worst_db") val worstDb: Double = 0.0,
    @SerialName("lo_hz") val loHz: Double? = null,
    @SerialName("hi_hz") val hiHz: Double? = null,
    val score: Double = 0.0,
)

/** One drawn curve of `cmp_render().series`; [db] holds null where the engine had no value. */
@Serializable
data class CmpSeries(
    val id: String,
    val label: String = "",
    val colour: String = "",
    val dashed: Boolean = false,
    val kind: String = "measurement",
    val db: List<Float?> = emptyList(),
    val hidden: Boolean = false,
    val pinned: Boolean = false,
    val rig: String = "",
    @SerialName("offset_db") val offsetDb: Double = 0.0,
    @SerialName("channels_available") val channelsAvailable: Boolean = false,
    val imbalance: CmpImbalance? = null,
    /** True for a reference (drawn dashed, listed under References). */
    val reference: Boolean = false,
    /** The tilt applied to this curve, e.g. "tilt −0.8" ("" when none). */
    val tilt: String = "",
    /** "711→5128" when the rig converter was applied to this curve ("" otherwise). */
    val converted: String = "",
    /** A one-line note: a target from another rig is shown as it is. */
    val note: String = "",
)

/** `cmp_render()`. */
@Serializable
data class CmpRender(
    val freqs: List<Float> = emptyList(),
    val series: List<CmpSeries> = emptyList(),
    @SerialName("y_range") val yRange: List<Float> = listOf(-15f, 15f),
    @SerialName("y_center") val yCenter: Float = 0f,
    @SerialName("baseline_id") val baselineId: String? = null,
    @SerialName("rig_warning") val rigWarning: String = "",
    @SerialName("rig_target") val rigTarget: String? = null,
    val notes: List<String> = emptyList(),
    val missing: List<String> = emptyList(),
    val truncated: Int = 0,
)

/** `cmp_share()`. */
@Serializable
data class CmpShare(val code: String, @SerialName("squig_link") val squigLink: String? = null)

/** `cmp_import_share()` and `cmp_sets_load()`. */
@Serializable
data class CmpImport(val notes: List<String> = emptyList(), val state: CmpState = CmpState())

/** One saved set (`cmp_sets_list()` row). */
@Serializable
data class CmpSetRow(
    val id: String,
    val name: String,
    val created: Double = 0.0,                 // seconds since 1970, as compare.py writes it
    val updated: Double = 0.0,
    val curves: Int = 0,
)

@Serializable
data class SimilarBase(
    val model: String = "",
    val reviewer: String = "",
    val rig: String = "",
    val curve: List<Float> = emptyList(),
)

@Serializable
data class SimilarRow(
    val id: Int,
    val model: String = "",
    val reviewer: String = "",
    val rig: String = "",
    val variant: Int = 0,
    val rms: Double = 0.0,
    val curve: List<Float> = emptyList(),
    val eq: List<Float> = emptyList(),
    val bands: Int = 0,
    val residual: Double = 0.0,
)

@Serializable
data class SimilarResult(
    val freqs: List<Float> = emptyList(),
    val base: SimilarBase = SimilarBase(),
    @SerialName("range_key") val rangeKey: String = "10k",
    @SerialName("lo_hz") val loHz: Double = 20.0,
    @SerialName("hi_hz") val hiHz: Double = 10000.0,
    @SerialName("rig_policy") val rigPolicy: String = "same",
    @SerialName("treble_half") val trebleHalf: Boolean = true,
    val checked: Int = 0,
    val stopped: Boolean = false,
    @SerialName("fetched_online") val fetchedOnline: Int = 0,
    val note: String = "",
    val similar: List<SimilarRow> = emptyList(),
)

@Serializable
data class SimilarProgressDto(
    val running: Boolean = false,
    val fraction: Double = 0.0,
    val stage: String = "",
    val log: List<String> = emptyList(),
    val checked: Int = 0,
    val total: Int = 0,
)

fun parseCmpState(text: String): CmpState = Engine.json.decodeFromString(text)
fun parseCmpRender(text: String): CmpRender = Engine.json.decodeFromString(text)
fun parseCmpShare(text: String): CmpShare = Engine.json.decodeFromString(text)
fun parseCmpImport(text: String): CmpImport = Engine.json.decodeFromString(text)
fun parseCmpSets(text: String): List<CmpSetRow> = Engine.json.decodeFromString(text)
fun parseConverter(text: String): CmpConverter = Engine.json.decodeFromString(text)
fun parseSimilarResult(text: String): SimilarResult = Engine.json.decodeFromString(text)
fun parseSimilarProgress(text: String): SimilarProgressDto = Engine.json.decodeFromString(text)
