package app.squigmatch.android

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.res.Configuration
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.squigmatch.android.ui.SettingsRepository
import app.squigmatch.android.ui.theme.StyleAssets
import app.squigmatch.android.ui.theme.androidThemeController
import app.squigmatch.android.update.UpdateVerificationException
import app.squigmatch.android.update.Updater
import app.squigmatch.shared.device.CatalogueStatusDto
import app.squigmatch.shared.settings.AppSettings
import app.squigmatch.shared.ui.theme.StyleSpecs
import app.squigmatch.shared.ui.theme.fallbackThemeIdIfUnreadable
import app.squigmatch.shared.update.Release
import app.squigmatch.shared.update.UpdateCheck
import app.squigmatch.shared.update.isNewer
import app.squigmatch.shared.update.pickRelease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the app-wide screens show: updates and their install steps, and one error shown once as a snackbar. */
data class UiState(
    val error: String? = null,                      // shown once as a snackbar
    val updateCheck: UpdateCheck = UpdateCheck.Idle,
    val startupUpdate: Release? = null,             // found when the app started; shown once as a snackbar
    val needsInstallPermission: Boolean = false,    // Android must allow installs before the update can run
    val installPending: Boolean = false,            // waiting for that permission, then download
    val downloading: Boolean = false,
    val downloadProgress: Float? = null,            // 0..1, null while the size is unknown
)

/** The "Supported devices" row of Settings. */
data class CatalogueUi(val status: CatalogueStatusDto? = null, val checking: Boolean = false)

/**
 * What the screens other than Match need: the app's own settings (theme, style, update channel), the colour themes, the
 * supported-devices list and the update check and install. Match, with its profiles and start-up defaults, is the shared
 * [app.squigmatch.shared.match.MatchViewModel] (one per kind). Blocking calls run on [Dispatchers.IO].
 */
