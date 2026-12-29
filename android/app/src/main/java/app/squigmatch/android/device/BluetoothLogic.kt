package app.squigmatch.android.device

import app.squigmatch.shared.DeviceInfoDto
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

// Pure Kotlin (no Android imports): the Bluetooth device rules, GAIA v3 frame splitter, and transport pool,
// unit tested on the JVM.

/** The transport a Bluetooth device speaks, from `hw_identify_bt`'s "bt" field. */
enum class BtKind { BLE, SPP }

/** "ble" is GAIA v1 over BLE GATT (FiiO Retro Nano), "spp" is GAIA v3 over classic RFCOMM (BTR17); anything else has no channel. */
fun btKindOf(bt: String): BtKind? = when (bt.lowercase()) {
    "ble" -> BtKind.BLE
    "spp" -> BtKind.SPP
    else -> null
}

/** What Kotlin must know to open a Bluetooth device: the address, the transport and whether silence must play. */
data class BtTarget(val address: String, val kind: BtKind, val needsAudio: Boolean, val commandUuid: String = "")

/** [items] with the one the engine named (by its command channel) first, so a device with two channels gets the right one. */
fun <T> preferredFirst(items: List<T>, commandUuid: String, uuidOf: (T) -> String): List<T> =
    if (commandUuid.isEmpty()) items else items.sortedByDescending { uuidOf(it).equals(commandUuid, ignoreCase = true) }

/** The target for a supported Bluetooth device, null when it isn't one or has no usable channel. */
fun btTargetOf(info: DeviceInfoDto, address: String?): BtTarget? {
    if (address.isNullOrEmpty() || !info.supported) return null
    val kind = btKindOf(info.bt) ?: return null
    return BtTarget(address, kind, info.needsAudio, info.bleWriteUuid)
}

/**
 * Remembers the last good answer to "who is connected": a failed query (null) is "unknown", never "nobody", and the last
 * good answer is reused for one poll before the status is called unknown again.
 */
class PresenceMemory {
    private var lastGood: Set<String>? = null
    private var staleUsed = false

    fun answer(fresh: Set<String>?): Set<String>? {
        if (fresh != null) {
            lastGood = fresh
            staleUsed = false
            return fresh
        }
        val old = lastGood
        if (old != null && !staleUsed) {
            staleUsed = true
            return old
        }
        lastGood = null
        return null
    }
}

/**
 * Whether a bonded device is connected right now: true or false when [live] (the addresses Android reports as connected)
 * could be read, null when it couldn't (then the device is given the benefit of the doubt).
 */
fun btConnectedFlag(live: Set<String>?, address: String): Boolean? = live?.let { address.uppercase() in it }

/** "Bluetooth 40:ED:98:00:00:01" for the line under a Bluetooth device's name. */
fun bluetoothIdText(address: String): String = "Bluetooth $address"

/** The device list key of a Bluetooth device: unique across USB device names, which never start with "bt:". */
fun btListName(address: String): String = "bt:" + address.lowercase()

/** True when the permission step is still to do: Bluetooth was asked for, Android needs a runtime grant and it isn't granted. */
fun needsBluetoothPermission(sdkInt: Int, granted: Boolean): Boolean = sdkInt >= 31 && !granted

/** Whether bonded devices are listed: the user opened Bluetooth devices and (when Android asks) the permission is held. */
fun bluetoothActive(optedIn: Boolean, sdkInt: Int, granted: Boolean): Boolean = optedIn && !needsBluetoothPermission(sdkInt, granted)

/** A plain-words reason for a GATT failure status (Android's numbers), or null when the number isn't a known one. */
fun gattStatusText(status: Int): String? = when (status) {
    5, 15 -> "This device needs Bluetooth LE pairing as well as its audio pairing. Put it in pairing mode, accept " +
        "Android's pairing request, then try again."
    8, 19, 22 -> "The device dropped the Bluetooth link. Try again."
    133 -> "Couldn't reach the device over Bluetooth LE. Make sure it is on and near, then try again."
    else -> null
}

/** True when [status] is a BLE GATT authentication/encryption failure (5 or 15) that retrying cannot fix. */
fun isGattAuthFailure(status: Int): Boolean = status == 5 || status == 15

