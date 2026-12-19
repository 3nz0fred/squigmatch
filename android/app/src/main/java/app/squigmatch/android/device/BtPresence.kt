package app.squigmatch.android.device

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Which bonded Bluetooth devices are connected right now. Android's bonded list says only "paired", so a device
 * switched off still looks present. This asks the system (nothing is sent to any device): the A2DP and headset
 * profile proxies and the GATT list say who is connected, and the ACL connect/disconnect broadcasts (which the
 * Device list already refreshes on, see [DeviceTransport.registerSystemReceiver]) keep a set between asks.
 */
object BtPresence {
    private val acl = ConcurrentHashMap.newKeySet<String>()

    /** Fed by the ACL broadcasts: this device just connected or disconnected. */
    fun aclChanged(address: String, connected: Boolean) {
        if (connected) acl.add(address.uppercase()) else acl.remove(address.uppercase())
    }

    /** The upper-case addresses of the connected devices, or null when the system couldn't be asked. */
    @SuppressLint("MissingPermission")
    fun connectedAddresses(context: Context, bonded: Collection<BluetoothDevice>): Set<String>? {
        return try {
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return null
            val adapter = manager.adapter ?: return null
            val out = HashSet<String>()
            for (profile in intArrayOf(BluetoothProfile.GATT, BluetoothProfile.GATT_SERVER)) {
                runCatching { manager.getConnectedDevices(profile).forEach { out += it.address.uppercase() } }
            }
            for (profile in intArrayOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET)) {
                out += proxyConnected(context, adapter, profile)
            }
            // The hidden isConnected(): where the system still lets us call it, it is the most exact answer.
            for (b in bonded) {
                val live = runCatching { BluetoothDevice::class.java.getMethod("isConnected").invoke(b) as? Boolean }.getOrNull()
                if (live == true) out += b.address.uppercase()
            }
            out += acl
            out
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun proxyConnected(context: Context, adapter: BluetoothAdapter, profile: Int): Set<String> {
        val latch = CountDownLatch(1)
        val found = HashSet<String>()
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(p: Int, proxy: BluetoothProfile) {
                runCatching { proxy.connectedDevices.forEach { found += it.address.uppercase() } }
                runCatching { adapter.closeProfileProxy(p, proxy) }
                latch.countDown()
            }

            override fun onServiceDisconnected(p: Int) {}
        }
        return try {
            if (!adapter.getProfileProxy(context, listener, profile)) return emptySet()
            latch.await(1500, TimeUnit.MILLISECONDS)
            synchronized(found) { HashSet(found) }
        } catch (_: Exception) {
            emptySet()
        }
    }
}
