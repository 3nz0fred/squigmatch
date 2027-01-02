package app.squigmatch.shared

import kotlinx.serialization.SerialName
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonPrimitive
import app.squigmatch.shared.presets.idArgOf
import kotlinx.serialization.Serializable

// What the Python bridge returns (android/ENGINE_API.md), as Kotlin types.

/** The band colour schemes (band-colours.json, shared with the PC app); [names] in the order they are offered. */
@Serializable
data class BandColours(
    val scheme: String = "Sunrise",
    val names: List<String> = emptyList(),
    val stops: Map<String, List<String>> = emptyMap(),
    /** The colours in use as a scheme editor starts with them (2 to 5). */
    val editing: List<String> = emptyList(),
)

@Serializable
data class BandRamp(val colours: List<String> = emptyList())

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
    /** The measurements averaged into this side, in order (one for a plain load). */
    val stack: List<StackMember> = emptyList(),
    /** True when the stack was built by hand (+ Stack, Import file), not by Every reviewer. */
    val stacked: Boolean = false,
)

/** One measurement of a side's stack. [index] is what `stack_remove` takes. */
@Serializable
data class StackMember(
    val index: Int,
    val name: String = "",
    val reviewer: String = "",
    val variant: String = "",
    val rig: String = "",
    val local: Boolean = false,
) {
    /** "Hexa · R0 · mode: rumble": what the stack list shows. */
    fun title(): String = listOf(name, reviewer, variant).filter { it.isNotBlank() }.joinToString(" · ")
}

@Serializable
data class Prefs(val tilt: Double = 0.0, val bass: Double = 0.0, val treble: Double = 0.0, val eargain: Double = 0.0)

/** The Advanced limits (Hz and dB), as the engine holds them. */
@Serializable
data class Limits(
    val min: Double = 20.0,
    val max: Double = 16000.0,
    val boost: Double = 12.0,
    val cut: Double = -18.0,
    val q: Double = 10.0,
    val rolloff: Double = 8000.0,
    val cap: Double = 6.0,
)

/** A target curve as a profile keeps it: enough to find or rebuild it later. */
@Serializable
data class CurveRef(
    val name: String,
    val reviewer: String = "",
    val rig: String = "",
    @SerialName("base_url") val baseUrl: String = "",
    val url: String = "",
)

/** The settings as the user asked for them: a device that can't do a value overrides what is shown, never this. */
@Serializable
data class WishSettings(
    @SerialName("n_bands") val nBands: Int = 10,
    val limits: Limits = Limits(),
    @SerialName("use_shelves") val useShelves: Boolean = true,
)

@Serializable
data class Settings(
    @SerialName("n_bands") val nBands: Int = 10,
    val device: String = "",
    @SerialName("use_shelves") val useShelves: Boolean = true,
    /** The selected device is the connected USB/Bluetooth one (listed first, "(connected)"). */
    @SerialName("device_connected") val deviceConnected: Boolean = false,
    /** A connected device without both LSC and HSC keeps shelf filters off. */
    @SerialName("shelves_locked") val shelvesLocked: Boolean = false,
    /** The shelf switch as asked for: what a profile or default saves, not the value a device forced off. */
    @SerialName("shelves_wish") val shelvesWish: Boolean = true,
    @SerialName("max_out") val maxOut: Boolean = false,
    @SerialName("layer_prefs") val layerPrefs: Boolean = true,
    val prefs: Prefs = Prefs(),
    @SerialName("max_bands") val maxBands: Int = 100,
    val smoothing: Boolean = true,
    val agreement: Boolean = true,
    @SerialName("rig_comp") val rigComp: Boolean = true,
    /** Level match: "average" (300 Hz - 3 kHz) or "frequency" (at [normHz]). */
    @SerialName("norm_mode") val normMode: String = "average",
    @SerialName("norm_hz") val normHz: Int = 1000,
    val limits: Limits = Limits(),
    /** What the fit really uses: [limits], or Max out's own while it is on. */
    @SerialName("effective_limits") val effectiveLimits: Limits = Limits(),
    /** Low and high end of every limit for the chosen device, keyed like [Limits]'s fields. */
    @SerialName("limit_bounds") val limitBounds: Map<String, List<Double>> = emptyMap(),
    @SerialName("target_curve") val targetCurve: CurveRef? = null,
    /** The settings the chosen device fixes (greyed out, showing the device's value), keyed "boost", "cut", "q", "min", "max", "shelves", to the device's name. */
    val locked: Map<String, String> = emptyMap(),
    /** The user's own values (what a profile or default keeps) for settings a device overrides. */
    val wish: WishSettings = WishSettings(),
    /** The most bands the chosen device takes (chips above it are greyed). */
    @SerialName("band_cap") val bandCap: Int = 100,
    /** What ready-made EQ shapes must stay inside on the chosen device (null from an engine that doesn't say). */
    @SerialName("shape_limits") val shapeLimits: ShapeLimits? = null,
)

