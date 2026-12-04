package app.squigmatch.android

import kotlinx.serialization.SerialName
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonPrimitive
import app.squigmatch.android.presets.idArgOf
import kotlinx.serialization.Serializable

// What the Python bridge returns (android/ENGINE_API.md), as Kotlin types.

@Serializable
data class SearchHit(
    val id: Int,
    val label: String,
    val model: String = "",
    val brand: String = "",
    val reviewer: String = "",
    val rig: String = "",
    val variants: List<String> = emptyList(),
)

@Serializable
data class SideState(
    val loaded: Boolean = false,
    val describe: String = "",
    val short: String = "",
    val variants: List<String> = emptyList(),
    val variant: Int = 0,
    val every: Boolean = false,
    val favourite: Boolean = false,
    val mine: Boolean = false,
    val rig: String = "",
    val reviewers: Int = 0,
)

@Serializable
data class Prefs(val tilt: Double = 0.0, val bass: Double = 0.0, val treble: Double = 0.0, val eargain: Double = 0.0)

@Serializable
data class Settings(
    @SerialName("n_bands") val nBands: Int = 10,
    val device: String = "",
    @SerialName("use_shelves") val useShelves: Boolean = true,
    @SerialName("max_out") val maxOut: Boolean = false,
    @SerialName("layer_prefs") val layerPrefs: Boolean = true,
    val prefs: Prefs = Prefs(),
    @SerialName("max_bands") val maxBands: Int = 100,
)

@Serializable
data class Format(val key: String, val label: String)

@Serializable
data class SavedItem(val id: Int, val label: String, val list: String)

@Serializable
data class Filter(val type: String, val fc: Double, val gain: Double, val q: Double, val role: String = "fitted")

@Serializable
data class Curves(
    val freqs: List<Float> = emptyList(),
    val src: List<Float?>? = null,
    val tgt: List<Float?>? = null,
    @SerialName("tgt_raw") val tgtRaw: List<Float?>? = null,
    val post: List<Float?>? = null,
    val eq: List<Float?>? = null,
    val err: List<Float?>? = null,
    val filters: List<Filter> = emptyList(),
    val preamp: Double = 0.0,
    @SerialName("error_before") val errorBefore: Double? = null,
    @SerialName("error_after") val errorAfter: Double? = null,
    val warn: String = "",
    @SerialName("fit_ok") val fitOk: Boolean = true,
)

@Serializable
data class EngineState(
    val kind: String = "iem",
    val noun: String = "IEM",
    @SerialName("noun_plural") val nounPlural: String = "IEMs",
    @SerialName("index_count") val indexCount: Int = 0,
    val version: String = "",
    val sides: Map<String, SideState> = emptyMap(),
    val settings: Settings = Settings(),
    val devices: List<String> = emptyList(),
    val presets: List<Int> = listOf(5, 8, 10, 15, 20, 30, 50, 100),
    @SerialName("placebo_bands") val placeboBands: Int = 30,
    val placebo: String = "",
    val formats: List<Format> = emptyList(),
    val saved: List<SavedItem> = emptyList(),
    val curves: Curves = Curves(),
    val summary: String = "",
    @SerialName("filter_lines") val filterLines: String = "",
    val problems: List<String> = emptyList(),
) {
    fun side(name: String): SideState = sides[name] ?: SideState()
}

@Serializable
data class FitOutcome(val ok: Boolean, val message: String = "", val state: EngineState? = null)

@Serializable
data class FitProgress(
    val running: Boolean = false,
    val bands: Int = 0,
    val total: Int = 0,
    val rmse: Double? = null,
    val elapsed: Double = 0.0,
    val stage: String = "",
)

@Serializable
data class ExportedFile(val name: String, val text: String)

/** One band as the engine's EQ JSON has it (see docs/manual-eq.md). */
@Serializable
data class EqBandDto(
    val type: String = "PK",
    val fc: Double = 1000.0,
    val gain: Double = 0.0,
    val q: Double = 1.0,
    val enabled: Boolean = true,
)

/** An EQ as the engine reads and writes it: {"preamp", "bands", "warnings"}. */
@Serializable
data class EqDocument(
    val preamp: Double = 0.0,
    val bands: List<EqBandDto> = emptyList(),
    val warnings: List<String> = emptyList(),
)

