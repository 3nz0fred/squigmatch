package app.squigmatch.shared.match

import app.squigmatch.shared.Engine
import app.squigmatch.shared.FitOutcome
import app.squigmatch.shared.EngineState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Fix round 3: a fit overtaken by a restart and a newer fit must not touch the newer one. */
class MatchViewModelFix3Test {
    private val rigs = mutableListOf<Rig>()
    private val threads = mutableListOf<java.util.concurrent.ExecutorService>()
    @AfterEach fun close() { rigs.forEach { it.close() }; threads.forEach { it.shutdownNow() } }

    /** The first fit waits for [firstGate] and then throws (the worker died); the second waits for [secondGate] and succeeds. */
    private class TwoFitBridge : FakeBridge() {
        val firstGate = CountDownLatch(1)
        val secondGate = CountDownLatch(1)
        /** Counted down just before the first fit throws. */
        val firstThrown = CountDownLatch(1)
        private var fits = 0
        override fun call(fn: String, args: List<Any?>): String {
            if (fn != "fit") return super.call(fn, args)
            calls += fn to args
            val n = synchronized(this) { ++fits }
            if (n == 1) { firstGate.await(10, TimeUnit.SECONDS); firstThrown.countDown(); throw Engine.EngineError("worker died") }
            secondGate.await(10, TimeUnit.SECONDS)
            return json.encodeToString(FitOutcome.serializer(), FitOutcome(ok = true, state = state.copy(curves = fittedCurves())))
        }
    }

    private fun waitFor(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 20000
        while (!what() && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue(what(), "timed out")
    }

    @Test fun anOvertakenFitThatFailsLeavesTheNewerFitAlone() {
        val b = TwoFitBridge()
        val ui = Executors.newSingleThreadExecutor().also { threads += it }.asCoroutineDispatcher()
        val r = Rig(bridge = b, uiDispatcher = ui, io = Dispatchers.IO).also { rigs += it }.started()
        waitFor { r.vm.indexReady }
        r.on { fitEq() }
        waitFor { b.callsOf("fit").size == 1 }
        r.vm.onEngineRestart()                                   // the worker was restarted: the screen forgets the fit
        waitFor { !r.vm.fitting && r.vm.indexReady }
        r.on { fitEq() }                                             // the user starts another
        waitFor { b.callsOf("fit").size == 2 && r.vm.fitting }
        b.firstGate.countDown()                                  // the first fit now fails
        assertTrue(b.firstThrown.await(10, TimeUnit.SECONDS))
        r.drain()                                                // the failure has been handled (and ignored)
        assertTrue(r.vm.fitting, "the second fit is still running")
        assertNull(r.vm.error, "the first fit's failure is not shown against the second")
        val polls = b.callsOf("fit_progress").size
        waitFor { b.callsOf("fit_progress").size > polls }   // the second fit is still being polled
        r.on { fitEq() }                                             // and a third cannot start on top of it
        r.drain()
        assertEquals(2, b.callsOf("fit").size)
        b.secondGate.countDown()
        waitFor { !r.vm.fitting && r.vm.hasFit }
        assertFalse(r.vm.fitting)
        assertTrue(r.vm.hasFit, "the second fit's result was applied")
    }
}
