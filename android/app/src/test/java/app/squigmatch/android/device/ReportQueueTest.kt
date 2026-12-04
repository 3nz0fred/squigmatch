package app.squigmatch.android.device

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.concurrent.thread

class ReportQueueTest {
    @Test
    fun reportsComeOutOldestFirst() {
        val q = ReportQueue()
        q.offer(byteArrayOf(1))
        q.offer(byteArrayOf(2))
        assertArrayEquals(byteArrayOf(1), q.poll(0))
        assertArrayEquals(byteArrayOf(2), q.poll(0))
        assertNull(q.poll(0))
    }

    @Test
    fun aFullQueueDropsTheOldest() {
        val q = ReportQueue(capacity = 2)
        q.offer(byteArrayOf(1))
        q.offer(byteArrayOf(2))
        q.offer(byteArrayOf(3))
        assertEquals(2, q.size)
        assertArrayEquals(byteArrayOf(2), q.poll(0))
        assertArrayEquals(byteArrayOf(3), q.poll(0))
    }

    @Test
    fun pollWaitsForAReportFromAnotherThread() {
        // The Melody/KA15 bug: a reply that arrives while the engine isn't reading must still be there afterwards.
        val q = ReportQueue()
        val writer = thread { Thread.sleep(50); q.offer(byteArrayOf(7, 0xBB.toByte())) }
        val got = q.poll(2000)
        writer.join()
        assertArrayEquals(byteArrayOf(7, 0xBB.toByte()), got)
    }

    @Test
    fun pollTimesOutWithNull() {
        val start = System.nanoTime()
        assertNull(ReportQueue().poll(30))
        assertTrue(System.nanoTime() - start >= 25_000_000L)
    }

    @Test
    fun capacityMustBePositive() {
        assertThrows<IllegalArgumentException> { ReportQueue(0) }
    }
}
