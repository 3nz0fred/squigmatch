package app.squigmatch.android.device

import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.squigmatch.android.DeviceInfoDto
import app.squigmatch.android.Engine
import app.squigmatch.android.EqDocument
import app.squigmatch.android.HwFitDto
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
import kotlinx.serialization.json.JsonPrimitive

/** One attached USB device with a HID interface, as the engine's registry sees it. */
data class AttachedDevice(
    val usb: UsbDevice,
    /** Android's name for it (stable while attached): the list key. */
    val name: String,
    val permitted: Boolean,
    /** `hw_identify`'s JSON, passed back to every other call. Empty until [permitted] (names need permission). */
    val raw: String,
    val info: DeviceInfoDto,
) {
    val title: String
        get() = info.product.ifBlank { "USB device %04X:%04X".format(usb.vendorId, usb.productId) }
}

/** A write waiting for the user's yes: what will be stored (after fitting) and what had to change. */
data class WriteConfirm(val label: String, val doc: EqDocument, val fit: HwFitDto, val slot: Int, val slotName: String)

/** What a finished write or restore tells the user. */
data class DeviceOutcome(
    val title: String,
    val verified: Boolean,
    val diffs: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val detail: String = "",
)

data class DeviceUi(
    val devices: List<AttachedDevice> = emptyList(),
    val selected: String? = null,
    val scanned: Boolean = false,
    val busy: String? = null,
    val read: HwReadDto? = null,
    val activeSlot: Int? = null,
    val targetSlot: Int? = null,
    val dac: JsonObject = JsonObject(emptyMap()),
    val confirm: WriteConfirm? = null,
    val outcome: DeviceOutcome? = null,
    val message: String? = null,
    /** Text for the screen to put on the clipboard (once), then [DeviceViewModel.clipboardDone]. */
    val clipboardOut: String? = null,
) {
    val device: AttachedDevice? get() = devices.firstOrNull { it.name == selected }
}

/** The slot a write should go to by default: the active one if it is writable, else the first writable. */
fun defaultTargetSlot(info: DeviceInfoDto, active: Int?): Int? =
    info.slots.firstOrNull { it.id == active && it.writable }?.id ?: info.slots.firstOrNull { it.writable }?.id

/**
 * The Device EQ screen's state. USB permission, attach and detach come in through a broadcast receiver; every
 * engine and USB call runs on [Dispatchers.IO], one at a time (a [Mutex]), because a device answers one
 * conversation at a time. A UsbHidTransport is opened per operation and closed after it.
 */
class DeviceViewModel(app: Application) : AndroidViewModel(app) {
    private val _ui = MutableStateFlow(DeviceUi())
    val ui: StateFlow<DeviceUi> = _ui.asStateFlow()