class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = SettingsRepository(app)
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** The app's own settings (theme, defaults, profiles, updates), saved between launches. */
    val settings: StateFlow<AppSettings> = repo.settings

    /** Colour themes: the built-in presets and the user's own saved ones. */
    val themes = androidThemeController(app, repo)

    /** The shared Glass values (styles.json), read once; null when missing or broken, which leaves Glass unavailable. */
    val glassValues = StyleAssets.load(app)

    private val _catalogue = MutableStateFlow(CatalogueUi())
    /** The device list shown in Settings (loaded when Settings asks for it). */
    val catalogue: StateFlow<CatalogueUi> = _catalogue.asStateFlow()

    init {
        val current = repo.settings.value
        if (resolveFallback(current) != current) repo.update(::resolveFallback)
        if (repo.settings.value.checkUpdatesOnStart) checkForUpdates(startup = true)
    }

    fun loadCatalogue() {
        viewModelScope.launch {
            ioOrNull { AndroidEngine.get(getApplication()).hwCatalogueStatus() }?.let { s -> _catalogue.update { it.copy(status = s) } }
        }
    }

    fun checkCatalogue() {
        if (_catalogue.value.checking) return
        _catalogue.update { it.copy(checking = true) }
        viewModelScope.launch {
            val s = ioOrNull { AndroidEngine.get(getApplication()).hwCatalogueRefresh(true) }
            _catalogue.update { it.copy(checking = false, status = s ?: it.status) }
        }
    }

    /** An engine call off the main thread; null when it failed (the Settings row keeps what it showed). */
    private suspend fun <T> ioOrNull(block: () -> T): T? = withContext(Dispatchers.IO) { try { block() } catch (e: Exception) { null } }

    // ------------------------------------------------------------------ app settings (saved on this device)
    private fun isSystemDarkNow(): Boolean {
        val uiMode = getApplication<Application>().resources.configuration.uiMode
        return (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    private fun resolveFallback(s: AppSettings): AppSettings {
        val isGlass = s.style == StyleSpecs.GLASS && glassValues != null
        val nextId = fallbackThemeIdIfUnreadable(
            themeId = s.themeId,
            themes = themes.state.value,
            isGlass = isGlass,
            appTheme = s.theme,
            systemDark = isSystemDarkNow(),
            glass = if (isGlass) glassValues else null,
        )
        return if (nextId == s.themeId) s else s.copy(themeId = nextId)
    }

    fun setTheme(theme: String) = repo.update { s -> resolveFallback(s.copy(theme = theme)) }
    fun setStyle(name: String) = repo.update { s -> resolveFallback(s.withStyle(name)) }
    fun setDynamicColour(on: Boolean) = repo.update { s -> s.copy(dynamicColour = on) }

    /** Chooses a colour theme. Picking any colour theme (including Slate) turns wallpaper colours off. */
    fun setThemeId(id: String) = repo.update { s -> s.copy(themeId = id, dynamicColour = false) }
    fun setUpdateChannel(channel: String) = repo.update { s -> s.copy(updateChannel = channel) }
    fun setCheckUpdatesOnStart(on: Boolean) = repo.update { s -> s.copy(checkUpdatesOnStart = on) }

    // ------------------------------------------------------------------ updates
    /** Asks GitHub for the newest release on the chosen channel. [startup] offers it as a snackbar if newer. */
    fun checkForUpdates(startup: Boolean = false) {
        if (_state.value.updateCheck is UpdateCheck.Checking) return
        val app = getApplication<Application>()
        viewModelScope.launch {
            _state.update { it.copy(updateCheck = UpdateCheck.Checking) }
            val channel = repo.settings.value.updateChannel
            val installed = Updater.installedVersion(app)
            val result = withContext(Dispatchers.IO) {
                try {
                    val pick = pickRelease(Updater.fetchReleases(), channel)
                    when {
                        pick == null -> UpdateCheck.Failed("No releases found for the $channel channel.")
                        isNewer(pick, installed) -> UpdateCheck.Available(pick)
                        else -> UpdateCheck.Current(installed)
                    }
                } catch (e: Exception) {
                    UpdateCheck.Failed("Couldn't check for updates. Check your connection and try again.")
                }
            }
            _state.update { s ->
                s.copy(
                    updateCheck = result,
                    startupUpdate = if (startup && result is UpdateCheck.Available) result.release else s.startupUpdate,
                )
            }
        }
    }

    fun startupUpdateSeen() = _state.update { it.copy(startupUpdate = null) }

    /** "Update now": downloads the offered APK and hands it to the installer. */
    fun installUpdate() {
        val release = (_state.value.updateCheck as? UpdateCheck.Available)?.release ?: return
        if (!Updater.canInstallPackages(getApplication())) {
            _state.update { it.copy(needsInstallPermission = true) }
            return
        }
        downloadAndInstall(release)
    }

    /** The user agreed to be sent to the install-permission page. */
    fun confirmInstallPermission() = _state.update { it.copy(needsInstallPermission = false, installPending = true) }

    fun cancelInstallPermission() = _state.update { it.copy(needsInstallPermission = false) }

    /** Back from that page: carries on with the update if the permission is now on. */
    fun resumeUpdate() {
        if (!_state.value.installPending || !Updater.canInstallPackages(getApplication())) return
        val release = (_state.value.updateCheck as? UpdateCheck.Available)?.release
        _state.update { it.copy(installPending = false) }
        if (release != null) downloadAndInstall(release)
    }

    private fun downloadAndInstall(release: Release) {
        if (_state.value.downloading) return
        val app = getApplication<Application>()
        viewModelScope.launch {
            _state.update { it.copy(downloading = true, downloadProgress = null) }
            var refused: String? = null
            val apk = withContext(Dispatchers.IO) {
                try {
                    Updater.download(app, release, { sums, sig, name -> AndroidEngine.get(app).updateExpectedSha256(sums, sig, name) }) { p ->
                        _state.update { it.copy(downloadProgress = p) }
                    }
                } catch (e: UpdateVerificationException) {
                    refused = e.message
                    null
                } catch (e: Exception) {
                    null
                }
            }
            _state.update { it.copy(downloading = false, downloadProgress = null) }
            if (apk == null) {
                val message = refused ?: "The update didn't download. Check your connection and try again."
                _state.update { it.copy(error = message) }
                return@launch
            }
            try {
                Updater.install(app, apk)
            } catch (e: ActivityNotFoundException) {
                _state.update { it.copy(error = "Couldn't open the installer.") }
            }
        }
    }

    fun errorShown() = _state.update { it.copy(error = null) }
}
