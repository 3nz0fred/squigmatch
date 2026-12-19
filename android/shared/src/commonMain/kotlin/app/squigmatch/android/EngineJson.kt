package app.squigmatch.android

import kotlinx.serialization.json.Json

/**
 * The engine's JSON, shared by every platform (Chaquopy on Android, the worker process on desktop).
 * encodeDefaults: Python needs every field, and kotlinx leaves out values equal to the default (a "PK" band was sent
 * without "type": the fit import's "type" error, 9.0.0).
 */
object EngineJson {
    val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
}