/** BLE characteristic write mode selected from Android's characteristic property bitmask. */
enum class BleWriteMode { DEFAULT, NO_RESPONSE }

private const val GATT_PROP_WRITE_NO_RESPONSE = 0x04
private const val GATT_PROP_WRITE = 0x08

/**
 * Picks write-with-response whenever `PROPERTY_WRITE` is supported (or properties are unspecified) so GATT status
 * errors such as pairing failures are surfaced; falls back to write-without-response only when the characteristic
 * advertises `PROPERTY_WRITE_NO_RESPONSE` exclusively.
 */
fun bleWriteModeForProperties(properties: Int): BleWriteMode =
    if ((properties and GATT_PROP_WRITE) == 0 && (properties and GATT_PROP_WRITE_NO_RESPONSE) != 0) {
        BleWriteMode.NO_RESPONSE
    } else {
        BleWriteMode.DEFAULT
    }

/** Pool key for a Bluetooth target (`"ble:<addr>"` or `"spp:<addr>"`). */
fun btPoolKey(kind: BtKind, address: String): String = "${kind.name.lowercase()}:${address.lowercase()}"

/** All pool keys associated with a Bluetooth [address]. */
fun btPoolKeysForAddress(address: String): List<String> = BtKind.entries.map { btPoolKey(it, address) }

const val DEFAULT_BT_POOL_IDLE_MS = 90_000L

/** Broadcasts to register for, and whether their receiver must be exported. */
data class ReceiverGroup(val actions: List<String>, val exported: Boolean)

/**
 * Bluetooth broadcasts come from the Bluetooth process, not the system user, so a receiver that isn't exported never
 * gets them (developer.android.com, "Broadcasts overview", context-registered receivers). All of them are protected
 * broadcasts, which other apps can't send. USB and our own permission answer stay private.
 */
fun systemReceiverGroups(permissionAction: String): List<ReceiverGroup> = listOf(
    ReceiverGroup(
        listOf(
            "android.hardware.usb.action.USB_DEVICE_ATTACHED",
            "android.hardware.usb.action.USB_DEVICE_DETACHED",
            permissionAction,
        ),
        exported = false,
    ),
    ReceiverGroup(
        listOf(
            "android.bluetooth.adapter.action.STATE_CHANGED",
            "android.bluetooth.device.action.BOND_STATE_CHANGED",
            "android.bluetooth.device.action.ACL_CONNECTED",
            "android.bluetooth.device.action.ACL_DISCONNECTED",
        ),
        exported = true,
    ),
)

/**
 * Splits a GAIA v3/v4 serial stream (classic RFCOMM) into whole frames. A frame is `FF <03|04> flags len` + vendor(2) +
 * command(2) + payload(len) (+ 1 checksum byte when `flags & 1`), or for v4 with `flags & 2` a 2-byte big-endian length
 * (`9 + len16 (+ 1)`). Bytes before a `FF 03` or `FF 04` frame header are dropped (matching Windows
 * `bt_windows.py:split_frames()`); a partial frame waits for the rest. Feed it whatever chunks the socket delivers.
 * `legacy` also takes the `FF 01` frames of the older FiiO models.
 */
class GaiaFrameSplitter(private val legacy: Boolean = false) {
    private var buffer = ByteArray(0)

    /** Adds `chunk[0, length)` and returns every complete GAIA v3/v4 (`FF 03` / `FF 04`) frame, oldest first. */
    fun feed(chunk: ByteArray, length: Int = chunk.size): List<ByteArray> {
        if (length > 0) buffer += chunk.copyOf(length)
        val frames = ArrayList<ByteArray>()
        var offset = 0
        while (offset < buffer.size) {
            while (offset < buffer.size &&
                (buffer[offset] != SYNC || (offset + 1 < buffer.size && !isSupportedVersion(buffer[offset + 1])))
            ) {
                offset++
            }
            val remaining = buffer.size - offset
            if (remaining < HEADER) break
            val version = buffer[offset + 1]
            val flags = buffer[offset + 2].toInt() and 0xFF
            val hasLenExt = version == VERSION_V4 && (flags and FLAG_LEN_EXT) != 0
            val total = if (hasLenExt) {
                if (remaining < HEADER_V4_EXT) break
                val len16 = ((buffer[offset + 3].toInt() and 0xFF) shl 8) or (buffer[offset + 4].toInt() and 0xFF)
                FIXED_V4_EXT + len16 + (flags and 1)
            } else {
                frameSize(flags, buffer[offset + 3].toInt() and 0xFF)
            }
            if (remaining < total) break
            frames += buffer.copyOfRange(offset, offset + total)
            offset += total
        }
        buffer = if (offset >= buffer.size) ByteArray(0) else buffer.copyOfRange(offset, buffer.size)
        return frames
    }

