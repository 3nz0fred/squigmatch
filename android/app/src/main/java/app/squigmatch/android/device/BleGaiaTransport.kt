package app.squigmatch.android.device

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * GAIA v1 over BLE GATT (FiiO Retro Nano; docs/plans/fiio-bluetooth-peq.md section 10). Python calls [write], [read]
 * and [close] like on [UsbHidTransport]; the report id is always 0 and the payload is the GAIA command bytes.
 *
 * Connecting: the GATT link to the LE side of [address] (which must be bonded; a first write on an unpaired LE side
 * makes Android show its own pairing request and fails with an authentication status, see [gattStatusText]),
 * service discovery, a ~1 s settle (the firmware drops commands sent right after discovery), then notifications
 * on the response characteristic are switched on before anything is sent. Links often fail the first try, so the
 * connect is retried a few times.
 *
 * [write] sends the payload as one write-with-response to the command characteristic and waits for Android's
 * confirmation (writes are serialised: the stack allows one operation at a time). Every notification of the response
 * characteristic is one entry of the input queue; [read] returns it as `[0] + value`, or null when none arrives.
 *
 * The Bluetooth permission (BLUETOOTH_CONNECT on Android 12+) is checked by the caller; a missing grant surfaces as an
 * [IOException] with the reason. Not unit-testable (it needs a radio); the logic worth testing is in BluetoothLogic.kt.
 */
