package app.squigmatch.android.device

import app.squigmatch.shared.device.SharedDeviceOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A write or restore that stopped part way (or whose result is unknown), with what its dialog and Undo need. */
data class KeptProblem(val outcome: SharedDeviceOutcome, val ids: Pair<Int, Int>?, val undo: UndoEntry?)

/**
 * What outlives a screen: writes and restores run in [scope], so finishing the activity doesn't stop one half way,
 * one [lock] keeps the next screen's conversations behind it, and a part written result waits in [kept].
 */
class DeviceOps(val scope: CoroutineScope) {
    val lock = Mutex()

    /** "key/slot" of slots left part way: what a restore finds in one is only the half. */
    val partSlots = mutableSetOf<String>()

    private val _kept = MutableStateFlow<KeptProblem?>(null)
    val kept: StateFlow<KeptProblem?> = _kept.asStateFlow()

    fun keep(problem: KeptProblem) {
        _kept.value = problem
    }

    fun taken() {
        _kept.value = null
    }

    fun launchExclusive(block: suspend () -> Unit) = scope.launch { lock.withLock { block() } }

    companion object {
        /** The app's own. */
        val app by lazy { DeviceOps(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)) }
    }
}
