package app.squigmatch.android.device

import java.io.IOException

/**
 * A connection that can be opened again. Some USB DACs restart by themselves after they save an EQ, which ends the
 * connection; the engine then calls [reopen] (by name, from bridge.py's `_KotlinTransport`) and reads the EQ back.
 *
 * [connect] opens the device as it is attached now, or returns null when it isn't back or access isn't allowed yet.
 */
class ReopeningTransport(
    first: DeviceTransport,
    private val pollMs: Long = 250,
    private val connect: () -> DeviceTransport?,
) : DeviceTransport {
    @Volatile
    private var current: DeviceTransport? = first

    private fun link(): DeviceTransport = current ?: throw IOException("The USB device is closed.")

    override val isOpen: Boolean get() = current?.isOpen == true

    override fun write(reportId: Int, payload: ByteArray) = link().write(reportId, payload)

    override fun read(timeoutMs: Int): ByteArray? = link().read(timeoutMs)

    override fun close() {
        val old = current
        current = null
        old?.close()
    }

    /** False when the device couldn't be opened within [timeoutMs]. */
    fun reopen(timeoutMs: Int): Boolean {
        runCatching { close() }
        val end = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            current = runCatching { connect() }.getOrNull()
            if (current != null) return true
            if (System.nanoTime() >= end) return false
            Thread.sleep(pollMs)
        }
    }
}
