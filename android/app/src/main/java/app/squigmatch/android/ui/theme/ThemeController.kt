package app.squigmatch.android.ui.theme

import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeSpecs
import app.squigmatch.shared.ui.theme.ThemeState
import app.squigmatch.shared.ui.theme.ThemeStore

import android.app.Application
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import app.squigmatch.shared.initBundledAssets
import app.squigmatch.shared.readBundledText

/** Holds [ThemeState] and saves changes. Presets come from the shared themes.json packed into the app's assets. */
class ThemeController(app: Application) {
    private val store = ThemeStore(File(app.filesDir, "themes.json"))
    private val _state: MutableStateFlow<ThemeState>
    val state: StateFlow<ThemeState> get() = _state.asStateFlow()

    init {
        initBundledAssets(app)
        val presets = try {
            ThemeSpecs.presets(readBundledText("themes.json"))
        } catch (e: Exception) {
            emptyList()
        }
        val stored = store.load()
        _state = MutableStateFlow(ThemeState(presets, stored.themes, stored.message))
    }

    /** Applies [change] to the user's themes and saves them; false when it was refused or the disk failed. */
    fun update(change: (List<ThemeSpec>) -> List<ThemeSpec>?): Boolean {
        val next = change(_state.value.custom) ?: return false
        if (!store.save(next)) {
            _state.value = _state.value.copy(message = "The theme could not be saved.")
            return false
        }
        _state.value = _state.value.copy(custom = next, message = null)
        return true
    }

    fun dismissMessage() { _state.value = _state.value.copy(message = null) }
}