@Serializable
data class ShapeLimits(
    val shelves: Boolean = true,
    @SerialName("max_boost_db") val maxBoostDb: Double,
    @SerialName("max_cut_db") val maxCutDb: Double,
    @SerialName("min_q") val minQ: Double,
    @SerialName("max_q") val maxQ: Double,
    @SerialName("shelf_max_boost_db") val shelfMaxBoostDb: Double,
    @SerialName("shelf_max_cut_db") val shelfMaxCutDb: Double,
    @SerialName("shelf_min_q") val shelfMinQ: Double,
    @SerialName("shelf_max_q") val shelfMaxQ: Double,
)

/** One entry of the target-curve list. */
@Serializable
data class CurveEntry(
    val id: Int,
    val label: String,
    val name: String = "",
    val category: String = "",
    val reviewer: String = "",
    val rig: String = "",
    val starred: Boolean = false,
    val sources: Int = 1,
)

/** The low and high edge of the reviewers' spread, on the chart's grid. */
@Serializable
data class SpreadBand(val lo: List<Float?> = emptyList(), val hi: List<Float?> = emptyList())

/** One row of the By-frequency-range table; the numbers are null until both sides are loaded. */
@Serializable
data class RangeRow(
    val name: String,
    val lo: Double,
    val hi: Double,
    val src: Double? = null,
    val tgt: Double? = null,
    val needed: Double? = null,
    val err: Double? = null,
)

@Serializable
data class Format(val key: String, val label: String)

@Serializable
data class SavedItem(val id: Int, val label: String, val list: String)

@Serializable
data class Filter(val type: String, val fc: Double, val gain: Double, val q: Double, val role: String = "fitted")

@Serializable
data class Curves(
    @SerialName("fit_revision") val fitRevision: Int = 0,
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
    /** The error over the whole matched range (Match from..to), before and after the EQ. */
    @SerialName("error_full_before") val errorFullBefore: Double? = null,
    @SerialName("error_full_after") val errorFullAfter: Double? = null,
    /** The matched range in Hz (low, high). */
    @SerialName("range_hz") val rangeHz: List<Double> = listOf(20.0, 16000.0),
    /** Keyed "source" / "target"; only a side with several reviewers has a band. */
    val spread: Map<String, SpreadBand> = emptyMap(),
    val ranges: List<RangeRow> = emptyList(),
    /** Error after each band count of the last fit: [bands, dB]. */
    val history: List<List<Double>> = emptyList(),
    val notes: List<String> = emptyList(),
    val warn: String = "",
    @SerialName("fit_ok") val fitOk: Boolean = true,
    /** "converted 5128→711" when the rig converter was applied to the target ("" otherwise). */
    val converted: String = "",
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
    /** The connected device's own name: the first entry of [devices] (shown "(connected)"), or null. */
    val connected: String? = null,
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
    /** The EQ so far on the chart's grid (null before the first band), and the error after each band count. */
    val eq: List<Float?>? = null,
    val history: List<List<Double>> = emptyList(),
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
    @SerialName("can_disable") val canDisable: Boolean? = null,
    @SerialName("max_bands") val maxBands: Int = 0,
    val slots: List<DeviceSlotDto> = emptyList(),
    @SerialName("pregain_min") val pregainMin: Double = 0.0,
    @SerialName("pregain_max") val pregainMax: Double = 0.0,
    @SerialName("q_min") val qMin: Double = 0.0,
    @SerialName("q_max") val qMax: Double = 0.0,
    /** Bluetooth devices only (`hw_identify_bt`): "ble" or "spp" (the transport), the address, and whether silence must play while talking. */
    val bt: String = "",
    val address: String = "",
    @SerialName("needs_audio") val needsAudio: Boolean = false,
    /** The BLE channel commands go to, when the model has one of its own; empty: the usual one. */
    @SerialName("ble_write_uuid") val bleWriteUuid: String = "",
)

