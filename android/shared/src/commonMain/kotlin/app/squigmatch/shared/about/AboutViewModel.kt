package app.squigmatch.shared.about

import app.squigmatch.shared.Engine
import app.squigmatch.shared.device.CatalogueStatusDto
import app.squigmatch.shared.platform.UrlOpener
import app.squigmatch.shared.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** `about_info`. */
@Serializable
data class AboutDto(
    val version: String = "",
    val licence: String = "",
    @SerialName("repo_url") val repoUrl: String = "",
    /** The address of the third-party notices. */
    val notices: String = "",
)

/** `update_check`: [message] says what came of it, a failure included. */
@Serializable
data class UpdateCheckDto(
    val current: String = "",
    val available: Boolean = false,
    val version: String = "",
    @SerialName("page_url") val pageUrl: String = "",
    val message: String = "",
    /** The releases could not be read, so nothing is known either way. */
    val failed: Boolean = false,
)

/** `update_download`: [ready] is false when it was cancelled. */
@Serializable
data class UpdateReadyDto(val ready: Boolean = false)

/** `update_progress`, in bytes. */
@Serializable
data class UpdateProgressDto(val done: Long = 0, val total: Long? = null)

/**
 * The file a release must carry to be offered to the new desktop app. It is fixed: the engine's own file name must never
 * be asked for, and the names of the Qt app's downloads belong to the Qt app.
 */
const val DESKTOP_ASSET = "SquigMatch-Desktop-Setup.exe"

private val PROJECT_PAGE = Regex("""https://github\.com/3nz0fred/squigmatch(/[A-Za-z0-9._+-]+)*/?""")

/** Whether [url] is a page of this project on GitHub: the only addresses About opens. */
fun isProjectPage(url: String): Boolean = PROJECT_PAGE.matches(url) && ".." !in url

data class AboutUi(
    val info: AboutDto? = null,
    val checking: Boolean = false,
    /** What the last check came to. */
    val message: String? = null,
    /** A newer version that can be had; the title bar tells of it. */
    val update: UpdateCheckDto? = null,
    val catalogue: CatalogueStatusDto? = null,
    val checkingDevices: Boolean = false,
    val linkError: String? = null,
    /** The update being downloaded, and how far it is. */
    val downloading: UpdateProgressDto? = null,
    /** The version whose installer was downloaded and checked. */
    val ready: String? = null,
    val updateError: String? = null,
    /** The user chose to update now: the app closes, and starts the installer as its last act. */
    val installing: Boolean = false,
    /** The update should be brought into sight: the title bar's notice was clicked, or installing failed. */
    val reveal: Boolean = false,
)

/**
 * About and updates. On its own it only ever fetches GitHub's release list and the signed device list. An installed app
 * ([installedIn]) downloads a newer version's installer when the user asks for it, and starts it when they ask for that;
 * any other copy opens the release page in the browser.
 */
