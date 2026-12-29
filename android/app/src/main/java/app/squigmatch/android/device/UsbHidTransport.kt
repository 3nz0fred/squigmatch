package app.squigmatch.android.device

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import android.os.Build
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.concurrent.thread

/**
 * HID reports over Android USB host, for one device. Python (bridge.py's `_KotlinTransport`) calls [write], [read]
 * and [close] on it, so their names and signatures are the contract: `write(int, byte[])`, `read(int): byte[]?`.
 *
 * The device needs USB permission first. Open one per operation and [close] it afterwards.
 *
 * Input works like Windows' HID driver: a reader thread keeps one interrupt IN request queued at all times and
 * collects every report in a [ReportQueue]; [read] only takes from that queue. Reading on demand instead (one
 * bulkTransfer per read, 1 ms polls to drain) lost replies on FiiO dongles (KA15, SnowSky Melody): a device holds
 * one reply at a time, so replies to back-to-back requests were overwritten while nothing was listening, and a
 * transfer cancelled by a short timeout can swallow the reply in flight.
 */
class UsbHidTransport(manager: UsbManager, device: UsbDevice) : DeviceTransport {
    private val connection: UsbDeviceConnection
    private val iface: UsbInterface
    private val epIn: UsbEndpoint?
    private val epOut: UsbEndpoint?
    private val descriptorBytes: ByteArray?
    private val reports: List<HidReportInfo>
    private val numberedInputReports: Boolean
    private val readSize: Int
    private val inbox = ReportQueue()
    private val inRequest: UsbRequest?
    private val reader: Thread?

    @Volatile
    private var open = true

    override val isOpen: Boolean get() = open

    init {
        val all = interfaces(device)
        val chosen = HidFraming.choose(all.map { it.second })
            ?: throw IllegalStateException("This device has no HID interface to talk to.")
        iface = all.first {
            it.second.id == chosen.id && it.second.alternateSetting == chosen.alternateSetting
        }.first
        epIn = endpoints(iface).firstOrNull { isInterrupt(it) && it.direction == UsbConstants.USB_DIR_IN }
        epOut = endpoints(iface).firstOrNull { isInterrupt(it) && it.direction == UsbConstants.USB_DIR_OUT }
        connection = manager.openDevice(device)
            ?: throw IllegalStateException("Couldn't open the device. Check that SquigMatch has USB permission for it.")
        if (!connection.claimInterface(iface, true)) {
            connection.close()
            throw IllegalStateException("Couldn't claim the device's HID interface. Is another app using it?")
        }
        descriptorBytes = fetchReportDescriptor()
        reports = descriptorBytes?.let(HidFraming::parseReportDescriptor) ?: emptyList()
        numberedInputReports = HidFraming.hasNumberedInputReports(reports)
        val ep = epIn
        readSize = if (ep != null) HidFraming.inputBufferSize(reports, ep.maxPacketSize, MIN_READ) else MIN_READ
        inRequest = ep?.let { e -> UsbRequest().takeIf { it.initialize(connection, e) } }
        reader = inRequest?.let { req -> thread(name = "usb-hid-in", isDaemon = true) { readLoop(req) } }
    }

