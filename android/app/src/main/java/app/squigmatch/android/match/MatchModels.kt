package app.squigmatch.android.match

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import app.squigmatch.android.AndroidEngine
import app.squigmatch.android.platform.SwitchingServices
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.ReplayPolicy
import app.squigmatch.shared.settings.appSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** The two Match view models (IEM and headphone), kept for the life of the Activity's ViewModelStore. */
class MatchModels(val iem: MatchViewModel, val headphones: MatchViewModel) {
    fun of(kind: String): MatchViewModel = if (kind == "headphone") headphones else iem

    companion object {
        /**
         * Android has one engine in process (Chaquopy: no restart, so [ReplayPolicy.None]: nothing is recorded and no replay
         * code runs), one settings repository ([app.squigmatch.android.platform.AndroidSettingsFiles.of]'s, shared with MainViewModel
         * and DeviceViewModel) and the services of the Activity on screen ([SwitchingServices]). The engine starts on its first
         * call, which the view model makes off the main thread.
         */
        fun of(owner: ViewModelStoreOwner, app: Application): MatchModels = MatchModels(
            ViewModelProvider(owner, factory(app, "iem"))["match-iem", MatchViewModel::class.java],
            ViewModelProvider(owner, factory(app, "headphone"))["match-headphone", MatchViewModel::class.java],
        )

        private fun factory(app: Application, kind: String) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                val services = SwitchingServices.of(app).services
                return MatchViewModel(
                    engine = AndroidEngine.lazy(app),
                    uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
                    io = Dispatchers.IO,
                    kind = kind,
                    replay = ReplayPolicy.None,
                    services = services,
                    settings = services.settings.appSettings(),
                ) as T
            }
        }
    }
}
