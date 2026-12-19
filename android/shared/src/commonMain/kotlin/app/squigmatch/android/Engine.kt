package app.squigmatch.android

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Carries one engine call to the Python engine and returns the bridge's text. Android: Chaquopy (in-process, ChaquopyBridge in :app).
 * Desktop: a Python worker process (SidecarBridge). The call blocks, so make it off the UI thread; calls may overlap
 * (progress polling runs beside a long load or fit). Failures are thrown as [Engine.EngineError] with the engine's message.
 * Argument values: null, Boolean, Int, Long, Double, String, JsonElement (and, on Android only, a live transport object).
 */
interface EngineBridge {
    fun call(fn: String, args: List<Any?>): String
}

/**
 * The matching engine: the same Python code as the PC app, behind an [EngineBridge].
 *
 * Every call goes through `squigmatch_mobile/bridge.py` and returns JSON (see android/ENGINE_API.md).
 * Blocking calls (index, downloads, fits) must be made off the main thread; the ViewModel does that.
 * Python errors come back as [EngineError] with the engine's own message.
 */
class Engine(private val bridge: EngineBridge) {


    class EngineError(message: String) : Exception(message)

    fun loadIndex(kind: String, force: Boolean = false): JsonObject = obj(call("load_index", kind, force))
    fun progress(kind: String): String = call("progress", kind)
    fun search(kind: String, text: String): List<SearchHit> = json.decodeFromString(call("search", kind, text))
    fun load(kind: String, side: String, id: Int, variant: Int, every: Boolean): EngineState =
        parse(call("load", kind, side, id, variant, every))
    fun loadSaved(kind: String, side: String, savedId: Int): EngineState = parse(call("load_saved", kind, side, savedId))
    fun state(kind: String): EngineState = parse(call("state", kind))
    /** Offers the connected EQ device ([infoJson]: hw_identify's JSON; null clears it) in both Fit device lists. */
    fun setConnectedDevice(infoJson: String?) { call("set_connected_device", infoJson) }
    fun swap(kind: String): EngineState = parse(call("swap", kind))
    fun toggleList(kind: String, side: String, name: String): EngineState = parse(call("toggle_list", kind, side, name))
    fun setSettings(kind: String, settings: JsonObject): EngineState =
        parse(call("set_settings", kind, settings.toString()))
    /** The target curves, standard targets first and starred ones before those. Blocks the first time (network). */
    fun targetCurves(kind: String, force: Boolean = false): List<CurveEntry> =
        json.decodeFromString(call("target_curves", kind, force))
    /** The last list again, in the order the current stars give. Fast. */
    fun targetCurveList(kind: String): List<CurveEntry> = json.decodeFromString(call("target_curve_list", kind))
    /** Makes list entry [id] the target. Blocks (downloads the curve). */
    fun loadCurve(kind: String, id: Int): EngineState = parse(call("load_curve", kind, id))
    /** Makes a saved target curve (from a profile) the target. Blocks (downloads the curve). */
    fun loadCurveRef(kind: String, ref: CurveRef): EngineState =
        parse(call("load_curve_ref", kind, json.encodeToString(CurveRef.serializer(), ref)))
    fun fit(kind: String): FitOutcome = json.decodeFromString(call("fit", kind))
    fun fitProgress(kind: String): FitProgress = json.decodeFromString(call("fit_progress", kind))
    fun stop(kind: String) { call("stop", kind) }
    fun export(kind: String, format: String): ExportedFile = json.decodeFromString(call("export", kind, format))

    /** Parses Equalizer APO / AutoEQ text (or anything the bridge reads) into an EQ. Throws [EngineError]. */
    fun eqFromText(text: String): EqDocument = json.decodeFromString(call("eq_from_text", text))

    /** The fitted EQ of [kind] ("iem" or "headphone") as an editable EQ. Throws [EngineError] with no fit. */
    fun eqFromFit(kind: String): EqDocument = json.decodeFromString(call("eq_from_fit", kind))

    /** The EQ as file text in [format] ("apo", "autoeq" or "wavelet"); [eqJson] is an [EqDocument] as JSON. */
    fun eqExport(eqJson: String, format: String): ExportedFile = json.decodeFromString(call("eq_export", eqJson, format))

