package app.squigmatch.android.device

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * GAIA v3 over classic Bluetooth serial (RFCOMM "SPP"; FiiO BTR17). Python calls [write], [read] and [close] like on
 * [UsbHidTransport]; the report id is always 0. [write] sends the payload as it is (the driver builds the whole
 * `FF 03 flags len ...` frame); a reader thread cuts the incoming stream into whole frames with [GaiaFrameSplitter],
 * and [read] returns each as `[0] + frame`.
 *
 * The device must be bonded already (it is listed from the bonded devices). Discovery is cancelled first (it slows a
 * connect down and makes it fail), each socket connect is bounded to [CONNECT_TIMEOUT_MS] (closing the socket on
 * timeout so a powered-off device never hangs), the secure socket is tried first and the insecure one if that fails,
 * and transient failures are retried within [TOTAL_CONNECT_TIMEOUT_MS]. A missing Bluetooth permission surfaces as an
 * [IOException] with the reason.
 */
@SuppressLint("MissingPermission")
class SppGaiaTransport(context: Context, address: String) : DeviceTransport {
    private val inbox = ReportQueue()
    private val socket: BluetoothSocket
    private val reader: Thread

    @Volatile private var open = true

    override val isOpen: Boolean get() = open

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
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TOTAL_CONNECT_TIMEOUT_MS)
        for (attempt in 0 until CONNECT_TRIES) {
            for (uuid in listOf(SPP, GAIA_SPP)) {
                for (secure in listOf(true, false)) {
                    val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime())
                    if (remainingMs <= 0L) break
                    val s = try {
                        if (secure) device.createRfcommSocketToServiceRecord(uuid) else device.createInsecureRfcommSocketToServiceRecord(uuid)
                    } catch (e: Exception) {
                        last = e
                        continue
                    }
                    try {
                        connectWithTimeout(s, minOf(CONNECT_TIMEOUT_MS, remainingMs))
                        opened = s
                        break
                    } catch (e: Exception) {
                        last = e
                        runCatching { s.close() }
                    }
                }
                if (opened != null) break
            }
            if (opened != null) break
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime())
            if (remainingMs <= 0L) break
            if (attempt < CONNECT_TRIES - 1) Thread.sleep(minOf(RETRY_PAUSE_MS, remainingMs))
        }
        socket = opened ?: throw IOException(
            "Couldn't open the device's Bluetooth serial port${last?.message?.let { " ($it)" } ?: ""}. Make sure it is on, " +
                "connected to this phone and not in use by another app.",
        )
        reader = thread(name = "bt-gaia-in", isDaemon = true) { readLoop() }
    }

    private fun connectWithTimeout(s: BluetoothSocket, timeoutMs: Long) {
        val error = AtomicReference<Exception?>()
        val done = CountDownLatch(1)
        val connector = thread(name = "bt-spp-connect", isDaemon = true) {
            try {
                s.connect()
            } catch (e: Exception) {
                error.set(e)
            } finally {
                done.countDown()
            }
        }
        val finished = try {
            done.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            runCatching { s.close() }
            throw IOException("Interrupted while connecting over Bluetooth.", e)
        }
        if (!finished) {
            runCatching { s.close() }
            runCatching { connector.join(CONNECT_CANCEL_WAIT_MS) }
            throw IOException("Timed out connecting over Bluetooth.")
        }
        error.get()?.let { throw it }
    }

    private fun readLoop() {
        val splitter = GaiaFrameSplitter()
        val legacySplitter = GaiaFrameSplitter(legacy = true)
        var legacy = false      // the older FiiO models answer in `FF 01` frames
        val buffer = ByteArray(512)
        try {
            val input = socket.inputStream
            while (open) {
                val n = input.read(buffer)
                if (n < 0) break
                if (!legacy && splitter.pending == 0 && n >= 2 && buffer[0] == GaiaFrameSplitter.SYNC &&
                    buffer[1] == GaiaFrameSplitter.VERSION_V1
                ) {
                    legacy = true
                }
                val frames = (if (legacy) legacySplitter else splitter).feed(buffer, n)
                if (frames.isNotEmpty()) {
                    for (frame in frames) inbox.offer(byteArrayOf(0) + frame)
                } else if (!legacy && splitter.pending == 0 && n >= 2) {
                    // Not GAIA at all (Qudelix-5K): its driver puts the pieces together itself
                    inbox.offer(byteArrayOf(0) + buffer.copyOf(n))
                }
            }
        } catch (_: IOException) {
            // closed, or the link dropped: wake any blocked read() below
        } finally {
            open = false
            inbox.offer(DISCONNECTED_SENTINEL)
        }
    }

    @Synchronized
    override fun write(reportId: Int, payload: ByteArray) {
        if (!open) throw IOException("The Bluetooth link is closed.")
        try {
            socket.outputStream.write(payload)
            socket.outputStream.flush()
        } catch (e: IOException) {
            open = false
            inbox.offer(DISCONNECTED_SENTINEL)
            throw IOException("Sending to the device failed: ${e.message ?: "the link dropped"}.", e)
        }
    }

    override fun read(timeoutMs: Int): ByteArray? {
        if (timeoutMs <= 0) {
            while (true) {
                val item = inbox.poll(0) ?: return null
                if (item.isNotEmpty()) return item
            }
        }
        val deadline = System.nanoTime() + timeoutMs.toLong() * 1_000_000L
        while (true) {
            val remainingMs = ((deadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L).toInt()
            val item = inbox.poll(if (open) remainingMs else 0)
            if (item == null) {
                if (!open) throw IOException("The Bluetooth link closed.")
                return null
            }
            if (item.isNotEmpty()) return item
            if (!open) {
                while (true) {
                    val trailing = inbox.poll(0) ?: throw IOException("The Bluetooth link closed.")
                    if (trailing.isNotEmpty()) return trailing
                }
            }
            if (remainingMs <= 0) return null
        }
    }

    override fun close() {
        open = false
        inbox.offer(DISCONNECTED_SENTINEL)
        runCatching { socket.close() }   // also ends the blocking read
        runCatching { reader.join(CLOSE_WAIT_MS) }
    }

    companion object {
        /** The standard Serial Port Profile UUID; the BTR17 has two "GAIA" records and the first answers. */
        val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        /** Qualcomm GAIA v3 dedicated RFCOMM UUID (tried alongside standard SPP). */
        val GAIA_SPP: UUID = UUID.fromString("00001107-d102-11e1-9b23-00025b00a5a5")
        private val DISCONNECTED_SENTINEL = ByteArray(0)
        private const val CONNECT_TRIES = 3
        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val TOTAL_CONNECT_TIMEOUT_MS = 15_000L
        private const val CONNECT_CANCEL_WAIT_MS = 300L
        private const val RETRY_PAUSE_MS = 800L
        private const val CLOSE_WAIT_MS = 500L
    }
}
