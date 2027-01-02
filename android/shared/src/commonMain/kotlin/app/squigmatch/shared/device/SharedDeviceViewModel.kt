package app.squigmatch.shared.device

import app.squigmatch.shared.DeviceInfoDto
import app.squigmatch.shared.DeviceSlotDto
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineProblem
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.eq.loadedMessage
import app.squigmatch.shared.EqHistoryEntryDto
import app.squigmatch.shared.HwEnableDto
import app.squigmatch.shared.HwReadDto
import app.squigmatch.shared.HwRestoreDto
import app.squigmatch.shared.HwSlotDto
import app.squigmatch.shared.HwWriteDto
import app.squigmatch.shared.PresetDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
    /** The name the user reads ("FiiO KA15"). */
    val deviceTitle: String = "",
    /** How close a fitted Wavelet curve came to the pasted one (null: the EQ was not one). */
    val note: String? = null,
    val deviceKey: String = "",
)

data class SharedDeviceOutcome(
    val title: String,
    val verified: Boolean,
    val diffs: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val detail: String = "",
    /** The device this is about, and the backup its Restore button writes back (null: no button). */
    val deviceKey: String = "",
    val restorePath: String? = null,
    val restoreLabel: String = "Restore",
    /** The slot that was playing before: the Restore button selects it again. */
    val thenSlot: Int? = null,
    /** [detail] as first told, once [keptRestoreDialog] has put a note above it. */
    val told: String? = null,
)

/** A restore dialog that stays up, with [note] (why nothing happened) above what it first said. */
fun keptRestoreDialog(o: SharedDeviceOutcome, note: String): SharedDeviceOutcome =
    (o.told ?: o.detail).let { o.copy(detail = "$note\n$it", told = it) }

fun deviceMissingNote(label: String) = "Plug the device back in, then choose $label."

/** Looking failed: that says nothing about whether the device is there. */
fun searchFailedNote(label: String, e: Throwable) =
    "Couldn't look for devices: ${e.message ?: e.javaClass.simpleName}\nChoose $label to try again."

/**
 * True when a failed write or restore may still have changed the device: no answer came from the engine, or one that
 * couldn't be understood. An [Engine.EngineError] the engine sent back is its own refusal and says what happened.
 */
fun resultUnknown(e: Exception): Boolean = e !is Engine.EngineError || e is Engine.EngineLost

private fun unknownDetail(e: Exception): String =
    (e.message?.lineSequence()?.firstOrNull()?.takeIf { e is Engine.EngineError }?.let { "$it\n" } ?: "") +
        "The slot may or may not have changed. Check the device is connected and read the slot again before using it."

private fun fileName(path: String) = path.substringAfterLast('/').substringAfterLast('\\')

/** The engine's error without its own "Slot 161 may be partly written ... saved in <path>": ours names the slot. */
private fun causeLine(message: String): String {
    val cause = message.replace(Regex("""\s*Slot \d+ may be partly written\.[\s\S]*"""), "").trim()
    return if (cause.isEmpty()) "" else "$cause\n"
}

/** What to tell after a write failed; with a [SharedDeviceOutcome.restorePath] the slot may be partly written. */
fun writeFailureOutcome(slotName: String, deviceTitle: String, deviceKey: String, e: Exception, problem: EngineProblem?): SharedDeviceOutcome {
    val backup = problem?.takeIf { it.code == "write_incomplete" }?.text("backup")?.takeIf { it.isNotBlank() }
    val message = e.message ?: "Writing failed."
    return SharedDeviceOutcome(
        title = when {
            backup != null -> "$slotName on $deviceTitle may be partly written"
            resultUnknown(e) -> "Result of writing to $slotName on $deviceTitle is unknown"
            else -> "Writing to the $deviceTitle failed"
        },
        verified = false,
        detail = when {
            backup != null -> causeLine(message) + "What $slotName held before is saved as ${fileName(backup)}, also listed under Restore."
            resultUnknown(e) -> unknownDetail(e)
            else -> message
        },
        deviceKey = deviceKey,
        restorePath = backup,
    )
}

/**
 * The same for a restore; [SharedDeviceOutcome.restorePath] is the backup to write again. [retryPath]: the backup of a
 * restore asked for from such a dialog, which keeps its button however it failed. [kept]: see [replacedWorthUndoing].
 */
