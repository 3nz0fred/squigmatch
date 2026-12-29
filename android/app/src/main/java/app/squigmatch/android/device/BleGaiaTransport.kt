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
 * ATT MTU negotiation (512 bytes with a short timeout fallback), service discovery, a ~1 s settle (the firmware
 * drops commands sent right after discovery), then notifications on the response characteristic are switched on
 * before anything is sent. Transient link failures are retried, while authentication/encryption failures (status 5/15)
 * fail fast without retrying so the user gets the pairing prompt/message right away.
 *
 * [write] sends the payload to the command characteristic (preferring write-with-response when supported) and waits
 * for Android's confirmation (writes are serialised: the stack allows one operation at a time). Every notification of
 * the response characteristic is one entry of the input queue; [read] returns it as `[0] + value`, or null when none
 * arrives (and wakes up immediately if the GATT link disconnects).
 *
 * The Bluetooth permission (BLUETOOTH_CONNECT on Android 12+) is checked by the caller; a missing grant surfaces as an
 * [IOException] with the reason. Not unit-testable (it needs a radio); the logic worth testing is in BluetoothLogic.kt.
 */
@SuppressLint("MissingPermission")
class BleGaiaTransport(context: Context, address: String, private val commandUuid: String = "") : DeviceTransport {
    private val appContext = context.applicationContext
    private val inbox = ReportQueue()

    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var commandChar: BluetoothGattCharacteristic? = null
    @Volatile private var responseUuid: UUID = RESPONSE
    @Volatile private var open = false
    private val gattLock = Any()
    /** The one operation the stack is working on; the callbacks complete it with Android's status. */
    @Volatile private var pending: CompletableFuture<Int>? = null
    @Volatile private var connected: CompletableFuture<Int>? = null
    private val device: BluetoothDevice

    override val isOpen: Boolean get() = open && gatt != null

    private fun isCurrentGatt(g: BluetoothGatt): Boolean = synchronized(gattLock) { g === gatt }

    private class GattStatusException(val status: Int, message: String) : IOException(message)

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (!isCurrentGatt(g)) return
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> connected?.complete(status)
                BluetoothProfile.STATE_DISCONNECTED -> {
                    val disconnectStatus = if (status == BluetoothGatt.GATT_SUCCESS) -1 else status
                    connected?.complete(disconnectStatus)
                    open = false
                    pending?.complete(disconnectStatus)
                    inbox.offer(DISCONNECTED_SENTINEL)
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (!isCurrentGatt(g)) return
            pending?.complete(status)
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (!isCurrentGatt(g)) return
            pending?.complete(status)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            if (!isCurrentGatt(g)) return
            pending?.complete(status)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (!isCurrentGatt(g)) return
            pending?.complete(status)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            if (!isCurrentGatt(g)) return
            if (ch.uuid == responseUuid) inbox.offer(byteArrayOf(0) + value)
        }