// ---- presets (the preset library; see docs/presets.md)

/**
 * A saved or downloaded preset. [id] is kept as the JSON primitive the engine sent, so a numeric or string id
 * goes back to the bridge unchanged (see [idArg]). Unknown fields (created, updated, ...) are ignored.
 */
@Serializable
data class PresetDto(
    val id: JsonPrimitive = JsonPrimitive(""),
    val name: String = "",
    val eq: EqDocument = EqDocument(),
    val source: String = "mine",
    val author: String = "",
    val details: String = "",
    val kind: String = "",
    val favourite: Boolean = false,
    val notes: String = "",
) {
    /** The id as text, for comparing presets. */
    val key: String get() = id.content

    /** The id as the bridge takes it (a number stays a number). */
    val idArg: Any get() = idArgOf(id)
}

/**
 * A Discover-online search result. Only the fields the screen shows are read; [raw] keeps the whole result as
 * the engine sent it, because `online_open` takes that JSON back.
 */
@Serializable
data class OnlineResultDto(
    val id: JsonPrimitive = JsonPrimitive(""),
    val name: String = "",
    val source: String = "",
    val author: String = "",
    val details: String = "",
    val kind: String = "",
    @Transient val raw: String = "",
)

/** What `presets_import_all` reports: presets added, ones already in My Library, and the engine's warnings. */
@Serializable
data class ImportResult(val added: Int = 0, val skipped: Int = 0, val warnings: List<String> = emptyList())

/** What `presets_import_text` reports: the new preset and the lines the engine could not read. */
@Serializable
data class ImportTextResult(val preset: PresetDto = PresetDto(), val warnings: List<String> = emptyList())

// ---- device EQ (hardware PEQ over USB; see docs/device-peq.md and the hw_* calls in ENGINE_API.md)

@Serializable
data class DeviceSlotDto(val id: Int, val name: String = "", val writable: Boolean = false)

/** What `hw_identify` returns. The raw JSON text goes back to every other hw_* call, which re-identifies from it. */
@Serializable
data class DeviceInfoDto(
    val key: String = "",
    val vid: Int = 0,
    val pid: Int = 0,
    val product: String = "",
    val manufacturer: String = "",
    val family: String = "",
    val model: String = "",
    val supported: Boolean = false,
    val note: String = "",
    val types: List<String> = emptyList(),
    @SerialName("disabled_slot") val disabledSlot: Int? = null,
    @SerialName("max_bands") val maxBands: Int = 0,
    val slots: List<DeviceSlotDto> = emptyList(),
    @SerialName("pregain_min") val pregainMin: Double = 0.0,
    @SerialName("pregain_max") val pregainMax: Double = 0.0,
)

/** `hw_read`: the active slot (null if the device can't say), its EQ in the editor's shape, the device's pre-gain. */
@Serializable
data class HwReadDto(
    val slot: Int? = null,
    val eq: EqDocument = EqDocument(),
    val pregain: Double = 0.0,
    val freqs: List<Double> = emptyList(),
    @SerialName("curve_db") val curveDb: List<Double> = emptyList(),
    /** `hw_read_all` only: how many slots were read, and the slots this unit doesn't have (hidden). */
    val read: Int = 0,
    val missing: List<Int> = emptyList(),
)

/** `hw_fit`: what the device would store, and what had to change. */
@Serializable
data class HwFitDto(val eq: EqDocument = EqDocument(), val warnings: List<String> = emptyList())

@Serializable
data class HwWriteDto(
    val backup: String = "",
    val verified: Boolean = false,
    val diffs: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
)

@Serializable
data class HwRestoreDto(
    val restored: String = "",
    val slot: Int = 0,
    val verified: Boolean = false,
    val diffs: List<String> = emptyList(),
    /** The active slot read back after the restore (and the optional re-activation); null if the device can't say. */
    val active: Int? = null,
)

@Serializable
data class HwSlotDto(val slot: Int? = null)

@Serializable
data class HwEnableDto(val enabled: Boolean = false, val slot: Int? = null)
