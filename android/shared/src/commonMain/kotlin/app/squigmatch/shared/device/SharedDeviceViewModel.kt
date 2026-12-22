package app.squigmatch.shared.device

import app.squigmatch.shared.DeviceInfoDto
import app.squigmatch.shared.DeviceSlotDto
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.EqHistoryEntryDto
import app.squigmatch.shared.HwEnableDto
import app.squigmatch.shared.HwReadDto
import app.squigmatch.shared.HwRestoreDto
import app.squigmatch.shared.HwSlotDto
import app.squigmatch.shared.HwWriteDto
import app.squigmatch.shared.PresetDto
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SharedPlanUi(
    val label: String,
    val plan: HwPlanDto,
    val slot: Int,
    val slotName: String,
    val deviceName: String = "",
)

data class SharedDeviceOutcome(
    val title: String,
    val verified: Boolean,
    val diffs: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val detail: String = "",
)

sealed interface SharedDeviceAsk {
    data class Reset(val slot: Int) : SharedDeviceAsk
    data object Restore : SharedDeviceAsk
}

/** Source item in the Quick-Load panel (`Current | Saved presets | Recent`). */
enum class QuickLoadTab { Current, Presets, Recent }

data class QuickLoadSource(
    val id: String,
    val title: String,
    val subtitle: String,
    val eq: EqDocument?,
    val enabled: Boolean = eq != null,
)

data class SharedDeviceUi(
    val devices: List<SharedDeviceEntry> = emptyList(),
    val showAll: Boolean = false,
    val selected: String? = null,
    val userPicked: Boolean = false,
    val scanned: Boolean = false,
    val busy: String? = null,
    val planning: String? = null,
    val read: HwReadDto? = null,
    val readAt: String? = null,
    val activeSlot: Int? = null,
    val shownSlot: Int? = null,
    val compare: Set<Int> = emptySet(),
    val known: Map<Int, KnownSlotDto> = emptyMap(),
    val freqs: List<Double> = emptyList(),
    val missing: Set<Int> = emptySet(),
    val dac: JsonObject = JsonObject(emptyMap()),
    val dacSpecs: Map<String, DacSpecDto> = emptyMap(),
    val names: Map<Int, String> = emptyMap(),
    val plan: SharedPlanUi? = null,
    val ask: SharedDeviceAsk? = null,
    val outcome: SharedDeviceOutcome? = null,
    val message: String? = null,
    val errorBanner: String? = null,
    val clipboardOut: String? = null,
    val dump: String? = null,
    val undo: UndoStack = UndoStack(),
    val savedPresets: List<PresetDto> = emptyList(),
    val recentHistory: List<EqHistoryEntryDto> = emptyList(),
    val catalogue: CatalogueStatusDto = CatalogueStatusDto(),
    val quickLoadTab: QuickLoadTab = QuickLoadTab.Current,
    val selectedQuickId: String? = null,
    /** Set when Match fired "Send to device" with `toConnected == true`. Cleared after planning or dismissing. */
    val autoWriteKey: String? = null,
    val renameSlot: Int? = null,
) {
    val visible: List<SharedDeviceEntry> get() = if (showAll) devices else devices.filter { it.audio }
    val device: SharedDeviceEntry? get() = visible.firstOrNull { it.name == selected }
    val working: Boolean get() = busy != null || planning != null
    val undoTop: UndoEntry? get() = device?.info?.key?.let { undo.top(it) }
    val offer: SharedDeviceEntry? get() = connectedOffer(device)

    fun curveOf(slot: Int): List<Double> =
        if (activeSlot == slot && read != null && read.curveDb.isNotEmpty()) read.curveDb else known[slot]?.curveDb.orEmpty()

    fun eqOf(slot: Int): Pair<EqDocument, Double>? =
        when {
            activeSlot == slot && read != null && slot != device?.info?.disabledSlot -> read.eq to read.pregain
            known[slot] != null -> known[slot]!!.eq to known[slot]!!.pregain
            else -> null
        }

    fun slotName(id: Int): String = device?.let { slotLabelOf(it.info, names, id) } ?: "slot $id"
    fun eqEnabled(): Boolean {
        val d = device ?: return false
        return if (d.info.disabledSlot != null) activeSlot != null && activeSlot != d.info.disabledSlot else activeSlot != null
    }
    fun resolvedSlots(): List<DeviceSlotDto> {
        val raw = read?.slots?.takeIf { it.isNotEmpty() } ?: device?.info?.slots.orEmpty()
        return raw.filter { it.id !in missing }
    }
}

