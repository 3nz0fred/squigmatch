package app.squigmatch.android.device

import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit

/**
 * Input reports the USB reader thread has collected, oldest first, until the engine reads them. Bounded: when
 * nobody reads, the oldest report is dropped (it would be stale anyway; drivers drain before every request).
 *
 * Thread-safe: one thread offers, another polls. Pure (no Android types), so it is unit-tested on the JVM.
 */
class ReportQueue(private val capacity: Int = DEFAULT_CAPACITY) {
    private val reports = LinkedBlockingDeque<ByteArray>()

    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    fun offer(report: ByteArray) {
        synchronized(reports) {
            while (reports.size >= capacity) reports.pollFirst()
            reports.offerLast(report)
        }
    }

    /** The oldest report, waiting up to [timeoutMs] for one; `timeoutMs <= 0` only takes what is already here. */
    fun poll(timeoutMs: Int): ByteArray? =
        if (timeoutMs <= 0) reports.pollFirst() else reports.pollFirst(timeoutMs.toLong(), TimeUnit.MILLISECONDS)

    val size: Int get() = reports.size

    companion object {
        /** Windows' HID class driver keeps 32 input reports by default; this matches it. */
        const val DEFAULT_CAPACITY = 32
    }
}
