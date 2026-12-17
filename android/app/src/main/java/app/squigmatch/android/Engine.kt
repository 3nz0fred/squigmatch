package app.squigmatch.android

import android.content.Context
import com.chaquo.python.PyException
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import app.squigmatch.android.compare.CmpConverter
import app.squigmatch.android.compare.CmpImport
import app.squigmatch.android.compare.CmpRender
import app.squigmatch.android.compare.CmpSetRow
import app.squigmatch.android.compare.CmpShare
import app.squigmatch.android.compare.CmpState
import app.squigmatch.android.compare.parseCmpImport
import app.squigmatch.android.compare.parseConverter
import app.squigmatch.android.compare.parseCmpRender
import app.squigmatch.android.compare.parseCmpSets
import app.squigmatch.android.compare.parseCmpShare
import app.squigmatch.android.compare.parseCmpState
import app.squigmatch.android.device.CatalogueStatusDto
import app.squigmatch.android.device.DacSpecDto
import app.squigmatch.android.device.HwKnownDto
import app.squigmatch.android.device.HwPlanDto
import app.squigmatch.android.device.HwProbeDto
import app.squigmatch.android.presets.parseOnlineResults
import app.squigmatch.android.presets.parsePreset
import app.squigmatch.android.presets.parsePresetList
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
    fun stop(kind: String) { bridge.callAttr("stop", kind) }
    fun export(kind: String, format: String): ExportedFile = json.decodeFromString(call("export", kind, format))

    /** Parses Equalizer APO / AutoEQ text (or anything the bridge reads) into an EQ. Throws [EngineError]. */
    fun eqFromText(text: String): EqDocument = json.decodeFromString(call("eq_from_text", text))

    /** The fitted EQ of [kind] ("iem" or "headphone") as an editable EQ. Throws [EngineError] with no fit. */
    fun eqFromFit(kind: String): EqDocument = json.decodeFromString(call("eq_from_fit", kind))

    /** The EQ as file text in [format] ("apo", "autoeq" or "wavelet"); [eqJson] is an [EqDocument] as JSON. */
    fun eqExport(eqJson: String, format: String): ExportedFile = json.decodeFromString(call("eq_export", eqJson, format))

    // ---- presets (squigmatch/presets.py and online_presets.py through squigmatch_mobile/bridge.py)

    /** The library: [filter] "all" or "favourites"; [query] matches name, author and details ("" for all). */
    fun presetsList(filter: String, query: String): List<PresetDto> = parsePresetList(call("presets_list", filter, query))
    fun presetsSave(name: String, eqJson: String, kind: String): PresetDto = parsePreset(call("presets_save", name, eqJson, kind))
    fun presetsRename(id: Any, name: String) { call("presets_rename", id, name) }
    fun presetsDelete(id: Any) { call("presets_delete", id) }
    fun presetsFavourite(id: Any, on: Boolean) { call("presets_favourite", id, on) }
    fun presetsDuplicate(id: Any): PresetDto = parsePreset(call("presets_duplicate", id))
    fun presetsImportText(name: String, text: String): PresetDto = parsePreset(call("presets_import_text", name, text))
    fun presetsExportAll(which: String): ExportedFile = json.decodeFromString(call("presets_export_all", which))
    fun presetsImportAll(text: String): ImportResult = json.decodeFromString(call("presets_import_all", text))
    /** Like [presetsImportText], but with the engine's warnings (`presets_import_text` answers {"preset", "warnings"}). */
    fun presetsImportTextResult(name: String, text: String): ImportTextResult =
        json.decodeFromString(call("presets_import_text", name, text))
    /** An EQ as a file in [format] ("apo", "autoeq" or "wavelet"), named after [name] the way the PC app names it. */
    fun eqExportNamed(eqJson: String, name: String, format: String): ExportedFile =
        json.decodeFromString(call("eq_export_named", eqJson, name, format))

    /** Discover online. [source] "all", "autoeq" or "opra"; [kind] "iem", "headphone" or null for every kind. */
    fun onlineSearch(query: String, source: String, kind: String?): List<OnlineResultDto> =
        parseOnlineResults(call("online_search", query, source, kind))

    /** The result's preset (curve and stats) without saving anything. Its id is not a library id. */
    fun onlinePreview(result: String): PresetDto = parsePreset(call("online_preview", result))

    /** Copies the result into My Library and returns it. [result] is the search result's raw JSON. */
    fun onlineOpen(result: String): PresetDto = parsePreset(call("online_open", result))

    /** What a running download or search is doing, for the screen ("" when nothing). */
    fun onlineProgress(): String = call("online_progress")

    // ---- device EQ (squigmatch/hwpeq through bridge.py). [transport] is a UsbHidTransport; infoJson is what
    // hwIdentify returned. All of these block on the USB device: call them off the main thread, one at a time.

    /** The registry's verdict on one USB device, as raw JSON (parse with [parseDeviceInfo]). */
    fun hwIdentify(vid: Int, pid: Int, product: String, manufacturer: String, serial: String): String =
        call("hw_identify", vid, pid, product, manufacturer, serial)
    /** The registry's verdict on one bonded Bluetooth device, as raw JSON; null when it isn't a FiiO device. */
    fun hwIdentifyBt(name: String, address: String): String? = call("hw_identify_bt", name, address).takeIf { it != "null" }
    fun hwRead(transport: Any, infoJson: String): HwReadDto = json.decodeFromString(call("hw_read", transport, infoJson))
    /** Reads every slot (selecting each in turn, then the playing one again) and learns which slots don't exist. */
    fun hwReadAll(transport: Any, infoJson: String): HwReadDto =
        json.decodeFromString(call("hw_read_all", transport, infoJson))
    /** Lazily reads one slot without permanently changing the playing slot. */
    fun hwReadSlot(transport: Any, infoJson: String, slotId: Int): HwReadDto =
        json.decodeFromString(call("hw_read_slot", transport, infoJson, slotId))
    fun hwFit(eqJson: String, infoJson: String): HwFitDto = json.decodeFromString(call("hw_fit", eqJson, infoJson))
    fun hwWrite(transport: Any, infoJson: String, eqJson: String, slot: Int, label: String = ""): HwWriteDto =
        json.decodeFromString(call("hw_write", transport, infoJson, eqJson, slot, label))
    fun eqHistoryList(): List<EqHistoryEntryDto> = json.decodeFromString(call("eq_history_list"))
    fun eqHistoryClear() {
        call("eq_history_clear")
    }
    fun hwSelect(transport: Any, infoJson: String, slot: Int): HwSlotDto =
        json.decodeFromString(call("hw_select", transport, infoJson, slot))
    fun hwEnable(transport: Any, infoJson: String, on: Boolean): HwEnableDto =
        json.decodeFromString(call("hw_enable", transport, infoJson, on))
    /** Writes the newest backup back; [thenSlot] (if not null) is made active afterwards (an undo of a write). */
    fun hwRestore(transport: Any, infoJson: String, thenSlot: Int? = null): HwRestoreDto =
        json.decodeFromString(call("hw_restore", transport, infoJson, thenSlot))
    /** The fit preview for [eqJson] on this device: 3 to 7 seconds when the EQ has to be re-fitted. No transport. */
    fun hwPlan(eqJson: String, infoJson: String): HwPlanDto = json.decodeFromString(call("hw_plan", eqJson, infoJson))
    /** What each slot of the device last held, as the engine remembers it. No transport. */
    fun hwKnown(infoJson: String): HwKnownDto = json.decodeFromString(call("hw_known", infoJson))
    /** Notes what [slot] holds (the engine does this itself after reads, writes and restores). */
    fun hwRemember(infoJson: String, slot: Int, eqJson: String, source: String) {
        call("hw_remember", infoJson, slot, eqJson, source)
    }
    /** Does this look like a DAC or dongle rather than a mouse or keyboard receiver? */
    fun hwAudio(infoJson: String): Boolean = call("hw_audio", infoJson) == "true"
    /** The DAC settings (name -> value) as a JSON object; empty when the device has none. */
    fun hwDac(transport: Any, infoJson: String): JsonObject = obj(call("hw_dac", transport, infoJson))
    fun hwSetDac(transport: Any, infoJson: String, name: String, valueJson: String): JsonObject =
        obj(call("hw_set_dac", transport, infoJson, name, valueJson))
    /** The friendly name and choices of each DAC setting the desktop knows (name -> spec). Needs no transport. */
    fun hwDacLabels(): Map<String, DacSpecDto> = json.decodeFromString(call("hw_dac_labels"))
    /** The names the user gave the slots of this device (slot id -> name), kept on this phone. Needs no transport. */
    fun hwNames(infoJson: String): Map<Int, String> = json.decodeFromString(call("hw_names", infoJson))
    /** Names a slot ("" = default name) and returns every name of the device, as [hwNames]. */
    fun hwRename(infoJson: String, slot: Int, name: String): Map<Int, String> =
        json.decodeFromString(call("hw_rename", infoJson, slot, name))
    /** Text for "Copy device report"; [extra] is the USB interface description. Needs no transport. */
    fun hwReport(infoJson: String, extra: String): String = call("hw_report", infoJson, extra)

    /** Which device list is in use (built in or downloaded). Needs no transport or network. */
    fun hwCatalogueStatus(): CatalogueStatusDto = json.decodeFromString(call("hw_catalogue_status"))
    /** Downloads the newer device list if one is due (always when [force]); up to ~15 s, so not on the main thread. */
    fun hwCatalogueRefresh(force: Boolean): CatalogueStatusDto =
        json.decodeFromString(call("hw_catalogue_refresh", force))
    /** Read-only probe of any HID device, supported or not: the text to send for support. Blocks up to ~15 s. */
    fun hwProbe(transport: Any, infoJson: String, descriptorB64: String): HwProbeDto =
        json.decodeFromString(call("hw_probe", transport, infoJson, descriptorB64))

    /** The APK's hash from a release's SHA256SUMS, only if its signature is SquigMatch's; throws EngineError otherwise. */
    fun updateExpectedSha256(sums: ByteArray, signature: String, apkName: String): String =
        call("update_expected_sha256", android.util.Base64.encodeToString(sums, android.util.Base64.NO_WRAP), signature, apkName)

    // ---- local files, stacks and the library browser (bridge.py: load_local .. browse_brands)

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
    /** The browser's rows for [filters] (see [app.squigmatch.android.ui.BrowseFilters]); no network. */
    fun browse(kind: String, filters: app.squigmatch.android.ui.BrowseFilters, limit: Int? = null): app.squigmatch.android.ui.BrowseResult =
        app.squigmatch.android.ui.parseBrowseResult(call("browse", kind, filters.toJson(limit).toString()))
    fun browseBrands(kind: String, scope: String): List<String> = json.decodeFromString(call("browse_brands", kind, scope))

    // ---- Compare (squigmatch/compare.py through bridge.cmp_*). Every call that takes `cap` is given the phone's limit.

    fun cmpGet(cap: Int): CmpState = parseCmpState(call("cmp_get", cap))
    /** Adds one variant of an index entry (an id from search or browse). Blocks (download). Throws at the cap. */
    fun cmpAdd(kind: String, entryId: Int, variant: Int, cap: Int): CmpState =
        parseCmpState(call("cmp_add", kind, """{"id":$entryId}""", variant, cap))
    /** Adds a target curve: [targetId] is a `targetCurves` id, or a saved reference's JSON. Blocks. */
    fun cmpAddTarget(targetId: Any, kind: String, cap: Int): CmpState = parseCmpState(call("cmp_add_target", targetId, kind, cap))
    // References, tilt and the rig converter (cmp_ref_*, rig_converter*): android/ENGINE_API.md
    fun cmpRefAddTarget(targetId: Any, kind: String, cap: Int): CmpState = parseCmpState(call("cmp_ref_add_target", targetId, kind, cap))
    fun cmpRefRemove(id: String, cap: Int): CmpState = parseCmpState(call("cmp_ref_remove", id, cap))
    fun cmpRefSet(patchJson: String, cap: Int): CmpState = parseCmpState(call("cmp_ref_set", patchJson, cap))
    fun rigConverter(): CmpConverter = parseConverter(call("rig_converter"))
    fun rigConverterImport(text: String, acknowledged: Boolean): CmpConverter = parseConverter(call("rig_converter_import", text, acknowledged))
    fun rigConverterRemove(): CmpConverter = parseConverter(call("rig_converter_remove"))

    fun cmpAddLocal(name: String, text: String, cap: Int): CmpState = parseCmpState(call("cmp_add_local", name, text, cap))
    fun cmpSet(patchJson: String, cap: Int): CmpState = parseCmpState(call("cmp_set", patchJson, cap))
    fun cmpRemove(id: String, cap: Int): CmpState = parseCmpState(call("cmp_remove", id, cap))
    fun cmpClear(keepPinned: Boolean, cap: Int): CmpState = parseCmpState(call("cmp_clear", keepPinned, cap))
    fun cmpRender(points: Int, cap: Int): CmpRender = parseCmpRender(call("cmp_render", points, cap))
    fun cmpShare(): CmpShare = parseCmpShare(call("cmp_share"))
    /** Opens a share code or squig link; [mode] "replace" or "add". Blocks (downloads every curve). */
    fun cmpImportShare(text: String, mode: String, cap: Int): CmpImport = parseCmpImport(call("cmp_import_share", text, mode, cap))
    fun cmpCsv(): ExportedFile = json.decodeFromString(call("cmp_csv"))
    fun cmpSetsList(): List<CmpSetRow> = parseCmpSets(call("cmp_sets_list"))
    fun cmpSetsSave(name: String): CmpSetRow = json.decodeFromString(call("cmp_sets_save", name))
    fun cmpSetsLoad(setId: String, cap: Int): CmpImport = parseCmpImport(call("cmp_sets_load", setId, cap))
    fun cmpSetsDelete(setId: String): List<CmpSetRow> = parseCmpSets(call("cmp_sets_delete", setId))
    /** Puts a curve on [side] of the [kind] Match session (a target curve only as the target). */
    fun cmpToMatch(curveId: String, kind: String, side: String): EngineState = parse(call("cmp_to_match", curveId, kind, side))

    private fun call(name: String, vararg args: Any?): String = try {
        bridge.callAttr(name, *args).toString()
    } catch (e: PyException) {
        // "ValueError: message" -> "message": the engine's messages are written for people
        throw EngineError(e.message?.substringAfter(": ", e.message ?: "")?.trim().orEmpty().ifEmpty { "Something went wrong." })
    }

    private fun parse(text: String): EngineState = json.decodeFromString(text)
    private fun obj(text: String): JsonObject = json.parseToJsonElement(text).jsonObject

    companion object {
        /**
         * The engine's JSON. encodeDefaults: Python needs every field, and kotlinx leaves out values equal to the
         * default (a "PK" band was sent without "type": the fit import's "type" error, 9.0.0).
         */
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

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