fun restoreFailureOutcome(
    deviceTitle: String, deviceKey: String, e: Exception, problem: EngineProblem?,
    slotName: String? = null, retryPath: String? = null, kept: String = "",
): SharedDeviceOutcome {
    val part = problem?.takeIf { it.code == "restore_incomplete" }?.text("restoring")?.takeIf { it.isNotBlank() }
    val again = part ?: retryPath?.takeIf { problem?.code != "bad_backup" }
    val message = e.message ?: "Restoring failed."
    return SharedDeviceOutcome(
        title = when {
            part != null -> "${slotName ?: "The slot"} on $deviceTitle may be partly written"
            resultUnknown(e) -> "Result of restoring to $deviceTitle is unknown"
            else -> "Restoring to the $deviceTitle failed"
        },
        verified = false,
        detail = when {
            part != null -> causeLine(message) + "Restoring ${fileName(part)} stopped part way." +
                if (kept.isBlank()) "" else " What it replaced is saved as ${fileName(kept)}: Undo writes that back."
            else -> (if (resultUnknown(e)) unknownDetail(e) else message) +
                (again?.let { "\nThe backup being restored: ${fileName(it)}" } ?: "")
        },
        deviceKey = deviceKey,
        restorePath = again,
        restoreLabel = if (again != null) "Try the restore again" else "Restore",
    )
}

sealed interface SharedDeviceAsk {
    data class Reset(val slot: Int) : SharedDeviceAsk
    data class Restore(
        val deviceKey: String,
        val deviceName: String,
        /** Newest first. */
        val backups: List<HwBackupDto>,
        val selected: String? = backups.firstOrNull()?.path,
    ) : SharedDeviceAsk
}

/** Source item in the Quick-Load panel (`Current | Saved presets | Recent`). */
enum class QuickLoadTab { Current, Presets, Recent }

data class QuickLoadSource(
    val id: String,
    val title: String,
    val subtitle: String,
    val eq: EqDocument?,
    val enabled: Boolean = eq != null,
    /** Still loading: nothing below it is picked for the user meanwhile. */
    val pending: Boolean = false,
)

/**
 * A running or waiting operation that changes the device: the window stays open for it. [overdue]: no answer for so long
 * that closing anyway is offered; [backup]: it saved one first.
 */
data class DeviceChange(
    val line: String,
    val overdue: Boolean = false,
    val backup: Boolean = false,
    /** Not started: it waits behind a call the device hasn't answered. */
    val waiting: Boolean = false,
)

