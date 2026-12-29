package app.squigmatch.desktop

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StartupIndexTest {
    @Test fun settlementReleasesTheWaitBeforeTimeout() = runBlocking {
        val settled = mutableStateOf(false)
        var released = false
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            awaitStartupIndex { settled.value }
            released = true
        }
        assertFalse(released)
        settled.value = true
        Snapshot.sendApplyNotifications()
        withTimeout(2_000) { job.join() }
        assertTrue(released)
    }

    @Test fun anAlreadySettledIndexDoesNotWait() = runBlocking {
        withTimeout(1_000) { awaitStartupIndex { true } }
    }

    @Test fun aSlowIndexCannotBlockDiscoveryForever() = runBlocking {
        withTimeout(1_000) { awaitStartupIndex(timeoutMs = 20) { false } }
    }

    @Test fun closingTheWindowCancelsDiscovery() = runBlocking {
        var released = false
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            awaitStartupIndex { false }
            released = true
        }
        job.cancel()
        job.join()
        assertFalse(released)
    }
}
