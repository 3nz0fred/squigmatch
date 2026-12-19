package app.squigmatch.android.device

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Which bonded Bluetooth devices are connected right now. Android's bonded list says only "paired", so a device
 * switched off still looks present. This asks the system (nothing is sent to any device): the A2DP and headset
 * profile proxies (bound once and kept for the life of the app) say who is connected, plus the GATT lists, the
 * hidden isConnected() where the system allows it, and the ACL connect/disconnect broadcasts (which the Device list
 * already refreshes on, see [DeviceTransport.registerSystemReceiver]).
 *
 * A query that can't be answered is "unknown" (null), never "nobody is connected": null unless at least one profile
 * proxy answered; the last good answer is reused for one poll ([PresenceMemory]).
 */
object BtPresence {
    private val acl = ConcurrentHashMap.newKeySet<String>()
    private val proxies = ConcurrentHashMap<Int, BluetoothProfile>()
    private val binding = ConcurrentHashMap.newKeySet<Int>()
    private val memory = PresenceMemory()

    /** Fed by the ACL broadcasts: this device just connected or disconnected. */
    fun aclChanged(address: String, connected: Boolean) {
        if (connected) acl.add(address.uppercase()) else acl.remove(address.uppercase())
    }

    private fun permitted(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** The upper-case addresses of the connected devices, or null (unknown) when the system couldn't be asked. */
    @Synchronized
    fun connectedAddresses(context: Context, bonded: Collection<BluetoothDevice>): Set<String>? =
        memory.answer(query(context.applicationContext, bonded))

    @SuppressLint("MissingPermission")
    private fun query(context: Context, bonded: Collection<BluetoothDevice>): Set<String>? {
        if (!permitted(context)) return null          // Android 12+: no Nearby devices permission means unknown
        return try {
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return null
            val adapter = manager.adapter ?: return null
            bindProxies(context, adapter)
            val out = HashSet<String>()
            var answered = false
            for (profile in intArrayOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET)) {
                val proxy = proxies[profile] ?: continue
                val list = runCatching { proxy.connectedDevices }.getOrNull() ?: continue
                answered = true
                list.forEach { out += it.address.uppercase() }
            }
            if (!answered) return null
            for (profile in intArrayOf(BluetoothProfile.GATT, BluetoothProfile.GATT_SERVER)) {
                runCatching { manager.getConnectedDevices(profile).forEach { out += it.address.uppercase() } }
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

    /** Binds the profile proxies once; they stay bound. The first call waits briefly for them. */
    @SuppressLint("MissingPermission")
    private fun bindProxies(context: Context, adapter: BluetoothAdapter) {
        val wanted = intArrayOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET).filter { !proxies.containsKey(it) && binding.add(it) }
        if (wanted.isEmpty()) return
        val latch = CountDownLatch(wanted.size)
        for (profile in wanted) {
            val listener = object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(p: Int, proxy: BluetoothProfile) {
                    proxies.put(p, proxy)?.let { old -> if (old !== proxy) runCatching { adapter.closeProfileProxy(p, old) } }
                    latch.countDown()
                }

                override fun onServiceDisconnected(p: Int) {
                    proxies.remove(p)
                    binding.remove(p)            // bound again on the next poll
                }
            }
            val started = try { adapter.getProfileProxy(context, listener, profile) } catch (_: Exception) { false }
            if (!started) { binding.remove(profile); latch.countDown() }
        }
        latch.await(1500, TimeUnit.MILLISECONDS)
        wanted.filter { !proxies.containsKey(it) }.forEach { binding.remove(it) }   // never answered: try again next time
    }
}
