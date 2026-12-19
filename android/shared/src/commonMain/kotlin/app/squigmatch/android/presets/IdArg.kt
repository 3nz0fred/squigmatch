package app.squigmatch.android.presets

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** The id as the bridge takes it back: a number stays a number, anything else goes as text. */
fun idArgOf(id: JsonPrimitive): Any = if (id.isString) id.content else id.longOrNull ?: id.content
