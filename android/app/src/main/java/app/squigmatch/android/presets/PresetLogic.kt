package app.squigmatch.android.presets

import app.squigmatch.android.EqBandDto
import app.squigmatch.android.EqDocument
import app.squigmatch.android.OnlineResultDto
import app.squigmatch.android.PresetDto
import app.squigmatch.android.eq.EqBand
import app.squigmatch.android.eq.EqState
import app.squigmatch.android.eq.MAX_BANDS
import app.squigmatch.android.eq.PREAMP_MAX
import app.squigmatch.android.eq.PREAMP_MIN
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.longOrNull
import kotlin.math.abs

// Pure presets logic (no Android imports): parsing the bridge's JSON, labels, chip values and the
// "fits the editor" rules. Unit tested in src/test.

private val presetJson = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }

/** `presets_list` → presets. */
fun parsePresetList(text: String): List<PresetDto> =
    presetJson.decodeFromString(ListSerializer(PresetDto.serializer()), text)

/** One preset (`presets_save`, `online_open`, ...). */
fun parsePreset(text: String): PresetDto = presetJson.decodeFromString(PresetDto.serializer(), text)

/** `online_search` → results; each keeps its raw JSON for `online_open`. */
fun parseOnlineResults(text: String): List<OnlineResultDto> =
    presetJson.parseToJsonElement(text).jsonArray.map { element ->
        presetJson.decodeFromJsonElement(OnlineResultDto.serializer(), element).copy(raw = element.toString())
    }

/** The id as the bridge takes it back: a number stays a number, anything else goes as text. */
fun idArgOf(id: JsonPrimitive): Any = if (id.isString) id.content else id.longOrNull ?: id.content

/** Label for a preset's source: "mine" → Mine, "autoeq" → AutoEQ, "opra" → OPRA. */
fun sourceLabel(source: String): String = when (source) {
    "mine" -> "Mine"
    "autoeq" -> "AutoEQ"
    "opra" -> "OPRA"
    else -> source.ifBlank { "Other" }
}

/** Source chips for Discover online: the value the bridge takes, and its label. */
val SOURCE_CHIPS: List<Pair<String, String>> = listOf("all" to "All", "autoeq" to "AutoEQ", "opra" to "OPRA")

/** Kind chips for Discover online: null means every kind. */
val KIND_CHIPS: List<Pair<String?, String>> = listOf(null to "All", "iem" to "IEMs", "headphone" to "Headphones")

/** Whether the EQ fits the editor's band limit (the "Fits 12 bands" tile). */
fun eqFits(doc: EqDocument, limit: Int = MAX_BANDS): Boolean = doc.bands.size <= limit

/** The number of enabled filters (the "Filters" tile). */
fun enabledFilters(doc: EqDocument): Int = doc.bands.count { it.enabled }

/** The preset's EQ as the editor's state (values clamped to the editor's limits), for the read-only graph. */
fun presetEqState(doc: EqDocument): EqState = EqState(
    bands = doc.bands.map { EqBand(it.type, it.fc, it.gain, it.q, it.enabled).clamped() },
    preamp = doc.preamp.coerceIn(PREAMP_MIN, PREAMP_MAX),
)

/**
 * The [limit] strongest bands, in their original order. Enabled bands come first, then the largest
 * |gain|. A list that already fits is returned as it is.
 */
fun List<EqBandDto>.keepStrongest(limit: Int = MAX_BANDS): List<EqBandDto> {
    if (size <= limit) return this
    val order = indices.sortedWith(
        compareByDescending<Int> { this[it].enabled }.thenByDescending { abs(this[it].gain) },
    )
    val keep = order.take(limit).toSet()
    return filterIndexed { i, _ -> i in keep }
}

/** Presets of [kind] ("iem" or "headphone"); null (or blank) keeps every kind. Presets saved without a kind only show under All. */
fun List<PresetDto>.ofKind(kind: String?): List<PresetDto> = if (kind.isNullOrBlank()) this else filter { it.kind == kind }

/** Why [query] cannot be searched online, or null when it can. One character is enough, as on the PC. */
fun onlineQueryProblem(query: String): String? = if (query.isBlank()) "Type a name to search, e.g. HD 650." else null

/** The explanation under the "Fits 12 bands" tile: what the limit is, and for a preset over it how many bands it has. */
fun fitsHint(bandCount: Int, limit: Int = MAX_BANDS): String {
    val base = "The EQ editor holds $limit bands. Opening a preset with more keeps the $limit strongest and says so."
    return if (bandCount > limit) "This preset has $bandCount bands. $base" else base
}

/** What an import tells the user: the headline and any lines the engine could not use. */
data class ImportReport(val headline: String, val warnings: List<String> = emptyList())

/** A `.json` library import: how many were added, how many were already in My Library, and the engine's warnings. */
fun libraryImportReport(added: Int, skipped: Int, warnings: List<String>): ImportReport =
    ImportReport("Imported $added ${if (added == 1) "preset" else "presets"}; $skipped already in My Library.", warnings)

/** A text import: the preset's name and the lines that were skipped. */
fun textImportReport(name: String, warnings: List<String>): ImportReport =
    ImportReport("Imported “$name” into My Library.", warnings)

/** The preset name for an imported file: the file name without its extension. */
fun importName(fileName: String): String {
    val stem = fileName.substringBeforeLast('.', fileName).trim()
    return stem.ifEmpty { "Imported EQ" }
}