        @Deprecated("Replaced by the overload with the value (API 33+); this one serves older Androids.")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            if (!isCurrentGatt(g)) return
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && ch.uuid == responseUuid) {
                inbox.offer(byteArrayOf(0) + (ch.value ?: return))
            }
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
                if (e is GattStatusException && isGattAuthFailure(e.status)) throw e
                if (attempt < CONNECT_TRIES - 1) Thread.sleep(RETRY_PAUSE_MS)
            }
        }
        throw last ?: IOException("Couldn't connect over Bluetooth LE.")
    }

    private fun connectOnce() {
        while (inbox.poll(0) != null) { /* clear any stale sentinels from a prior retry */ }
        val up = CompletableFuture<Int>()
        connected = up
        val g = synchronized(gattLock) {
            val started = device.connectGatt(appContext, false, callback, BluetoothDevice.TRANSPORT_LE)
                ?: throw IOException("Couldn't start a Bluetooth LE connection.")
            gatt = started
            started
        }
        val status = wait(up, CONNECT_TIMEOUT_MS, "connecting")
        if (status != BluetoothGatt.GATT_SUCCESS) {
            throw GattStatusException(status, gattStatusText(status) ?: "Couldn't connect over Bluetooth LE (status $status).")
        }
        open = true

        negotiateMtu(g)
        if (!open) throw IOException("The Bluetooth link closed.")

        val found = operation("finding the device's services") { g.discoverServices() }
        if (found != BluetoothGatt.GATT_SUCCESS) {
            throw GattStatusException(found, gattStatusText(found) ?: "Couldn't read the device's Bluetooth services (status $found).")
        }
        val matched = preferredFirst(KNOWN_BLE_SERVICES, commandUuid) { it.second.toString() }.firstNotNullOfOrNull { (svcId, cmdId, rspId) ->
            val svc = g.getService(svcId) ?: return@firstNotNullOfOrNull null
            val cmd = svc.getCharacteristic(cmdId) ?: return@firstNotNullOfOrNull null
            val rsp = svc.getCharacteristic(rspId) ?: return@firstNotNullOfOrNull null
            Triple(svc, cmd, rsp)
        } ?: throw IOException("No supported Bluetooth LE EQ service was found on this device.")
        val command = matched.second
        val response = matched.third
        responseUuid = response.uuid
        Thread.sleep(SETTLE_MS)
        if (!open) throw IOException("The Bluetooth link closed.")

        // Notifications on before any command, or the first reply is lost.
        if (!g.setCharacteristicNotification(response, true)) throw IOException("Couldn't turn on the device's replies.")
        val cccd = response.getDescriptor(CCCD) ?: throw IOException("The device's response characteristic can't notify.")
        val enable = if (response.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        val wrote = operation("turning on the device's replies") { writeDescriptor(g, cccd, enable) }
        if (wrote != BluetoothGatt.GATT_SUCCESS) {
            throw GattStatusException(wrote, gattStatusText(wrote) ?: "Couldn't turn on the device's replies (status $wrote).")
        }
        commandChar = command
    }

    /** Requests a larger ATT MTU so GAIA packets never truncate at 20 bytes, falling back quietly on timeout/refusal. */
    private fun negotiateMtu(g: BluetoothGatt) {
        val f = CompletableFuture<Int>()
        pending = f
        if (!g.requestMtu(REQUESTED_MTU)) {
            if (pending === f) pending = null
            return
        }
        try {
            f.get(MTU_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (_: Exception) {
            // Fall back to the default MTU rather than failing the connection on devices that ignore MTU requests.
        } finally {
            if (pending === f) pending = null
        }
    }

    // ------------------------------------------------------------------ the transport contract

    @Synchronized
    override fun write(reportId: Int, payload: ByteArray) {
        val g = gatt
        val ch = commandChar
        if (!open || g == null || ch == null) throw IOException("The Bluetooth link is closed.")
        val status = operation("sending a command") { writeCharacteristic(g, ch, payload) }
        if (status != BluetoothGatt.GATT_SUCCESS) {
            if (isGattAuthFailure(status)) open = false
            throw GattStatusException(status, gattStatusText(status) ?: "Sending to the device failed (status $status).")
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

    private fun writeCharacteristic(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray): Boolean {
        val writeType = when (bleWriteModeForProperties(ch.properties)) {
            BleWriteMode.DEFAULT -> BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            BleWriteMode.NO_RESPONSE -> BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(ch, value, writeType) == 0   // BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                ch.writeType = writeType
                ch.value = value
                g.writeCharacteristic(ch)
            }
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
        commandChar = null
        inbox.offer(DISCONNECTED_SENTINEL)
        val g = gatt ?: return
        pending?.complete(-1)
        try {
            val down = CompletableFuture<Int>()
            connected = down
            g.disconnect()
            try { down.get(CLOSE_WAIT_MS, TimeUnit.MILLISECONDS) } catch (_: Exception) { }
        } catch (_: Exception) {
        } finally {
            synchronized(gattLock) { gatt = null }
            runCatching { g.close() }
        }
    }

    companion object {
        val SERVICE: UUID = UUID.fromString("00001100-d102-11e1-9b23-00025b00a5a5")
        val COMMAND: UUID = UUID.fromString("00001101-d102-11e1-9b23-00025b00a5a5")
        val RESPONSE: UUID = UUID.fromString("00001102-d102-11e1-9b23-00025b00a5a5")
        val KNOWN_BLE_SERVICES: List<Triple<UUID, UUID, UUID>> = listOf(
            // Qualcomm GAIA (FiiO)
            Triple(SERVICE, COMMAND, RESPONSE),
            // FiiO custom Bluetrum/Jieli BLE GATT (K13/K13 R2R/SA1/EH11/EH13/Retro Box/Trustblu/LEVEL 1)
            Triple(
                UUID.fromString("00001100-04a5-1000-1000-40ed981a04a5"),
                UUID.fromString("00001101-04a5-1000-1000-40ed981a04a5"),
                UUID.fromString("00001102-04a5-1000-1000-40ed981a04a5"),
            ),
            // Moondrop Link BLE EQ (Mirage, Space Travel 2, Robin, Golden Ages, Moca, Pill, Dots, Pudding)
            Triple(
                UUID.fromString("9ECA0000-7F3A-4F32-9A38-A91B2C6E0100"),
                UUID.fromString("9ECA0001-7F3A-4F32-9A38-A91B2C6E0100"),
                UUID.fromString("9ECA0003-7F3A-4F32-9A38-A91B2C6E0100"),
            ),
            // Jieli BLE (Moondrop Jieli TWS)
            Triple(
                UUID.fromString("0000ae00-0000-1000-8000-00805F9B34FB"),
                UUID.fromString("0000ae01-0000-1000-8000-00805F9B34FB"),
                UUID.fromString("0000ae02-0000-1000-8000-00805F9B34FB"),
            ),
            // Airoha BLE (Moondrop The Garden)
            Triple(
                UUID.fromString("5052494D-2DAB-0341-6972-6F6861424C45"),
                UUID.fromString("43484152-2DAB-3141-6972-6F6861424C45"),
                UUID.fromString("43484152-2DAB-3241-6972-6F6861424C45"),
            ),
            // Tanchjim BES / Excelpoint BLE (Mino, Revo, Rita, Echo, Sova, Fola)
            Triple(
                UUID.fromString("65786365-6c70-6f69-6e74-2e636f820000"),
                UUID.fromString("65786365-6c70-6f69-6e74-2e636f820001"),
                UUID.fromString("65786365-6c70-6f69-6e74-2e636f820002"),
            ),
        )
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private val DISCONNECTED_SENTINEL = ByteArray(0)
        private const val CONNECT_TRIES = 4
        private const val RETRY_PAUSE_MS = 1000L
        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val OPERATION_TIMEOUT_MS = 8_000L
        private const val MTU_TIMEOUT_MS = 2_000L
        private const val REQUESTED_MTU = 512
        private const val SETTLE_MS = 1000L
        private const val CLOSE_WAIT_MS = 1500L

        /** True when the adapter exists (used by the screen to decide whether to offer Bluetooth at all). */
        fun available(context: Context): Boolean =
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter != null
    }
}
