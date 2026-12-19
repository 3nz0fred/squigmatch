package app.squigmatch.android.device

import app.squigmatch.android.AndroidEngine
import app.squigmatch.android.presetsList
import app.squigmatch.android.hwRead
import app.squigmatch.android.hwReadAll
import app.squigmatch.android.hwReadSlot
import app.squigmatch.android.hwWrite
import app.squigmatch.android.hwSelect
import app.squigmatch.android.hwEnable
import app.squigmatch.android.hwRestore
import app.squigmatch.android.hwPlan
import app.squigmatch.android.hwKnown
import app.squigmatch.android.hwSetDac
import app.squigmatch.android.hwDacLabels
import app.squigmatch.android.hwCatalogueStatus
import app.squigmatch.android.hwCatalogueRefresh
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
import app.squigmatch.android.DeviceInfoDto
import app.squigmatch.android.DeviceSlotDto
import app.squigmatch.android.Engine
import app.squigmatch.android.EqHistoryEntryDto
import app.squigmatch.android.PresetDto
import app.squigmatch.android.ui.SettingsRepository
import app.squigmatch.android.EqBandDto
import app.squigmatch.android.EqDocument
import app.squigmatch.android.HwReadDto
import app.squigmatch.android.HwRestoreDto
import app.squigmatch.android.HwWriteDto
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

/** The fit preview waiting for the user's choice: what will be stored (after fitting) and how far it is from the ask. */
data class PlanUi(
    val label: String,
    val plan: HwPlanDto,
    val slot: Int,
    val slotName: String,
)

/** What a finished write or restore tells the user. */
data class DeviceOutcome(
    val title: String,
    val verified: Boolean,
    val diffs: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val detail: String = "",
)

