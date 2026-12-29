package app.squigmatch.shared.device

import app.squigmatch.shared.EqDocument
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.Serializable

/**
 * `hw_plan`: what the device would store for an EQ and how close that is. The curves are dB at [freqs] (about 256
 * log-spaced points), "Your EQ" ([originalDb]) against "On the device" ([deviceDb]).
 */
@Serializable
data class HwPlanDto(
    val eq: EqDocument = EqDocument(),
    val warnings: List<String> = emptyList(),
    /** "direct" (only rounding), "trimmed" (strongest bands kept, clamped) or "refit" (re-fitted to the same curve). */
    val method: String = "direct",
    val reasons: List<String> = emptyList(),
    @SerialName("rms_db") val rmsDb: Double = 0.0,
    @SerialName("max_db") val maxDb: Double = 0.0,
    @SerialName("max_at_hz") val maxAtHz: Double = 0.0,
    val exact: Boolean = false,
    val freqs: List<Double> = emptyList(),
    @SerialName("original_db") val originalDb: List<Double> = emptyList(),
    @SerialName("device_db") val deviceDb: List<Double> = emptyList(),
)

/** One remembered slot from `hw_known`. [saved] is ISO-8601 local time, [source] "read", "written" or "restored". */
@Serializable
data class KnownSlotDto(
    val slot: Int,
    val eq: EqDocument = EqDocument(),
    val pregain: Double = 0.0,
    val saved: String = "",
    val source: String = "read",
    @SerialName("curve_db") val curveDb: List<Double> = emptyList(),
)

@Serializable
data class HwKnownDto(
    val freqs: List<Double> = emptyList(),
    val slots: List<KnownSlotDto> = emptyList(),
    /** Slots the model lists but this unit refused when every slot was read: hidden from the screen. */
    val missing: List<Int> = emptyList(),
)

/** One choice of a DAC setting from `hw_dac_labels`: [value] goes back to `hw_set_dac`, [label] is what the user reads. */
@Serializable
data class DacOptionDto(val value: JsonElement, val label: String)

/** How the desktop names a DAC setting and what it lets the user pick (an empty [options] = a free value). */
@Serializable
data class DacSpecDto(val label: String, val options: List<DacOptionDto> = emptyList())

/** `hw_catalogue_status` / `hw_catalogue_refresh`: which device list the engine identifies USB devices with. */
@Serializable
data class CatalogueStatusDto(
    val version: Int = 0,
    /** "downloaded" or "built-in". */
    val source: String = "built-in",
    val devices: Int = 0,
    /** ISO-8601 time of the last check, or null. */
    val checked: String? = null,
    val error: String? = null,
    val skipped: List<String> = emptyList(),
)

/** "Device list v12 \u00b7 downloaded 2026-12-05" or "Built-in device list". */
fun catalogueLine(c: CatalogueStatusDto): String =
    if (c.source == "downloaded") {
        val date = c.checked?.take(10)?.takeIf { it.isNotBlank() }
        "Device list v${c.version} \u00b7 downloaded" + (if (date != null) " $date" else "")
    } else "Built-in device list"

/** `hw_probe`: the read-only dump to send for support, and (when the engine recognised the device) a [suggestion]. */
@Serializable
data class HwProbeDto(val text: String = "", val suggestion: JsonObject? = null)

/** One saved copy of a slot, from `hw_backups`. [kind] "write": taken before a write; "restore": what a restore replaced. */
@Serializable
data class HwBackupDto(
    val path: String = "",
    val slot: Int = 0,
    @SerialName("slot_name") val slotName: String = "",
    val saved: String = "",
    val kind: String = "write",
    val bands: Int = 0,
    val pregain: Double = 0.0,
    val summary: String = "",
)

@Serializable
data class HwBackupsDto(val backups: List<HwBackupDto> = emptyList())