    private val usb = app.getSystemService(Context.USB_SERVICE) as UsbManager
    private val lock = Mutex()
    private var scanJob: Job? = null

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
    }

    override fun onCleared() {
        getApplication<Application>().unregisterReceiver(receiver)
    }

    // ------------------------------------------------------------------ devices

    /** Lists the attached USB devices that have a HID interface and asks the engine what each one is. */
    fun refresh() {
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            val found = withContext(Dispatchers.IO) {
                try {
                    val engine = Engine.get(getApplication())
                    usb.deviceList.values.filter { UsbHidTransport.hasHid(it) }.sortedBy { it.deviceName }
                        .map { describe(engine, it) }
                } catch (e: Exception) {
                    say(e.message ?: "Couldn't list the USB devices.")
                    emptyList()
                }
            }
            _ui.update { old ->
                val keep = old.selected?.takeIf { s -> found.any { it.name == s } }
                    ?: found.singleOrNull { it.permitted && it.info.supported }?.name
                val changed = keep != old.selected || old.device?.raw != found.firstOrNull { it.name == keep }?.raw
                old.copy(
                    devices = found, selected = keep, scanned = true,
                    read = if (changed) null else old.read,
                    activeSlot = if (changed) null else old.activeSlot,
                    targetSlot = if (changed) null else old.targetSlot,
                    dac = if (changed) JsonObject(emptyMap()) else old.dac,
                )
            }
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
        return AttachedDevice(d, d.deviceName, permitted, raw, info)
    }

    fun select(device: AttachedDevice) {
        if (_ui.value.selected == device.name) return
        _ui.update { it.copy(selected = device.name, read = null, activeSlot = null, targetSlot = null, dac = JsonObject(emptyMap())) }
    }

    /** Shows Android's "Allow SquigMatch to access this USB device?" dialog; the answer arrives as a broadcast. */
    fun requestPermission(device: AttachedDevice) {
        val app = getApplication<Application>()
        // The system fills in the granted/denied extras, so the PendingIntent must be mutable on API 31+.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pending = PendingIntent.getBroadcast(app, 0, Intent(ACTION_PERMISSION).setPackage(app.packageName), flags)
        usb.requestPermission(device.usb, pending)
    }

    fun setTarget(slot: Int) = _ui.update { it.copy(targetSlot = slot) }

    // ------------------------------------------------------------------ operations on the selected device

    /** Reads the active slot and its EQ (and the DAC settings, if the device has any). */
    fun read() = operate("Reading…") { d, t -> readInto(d, t) }

    /** Makes the target slot the active one, then reads it. */
    fun activate() {
        val slot = _ui.value.targetSlot ?: return
        operate("Switching…") { d, t ->
            Engine.get(getApplication()).hwSelect(t, d.raw, slot)
            readInto(d, t)
        }
    }

    fun setEnabled(on: Boolean) = operate(if (on) "Turning the EQ on…" else "Turning the EQ off…") { d, t ->
        Engine.get(getApplication()).hwEnable(t, d.raw, on)
        readInto(d, t)
    }

    fun restore() = operate("Restoring the backup…") { d, t ->
        val r: HwRestoreDto = Engine.get(getApplication()).hwRestore(t, d.raw)
        val name = d.info.slots.firstOrNull { it.id == r.slot }?.name ?: "slot ${r.slot}"
        _ui.update {
            it.copy(
                outcome = DeviceOutcome(
                    title = if (r.verified) "Backup restored" else "Restored, but the read-back differs",
                    verified = r.verified, diffs = r.diffs, detail = "The last backup was written back to $name.",
                ),
            )
        }
        readInto(d, t)
    }

    fun setDac(name: String, valueJson: String) = operate("Changing $name…") { d, t ->
        val dac = Engine.get(getApplication()).hwSetDac(t, d.raw, name, valueJson)
        _ui.update { it.copy(dac = dac) }
    }

    /** Puts the interface and packet report on the clipboard (the screen does the copying). */
    fun copyReport() {
        val d = _ui.value.device ?: return
        viewModelScope.launch {
            val text = io { it.hwReport(d.raw.ifEmpty { "{\"vid\":${d.usb.vendorId},\"pid\":${d.usb.productId}}" }, UsbHidTransport.describe(d.usb)) }
            if (text != null) _ui.update { it.copy(clipboardOut = text) }
        }
    }

    /** The EQ last read from the device as Equalizer APO text, for the clipboard. */
    fun copyEq() {
        val read = _ui.value.read ?: return say("Read the device first.")
        viewModelScope.launch {
            val json = Engine.json.encodeToString(EqDocument.serializer(), read.eq.copy(warnings = emptyList()))
            val text = io { it.eqExport(json, "apo") }?.text
            if (text != null) _ui.update { it.copy(clipboardOut = text) }
        }
    }

    fun clipboardDone() = _ui.update { it.copy(clipboardOut = null) }

    // ------------------------------------------------------------------ writing

    /** The editor's EQ: fit it to the device, then ask the user to confirm. */
    fun writeEditor(doc: EqDocument) = prepare("The EQ editor's EQ") { doc }

    /** The current fit of [kind] ("iem" or "headphone"). */
    fun writeFit(kind: String) = prepare("The current fit") { it.eqFromFit(kind) }

    /** EQ text from the clipboard (APO or AutoEQ). */
    fun writePasted(text: String) = prepare("The pasted EQ") { engine ->
        val doc = engine.eqFromText(text)
        if (doc.bands.isEmpty() && doc.preamp == 0.0) throw Engine.EngineError("The clipboard has no EQ in it.")
        doc
    }

    private fun prepare(label: String, source: (Engine) -> EqDocument) {
        val d = _ui.value.device ?: return
        val slot = _ui.value.targetSlot ?: return say("This device has no slot that can be written.")
        val slotName = d.info.slots.firstOrNull { it.id == slot }?.name ?: "slot $slot"
        viewModelScope.launch {
            _ui.update { it.copy(busy = "Checking the EQ against the device…") }
            val fit = io { engine ->
                val doc = source(engine).copy(warnings = emptyList())
                val fit = engine.hwFit(Engine.json.encodeToString(EqDocument.serializer(), doc), d.raw)
                WriteConfirm(label, doc, fit, slot, slotName)
            }
            _ui.update { it.copy(busy = null, confirm = fit ?: it.confirm) }
        }
    }

    fun cancelWrite() = _ui.update { it.copy(confirm = null) }

    /** The user said yes: back up the slot, write, read back and compare. */
    fun confirmWrite() {
        val c = _ui.value.confirm ?: return
        _ui.update { it.copy(confirm = null) }
        operate("Writing to ${c.slotName}…") { d, t ->
            val json = Engine.json.encodeToString(EqDocument.serializer(), c.doc)
            val w: HwWriteDto = Engine.get(getApplication()).hwWrite(t, d.raw, json, c.slot)
            _ui.update {
                it.copy(
                    outcome = DeviceOutcome(
                        title = if (w.verified) "Written and verified" else "Written, but the read-back differs",
                        verified = w.verified, diffs = w.diffs, warnings = w.warnings,
                        detail = "${c.label} is now in ${c.slotName}. The old contents were saved first (${w.backup.substringAfterLast('/')}); Restore backup puts them back.",
                    ),
                )
            }
            readInto(d, t)
        }
    }

    fun dismissOutcome() = _ui.update { it.copy(outcome = null) }

    fun say(text: String) = _ui.update { it.copy(message = text) }

    fun consumeMessage() = _ui.update { it.copy(message = null) }

    // ------------------------------------------------------------------ plumbing

    private fun readInto(d: AttachedDevice, t: UsbHidTransport) {
        val engine = Engine.get(getApplication())
        val r = engine.hwRead(t, d.raw)
        val dac = try { engine.hwDac(t, d.raw) } catch (_: Exception) { JsonObject(emptyMap()) }
        _ui.update {
            it.copy(
                read = r, activeSlot = r.slot, dac = dac,
                targetSlot = it.targetSlot ?: defaultTargetSlot(d.info, r.slot),
            )
        }
    }

    /** Runs [block] on the selected, supported device with a transport that is closed afterwards. */
    private fun operate(label: String, block: (AttachedDevice, UsbHidTransport) -> Unit) {
        val d = _ui.value.device ?: return
        if (!d.permitted || !d.info.supported) return
        viewModelScope.launch {
            lock.withLock {
                _ui.update { it.copy(busy = label) }
                try {
                    withContext(Dispatchers.IO) {
                        val t = UsbHidTransport(usb, d.usb)
                        try {
                            block(d, t)
                        } finally {
                            runCatching { t.close() }
                        }
                    }
                } catch (e: Exception) {
                    say(e.message ?: "Something went wrong.")
                } finally {
                    _ui.update { it.copy(busy = null) }
                }
            }
        }
    }

    private suspend fun <T> io(block: (Engine) -> T): T? = withContext(Dispatchers.IO) {
        try {
            block(Engine.get(getApplication()))
        } catch (e: Exception) {
            say(e.message ?: "Something went wrong.")
            null
        }
    }

    companion object {
        const val ACTION_PERMISSION = "app.squigmatch.android.USB_PERMISSION"
    }
}

/** A `hw_identify` JSON as a [DeviceInfoDto]. */
fun parseDeviceInfo(raw: String): DeviceInfoDto = Engine.json.decodeFromString(DeviceInfoDto.serializer(), raw)

/** A JSON value for `hw_set_dac` from text a user typed: numbers stay numbers, everything else is a string. */
fun dacValueJson(text: String): String {
    val t = text.trim()
    return if (t.toDoubleOrNull() != null) t else JsonPrimitive(t).toString()
}
