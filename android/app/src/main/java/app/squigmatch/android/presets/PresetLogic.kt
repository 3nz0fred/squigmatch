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
