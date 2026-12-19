package app.squigmatch.shared.presets

import app.squigmatch.shared.OnlineResultDto
import app.squigmatch.shared.PresetDto
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray

// Parsing the bridge's presets and online-search JSON; shared so the desktop app reads the same replies.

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
