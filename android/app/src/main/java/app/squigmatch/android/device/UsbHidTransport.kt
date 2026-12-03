package app.squigmatch.android.device

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager

/**
 * HID reports over Android USB host, for one device. Python (bridge.py's `_KotlinTransport`) calls [write], [read]
 * and [close] on it, so their names and signatures are the contract: `write(int, byte[])`, `read(int): byte[]?`.
 *
 * The device needs USB permission first. Open one per operation and [close] it afterwards.
 */
class UsbHidTransport(manager: UsbManager, device: UsbDevice) {
    private val connection: UsbDeviceConnection
    private val iface: UsbInterface
    private val epIn: UsbEndpoint?
    private val epOut: UsbEndpoint?

    init {
        val all = interfaces(device)
        val chosen = HidFraming.choose(all.map { it.second })
            ?: throw IllegalStateException("This device has no HID interface to talk to.")
        iface = all.first { it.second.id == chosen.id }.first
        epIn = endpoints(iface).firstOrNull { isInterrupt(it) && it.direction == UsbConstants.USB_DIR_IN }
        epOut = endpoints(iface).firstOrNull { isInterrupt(it) && it.direction == UsbConstants.USB_DIR_OUT }
        connection = manager.openDevice(device)
            ?: throw IllegalStateException("Couldn't open the device. Check that SquigMatch has USB permission for it.")
        if (!connection.claimInterface(iface, true)) {
            connection.close()
            throw IllegalStateException("Couldn't claim the device's HID interface. Is another app using it?")
        }
    }

    /** Sends the report `[reportId] + payload`, padded to the OUT endpoint's packet size. */
    fun write(reportId: Int, payload: ByteArray) {
        val out = epOut
        val sent = if (out != null) {
            val data = HidFraming.frame(reportId, payload, out.maxPacketSize)
            connection.bulkTransfer(out, data, data.size, WRITE_TIMEOUT_MS)
        } else {
            // No OUT endpoint: the control pipe's SET_REPORT carries the payload; the id is in wValue.
            connection.controlTransfer(
                HidFraming.SET_REPORT_REQUEST_TYPE, HidFraming.SET_REPORT_REQUEST,
                HidFraming.setReportValue(reportId), iface.id, payload, payload.size, WRITE_TIMEOUT_MS,
            )
        }
        if (sent < 0) throw java.io.IOException("Writing to the device failed.")
    }

    /** The next input report as `[reportId] + payload`, or null when none arrives within [timeoutMs]. */
    fun read(timeoutMs: Int): ByteArray? {
        val ep = epIn ?: return null
        val buffer = ByteArray(maxOf(ep.maxPacketSize, MIN_READ))
        // bulkTransfer treats 0 as "wait forever": a poll (drain) uses the shortest real timeout instead.
        val n = connection.bulkTransfer(ep, buffer, buffer.size, maxOf(timeoutMs, 1))
        return HidFraming.received(buffer, n)
    }

    fun close() {
        try {
            connection.releaseInterface(iface)
        } finally {
            connection.close()
        }
    }

    companion object {
        private const val WRITE_TIMEOUT_MS = 1000
        private const val MIN_READ = 64

        private fun isInterrupt(e: UsbEndpoint) = e.type == UsbConstants.USB_ENDPOINT_XFER_INT

        private fun interfaces(device: UsbDevice): List<Pair<UsbInterface, IfaceInfo>> =
            (0 until device.interfaceCount).map { device.getInterface(it) }.map { i ->
                val eps = endpoints(i)
                i to IfaceInfo(
                    id = i.id,
                    usbClass = i.interfaceClass,
                    hasInterruptIn = eps.any { isInterrupt(it) && it.direction == UsbConstants.USB_DIR_IN },
                    hasInterruptOut = eps.any { isInterrupt(it) && it.direction == UsbConstants.USB_DIR_OUT },
                )
            }

        private fun endpoints(i: UsbInterface): List<UsbEndpoint> = (0 until i.endpointCount).map { i.getEndpoint(it) }

        /** True when the device has a HID interface (the ones worth asking the engine about). */
        fun hasHid(device: UsbDevice): Boolean = HidFraming.choose(interfaces(device).map { it.second }) != null

        /** True when the device has a USB audio-class interface (a DAC, dongle or headset). Needs no permission. */
        fun hasAudioInterface(device: UsbDevice): Boolean = interfaces(device).any { it.second.usbClass == UsbConstants.USB_CLASS_AUDIO }

        /** Interfaces and endpoints as text, for the device report. Needs no permission. */
        fun describe(device: UsbDevice): String = buildString {
            append("Android USB: ").append(device.deviceName).append('\n')
            for (i in 0 until device.interfaceCount) {
                val itf = device.getInterface(i)
                append("Interface ${itf.id}: class ${itf.interfaceClass}, subclass ${itf.interfaceSubclass}")
                for (e in endpoints(itf)) {
                    val kind = if (isInterrupt(e)) "interrupt" else "type ${e.type}"
                    val dir = if (e.direction == UsbConstants.USB_DIR_IN) "IN" else "OUT"
                    append("\n  endpoint 0x%02X %s %s, max packet %d".format(e.address, kind, dir, e.maxPacketSize))
                }
                append('\n')
            }
        }.trim()
    }
}