    fun presetsRename(id: Any, name: String) { call("presets_rename", id, name) }
    fun presetsDelete(id: Any) { call("presets_delete", id) }
    fun presetsFavourite(id: Any, on: Boolean) { call("presets_favourite", id, on) }
    fun presetsExportAll(which: String): ExportedFile = json.decodeFromString(call("presets_export_all", which))
    fun presetsImportAll(text: String): ImportResult = json.decodeFromString(call("presets_import_all", text))
    /** Like [presetsImportText], but with the engine's warnings (`presets_import_text` answers {"preset", "warnings"}). */
    fun presetsImportTextResult(name: String, text: String): ImportTextResult =
        json.decodeFromString(call("presets_import_text", name, text))
    /** An EQ as a file in [format] ("apo", "autoeq" or "wavelet"), named after [name] the way the PC app names it. */
    fun eqExportNamed(eqJson: String, name: String, format: String): ExportedFile =
        json.decodeFromString(call("eq_export_named", eqJson, name, format))

    /** What a running download or search is doing, for the screen ("" when nothing). */
    fun onlineProgress(): String = call("online_progress")

    // ---- device EQ (squigmatch/hwpeq through bridge.py). The calls that need a live USB transport (hwRead, hwWrite, hwProbe...) are Android-only: see EngineAndroid.kt in :app.

    /** The registry's verdict on one USB device, as raw JSON (parse with [parseDeviceInfo]). */
    fun hwIdentify(vid: Int, pid: Int, product: String, manufacturer: String, serial: String): String =
        call("hw_identify", vid, pid, product, manufacturer, serial)
    /** The registry's verdict on one bonded Bluetooth device, as raw JSON; null when it isn't a FiiO device. */
    fun hwIdentifyBt(name: String, address: String): String? = call("hw_identify_bt", name, address).takeIf { it != "null" }
    fun hwFit(eqJson: String, infoJson: String): HwFitDto = json.decodeFromString(call("hw_fit", eqJson, infoJson))
    fun eqHistoryList(): List<EqHistoryEntryDto> = json.decodeFromString(call("eq_history_list"))
    fun eqHistoryClear() {
        call("eq_history_clear")
    }
    /** Notes what [slot] holds (the engine does this itself after reads, writes and restores). */
    fun hwRemember(infoJson: String, slot: Int, eqJson: String, source: String) {
        call("hw_remember", infoJson, slot, eqJson, source)
    }
    /** Does this look like a DAC or dongle rather than a mouse or keyboard receiver? */
    fun hwAudio(infoJson: String): Boolean = call("hw_audio", infoJson) == "true"
    /** The names the user gave the slots of this device (slot id -> name), kept on this phone. Needs no transport. */
    fun hwNames(infoJson: String): Map<Int, String> = json.decodeFromString(call("hw_names", infoJson))
    /** Names a slot ("" = default name) and returns every name of the device, as [hwNames]. */
    fun hwRename(infoJson: String, slot: Int, name: String): Map<Int, String> =
        json.decodeFromString(call("hw_rename", infoJson, slot, name))
    /** Text for "Copy device report"; [extra] is the USB interface description. Needs no transport. */
    fun hwReport(infoJson: String, extra: String): String = call("hw_report", infoJson, extra)

    /** Uses a picked .txt / .csv file's [text] as the side ([mode] "replace") or adds it to the side's stack ("stack"). */
    fun loadLocal(kind: String, side: String, name: String, text: String, mode: String): EngineState =
        parse(call("load_local", kind, side, name, text, mode))
    /** Adds index entry [id] (one [variant]) to the side's stack. Blocks (download). */
    fun stackAdd(kind: String, side: String, id: Int, variant: Int): EngineState =
        parse(call("stack_add", kind, side, id, variant))
    /** Replaces the side with every reviewer's measurement of the loaded model. Blocks (downloads). */
    fun stackAll(kind: String, side: String): EngineState = parse(call("stack_all", kind, side))
    fun stackRemove(kind: String, side: String, index: Int): EngineState = parse(call("stack_remove", kind, side, index))
    fun stackClear(kind: String, side: String): EngineState = parse(call("stack_clear", kind, side))
    fun browseBrands(kind: String, scope: String): List<String> = json.decodeFromString(call("browse_brands", kind, scope))

    fun cmpCsv(): ExportedFile = json.decodeFromString(call("cmp_csv"))
    /** Puts a curve on [side] of the [kind] Match session (a target curve only as the target). */
    fun cmpToMatch(curveId: String, kind: String, side: String): EngineState = parse(call("cmp_to_match", curveId, kind, side))



    /** One bridge call by name; the typed methods above and the Android-only ones in :app are built on it. */
    fun call(name: String, vararg args: Any?): String = bridge.call(name, args.asList())

    private fun parse(text: String): EngineState = json.decodeFromString(text)
    private fun obj(text: String): JsonObject = json.parseToJsonElement(text).jsonObject

    companion object {
        /** The engine's JSON (shared; see EngineJson). */
        val json = EngineJson.json

        fun settings(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject(block)
    }
}
