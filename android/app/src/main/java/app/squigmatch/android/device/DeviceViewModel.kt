package app.squigmatch.android.device

import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import app.squigmatch.android.Engine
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
) {
    val isBluetooth: Boolean get() = btAddress != null

    val title: String
        get() = info.product.ifBlank { if (usb != null) "USB device %04X:%04X".format(usb.vendorId, usb.productId) else "Bluetooth device" }

    /** "2972:0104" or "Bluetooth 40:ED:...": the ids under the name. */
    val idText: String
        get() = if (usb != null) "%04X:%04X".format(usb.vendorId, usb.productId) else bluetoothIdText(btAddress.orEmpty())

    /** How to reach it, for the engine and the transport; null for USB and for a Bluetooth device with no channel. */
    val btTarget: BtTarget? get() = btTargetOf(info, btAddress)

    val sig: DeviceSig get() = DeviceSig(name, permitted, raw, audio)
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
    /** Text for the screen to put on the clipboard (once), then [DeviceViewModel.clipboardDone]. */
    val clipboardOut: String? = null,
    /** The finished "Dump for support" text, shown in a sheet until dismissed. */
    val dump: String? = null,
    val undo: UndoStack = UndoStack(),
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
    /** Device name + identity already read automatically once, so a scan doesn't read it again. */
    private var autoRead: String? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refresh()
    }

    init {
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(ACTION_PERMISSION)
        }
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        refresh()
        checkCatalogue()
    }

    /** Once per app run, if update checks are on: fetch a newer device list and re-identify the devices if it changed. */
    private fun checkCatalogue() {
        if (catalogueChecked || !SettingsRepository(getApplication()).settings.value.checkUpdatesOnStart) return
        catalogueChecked = true
        viewModelScope.launch {
            val changed = withContext(Dispatchers.IO) {
                try {
                    val engine = Engine.get(getApplication())
                    val before = engine.hwCatalogueStatus().version
                    engine.hwCatalogueRefresh(false).version != before
                } catch (_: Exception) { false }
            }
            if (changed) { _ui.update { it.copy(scanned = false) }; refresh() }
        }
    }

    override fun onCleared() {
        getApplication<Application>().unregisterReceiver(receiver)
    }

    // ------------------------------------------------------------------ devices

    /**
     * Lists the attached USB devices that have a HID interface and asks the engine what each one is. Safe to call as
     * often as you like (for a poll): when nothing changed, the UI state is left exactly as it was.
     */
    fun refresh(reread: Boolean = false) {
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            val found = withContext(Dispatchers.IO) {
                try {
                    val engine = Engine.get(getApplication())
                    usb.deviceList.values.filter { UsbHidTransport.hasHid(it) }.sortedBy { it.deviceName }
                        .map { describe(engine, it) } + bondedBluetooth(engine)
                } catch (e: Exception) {
                    say(e.message ?: "Couldn't list the USB devices.")
                    null
                }
            } ?: return@launch
            var changed = false
            _ui.update { old ->
                if (old.scanned && sameDevices(old.devices.map { it.sig }, found.map { it.sig })) return@update old
                changed = true
                val shown = if (old.showAll) found else found.filter { it.audio }
                val keep = old.selected?.takeIf { s -> shown.any { it.name == s } }
                    ?: shown.singleOrNull { it.permitted && it.info.supported }?.name
                val identityChanged = keep != old.selected ||
                    old.device?.raw != shown.firstOrNull { it.name == keep }?.raw
                val next = old.copy(devices = found, selected = keep, scanned = true)
                if (identityChanged) next.forgetDevice() else next
            }
            if (reread) autoRead = null            // the refresh button: read every slot again, even if nothing changed
            if (changed || reread) onDeviceSelected(reread)
        }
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
        return bonded.sortedBy { it.address }.mapNotNull { b ->
            val name = try { b.name.orEmpty() } catch (_: SecurityException) { "" }
            val raw = try { engine.hwIdentifyBt(name, b.address) } catch (_: Exception) { null } ?: return@mapNotNull null
            AttachedDevice(null, btListName(b.address), true, raw, parseDeviceInfo(raw), true, b.address)
        }
    }

    /**
     * Opens the connection to [d] for one operation: USB HID, or the Bluetooth link its identity names. The caller
     * closes it. Throws with a message for the user when the device can't be reached.
     */
    private fun openTransport(d: AttachedDevice): DeviceTransport {
        val app = getApplication<Application>()
        val bt = d.btTarget
        val usbDevice = d.usb
        return when {
            usbDevice != null -> UsbHidTransport(usb, usbDevice)
            bt == null -> throw IllegalStateException("This device has no Bluetooth channel SquigMatch can use.")
            bt.kind == BtKind.BLE -> BleGaiaTransport(app, bt.address)
            else -> SppGaiaTransport(app, bt.address)
        }
    }

    /**
     * Runs [block] with a transport to [d], closing it afterwards. A device that needs audio (Retro Nano) gets silence
     * on the phone's Bluetooth output for the whole time: it starts before the connect, whose own settle time counts
     * towards the ~1 s lead-in A2DP needs.
     */
    private fun <T> withTransport(d: AttachedDevice, block: (DeviceTransport) -> T): T {
        val silence = d.btTarget?.takeIf { it.needsAudio }?.let { SilencePlayer(getApplication(), it.address) }
        try {
            silence?.start()
            val t = openTransport(d)
            try {
                silence?.awaitLeadIn()
                return block(t)
            } finally {
                runCatching { t.close() }
            }
        } finally {
            silence?.stop()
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
    private fun onDeviceSelected(userAsked: Boolean = false) {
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
        // A Bluetooth device is read only when asked (the button or refresh): it plays silence and holds a fragile link.
        if (autoRead != id && (!d.isBluetooth || userAsked)) {
            autoRead = id
            readAll()   // a newly attached or chosen device: every slot, not just the playing one
        }
    }

    fun select(device: AttachedDevice) {
        if (_ui.value.selected == device.name) return
        _ui.update { it.copy(selected = device.name).forgetDevice() }
        onDeviceSelected()
    }

    fun setShowAll(on: Boolean) {
        prefs.edit().putBoolean(SHOW_ALL, on).apply()
        _ui.update { old ->
            val next = old.copy(showAll = on)
            val keep = old.selected?.takeIf { s -> next.visible.any { it.name == s } }
                ?: next.visible.singleOrNull { it.permitted && it.info.supported }?.name
            if (keep != old.selected) next.copy(selected = keep).forgetDevice() else next
        }
        onDeviceSelected()
    }

    /** Shows Android's "Allow SquigMatch to access this USB device?" dialog; the answer arrives as a broadcast. */
    fun requestPermission(device: AttachedDevice) {
        val app = getApplication<Application>()
        // The system fills in the granted/denied extras, so the PendingIntent must be mutable on API 31+.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pending = PendingIntent.getBroadcast(app, 0, Intent(ACTION_PERMISSION).setPackage(app.packageName), flags)
        usb.requestPermission(device.usb ?: return, pending)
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
    fun read() = operate("Reading…") { d, t -> readInto(d, t) }

    /** Reads every slot (each is selected in turn, then the playing one again) and hides slots the unit lacks. */
    fun readAll() = operate("Reading every slot…") { d, t -> readInto(d, t, all = true) }

    /** Makes [slot] the active one, then reads it. */
    fun activate(slot: Int, record: Boolean = true) {
        val prev = _ui.value.activeSlot
        val info = _ui.value.device?.info ?: return
        operate("Switching…") { d, t ->
            Engine.get(getApplication()).hwSelect(t, d.raw, slot)
            readInto(d, t, show = slot)
            if (record && prev != null && prev != slot) {
                pushUndo(d, backToText(prev, info.disabledSlot) { slotName(info, it) }, UndoAction.GoBackTo(prev))
            }
        }
    }

    fun setEnabled(on: Boolean, record: Boolean = true) {
        val prev = _ui.value.activeSlot
        val info = _ui.value.device?.info ?: return
        operate(if (on) "Turning the EQ on…" else "Turning the EQ off…") { d, t ->
            val r = Engine.get(getApplication()).hwEnable(t, d.raw, on)
            readInto(d, t, show = r.slot)
            if (record) {
                if (prev != null && r.slot != null && prev != r.slot) {
                    pushUndo(d, backToText(prev, info.disabledSlot) { slotName(info, it) }, UndoAction.GoBackTo(prev))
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
                doWrite("A flat EQ", flatEqDocument(), a.slot, slotName(info, a.slot))
            }
        }
    }

    private fun restore(thenSlot: Int? = null, label: String = "Restoring the backup…", detail: String? = null) =
        operate(label) { d, t ->
            val r: HwRestoreDto = Engine.get(getApplication()).hwRestore(t, d.raw, thenSlot)
            val name = slotName(d.info, r.slot)
            _ui.update {
                it.copy(
                    outcome = DeviceOutcome(
                        title = if (r.verified) "Backup restored" else "Restored, but the read-back differs",
                        verified = r.verified, diffs = r.diffs, detail = detail ?: "The last backup was written back to $name.",
                    ),
                )
            }
            readInto(d, t, show = r.active ?: r.slot)
        }

    fun setDac(name: String, valueJson: String, record: Boolean = true) {
        val old = _ui.value.dac[name]
        val what = _ui.value.dacSpecs[name]?.label ?: name
        operate("Changing $what…") { d, t ->
            val dac = Engine.get(getApplication()).hwSetDac(t, d.raw, name, valueJson)
            _ui.update { it.copy(dac = dac) }
            if (record && old != null && old.toString() != valueJson) {
                pushUndo(d, "set $what back", UndoAction.DacBack(name, old.toString()))
            }
        }
    }

    /** Undoes the last device action on the selected device. Undoing is never itself recorded. */
    fun undo() {
        val u = _ui.value
        val top = u.undoTop ?: return
        if (u.working) return
        _ui.update { it.copy(undo = it.undo.without(top)) }
        when (val a = top.action) {
            is UndoAction.GoBackTo -> {
                val info = u.device?.info ?: return
                if (a.slot == info.disabledSlot) setEnabled(false, record = false) else activate(a.slot, record = false)
            }
            is UndoAction.SetEnabled -> setEnabled(a.on, record = false)
            is UndoAction.DacBack -> setDac(a.name, a.oldValueJson, record = false)
            is UndoAction.RestoreBackup -> restore(a.thenSlot, "Undoing: ${top.text}…", "Put back what was there before the write.")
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
                            val descriptor = t.reportDescriptor()?.let { java.util.Base64.getEncoder().encodeToString(it) }.orEmpty()
                            Engine.get(getApplication()).hwProbe(t, info, descriptor)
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

    /** The shown slot's EQ if known, else null. */
    fun shownEq(): EqDocument? = _ui.value.let { u ->
        val s = u.shownSlot ?: u.activeSlot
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
        if (u.working) return
        val target = slot ?: targetSlot(d.info, u.shownSlot, u.activeSlot) ?: return say("This device has no slot that can be written.")
        val name = slotName(d.info, target)
        viewModelScope.launch {
            _ui.update { it.copy(planning = "Fitting to the device…") }
            val planUi = io { engine ->
                val doc = source(engine).copy(warnings = emptyList())
                if (doc.bands.isEmpty()) throw Engine.EngineError("There is nothing to write: add a band first.")
                PlanUi(label, engine.hwPlan(Engine.json.encodeToString(EqDocument.serializer(), doc), d.raw), target, name)
            }
            _ui.update { it.copy(planning = null, plan = planUi ?: it.plan) }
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
        operate("Writing to $slotName…") { d, t ->
            val json = Engine.json.encodeToString(EqDocument.serializer(), doc.copy(warnings = emptyList()))
            val w: HwWriteDto = Engine.get(getApplication()).hwWrite(t, d.raw, json, slot)
            _ui.update {
                it.copy(
                    outcome = DeviceOutcome(
                        title = if (w.verified) "Written and verified" else "Written, but the read-back differs",
                        verified = w.verified, diffs = w.diffs, warnings = w.warnings,
                        detail = "$label is now in $slotName. The old contents were saved first (${w.backup.substringAfterLast('/')}); Restore backup puts them back.",
                    ),
                )
            }
            readInto(d, t, show = slot)
            pushUndo(d, "put back what $slotName held before the write", UndoAction.RestoreBackup(prevActive))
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

    /** Reads the device (which also makes the engine remember the active slot) and updates the screen. */
    private fun readInto(d: AttachedDevice, t: DeviceTransport, show: Int? = null, all: Boolean = false) {
        val engine = Engine.get(getApplication())
        val r = if (all) engine.hwReadAll(t, d.raw) else engine.hwRead(t, d.raw)
        if (all) {
            hideMissing(d.raw, r.missing)
            val gone = if (r.missing.isEmpty()) "" else " ${r.missing.size} listed slot(s) aren't on this unit and are hidden."
            say("Read ${r.read} slot(s).$gone")
        }
        val dac = try { engine.hwDac(t, d.raw) } catch (_: Exception) { JsonObject(emptyMap()) }
        val known = try { engine.hwKnown(d.raw) } catch (_: Exception) { null }
        val at = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        _ui.update {
            val keepShown = it.shownSlot?.takeIf { s -> (it.device?.info ?: d.info).slots.any { sl -> sl.id == s } }
            it.copy(
                read = r, readAt = at, activeSlot = r.slot, dac = dac, freqs = r.freqs.ifEmpty { it.freqs },
                known = known?.slots?.associateBy { k -> k.slot } ?: it.known,
                shownSlot = show ?: keepShown ?: r.slot ?: defaultTargetSlot(d.info, r.slot),
            )
        }
    }

    /** Runs [block] on the selected, supported device with a transport that is closed afterwards. */
    private fun operate(label: String, block: (AttachedDevice, DeviceTransport) -> Unit) {
        val d = _ui.value.device ?: return
        if (!d.permitted || !d.info.supported) return
        viewModelScope.launch {
            lock.withLock {
                _ui.update { it.copy(busy = label) }
                try {
                    withContext(Dispatchers.IO) {
                        withTransport(d) { t -> block(d, t) }
                    }
                } catch (e: Exception) {
                    say(e.message ?: "Something went wrong.")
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
            block(Engine.get(getApplication()))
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