@SuppressLint("MissingPermission")
class BleGaiaTransport(context: Context, address: String) : DeviceTransport {
    private val appContext = context.applicationContext
    private val inbox = ReportQueue()

    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var commandChar: BluetoothGattCharacteristic? = null
    @Volatile private var open = false
    /** The one operation the stack is working on; the callbacks complete it with Android's status. */
    @Volatile private var pending: CompletableFuture<Int>? = null
    @Volatile private var connected: CompletableFuture<Int>? = null
    private val device: BluetoothDevice

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> connected?.complete(status)
                BluetoothProfile.STATE_DISCONNECTED -> {
                    connected?.complete(if (status == BluetoothGatt.GATT_SUCCESS) -1 else status)
                    if (open) {
                        open = false                      // dropped mid-operation: fail the waiting call now
                        pending?.complete(if (status == BluetoothGatt.GATT_SUCCESS) -1 else status)
                    }
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { pending?.complete(status) }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) { pending?.complete(status) }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { pending?.complete(status) }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            if (ch.uuid == RESPONSE) inbox.offer(byteArrayOf(0) + value)
        }

        @Deprecated("Replaced by the overload with the value (API 33+); this one serves older Androids.")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && ch.uuid == RESPONSE) inbox.offer(byteArrayOf(0) + (ch.value ?: return))
        }
    }

    init {
        val adapter = (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null || !adapter.isEnabled) throw IOException("Bluetooth is off. Turn it on and try again.")
        device = try {
            adapter.getRemoteDevice(address)
        } catch (_: IllegalArgumentException) {
            throw IOException("That isn't a Bluetooth address.")
        }
        try {
            connectWithRetries()
        } catch (e: Exception) {
            shutdown()
            throw if (e is IOException) e else IOException(e.message ?: "Couldn't connect over Bluetooth LE.", e)
        }
    }

    // ------------------------------------------------------------------ connecting

    private fun connectWithRetries() {
        var last: IOException? = null
        repeat(CONNECT_TRIES) { attempt ->
            try {
                connectOnce()
                return
            } catch (e: IOException) {
                last = e
                shutdown()
                if (attempt < CONNECT_TRIES - 1) Thread.sleep(RETRY_PAUSE_MS)
            }
        }
        throw last ?: IOException("Couldn't connect over Bluetooth LE.")
    }

    private fun connectOnce() {
        val up = CompletableFuture<Int>()
        connected = up
        gatt = device.connectGatt(appContext, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw IOException("Couldn't start a Bluetooth LE connection.")
        val status = wait(up, CONNECT_TIMEOUT_MS, "connecting")
        if (status != BluetoothGatt.GATT_SUCCESS) throw IOException(gattStatusText(status) ?: "Couldn't connect over Bluetooth LE (status $status).")
        open = true

        val g = gatt ?: throw IOException("The Bluetooth link closed.")
        val found = operation("finding the device's services") { g.discoverServices() }
        if (found != BluetoothGatt.GATT_SUCCESS) throw IOException("Couldn't read the device's Bluetooth services (status $found).")
        val service = g.getService(SERVICE) ?: throw IOException("This device has no GAIA service over Bluetooth LE.")
        val command = service.getCharacteristic(COMMAND) ?: throw IOException("The device's GAIA command characteristic is missing.")
        val response = service.getCharacteristic(RESPONSE) ?: throw IOException("The device's GAIA response characteristic is missing.")
        Thread.sleep(SETTLE_MS)

        // Notifications on before any command, or the first reply is lost.
        if (!g.setCharacteristicNotification(response, true)) throw IOException("Couldn't turn on the device's replies.")
        val cccd = response.getDescriptor(CCCD) ?: throw IOException("The device's response characteristic can't notify.")
        val enable = if (response.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        val wrote = operation("turning on the device's replies") { writeDescriptor(g, cccd, enable) }
        if (wrote != BluetoothGatt.GATT_SUCCESS) throw IOException(gattStatusText(wrote) ?: "Couldn't turn on the device's replies (status $wrote).")
        commandChar = command
    }

    // ------------------------------------------------------------------ the transport contract

    @Synchronized
    override fun write(reportId: Int, payload: ByteArray) {
        val g = gatt
        val ch = commandChar
        if (!open || g == null || ch == null) throw IOException("The Bluetooth link is closed.")
        val status = operation("sending a command") { writeCharacteristic(g, ch, payload) }
        if (status != BluetoothGatt.GATT_SUCCESS) throw IOException(gattStatusText(status) ?: "Sending to the device failed (status $status).")
    }

    override fun read(timeoutMs: Int): ByteArray? = inbox.poll(timeoutMs)

    override fun close() {
        shutdown()
    }

    // ------------------------------------------------------------------ plumbing

    /** Starts [start] with a fresh [pending] future and waits for the callback to complete it with a status. */
    private fun operation(what: String, start: () -> Boolean): Int {
        val f = CompletableFuture<Int>()
        pending = f
        if (!start()) {
            pending = null
            throw IOException("Android refused to start $what.")
        }
        try {
            return wait(f, OPERATION_TIMEOUT_MS, what)
        } finally {
            // A callback that arrives after a timeout must not complete the NEXT operation's future.
            if (pending === f) pending = null
        }
    }

    private fun wait(f: CompletableFuture<Int>, timeoutMs: Long, what: String): Int = try {
        f.get(timeoutMs, TimeUnit.MILLISECONDS)
    } catch (_: TimeoutException) {
        throw IOException("Timed out $what over Bluetooth LE.")
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        throw IOException("Interrupted while $what.")
    } catch (e: java.util.concurrent.ExecutionException) {
        throw IOException("Failed $what.", e)
    }

    private fun writeCharacteristic(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(ch, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == 0   // BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                ch.value = value
                g.writeCharacteristic(ch)
            }
        }

    private fun writeDescriptor(g: BluetoothGatt, d: BluetoothGattDescriptor, value: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(d, value) == 0
        } else {
            @Suppress("DEPRECATION")
            run {
                d.value = value
                g.writeDescriptor(d)
            }
        }

    /** Disconnects and releases the GATT client (waiting briefly for the disconnect so the next connect starts clean). */
    private fun shutdown() {
        open = false
        val g = gatt ?: return
        gatt = null
        commandChar = null
        pending?.complete(-1)
        try {
            val down = CompletableFuture<Int>()
            connected = down
            g.disconnect()
            try { down.get(CLOSE_WAIT_MS, TimeUnit.MILLISECONDS) } catch (_: Exception) { }
        } catch (_: Exception) {
        } finally {
            runCatching { g.close() }
        }
    }

    companion object {
        val SERVICE: UUID = UUID.fromString("00001100-d102-11e1-9b23-00025b00a5a5")
        val COMMAND: UUID = UUID.fromString("00001101-d102-11e1-9b23-00025b00a5a5")
        val RESPONSE: UUID = UUID.fromString("00001102-d102-11e1-9b23-00025b00a5a5")
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val CONNECT_TRIES = 4
        private const val RETRY_PAUSE_MS = 1000L
        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val OPERATION_TIMEOUT_MS = 8_000L
        private const val SETTLE_MS = 1000L
        private const val CLOSE_WAIT_MS = 1500L

        /** True when the adapter exists (used by the screen to decide whether to offer Bluetooth at all). */
        fun available(context: Context): Boolean =
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter != null
    }
}