/** One entry from `eq_history_list`: a recent match or verified DAC write for Quick-Load. */
@Serializable
data class EqHistoryEntryDto(
    val id: String = "",
    val label: String = "",
    val source: String = "",
    val created: String = "",
    @SerialName("band_count") val bandCount: Int = 0,
    val preamp: Double = 0.0,
    val eq: EqDocument = EqDocument(),
)

/** `hw_read` / `hw_read_all` / `hw_read_slot`: the active slot (null if the device can't say), its EQ, pre-gain, DAC settings, and resolved slots. */
@Serializable
data class HwReadDto(
    val slot: Int? = null,
    val eq: EqDocument = EqDocument(),
    val pregain: Double = 0.0,
    val freqs: List<Double> = emptyList(),
    @SerialName("curve_db") val curveDb: List<Double> = emptyList(),
    val dac: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap()),
    val slots: List<DeviceSlotDto> = emptyList(),
    @SerialName("disabled_slot") val disabledSlot: Int? = null,
    /** `hw_read_all` / `hw_read_slot`: how many slots were read, and the slots this unit doesn't have (hidden). */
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
    val slot: Int? = null,
    val eq: EqDocument = EqDocument(),
    val pregain: Double = 0.0,
    val freqs: List<Double> = emptyList(),
    @SerialName("curve_db") val curveDb: List<Double> = emptyList(),
    val dac: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap()),
    val slots: List<DeviceSlotDto> = emptyList(),
    @SerialName("disabled_slot") val disabledSlot: Int? = null,
    /** False when the device couldn't be read again afterwards: keep the DAC settings already shown. */
    @SerialName("state_available") val stateAvailable: Boolean = true,
    @SerialName("name_result") val nameResult: String = "",
)

@Serializable
data class HwRestoreDto(
    val restored: String = "",
    val slot: Int = 0,
    /** What the slot held before this restore; restoring it undoes the restore. */
    @SerialName("replaced_backup") val replacedBackup: String = "",
    val warnings: List<String> = emptyList(),
    @SerialName("state_available") val stateAvailable: Boolean = true,
    val verified: Boolean = false,
    val diffs: List<String> = emptyList(),
    /** The active slot read back after the restore (and the optional re-activation); null if the device can't say. */
    val active: Int? = null,
    val eq: EqDocument = EqDocument(),
    val pregain: Double = 0.0,
    val freqs: List<Double> = emptyList(),
    @SerialName("curve_db") val curveDb: List<Double> = emptyList(),
    val dac: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap()),
    val slots: List<DeviceSlotDto> = emptyList(),
    @SerialName("disabled_slot") val disabledSlot: Int? = null,
)

@Serializable
data class HwSlotDto(
    val slot: Int? = null,
    val eq: EqDocument = EqDocument(),
    val pregain: Double = 0.0,
    val freqs: List<Double> = emptyList(),
    @SerialName("curve_db") val curveDb: List<Double> = emptyList(),
    val dac: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap()),
    val slots: List<DeviceSlotDto> = emptyList(),
    @SerialName("disabled_slot") val disabledSlot: Int? = null,
)

@Serializable
data class HwEnableDto(
    val enabled: Boolean = false,
    val slot: Int? = null,
    val eq: EqDocument = EqDocument(),
    val pregain: Double = 0.0,
    val freqs: List<Double> = emptyList(),
    @SerialName("curve_db") val curveDb: List<Double> = emptyList(),
    val dac: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap()),
    val slots: List<DeviceSlotDto> = emptyList(),
    @SerialName("disabled_slot") val disabledSlot: Int? = null,
)