    /** Bytes held back waiting for the rest of a frame. */
    val pending: Int get() = buffer.size

    private fun isSupportedVersion(version: Byte): Boolean =
        version == VERSION_V3 || version == VERSION_V4 || (legacy && version == VERSION_V1)

    companion object {
        const val SYNC: Byte = 0xFF.toByte()
        const val VERSION_V1: Byte = 0x01
        const val VERSION_V3: Byte = 0x03
        const val VERSION_V4: Byte = 0x04
        private const val FLAG_LEN_EXT = 0x02
        private const val HEADER = 4
        private const val HEADER_V4_EXT = 5
        private const val FIXED = 8
        private const val FIXED_V4_EXT = 9

        /** The whole frame's size from the header's flags and length bytes. */
        fun frameSize(flags: Int, len: Int): Int = FIXED + len + (flags and 1)
    }
}

/**
 * Thread-safe idle-TTL pool for [DeviceTransport] connections (matching Windows `bt_windows.py:_Pool`).
 *
 * A lease's [DeviceTransport.close] returns the underlying transport to the pool and starts an idle timer of
 * [idleTtlMs] (default 90 s) instead of dropping the link immediately, avoiding disconnect/reconnect churn on BLE
 * devices such as the Retro Nano. Any write/read exception, closed transport, explicit [discard], or idle expiry
 * closes and removes the entry under the per-key lock so a reconnect never races with teardown.
 */
