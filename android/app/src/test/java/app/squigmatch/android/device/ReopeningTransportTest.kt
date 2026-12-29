package app.squigmatch.android.device

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class ReopeningTransportTest {
    private class Link(val id: Byte) : DeviceTransport {
        var closed = false
        override fun write(reportId: Int, payload: ByteArray) = Unit
        override fun read(timeoutMs: Int): ByteArray = byteArrayOf(id)
        override fun close() { closed = true }
        override val isOpen: Boolean get() = !closed
    }

    @Test
    fun opensTheNewConnectionOnceTheDeviceIsBack() {
        val old = Link(1)
        var tries = 0
        val t = ReopeningTransport(old, pollMs = 1) {
            when (++tries) {
                1 -> null                                             // still off the bus
                2 -> throw IllegalStateException("couldn't open")     // attached, not ready yet
                else -> Link(2)
            }
        }
        assertTrue(t.reopen(5000))
        assertTrue(old.closed)
        assertEquals(2, t.read(1)!![0].toInt())
    }

    @Test
    fun givesUpWhenTheDeviceStaysAway() {
        val t = ReopeningTransport(Link(1), pollMs = 1) { null }
        assertFalse(t.reopen(20))
        assertFalse(t.isOpen)
        assertThrows<IOException> { t.read(1) }
        t.close()
    }
}