    /** Keeps [req] queued and moves each completed report into [inbox] until [close]. */
    private fun readLoop(req: UsbRequest) {
        try {
            while (open) {
                val buffer = ByteBuffer.allocate(readSize)
                val queued = try {
                    queue(req, buffer, readSize)
                } catch (_: Exception) {
                    false
                }
                if (!queued) break
                val done = try {
                    connection.requestWait()   // null once the connection is closed or failed
                } catch (_: Exception) {
                    null
                } ?: break
                if (!open) break
                if (done !== req) continue
                // API 26+ reports the length in position(); older ones don't, and HID reports have a fixed size.
                val n = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) buffer.position() else readSize
                HidFraming.received(buffer.array(), n, numberedInputReports)?.let(inbox::offer)
            }
        } finally {
            open = false
        }
    }

    private fun queue(req: UsbRequest, buffer: ByteBuffer, size: Int): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            req.queue(buffer)
        } else {
            @Suppress("DEPRECATION")
            req.queue(buffer, size)
        }

    /**
     * Sends the report `[reportId] + payload` (or `payload` directly for unnumbered Report ID 0), zero-padded to
     * the descriptor's output report length when known (falling back to the OUT endpoint's packet size).
     */
    override fun write(reportId: Int, payload: ByteArray) {
        if (!open) throw IOException("The USB device is closed.")
        val out = epOut
        val sent = if (out != null) {
            val wireSize = HidFraming.outputWireSize(reports, reportId, out.maxPacketSize)
            val data = HidFraming.frame(reportId, payload, wireSize)
            connection.bulkTransfer(out, data, data.size, WRITE_TIMEOUT_MS)
        } else {
            // No OUT endpoint: SET_REPORT carries the report id in wValue, and includes/omits the id byte in data
            // matching whether reportId != 0 (HID 1.11 section 7.2.2). Pad to 64/65 bytes when descriptor is missing.
            val fallbackSize = if (reportId != 0) 65 else 64
            val wireSize = HidFraming.outputWireSize(reports, reportId, fallbackSize)
            val data = HidFraming.frame(reportId, payload, wireSize)
            connection.controlTransfer(
                HidFraming.SET_REPORT_REQUEST_TYPE, HidFraming.SET_REPORT_REQUEST,
                HidFraming.setReportValue(reportId), iface.id, data, data.size, WRITE_TIMEOUT_MS,
            )
        }
        if (sent < 0) throw IOException("Writing to the device failed.")
    }

    /** The next input report as `[reportId] + payload`, or null when none arrives within [timeoutMs]. */
    override fun read(timeoutMs: Int): ByteArray? {
        if (reader != null) return inbox.poll(timeoutMs)
        // No reader (the request couldn't be set up): fall back to reading on demand.
        val ep = epIn ?: return null
        val buffer = ByteArray(readSize)
        // bulkTransfer treats 0 as "wait forever": a poll (drain) uses the shortest real timeout instead.
        val n = connection.bulkTransfer(ep, buffer, buffer.size, maxOf(timeoutMs, 1))
        return HidFraming.received(buffer, n, numberedInputReports)
    }

    /**
     * The HID report descriptor of the interface this transport opened (a control transfer on endpoint 0, so it
     * needs no other traffic and doesn't touch the reader thread), or null when the device refuses.
     */
    fun reportDescriptor(): ByteArray? = descriptorBytes?.copyOf() ?: fetchReportDescriptor()

    private fun fetchReportDescriptor(): ByteArray? {
        val buffer = ByteArray(HidFraming.DESCRIPTOR_MAX)
        val n = connection.controlTransfer(
            DESCRIPTOR_REQUEST_TYPE, DESCRIPTOR_REQUEST, DESCRIPTOR_VALUE, iface.id, buffer, buffer.size, WRITE_TIMEOUT_MS,
        )
        return if (n > 0) buffer.copyOf(n) else null
    }

    override fun close() {
        open = false
        try {
            inRequest?.cancel()   // requestWait() returns the cancelled request and the reader stops
            reader?.join(CLOSE_WAIT_MS)
        } catch (_: Exception) {
        }
        try {
            connection.releaseInterface(iface)
        } finally {
            connection.close()   // also ends a requestWait() the cancel didn't reach
            reader?.join(CLOSE_WAIT_MS)
            if (reader?.isAlive != true) inRequest?.close()
        }
    }

    companion object {
        private const val WRITE_TIMEOUT_MS = 1000
        private const val MIN_READ = 64
        private const val CLOSE_WAIT_MS = 500L
        // GET_DESCRIPTOR (device-to-host, standard, interface) for the HID report descriptor (type 0x22).
        private const val DESCRIPTOR_REQUEST_TYPE = 0x81
        private const val DESCRIPTOR_REQUEST = 0x06
        private const val DESCRIPTOR_VALUE = 0x2200

        private fun isInterrupt(e: UsbEndpoint) = e.type == UsbConstants.USB_ENDPOINT_XFER_INT

        private fun interfaces(device: UsbDevice): List<Pair<UsbInterface, IfaceInfo>> =
            (0 until device.interfaceCount).map { device.getInterface(it) }.map { i ->
                val eps = endpoints(i)
                i to IfaceInfo(
                    id = i.id,
                    usbClass = i.interfaceClass,
                    hasInterruptIn = eps.any { isInterrupt(it) && it.direction == UsbConstants.USB_DIR_IN },
                    hasInterruptOut = eps.any { isInterrupt(it) && it.direction == UsbConstants.USB_DIR_OUT },
                    alternateSetting = i.alternateSetting,
                )
            }

        private fun endpoints(i: UsbInterface): List<UsbEndpoint> = (0 until i.endpointCount).map { i.getEndpoint(it) }

        /**
         * Builds a unique [PendingIntent] per [device] (`requestCode = device.deviceId`) so rapid USB permission
         * prompts for multiple devices do not overwrite each other.
         */
        fun permissionPendingIntent(context: Context, device: UsbDevice, action: String): PendingIntent {
            val app = context.applicationContext
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val intent = Intent(action).setPackage(app.packageName)
            return PendingIntent.getBroadcast(app, device.deviceId, intent, flags)
        }

        /** Requests USB host permission for [device] with a per-device [PendingIntent]. */
        fun requestPermission(context: Context, manager: UsbManager, device: UsbDevice, action: String) {
            manager.requestPermission(device, permissionPendingIntent(context, device, action))
        }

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
                if (itf.alternateSetting != 0) append(", alt ${itf.alternateSetting}")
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