data class SharedDeviceUi(
    val devices: List<SharedDeviceEntry> = emptyList(),
    val showAll: Boolean = false,
    val selected: String? = null,
    val userPicked: Boolean = false,
    val scanned: Boolean = false,
    val busy: String? = null,
    val change: DeviceChange? = null,
    val planning: String? = null,
    /** A pasted Wavelet curve is being fitted. */
    val reading: String? = null,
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
    /** The EQ last sent here from Match, the editor or Presets: its own first row under "Current". */
    val handed: QuickLoadSource? = null,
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
            activeSlot == slot && read != null && slot != offSlot -> read.eq to read.pregain
            known[slot] != null -> known[slot]!!.eq to known[slot]!!.pregain
            else -> null
        }

    /** The "EQ off" slot id. A new-firmware device reports other ids once read than the scan guessed. */
    val offSlot: Int? get() = read?.disabledSlot ?: device?.info?.disabledSlot
    /** The device's description with the slot ids of the last read. */
    val info: DeviceInfoDto? get() = device?.info?.copy(slots = resolvedSlots(), disabledSlot = offSlot)

    fun slotName(id: Int): String = info?.let { slotLabelOf(it, names, id) } ?: "slot $id"
    fun eqEnabled(): Boolean {
        val d = device ?: return false
        val off = offSlot
        return if (off != null) activeSlot != null && activeSlot != off else activeSlot != null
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
    /** After this long a device call reads as "still working"; it is never given up on. */
    private val overdueMs: Long = 120_000,
    private val onShowAllChanged: (Boolean) -> Unit = {},
) {
    private val _ui = MutableStateFlow(initialState)
    val ui: StateFlow<SharedDeviceUi> = _ui.asStateFlow()

    private val lock = Mutex()
    private var scanJob: Job? = null
    private var planJob: Job? = null
    /** Counts the EQs chosen or handed over: a slow paste gives way to a later one. */
    private var picks = 0
    private var autoReadKey: String? = null
    /** Device operations asked for and not finished: [SharedDeviceUi.busy] is set while there are any. */
    private var operations = 0
    /** Of those, the ones that change the device. */
    private var changes = 0
    /** The running device call is overdue: what is queued behind it can't start. */
    private var stuck = false
    /** "key/slot" of slots left part way: what a restore finds in one is only the half. */
    private val partSlots = mutableSetOf<String>()
    /** A look for devices asked for while one was running; it runs afterwards. */
    private var pendingScan: Boolean? = null

    fun refresh(reread: Boolean = false, presenceOnly: Boolean = false) {
        if (presenceOnly && _ui.value.working) return
        if (_ui.value.busy != null) {   // reading descriptors opens devices: never beside a write
            pendingScan = reread || pendingScan == true
            return
        }
        scanJob?.cancel()
        scanJob = scope.launch {
            suspend fun look() = withContext(io) {
                try {
                    if (presenceOnly) client.presence() else client.list(readDescriptors = true)
                } catch (e: Exception) {
                    if (!presenceOnly) _ui.update { it.copy(errorBanner = e.message ?: "Couldn't list devices.") }
                    null
                }
            }
            val rawFound = (if (presenceOnly) look() else lock.withLock { look() }) ?: return@launch
            if (presenceOnly && _ui.value.working) return@launch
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
            // A restored list filter must never expand automatic selection or reads.
            val audio = vis.filter { it.audio }
            val fallbackSel = audio.firstOrNull { connectedOffer(it) != null }?.name ?: audio.firstOrNull()?.name
            val nextSelRaw = cur.selected?.takeIf { n -> vis.any { it.name == n } } ?: fallbackSel
            val nextSel = moveOffOfflineBluetooth(
                nextSelRaw,
                audio.map { SelCandidate(it.name, it.info.supported, it.bluetooth && it.connected == false) },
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
        if (_ui.value.busy != null) return
        val cur = _ui.value
        if (on == cur.showAll) return
        val hidden = !on && cur.device?.audio == false
        _ui.update {
            if (!hidden) it.copy(showAll = on)
            else it.copy(showAll = false, selected = null, userPicked = false, read = null, readAt = null,
                activeSlot = null, shownSlot = null, compare = emptySet(), known = emptyMap(), names = emptyMap(),
                missing = emptySet(), freqs = emptyList(), dac = JsonObject(emptyMap()), plan = null,
                autoWriteKey = null, renameSlot = null, ask = null)
        }
        onShowAllChanged(on)
    }

    fun selectDevice(name: String) {
        if (_ui.value.busy != null) return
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

    private fun runDeviceOp(
        label: String,
        overdue: String? = null,
        target: SharedDeviceEntry? = _ui.value.device,
        onFailure: (suspend (SharedDeviceEntry, Exception) -> Unit)? = null,
        onSuccess: () -> Unit = {},
        /** It changes the device (reads don't hold the window); [backup]: and saves a backup first. */
        changes: Boolean = false,
        backup: Boolean = false,
        block: (SharedDeviceEntry) -> Unit,
    ) {
        val d = target ?: return
        if (!d.info.supported) return
        if (d.bluetooth && d.connected == false) {
            _ui.update { it.copy(errorBanner = "${d.title} is switched off or out of Bluetooth range.") }
            return
        }
        operations++
        if (changes) this.changes++
        val queued = if (stuck) DeviceChange(notStarted(d), overdue = true, waiting = true) else DeviceChange(label, backup = backup)
        _ui.update { it.copy(busy = it.busy ?: label, change = it.change ?: queued.takeIf { changes }) }
        scope.launch {
            try {
                lock.withLock {
                    _ui.update { it.copy(busy = label, errorBanner = null, change = if (changes) DeviceChange(label, backup = backup) else it.change) }
                    val watchdog = scope.launch {
                        delay(overdueMs)
                        val text = overdue ?: "Still waiting for the ${d.title}. Keep it connected."
                        stuck = true
                        _ui.update { st ->
                            // a change shown while a read runs is one that hasn't started
                            val change = if (changes) st.change?.copy(line = text, overdue = true)
                            else st.change?.copy(line = notStarted(d), overdue = true, waiting = true)
                            st.copy(busy = text, change = change)
                        }
                    }
                    try {
                        withContext(io) { block(d) }
                        onSuccess()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (onFailure != null) onFailure(d, e)
                        else _ui.update { it.copy(errorBanner = e.message ?: "$label failed.") }
                    } finally {
                        watchdog.cancel()
                        stuck = false
                    }
                }
            } finally {
                if (changes && --this@SharedDeviceViewModel.changes == 0) _ui.update { it.copy(change = null) }
                if (--operations == 0) {
                    _ui.update { it.copy(busy = null) }
                    pendingScan?.let { reread -> pendingScan = null; refresh(reread = reread) }
                }
            }
        }
    }

    private fun notStarted(d: SharedDeviceEntry) = "Nothing has been written yet: still waiting for the ${d.title}."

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
                ?: active ?: defaultTargetSlot(d.info.copy(slots = r.slots.ifEmpty { d.info.slots }), active)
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

    fun selectSlot(slotId: Int, recordUndo: Boolean = true, onSuccess: () -> Unit = {}) {
        val prev = _ui.value.activeSlot
        val prevName = prev?.let { _ui.value.slotName(it) }
        runDeviceOp("Switching to ${_ui.value.slotName(slotId)}…", onSuccess = onSuccess, changes = true) { d ->
            val r = client.select(d, slotId)
            val known = runCatching { engine.hwKnown(d.raw) }.getOrDefault(HwKnownDto())
            _ui.update { st ->
                if (st.device?.name != d.name) return@update st
                val undo = if (recordUndo && prev != null && prev != slotId && canGoBackTo(prev, st.offSlot, st.info?.slots.orEmpty())) {
                    st.undo.push(UndoEntry(d.info.key, backToText(prev, st.offSlot) { prevName ?: "slot $it" }, UndoAction.GoBackTo(prev)))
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

    fun setEnabled(on: Boolean, recordUndo: Boolean = true, onSuccess: () -> Unit = {}) {
        val prev = _ui.value.activeSlot
        runDeviceOp(if (on) "Turning EQ on…" else "Turning EQ off…", onSuccess = onSuccess, changes = true) { d ->
            val r = client.enable(d, on)
            val known = runCatching { engine.hwKnown(d.raw) }.getOrDefault(HwKnownDto())
            _ui.update { st ->
                if (st.device?.name != d.name) return@update st
                val undo = if (recordUndo) {
                    val action = if (prev != null && st.offSlot != null) UndoAction.GoBackTo(prev) else UndoAction.SetEnabled(!on)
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
        val slot = slotId ?: targetSlot(cur.info ?: d.info, cur.shownSlot, cur.activeSlot) ?: return
        val slotName = cur.slotName(slot)
        newPick()
        planJob?.cancel()
        planJob = scope.launch {
            _ui.update { it.copy(planning = "Checking how it fits ${d.title}…", errorBanner = null, autoWriteKey = fromAutoWriteKey) }
            try {
                val plan = withContext(io) {
                    engine.hwPlan(Engine.json.encodeToString(EqDocument.serializer(), eq), d.raw, label)
                }
                _ui.update { st ->
                    if (st.device?.name != d.name) st.copy(planning = null, autoWriteKey = null)
                    else st.copy(planning = null, plan = SharedPlanUi(label, plan, slot, slotName, d.name, d.title, eq.warnings.firstOrNull { it.startsWith("Wavelet") }, d.info.key))
                }
            } catch (e: CancellationException) {
                throw e   // replaced by a newer preview, which owns the screen now
            } catch (e: Exception) {
                _ui.update { it.copy(planning = null, errorBanner = e.message ?: "Couldn't plan write.", autoWriteKey = null) }
            }
        }
    }

    fun editPlan(preview: SharedPlanUi, edit: (EqDocument, String) -> Unit) {
        if (_ui.value.plan !== preview) return
        dismissPlan()
        edit(preview.plan.eq, preview.label)
    }

    fun dismissPlan() {
        _ui.update { it.copy(plan = null, autoWriteKey = null) }
    }

    fun confirmWrite(name: String = "") {
        val p = _ui.value.plan ?: return
        val rule = p.plan.naming
        if (name.isNotEmpty() && rule?.accepts(name) != true) return
        val selected = _ui.value.device
        if ((p.deviceName.isNotEmpty() && selected?.name != p.deviceName) ||
            (p.deviceKey.isNotEmpty() && selected?.info?.key != p.deviceKey)) {
            _ui.update { it.copy(plan = null, autoWriteKey = null, errorBanner = "Selected device changed before writing; please preview again.") }
            return
        }
        val prevActive = _ui.value.activeSlot
        val title = selected?.title ?: return
        _ui.update { it.copy(plan = null, autoWriteKey = null) }
        runDeviceOp(
            "Writing to the $title…",
            overdue = "Still writing to the $title. The result is unknown until it answers; keep it connected.",
            target = selected,
            onFailure = { d, e -> writeFailed(d, p, prevActive, e) },
            changes = true,
            backup = true,
        ) { d ->
            val eqJson = Engine.json.encodeToString(EqDocument.serializer(), p.plan.eq)
            val res = if (name.isEmpty()) client.write(d, eqJson, p.slot, p.label)
                else client.writeNamed(d, eqJson, p.slot, p.label, name, requireNotNull(rule).kind)
            val names = if (name.isEmpty()) null else runCatching { engine.hwNames(d.raw) }.getOrNull()
            if (res.verified) partSlots.remove("${d.info.key}/${res.slot ?: p.slot}")
            val known = runCatching { engine.hwKnown(d.raw) }.getOrDefault(HwKnownDto())
            val history = runCatching { engine.eqHistoryList() }.getOrDefault(_ui.value.recentHistory)
            val detail = listOfNotNull(
                res.nameResult.takeIf { it.isNotBlank() },
                res.backup.takeIf { it.isNotBlank() }?.let { "Backup saved: $it" },
                "The ${d.title} couldn't be read again afterwards, so the DAC settings shown are from before."
                    .takeUnless { res.stateAvailable },
            ).joinToString("\n")
            _ui.update { st ->
                // what happened is told and can be undone whatever is on screen now
                val told = st.copy(
                    undo = if (res.backup.isBlank()) st.undo
                    else st.undo.push(writeUndo(d, p.slotName, prevActive, res.backup)),
                    recentHistory = history,
                    outcome = SharedDeviceOutcome(
                        title = (if (res.verified) "Written & verified: " else "Written with differences: ") +
                            "${p.slotName} on ${d.title}",
                        verified = res.verified,
                        diffs = res.diffs,
                        warnings = res.warnings,
                        detail = detail,
                        deviceKey = d.info.key,
                    ),
                )
                if (st.device?.name != d.name) told
                else told.copy(
                    names = names ?: st.names,
                    activeSlot = res.slot ?: p.slot,
                    shownSlot = p.slot,
                    read = HwReadDto(res.slot, res.eq, res.pregain, res.freqs, res.curveDb, res.dac, res.slots, res.disabledSlot),
                    readAt = nowClock(),
                    dac = if (res.stateAvailable) res.dac else st.dac,
                    freqs = res.freqs.ifEmpty { st.freqs },
                    known = known.slots.associateBy { it.slot },
                )
            }
        }
    }

    private fun writeUndo(d: SharedDeviceEntry, slotName: String, prevActive: Int?, backup: String) =
        UndoEntry(d.info.key, "restore $slotName backup", UndoAction.RestoreBackup(prevActive, backup))

    private suspend fun problemOf(e: Exception): EngineProblem? =
        withContext(io) { runCatching { engine.problemDetails(e.message.orEmpty()) }.getOrNull() }

    private suspend fun writeFailed(d: SharedDeviceEntry, p: SharedPlanUi, prevActive: Int?, e: Exception) {
        val problem = problemOf(e)
        val outcome = writeFailureOutcome(p.slotName, d.title, d.info.key, e, problem).copy(thenSlot = prevActive)
        val backup = outcome.restorePath
        partSlotOf(problem)?.let { partSlots += "${d.info.key}/$it" }
        _ui.update { st ->
            st.copy(
                undo = if (backup == null) st.undo else st.undo.push(writeUndo(d, p.slotName, prevActive, backup)),
                outcome = outcome,
            )
        }
        if (backup != null || resultUnknown(e)) forgetWhatPlays(d, p.slot)
    }

    /** After a write that may have changed the device: which slot plays, and what [slot] holds, aren't known. */
    private fun forgetWhatPlays(d: SharedDeviceEntry, slot: Int?) = _ui.update { st ->
        if (st.device?.name != d.name) st
        else st.copy(activeSlot = null, known = if (slot == null) st.known else st.known - slot, compare = if (slot == null) st.compare else st.compare - slot)
    }

    fun askResetSlot(slotId: Int) = _ui.update { it.copy(ask = SharedDeviceAsk.Reset(slotId)) }

    /** Lists this device's backups for the user to choose from. */
    fun askRestore() {
        val d = _ui.value.device ?: return
        scope.launch {
            try {
                val backups = withContext(io) { engine.hwBackups(d.raw) }.backups
                _ui.update { it.copy(ask = SharedDeviceAsk.Restore(d.info.key, d.title, backups)) }
            } catch (e: Exception) {
                _ui.update { it.copy(errorBanner = e.message ?: "Couldn't list the backups of the ${d.title}.") }
            }
        }
    }

    fun selectBackup(path: String) = _ui.update {
        val ask = it.ask as? SharedDeviceAsk.Restore ?: return@update it
        it.copy(ask = ask.copy(selected = path))
    }

    fun dismissAsk() = _ui.update { it.copy(ask = null) }

    fun confirmAsk() {
        val ask = _ui.value.ask ?: return
        _ui.update { it.copy(ask = null) }
        when (ask) {
            is SharedDeviceAsk.Reset -> planWrite(flatEqDocument(), "Reset to flat", ask.slot)
            is SharedDeviceAsk.Restore -> {
                val path = ask.selected ?: return
                if (_ui.value.device?.info?.key != ask.deviceKey) {
                    _ui.update { it.copy(errorBanner = "Selected device changed before restoring; please choose again.") }
                    return
                }
                restoreBackup(backupPath = path, recordUndo = true)
            }
        }
    }

    /** The Restore button of a write or restore that stopped part way. */
    fun restoreFromOutcome() {
        val o = _ui.value.outcome ?: return
        val path = o.restorePath ?: return
        _ui.update { it.copy(outcome = null) }
        // nothing else is picked or scanned while we look, and a close waits: the restore hasn't started yet
        operations++
        changes++
        val looking = DeviceChange("Looking for the device…")
        val queued = if (!stuck) looking else DeviceChange(
            "Nothing has been written yet: still waiting for the device.", overdue = true, waiting = true,
        )
        _ui.update { it.copy(busy = it.busy ?: looking.line, change = it.change ?: queued) }
        scope.launch {
            try {
                // the device may have come back somewhere else: look again, and go on only with the same one
                val search = lock.withLock {
                    _ui.update { it.copy(change = looking) }
                    withContext(io) { runCatching { client.list(readDescriptors = true) } }
                }
                val found = search.getOrNull()
                val d = found?.firstOrNull { it.info.key == o.deviceKey }
                if (d == null || (d.bluetooth && d.connected == false)) {
                    val note = search.exceptionOrNull()?.let { searchFailedNote(o.restoreLabel, it) } ?: deviceMissingNote(o.restoreLabel)
                    _ui.update { it.copy(outcome = keptRestoreDialog(o, note)) }
                } else {
                    _ui.update { st -> st.copy(devices = found, selected = if (st.device?.info?.key == d.info.key) d.name else st.selected) }
                    restoreBackup(thenSlot = o.thenSlot, backupPath = path, target = d, retry = true, onSuccess = {
                        _ui.update { st ->
                            st.copy(undo = st.undo.copy(entries = st.undo.entries.filterNot {
                                it.deviceKey == d.info.key && (it.action as? UndoAction.RestoreBackup)?.backupPath == path
                            }))
                        }
                    })
                }
            } finally {
                if (--this@SharedDeviceViewModel.changes == 0) _ui.update { it.copy(change = null) }
                if (--operations == 0) {
                    _ui.update { it.copy(busy = null) }
                    pendingScan?.let { reread -> pendingScan = null; refresh(reread = reread) }
                }
            }
        }
    }

    /** [onSuccess] runs only when the restore was written and read back as expected. */
    fun restoreBackup(
        thenSlot: Int? = null,
        backupPath: String,
        recordUndo: Boolean = false,
        target: SharedDeviceEntry? = _ui.value.device,
        /** Asked for from a dialog about a half written slot: a failure keeps that dialog's Restore button. */
        retry: Boolean = false,
        onSuccess: () -> Unit = {},
    ) {
        val title = target?.title ?: return
        val prevActive = _ui.value.activeSlot
        var verified = false
        runDeviceOp(
            "Restoring a backup to the $title…",
            overdue = "Still restoring to the $title. The result is unknown until it answers; keep it connected.",
            target = target,
            onFailure = { d, e -> restoreFailed(d, e, backupPath, retry, recordUndo, thenSlot ?: prevActive) },
            onSuccess = { if (verified) onSuccess() },
            changes = true,
            backup = true,
        ) { d ->
            val res = client.restore(d, thenSlot, backupPath)
            // a previous slot that couldn't be selected again isn't an undo that worked
            verified = res.verified && res.warnings.isEmpty()
            if (res.verified) partSlots.remove("${d.info.key}/${res.slot}")
            val known = runCatching { engine.hwKnown(d.raw) }.getOrDefault(HwKnownDto())
            _ui.update { st ->
                val same = st.device?.name == d.name
                val slotName = if (same) st.slotName(res.slot) else slotLabelOf(d.info, emptyMap(), res.slot)
                val told = st.copy(
                    undo = if (recordUndo && res.replacedBackup.isNotBlank()) {
                        st.undo.push(UndoEntry(d.info.key, "undo the restore", UndoAction.RestoreBackup(prevActive, res.replacedBackup)))
                    } else st.undo,
                    outcome = SharedDeviceOutcome(
                        title = (if (res.verified) "Backup restored: " else "Backup restored with differences: ") +
                            "$slotName on ${d.title}",
                        verified = res.verified,
                        diffs = res.diffs,
                        warnings = res.warnings,
                        detail = res.restored,
                        deviceKey = d.info.key,
                    ),
                )
                if (!same) told
                else {
                    val active = activeAfterRestore(res)
                    told.copy(
                        activeSlot = active,
                        shownSlot = res.slot,
                        read = HwReadDto(active, res.eq, res.pregain, res.freqs, res.curveDb, res.dac, res.slots, res.disabledSlot),
                        readAt = nowClock(),
                        dac = if (res.stateAvailable) res.dac else st.dac,
                        freqs = res.freqs.ifEmpty { st.freqs },
                        known = known.slots.associateBy { it.slot },
                    )
                }
            }
        }
    }

    private suspend fun restoreFailed(d: SharedDeviceEntry, e: Exception, path: String, retry: Boolean, recordUndo: Boolean, then: Int?) {
        val problem = problemOf(e)
        val slot = partSlotOf(problem)
        val alreadyPart = slot != null && !partSlots.add("${d.info.key}/$slot")
        // only a restore picked from the list lacks an undo entry: an undo keeps its own until it works
        val kept = if (recordUndo) replacedWorthUndoing(problem, retry || alreadyPart) else ""
        val outcome = restoreFailureOutcome(
            d.title, d.info.key, e, problem, slotName = slot?.let { _ui.value.slotName(it) },
            retryPath = path.takeIf { retry }, kept = kept,
        ).copy(thenSlot = then)
        _ui.update {
            it.copy(
                outcome = outcome,
                undo = if (kept.isBlank()) it.undo else it.undo.push(UndoEntry(d.info.key, "undo the restore", UndoAction.RestoreBackup(then, kept))),
            )
        }
        if (slot != null || resultUnknown(e)) forgetWhatPlays(d, slot)
    }

    fun setDacSetting(name: String, valueJson: String, recordUndo: Boolean = true, onSuccess: () -> Unit = {}) {
        val oldVal = _ui.value.dac[name]?.toString()
        var took = false
        runDeviceOp("Updating $name…", onSuccess = { if (took) onSuccess() }, changes = true) { d ->
            val updated = client.setDac(d, name, valueJson)
            took = dacTook(updated, name, valueJson)
            _ui.update { st ->
                if (st.device?.name != d.name) return@update st
                val label = st.dacSpecs[name]?.label ?: name
                if (!took) {
                    st.copy(dac = updated.takeIf { it.isNotEmpty() } ?: st.dac, errorBanner = "The ${d.title} didn't take the new $label value.")
                } else {
                    val undo = if (recordUndo && oldVal != null && oldVal != valueJson) {
                        st.undo.push(UndoEntry(d.info.key, "revert $label", UndoAction.DacBack(name, oldVal)))
                    } else st.undo
                    st.copy(dac = updated, undo = undo, message = "Updated $label.")
                }
            }
        }
    }

    /** Undoes the last action on the selected device. The entry goes only once that succeeded. */
    fun undoLast() {
        if (_ui.value.working) return
        val top = _ui.value.undoTop ?: return
        val done: () -> Unit = { _ui.update { it.copy(undo = it.undo.without(top)) } }
        when (val a = top.action) {
            is UndoAction.GoBackTo ->
                // "off" isn't a slot the engine can select
                if (a.slot == _ui.value.offSlot) setEnabled(false, recordUndo = false, onSuccess = done)
                else selectSlot(a.slot, recordUndo = false, onSuccess = done)
            is UndoAction.SetEnabled -> setEnabled(a.on, recordUndo = false, onSuccess = done)
            is UndoAction.DacBack -> setDacSetting(a.name, a.oldValueJson, recordUndo = false, onSuccess = done)
            is UndoAction.RestoreBackup -> restoreBackup(thenSlot = a.thenSlot, backupPath = a.backupPath, onSuccess = done)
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
    /** [byUser] is false for the screen's own first pick, which must not cancel a paste. */
    fun selectQuickLoad(id: String, byUser: Boolean = true) {
        if (byUser) newPick()
        _ui.update { it.copy(selectedQuickId = id) }
    }

    /** A later choice: a paste still being read is dropped, and its fit is stopped. */
    private fun newPick(stopFit: Boolean = true): Int {
        if (_ui.value.reading != null) {
            _ui.update { it.copy(reading = null) }
            if (stopFit) scope.launch(io) { runCatching { engine.eqFitStop() } }
        }
        return ++picks
    }

    /**
     * Handles Match's `SendToDevice` hand-off with `autoWriteKey` semantics: if [toConnected] and the currently
     * offered device is ready, immediately runs the fit preview (`planWrite`) for that device's active/target slot.
     */
    fun receiveFromMatch(eq: EqDocument, label: String, toConnected: Boolean) {
        newPick()
        val key = _ui.value.offer?.info?.key
        val handed = handedSource(label, eq)
        _ui.update { it.copy(quickLoadTab = QuickLoadTab.Current, selectedQuickId = handed.id, handed = handed) }
        if (toConnected && key != null) {
            planWrite(eq, label, slotId = null, fromAutoWriteKey = key)
        } else {
            _ui.update { it.copy(message = "Loaded $label — pick a device and slot to write.", autoWriteKey = if (toConnected) key else null) }
        }
    }

    /** "Copy EQ": the shown slot's EQ as Equalizer APO text on the clipboard. The device is not touched. */
    fun copyShownEq() {
        val cur = _ui.value
        val slot = cur.shownSlot ?: cur.activeSlot ?: return
        val eq = cur.eqOf(slot)?.first ?: return
        val name = cur.slotName(slot)
        scope.launch {
            try {
                val text = withContext(io) { engine.eqExport(Engine.json.encodeToString(EqDocument.serializer(), eq), "apo").text }
                _ui.update { it.copy(clipboardOut = text, message = "Copied $name's EQ.") }
            } catch (e: Exception) {
                _ui.update { it.copy(errorBanner = e.message ?: "Couldn't copy the EQ.") }
            }
        }
    }

    /**
     * "Paste EQ": EQ text becomes the pending EQ in "Load EQ to slot". It never writes: that stays with Preview & write.
     */
    fun pasteEq(text: String) {
        if (text.isBlank()) {
            _ui.update { it.copy(message = "Clipboard has no EQ text.") }
            return
        }
        val curve = text.contains("graphiceq", ignoreCase = true)
        // a newer curve ends an older fit inside the engine; anything else has to ask for that
        val pick = newPick(stopFit = !curve)
        if (curve) _ui.update { it.copy(reading = "Fitting bands to the curve…") }
        scope.launch {
            try {
                val doc = withContext(io) { engine.eqFromText(text) }
                if (pick != picks) return@launch
                _ui.update { it.copy(reading = null) }
                if (doc.bands.isEmpty()) {
                    val why = doc.warnings.firstOrNull { it.startsWith("Wavelet") } ?: "No EQ bands found in the clipboard text."
                    _ui.update { it.copy(message = why) }
                } else {
                    val handed = handedSource("Pasted EQ", doc)
                    _ui.update {
                        it.copy(
                            handed = handed, selectedQuickId = handed.id, quickLoadTab = QuickLoadTab.Current,
                            message = loadedMessage("Pasted. Preview & write sends it to the device.", doc.warnings),
                        )
                    }
                }
            } catch (e: Exception) {
                if (pick == picks) _ui.update { it.copy(reading = null, errorBanner = e.message ?: "Couldn't read the pasted EQ.") }
            }
        }
    }

    private fun handedSource(label: String, eq: EqDocument) = QuickLoadSource(
        id = HANDED_SOURCE_ID,
        title = label,
        subtitle = "${eq.bands.size} ${if (eq.bands.size == 1) "band" else "bands"} \u00b7 preamp ${signedDb(eq.preamp)} dB",
        eq = eq,
    )

    fun setStateForTest(state: SharedDeviceUi) {
        _ui.value = state
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    private fun nowClock(): String = SimpleDateFormat("HH:mm", Locale.US).format(Date())
}