/**
 * Shared Device EQ view model used by Desktop (via [SidecarDeviceClient]) and ready for Android unification in Phase 7.
 * Every device conversation is serialized with a [Mutex] on [io]. Background presence scans never mark [busy] and never
 * open any HID device.
 */
class SharedDeviceViewModel(
    private val engine: Engine,
    private val client: DeviceTransportClient,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    initialState: SharedDeviceUi = SharedDeviceUi(),
) {
    private val _ui = MutableStateFlow(initialState)
    val ui: StateFlow<SharedDeviceUi> = _ui.asStateFlow()

    private val lock = Mutex()
    private var scanJob: Job? = null
    private var planJob: Job? = null
    private var autoReadKey: String? = null

    fun refresh(reread: Boolean = false, presenceOnly: Boolean = false) {
        if (presenceOnly && _ui.value.working) return
        scanJob?.cancel()
        scanJob = scope.launch {
            val rawFound = withContext(io) {
                try {
                    if (presenceOnly) client.presence() else client.list(readDescriptors = true)
                } catch (e: Exception) {
                    if (!presenceOnly) _ui.update { it.copy(errorBanner = e.message ?: "Couldn't list devices.") }
                    null
                }
            } ?: return@launch
            val cur = _ui.value
            // During quiet presence polls, keep already descriptor-resolved paths for the same device key so
            // multi-interface USB DACs (e.g. FiiO BTR17) are never clobbered back to an unprobed usage-page interface.
            val existingByKey = if (presenceOnly) cur.devices.filter { it.info.key.isNotBlank() }.associateBy { it.info.key } else emptyMap()
            val found = if (presenceOnly && existingByKey.isNotEmpty()) {
                rawFound.map { item ->
                    val prev = existingByKey[item.info.key]
                    if (prev != null && !item.bluetooth && prev.path != item.path) prev.copy(connected = item.connected, audio = item.audio)
                    else item
                }
            } else rawFound
            val beforeNames = cur.devices.map { it.name }.toSet()
            val afterNames = found.map { it.name }.toSet()
            val same = sameDevices(cur.devices.map { it.sig }, found.map { it.sig })
            val keepPick = userPickStands(cur.userPicked, beforeNames, afterNames)
            val vis = if (cur.showAll) found else found.filter { it.audio }
            val fallbackSel = vis.firstOrNull { connectedOffer(it) != null }?.name ?: vis.firstOrNull()?.name
            val nextSelRaw = cur.selected?.takeIf { n -> vis.any { it.name == n } } ?: fallbackSel
            val nextSel = moveOffOfflineBluetooth(
                nextSelRaw,
                vis.map { SelCandidate(it.name, it.info.supported, it.bluetooth && it.connected == false) },
                userPicked = keepPick,
            )
            if (same && cur.scanned && !reread) return@launch
            val changedDevice = nextSel != cur.selected
            _ui.update {
                it.copy(
                    devices = found,
                    selected = nextSel,
                    userPicked = keepPick,
                    scanned = true,
                    errorBanner = if (presenceOnly) it.errorBanner else null,
                    read = if (changedDevice) null else it.read,
                    readAt = if (changedDevice) null else it.readAt,
                    activeSlot = if (changedDevice) null else it.activeSlot,
                    shownSlot = if (changedDevice) null else it.shownSlot,
                    compare = if (changedDevice) emptySet() else it.compare,
                    dac = if (changedDevice) JsonObject(emptyMap()) else it.dac,
                )
            }
            val picked = _ui.value.device
            if (picked != null && (changedDevice || reread || !cur.scanned)) {
                loadMetadata(picked)
                if (picked.info.supported && picked.connected != false && (reread || autoReadKey != picked.name)) {
                    autoReadKey = picked.name
                    read()
                }
            }
        }
    }

    fun loadQuickLoadAndCatalogue() {
        scope.launch {
            val (presets, history, cat, specs) = withContext(io) {
                val p = runCatching { engine.presetsList("all", "") }.getOrDefault(emptyList())
                val h = runCatching { engine.eqHistoryList() }.getOrDefault(emptyList())
                val c = runCatching { engine.hwCatalogueStatus() }.getOrDefault(CatalogueStatusDto())
                val d = runCatching { engine.hwDacLabels() }.getOrDefault(emptyMap())
                Quad(p, h, c, d)
            }
            _ui.update { it.copy(savedPresets = presets, recentHistory = history, catalogue = cat, dacSpecs = specs) }
        }
    }

    fun refreshCatalogue(force: Boolean = true) {
        scope.launch {
            val cat = withContext(io) {
                runCatching { engine.hwCatalogueRefresh(force) }.getOrElse {
                    CatalogueStatusDto(error = it.message)
                }
            }
            _ui.update { it.copy(catalogue = cat, message = if (cat.error == null) "Device list updated." else cat.error) }
            if (cat.error == null) refresh(reread = false, presenceOnly = false)
        }
    }

    fun setShowAll(on: Boolean) {
        val cur = _ui.value
        val vis = if (on) cur.devices else cur.devices.filter { it.audio }
        val next = cur.selected?.takeIf { s -> vis.any { it.name == s } } ?: vis.firstOrNull()?.name
        _ui.update { it.copy(showAll = on, selected = next, userPicked = false) }
        _ui.value.device?.let { loadMetadata(it) }
    }

    fun selectDevice(name: String) {
        val entry = _ui.value.visible.firstOrNull { it.name == name } ?: return
        _ui.update {
            it.copy(
                selected = entry.name,
                userPicked = true,
                read = null, readAt = null, activeSlot = null, shownSlot = null,
                compare = emptySet(), dac = JsonObject(emptyMap()), errorBanner = null,
            )
        }
        loadMetadata(entry)
        if (entry.info.supported && entry.connected != false) {
            autoReadKey = entry.name
            read()
        }
    }

    private fun loadMetadata(device: SharedDeviceEntry) {
        scope.launch {
            val (known, names, specs) = withContext(io) {
                val k = runCatching { engine.hwKnown(device.raw) }.getOrDefault(HwKnownDto())
                val n = runCatching { engine.hwNames(device.raw) }.getOrDefault(emptyMap())
                val s = if (_ui.value.dacSpecs.isEmpty()) runCatching { engine.hwDacLabels() }.getOrDefault(emptyMap())
                else _ui.value.dacSpecs
                Triple(k, n, s)
            }
            _ui.update { st ->
                if (st.device?.name != device.name) st
                else {
                    val slotMap = known.slots.associateBy { it.slot }
                    val fallbackShown = st.shownSlot ?: st.activeSlot
                        ?: defaultTargetSlot(device.info, st.activeSlot)
                        ?: device.info.slots.firstOrNull()?.id
                    st.copy(
                        known = slotMap,
                        freqs = known.freqs.ifEmpty { st.freqs },
                        missing = known.missing.toSet(),
                        names = names,
                        dacSpecs = specs,
                        shownSlot = fallbackShown,
                    )
                }
            }
        }
    }

    private fun runDeviceOp(label: String, block: (SharedDeviceEntry) -> Unit) {
        val d = _ui.value.device ?: return
        if (!d.info.supported) return
        if (d.bluetooth && d.connected == false) {
            _ui.update { it.copy(errorBanner = "${d.title} is switched off or out of Bluetooth range.") }
            return
        }
        scope.launch {
            lock.withLock {
                _ui.update { it.copy(busy = label, errorBanner = null) }
                try {
                    withContext(io) { block(d) }
                } catch (e: Exception) {
                    _ui.update { it.copy(errorBanner = e.message ?: "$label failed.") }
                } finally {
                    _ui.update { it.copy(busy = null) }
                }
            }
        }
    }

    fun read() = runDeviceOp("Reading ${(_ui.value.device?.title ?: "device")}…") { d ->
        val r = client.read(d)
        applyRead(d, r)
    }

    fun readAll() = runDeviceOp("Reading all slots…") { d ->
        val r = client.readAll(d)
        applyRead(d, r, message = if (r.read > 0) "Read ${r.read} slots." else "Read complete.")
    }

    fun readSlot(slotId: Int) = runDeviceOp("Reading ${_ui.value.slotName(slotId)}…") { d ->
        val r = client.readSlot(d, slotId)
        val known = runCatching { engine.hwKnown(d.raw) }.getOrDefault(HwKnownDto())
        _ui.update { st ->
            if (st.device?.name != d.name) return@update st
            st.copy(
                activeSlot = r.slot ?: st.activeSlot,
                shownSlot = slotId,
                read = HwReadDto(r.slot, r.eq, r.pregain, r.freqs, r.curveDb, r.dac, r.slots, r.disabledSlot, r.read, r.missing),
                readAt = nowClock(),
                dac = r.dac,
                freqs = r.freqs.ifEmpty { known.freqs.ifEmpty { st.freqs } },
                known = known.slots.associateBy { it.slot },
                missing = r.missing.ifEmpty { known.missing }.toSet(),
                message = "Read ${st.slotName(slotId)}.",
            )
        }
    }

    private fun applyRead(d: SharedDeviceEntry, r: HwReadDto, message: String? = null) {
        val known = runCatching { engine.hwKnown(d.raw) }.getOrDefault(HwKnownDto())
        _ui.update { st ->
            if (st.device?.name != d.name) return@update st
            val active = r.slot ?: st.activeSlot
            val shown = st.shownSlot?.takeIf { id -> r.slots.isEmpty() || r.slots.any { it.id == id } }
                ?: active ?: defaultTargetSlot(d.info, active)
            st.copy(
                read = r,
                readAt = nowClock(),
                activeSlot = active,
                shownSlot = shown,
                dac = r.dac,
                freqs = r.freqs.ifEmpty { known.freqs.ifEmpty { st.freqs } },
                known = known.slots.associateBy { it.slot },
                missing = r.missing.ifEmpty { known.missing }.toSet(),
                message = message ?: "Read ${d.title}.",
            )
        }
    }

    fun showSlot(slotId: Int) {
        _ui.update { it.copy(shownSlot = slotId) }
    }

    fun toggleCompare(slotId: Int) {
        _ui.update { st ->
            val next = if (slotId in st.compare) st.compare - slotId else st.compare + slotId
            st.copy(compare = next)
        }
    }

    fun selectSlot(slotId: Int, recordUndo: Boolean = true) {
        val prev = _ui.value.activeSlot
        val prevName = prev?.let { _ui.value.slotName(it) }
        runDeviceOp("Switching to ${_ui.value.slotName(slotId)}…") { d ->
            val r = client.select(d, slotId)
            val known = runCatching { engine.hwKnown(d.raw) }.getOrDefault(HwKnownDto())
            _ui.update { st ->
                if (st.device?.name != d.name) return@update st
                val undo = if (recordUndo && prev != null && prev != slotId) {
                    st.undo.push(UndoEntry(d.info.key, backToText(prev, d.info.disabledSlot) { prevName ?: "slot $it" }, UndoAction.GoBackTo(prev)))
                } else st.undo
                st.copy(
                    activeSlot = r.slot ?: slotId,
                    shownSlot = r.slot ?: slotId,
                    read = HwReadDto(r.slot, r.eq, r.pregain, r.freqs, r.curveDb, r.dac, r.slots, r.disabledSlot),
                    readAt = nowClock(),
                    dac = r.dac,
                    freqs = r.freqs.ifEmpty { st.freqs },
                    known = known.slots.associateBy { it.slot },
                    undo = undo,
                    message = "Now playing ${st.slotName(r.slot ?: slotId)}.",
                )
            }
        }
    }

    fun setEnabled(on: Boolean, recordUndo: Boolean = true) {
        val prev = _ui.value.activeSlot
        runDeviceOp(if (on) "Turning EQ on…" else "Turning EQ off…") { d ->
            val r = client.enable(d, on)
            val known = runCatching { engine.hwKnown(d.raw) }.getOrDefault(HwKnownDto())
            _ui.update { st ->
                if (st.device?.name != d.name) return@update st
                val undo = if (recordUndo) {
                    val action = if (prev != null && d.info.disabledSlot != null) UndoAction.GoBackTo(prev) else UndoAction.SetEnabled(!on)
                    val label = if (on) "turn EQ back off" else "turn EQ back on"
                    st.undo.push(UndoEntry(d.info.key, label, action))
                } else st.undo
                st.copy(
                    activeSlot = r.slot,
                    read = HwReadDto(r.slot, r.eq, r.pregain, r.freqs, r.curveDb, r.dac, r.slots, r.disabledSlot),
                    readAt = nowClock(),
                    dac = r.dac,
                    freqs = r.freqs.ifEmpty { st.freqs },
                    known = known.slots.associateBy { it.slot },
                    undo = undo,
                    message = if (on) "Device EQ turned on." else "Device EQ turned off.",
                )
            }
        }
    }

    fun planWrite(eq: EqDocument, label: String, slotId: Int? = null, fromAutoWriteKey: String? = null) {
        val d = _ui.value.device ?: return
        if (!d.info.supported) {
            _ui.update { it.copy(message = "${d.title} isn't supported for writing yet.") }
            return
        }
        val cur = _ui.value
        val resolvedInfo = d.info.copy(slots = cur.resolvedSlots())
        val slot = slotId ?: targetSlot(resolvedInfo, cur.shownSlot, cur.activeSlot) ?: return
        val slotName = cur.slotName(slot)
        planJob?.cancel()
        planJob = scope.launch {
            _ui.update { it.copy(planning = "Checking how it fits ${d.title}…", errorBanner = null, autoWriteKey = fromAutoWriteKey) }
            try {
                val plan = withContext(io) {
                    engine.hwPlan(Engine.json.encodeToString(EqDocument.serializer(), eq), d.raw)
                }
                _ui.update { st ->
                    if (st.device?.name != d.name) st.copy(planning = null, autoWriteKey = null)
                    else st.copy(planning = null, plan = SharedPlanUi(label, plan, slot, slotName, d.name))
                }
            } catch (e: Exception) {
                _ui.update { it.copy(planning = null, errorBanner = e.message ?: "Couldn't plan write.", autoWriteKey = null) }
            }
        }
    }

    fun dismissPlan() {
        _ui.update { it.copy(plan = null, autoWriteKey = null) }
    }

    fun confirmWrite() {
        val p = _ui.value.plan ?: return
        if (p.deviceName.isNotEmpty() && _ui.value.device?.name != p.deviceName) {
            _ui.update { it.copy(plan = null, autoWriteKey = null, errorBanner = "Selected device changed before writing; please preview again.") }
            return
        }
        val prevActive = _ui.value.activeSlot
        _ui.update { it.copy(plan = null, autoWriteKey = null) }
        runDeviceOp("Writing ${p.slotName}…") { d ->
            val eqJson = Engine.json.encodeToString(EqDocument.serializer(), p.plan.eq)
            val res = client.write(d, eqJson, p.slot, p.label)
            val known = runCatching { engine.hwKnown(d.raw) }.getOrDefault(HwKnownDto())
            val history = runCatching { engine.eqHistoryList() }.getOrDefault(_ui.value.recentHistory)
            _ui.update { st ->
                if (st.device?.name != d.name) return@update st
                val undo = st.undo.push(UndoEntry(d.info.key, "restore ${p.slotName} backup", UndoAction.RestoreBackup(prevActive)))
                st.copy(
                    activeSlot = res.slot ?: p.slot,
                    shownSlot = p.slot,
                    read = HwReadDto(res.slot, res.eq, res.pregain, res.freqs, res.curveDb, res.dac, res.slots, res.disabledSlot),
                    readAt = nowClock(),
                    dac = res.dac,
                    freqs = res.freqs.ifEmpty { st.freqs },
                    known = known.slots.associateBy { it.slot },
                    recentHistory = history,
                    undo = undo,
                    outcome = SharedDeviceOutcome(
                        title = if (res.verified) "Written & verified (${p.slotName})" else "Written with differences (${p.slotName})",
                        verified = res.verified,
                        diffs = res.diffs,
                        warnings = res.warnings,
                        detail = if (res.backup.isNotBlank()) "Backup saved: ${res.backup}" else "",
                    ),
                )
            }
        }
    }

    fun askResetSlot(slotId: Int) = _ui.update { it.copy(ask = SharedDeviceAsk.Reset(slotId)) }
    fun askRestore() = _ui.update { it.copy(ask = SharedDeviceAsk.Restore) }
    fun dismissAsk() = _ui.update { it.copy(ask = null) }

    fun confirmAsk() {
        val ask = _ui.value.ask ?: return
        _ui.update { it.copy(ask = null) }
        when (ask) {
            is SharedDeviceAsk.Reset -> planWrite(flatEqDocument(), "Reset to flat", ask.slot)
            SharedDeviceAsk.Restore -> restoreBackup(thenSlot = null, recordUndo = false)
        }
    }

    fun restoreBackup(thenSlot: Int? = null, recordUndo: Boolean = false) = runDeviceOp("Restoring backup…") { d ->
        val res = client.restore(d, thenSlot)
        val known = runCatching { engine.hwKnown(d.raw) }.getOrDefault(HwKnownDto())
        _ui.update { st ->
            if (st.device?.name != d.name) return@update st
            st.copy(
                activeSlot = res.active ?: res.slot,
                shownSlot = res.slot,
                read = HwReadDto(res.active ?: res.slot, res.eq, res.pregain, res.freqs, res.curveDb, res.dac, res.slots, res.disabledSlot),
                readAt = nowClock(),
                dac = res.dac,
                freqs = res.freqs.ifEmpty { st.freqs },
                known = known.slots.associateBy { it.slot },
                outcome = SharedDeviceOutcome(
                    title = if (res.verified) "Backup restored" else "Backup restored with differences",
                    verified = res.verified,
                    diffs = res.diffs,
                    detail = res.restored,
                ),
            )
        }
    }

    fun setDacSetting(name: String, valueJson: String, recordUndo: Boolean = true) {
        val oldVal = _ui.value.dac[name]?.toString()
        runDeviceOp("Updating $name…") { d ->
            val updated = client.setDac(d, name, valueJson)
            _ui.update { st ->
                if (st.device?.name != d.name) return@update st
                val undo = if (recordUndo && oldVal != null && oldVal != valueJson) {
                    val label = st.dacSpecs[name]?.label ?: name
                    st.undo.push(UndoEntry(d.info.key, "revert $label", UndoAction.DacBack(name, oldVal)))
                } else st.undo
                st.copy(dac = updated, undo = undo, message = "Updated ${st.dacSpecs[name]?.label ?: name}.")
            }
        }
    }

    fun undoLast() {
        val top = _ui.value.undoTop ?: return
        _ui.update { it.copy(undo = it.undo.without(top)) }
        when (val a = top.action) {
            is UndoAction.GoBackTo -> selectSlot(a.slot, recordUndo = false)
            is UndoAction.SetEnabled -> setEnabled(a.on, recordUndo = false)
            is UndoAction.DacBack -> setDacSetting(a.name, a.oldValueJson, recordUndo = false)
            is UndoAction.RestoreBackup -> restoreBackup(thenSlot = a.thenSlot, recordUndo = false)
        }
    }

    fun openRename(slotId: Int) = _ui.update { it.copy(renameSlot = slotId) }
    fun dismissRename() = _ui.update { it.copy(renameSlot = null) }

    fun renameSlot(slotId: Int, text: String) {
        val d = _ui.value.device ?: return
        val clean = cleanSlotName(text)
        _ui.update { it.copy(renameSlot = null) }
        scope.launch {
            try {
                val updated = withContext(io) { engine.hwRename(d.raw, slotId, clean) }
                _ui.update { it.copy(names = updated, message = if (clean.isEmpty()) "Reset slot name." else "Renamed to $clean.") }
            } catch (e: Exception) {
                _ui.update { it.copy(errorBanner = e.message ?: "Couldn't rename slot.") }
            }
        }
    }

    fun copyReport() {
        val d = _ui.value.device ?: return
        scope.launch {
            try {
                val text = withContext(io) { client.report(d, "") }
                _ui.update { it.copy(clipboardOut = text, message = "Device report copied.") }
            } catch (e: Exception) {
                _ui.update { it.copy(errorBanner = e.message ?: "Couldn't build report.") }
            }
        }
    }

    fun dumpForSupport() = runDeviceOp("Collecting support dump…") { d ->
        val out = client.probe(d)
        _ui.update { st ->
            if (st.device?.name != d.name) st else st.copy(dump = out.text)
        }
    }

    fun dismissDump() = _ui.update { it.copy(dump = null) }
    fun dismissOutcome() = _ui.update { it.copy(outcome = null) }
    fun dismissMessage() = _ui.update { it.copy(message = null) }
    fun dismissError() = _ui.update { it.copy(errorBanner = null) }
    fun clipboardDone() = _ui.update { it.copy(clipboardOut = null) }
    fun setQuickLoadTab(tab: QuickLoadTab) = _ui.update { it.copy(quickLoadTab = tab) }
    fun selectQuickLoad(id: String) = _ui.update { it.copy(selectedQuickId = id) }

    /**
     * Handles Match's `SendToDevice` hand-off with `autoWriteKey` semantics: if [toConnected] and the currently
     * offered device is ready, immediately runs the fit preview (`planWrite`) for that device's active/target slot.
     */
    fun receiveFromMatch(eq: EqDocument, label: String, toConnected: Boolean) {
        val key = _ui.value.offer?.info?.key
        _ui.update { it.copy(quickLoadTab = QuickLoadTab.Current, selectedQuickId = "match:$label") }
        if (toConnected && key != null) {
            planWrite(eq, label, slotId = null, fromAutoWriteKey = key)
        } else {
            _ui.update { it.copy(message = "Loaded $label — pick a device and slot to write.", autoWriteKey = if (toConnected) key else null) }
        }
    }

    fun setStateForTest(state: SharedDeviceUi) {
        _ui.value = state
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    private fun nowClock(): String = SimpleDateFormat("HH:mm", Locale.US).format(Date())
}