class AboutViewModel(
    private val engine: Engine,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** The update channel and "check on start" are kept here. */
    val settings: SettingsRepository,
    private val urls: UrlOpener,
    initialState: AboutUi = AboutUi(),
    /** The folder this app was installed in; null for a copy that can't update itself. */
    private val installedIn: String? = null,
    private val pollMs: Long = 250,
) {
    val canInstall: Boolean get() = installedIn != null
    private val _ui = MutableStateFlow(initialState)
    val ui: StateFlow<AboutUi> = _ui.asStateFlow()

    private var checkJob: Job? = null
    private var downloadJob: Job? = null

    /** Reads what About shows. No network. */
    fun load() {
        scope.launch {
            val before = _ui.value.catalogue
            val info = attempt { engine.aboutInfo() }
            val catalogue = attempt { engine.hwCatalogueStatus() }
            _ui.update {
                // a refresh that answered in the meantime knows more than this status does
                val newer = it.catalogue !== before
                it.copy(info = info ?: it.info, catalogue = if (newer) it.catalogue else catalogue ?: it.catalogue)
            }
        }
    }

    /** Once, when the app starts: nothing at all with "Check for updates on start" off. */
    fun onStart() {
        if (!settings.settings.value.checkUpdatesOnStart) return
        check(quiet = true)
        refreshDevices(force = false)   // the engine asks at most once a day
    }

    /** [quiet]: nobody asked, so only a found update is told of. */
    fun check(quiet: Boolean = false) {
        if (checkJob?.isActive == true || downloadJob?.isActive == true) return
        val channel = settings.settings.value.updateChannel
        _ui.update { it.copy(checking = true, message = null, linkError = null, updateError = null) }
        checkJob = scope.launch {
            try {
                val res = withContext(io) { engine.updateCheck(channel, DESKTOP_ASSET) }
                _ui.update {
                    // a check that failed says nothing about what an earlier one found
                    val update = if (res.failed) it.update else res.takeIf { r -> r.available }
                    it.copy(checking = false, update = update, ready = it.ready?.takeIf { v -> v == update?.version }, message = res.message.takeIf { _ -> !quiet || res.available })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(checking = false, message = if (quiet) null else "Couldn't check for updates: ${e.message}") }
            }
        }
    }

    fun setChannel(channel: String) {
        if (channel == settings.settings.value.updateChannel) return
        // what was found, or is still being looked for, belongs to the other channel
        checkJob?.cancel()
        checkJob = null
        cancelDownload()
        settings.update { it.copy(updateChannel = channel) }
        _ui.update { it.copy(checking = false, message = null, update = null, ready = null, updateError = null) }
    }

    /** Fetches the installer of the version that was found. It is not started. */
    fun download() {
        val version = _ui.value.update?.version ?: return
        if (!canInstall || downloadJob?.isActive == true || _ui.value.ready == version) return
        val channel = settings.settings.value.updateChannel
        _ui.update { it.copy(downloading = UpdateProgressDto(), ready = null, updateError = null) }
        downloadJob = scope.launch {
            val progress = launch {
                while (true) {
                    delay(pollMs)
                    val now = attempt { engine.updateProgress() } ?: continue
                    _ui.update { if (it.downloading == null) it else it.copy(downloading = now) }
                }
            }
            var ready = false
            var error: String? = null
            try {
                ready = withContext(io) { engine.updateDownload(channel, DESKTOP_ASSET, version) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "The update could not be downloaded. Try again."
            }
            progress.cancelAndJoin()
            _ui.update {
                val still = it.update?.version == version     // another channel may have been chosen meanwhile
                it.copy(downloading = null, ready = version.takeIf { ready && still }, updateError = error.takeIf { still })
            }
        }
    }

    fun cancelDownload() {
        if (downloadJob?.isActive == true) scope.launch { attempt { engine.updateCancel() } }
    }

    /** The app now closes the way it always does ([AboutUi.installing]) and calls [install] at the very end. */
    fun restartAndUpdate() {
        if (_ui.value.ready != null && canInstall) _ui.update { it.copy(installing = true, updateError = null) }
    }

    /** The user kept the app open, or closed it over a running write: nothing is installed. */
    fun forgetInstall() = _ui.update { it.copy(installing = false) }

    /** Blocks. Starts the installer, which waits until this app has closed. False: it wasn't started, and [ui] says why. */
    fun install(): Boolean = try {
        engine.updateInstall(checkNotNull(installedIn))
        true
    } catch (e: Exception) {
        // a changed file was deleted, and a restarted engine has forgotten it: downloading again is always possible
        _ui.update { it.copy(installing = false, ready = null, updateError = e.message ?: "The installer could not be started. Nothing was changed.", reveal = true) }
        false
    }

    /** The title bar's notice: an installed app shows the update in Settings, any other opens its page. */
    fun showUpdate() {
        if (canInstall) _ui.update { it.copy(reveal = true) } else openUpdate()
    }

    fun setCheckOnStart(on: Boolean) = settings.update { it.copy(checkUpdatesOnStart = on) }

    fun checkDevices() = refreshDevices(force = true)

    private fun refreshDevices(force: Boolean) {
        if (_ui.value.checkingDevices) return
        _ui.update { it.copy(checkingDevices = true) }
        scope.launch {
            val status = attempt { engine.hwCatalogueRefresh(force) }
            _ui.update {
                val failed = if (force && status == null) (it.catalogue ?: CatalogueStatusDto()).copy(error = "Could not check for new devices.") else null
                it.copy(checkingDevices = false, catalogue = status ?: failed ?: it.catalogue)
            }
        }
    }

    /** False when the browser could not be opened; [AboutUi.linkError] then says so. */
    fun openUpdate(): Boolean = open(_ui.value.update?.pageUrl)
    fun openProject(): Boolean = open(_ui.value.info?.repoUrl)
    fun openNotices(): Boolean = open(_ui.value.info?.notices)

    /** Settings was closed: what it said about a page has been read. */
    fun dismissLinkError() = _ui.update { it.copy(linkError = null, reveal = false) }

    private fun open(url: String?): Boolean {
        val ok = url != null && isProjectPage(url) && urls.open(url)
        _ui.update { it.copy(linkError = if (ok) null else "Couldn't open the page. SquigMatch is at github.com/3nz0fred/squigmatch.") }
        return ok
    }

    private suspend fun <T> attempt(call: () -> T): T? = try {
        withContext(io) { call() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}
