package app.squigmatch.shared.ui.theme

import app.squigmatch.shared.readBundledText
import app.squigmatch.shared.settings.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Holds [ThemeState] and saves changes. Presets come from the shared themes.json (on Android call initBundledAssets
 * first). [fallbackId] is the theme chosen instead of one of the user's that is deleted.
 */
class ThemeController(
    private val store: ThemeStore,
    private val settings: SettingsRepository,
    val fallbackId: String = "default",
) {
    private val _state: MutableStateFlow<ThemeState>
    val state: StateFlow<ThemeState> get() = _state.asStateFlow()

    init {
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
        reload()   // read it again before changing anything
        if (store.unread) return false
        val next = change(_state.value.custom) ?: return false
        if (!store.save(next)) {
            _state.value = _state.value.copy(message = "The theme could not be saved.")
            return false
        }
        _state.value = _state.value.copy(custom = next, message = null)
        return true
    }

    /** Reads the themes file again if the last read of it failed; true when it has now been read. */
    fun reload(): Boolean {
        if (!store.unread) return false
        val stored = store.load()
        _state.value = _state.value.copy(custom = stored.themes, message = stored.message)
        return !store.unread
    }

    /**
     * [ThemeLibrary.saveAs], saved to disk; a saved choice of that name in other capitals follows the new spelling. Without
     * [replace] a theme of that name is kept and the save refused: the user was not told it would be replaced.
     */
    fun saveAs(name: String, spec: ThemeSpec, level: Int? = null, replace: Boolean): Boolean {
        val n = ThemeLibrary.clean(name)
        val saved = update { if (!replace && ThemeLibrary.nameTaken(it, n)) null else ThemeLibrary.saveAs(it, n, spec, level) }
        if (saved) {
            val chosen = settings.settings.value.themeId
            if (chosen.startsWith(CUSTOM_PREFIX) && chosen.removePrefix(CUSTOM_PREFIX).equals(n, ignoreCase = true)) {
                settings.update { it.copy(themeId = CUSTOM_PREFIX + n, themeChosen = true) }
            }
        }
        return saved
    }

    /** Saves a copy of [spec] under a free name made from [base], taken from the list as it is on disk now; null if not saved. */
    fun duplicate(base: String, spec: ThemeSpec, level: Int? = null): String? {
        var name = ""
        val saved = update { name = ThemeLibrary.duplicateName(it, base); ThemeLibrary.saveAs(it, name, spec, level) }
        return name.takeIf { saved }
    }

    /** Renames a theme of the user's; a saved choice of it follows the new name. */
    fun rename(from: String, to: String): Boolean =
        update { ThemeLibrary.rename(it, from, to) }.also { if (it) follow(from, CUSTOM_PREFIX + ThemeLibrary.clean(to)) }

    /** Deletes a theme of the user's; a saved choice of it becomes [fallbackId]. */
    fun delete(name: String): Boolean = update { ThemeLibrary.delete(it, name) }.also { if (it) follow(name, fallbackId) }

    private fun follow(name: String, id: String) {
        if (settings.settings.value.themeId == CUSTOM_PREFIX + name) settings.update { it.copy(themeId = id, themeChosen = true) }
    }

    fun dismissMessage() { _state.value = _state.value.copy(message = null) }
}
