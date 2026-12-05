package app.squigmatch.android.compare

import app.squigmatch.android.Engine
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// The Compare tab's data, as the engine's cmp_* calls return it (android/ENGINE_API.md, "Compare").
// Pure Kotlin so the parsing can be tested on the JVM.

/** The phone's soft limit on curves in a comparison; every cmp_* call that takes `cap` is given this. */
const val COMPARE_CAP = 10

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

/** `cmp_get()`. */
@Serializable
data class CmpState(
    val curves: List<CmpCurve> = emptyList(),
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
    fun curve(id: String?): CmpCurve? = curves.firstOrNull { it.id == id }
}

@Serializable
data class CmpImbalance(
    val flag: Boolean = false,
    @SerialName("worst_db") val worstDb: Double = 0.0,
    @SerialName("lo_hz") val loHz: Double = 0.0,
    @SerialName("hi_hz") val hiHz: Double = 0.0,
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
    @SerialName("rig_target") val rigTarget: String = "",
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
    val created: String = "",
    val updated: String = "",
    val curves: Int = 0,
)

fun parseCmpState(text: String): CmpState = Engine.json.decodeFromString(text)
fun parseCmpRender(text: String): CmpRender = Engine.json.decodeFromString(text)
fun parseCmpShare(text: String): CmpShare = Engine.json.decodeFromString(text)
fun parseCmpImport(text: String): CmpImport = Engine.json.decodeFromString(text)
fun parseCmpSets(text: String): List<CmpSetRow> = Engine.json.decodeFromString(text)
