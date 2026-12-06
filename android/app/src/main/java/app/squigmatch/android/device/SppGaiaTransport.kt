package app.squigmatch.android.device

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import java.io.IOException
import java.util.UUID
import kotlin.concurrent.thread

/**
 * GAIA v3 over classic Bluetooth serial (RFCOMM "SPP"; FiiO BTR17). Python calls [write], [read] and [close] like on
 * [UsbHidTransport]; the report id is always 0. [write] sends the payload as it is (the driver builds the whole
 * `FF 03 flags len ...` frame); a reader thread cuts the incoming stream into whole frames with [GaiaFrameSplitter],
 * and [read] returns each as `[0] + frame`.
 *
 * The device must be bonded already (it is listed from the bonded devices). Discovery is cancelled first (it slows a
 * connect down and makes it fail), the secure socket is tried first and the insecure one if that fails, and the whole
 * connect is retried once or twice. A missing Bluetooth permission surfaces as an [IOException] with the reason.
 */
@SuppressLint("MissingPermission")
class SppGaiaTransport(context: Context, address: String) : DeviceTransport {
    private val inbox = ReportQueue()
    private val socket: BluetoothSocket
    private val reader: Thread

    @Volatile private var open = true

    init {
        val adapter: BluetoothAdapter = (context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            ?: throw IOException("This phone has no Bluetooth.")
        if (!adapter.isEnabled) throw IOException("Bluetooth is off. Turn it on and try again.")
        val device = try {
            adapter.getRemoteDevice(address)
        } catch (_: IllegalArgumentException) {
            throw IOException("That isn't a Bluetooth address.")
        }
        try { adapter.cancelDiscovery() } catch (_: SecurityException) { }
        var opened: BluetoothSocket? = null
        var last: Exception? = null
        for (attempt in 0 until CONNECT_TRIES) {
            for (secure in listOf(true, false)) {
                val s = try {
                    if (secure) device.createRfcommSocketToServiceRecord(SPP) else device.createInsecureRfcommSocketToServiceRecord(SPP)
                } catch (e: Exception) {
                    last = e
                    continue
                }
                try {
                    s.connect()
                    opened = s
                    break
                } catch (e: Exception) {
                    last = e
                    runCatching { s.close() }
                }
            }
            if (opened != null) break
            if (attempt < CONNECT_TRIES - 1) Thread.sleep(RETRY_PAUSE_MS)
        }
        socket = opened ?: throw IOException(
            "Couldn't open the device's Bluetooth serial port${last?.message?.let { " ($it)" } ?: ""}. Make sure it is on, " +
                "connected to this phone and not in use by another app.",
        )
        reader = thread(name = "bt-gaia-in", isDaemon = true) { readLoop() }
    }

    private fun readLoop() {
        val splitter = GaiaFrameSplitter()
        val buffer = ByteArray(512)
        try {
            val input = socket.inputStream
            while (open) {
                val n = input.read(buffer)
                if (n < 0) break
                for (frame in splitter.feed(buffer, n)) inbox.offer(byteArrayOf(0) + frame)
            }
        } catch (_: IOException) {
            // closed, or the link dropped: reads then just time out
        } finally {
            open = false
        }
    }

    @Synchronized
    override fun write(reportId: Int, payload: ByteArray) {
        if (!open) throw IOException("The Bluetooth link is closed.")
        try {
            socket.outputStream.write(payload)
            socket.outputStream.flush()
        } catch (e: IOException) {
            throw IOException("Sending to the device failed: ${e.message ?: "the link dropped"}.", e)
        }
    }

    override fun read(timeoutMs: Int): ByteArray? = inbox.poll(timeoutMs)

    override fun close() {
        open = false
        runCatching { socket.close() }   // also ends the blocking read
        runCatching { reader.join(CLOSE_WAIT_MS) }
    }

    companion object {
        /** The standard Serial Port Profile UUID; the BTR17 has two "GAIA" records and the first answers. */
        val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val CONNECT_TRIES = 3
        private const val RETRY_PAUSE_MS = 800L
        private const val CLOSE_WAIT_MS = 500L
    }
}
