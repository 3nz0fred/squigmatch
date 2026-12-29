package app.squigmatch.shared.apo

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** `apo_desk_preview`: what a push to Equalizer APO would do. */
@Serializable
data class ApoPreviewDto(
    val file: String = "",
    val path: String = "",
    @SerialName("config_path") val configPath: String = "",
    val message: String = "",
    val warnings: List<String> = emptyList(),
    /** Outputs that will play this profile. */
    @SerialName("uses_file") val usesFile: List<String> = emptyList(),
    /** Outputs that stay on their own profile. */
    @SerialName("keeps_own") val keepsOwn: List<ApoOwnProfileDto> = emptyList(),
    @SerialName("not_installed") val notInstalled: List<String> = emptyList(),
    /** "none", "squigmatch" or "foreign". */
    val replaces: String = "none",
    @SerialName("needs_overwrite") val needsOverwrite: Boolean = false,
    @SerialName("config_changes") val configChanges: Boolean = false,
    @SerialName("first_time") val firstTime: Boolean = false,
    @SerialName("has_config") val hasConfig: Boolean = true,
    /** Stands for what this preview shows; the push gets it back and writes nothing if that no longer holds. */
    val seen: String = "",
)

@Serializable
data class ApoOwnProfileDto(val label: String = "", val file: String = "")

/** The engine's warnings without the two it words for itself that the question already shows as its own lines. */
fun ApoPreviewDto.otherWarnings(): List<String> = warnings.filterNot {
    keepsOwn.isNotEmpty() && it.startsWith("Keeping their own profile:") ||
        notInstalled.isNotEmpty() && it.startsWith("Equalizer APO isn't installed on")
}

/** `apo_desk_status`: the config folder, what is assigned in it and the outputs a push can be for. */
@Serializable
data class ApoStatusDto(
    val found: Boolean? = null,
    @SerialName("config_dir") val configDir: String = "",
    @SerialName("has_config") val hasConfig: Boolean = true,
    @SerialName("block_readable") val blockReadable: Boolean = true,
    /** What can be removed: guid "" is the profile for all (other) outputs. */
    val assignments: List<ApoAssignmentDto> = emptyList(),
    val outputs: List<ApoOutputDto> = emptyList(),
)

@Serializable
data class ApoAssignmentDto(val guid: String = "", val label: String = "", val file: String = "", val connected: Boolean = true)

/** The output's name as Settings' list and the "Remove?" question show it. */
val ApoAssignmentDto.name: String get() = label + if (connected) "" else " (not connected)"

@Serializable
data class ApoOutputDto(
    val guid: String = "",
    val label: String = "",
    val active: Boolean = true,
    @SerialName("apo_installed") val apoInstalled: Boolean? = null,
)

/** One entry of the push question's "Output" list; guid "" is all (other) outputs. */
data class ApoOutputChoice(val guid: String, val label: String)

/** The "Output" list, worded as the PC app words it. */
fun apoOutputChoices(status: ApoStatusDto): List<ApoOutputChoice> =
    listOf(ApoOutputChoice("", if (status.assignments.any { it.guid.isNotEmpty() }) "All other outputs" else "All outputs")) +
        status.outputs.map {
            ApoOutputChoice(
                it.guid,
                it.label + (if (it.active) "" else " (not connected)") + (if (it.apoInstalled == false) " (Equalizer APO not installed)" else ""),
            )
        }
