package app.squigmatch.android

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.HwEnableDto
import app.squigmatch.shared.HwReadDto
import app.squigmatch.shared.HwRestoreDto
import app.squigmatch.shared.HwSlotDto
import app.squigmatch.shared.HwWriteDto
import app.squigmatch.shared.OnlineResultDto
import app.squigmatch.shared.PresetDto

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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

// The engine calls that only :app can make: they need a live Android USB transport, or return types that still live in :app.
// They are extensions of the shared [Engine], so callers read the same (import app.squigmatch.android.<name> from other packages).

private fun objectOf(text: String): JsonObject = Engine.json.parseToJsonElement(text).jsonObject
private fun parseState(text: String): EngineState = Engine.json.decodeFromString(text)

/** The library: [filter] "all" or "favourites"; [query] matches name, author and details ("" for all). */
fun Engine.presetsList(filter: String, query: String): List<PresetDto> = parsePresetList(call("presets_list", filter, query))
fun Engine.presetsSave(name: String, eqJson: String, kind: String): PresetDto = parsePreset(call("presets_save", name, eqJson, kind))
fun Engine.presetsDuplicate(id: Any): PresetDto = parsePreset(call("presets_duplicate", id))
fun Engine.presetsImportText(name: String, text: String): PresetDto = parsePreset(call("presets_import_text", name, text))
/** Discover online. [source] "all", "autoeq" or "opra"; [kind] "iem", "headphone" or null for every kind. */
fun Engine.onlineSearch(query: String, source: String, kind: String?): List<OnlineResultDto> =
    parseOnlineResults(call("online_search", query, source, kind))

/** The result's preset (curve and stats) without saving anything. Its id is not a library id. */
fun Engine.onlinePreview(result: String): PresetDto = parsePreset(call("online_preview", result))

/** Copies the result into My Library and returns it. [result] is the search result's raw JSON. */
fun Engine.onlineOpen(result: String): PresetDto = parsePreset(call("online_open", result))

// ---- device EQ (squigmatch/hwpeq through bridge.py). [transport] is a UsbHidTransport; infoJson is what
// hwIdentify returned. All of these block on the USB device: call them off the main thread, one at a time.

fun Engine.hwRead(transport: Any, infoJson: String): HwReadDto = Engine.json.decodeFromString(call("hw_read", transport, infoJson))
/** Reads every slot (selecting each in turn, then the playing one again) and learns which slots don't exist. */
fun Engine.hwReadAll(transport: Any, infoJson: String): HwReadDto =
    Engine.json.decodeFromString(call("hw_read_all", transport, infoJson))
/** Lazily reads one slot without permanently changing the playing slot. */
fun Engine.hwReadSlot(transport: Any, infoJson: String, slotId: Int): HwReadDto =
    Engine.json.decodeFromString(call("hw_read_slot", transport, infoJson, slotId))
fun Engine.hwWrite(transport: Any, infoJson: String, eqJson: String, slot: Int, label: String = ""): HwWriteDto =
    Engine.json.decodeFromString(call("hw_write", transport, infoJson, eqJson, slot, label))
fun Engine.hwSelect(transport: Any, infoJson: String, slot: Int): HwSlotDto =
    Engine.json.decodeFromString(call("hw_select", transport, infoJson, slot))
fun Engine.hwEnable(transport: Any, infoJson: String, on: Boolean): HwEnableDto =
    Engine.json.decodeFromString(call("hw_enable", transport, infoJson, on))
/** Writes the newest backup back; [thenSlot] (if not null) is made active afterwards (an undo of a write). */
fun Engine.hwRestore(transport: Any, infoJson: String, thenSlot: Int? = null): HwRestoreDto =
    Engine.json.decodeFromString(call("hw_restore", transport, infoJson, thenSlot))
/** The fit preview for [eqJson] on this device: 3 to 7 seconds when the EQ has to be re-fitted. No transport. */
fun Engine.hwPlan(eqJson: String, infoJson: String): HwPlanDto = Engine.json.decodeFromString(call("hw_plan", eqJson, infoJson))
/** What each slot of the device last held, as the engine remembers it. No transport. */
fun Engine.hwKnown(infoJson: String): HwKnownDto = Engine.json.decodeFromString(call("hw_known", infoJson))
/** The DAC settings (name -> value) as a JSON object; empty when the device has none. */
fun Engine.hwDac(transport: Any, infoJson: String): JsonObject = objectOf(call("hw_dac", transport, infoJson))
fun Engine.hwSetDac(transport: Any, infoJson: String, name: String, valueJson: String): JsonObject =
    objectOf(call("hw_set_dac", transport, infoJson, name, valueJson))
