package app.squigmatch.android.presets

import app.squigmatch.android.AndroidEngine
import app.squigmatch.android.presetsList
import app.squigmatch.android.presetsDuplicate
import app.squigmatch.android.onlineSearch
import app.squigmatch.android.onlinePreview
import app.squigmatch.android.onlineOpen

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.squigmatch.android.Engine
import app.squigmatch.android.EqDocument
import app.squigmatch.android.ExportedFile
import app.squigmatch.android.OnlineResultDto
import app.squigmatch.android.PresetDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The three tabs of the preset library. */
enum class PresetTab(val label: String) {
    Library("My Library"),
    Favourites("Favourites"),
    Online("Discover online"),
}

/**
 * The preset open in the detail sheet. A Discover result has [online] set and its [preset] is a preview (not
 * saved, so [inLibrary] is false) until the user saves it. [busy] while the preview loads. Library actions
 * (favourite, rename, duplicate, delete) only apply when [inLibrary].
 */
data class PresetDetail(
    val preset: PresetDto? = null,
    val online: OnlineResultDto? = null,
    val busy: Boolean = false,
    val inLibrary: Boolean = false,
)

/** What the preset library screen shows. [library] is every preset in My Library (for the count). */
data class PresetsUi(
    val tab: PresetTab = PresetTab.Library,
    val query: String = "",
    val source: String = "all",
    val kind: String? = null,
    val library: List<PresetDto> = emptyList(),
    val items: List<PresetDto> = emptyList(),
    val results: List<OnlineResultDto> = emptyList(),
    val searchedQuery: String? = null,
    val loading: Boolean = false,
    val progress: String = "",
    val detail: PresetDetail? = null,
    /** What the last import with warnings reported; shown in a dialog until dismissed. */
    val importReport: ImportReport? = null,
    val message: String? = null,
)

/**
 * The preset library's state. My Library and Favourites search as you type (debounced); Discover online
 * searches when the user presses Search (or the keyboard's search key), because the first search downloads
 * the indexes. Engine calls run on [Dispatchers.IO]; failures become a one-off [PresetsUi.message].
 */
class PresetsViewModel(app: Application) : AndroidViewModel(app) {
    private val _ui = MutableStateFlow(PresetsUi())
    val ui: StateFlow<PresetsUi> = _ui.asStateFlow()

