package app.squigmatch.shared.presets

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.ExportedFile
import app.squigmatch.shared.OnlineResultDto
import app.squigmatch.shared.PresetDto
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SharedPresetTab(val label: String) {
    Library("My Library"),
    Favourites("Favourites"),
    Online("Discover online"),
}

data class SharedPresetsUi(
    val tab: SharedPresetTab = SharedPresetTab.Library,
    val query: String = "",
    val source: String = "all",
    val kind: String? = null,
    val library: List<PresetDto> = emptyList(),
    val items: List<PresetDto> = emptyList(),
    val results: List<OnlineResultDto> = emptyList(),
    val searchedQuery: String? = null,
    val selectedPreset: PresetDto? = null,
    val selectedOnline: OnlineResultDto? = null,
    val previewInLibrary: Boolean = true,
    val loading: Boolean = false,
    val progress: String = "",
    val message: String? = null,
    val error: String? = null,
    val renameOpen: Boolean = false,
    val deleteConfirmOpen: Boolean = false,
)

class SharedPresetsViewModel(
    private val engine: Engine,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    initialState: SharedPresetsUi = SharedPresetsUi(),
) {
    private val _ui = MutableStateFlow(initialState)
    val ui: StateFlow<SharedPresetsUi> = _ui.asStateFlow()

    private var localJob: Job? = null
    private var searchJob: Job? = null
    private var previewJob: Job? = null

    fun load() {
        scope.launch { refreshLocal() }
    }

    fun setTab(tab: SharedPresetTab) {
        if (tab == _ui.value.tab) return
        previewJob?.cancel()
        _ui.update { it.copy(tab = tab, error = null) }
        if (tab != SharedPresetTab.Online) {
            scope.launch { refreshLocal() }
        }
    }

    fun setQuery(text: String) {
        _ui.update { it.copy(query = text) }
        if (_ui.value.tab == SharedPresetTab.Online) return
        localJob?.cancel()
        localJob = scope.launch {
            delay(180)
            refreshLocal()
        }
    }

    fun setSource(source: String) {
        _ui.update { it.copy(source = source) }
    }

    fun setKind(kind: String?) {
        _ui.update { it.copy(kind = kind) }
    }

    fun searchOnline() {
        val st = _ui.value
        val q = st.query.trim()
        if (q.isEmpty()) return
        searchJob?.cancel()
        searchJob = scope.launch {
            _ui.update { it.copy(loading = true, error = null, searchedQuery = q, progress = "Searching online…") }
            try {
                val res = withContext(io) { engine.onlineSearch(q, st.source, st.kind) }
                _ui.update { it.copy(loading = false, progress = "", results = res, selectedOnline = res.firstOrNull(), selectedPreset = null, previewInLibrary = false) }
            } catch (e: Exception) {
                _ui.update { it.copy(loading = false, progress = "", error = e.message ?: "Online search failed.") }
            }
        }
    }

    fun selectLocal(preset: PresetDto) {
        previewJob?.cancel()
        _ui.update { it.copy(selectedPreset = preset, selectedOnline = null, previewInLibrary = true, loading = false) }
    }

    fun selectOnline(item: OnlineResultDto) {
        previewJob?.cancel()
        _ui.update { it.copy(selectedOnline = item, selectedPreset = null, previewInLibrary = false, loading = true, error = null) }
        previewJob = scope.launch {
            try {
                val preview = withContext(io) { engine.onlinePreview(item.raw) }
                _ui.update { st ->
                    if (st.selectedOnline?.raw == item.raw) st.copy(loading = false, selectedPreset = preview, previewInLibrary = false)
                    else st.copy(loading = false)
                }
            } catch (e: Exception) {
                _ui.update { st ->
                    if (st.selectedOnline?.raw == item.raw) st.copy(loading = false, error = e.message ?: "Couldn't preview preset.")
                    else st
                }
            }
        }
    }

    fun saveOnlineToLibrary(item: OnlineResultDto) {
        scope.launch {
            try {
                val saved = withContext(io) { engine.onlineOpen(item.raw) }
                _ui.update { it.copy(selectedPreset = saved, previewInLibrary = true, message = "Saved \u201c${saved.name}\u201d to My Library.") }
                refreshLocal()
            } catch (e: Exception) {
                _ui.update { it.copy(error = e.message ?: "Couldn't save preset.") }
            }
        }
    }

    fun saveFromFit(kind: String, name: String, presetKind: String, onResult: ((Boolean, String) -> Unit)? = null) {
        scope.launch {
            try {
                val saved = withContext(io) {
                    val doc = engine.eqFromFit(kind)
                    val json = Engine.json.encodeToString(EqDocument.serializer(), doc)
                    engine.presetsSave(name, json, presetKind)
                }
                val msg = "Saved \u201c${saved.name}\u201d to My Library."
                _ui.update { it.copy(selectedPreset = saved, previewInLibrary = true, message = msg) }
                onResult?.invoke(true, msg)
                refreshLocal()
            } catch (e: Exception) {
                val err = e.message ?: "Couldn't save preset."
                _ui.update { it.copy(error = err) }
                onResult?.invoke(false, err)
            }
        }
    }

    fun toggleFavourite(preset: PresetDto) {
        scope.launch {
            try {
                withContext(io) { engine.presetsFavourite(preset.idArg, !preset.favourite) }
                refreshLocal()
                _ui.update { st ->
                    val updated = st.selectedPreset?.let { if (it.key == preset.key) it.copy(favourite = !preset.favourite) else it }
                    st.copy(selectedPreset = updated)
                }
            } catch (e: Exception) {
                _ui.update { it.copy(error = e.message ?: "Couldn't update favourite.") }
            }
        }
    }

    fun duplicate(preset: PresetDto) {
        scope.launch {
            try {
                val copy = withContext(io) { engine.presetsDuplicate(preset.idArg) }
                _ui.update { it.copy(selectedPreset = copy, message = "Duplicated as \u201c${copy.name}\u201d.") }
                refreshLocal()
            } catch (e: Exception) {
                _ui.update { it.copy(error = e.message ?: "Couldn't duplicate preset.") }
            }
        }
    }

    fun openRename() = _ui.update { it.copy(renameOpen = true) }
    fun dismissRename() = _ui.update { it.copy(renameOpen = false) }

    fun renameSelected(newName: String) {
        val preset = _ui.value.selectedPreset ?: return
        val clean = newName.trim()
        if (clean.isEmpty()) return
        _ui.update { it.copy(renameOpen = false) }
        scope.launch {
            try {
                withContext(io) { engine.presetsRename(preset.idArg, clean) }
                _ui.update { st ->
                    val updated = st.selectedPreset?.let { if (it.key == preset.key) it.copy(name = clean) else it }
                    st.copy(selectedPreset = updated, message = "Renamed to \u201c$clean\u201d.")
                }
                refreshLocal()
            } catch (e: Exception) {
                _ui.update { it.copy(error = e.message ?: "Couldn't rename preset.") }
            }
        }
    }

    fun openDelete() = _ui.update { it.copy(deleteConfirmOpen = true) }
    fun dismissDelete() = _ui.update { it.copy(deleteConfirmOpen = false) }

    fun deleteSelected() {
        val preset = _ui.value.selectedPreset ?: return
        _ui.update { it.copy(deleteConfirmOpen = false) }
        scope.launch {
            try {
                withContext(io) { engine.presetsDelete(preset.idArg) }
                _ui.update { it.copy(selectedPreset = null, message = "Deleted \u201c${preset.name}\u201d.") }
                refreshLocal()
            } catch (e: Exception) {
                _ui.update { it.copy(error = e.message ?: "Couldn't delete preset.") }
            }
        }
    }

    fun importText(name: String, text: String) {
        scope.launch {
            try {
                val res = withContext(io) { engine.presetsImportTextResult(name, text) }
                val note = if (res.warnings.isNotEmpty()) " (${res.warnings.size} warnings)" else ""
                _ui.update { it.copy(selectedPreset = res.preset, previewInLibrary = true, message = "Imported \u201c${res.preset.name}\u201d$note.") }
                refreshLocal()
            } catch (e: Exception) {
                _ui.update { it.copy(error = e.message ?: "Couldn't import preset.") }
            }
        }
    }

    suspend fun exportPreset(preset: PresetDto, format: String): ExportedFile? = try {
        val json = Engine.json.encodeToString(EqDocument.serializer(), preset.eq)
        withContext(io) { engine.eqExportNamed(json, preset.name, format) }
    } catch (e: Exception) {
        _ui.update { it.copy(error = e.message ?: "Couldn't export preset.") }
        null
    }

    fun dismissMessage() = _ui.update { it.copy(message = null) }
    fun dismissError() = _ui.update { it.copy(error = null) }

    private suspend fun refreshLocal() {
        val st = _ui.value
        val filter = if (st.tab == SharedPresetTab.Favourites) "favourites" else "all"
        try {
            val all = withContext(io) { engine.presetsList("all", "") }
            val filtered = if (filter == "all" && st.query.isBlank()) all
            else withContext(io) { engine.presetsList(filter, st.query.trim()) }
            _ui.update { cur ->
                val keepSel = cur.selectedPreset?.takeIf { sel -> !cur.previewInLibrary || filtered.any { it.key == sel.key } }
                    ?: filtered.firstOrNull()
                cur.copy(library = all, items = filtered, selectedPreset = keepSel, previewInLibrary = cur.previewInLibrary || cur.selectedOnline == null)
            }
        } catch (e: Exception) {
            _ui.update { it.copy(error = e.message ?: "Couldn't load presets.") }
        }
    }
}