/** A question waiting for yes or no. */
sealed interface DeviceAsk {
    data class Reset(val slot: Int) : DeviceAsk
    data object Restore : DeviceAsk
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
    private val lock = Mutex()
    private var scanJob: Job? = null
    private var pendingReread = false
    private var planJob: Job? = null
    private var retryAction: (() -> Unit)? = null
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
                    val engine = AndroidEngine.get(getApplication())
                    usb.deviceList.values.filter { UsbHidTransport.hasHid(it) }.sortedBy { it.deviceName }
                        .map { describe(engine, it) } + bondedBluetooth(engine)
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
                val all = runCatching { parseDeviceInfo(raw).slots }.getOrDefault(d.info.slots)
                d.copy(info = d.info.copy(slots = all.filter { it.id !in missing }))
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
            val t = UsbHidTransport(usb, usbDevice)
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
        if (_ui.value.selected == device.name) return
        autoRead = null
        _ui.update { it.copy(selected = device.name, userPicked = true).forgetDevice() }
        onDeviceSelected()
    }

    fun setShowAll(on: Boolean) {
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
        operate("Switching…", retry = { activate(slot, record, onSuccess) }, onSuccess = onSuccess) { d, t ->
            val prev = _ui.value.activeSlot
            val info = d.info
            val r = AndroidEngine.get(getApplication()).hwSelect(t, d.raw, slot)
            applyState(d, r.slot, r.eq, r.pregain, r.freqs, r.curveDb, r.dac, r.slots, r.disabledSlot, show = slot)
            if (record && prev != null && prev != slot) {
                pushUndo(d, backToText(prev, r.disabledSlot ?: info.disabledSlot) { slotName(info, it) }, UndoAction.GoBackTo(prev))
            }
        }
    }

    fun setEnabled(on: Boolean, record: Boolean = true, onSuccess: (() -> Unit)? = null) {
        operate(
            if (on) "Turning the EQ on…" else "Turning the EQ off…",
            retry = { setEnabled(on, record, onSuccess) },
            onSuccess = onSuccess,
        ) { d, t ->
            val prev = _ui.value.activeSlot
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

    fun askRestore() = _ui.update { it.copy(ask = DeviceAsk.Restore) }

    fun askReset() {
        val s = _ui.value.let { u -> u.device?.info?.let { targetSlot(it, u.shownSlot, u.activeSlot) } } ?: return say("This device has no slot that can be written.")
        _ui.update { it.copy(ask = DeviceAsk.Reset(s)) }
    }

    fun dismissAsk() = _ui.update { it.copy(ask = null) }

    fun confirmAsk() {
        val a = _ui.value.ask ?: return
        _ui.update { it.copy(ask = null) }
        when (a) {
            DeviceAsk.Restore -> restore()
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
        onSuccess: (() -> Unit)? = null,
    ) = operate(label, onSuccess = onSuccess) { d, t ->
        val r: HwRestoreDto = AndroidEngine.get(getApplication()).hwRestore(t, d.raw, thenSlot)
        val name = slotName(d.info, r.slot)
        _ui.update { u ->
            if (u.selected != d.name || u.device?.info?.key != d.info.key) u
            else u.copy(
                outcome = DeviceOutcome(
                    title = if (r.verified) "Backup restored" else "Restored, but the read-back differs",
                    verified = r.verified, diffs = r.diffs, detail = detail ?: "The last backup was written back to $name.",
                ),
            )
        }
        applyState(d, r.active ?: r.slot, r.eq, r.pregain, r.freqs, r.curveDb, r.dac, r.slots, r.disabledSlot, show = r.active ?: r.slot)
    }

    fun setDac(name: String, valueJson: String, record: Boolean = true, onSuccess: (() -> Unit)? = null) {
        val what = _ui.value.dacSpecs[name]?.label ?: name
        operate("Changing $what…", onSuccess = onSuccess) { d, t ->
            val old = _ui.value.dac[name]
            val dac = AndroidEngine.get(getApplication()).hwSetDac(t, d.raw, name, valueJson)
            _ui.update { u ->
                if (u.selected != d.name || u.device?.info?.key != d.info.key) u else u.copy(dac = dac)
            }
            if (record && old != null && old.toString() != valueJson) {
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
            is UndoAction.RestoreBackup -> restore(a.thenSlot, "Undoing: ${top.text}…", "Put back what was there before the write.", onSuccess = pop)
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
            val doc = engine.eqFromFit(kind)
            if (doc.bands.isEmpty()) throw Engine.EngineError("There is no $what fit yet. Fit one on the main page first.")
            doc
        }
    }

    /** EQ text from the clipboard (APO or AutoEQ). */
    fun writePasted(text: String, slot: Int? = null) = prepare("The pasted EQ", slot) { engine ->
        val doc = engine.eqFromText(text)
        if (doc.bands.isEmpty() && doc.preamp == 0.0) throw Engine.EngineError("The clipboard has no EQ in it.")
        doc
    }

    private fun prepare(label: String, slot: Int?, source: (Engine) -> EqDocument) {
        val u = _ui.value
        val d = u.device ?: return
        if (u.busy != null) return
        val target = slot ?: targetSlot(d.info, u.shownSlot, u.activeSlot) ?: return say("This device has no slot that can be written.")
        val name = slotName(d.info, target)
        planJob?.cancel()
        planJob = viewModelScope.launch {
            _ui.update { it.copy(planning = "Fitting to the device…") }
            val planUi = io { engine ->
                val doc = source(engine).copy(warnings = emptyList())
                if (doc.bands.isEmpty() && doc.preamp == 0.0) throw Engine.EngineError("There is nothing to write: add a band first.")
                PlanUi(label, engine.hwPlan(Engine.json.encodeToString(EqDocument.serializer(), doc), d.raw), target, name)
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
        operate("Writing to $slotName…") { d, t ->
            val prevActive = _ui.value.activeSlot
            val json = Engine.json.encodeToString(EqDocument.serializer(), doc.copy(warnings = emptyList()))
            val w: HwWriteDto = AndroidEngine.get(getApplication()).hwWrite(t, d.raw, json, slot, label)
            val displayLabel = if (label == "Reset to flat") "A flat EQ" else label
            _ui.update { u ->
                if (u.selected != d.name || u.device?.info?.key != d.info.key) u
                else u.copy(
                    outcome = DeviceOutcome(
                        title = if (w.verified) "Written and verified" else "Written, but the read-back differs",
                        verified = w.verified, diffs = w.diffs, warnings = w.warnings,
                        detail = "$displayLabel is now in $slotName. The old contents were saved first (${w.backup.substringAfterLast('/')}); Restore backup puts them back.",
                    ),
                )
            }
            applyState(d, w.slot ?: slot, w.eq, w.pregain, w.freqs, w.curveDb, w.dac, w.slots, w.disabledSlot, show = slot)
            pushUndo(d, "put back what $slotName held before the write", UndoAction.RestoreBackup(prevActive))
            if (w.verified) refreshQuickLoad()
        }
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
                read = readDto, readAt = at, activeSlot = slot, dac = dac,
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
        block: (AttachedDevice, DeviceTransport) -> Unit,
    ) {
        val d = _ui.value.device ?: return
        if (!d.permitted || !d.info.supported) return
        viewModelScope.launch {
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
