package app.squigmatch.android

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.HwEnableDto
import app.squigmatch.shared.HwReadDto
import app.squigmatch.shared.HwRestoreDto
import app.squigmatch.shared.HwSlotDto
import app.squigmatch.shared.HwWriteDto
import app.squigmatch.shared.device.HwProbeDto
import app.squigmatch.shared.OnlineResultDto
import app.squigmatch.shared.PresetDto

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

// The engine calls that only :app can make: they need a live Android USB transport, or return types that still live in :app.
// They are extensions of the shared [Engine], so callers read the same (import app.squigmatch.android.<name> from other packages).

private fun objectOf(text: String): JsonObject = Engine.json.parseToJsonElement(text).jsonObject
private fun parseState(text: String): EngineState = Engine.json.decodeFromString(text)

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
/**
 * Writes [backupPath] back (null: the newest backup taken before a write); [thenSlot] (if not null) is made active
 * afterwards (an undo of a write).
 */
fun Engine.hwRestore(transport: Any, infoJson: String, thenSlot: Int? = null, backupPath: String? = null): HwRestoreDto =
    Engine.json.decodeFromString(call("hw_restore", transport, infoJson, thenSlot, backupPath))
/** The DAC settings (name -> value) as a JSON object; empty when the device has none. */
fun Engine.hwDac(transport: Any, infoJson: String): JsonObject = objectOf(call("hw_dac", transport, infoJson))
fun Engine.hwSetDac(transport: Any, infoJson: String, name: String, valueJson: String): JsonObject =
    objectOf(call("hw_set_dac", transport, infoJson, name, valueJson))
/** Read-only probe of any HID device, supported or not: the text to send for support. Blocks up to ~15 s. */
fun Engine.hwProbe(transport: Any, infoJson: String, descriptorB64: String): HwProbeDto =
    Engine.json.decodeFromString(call("hw_probe", transport, infoJson, descriptorB64))
