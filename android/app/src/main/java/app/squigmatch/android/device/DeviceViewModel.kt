package app.squigmatch.android.device

import app.squigmatch.shared.device.searchFailedNote
import app.squigmatch.shared.device.keptRestoreDialog
import app.squigmatch.shared.device.deviceMissingNote
import app.squigmatch.shared.device.DacSpecDto
import app.squigmatch.shared.device.HwPlanDto
import app.squigmatch.shared.device.SharedDeviceAsk
import app.squigmatch.shared.device.SharedDeviceOutcome
import app.squigmatch.shared.device.activeAfterRestore
import app.squigmatch.shared.device.dacTook
import app.squigmatch.shared.device.partSlotOf
import app.squigmatch.shared.device.replacedWorthUndoing
import app.squigmatch.shared.device.restoreFailureOutcome
import app.squigmatch.shared.device.resultUnknown
import app.squigmatch.shared.device.writeFailureOutcome
import app.squigmatch.shared.device.KnownSlotDto
import app.squigmatch.shared.device.canGoBackTo
import app.squigmatch.shared.device.catalogueLine

import app.squigmatch.android.AndroidEngine
import app.squigmatch.android.hwRead
import app.squigmatch.android.hwReadAll
import app.squigmatch.android.hwReadSlot
import app.squigmatch.android.hwWrite
import app.squigmatch.android.hwSelect
import app.squigmatch.android.hwEnable
import app.squigmatch.android.hwRestore
import app.squigmatch.android.hwSetDac
import app.squigmatch.android.hwProbe

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.squigmatch.shared.DeviceInfoDto
import app.squigmatch.shared.DeviceSlotDto
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EqHistoryEntryDto
import app.squigmatch.shared.PresetDto
import app.squigmatch.android.ui.SettingsRepository
import app.squigmatch.shared.EqBandDto
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.HwReadDto
import app.squigmatch.shared.HwRestoreDto
import app.squigmatch.shared.HwWriteDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One attached USB device with a HID interface, or one bonded Bluetooth device ([btAddress] set, [usb] null), as the
 * engine's registry sees it.
 */
data class AttachedDevice(
    val usb: UsbDevice?,
    /** Android's name for it (stable while attached): the list key. */
    val name: String,
    val permitted: Boolean,
    /** `hw_identify`'s JSON, passed back to every other call. Empty until [permitted] (names need permission). */
    val raw: String,
    val info: DeviceInfoDto,
    /** Looks like a DAC, dongle or headset (the rest is hidden unless "Show all USB devices" is on). */
    val audio: Boolean = true,
    /** The Bluetooth address when this is a bonded Bluetooth device. */
    val btAddress: String? = null,
    /** Bluetooth only: false when it is paired but not connected right now (switched off, out of range). null: unknown, or USB. */
    val connected: Boolean? = null,
) {
    val isBluetooth: Boolean get() = btAddress != null

    val title: String
        get() = info.product.ifBlank { if (usb != null) "USB device %04X:%04X".format(usb.vendorId, usb.productId) else "Bluetooth device" }

    /** "2972:0104" or "Bluetooth 40:ED:...": the ids under the name. */
    val idText: String
        get() = if (usb != null) "%04X:%04X".format(usb.vendorId, usb.productId) else bluetoothIdText(btAddress.orEmpty())

    /** How to reach it, for the engine and the transport; null for USB and for a Bluetooth device with no channel. */
    val btTarget: BtTarget? get() = btTargetOf(info, btAddress)

    val sig: DeviceSig get() = DeviceSig(name, permitted, raw, audio, connected)
}

private const val FITTING_TO_DEVICE = "Fitting to the device…"

/** The fit preview waiting for the user's choice: what will be stored (after fitting) and how far it is from the ask. */
data class PlanUi(
    val label: String,
    val plan: HwPlanDto,
    val slot: Int,
    val slotName: String,
    val deviceName: String = "",
    /** How close a fitted Wavelet curve came to the pasted one (null: the EQ was not one). */
    val note: String? = null,
)

/** What a finished write or restore tells the user. */
data class DeviceOutcome(
    val title: String,
    val verified: Boolean,
    val diffs: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val detail: String = "",
)

/** Which attached device a dialog's Restore goes to: the same one, else one with its ids that still needs permission. */
fun dialogTarget(found: List<AttachedDevice>, key: String, vid: Int?, pid: Int?): AttachedDevice? =
    found.firstOrNull { it.permitted && it.info.key == key }
        ?: found.firstOrNull { !it.permitted && it.info.vid == vid && it.info.pid == pid }

/** A question waiting for yes or no. */
sealed interface DeviceAsk {
    data class Reset(val slot: Int) : DeviceAsk
    data class Restore(val choice: SharedDeviceAsk.Restore) : DeviceAsk
}

data class DeviceUi(
    /** Every USB device with a HID interface; [visible] is what the screen lists. */
    val devices: List<AttachedDevice> = emptyList(),
    val showAll: Boolean = false,
    /** Bonded Bluetooth devices are listed: the user opened them and, when Android asks, the permission is held. */
    val bluetooth: Boolean = false,
    val selected: String? = null,
    /** The user chose [selected] themselves: a scan doesn't move off it (an automatic choice may be moved). */
    val userPicked: Boolean = false,
    val scanned: Boolean = false,
    /** A USB conversation is running (its label). Only user actions set this; a background scan never does. */
    val busy: String? = null,
    /** The fit preview is being computed (its label). Needs no USB device. */
    val planning: String? = null,
    val read: HwReadDto? = null,
    /** "HH:mm" of the last read. */
    val readAt: String? = null,
    val activeSlot: Int? = null,
    /** The slot whose EQ the chart shows (and the one Write goes to, when it can be written). */
    val shownSlot: Int? = null,
    val compare: Set<Int> = emptySet(),
    val known: Map<Int, KnownSlotDto> = emptyMap(),
    val freqs: List<Double> = emptyList(),
    val dac: JsonObject = JsonObject(emptyMap()),
    /** How the desktop labels the DAC settings and their choices (loaded once). */
    val dacSpecs: Map<String, DacSpecDto> = emptyMap(),
    /** The names the user gave the selected device's slots (slot id -> name); kept on this phone. */
    val names: Map<Int, String> = emptyMap(),
    val plan: PlanUi? = null,
    val ask: DeviceAsk? = null,
    val outcome: DeviceOutcome? = null,
    /** A write or restore that stopped part way, or whose result is unknown. */
    val problem: SharedDeviceOutcome? = null,
    val message: String? = null,
    /** Inline dismissible error banner text (with optional Retry button). */
    val errorBanner: String? = null,
    val canRetryError: Boolean = false,
    /** Text for the screen to put on the clipboard (once), then [DeviceViewModel.clipboardDone]. */
    val clipboardOut: String? = null,
    /** The finished "Dump for support" text, shown in a sheet until dismissed. */
    val dump: String? = null,
    val undo: UndoStack = UndoStack(),
    /** Quick-Load library presets and recent matches/DAC writes. */
    val savedPresets: List<PresetDto> = emptyList(),
    val recentHistory: List<EqHistoryEntryDto> = emptyList(),
) {
    val visible: List<AttachedDevice> get() = if (showAll) devices else devices.filter { it.audio }
    val device: AttachedDevice? get() = visible.firstOrNull { it.name == selected }
    val working: Boolean get() = busy != null || planning != null
    val undoTop: UndoEntry? get() = device?.info?.key?.let { undo.top(it) }
}

