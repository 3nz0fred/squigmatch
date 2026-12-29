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
)

/**
 * About and the update check. Nothing is ever downloaded but GitHub's release list and the signed device list; a newer
 * version is only told of, and its release page opened in the browser.
 */
class AboutViewModel(
    private val engine: Engine,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** The update channel and "check on start" are kept here. */
    val settings: SettingsRepository,
    private val urls: UrlOpener,
    initialState: AboutUi = AboutUi(),
) {
    private val _ui = MutableStateFlow(initialState)
    val ui: StateFlow<AboutUi> = _ui.asStateFlow()

    private var checkJob: Job? = null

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
        if (checkJob?.isActive == true) return
        val channel = settings.settings.value.updateChannel
        _ui.update { it.copy(checking = true, message = null, linkError = null) }
        checkJob = scope.launch {
            try {
                val res = withContext(io) { engine.updateCheck(channel, DESKTOP_ASSET) }
                _ui.update {
                    // a check that failed says nothing about what an earlier one found
                    val update = if (res.failed) it.update else res.takeIf { r -> r.available }
                    it.copy(checking = false, update = update, message = res.message.takeIf { _ -> !quiet || res.available })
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
        settings.update { it.copy(updateChannel = channel) }
        _ui.update { it.copy(checking = false, message = null, update = null) }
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
    fun dismissLinkError() = _ui.update { it.copy(linkError = null) }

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
