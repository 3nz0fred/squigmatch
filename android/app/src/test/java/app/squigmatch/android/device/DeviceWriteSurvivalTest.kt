package app.squigmatch.android.device

import app.squigmatch.shared.device.SharedDeviceOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A write must survive the screen that asked for it: its link stays open and its result is still there. */
class DeviceWriteSurvivalTest {
    private class Link : DeviceTransport {
        var closed = false
        var written = 0
        override fun write(reportId: Int, payload: ByteArray) {
            check(!closed) { "The Bluetooth link is closed." }
            written++
        }
        override fun read(timeoutMs: Int): ByteArray? = null
        override fun close() { closed = true }
        override val isOpen: Boolean get() = !closed
    }

    @Test
    fun evictingDoesNotCloseALinkUnderAWrite() {
        val pool = TransportPool(idleTtlMs = 60_000)
        val link = Link()
        val lease = pool.acquire("ble:aa") { link }
        lease.write(0, byteArrayOf(1))
        pool.evictAll()
        assertFalse(link.closed)
        lease.write(0, byteArrayOf(2))
        lease.close()
        assertTrue(link.closed)
        assertEquals(0, pool.size)
    }

    @Test
    fun discardingALeasedLinkClosesItOnReleaseAndANewAcquireGetsAFreshOne() {
        val pool = TransportPool(idleTtlMs = 60_000)
        val old = Link()
        val fresh = Link()
        val lease = pool.acquire("ble:aa") { old }
        pool.discard("ble:aa")
        assertFalse(old.closed)
        val next = pool.acquire("ble:aa") { fresh }
        assertFalse(old.closed)
        lease.close()
        assertTrue(old.closed)
        next.write(0, byteArrayOf(1))
        assertEquals(1, fresh.written)
        pool.closeAll()
    }

    @Test
    fun aFailedWriteStillClosesTheLinkAtOnce() {
        val pool = TransportPool(idleTtlMs = 60_000)
        val link = Link()
        val lease = pool.acquire("ble:aa") { link }
        link.closed = true
        runCatching { lease.write(0, byteArrayOf(1)) }
        assertEquals(0, pool.size)
        lease.close()
        pool.closeAll()
    }

    @Test
    fun aDisconnectHeardBeforeTheLinkWasUpIsIgnored() {
        var now = 0L
        val pool = TransportPool(idleTtlMs = 60_000, clock = { ++now })
        var heard = 0L
        val link = Link()
        pool.acquire("ble:aa") { heard = pool.now(); link }.close()   // the failed first attempt's disconnect
        pool.discard("ble:aa", heard)
        assertFalse(link.closed)
        pool.discard("ble:aa", pool.now())                              // a later one is about this link
        assertTrue(link.closed)
    }

    @Test
    fun bluetoothBroadcastsNeedAnExportedReceiverAndOursStaysPrivate() {
        val groups = systemReceiverGroups("app.PERMISSION")
        val exported = groups.filter { it.exported }.flatMap { it.actions }
        val private = groups.filterNot { it.exported }.flatMap { it.actions }
        assertTrue("android.bluetooth.device.action.ACL_DISCONNECTED" in exported)
        assertTrue("android.bluetooth.device.action.BOND_STATE_CHANGED" in exported)
        assertTrue("android.bluetooth.adapter.action.STATE_CHANGED" in exported)
        assertTrue("app.PERMISSION" in private)
        assertFalse("app.PERMISSION" in exported)
    }

    private val told = SharedDeviceOutcome(title = "Slot partly written", verified = false, deviceKey = "dev", restorePath = "b/1.json")

    @Test
    fun aPartWrittenResultWaitsForTheNextScreen() {
        val ops = DeviceOps(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        val entry = undoForWrite("dev", "USER1", 160, "b/1.json")
        ops.launchExclusive { ops.keep(KeptProblem(told, 1 to 2, entry)) }
        val next = ops.kept.value!!
        assertEquals(told, next.outcome)
        assertEquals(entry, next.undo)
        assertEquals(1 to 2, next.ids)
        ops.taken()
        assertNull(ops.kept.value)
    }

    @Test
    fun exclusiveWorkRunsOneAtATimeAcrossScreens() {
        val ops = DeviceOps(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        ops.launchExclusive { gate.await(); order += "first" }
        ops.launchExclusive { order += "second" }
        assertTrue(order.isEmpty())
        gate.complete(Unit)
        assertEquals(listOf("first", "second"), order)
    }
}
