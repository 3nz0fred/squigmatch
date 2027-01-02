package app.squigmatch.shared.device

import app.squigmatch.shared.DeviceInfoDto
import app.squigmatch.shared.DeviceSlotDto
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.HwEnableDto
import app.squigmatch.shared.HwReadDto
import app.squigmatch.shared.HwRestoreDto
import app.squigmatch.shared.HwSlotDto
import app.squigmatch.shared.HwWriteDto
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** One USB HID or bonded Bluetooth device returned by `hw_desk_list` / `hw_desk_presence`. */
@Serializable
data class DeskDeviceDto(
    val name: String = "",
    val path: String = "",
    val vid: Int = 0,
    val pid: Int = 0,
    val product: String = "",
    val manufacturer: String = "",
    val serial: String = "",
    val audio: Boolean = true,
    val bluetooth: Boolean = false,
    val connected: Boolean? = null,
    val raw: String = "",
    val info: DeviceInfoDto = DeviceInfoDto(),
)

/** One response from `hw_desk_read_slot` (active-slot state + the requested slot's EQ). */
@Serializable
data class HwReadSlotDto(
    val slot: Int? = null,
    val eq: EqDocument = EqDocument(),
    val pregain: Double = 0.0,
    val freqs: List<Double> = emptyList(),
    @SerialName("curve_db") val curveDb: List<Double> = emptyList(),
    val dac: JsonObject = JsonObject(emptyMap()),
    val slots: List<DeviceSlotDto> = emptyList(),
    @SerialName("disabled_slot") val disabledSlot: Int? = null,
    @SerialName("slot_id") val slotId: Int = 0,
    @SerialName("slot_eq") val slotEq: EqDocument? = null,
    val read: Int = 0,
    val missing: List<Int> = emptyList(),
)

/** UI representation of one discovered device across platforms (desktop sidecar or Android USB/BT). */
data class SharedDeviceEntry(
    val name: String,
    val path: String,
    val vid: Int,
    val pid: Int,
    val product: String,
    val manufacturer: String,
    val serial: String,
    val audio: Boolean,
    val bluetooth: Boolean,
    val connected: Boolean?,
    val permitted: Boolean,
    val raw: String,
    val info: DeviceInfoDto,
) {
    val title: String
        get() = info.product.ifBlank { product }.ifBlank {
            if (!bluetooth) "USB device %04X:%04X".format(vid, pid) else "Bluetooth device"
        }

    val idText: String
        get() = if (bluetooth) {
            val addr = info.address.takeIf { it.isNotBlank() }
            if (addr != null) "Bluetooth $addr" else "Bluetooth"
        } else {
            "%04X:%04X".format(vid, pid)
        }

    val sig: DeviceSig get() = DeviceSig(name, permitted, raw, audio, connected)
}

fun DeskDeviceDto.toSharedEntry(): SharedDeviceEntry = SharedDeviceEntry(
    name = name.ifBlank { path },
    path = path,
    vid = vid,
    pid = pid,
    product = product,
    manufacturer = manufacturer,
    serial = serial,
    audio = audio,
    bluetooth = bluetooth,
    connected = connected,
    permitted = true,
    raw = raw,
    info = info,
)

/**
 * Platform transport boundary for [SharedDeviceViewModel]. Desktop uses [SidecarDeviceClient] (Python transports in
 * the sidecar process); Android can plug in its Kotlin USB HID / BLE / SPP GAIA transports later with zero UI change.
 */
interface DeviceTransportClient {
    fun list(readDescriptors: Boolean = true): List<SharedDeviceEntry>
    fun presence(): List<SharedDeviceEntry>
    fun read(device: SharedDeviceEntry): HwReadDto
    fun readAll(device: SharedDeviceEntry): HwReadDto
    fun readSlot(device: SharedDeviceEntry, slotId: Int): HwReadSlotDto
    fun write(device: SharedDeviceEntry, eqJson: String, slot: Int, label: String = ""): HwWriteDto
    fun writeNamed(device: SharedDeviceEntry, eqJson: String, slot: Int, label: String, name: String, kind: String): HwWriteDto =
        error("Slot naming is not available on this transport.")
    fun select(device: SharedDeviceEntry, slot: Int): HwSlotDto
    fun enable(device: SharedDeviceEntry, on: Boolean): HwEnableDto
    /** Writes [backupPath] back; null writes the newest backup taken before a write. */
    fun restore(device: SharedDeviceEntry, thenSlot: Int? = null, backupPath: String? = null): HwRestoreDto
    fun dac(device: SharedDeviceEntry): JsonObject
    fun setDac(device: SharedDeviceEntry, name: String, valueJson: String): JsonObject
    fun probe(device: SharedDeviceEntry): HwProbeDto
    fun report(device: SharedDeviceEntry, extra: String = ""): String
}

/** Desktop implementation backed by the Python sidecar's `hw_desk_*` calls. */
class SidecarDeviceClient(private val engine: Engine) : DeviceTransportClient {
    override fun list(readDescriptors: Boolean): List<SharedDeviceEntry> =
        engine.hwDeskList(readDescriptors).map { it.toSharedEntry() }

    override fun presence(): List<SharedDeviceEntry> =
        engine.hwDeskPresence().map { it.toSharedEntry() }

    override fun read(device: SharedDeviceEntry): HwReadDto =
        engine.hwDeskRead(device.path, device.raw)

    override fun readAll(device: SharedDeviceEntry): HwReadDto =
        engine.hwDeskReadAll(device.path, device.raw)

    override fun readSlot(device: SharedDeviceEntry, slotId: Int): HwReadSlotDto =
        engine.hwDeskReadSlot(device.path, device.raw, slotId)

    override fun write(device: SharedDeviceEntry, eqJson: String, slot: Int, label: String): HwWriteDto =
        engine.hwDeskWrite(device.path, device.raw, eqJson, slot, label)

    override fun writeNamed(device: SharedDeviceEntry, eqJson: String, slot: Int, label: String, name: String, kind: String) =
        engine.hwDeskWriteNamed(device.path, device.raw, eqJson, slot, label, name, kind)

    override fun select(device: SharedDeviceEntry, slot: Int): HwSlotDto =
        engine.hwDeskSelect(device.path, device.raw, slot)

    override fun enable(device: SharedDeviceEntry, on: Boolean): HwEnableDto =
        engine.hwDeskEnable(device.path, device.raw, on)

    override fun restore(device: SharedDeviceEntry, thenSlot: Int?, backupPath: String?): HwRestoreDto =
        engine.hwDeskRestore(device.path, device.raw, thenSlot, backupPath)

    override fun dac(device: SharedDeviceEntry): JsonObject =
        engine.hwDeskDac(device.path, device.raw)

    override fun setDac(device: SharedDeviceEntry, name: String, valueJson: String): JsonObject =
        engine.hwDeskSetDac(device.path, device.raw, name, valueJson)

    override fun probe(device: SharedDeviceEntry): HwProbeDto =
        engine.hwDeskProbe(device.path, device.raw)

    override fun report(device: SharedDeviceEntry, extra: String): String =
        engine.hwReport(device.raw, extra)
}
