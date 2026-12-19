package app.squigmatch.android.device

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Parcelable
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Outcome of an Android USB host permission prompt broadcast. */
data class UsbPermissionResult(
    val device: UsbDevice?,
    val granted: Boolean,
    val denialMessage: String?,
)

/** Callbacks surfaced by [DeviceTransport.registerSystemReceiver] for USB & Bluetooth state changes. */
interface TransportEventCallback {
    fun onDevicesChanged()
    fun onMessage(message: String)
}

/**
 * What the engine's `_KotlinTransport` (bridge.py) calls on a device connection: USB HID ([UsbHidTransport]) and the
 * Bluetooth GAIA links ([BleGaiaTransport], [SppGaiaTransport]) all implement it, so the engine can't tell them apart.
 * Names and signatures are the contract with Python: `write(int, byte[])`, `read(int): byte[]?`, `close()`.
 */
interface DeviceTransport {
    /** Sends one report/command: [payload] with report id [reportId] (always 0 on Bluetooth). */
    fun write(reportId: Int, payload: ByteArray)

    /** The next input as `[reportId] + payload`, or null when none arrives within [timeoutMs]. */
    fun read(timeoutMs: Int): ByteArray?

    fun close()

    /** Whether the underlying link is currently open and usable. */
    val isOpen: Boolean get() = true