    private var localJob: Job? = null
    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            refreshCount()
            refreshLocal()
        }
    }

    // ------------------------------------------------------------------ tabs and search

    fun setTab(tab: PresetTab) {
        if (tab == _ui.value.tab) return
        _ui.update { it.copy(tab = tab) }
        if (tab != PresetTab.Online) viewModelScope.launch { refreshLocal() }
    }

    /** The search box. My Library and Favourites follow it after a short pause; Discover waits for Search. */
    fun setQuery(text: String) {
        _ui.update { it.copy(query = text) }
        if (_ui.value.tab == PresetTab.Online) return
        localJob?.cancel()
        localJob = viewModelScope.launch {
            delay(DEBOUNCE_MS)
            refreshLocal()
        }
    }

    fun setSource(source: String) {
        _ui.update { it.copy(source = source) }
        if (_ui.value.searchedQuery != null) search()
    }

    /** The kind chips (All, IEMs, Headphones): they narrow the library tabs and the Discover results. */
    fun setKind(kind: String?) {
        _ui.update { it.copy(kind = kind) }
        if (_ui.value.tab == PresetTab.Online) {
            if (_ui.value.searchedQuery != null) search()
        } else {
            viewModelScope.launch { refreshLocal() }
        }
    }

    /** Searches AutoEQ and OPRA for the query. The first search downloads their indexes; progress is polled. */
    fun search() {
        val s = _ui.value
        val query = s.query.trim()
        onlineQueryProblem(query)?.let { return say(it) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _ui.update { it.copy(loading = true, progress = "Searching…", searchedQuery = query) }
            val poll = launch {
                while (isActive) {
                    val text = io(report = false) { it.onlineProgress() }
                    if (!text.isNullOrBlank()) _ui.update { it.copy(progress = text) }
                    delay(PROGRESS_MS)
                }
            }
            val results = io { it.onlineSearch(query, s.source, s.kind) }
            poll.cancel()
            _ui.update { it.copy(loading = false, progress = "", results = results ?: emptyList()) }
        }
    }

    // ------------------------------------------------------------------ detail

    fun openDetail(preset: PresetDto) = _ui.update { it.copy(detail = PresetDetail(preset = preset, inLibrary = true)) }

    fun closeDetail() = _ui.update { it.copy(detail = null) }

    /** Shows a Discover result's preview. Nothing is saved: My Library is only touched by [saveOnline]. */
    fun openOnline(result: OnlineResultDto) {
        _ui.update { it.copy(detail = PresetDetail(online = result, busy = true)) }
        viewModelScope.launch {
            val preview = io { it.onlinePreview(result.raw) }
            _ui.update { s ->
                val detail = s.detail
                if (detail?.online?.raw != result.raw) s
                else s.copy(detail = PresetDetail(preset = preview, online = result, busy = false))
            }
        }
    }

    /** Copies the previewed result into My Library; the detail then shows the saved preset with library actions. */
    fun saveOnline() {
        val detail = _ui.value.detail ?: return
        val result = detail.online ?: return
        viewModelScope.launch {
            val saved = io { it.onlineOpen(result.raw) } ?: return@launch
            refreshCount()
            refreshLocal()
            _ui.update { s ->
                val current = s.detail
                if (current?.online?.raw != result.raw) s
                else s.copy(detail = PresetDetail(preset = saved, inLibrary = true))
            }
            say("Saved ${saved.name} to My Library.")
        }
    }

    /**
     * Opens the detail's preset in the editor. A Discover preview is saved first (so the editor loads the
     * library copy, and [onReady] is told so); a library preset loads as it is.
     */
    fun openInEditor(onReady: (PresetDto, savedCopy: Boolean) -> Unit) {
        val detail = _ui.value.detail ?: return
        val preset = detail.preset ?: return
        if (detail.inLibrary) {
            onReady(preset, false)
            return
        }
        val result = detail.online ?: return
        viewModelScope.launch {
            val saved = io { it.onlineOpen(result.raw) } ?: return@launch
            refreshCount()
            refreshLocal()
            onReady(saved, true)
        }
    }

    // ------------------------------------------------------------------ changes to My Library

    fun favourite(preset: PresetDto, on: Boolean) = change(message = null) { it.presetsFavourite(preset.idArg, on) }

    fun rename(preset: PresetDto, name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        change("Renamed to $clean.") { it.presetsRename(preset.idArg, clean) }
    }

    fun duplicate(preset: PresetDto) = change("Duplicated ${preset.name}.") { it.presetsDuplicate(preset.idArg) }

    fun delete(preset: PresetDto) {
        closeDetail()
        change("Deleted ${preset.name}.") { it.presetsDelete(preset.idArg) }
    }

    /**
     * Reads [text] (a `.json` library or an Equalizer APO / AutoEQ `.txt`) into My Library. The result is shown
     * as an [ImportReport]: how many were added or skipped, and the lines the engine could not use.
     */
    fun importFile(name: String, text: String) {
        val isLibrary = name.endsWith(".json", ignoreCase = true)
        viewModelScope.launch {
            val report = io {
                if (isLibrary) {
                    val r = it.presetsImportAll(text)
                    libraryImportReport(r.added, r.skipped, r.warnings)
                } else {
                    val r = it.presetsImportTextResult(importName(name), text)
                    textImportReport(r.preset.name, r.warnings)
                }
            } ?: return@launch
            refreshCount()
            refreshLocal()
            // A clean import is one line in the snackbar; anything the engine skipped gets a dialog.
            if (report.warnings.isEmpty()) say(report.headline) else _ui.update { it.copy(importReport = report) }
        }
    }

    fun dismissImportReport() = _ui.update { it.copy(importReport = null) }

    /** Runs a library change, then reloads the lists and keeps the open detail in step with the library. */
    private fun change(message: String?, block: (Engine) -> Unit) {
        viewModelScope.launch {
            io { block(it) } ?: return@launch
            refreshCount()
            refreshLocal()
            reselectDetail()
            if (message != null) say(message)
        }
    }

    // ------------------------------------------------------------------ export

    /**
     * The library as one `.json` file: [which] "all" (every preset) or "favourites" (the starred ones). Null,
     * with a message, when that failed or there is nothing to export.
     */
    suspend fun exportLibrary(which: String = "all"): ExportedFile? {
        if (which == "favourites" && _ui.value.library.none { it.favourite }) {
            say("No favourites yet. Use the star on a preset to add it here.")
            return null
        }
        return io { it.presetsExportAll(which) }
    }

    /**
     * A preset's EQ as text in [format] ("apo", "autoeq" or "wavelet"), in a file named after the preset the way
     * the PC names it. It goes through the EQ export, so a preview that is not in the library can be exported too.
     */
    suspend fun exportPreset(preset: PresetDto, format: String): ExportedFile? {
        val eqJson = Engine.json.encodeToString(EqDocument.serializer(), preset.eq)
        return io { it.eqExportNamed(eqJson, preset.name, format) }
    }

    // ------------------------------------------------------------------ messages

    fun say(text: String) = _ui.update { it.copy(message = text) }

    fun consumeMessage() = _ui.update { it.copy(message = null) }

    // ------------------------------------------------------------------ plumbing

    private suspend fun refreshCount() {
        val all = io { it.presetsList("all", "") } ?: return
        _ui.update { it.copy(library = all) }
    }

    /** The lists for My Library or Favourites with the current search text. */
    private suspend fun refreshLocal() {
        val s = _ui.value
        if (s.tab == PresetTab.Online) return
        val filter = if (s.tab == PresetTab.Favourites) "favourites" else "all"
        val items = io { it.presetsList(filter, s.query.trim()) } ?: return
        // Only apply it if the tab, search text and kind are still the ones it was asked for.
        _ui.update { now ->
            if (now.tab == s.tab && now.query == s.query) now.copy(items = items.ofKind(now.kind)) else now
        }
    }

    /** Points an open library preset at its fresh copy (or closes the detail when that preset is gone). */
    private fun reselectDetail() = _ui.update { s ->
        val detail = s.detail ?: return@update s
        if (!detail.inLibrary) return@update s
        val preset = detail.preset ?: return@update s
        val fresh = s.library.firstOrNull { it.key == preset.key }
        if (fresh == null) s.copy(detail = null) else s.copy(detail = detail.copy(preset = fresh))
    }

    /** Runs an engine call on the IO dispatcher; a failure becomes the message (unless [report] is false). */
    private suspend fun <T> io(report: Boolean = true, block: (Engine) -> T): T? = withContext(Dispatchers.IO) {
        try {
            block(AndroidEngine.get(getApplication()))
        } catch (e: Exception) {
            if (report) say(e.message ?: "Something went wrong.")
            null
        }
    }

    private companion object {
        const val DEBOUNCE_MS = 250L
        const val PROGRESS_MS = 300L
    }
}
