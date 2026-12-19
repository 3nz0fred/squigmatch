package app.squigmatch.android.ui

import app.squigmatch.android.device.AttachedDevice

/**
 * The USB/Bluetooth EQ device the Fit card may fit for. Only a supported device with a writable slot, whose
 * identity JSON is known (permission given), is offered; the engine lists it first as "<name> (connected)",
 * selects it, and puts the previous choice back when it goes.
 *
 * [key] is what decides whether anything has to be sent again: the device's key (a writable slot is implied).
 */
data class ConnectedOffer(val key: String, val raw: String)

fun connectedOffer(device: AttachedDevice?): ConnectedOffer? {
    val d = device ?: return null
    val info = d.info
    if (!d.permitted || d.raw.isEmpty() || !info.supported || info.slots.none { it.writable }) return null
    if (d.isBluetooth && d.connected == false) return null   // paired but switched off or out of range: not a device to fit for
    return ConnectedOffer(info.key, d.raw)
}

/** How often the Bluetooth connection state is looked at again while the app is on screen. */
const val BT_PRESENCE_POLL_MS = 5_000L

/** Handed to the engine when a hand-off was meant for the connected device but none is offered any more: never matches. */
const val NO_DEVICE = "\u0000none"

private const val CONNECTED_SUFFIX = " (connected)"

/** The Device list as shown: the engine's names, the connected one (always first) with "(connected)" after it. */
fun deviceOptions(devices: List<String>, connected: String?): List<String> =
    devices.mapIndexed { i, n -> if (i == 0 && connected != null && n == connected) n + CONNECTED_SUFFIX else n }

/** One device name as shown (see [deviceOptions]). */
fun deviceLabel(name: String, connected: String?): String = if (connected != null && name == connected) name + CONNECTED_SUFFIX else name

/** What is stored, saved or sent to the engine for a shown device: the plain name, never with "(connected)". */
fun deviceName(label: String): String = label.removeSuffix(CONNECTED_SUFFIX)

/** The Next steps button: "Send to device" while the connected device is the selected one, else "Send to DAC". */
fun sendLabel(connectedSelected: Boolean): String = if (connectedSelected) "Send to device" else "Send to DAC"

/** A hand-off aimed at one connected device still goes to that device (null: no particular one was asked for). */
fun sameDevice(expectedKey: String?, current: AttachedDevice?): Boolean =
    expectedKey == null || current?.info?.key == expectedKey
