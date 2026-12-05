package app.squigmatch.android.device

import app.squigmatch.android.DeviceInfoDto

// Pure Kotlin (no Android imports): the Bluetooth device rules and the GAIA frame splitter, unit tested on the JVM.

/** The transport a Bluetooth device speaks, from `hw_identify_bt`'s "bt" field. */
enum class BtKind { BLE, SPP }

/** "ble" is GAIA v1 over BLE GATT (FiiO Retro Nano), "spp" is GAIA v3 over classic RFCOMM (BTR17); anything else has no channel. */
fun btKindOf(bt: String): BtKind? = when (bt.lowercase()) {
    "ble" -> BtKind.BLE
    "spp" -> BtKind.SPP
    else -> null
}

/** What Kotlin must know to open a Bluetooth device: the address, the transport and whether silence must play. */
data class BtTarget(val address: String, val kind: BtKind, val needsAudio: Boolean)

/** The target for a supported Bluetooth device, null when it isn't one or has no usable channel. */
fun btTargetOf(info: DeviceInfoDto, address: String?): BtTarget? {
    if (address.isNullOrEmpty() || !info.supported) return null
    val kind = btKindOf(info.bt) ?: return null
    return BtTarget(address, kind, info.needsAudio)
}

/** "Bluetooth 40:ED:98:1D:47:BF" for the line under a Bluetooth device's name. */
fun bluetoothIdText(address: String): String = "Bluetooth $address"

/** The device list key of a Bluetooth device: unique across USB device names, which never start with "bt:". */
fun btListName(address: String): String = "bt:" + address.lowercase()

/** True when the permission step is still to do: Bluetooth was asked for, Android needs a runtime grant and it isn't granted. */
fun needsBluetoothPermission(sdkInt: Int, granted: Boolean): Boolean = sdkInt >= 31 && !granted

/** Whether bonded devices are listed: the user opened Bluetooth devices and (when Android asks) the permission is held. */
fun bluetoothActive(optedIn: Boolean, sdkInt: Int, granted: Boolean): Boolean = optedIn && !needsBluetoothPermission(sdkInt, granted)

/** A plain-words reason for a GATT failure status (Android's numbers), or null when the number isn't a known one. */
fun gattStatusText(status: Int): String? = when (status) {
    5, 15 -> "The Retro Nano needs Bluetooth LE pairing as well as its audio pairing. Put it in pairing mode, accept " +
        "Android's pairing request, then try again."
    8, 19, 22 -> "The device dropped the Bluetooth link. Try again."
    133 -> "Couldn't reach the device over Bluetooth LE. Make sure it is on and near, then try again."
    else -> null
}

/**
 * Splits a GAIA serial stream (classic RFCOMM) into whole frames. A frame is `FF ver flags len` + vendor(2) +
 * command(2) + payload(len) (+ 1 checksum byte when `flags & 1`), so its total size is 8 + len (+ 1). Bytes before a
 * sync byte (0xFF) are dropped; a partial frame waits for the rest. Feed it whatever chunks the socket delivers.
 */
class GaiaFrameSplitter {
    private var buffer = ByteArray(0)

    /** Adds `chunk[0, length)` and returns every frame now complete, oldest first. */
    fun feed(chunk: ByteArray, length: Int = chunk.size): List<ByteArray> {
        buffer += chunk.copyOf(length)
        val frames = ArrayList<ByteArray>()
        while (true) {
            val sync = buffer.indexOfFirst { it == SYNC }
            if (sync < 0) { buffer = ByteArray(0); break }
            if (sync > 0) buffer = buffer.copyOfRange(sync, buffer.size)
            if (buffer.size < HEADER) break
            val total = frameSize(buffer[2].toInt() and 0xFF, buffer[3].toInt() and 0xFF)
            if (buffer.size < total) break
            frames += buffer.copyOfRange(0, total)
            buffer = buffer.copyOfRange(total, buffer.size)
        }
        return frames
    }

    /** Bytes held back waiting for the rest of a frame. */
    val pending: Int get() = buffer.size

    companion object {
        const val SYNC: Byte = 0xFF.toByte()
        private const val HEADER = 4
        private const val FIXED = 8

        /** The whole frame's size from the header's flags and length bytes. */
        fun frameSize(flags: Int, len: Int): Int = FIXED + len + (flags and 1)
    }
}