    companion object {
        private val pool = TransportPool(DEFAULT_BT_POOL_IDLE_MS)
        private val teardownExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "bt-pool-teardown").apply { isDaemon = true }
        }
        private val _usbPermissionDenials = MutableStateFlow<String?>(null)

        /** Most recent USB permission denial message not yet consumed by the UI. */
        val usbPermissionDenials: StateFlow<String?> = _usbPermissionDenials.asStateFlow()

        fun consumeUsbPermissionDenial() {
            _usbPermissionDenials.value = null
        }

        /**
         * Acquires a pooled Bluetooth transport for [target], reusing an open link within the 90 s idle TTL.
         * When [target.needsAudio] is true (e.g. Retro Nano), [SilencePlayer] is started before connect, awaited past
         * the A2DP lead-in on first connect, and kept alive in the pool alongside the transport until idle expiry,
         * error, disconnect, or [closeAllPooled].
         */
        fun acquireBluetooth(context: Context, target: BtTarget): DeviceTransport {
            val app = context.applicationContext
            val key = btPoolKey(target.kind, target.address)
            return pool.acquire(key) {
                val silence = if (target.needsAudio) SilencePlayer(app, target.address) else null
                try {
                    silence?.start()
                    val link = when (target.kind) {
                        BtKind.BLE -> BleGaiaTransport(app, target.address)
                        BtKind.SPP -> SppGaiaTransport(app, target.address)
                    }
                    silence?.awaitLeadIn()
                    if (silence != null) AudioBackedTransport(link, silence) else link
                } catch (t: Throwable) {
                    runCatching { silence?.close() }
                    throw t
                }
            }
        }

        /** Discards and closes any pooled BLE/SPP transports (and pooled [SilencePlayer]) for [address]. */
        fun discardBluetooth(address: String) {
            for (key in btPoolKeysForAddress(address)) {
                pool.discard(key)
            }
        }

        /** Non-blocking discard on a background teardown thread (safe from Main thread / BroadcastReceiver). */
        fun discardBluetoothAsync(address: String) {
            teardownExecutor.execute { runCatching { discardBluetooth(address) } }
        }

        /** Closes all currently pooled Bluetooth transports without permanently disabling future connections. */
        fun evictAllBluetooth() = pool.evictAll()

        /** Non-blocking eviction on a background teardown thread (safe from Main thread / BroadcastReceiver / onCleared). */
        fun evictAllBluetoothAsync() {
            teardownExecutor.execute { runCatching { pool.evictAll() } }
        }

        /** Alias for [evictAllBluetoothAsync] to call safely from lifecycle cleanup (`onCleared`) without blocking Main. */
        fun closeAllPooled() = evictAllBluetoothAsync()

        /** Requests USB permission using a unique [PendingIntent] per [device] (`requestCode = device.deviceId`). */
        fun requestUsbPermission(context: Context, manager: UsbManager, device: UsbDevice, action: String) =
            UsbHidTransport.requestPermission(context, manager, device, action)

        /**
         * Inspects a USB permission broadcast [intent] and returns a [UsbPermissionResult] (including a user-facing
         * [UsbPermissionResult.denialMessage] when denied), or null if [intent] carries no permission result.
         */
        fun parseUsbPermissionResult(intent: Intent): UsbPermissionResult? {
            if (!intent.hasExtra(UsbManager.EXTRA_PERMISSION_GRANTED)) return null
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            val device = intent.parcelableExtraCompat(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            val message = if (granted) null else usbPermissionDeniedMessage(device)
            return UsbPermissionResult(device, granted, message)
        }

        /**
         * Registers a receiver for USB attach/detach, USB permission results (surfacing denials clearly), and
         * Bluetooth adapter state, bond state, and ACL connect/disconnect broadcasts. Pooled Bluetooth links are
         * automatically discarded when Bluetooth turns off, a device unbonds, or its ACL link drops.
         */
        fun registerSystemReceiver(
            context: Context,
            permissionAction: String,
            callback: TransportEventCallback,
        ): BroadcastReceiver {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    handleSystemBroadcast(intent, permissionAction, callback)
                }
            }
            val filter = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
                addAction(permissionAction)
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            }
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            return receiver
        }

        fun registerSystemReceiver(
            context: Context,
            permissionAction: String,
            onDevicesChanged: () -> Unit,
            onMessage: (String) -> Unit,
        ): BroadcastReceiver = registerSystemReceiver(
            context,
            permissionAction,
            object : TransportEventCallback {
                override fun onDevicesChanged() = onDevicesChanged()
                override fun onMessage(message: String) = onMessage(message)
            },
        )

        @SuppressLint("MissingPermission")
        private fun handleSystemBroadcast(intent: Intent, permissionAction: String, callback: TransportEventCallback) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED,
                UsbManager.ACTION_USB_DEVICE_DETACHED -> callback.onDevicesChanged()

                permissionAction -> {
                    val result = parseUsbPermissionResult(intent)
                    if (result != null && !result.granted && result.denialMessage != null) {
                        _usbPermissionDenials.value = result.denialMessage
                        callback.onMessage(result.denialMessage)
                    }
                    callback.onDevicesChanged()
                }

                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    if (state == BluetoothAdapter.STATE_TURNING_OFF || state == BluetoothAdapter.STATE_OFF) {
                        evictAllBluetoothAsync()
                    }
                    if (state == BluetoothAdapter.STATE_ON || state == BluetoothAdapter.STATE_OFF) {
                        callback.onDevicesChanged()
                    }
                }

                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val bond = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
                    if (bond == BluetoothDevice.BOND_NONE) {
                        intent.parcelableExtraCompat(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                            ?.safeAddress()?.let(::discardBluetoothAsync)
                    }
                    if (bond == BluetoothDevice.BOND_BONDED || bond == BluetoothDevice.BOND_NONE) {
                        callback.onDevicesChanged()
                    }
                }

                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val address = intent.parcelableExtraCompat(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)?.safeAddress()
                    address?.let(::discardBluetoothAsync)
                    address?.let { BtPresence.aclChanged(it, false) }
                    callback.onDevicesChanged()
                }

                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    intent.parcelableExtraCompat(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        ?.safeAddress()?.let { BtPresence.aclChanged(it, true) }
                    callback.onDevicesChanged()
                }
            }
        }

        private fun usbPermissionDeniedMessage(device: UsbDevice?): String {
            val label = device?.let { d ->
                val product = try { d.productName?.takeIf { it.isNotBlank() } } catch (_: SecurityException) { null }
                product ?: "USB device %04X:%04X".format(d.vendorId, d.productId)
            } ?: "the USB device"
            return "USB permission was denied for $label. Tap Allow access and accept the prompt to read or write its EQ."
        }

        @SuppressLint("MissingPermission")
        private fun BluetoothDevice.safeAddress(): String? = try {
            address?.takeIf { it.isNotBlank() }
        } catch (_: SecurityException) {
            null
        }

        private fun <T : Parcelable> Intent.parcelableExtraCompat(name: String, clazz: Class<T>): T? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                getParcelableExtra(name, clazz)
            } else {
                @Suppress("DEPRECATION")
                clazz.cast(getParcelableExtra(name))
            }
    }

    /** Wraps a Bluetooth transport with its pooled [SilencePlayer] so audio stays alive across pooled reuse. */
    private class AudioBackedTransport(
        private val delegate: DeviceTransport,
        private val silence: SilencePlayer,
    ) : DeviceTransport {
        override val isOpen: Boolean get() = delegate.isOpen
        override fun write(reportId: Int, payload: ByteArray) = delegate.write(reportId, payload)
        override fun read(timeoutMs: Int): ByteArray? = delegate.read(timeoutMs)
        override fun close() {
            try {
                delegate.close()
            } finally {
                runCatching { silence.close() }
            }
        }
    }
}
