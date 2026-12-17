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
    return ConnectedOffer(info.key, d.raw)
}

/** The Next steps button: "Send to device" while the connected device is the selected one, else "Send to DAC". */
fun sendLabel(connectedSelected: Boolean): String = if (connectedSelected) "Send to device" else "Send to DAC"

/** A hand-off aimed at one connected device still goes to that device (null: no particular one was asked for). */
fun sameDevice(expectedKey: String?, current: AttachedDevice?): Boolean =
    expectedKey == null || current?.info?.key == expectedKey
