package app.squigmatch.shared

import kotlinx.serialization.json.jsonPrimitive

import app.squigmatch.shared.apo.ApoPreviewDto
import app.squigmatch.shared.browse.BrowseFilters
import app.squigmatch.shared.browse.BrowseResult
import app.squigmatch.shared.browse.parseBrowseResult
import app.squigmatch.shared.compare.CmpConverter
import app.squigmatch.shared.compare.CmpImport
import app.squigmatch.shared.compare.CmpRender
import app.squigmatch.shared.compare.CmpSetRow
import app.squigmatch.shared.compare.CmpShare
import app.squigmatch.shared.compare.CmpState
import app.squigmatch.shared.compare.SimilarProgressDto
import app.squigmatch.shared.compare.SimilarResult
import app.squigmatch.shared.compare.parseCmpImport
import app.squigmatch.shared.compare.parseCmpRender
import app.squigmatch.shared.compare.parseCmpSets
import app.squigmatch.shared.compare.parseCmpShare
import app.squigmatch.shared.compare.parseCmpState
import app.squigmatch.shared.compare.parseConverter
import app.squigmatch.shared.compare.parseSimilarProgress
import app.squigmatch.shared.compare.parseSimilarResult
import app.squigmatch.shared.about.AboutDto
import app.squigmatch.shared.about.UpdateCheckDto
import app.squigmatch.shared.about.UpdateProgressDto
import app.squigmatch.shared.about.UpdateReadyDto
import app.squigmatch.shared.device.CatalogueStatusDto
import app.squigmatch.shared.device.DacSpecDto
import app.squigmatch.shared.device.DeskDeviceDto
import app.squigmatch.shared.device.HwBackupsDto
import app.squigmatch.shared.device.HwKnownDto
import app.squigmatch.shared.device.HwPlanDto
import app.squigmatch.shared.device.HwProbeDto
import app.squigmatch.shared.device.HwReadSlotDto
import app.squigmatch.shared.presets.parseOnlineResults
import app.squigmatch.shared.presets.parsePreset
import app.squigmatch.shared.presets.parsePresetList
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.jsonObject

