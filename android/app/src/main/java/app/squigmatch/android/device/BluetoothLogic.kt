package app.squigmatch.android.device

import app.squigmatch.android.DeviceInfoDto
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
data class BtTarget(val address: String, val kind: BtKind, val needsAudio: Boolean)

/** The target for a supported Bluetooth device, null when it isn't one or has no usable channel. */
fun btTargetOf(info: DeviceInfoDto, address: String?): BtTarget? {
    if (address.isNullOrEmpty() || !info.supported) return null
    val kind = btKindOf(info.bt) ?: return null
    return BtTarget(address, kind, info.needsAudio)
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
    5, 15 -> "The Retro Nano needs Bluetooth LE pairing as well as its audio pairing. Put it in pairing mode, accept " +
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

/**
 * Splits a GAIA v3 serial stream (classic RFCOMM) into whole frames. A frame is `FF 03 flags len` + vendor(2) +
 * command(2) + payload(len) (+ 1 checksum byte when `flags & 1`), so its total size is 8 + len (+ 1). Bytes before a
 * `FF 03` frame header are dropped (matching Windows `bt_windows.py:split_frames()`); a partial frame waits for the
 * rest. Feed it whatever chunks the socket delivers.
 */
class GaiaFrameSplitter {
    private var buffer = ByteArray(0)

    /** Adds `chunk[0, length)` and returns every complete GAIA v3 (`FF 03`) frame, oldest first. */
    fun feed(chunk: ByteArray, length: Int = chunk.size): List<ByteArray> {
        if (length > 0) buffer += chunk.copyOf(length)
        val frames = ArrayList<ByteArray>()
        var offset = 0
        while (offset < buffer.size) {
            while (offset < buffer.size &&
                (buffer[offset] != SYNC || (offset + 1 < buffer.size && buffer[offset + 1] != VERSION_V3))
            ) {
                offset++
            }
            val remaining = buffer.size - offset
            if (remaining < HEADER) break
            val total = frameSize(buffer[offset + 2].toInt() and 0xFF, buffer[offset + 3].toInt() and 0xFF)
            if (remaining < total) break
            frames += buffer.copyOfRange(offset, offset + total)
            offset += total
        }
        buffer = if (offset >= buffer.size) ByteArray(0) else buffer.copyOfRange(offset, buffer.size)
        return frames
    }

    /** Bytes held back waiting for the rest of a frame. */
    val pending: Int get() = buffer.size

    companion object {
        const val SYNC: Byte = 0xFF.toByte()
        const val VERSION_V3: Byte = 0x03
        private const val HEADER = 4
        private const val FIXED = 8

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
) {
    private class Entry(
        val transport: DeviceTransport,
        var timer: ScheduledFuture<*>? = null,
        var timerToken: Any? = null,
    )

    private val globalLock = Any()
    private val keyLocks = ConcurrentHashMap<String, ReentrantLock>()
    private val items = HashMap<String, Entry>()
    private var closed = false

    val size: Int get() = synchronized(globalLock) { items.size }
    val isClosed: Boolean get() = synchronized(globalLock) { closed }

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
                if (existing != null) {
                    existing.timer?.cancel(false)
                    existing.timer = null
                    existing.timerToken = null
                    if (existing.transport.isOpen) {
                        return@withLock PooledLease(this, key, existing.transport)
                    }
                    stale = existing.transport
                    items.remove(key)
                }
            }
            stale?.let { runCatching { it.close() } }
            val created = make()
            val closeCreated = synchronized(globalLock) {
                if (closed) {
                    true
                } else {
                    items[key] = Entry(created)
                    false
                }
            }
            if (closeCreated) {
                runCatching { created.close() }
                throw IOException("Transport pool is closed.")
            }
            PooledLease(this, key, created)
        }
    }

    internal fun release(key: String, transport: DeviceTransport) {
        synchronized(globalLock) {
            if (closed) return
            val entry = items[key] ?: return
            if (entry.transport !== transport) return
            entry.timer?.cancel(false)
            val token = Any()
            entry.timerToken = token
            entry.timer = scheduler.schedule({ expire(key, transport, token) }, idleTtlMs, TimeUnit.MILLISECONDS)
        }
    }

    /** Discards and closes [transport] for [key] if it is still the pooled entry. */
    fun discard(key: String, transport: DeviceTransport) {
        lockFor(key).withLock {
            val removed = synchronized(globalLock) {
                val entry = items[key]
                if (entry != null && entry.transport === transport) {
                    items.remove(key)
                    entry.timer?.cancel(false)
                    true
                } else {
                    false
                }
            }
            if (removed) {
                runCatching { transport.close() }
            }
        }
    }

    /** Discards and closes whatever transport is currently pooled under [key]. */
    fun discard(key: String) {
        lockFor(key).withLock {
            val removed = synchronized(globalLock) {
                items.remove(key)?.also { it.timer?.cancel(false) }?.transport
            }
            removed?.let { runCatching { it.close() } }
        }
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
                val entry = synchronized(globalLock) { items.remove(key) }
                if (entry != null) {
                    entry.timer?.cancel(false)
                    runCatching { entry.transport.close() }
                }
            }
        }
    }

    private class PooledLease(
        private val pool: TransportPool,
        private val key: String,
        private val underlying: DeviceTransport,
    ) : DeviceTransport {
        private val released = AtomicBoolean(false)

        override val isOpen: Boolean get() = !released.get() && underlying.isOpen

        override fun write(reportId: Int, payload: ByteArray) {
            if (released.get()) throw IOException("The transport lease is closed.")
            try {
                underlying.write(reportId, payload)
            } catch (t: Throwable) {
                released.set(true)
                pool.discard(key, underlying)
                throw t
            }
        }

        override fun read(timeoutMs: Int): ByteArray? {
            if (released.get()) return null
            return try {
                underlying.read(timeoutMs)
            } catch (t: Throwable) {
                released.set(true)
                pool.discard(key, underlying)
                throw t
            }
        }

        override fun close() {
            if (!released.compareAndSet(false, true)) return
            if (underlying.isOpen) {
                pool.release(key, underlying)
            } else {
                pool.discard(key, underlying)
            }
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
