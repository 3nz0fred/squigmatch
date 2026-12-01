package app.squigmatch.android

import android.content.Context
import com.chaquo.python.PyException
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject

/**
 * The matching engine: the same Python code as the PC app, run by Chaquopy.
 *
 * Every call goes through `squigmatch_mobile/bridge.py` and returns JSON (see android/ENGINE_API.md).
 * Blocking calls (index, downloads, fits) must be made off the main thread; the ViewModel does that.
 * Python errors come back as [EngineError] with the engine's own message.
 */
class Engine private constructor(private val bridge: PyObject) {

    class EngineError(message: String) : Exception(message)

    fun loadIndex(kind: String, force: Boolean = false): JsonObject = obj(call("load_index", kind, force))
    fun progress(kind: String): String = call("progress", kind)
    fun search(kind: String, text: String): List<SearchHit> = json.decodeFromString(call("search", kind, text))
    fun load(kind: String, side: String, id: Int, variant: Int, every: Boolean): EngineState =
        parse(call("load", kind, side, id, variant, every))
    fun loadSaved(kind: String, side: String, savedId: Int): EngineState = parse(call("load_saved", kind, side, savedId))
    fun state(kind: String): EngineState = parse(call("state", kind))
    fun swap(kind: String): EngineState = parse(call("swap", kind))
    fun toggleList(kind: String, side: String, name: String): EngineState = parse(call("toggle_list", kind, side, name))
    fun setSettings(kind: String, settings: JsonObject): EngineState =
        parse(call("set_settings", kind, settings.toString()))
    fun fit(kind: String): FitOutcome = json.decodeFromString(call("fit", kind))
    fun fitProgress(kind: String): FitProgress = json.decodeFromString(call("fit_progress", kind))
    fun stop(kind: String) { bridge.callAttr("stop", kind) }
    fun export(kind: String, format: String): ExportedFile = json.decodeFromString(call("export", kind, format))

    /** Parses Equalizer APO / AutoEQ text (or anything the bridge reads) into an EQ. Throws [EngineError]. */
    fun eqFromText(text: String): EqDocument = json.decodeFromString(call("eq_from_text", text))

    /** The fitted EQ of [kind] ("iem" or "headphone") as an editable EQ. Throws [EngineError] with no fit. */
    fun eqFromFit(kind: String): EqDocument = json.decodeFromString(call("eq_from_fit", kind))

    /** The EQ as file text in [format] ("apo", "autoeq" or "wavelet"); [eqJson] is an [EqDocument] as JSON. */
    fun eqExport(eqJson: String, format: String): ExportedFile = json.decodeFromString(call("eq_export", eqJson, format))

    private fun call(name: String, vararg args: Any): String = try {
        bridge.callAttr(name, *args).toString()
    } catch (e: PyException) {
        // "ValueError: message" -> "message": the engine's messages are written for people
        throw EngineError(e.message?.substringAfter(": ", e.message ?: "")?.trim().orEmpty().ifEmpty { "Something went wrong." })
    }

    private fun parse(text: String): EngineState = json.decodeFromString(text)
    private fun obj(text: String): JsonObject = json.parseToJsonElement(text).jsonObject

    companion object {
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

        @Volatile private var instance: Engine? = null

        /** Start Python once and point the engine's data folder at the app's private files. */
        fun get(context: Context): Engine = instance ?: synchronized(this) {
            instance ?: run {
                if (!Python.isStarted()) Python.start(AndroidPlatform(context.applicationContext))
                val bridge = Python.getInstance().getModule("squigmatch_mobile.bridge")
                // The earlier (Toga) app kept its caches and lists in files/data/squigmatch: use the same
                // folder, so updating keeps My IEMs and Favourites.
                bridge.callAttr("start", context.filesDir.resolve("data/squigmatch").absolutePath)
                Engine(bridge).also { instance = it }
            }
        }

        fun settings(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject(block)
    }
}