/** The friendly name and choices of each DAC setting the desktop knows (name -> spec). Needs no transport. */
fun Engine.hwDacLabels(): Map<String, DacSpecDto> = Engine.json.decodeFromString(call("hw_dac_labels"))
/** Which device list is in use (built in or downloaded). Needs no transport or network. */
fun Engine.hwCatalogueStatus(): CatalogueStatusDto = Engine.json.decodeFromString(call("hw_catalogue_status"))
/** Downloads the newer device list if one is due (always when [force]); up to ~15 s, so not on the main thread. */
fun Engine.hwCatalogueRefresh(force: Boolean): CatalogueStatusDto =
    Engine.json.decodeFromString(call("hw_catalogue_refresh", force))
/** Read-only probe of any HID device, supported or not: the text to send for support. Blocks up to ~15 s. */
fun Engine.hwProbe(transport: Any, infoJson: String, descriptorB64: String): HwProbeDto =
    Engine.json.decodeFromString(call("hw_probe", transport, infoJson, descriptorB64))

/** The APK's hash from a release's SHA256SUMS, only if its signature is SquigMatch's; throws EngineError otherwise. */
fun Engine.updateExpectedSha256(sums: ByteArray, signature: String, apkName: String): String =
    call("update_expected_sha256", android.util.Base64.encodeToString(sums, android.util.Base64.NO_WRAP), signature, apkName)

/** The browser's rows for [filters] (see [app.squigmatch.android.ui.BrowseFilters]); no network. */
fun Engine.browse(kind: String, filters: app.squigmatch.android.ui.BrowseFilters, limit: Int? = null): app.squigmatch.android.ui.BrowseResult =
    app.squigmatch.android.ui.parseBrowseResult(call("browse", kind, filters.toJson(limit).toString()))
fun Engine.cmpGet(cap: Int): CmpState = parseCmpState(call("cmp_get", cap))
/** Adds one variant of an index entry (an id from search or browse). Blocks (download). Throws at the cap. */
fun Engine.cmpAdd(kind: String, entryId: Int, variant: Int, cap: Int): CmpState =
    parseCmpState(call("cmp_add", kind, """{"id":$entryId}""", variant, cap))
/** Adds a target curve: [targetId] is a `targetCurves` id, or a saved reference's JSON. Blocks. */
fun Engine.cmpAddTarget(targetId: Any, kind: String, cap: Int): CmpState = parseCmpState(call("cmp_add_target", targetId, kind, cap))
// References, tilt and the rig converter (cmp_ref_*, rig_converter*): android/ENGINE_API.md
fun Engine.cmpRefAddTarget(targetId: Any, kind: String, cap: Int): CmpState = parseCmpState(call("cmp_ref_add_target", targetId, kind, cap))
fun Engine.cmpRefRemove(id: String, cap: Int): CmpState = parseCmpState(call("cmp_ref_remove", id, cap))
fun Engine.cmpRefSet(patchJson: String, cap: Int): CmpState = parseCmpState(call("cmp_ref_set", patchJson, cap))
fun Engine.rigConverter(): CmpConverter = parseConverter(call("rig_converter"))
fun Engine.rigConverterImport(text: String, acknowledged: Boolean): CmpConverter = parseConverter(call("rig_converter_import", text, acknowledged))
fun Engine.rigConverterRemove(): CmpConverter = parseConverter(call("rig_converter_remove"))

fun Engine.cmpAddLocal(name: String, text: String, cap: Int): CmpState = parseCmpState(call("cmp_add_local", name, text, cap))
fun Engine.cmpSet(patchJson: String, cap: Int): CmpState = parseCmpState(call("cmp_set", patchJson, cap))
fun Engine.cmpRemove(id: String, cap: Int): CmpState = parseCmpState(call("cmp_remove", id, cap))
fun Engine.cmpClear(keepPinned: Boolean, cap: Int): CmpState = parseCmpState(call("cmp_clear", keepPinned, cap))
fun Engine.cmpRender(points: Int, cap: Int): CmpRender = parseCmpRender(call("cmp_render", points, cap))
fun Engine.cmpShare(): CmpShare = parseCmpShare(call("cmp_share"))
/** Opens a share code or squig link; [mode] "replace" or "add". Blocks (downloads every curve). */
fun Engine.cmpImportShare(text: String, mode: String, cap: Int): CmpImport = parseCmpImport(call("cmp_import_share", text, mode, cap))
fun Engine.cmpSetsList(): List<CmpSetRow> = parseCmpSets(call("cmp_sets_list"))
fun Engine.cmpSetsSave(name: String): CmpSetRow = Engine.json.decodeFromString(call("cmp_sets_save", name))
fun Engine.cmpSetsLoad(setId: String, cap: Int): CmpImport = parseCmpImport(call("cmp_sets_load", setId, cap))
fun Engine.cmpSetsDelete(setId: String): List<CmpSetRow> = parseCmpSets(call("cmp_sets_delete", setId))
