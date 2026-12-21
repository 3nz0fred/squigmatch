package app.squigmatch.android.compare

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.squigmatch.android.AndroidEngine
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.compare.COMPARE_CAP
import app.squigmatch.shared.compare.SharedCompareViewModel
import kotlinx.coroutines.Dispatchers

/**
 * Hosts the shared [SharedCompareViewModel] for the lifetime of the Android app.
 * Lazily obtains [AndroidEngine] on the IO dispatcher so instantiation never blocks the main thread.
 */
class SharedCompareHolder(app: Application) : AndroidViewModel(app) {
    private val lazyBridge = object : EngineBridge {
        override fun call(fn: String, args: List<Any?>): String = AndroidEngine.get(app).call(fn, *args.toTypedArray())
    }
    val vm: SharedCompareViewModel = SharedCompareViewModel(
        engine = Engine(lazyBridge),
        scope = viewModelScope,
        ioDispatcher = Dispatchers.IO,
        cap = COMPARE_CAP,
    )
}