/** `problem_details`: the machine-readable side of an engine error (see android/ENGINE_API.md). */
@kotlinx.serialization.Serializable
data class EngineProblem(val code: String = "", val data: JsonObject = JsonObject(emptyMap())) {
    fun text(key: String): String = (data[key] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
    fun int(key: String): Int? = (data[key] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
}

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


    open class EngineError(message: String) : Exception(message)

    /** The call was sent and no answer came (the engine stopped): it may or may not have run. */
    class EngineLost(message: String) : EngineError(message)

    fun loadIndex(kind: String, force: Boolean = false): JsonObject = obj(call("load_index", kind, force))
    fun progress(kind: String): String = call("progress", kind)
    fun search(kind: String, text: String): List<SearchHit> = json.decodeFromString(call("search", kind, text))
    fun load(kind: String, side: String, id: Int, variant: Int, every: Boolean): EngineState =
        parse(call("load", kind, side, id, variant, every))
    fun loadSaved(kind: String, side: String, savedId: Int): EngineState = parse(call("load_saved", kind, side, savedId))
    fun editFit(kind: String, row: Int, field: String, value: String, revision: Int): EngineState =
        parse(call("fit_edit", kind, row, field, value, revision))
    fun state(kind: String): EngineState = parse(call("state", kind))
    /** Offers the connected EQ device ([infoJson]: hw_identify's JSON; null clears it) in both Fit device lists. */
    fun setConnectedDevice(infoJson: String?) { call("set_connected_device", infoJson) }
    fun swap(kind: String): EngineState = parse(call("swap", kind))
    fun toggleEntry(kind: String, id: Int, variant: Int, whole: Boolean, label: String, name: String): EngineState {
        call("list_toggle_entry", kind, """{"id":$id,"variant":$variant,"whole":$whole,"label":${json.encodeToString(label)}}""", name)
        return state(kind)
    }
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

    /** Gives up on a Wavelet curve [eqFromText] is still fitting (a newer curve does that by itself). */
    fun eqFitStop() { call("eq_fit_stop") }

    fun bandColoursGet(): BandColours = json.decodeFromString(call("band_colours_get"))
    fun bandColoursSave(name: String, stops: List<String>): BandColours =
        json.decodeFromString(call("band_colours_save", name, json.encodeToString(stops)))
    fun bandColoursChoose(name: String): BandColours = json.decodeFromString(call("band_colours_choose", name))
    fun bandColoursDelete(name: String): BandColours = json.decodeFromString(call("band_colours_delete", name))
    /** The engine's ramp of [n] colours for these [stops], lowest frequency first. */
    fun bandColoursPreview(stops: List<String>, n: Int, light: Boolean): List<String> =
        json.decodeFromString<BandRamp>(call("band_colours_preview", json.encodeToString(stops), n, light)).colours

    /** The fitted EQ of [kind] ("iem" or "headphone") as an editable EQ. Throws [EngineError] with no fit. */
    fun eqFromFit(kind: String): EqDocument = json.decodeFromString(call("eq_from_fit", kind))

    /**
     * The whole fit, however many filters it has: for what plays or gets written to a device (Equalizer APO, Listen,
     * device writes). The editor and presets hold 12, so they use [eqFromFit].
     */
    fun eqFromFitFull(kind: String): EqDocument = json.decodeFromString(call("eq_from_fit", kind, true))

    /** The code and data behind an error [message] of an earlier call, or null when it has none. */
    fun problemDetails(message: String): EngineProblem? =
        (json.parseToJsonElement(call("problem_details", message)) as? JsonObject)
            ?.let { json.decodeFromJsonElement(EngineProblem.serializer(), it) }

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
    /** Desktop: what the engine copied from the Qt app at this start, for the user; null when nothing. Given once. */
    fun qtImportMessage(): String? = json.decodeFromString(call("qt_import_message"))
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
    fun cmpSetVariant(id: String, variant: Int, cap: Int) = parseCmpState(call("cmp_set_variant", id, variant, cap))
    fun cmpStack(ids: List<String>, kind: String, side: String): EngineState =
        parse(call("cmp_stack_to_match", json.encodeToString(ids), kind, side))
    fun cmpToMatch(curveId: String, kind: String, side: String): EngineState = parse(call("cmp_to_match", curveId, kind, side))



    /** One bridge call by name; the typed methods above and the Android-only ones in :app are built on it. */
    // ---- browse, compare, presets, online, device-EQ plan and updates: promoted from :app so every platform shares them.
    /** The library: [filter] "all" or "favourites"; [query] matches name, author and details ("" for all). */
    fun presetsList(filter: String, query: String): List<PresetDto> = parsePresetList(call("presets_list", filter, query))
    fun presetsSave(name: String, eqJson: String, kind: String): PresetDto = parsePreset(call("presets_save", name, eqJson, kind))
    fun presetsDuplicate(id: Any): PresetDto = parsePreset(call("presets_duplicate", id))
    fun presetsImportText(name: String, text: String): PresetDto = parsePreset(call("presets_import_text", name, text))
    /** Discover online. [source] "all", "autoeq" or "opra"; [kind] "iem", "headphone" or null for every kind. */
    fun onlineSearch(query: String, source: String, kind: String?): List<OnlineResultDto> =
        parseOnlineResults(call("online_search", query, source, kind))
    /** The result's preset (curve and stats) without saving anything. Its id is not a library id. */
    fun onlinePreview(result: String): PresetDto = parsePreset(call("online_preview", result))
    /** Copies the result into My Library and returns it. [result] is the search result's raw JSON. */
    fun onlineOpen(result: String): PresetDto = parsePreset(call("online_open", result))
    /** The fit preview for [eqJson] on this device: 3 to 7 seconds when the EQ has to be re-fitted. No transport. */
    fun hwPlan(eqJson: String, infoJson: String, label: String? = null): HwPlanDto =
        json.decodeFromString(if (label == null) call("hw_plan", eqJson, infoJson) else call("hw_plan", eqJson, infoJson, label))
    /** What each slot of the device last held, as the engine remembers it. No transport. */
    fun hwKnown(infoJson: String): HwKnownDto = json.decodeFromString(call("hw_known", infoJson))
    /** The friendly name and choices of each DAC setting the desktop knows (name -> spec). Needs no transport. */
    fun hwDacLabels(): Map<String, DacSpecDto> = json.decodeFromString(call("hw_dac_labels"))
    /** Which device list is in use (built in or downloaded). Needs no transport or network. */
    fun hwCatalogueStatus(): CatalogueStatusDto = json.decodeFromString(call("hw_catalogue_status"))
    /** Downloads the newer device list if one is due (always when [force]); up to ~15 s, so not on the main thread. */
    fun hwCatalogueRefresh(force: Boolean): CatalogueStatusDto =
        json.decodeFromString(call("hw_catalogue_refresh", force))
    /** The APK's hash from a release's SHA256SUMS, only if its signature is SquigMatch's; throws EngineError otherwise. */
    fun updateExpectedSha256(sums: ByteArray, signature: String, apkName: String): String =
        call("update_expected_sha256", java.util.Base64.getEncoder().encodeToString(sums), signature, apkName)
    /** The browser's rows for [filters] (see [BrowseFilters]); no network. */
    fun browse(kind: String, filters: BrowseFilters, limit: Int? = null, offset: Int = 0): BrowseResult =
        parseBrowseResult(call("browse", kind, filters.toJson(limit, offset).toString()))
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
    fun deriveConverter(a: String, b: String) = call("rig_converter_derive", a, b)
    fun deriveProgress() = json.parseToJsonElement(call("rig_converter_derive_progress")).jsonObject["message"]?.jsonPrimitive?.content.orEmpty()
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
    fun cmpSetsList(): List<CmpSetRow> = parseCmpSets(call("cmp_sets_list"))
    fun cmpSetsSave(name: String): CmpSetRow = json.decodeFromString(call("cmp_sets_save", name))
    fun cmpSetsLoad(setId: String, cap: Int): CmpImport = parseCmpImport(call("cmp_sets_load", setId, cap))
    fun cmpSetsDelete(setId: String): List<CmpSetRow> = parseCmpSets(call("cmp_sets_delete", setId))
    /** Ranks cached (and optionally bounded online) measurements by level-matched RMS closeness to [curveId]. */
    fun findSimilar(
        kind: String,
        curveId: Any,
        n: Int = 25,
        rangeKey: String = "10k",
        rigPolicy: String = "same",
        trebleHalf: Boolean = true,
        loHz: Double? = null,
        hiHz: Double? = null,
        fetchOnline: Boolean = true,
    ): SimilarResult = parseSimilarResult(
        call("find_similar", kind, curveId, n, rangeKey, rigPolicy, trebleHalf, loHz, hiHz, fetchOnline),
    )
    fun findSimilarProgress(): SimilarProgressDto = parseSimilarProgress(call("find_similar_progress"))
    fun findSimilarStop() { call("find_similar_stop") }
    /** Builds parametric EQ bands for the given shape IDs (see `squigmatch/data/eq_shapes.json`). */
    fun shapeBands(shapesJson: String, amount: Double = 4.0, reverse: Boolean = false, deviceJson: String? = null): List<EqBandDto> =
        json.decodeFromString(call("shape_bands", shapesJson, amount, reverse, deviceJson))

    // ---- desktop hardware PEQ (sidecar opens USB HID / Windows Bluetooth transports inside Python)
    fun hwDeskList(readDescriptors: Boolean = true): List<DeskDeviceDto> =
        json.decodeFromString(call("hw_desk_list", readDescriptors))
    fun hwDeskPresence(): List<DeskDeviceDto> = json.decodeFromString(call("hw_desk_presence"))
    fun hwDeskRead(path: String, infoJson: String): HwReadDto = json.decodeFromString(call("hw_desk_read", path, infoJson))
    fun hwDeskReadAll(path: String, infoJson: String): HwReadDto = json.decodeFromString(call("hw_desk_read_all", path, infoJson))
    fun hwDeskReadSlot(path: String, infoJson: String, slotId: Int): HwReadSlotDto =
        json.decodeFromString(call("hw_desk_read_slot", path, infoJson, slotId))
    fun hwDeskWrite(path: String, infoJson: String, eqJson: String, slot: Int, label: String = ""): HwWriteDto =
        json.decodeFromString(call("hw_desk_write", path, infoJson, eqJson, slot, label))
    fun hwDeskWriteNamed(path: String, infoJson: String, eqJson: String, slot: Int, label: String, name: String, kind: String): HwWriteDto =
        json.decodeFromString(call("hw_desk_write", path, infoJson, eqJson, slot, label, name, kind))
    fun hwDeskSelect(path: String, infoJson: String, slot: Int): HwSlotDto =
        json.decodeFromString(call("hw_desk_select", path, infoJson, slot))
    fun hwDeskEnable(path: String, infoJson: String, on: Boolean): HwEnableDto =
        json.decodeFromString(call("hw_desk_enable", path, infoJson, on))
    fun hwDeskRestore(path: String, infoJson: String, thenSlot: Int? = null, backupPath: String? = null): HwRestoreDto =
        json.decodeFromString(call("hw_desk_restore", path, infoJson, thenSlot, backupPath))
    /** This device's backups, newest first (no transport needed). */
    fun hwBackups(infoJson: String): HwBackupsDto = json.decodeFromString(call("hw_backups", infoJson))
    fun hwDeskDac(path: String, infoJson: String): JsonObject = obj(call("hw_desk_dac", path, infoJson))
    fun hwDeskSetDac(path: String, infoJson: String, name: String, valueJson: String): JsonObject =
        obj(call("hw_desk_set_dac", path, infoJson, name, valueJson))
    fun hwDeskProbe(path: String, infoJson: String): HwProbeDto =
        json.decodeFromString(call("hw_desk_probe", path, infoJson))

    // ---- desktop Equalizer APO push & A/B Listen
    /** [configDir]: the folder the user chose, instead of the installed one. */
    fun apoDeskStatus(configDir: String? = null): JsonObject = obj(call("apo_desk_status", configDir))
    /** What [apoDeskPush] would do; writes nothing. */
    fun apoDeskPreview(eqJson: String, name: String, outputGuid: String? = null, configDir: String? = null): ApoPreviewDto =
        json.decodeFromString(call("apo_desk_preview", eqJson, name, outputGuid, configDir))
    /** [overwrite] replaces a file SquigMatch didn't write (a copy is kept): only after the user said so. */
    fun apoDeskPush(eqJson: String, name: String, outputGuid: String? = null, overwrite: Boolean = false,
                    allowAdmin: Boolean = false, configDir: String? = null, seen: String? = null): JsonObject =
        obj(call("apo_desk_push", eqJson, name, outputGuid, configDir, overwrite, allowAdmin, seen))
    /** Takes the profile of [outputGuid] ("": the default) out of Equalizer APO, only if it is still [expectedFile]. */
    fun apoDeskRemove(outputGuid: String, expectedFile: String, allowAdmin: Boolean = false, configDir: String? = null): JsonObject =
        obj(call("apo_desk_remove", outputGuid, expectedFile, configDir, allowAdmin))
    fun abDeskState(): JsonObject = obj(call("ab_desk_state"))
    fun abDeskStart(eqJson: String, mode: String = "eq", source: String = "pink_noise", loudnessMatch: Boolean = true): JsonObject =
        obj(call("ab_desk_start", eqJson, mode, source, loudnessMatch))
    fun abDeskSet(eqJson: String? = null, mode: String? = null, source: String? = null, loudnessMatch: Boolean? = null): JsonObject =
        obj(call("ab_desk_set", eqJson, mode, source, loudnessMatch))
    fun abDeskLoadFile(path: String): JsonObject = obj(call("ab_desk_load_file", path))
    fun abDeskStop(): JsonObject = obj(call("ab_desk_stop"))


    // ---- About and the desktop app's update check
    fun aboutInfo(): AboutDto = json.decodeFromString(call("about_info"))
    /** Whether [channel] has a newer release carrying the file [asset]. Nothing is downloaded. */
    fun updateCheck(channel: String, asset: String): UpdateCheckDto = json.decodeFromString(call("update_check", channel, asset))
    /** Downloads and checks the installer [asset] of release [version]; blocks. False when it was cancelled. */
    fun updateDownload(channel: String, asset: String, version: String): Boolean =
        json.decodeFromString<UpdateReadyDto>(call("update_download", channel, asset, version)).ready
    fun updateProgress(): UpdateProgressDto = json.decodeFromString(call("update_progress"))
    fun updateCancel() { call("update_cancel") }
    /** Starts the checked installer for the app in [appFolder]; it waits until the app has closed. */
    fun updateInstall(appFolder: String) { call("update_install", appFolder) }

    fun call(name: String, vararg args: Any?): String = bridge.call(name, args.asList())

    private fun parse(text: String): EngineState = json.decodeFromString(text)
    private fun obj(text: String): JsonObject = json.parseToJsonElement(text).jsonObject

    companion object {
        /** The engine's JSON (shared; see EngineJson). */
        val json = EngineJson.json

        fun settings(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject(block)
    }
}