/** The slot a write should go to by default: the active one if it is writable, else the first writable. */
fun defaultTargetSlot(info: DeviceInfoDto, active: Int?): Int? =
    info.slots.firstOrNull { it.id == active && it.writable }?.id ?: info.slots.firstOrNull { it.writable }?.id

/** The slot Write goes to: the shown one when it is writable, else the default. */
fun targetSlot(info: DeviceInfoDto, shown: Int?, active: Int?): Int? =
    info.slots.firstOrNull { it.id == shown && it.writable }?.id ?: defaultTargetSlot(info, active)

/** The EQ that makes a slot flat: one peak of 0 dB (a device with no bands at all would not accept an empty write). */
fun flatEqDocument(): EqDocument = EqDocument(0.0, listOf(EqBandDto("PK", 1000.0, 0.0, 1.0, true)))

/**
 * The Device EQ screen's state. USB permission, attach and detach come in through a broadcast receiver; every
 * engine and USB call runs on [Dispatchers.IO], one at a time (a [Mutex]), because a device answers one
 * conversation at a time. A transport (USB HID or a Bluetooth GAIA link) is opened per operation and closed after it.
 *
 * A scan of the USB list ([refresh]) changes the state only when it found something different, and never marks the
 * screen busy, so a scan can't disable controls or close menus and sheets that are open.
 */
class DeviceViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("device_eq", Context.MODE_PRIVATE)
    private var btOptedIn = prefs.getBoolean(BT_ON, false)
    private val _ui = MutableStateFlow(DeviceUi(showAll = prefs.getBoolean(SHOW_ALL, false), bluetooth = bluetoothOn()))
    val ui: StateFlow<DeviceUi> = _ui.asStateFlow()

    private val usb = app.getSystemService(Context.USB_SERVICE) as UsbManager
    private val ops = DeviceOps.app
    private val lock = ops.lock
    private var scanJob: Job? = null
    private var pendingReread = false
    private var planJob: Job? = null
    private var retryAction: (() -> Unit)? = null
    private val partSlots = ops.partSlots
    /** Device name + identity already read automatically once, so a scan doesn't read it again. */
    private var autoRead: String? = null

    private val receiver: BroadcastReceiver

    init {
        receiver = DeviceTransport.registerSystemReceiver(
            context = app,
            permissionAction = ACTION_PERMISSION,
            onDevicesChanged = { refresh() },
            onMessage = { say(it) },
        )
        viewModelScope.launch {       // also what a write left behind after the screen that asked for it closed
            ops.kept.collect { k ->
                _ui.update { u ->
                    val undo = k?.undo?.takeIf { it !in u.undo.entries }?.let { u.undo.push(it) } ?: u.undo
                    u.copy(problem = k?.outcome, undo = undo)
                }
            }
        }
        refresh()
        refreshQuickLoad()
        checkCatalogue()
    }

    /** Once per app run, if update checks are on: fetch a newer device list and re-identify the devices if it changed. */
    private fun checkCatalogue() {
        if (catalogueChecked || !SettingsRepository(getApplication()).settings.value.checkUpdatesOnStart) return
        catalogueChecked = true
        viewModelScope.launch {
            val changed = withContext(Dispatchers.IO) {
                try {
                    val engine = AndroidEngine.get(getApplication())
                    val before = engine.hwCatalogueStatus().version
                    engine.hwCatalogueRefresh(false).version != before
                } catch (_: Exception) { false }
            }
            if (changed) { _ui.update { it.copy(scanned = false) }; refresh() }
        }
    }

    override fun onCleared() {
        runCatching { getApplication<Application>().unregisterReceiver(receiver) }
        DeviceTransport.closeAllPooled()
    }

    // ------------------------------------------------------------------ devices

    /**
     * Lists the attached USB devices that have a HID interface and asks the engine what each one is. Safe to call as
     * often as you like (for a poll): when nothing changed, the UI state is left exactly as it was.
     */
    fun refresh(reread: Boolean = false, background: Boolean = false) {
        pendingReread = pendingReread || reread
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            val found = withContext(Dispatchers.IO) {
                try {
                    attached()
                } catch (e: Exception) {
                    say(e.message ?: "Couldn't list the USB devices.")
                    null
                }
            } ?: return@launch
            val wantReread = pendingReread
            pendingReread = false
            var changed = false
            var detachedOrSwitched = false
            _ui.update { old ->
                changed = false
                detachedOrSwitched = false
                if (old.scanned && sameDevices(old.devices.map { it.sig }, found.map { it.sig })) return@update old
                changed = true
                // Preserve resolved slot banks (e.g. KA15 USERS_B 160..162) when keeping the same device.
                val merged = found.map { d ->
                    val prev = old.devices.firstOrNull {
                        it.name == d.name && it.info.key.isNotEmpty() && it.info.key == d.info.key
                    }
                    if (prev != null && prev.info.slots != d.info.slots && d.info.slots.size <= prev.info.slots.size) {
                        d.copy(info = d.info.copy(slots = prev.info.slots, disabledSlot = prev.info.disabledSlot))
                    } else d
                }
                val shown = if (old.showAll) merged else merged.filter { it.audio }
                val kept = old.selected?.takeIf { s -> shown.any { it.name == s } }
                    ?: shown.singleOrNull { it.permitted && it.info.supported }?.name
                val picked = userPickStands(old.userPicked, old.devices.map { it.name }.toSet(), merged.map { it.name }.toSet())
                val keep = moveOffOfflineBluetooth(kept, shown.map {
                    SelCandidate(it.name, it.permitted && it.info.supported, it.isBluetooth && it.connected == false)
                }, userPicked = picked)
                val nextDev = shown.firstOrNull { it.name == keep }
                val identityChanged = keep != old.selected ||
                    old.device?.info?.key != nextDev?.info?.key ||
                    old.device?.permitted != nextDev?.permitted ||
                    old.device?.info?.supported != nextDev?.info?.supported
                detachedOrSwitched = identityChanged
                val next = old.copy(devices = merged, selected = keep, userPicked = picked, scanned = true)
                if (identityChanged) next.forgetDevice() else next
            }
            if (detachedOrSwitched || wantReread) autoRead = null
            // The slow background look (Fit EQ's connected device) never starts a read: that waits for the user or the Device tab.
            if (changed || wantReread) onDeviceSelected(wantReread, allowAutoRead = !background || wantReread)
            else if (!background) onTabShown()      // a broadcast that found nothing new still reads a device the poll found first
        }
    }

    private fun attached(): List<AttachedDevice> {
        val engine = AndroidEngine.get(getApplication())
        return usb.deviceList.values.filter { UsbHidTransport.hasHid(it) }.sortedBy { it.deviceName }
            .map { describe(engine, it) } + bondedBluetooth(engine)
    }

    /** The Device tab came on screen: read the selected USB device if it hasn't been read yet (a background look doesn't). */
    fun onTabShown() {
        val d = _ui.value.device ?: return
        if (_ui.value.working || !d.permitted || !d.info.supported || d.isBluetooth) return
        val id = d.name + d.raw
        if (autoRead == id) return
        autoRead = id
        read()
    }

    /** The refresh button: look for devices again, then read every slot of the selected one. */
    fun refreshAndRead() = refresh(reread = true)

    /** The selected device's slots without those this unit doesn't have (the list from `hw_identify` stays in raw). */
    private fun hideMissing(raw: String, missing: Collection<Int>) = _ui.update { u ->
        u.copy(devices = u.devices.map { d ->
            if (d.raw != raw || raw.isEmpty()) d
            else {
                val scanned = runCatching { parseDeviceInfo(raw).slots }.getOrDefault(d.info.slots)
                d.copy(info = d.info.copy(slots = slotsWithout(d.info.slots, scanned, missing)))
            }
        })
    }

    private fun DeviceUi.forgetDevice() = copy(
        read = null, readAt = null, activeSlot = null, shownSlot = null, compare = emptySet(), known = emptyMap(),
        freqs = emptyList(), dac = JsonObject(emptyMap()), names = emptyMap(), plan = null, ask = null,
        errorBanner = null, canRetryError = false,
    )

    // ------------------------------------------------------------------ Bluetooth

    private fun hasBluetoothPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(getApplication(), Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun bluetoothOn(): Boolean = bluetoothActive(btOptedIn, Build.VERSION.SDK_INT, hasBluetoothPermission())

    /** True when Android must be asked for the Bluetooth permission before Bluetooth devices can be listed. */
    fun bluetoothNeedsPermission(): Boolean = needsBluetoothPermission(Build.VERSION.SDK_INT, hasBluetoothPermission())

    /** The user turned "Show Bluetooth devices" on or off (the screen asks for the permission first, when needed). */
    fun setBluetooth(on: Boolean) {
        btOptedIn = on
        prefs.edit().putBoolean(BT_ON, on).apply()
        val active = bluetoothOn()
        if (on && !active) say("SquigMatch needs the Nearby devices permission to list Bluetooth devices.")
        _ui.update { it.copy(bluetooth = active, scanned = false) }
        refresh()
    }

    /** The bonded (paired) devices the engine recognises as FiiO, as Device tab entries. Needs BLUETOOTH_CONNECT. */
    @Suppress("MissingPermission")
    private fun bondedBluetooth(engine: Engine): List<AttachedDevice> {
        if (!bluetoothOn()) return emptyList()
        val adapter = (getApplication<Application>().getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            ?: return emptyList()
        val bonded = try {
            adapter.bondedDevices.orEmpty()
        } catch (_: SecurityException) {
            return emptyList()
        }
        val live = BtPresence.connectedAddresses(getApplication(), bonded)
        return bonded.sortedBy { it.address }.mapNotNull { b ->
            val name = try { b.name.orEmpty() } catch (_: SecurityException) { "" }
            val raw = try { engine.hwIdentifyBt(name, b.address) } catch (_: Exception) { null } ?: return@mapNotNull null
            AttachedDevice(null, btListName(b.address), true, raw, parseDeviceInfo(raw), true, b.address, btConnectedFlag(live, b.address))
        }
    }

    /**
     * Runs [block] with a transport to [d]: USB HID opens per operation and closes after; Bluetooth acquires a
     * pooled GAIA lease (pooling SilencePlayer alongside BLE so the Retro Nano stays awake across back-to-back ops).
     */
    private fun <T> withTransport(d: AttachedDevice, block: (DeviceTransport) -> T): T {
        val app = getApplication<Application>()
        val bt = d.btTarget
        val usbDevice = d.usb
        if (usbDevice != null) {
            val t = ReopeningTransport(UsbHidTransport(usb, usbDevice)) {
                usb.deviceList.values
                    .firstOrNull { it.vendorId == usbDevice.vendorId && it.productId == usbDevice.productId && usb.hasPermission(it) }
                    ?.let { UsbHidTransport(usb, it) }
            }
            return try {
                block(t)
            } finally {
                runCatching { t.close() }
            }
        }
        if (bt == null) throw IllegalStateException("This device has no Bluetooth channel SquigMatch can use.")
        val lease = DeviceTransport.acquireBluetooth(app, bt)
        return try {
            block(lease)
        } catch (e: Throwable) {
            DeviceTransport.discardBluetooth(bt.address)
            throw e
        } finally {
            runCatching { lease.close() }
        }
    }

    private fun describe(engine: Engine, d: UsbDevice): AttachedDevice {
        val permitted = usb.hasPermission(d)
        // Names and the serial number are only readable with permission.
        fun <T> guarded(block: () -> T?): T? = try { block() } catch (_: SecurityException) { null }
        val raw = if (permitted) {
            engine.hwIdentify(
                d.vendorId, d.productId, guarded { d.productName }.orEmpty(),
                guarded { d.manufacturerName }.orEmpty(), guarded { d.serialNumber }.orEmpty(),
            )
        } else {
            ""
        }
        val info = if (raw.isEmpty()) DeviceInfoDto(vid = d.vendorId, pid = d.productId) else parseDeviceInfo(raw)
        // Without permission there is no product name: the registry still knows its ids, and a USB audio-class
        // interface says "DAC or headset" on its own.
        val audio = UsbHidTransport.hasAudioInterface(d) ||
            engine.hwAudio(raw.ifEmpty { engine.hwIdentify(d.vendorId, d.productId, "", "", "") })
        return AttachedDevice(d, d.deviceName, permitted, raw, info, audio)
    }

    /** What to do once a device is selected: show what the engine remembers of its slots, and read it once. */
    private fun onDeviceSelected(userAsked: Boolean = false, allowAutoRead: Boolean = true) {
        val d = _ui.value.device ?: return
        if (!d.permitted || !d.info.supported) return
        viewModelScope.launch {
            val names = io { it.hwNames(d.raw) }
            val specs = if (_ui.value.dacSpecs.isEmpty()) io { it.hwDacLabels() } else null
            _ui.update { u ->
                if (u.device?.raw != d.raw) u else u.copy(names = names ?: u.names, dacSpecs = specs ?: u.dacSpecs)
            }
            val known = io { it.hwKnown(d.raw) }
            if (known != null) {
                hideMissing(d.raw, known.missing)
                _ui.update { u ->
                    if (u.device?.raw != d.raw) u
                    else u.copy(known = known.slots.associateBy { it.slot }, freqs = u.freqs.ifEmpty { known.freqs })
                }
            }
        }
        val id = d.name + d.raw
        // USB auto-connect reads only the active slot (fast, non-disruptive); refreshAndRead reads every slot.
        // Bluetooth is read only when asked (the button or refresh): it holds a fragile radio link.
        if (allowAutoRead && autoRead != id && (!d.isBluetooth || userAsked)) {
            autoRead = id
            if (userAsked) readAll() else read()
        }
    }

    fun select(device: AttachedDevice) {
        if (_ui.value.busy != null || _ui.value.selected == device.name) return
        autoRead = null
        _ui.update { it.copy(selected = device.name, userPicked = true).forgetDevice() }
        onDeviceSelected()
    }

    fun setShowAll(on: Boolean) {
        if (_ui.value.busy != null) return
        prefs.edit().putBoolean(SHOW_ALL, on).apply()
        var selectionChanged = false
        _ui.update { old ->
            selectionChanged = false
            val next = old.copy(showAll = on)
            val keep = old.selected?.takeIf { s -> next.visible.any { it.name == s } }
                ?: next.visible.singleOrNull { it.permitted && it.info.supported }?.name
            if (keep != old.selected) {
                selectionChanged = true
                next.copy(selected = keep).forgetDevice()
            } else next
        }
        if (selectionChanged) autoRead = null
        onDeviceSelected()
    }

    /** Shows Android's "Allow SquigMatch to access this USB device?" dialog; the answer arrives as a broadcast. */
    fun requestPermission(device: AttachedDevice) {
        DeviceTransport.requestUsbPermission(getApplication(), usb, device.usb ?: return, ACTION_PERMISSION)
    }

    // ------------------------------------------------------------------ Quick-Load (saved presets & recent history)

    fun refreshQuickLoad() {
        viewModelScope.launch {
            val (presets, history) = withContext(Dispatchers.IO) {
                val engine = runCatching { AndroidEngine.get(getApplication()) }.getOrNull() ?: return@withContext emptyList<PresetDto>() to emptyList<EqHistoryEntryDto>()
                val p = runCatching { engine.presetsList("all", "") }
                    .getOrDefault(emptyList())
                    .sortedWith(compareBy<PresetDto> { !it.favourite }.thenBy { it.name.lowercase(Locale.ROOT) })
                val h = runCatching { engine.eqHistoryList() }.getOrDefault(emptyList())
                p to h
            }
            _ui.update { it.copy(savedPresets = presets, recentHistory = history) }
        }
    }

    fun writePreset(preset: PresetDto, slot: Int? = null) = prepare(preset.name, slot) { preset.eq }

    fun writeHistory(entry: EqHistoryEntryDto, slot: Int? = null) = prepare(entry.label, slot) { entry.eq }

    fun clearHistory() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { AndroidEngine.get(getApplication()).eqHistoryClear() } }
            _ui.update { it.copy(recentHistory = emptyList()) }
        }
    }

    fun dismissErrorBanner() {
        retryAction = null
        _ui.update { it.copy(errorBanner = null, canRetryError = false) }
    }

    fun retryLastError() {
        val action = retryAction ?: return
        dismissErrorBanner()
        action()
    }

    // ------------------------------------------------------------------ slots on screen

    /** Tapping a slot card: show its EQ on the chart. */
    fun show(slot: Int) = _ui.update { it.copy(shownSlot = slot) }

    /** Gives a USER slot its own name (kept on this phone only; most devices can't store names). "" = the default. */
    fun rename(slot: Int, text: String) {
        val d = _ui.value.device ?: return
        val name = cleanSlotName(text)
        viewModelScope.launch {
            val names = io { it.hwRename(d.raw, slot, name) } ?: return@launch
            _ui.update { u -> if (u.device?.raw != d.raw) u else u.copy(names = names) }
        }
    }

    fun toggleCompare(slot: Int) = _ui.update { it.copy(compare = if (slot in it.compare) it.compare - slot else it.compare + slot) }

    // ------------------------------------------------------------------ operations on the selected device

    /** Reads the active slot and its EQ (and the DAC settings, if the device has any). */
    fun read(): Unit = operate("Reading…", retry = { read() }) { d, t ->
        val r = AndroidEngine.get(getApplication()).hwRead(t, d.raw)
        applyState(d, r.slot, r.eq, r.pregain, r.freqs, r.curveDb, r.dac, r.slots, r.disabledSlot)
    }

    /** Lazily reads a single slot without permanently changing the playing slot. */
    fun readSlot(slotId: Int): Unit = operate("Reading slot…", retry = { readSlot(slotId) }) { d, t ->
        val r = AndroidEngine.get(getApplication()).hwReadSlot(t, d.raw, slotId)
        if (slotId in r.missing) {
            say("Slot $slotId isn't on this unit and has been hidden.")
        }
        applyState(d, r.slot, r.eq, r.pregain, r.freqs, r.curveDb, r.dac, r.slots, r.disabledSlot, show = slotId, missing = r.missing)
    }

    /** Reads every slot (each is selected in turn, then the playing one again) and hides slots the unit lacks. */
    fun readAll(): Unit = operate("Reading every slot…", retry = { readAll() }) { d, t ->
        val r = AndroidEngine.get(getApplication()).hwReadAll(t, d.raw)
        val resolvedSlots = r.slots.ifEmpty { d.info.slots }
        val hidden = r.missing.count { mid -> resolvedSlots.any { it.id == mid } }
        val gone = if (hidden == 0) "" else " $hidden listed slot(s) aren't on this unit and are hidden."
        say("Read ${r.read} slot(s).$gone")
        applyState(d, r.slot, r.eq, r.pregain, r.freqs, r.curveDb, r.dac, r.slots, r.disabledSlot, missing = r.missing)
    }

    /** Makes [slot] the active one and updates state in one single bridge call. */
    fun activate(slot: Int, record: Boolean = true, onSuccess: (() -> Unit)? = null) {
        val prev = _ui.value.activeSlot
        operate("Switching…", retry = { activate(slot, record, onSuccess) }, onSuccess = onSuccess) { d, t ->
            val info = d.info
            val r = AndroidEngine.get(getApplication()).hwSelect(t, d.raw, slot)
            applyState(d, r.slot, r.eq, r.pregain, r.freqs, r.curveDb, r.dac, r.slots, r.disabledSlot, show = slot)
            if (record && prev != null && prev != slot && canGoBackTo(prev, r.disabledSlot ?: info.disabledSlot, info.slots + r.slots)) {
                pushUndo(d, backToText(prev, r.disabledSlot ?: info.disabledSlot) { slotName(info, it) }, UndoAction.GoBackTo(prev))
            }
        }
    }

    fun setEnabled(on: Boolean, record: Boolean = true, onSuccess: (() -> Unit)? = null) {
        val prev = _ui.value.activeSlot
        operate(
            if (on) "Turning the EQ on…" else "Turning the EQ off…",
            retry = { setEnabled(on, record, onSuccess) },
            onSuccess = onSuccess,
        ) { d, t ->
            val info = d.info
            val r = AndroidEngine.get(getApplication()).hwEnable(t, d.raw, on)
            applyState(d, r.slot, r.eq, r.pregain, r.freqs, r.curveDb, r.dac, r.slots, r.disabledSlot, show = r.slot)
            if (record) {
                val off = r.disabledSlot ?: info.disabledSlot
                if (prev != null && r.slot != null && prev != r.slot) {
                    pushUndo(d, backToText(prev, off) { slotName(info, it) }, UndoAction.GoBackTo(prev))
                } else {
                    pushUndo(d, if (on) "turn the EQ back off" else "turn the EQ back on", UndoAction.SetEnabled(!on))
                }
            }
        }
    }

    /** Lists this device's backups for the user to choose from. */
    fun askRestore() {
        val d = _ui.value.device ?: return
        viewModelScope.launch {
            val backups = io { it.hwBackups(d.raw) }?.backups ?: return@launch
            _ui.update {
                if (it.device?.name != d.name) it
                else it.copy(ask = DeviceAsk.Restore(SharedDeviceAsk.Restore(d.info.key, d.title, backups)))
            }
        }
    }

    fun selectBackup(path: String) = _ui.update {
        val a = it.ask as? DeviceAsk.Restore ?: return@update it
        it.copy(ask = DeviceAsk.Restore(a.choice.copy(selected = path)))
    }

    fun dismissProblem() {
        ops.taken()
        _ui.update { it.copy(problem = null) }
    }

    /** The Restore button of a write or restore that stopped part way. */
    fun restoreFromProblem() {
        val kept = ops.kept.value ?: return
        val o = kept.outcome
        val path = o.restorePath ?: return
        if (_ui.value.busy != null) return
        _ui.update { it.copy(problem = null, busy = "Looking for the device…") }
        viewModelScope.launch {
            // the device may have been replugged or switched off: look again, and go on only with the same one
            val search = lock.withLock { withContext(Dispatchers.IO) { runCatching { attached() } } }
            val found = search.getOrNull().orEmpty()
            _ui.update { it.copy(busy = null) }
            val d = dialogTarget(found, o.deviceKey, kept.ids?.first, kept.ids?.second)
            fun stay(note: String) = showProblem(kept.copy(outcome = keptRestoreDialog(o, note)))
            if (d != null && !d.permitted) {
                stay("Allow access to the device, then choose ${o.restoreLabel}.")
                requestPermission(d)
            } else if (d == null || (d.isBluetooth && d.connected == false)) {
                stay(search.exceptionOrNull()?.let { searchFailedNote(o.restoreLabel, it) } ?: deviceMissingNote(o.restoreLabel))
            } else {
                refresh()   // the list catches up
                // the listed entry knows the slot ids found by reading
                val listed = _ui.value.devices.firstOrNull { it.name == d.name && it.permitted && it.info.key == d.info.key } ?: d
                restore(o.thenSlot, backupPath = path, target = listed, again = o, onSuccess = {
                    _ui.update { u ->
                        u.copy(undo = u.undo.copy(entries = u.undo.entries.filterNot {
                            it.deviceKey == d.info.key && (it.action as? UndoAction.RestoreBackup)?.backupPath == path
                        }))
                    }
                })
            }
        }
    }

    fun askReset() {
        val s = _ui.value.let { u -> u.device?.info?.let { targetSlot(it, u.shownSlot, u.activeSlot) } } ?: return say("This device has no slot that can be written.")
        _ui.update { it.copy(ask = DeviceAsk.Reset(s)) }
    }

    fun dismissAsk() = _ui.update { it.copy(ask = null) }

    fun confirmAsk() {
        val a = _ui.value.ask ?: return
        _ui.update { it.copy(ask = null) }
        when (a) {
            is DeviceAsk.Restore -> {
                val path = a.choice.selected ?: return
                if (_ui.value.device?.info?.key != a.choice.deviceKey) return say("Selected device changed before restoring; please choose again.")
                restore(backupPath = path, recordUndo = true)
            }
            is DeviceAsk.Reset -> {
                val info = _ui.value.device?.info ?: return
                doWrite("Reset to flat", flatEqDocument(), a.slot, slotName(info, a.slot))
            }
        }
    }

    private fun restore(
        thenSlot: Int? = null,
        label: String = "Restoring the backup…",
        detail: String? = null,
        backupPath: String,
        recordUndo: Boolean = false,
        target: AttachedDevice? = _ui.value.device,
        /** The half-written dialog this was asked for from: a failure brings it back with its button. */
        again: SharedDeviceOutcome? = null,
        againIds: Pair<Int, Int>? = ops.kept.value?.ids,
        againUndo: UndoEntry? = ops.kept.value?.undo,
        onSuccess: (() -> Unit)? = null,
    ) {
        var verified = false
        var opened = false
        val prevActive = _ui.value.activeSlot
        operate(
            label, onSuccess = { if (verified) onSuccess?.invoke() }, target = target, survives = true,
            // the device couldn't even be opened: the dialog comes back, or its Restore button is gone
            onFailure = { e -> if (!opened) again?.let { o -> showProblem(KeptProblem(keptRestoreDialog(o, "Couldn't reach the device: ${e.message ?: "it didn't answer."}"), againIds, againUndo)) } },
        ) { d, t ->
            opened = true
            if (again != null) ops.taken()
            val engine = AndroidEngine.get(getApplication())
            val r: HwRestoreDto = try {
                engine.hwRestore(t, d.raw, thenSlot, backupPath)
            } catch (e: Exception) {
                val problem = runCatching { engine.problemDetails(e.message.orEmpty()) }.getOrNull()
                val slot = partSlotOf(problem)
                val alreadyPart = slot != null && !partSlots.add("${d.info.key}/$slot")
                // only a restore picked from the list lacks an undo entry: an undo keeps its own until it works
                val kept = if (recordUndo) replacedWorthUndoing(problem, again != null || alreadyPart) else ""
                val then = thenSlot ?: prevActive
                val told = restoreFailureOutcome(
                    d.title, d.info.key, e, problem, slotName = slot?.let { slotName(d.info, it) },
                    retryPath = backupPath.takeIf { again != null }, kept = kept,
                ).copy(thenSlot = then)
                if (told.restorePath == null && !resultUnknown(e)) throw e   // a plain refusal: the banner says it
                tellProblem(d, told, undoForRestore(d.info.key, then, kept))
                if (slot != null || resultUnknown(e)) forgetWhatPlays(d, slot)
                return@operate
            }
            // a previous slot that couldn't be selected again isn't an undo that worked
            verified = r.verified && r.warnings.isEmpty()
            if (r.verified) partSlots.remove("${d.info.key}/${r.slot}")
            if (recordUndo) undoForRestore(d.info.key, prevActive, r.replacedBackup)?.let { entry -> _ui.update { it.copy(undo = it.undo.push(entry)) } }
            val name = slotName(d.info, r.slot)
            _ui.update { u ->
                u.copy(
                    outcome = DeviceOutcome(
                        title = (if (r.verified) "Backup restored: " else "Restored, but the read-back differs: ") + "$name on ${d.title}",
                        verified = r.verified, diffs = r.diffs, warnings = r.warnings, detail = detail ?: "The backup was written back to $name on ${d.title}.",
                    ),
                )
            }
            applyState(d, activeAfterRestore(r), r.eq, r.pregain, r.freqs, r.curveDb, r.dac, r.slots, r.disabledSlot, show = r.active ?: r.slot, keepDac = !r.stateAvailable)
        }
    }

    fun setDac(name: String, valueJson: String, record: Boolean = true, onSuccess: (() -> Unit)? = null) {
        val what = _ui.value.dacSpecs[name]?.label ?: name
        var took = false
        operate("Changing $what…", onSuccess = { if (took) onSuccess?.invoke() }) { d, t ->
            val old = _ui.value.dac[name]
            val dac = AndroidEngine.get(getApplication()).hwSetDac(t, d.raw, name, valueJson)
            took = dacTook(dac, name, valueJson)
            _ui.update { u ->
                if (u.selected != d.name || u.device?.info?.key != d.info.key) u else u.copy(dac = dac.takeIf { it.isNotEmpty() } ?: u.dac)
            }
            if (!took) _ui.update { it.copy(errorBanner = "The ${d.title} didn't take the new $what value.") }
            else if (record && old != null && old.toString() != valueJson) {
                pushUndo(d, "set $what back", UndoAction.DacBack(name, old.toString()))
            }
        }
    }

    /** Undoes the last device action on the selected device. Entry is popped only once the op succeeds. */
    fun undo() {
        val u = _ui.value
        val top = u.undoTop ?: return
        if (u.working) return
        val pop: () -> Unit = { _ui.update { it.copy(undo = it.undo.without(top)) } }
        when (val a = top.action) {
            is UndoAction.GoBackTo -> {
                val info = u.device?.info ?: return
                if (a.slot == info.disabledSlot) setEnabled(false, record = false, onSuccess = pop)
                else activate(a.slot, record = false, onSuccess = pop)
            }
            is UndoAction.SetEnabled -> setEnabled(a.on, record = false, onSuccess = pop)
            is UndoAction.DacBack -> setDac(a.name, a.oldValueJson, record = false, onSuccess = pop)
            is UndoAction.RestoreBackup -> restore(a.thenSlot, "Undoing: ${top.text}…", "Put back what was there before the write.", a.backupPath, onSuccess = pop)
        }
    }

    /** Puts the interface and packet report on the clipboard (the screen does the copying). */
    fun copyReport() {
        val d = _ui.value.device ?: return
        viewModelScope.launch {
            val where = d.usb?.let { UsbHidTransport.describe(it) } ?: ("Android Bluetooth: " + d.btAddress + ", " + (d.btTarget?.kind ?: "no channel"))
            val text = io { it.hwReport(d.raw.ifEmpty { "{\"vid\":${d.usb?.vendorId ?: 0},\"pid\":${d.usb?.productId ?: 0}}" }, where + catalogueNote(it)) }
            if (text != null) _ui.update { it.copy(clipboardOut = text) }
        }
    }

    /**
     * "Dump for support": a read-only probe of the selected device, supported or not. [operate] refuses unsupported
     * devices (it only serves EQ operations), so this opens the transport itself; nothing is ever written.
     */
    fun dumpForSupport() {
        val d = _ui.value.device ?: return
        if (d.isBluetooth) return say("Dump for support is only available for USB devices. Use Copy device report instead.")
        val usbDevice = d.usb ?: return
        if (!d.permitted) return requestPermission(d)
        viewModelScope.launch {
            lock.withLock {
                _ui.update { it.copy(busy = "Reading the device for support…") }
                try {
                    val info = d.raw.ifEmpty { "{\"vid\":${usbDevice.vendorId},\"pid\":${usbDevice.productId}}" }
                    val probe = withContext(Dispatchers.IO) {
                        val t = UsbHidTransport(usb, usbDevice)
                        try {
                            val descriptor = t.reportDescriptor()?.let { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }.orEmpty()
                            AndroidEngine.get(getApplication()).hwProbe(t, info, descriptor)
                        } finally {
                            runCatching { t.close() }
                        }
                    }
                    _ui.update { it.copy(dump = probe.text) }
                } catch (e: Exception) {
                    say(e.message ?: "Something went wrong.")
                } finally {
                    _ui.update { it.copy(busy = null) }
                }
            }
        }
    }

    /** Puts a finished dump on the clipboard (the screen does the copying). */
    fun copyDump() = _ui.update { u -> u.dump?.let { u.copy(clipboardOut = it) } ?: u }

    fun dismissDump() = _ui.update { it.copy(dump = null) }

    /** The EQ of the shown slot (or the last read) as Equalizer APO text, for the clipboard. */
    fun copyEq() {
        val doc = shownEq() ?: return say("Read the device first.")
        viewModelScope.launch {
            val json = Engine.json.encodeToString(EqDocument.serializer(), doc.copy(warnings = emptyList()))
            val text = io { it.eqExport(json, "apo") }?.text
            if (text != null) _ui.update { it.copy(clipboardOut = text) }
        }
    }

    /** The shown slot's EQ if known (and not EQ off), else null. */
    fun shownEq(): EqDocument? = _ui.value.let { u ->
        val s = u.shownSlot ?: u.activeSlot
        val off = u.device?.info?.disabledSlot
        if (s != null && off != null && s == off) return@let null
        if (s != null && s == u.activeSlot) u.read?.eq else s?.let { u.known[it]?.eq }
    }

    fun clipboardDone() = _ui.update { it.copy(clipboardOut = null) }

    // ------------------------------------------------------------------ writing

    /** The editor's EQ: preview the fit, then ask. [slot] defaults to the shown slot. */
    fun writeEditor(doc: EqDocument, slot: Int? = null) = prepare("The EQ editor's EQ", slot) { doc }

    /** The last fit of [kind] ("iem" or "headphone"). */
    fun writeFit(kind: String, slot: Int? = null) {
        val what = if (kind == "iem") "IEM" else "headphone"
        prepare("The last $what fit", slot) { engine ->
            val doc = engine.eqFromFitFull(kind)
            if (doc.bands.isEmpty()) throw Engine.EngineError("There is no $what fit yet. Fit one on the main page first.")
            doc
        }
    }

    /** EQ text from the clipboard (APO or AutoEQ). */
    fun writePasted(text: String, slot: Int? = null) = prepare(
        "The pasted EQ", slot,
        first = if (text.contains("graphiceq", ignoreCase = true)) "Fitting bands to the curve…" else FITTING_TO_DEVICE,
    ) { engine ->
        val doc = engine.eqFromText(text)
        if (doc.bands.isEmpty() && doc.preamp == 0.0) {
            throw Engine.EngineError(doc.warnings.firstOrNull { it.startsWith("Wavelet") } ?: "The clipboard has no EQ in it.")
        }
        doc
    }

    private fun prepare(label: String, slot: Int?, first: String = FITTING_TO_DEVICE, source: (Engine) -> EqDocument) {
        val u = _ui.value
        val d = u.device ?: return
        if (u.busy != null) return
        val target = slot ?: targetSlot(d.info, u.shownSlot, u.activeSlot) ?: return say("This device has no slot that can be written.")
        val name = slotName(d.info, target)
        planJob?.cancel()
        planJob = viewModelScope.launch {
            _ui.update { it.copy(planning = first) }
            val planUi = io { engine ->
                val read = source(engine)
                val note = read.warnings.firstOrNull { it.startsWith("Wavelet") }
                val doc = read.copy(warnings = emptyList())
                if (doc.bands.isEmpty() && doc.preamp == 0.0) throw Engine.EngineError("There is nothing to write: add a band first.")
                PlanUi(label, engine.hwPlan(Engine.json.encodeToString(EqDocument.serializer(), doc), d.raw), target, name, d.info.product.ifBlank { d.info.model }, note)
            }
            _ui.update { cur ->
                if (cur.selected != d.name || cur.device?.info?.key != d.info.key) cur.copy(planning = null)
                else cur.copy(planning = null, plan = planUi ?: cur.plan)
            }
        }
    }

    fun cancelWrite() = _ui.update { it.copy(plan = null) }

    /** The user said yes to the preview: back up the slot, write what the device would store, read back, compare. */
    fun confirmWrite() {
        val c = _ui.value.plan ?: return
        _ui.update { it.copy(plan = null) }
        doWrite(c.label, c.plan.eq, c.slot, c.slotName)
    }

    private fun doWrite(label: String, doc: EqDocument, slot: Int, slotName: String) {
        val prevActive = _ui.value.activeSlot
        operate("Writing to $slotName…", survives = true) { d, t ->
            val json = Engine.json.encodeToString(EqDocument.serializer(), doc.copy(warnings = emptyList()))
            val engine = AndroidEngine.get(getApplication())
            val w: HwWriteDto = try {
                engine.hwWrite(t, d.raw, json, slot, label)
            } catch (e: Exception) {
                val problem = runCatching { engine.problemDetails(e.message.orEmpty()) }.getOrNull()
                val told = writeFailureOutcome(slotName, d.title, d.info.key, e, problem).copy(thenSlot = prevActive)
                if (told.restorePath == null && !resultUnknown(e)) throw e   // refused before writing: the banner says why
                // a write that stopped part way saved a backup first: the dialog and Undo can put it back
                partSlotOf(problem)?.let { partSlots += "${d.info.key}/$it" }
                tellProblem(d, told, undoForWrite(d.info.key, slotName, prevActive, told.restorePath.orEmpty()))
                forgetWhatPlays(d, slot)
                return@operate
            }
            if (w.verified) partSlots.remove("${d.info.key}/${w.slot ?: slot}")
            val displayLabel = if (label == "Reset to flat") "A flat EQ" else label
            // told whatever is selected now: the outcome names the device
            _ui.update { u ->
                u.copy(
                    outcome = DeviceOutcome(
                        title = (if (w.verified) "Written and verified: " else "Written, but the read-back differs: ") + "$slotName on ${d.title}",
                        verified = w.verified, diffs = w.diffs, warnings = w.warnings,
                        detail = "$displayLabel is now in $slotName. The old contents were saved first (${w.backup.substringAfterLast('/')}); Restore backup puts them back.",
                    ),
                )
            }
            applyState(d, w.slot ?: slot, w.eq, w.pregain, w.freqs, w.curveDb, w.dac, w.slots, w.disabledSlot, show = slot, keepDac = !w.stateAvailable)
            undoForWrite(d.info.key, slotName, prevActive, w.backup)?.let { entry -> _ui.update { it.copy(undo = it.undo.push(entry)) } }
            if (w.verified) refreshQuickLoad()
        }
    }

    /** Shows the dialog, and drops a broken Bluetooth link so that its Restore connects afresh. */
    private fun tellProblem(d: AttachedDevice, told: SharedDeviceOutcome, undo: UndoEntry?) {
        showProblem(KeptProblem(told, d.usb?.let { it.vendorId to it.productId }, undo))
        d.btTarget?.let { DeviceTransport.discardBluetooth(it.address) }
    }

    /** Held by [ops] until dismissed, so that the next screen shows it if this one is gone. */
    private fun showProblem(kept: KeptProblem) {
        ops.keep(kept)
        _ui.update { u ->
            val undo = kept.undo?.takeIf { it !in u.undo.entries }?.let { u.undo.push(it) } ?: u.undo
            u.copy(problem = kept.outcome, undo = undo)
        }
    }

    /** After a write that may have changed the device: which slot plays, and what [slot] holds, aren't known. */
    private fun forgetWhatPlays(d: AttachedDevice, slot: Int?) = _ui.update { u ->
        if (u.selected != d.name || u.device?.info?.key != d.info.key) u
        else u.copy(activeSlot = null, known = if (slot == null) u.known else u.known - slot, compare = if (slot == null) u.compare else u.compare - slot)
    }

    fun dismissOutcome() = _ui.update { it.copy(outcome = null) }

    fun say(text: String) = _ui.update { it.copy(message = text) }

    fun consumeMessage() = _ui.update { it.copy(message = null) }

    // ------------------------------------------------------------------ plumbing

    private fun slotName(info: DeviceInfoDto, id: Int): String =
        if (id == info.disabledSlot) "EQ off" else slotLabelOf(info, _ui.value.names, id)

    private fun pushUndo(d: AttachedDevice, text: String, action: UndoAction) =
        _ui.update { it.copy(undo = it.undo.push(UndoEntry(d.info.key, text, action))) }

    /** Applies unified post-op state from a single bridge call (no extra USB/BT round-trip). */
    private fun applyState(
        d: AttachedDevice,
        slot: Int?,
        eq: EqDocument,
        pregain: Double,
        freqs: List<Double>,
        curveDb: List<Double>,
        dac: JsonObject,
        resolvedSlots: List<DeviceSlotDto>,
        resolvedDisabled: Int?,
        show: Int? = null,
        missing: Collection<Int> = emptyList(),
        /** The device couldn't be read again: [dac] is empty, keep the settings already shown. */
        keepDac: Boolean = false,
    ) {
        val engine = AndroidEngine.get(getApplication())
        val known = try { engine.hwKnown(d.raw) } catch (_: Exception) { null }
        val effectiveMissing = if (missing.isNotEmpty()) missing else known?.missing.orEmpty()
        val at = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        val readDto = HwReadDto(
            slot = slot, eq = eq, pregain = pregain, freqs = freqs, curveDb = curveDb,
            dac = dac, slots = resolvedSlots, disabledSlot = resolvedDisabled,
        )
        _ui.update { u ->
            if (u.selected != d.name || u.device?.info?.key != d.info.key) return@update u
            val updatedDevices = u.devices.map { dev ->
                if (dev.name != d.name || dev.info.key != d.info.key) dev
                else {
                    val baseSlots = resolvedSlots.ifEmpty { runCatching { parseDeviceInfo(d.raw).slots }.getOrDefault(dev.info.slots) }
                    val filteredSlots = baseSlots.filter { it.id !in effectiveMissing }
                    val nextDisabled = resolvedDisabled ?: dev.info.disabledSlot
                    dev.copy(info = dev.info.copy(slots = filteredSlots, disabledSlot = nextDisabled))
                }
            }
            val currentInfo = updatedDevices.firstOrNull { it.name == u.selected }?.info ?: d.info
            val validShow = show?.takeIf { s -> currentInfo.slots.any { sl -> sl.id == s } || s == currentInfo.disabledSlot }
            val keepShown = u.shownSlot?.takeIf { s -> currentInfo.slots.any { sl -> sl.id == s } || s == currentInfo.disabledSlot }
            u.copy(
                devices = updatedDevices,
                read = readDto, readAt = at, activeSlot = slot, dac = if (keepDac) u.dac else dac,
                freqs = freqs.ifEmpty { u.freqs },
                known = known?.slots?.associateBy { k -> k.slot } ?: u.known,
                shownSlot = validShow ?: keepShown ?: slot ?: defaultTargetSlot(currentInfo, slot),
                errorBanner = null, canRetryError = false,
            )
        }
    }

    /** Runs [block] on the selected, supported device using USB HID or a pooled Bluetooth transport. */
    private fun operate(
        label: String,
        retry: (() -> Unit)? = null,
        onSuccess: (() -> Unit)? = null,
        target: AttachedDevice? = _ui.value.device,
        onFailure: ((Exception) -> Unit)? = null,
        /** A write or restore: it goes on when this screen is closed. */
        survives: Boolean = false,
        block: (AttachedDevice, DeviceTransport) -> Unit,
    ) {
        val d = target ?: return
        if (!d.permitted || !d.info.supported) return
        (if (survives) ops.scope else viewModelScope).launch {
            lock.withLock {
                _ui.update { it.copy(busy = label, errorBanner = null, canRetryError = false) }
                try {
                    withContext(Dispatchers.IO) {
                        withTransport(d) { t -> block(d, t) }
                    }
                    retryAction = null
                    onSuccess?.invoke()
                } catch (e: Exception) {
                    val msg = e.message ?: "Something went wrong."
                    retryAction = retry
                    _ui.update { it.copy(errorBanner = msg, canRetryError = retry != null) }
                    onFailure?.invoke(e)
                } finally {
                    _ui.update { it.copy(busy = null) }
                }
            }
        }
    }

    private fun catalogueNote(engine: Engine): String = try {
        "\n" + catalogueLine(engine.hwCatalogueStatus())
    } catch (_: Exception) { "" }

    private suspend fun <T> io(block: (Engine) -> T): T? = withContext(Dispatchers.IO) {
        try {
            block(AndroidEngine.get(getApplication()))
        } catch (e: Exception) {
            say(e.message ?: "Something went wrong.")
            null
        }
    }

    companion object {
        @Volatile private var catalogueChecked = false
        const val ACTION_PERMISSION = "app.squigmatch.android.USB_PERMISSION"
        private const val SHOW_ALL = "show_all_usb"
        private const val BT_ON = "show_bluetooth"
    }
}

/** A `hw_identify` JSON as a [DeviceInfoDto]. */
fun parseDeviceInfo(raw: String): DeviceInfoDto = Engine.json.decodeFromString(DeviceInfoDto.serializer(), raw)