class TransportPool(
    private val idleTtlMs: Long = DEFAULT_BT_POOL_IDLE_MS,
    private val scheduler: ScheduledExecutorService = SHARED_SCHEDULER,
    private val clock: () -> Long = System::nanoTime,
) {
    private class Entry(
        val transport: DeviceTransport,
        /** When the link was up: a disconnect heard before this is about an earlier attempt. */
        val since: Long,
        var timer: ScheduledFuture<*>? = null,
        var timerToken: Any? = null,
        /** Leases not yet released: a leased link is never closed under its user, only when the last one lets go. */
        var leases: Int = 0,
        /** Asked to go while leased. */
        var doomed: Boolean = false,
    )

    private val globalLock = Any()
    private val keyLocks = ConcurrentHashMap<String, ReentrantLock>()
    private val items = HashMap<String, Entry>()
    private var closed = false

    val size: Int get() = synchronized(globalLock) { items.size }
    val isClosed: Boolean get() = synchronized(globalLock) { closed }

    /** The pool's clock, to stamp a disconnect when it is heard. */
    fun now(): Long = clock()

    private fun lockFor(key: String): ReentrantLock = keyLocks.computeIfAbsent(key) { ReentrantLock() }

    /**
     * Returns a leased [DeviceTransport] for [key], reusing an open pooled transport or creating one via [make].
     * Call [DeviceTransport.close] on the returned lease when the operation finishes.
     */
    fun acquire(key: String, make: () -> DeviceTransport): DeviceTransport {
        return lockFor(key).withLock {
            var stale: DeviceTransport? = null
            synchronized(globalLock) {
                if (closed) throw IOException("Transport pool is closed.")
                val existing = items[key]
                if (existing != null && existing.doomed) {
                    items.remove(key)     // its lease closes it
                } else if (existing != null) {
                    existing.timer?.cancel(false)
                    existing.timer = null
                    existing.timerToken = null
                    if (existing.transport.isOpen) {
                        existing.leases++
                        return@withLock PooledLease(this, key, existing)
                    }
                    stale = existing.transport
                    items.remove(key)
                }
            }
            stale?.let { runCatching { it.close() } }
            val created = make()
            val entry = synchronized(globalLock) {
                if (closed) null else Entry(created, clock(), leases = 1).also { items[key] = it }
            }
            if (entry == null) {
                runCatching { created.close() }
                throw IOException("Transport pool is closed.")
            }
            PooledLease(this, key, entry)
        }
    }

    private fun release(key: String, entry: Entry) {
        val close = synchronized(globalLock) {
            entry.leases--
            if (entry.leases > 0) return
            val current = items[key] === entry
            if (current && !entry.doomed && entry.transport.isOpen) {
                entry.timer?.cancel(false)
                val token = Any()
                entry.timerToken = token
                entry.timer = scheduler.schedule({ expire(key, entry.transport, token) }, idleTtlMs, TimeUnit.MILLISECONDS)
                false
            } else {
                if (current) items.remove(key)
                // an entry that left the map without being doomed was already closed by whoever removed it
                current || entry.doomed
            }
        }
        if (close) runCatching { entry.transport.close() }
    }

    /** The lease's own link failed: it is closed now. */
    private fun drop(key: String, entry: Entry) {
        lockFor(key).withLock {
            synchronized(globalLock) {
                if (items[key] === entry) items.remove(key)
                entry.timer?.cancel(false)
            }
            runCatching { entry.transport.close() }
        }
    }

    /**
     * Discards whatever transport is pooled under [key]: closed now when idle, on release when leased. With [heardAt]
     * (from [now]) a link that came up after that is kept.
     */
    fun discard(key: String, heardAt: Long? = null) {
        lockFor(key).withLock {
            val removed = synchronized(globalLock) {
                val entry = items[key]
                if (entry == null || (heardAt != null && entry.since > heardAt)) null else retire(key, entry)
            }
            removed?.let { runCatching { it.close() } }
        }
    }

    /** Under [globalLock]: the transport to close now, or null when a lease still holds it and will close it. */
    private fun retire(key: String, entry: Entry): DeviceTransport? {
        entry.timer?.cancel(false)
        if (entry.leases > 0) {
            entry.doomed = true
            return null
        }
        items.remove(key)
        return entry.transport
    }

    private fun expire(key: String, transport: DeviceTransport, token: Any) {
        lockFor(key).withLock {
            val shouldClose = synchronized(globalLock) {
                val entry = items[key] ?: return@synchronized false
                // Only close if this exact timer is still armed; acquire() clears timerToken before handing out a lease.
                if (entry.transport !== transport || entry.timerToken !== token) return@synchronized false
                items.remove(key)
                true
            }
            if (shouldClose) {
                runCatching { transport.close() }
            }
        }
    }

    /** Closes and removes all pooled transports while leaving the pool usable for future connections. */
    fun evictAll() = clearAll(markClosed = false)

    /** Closes and removes all pooled transports and prevents further [acquire] calls. */
    fun closeAll() = clearAll(markClosed = true)

    private fun clearAll(markClosed: Boolean) {
        val keys = synchronized(globalLock) {
            if (markClosed) closed = true
            items.keys.toList()
        }
        for (key in keys) {
            lockFor(key).withLock {
                val idle = synchronized(globalLock) { items[key]?.let { retire(key, it) } }
                idle?.let { runCatching { it.close() } }
            }
        }
    }

    private class PooledLease(
        private val pool: TransportPool,
        private val key: String,
        private val entry: Entry,
    ) : DeviceTransport {
        private val underlying = entry.transport
        private val released = AtomicBoolean(false)

        override val isOpen: Boolean get() = !released.get() && underlying.isOpen

        override fun write(reportId: Int, payload: ByteArray) {
            if (released.get()) throw IOException("The transport lease is closed.")
            try {
                underlying.write(reportId, payload)
            } catch (t: Throwable) {
                released.set(true)
                pool.drop(key, entry)
                throw t
            }
        }

        override fun read(timeoutMs: Int): ByteArray? {
            if (released.get()) return null
            return try {
                underlying.read(timeoutMs)
            } catch (t: Throwable) {
                released.set(true)
                pool.drop(key, entry)
                throw t
            }
        }

        override fun close() {
            if (released.compareAndSet(false, true)) pool.release(key, entry)
        }
    }

    companion object {
        private val SHARED_SCHEDULER: ScheduledExecutorService by lazy {
            ScheduledThreadPoolExecutor(1) { r ->
                Thread(r, "bt-pool-idle").apply { isDaemon = true }
            }.apply {
                removeOnCancelPolicy = true
            }
        }
    }
}
