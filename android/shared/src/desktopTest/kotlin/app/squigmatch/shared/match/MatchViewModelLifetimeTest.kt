package app.squigmatch.shared.match

import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.squigmatch.shared.Engine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A cleared view model lets go of everything: no coroutine left, no waiter, no further engine call. */
class MatchViewModelLifetimeTest {
    private class Cleared(val rig: Rig, val scope: CoroutineScope, val store: ViewModelStore, val vm: MatchViewModel)

    private fun make(): Cleared {
        val rig = Rig()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val store = ViewModelStore()
        val factory = viewModelFactory {
            initializer { MatchViewModel(Engine(rig.bridge), scope, Dispatchers.Unconfined, "iem", ReplayPolicy.None, rig.services, rig.repo) }
        }
        val vm = ViewModelProvider.create(store, factory)[MatchViewModel::class]
        return Cleared(rig, scope, store, vm)
    }

    @Test fun clearingStopsTheScopeAndFlushesTheSettingsFirst() {
        val c = make()
        c.vm.setDefaultBands(21)
        c.store.clear()
        assertFalse(c.scope.isActive, "the view model's scope is cancelled")
        assertEquals(21, c.rig.repo.settings.value.defaults.bands, "written before the scope went")
        c.rig.close()
    }

    @Test fun aWaiterForTheStartOfAViewModelThatNeverStartedIsReleased() {
        val c = make()
        c.vm.setConnectedDevice("""{"vid":1}""")      // waits for the start-up defaults, which never come
        c.store.clear()
        c.vm.setConnectedDevice("""{"vid":2}""")      // after clearing: nothing runs
        assertTrue(c.rig.bridge.callsOf("set_connected_device").isEmpty())
        c.rig.close()
    }

    @Test fun afterClearingNoFurtherEngineCallIsMade() {
        val c = make()
        c.vm.start()
        val before = c.rig.bridge.calls.size
        c.store.clear()
        c.vm.setBands(12); c.vm.refreshState(); c.vm.fitEq()
        assertEquals(before, c.rig.bridge.calls.size)
        c.rig.close()
    }

    @Test fun anExportStartedInTheViewModelScopeStillWritesTheFile() {
        val rig = Rig().started()
        rig.on { pick(Side.Source, app.squigmatch.shared.SearchHit(1, "A")) }
        rig.bridge.state = rig.bridge.state.copy(curves = fittedCurves())
        rig.on { refreshState() }
        var done: Boolean? = null
        rig.on { save("apo") { done = it } }
        assertEquals(true, done)
        assertEquals(1, rig.picker.saved.size)
        rig.close()
    }
}
