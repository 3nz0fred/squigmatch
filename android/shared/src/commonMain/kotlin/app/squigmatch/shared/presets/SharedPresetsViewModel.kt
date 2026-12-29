package app.squigmatch.shared.presets

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.ExportedFile
import app.squigmatch.shared.OnlineResultDto
import app.squigmatch.shared.PresetDto
import app.squigmatch.shared.platform.FilePicker
import app.squigmatch.shared.platform.OpenResult
import app.squigmatch.shared.platform.SaveResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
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

/** The formats one preset can be exported in: the engine's name and the words for it, as the Android app offers them. */
val PRESET_FORMATS: List<Pair<String, String>> = listOf(
    "apo" to "Equalizer APO",
    "autoeq" to "AutoEQ",
    "wavelet" to "Wavelet (GraphicEQ)",
)

/** An import that left lines or presets out: what came in, and what was skipped. */
data class ImportReport(val headline: String, val warnings: List<String>)

private const val PROGRESS_MS = 300L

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
    /** Shown until dismissed. */
    val importReport: ImportReport? = null,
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
    /** The kind the latest search asked for, and the one the shown results were found with. */
    private var askedKind: String? = initialState.kind
    private var resultsKind: String? = initialState.kind

    fun load() {
        scope.launch { refreshLocal() }
    }

    fun setTab(tab: SharedPresetTab) {
        if (tab == _ui.value.tab) return
        val interrupted = previewJob?.isActive == true
        previewJob?.cancel()
        _ui.update {
            // A preview that never arrived is not left selected; a search that is still running keeps its progress.
            it.copy(
                tab = tab, error = null, loading = searchJob?.isActive == true,
                selectedOnline = it.selectedOnline.takeUnless { _ -> interrupted },
            )
        }
        if (tab != SharedPresetTab.Online) {
            scope.launch { refreshLocal() }
            return
        }
        // the kind may have changed while Discover was closed: the same search again, for the kind chosen now
        val st = _ui.value
        if (st.kind != (if (searchJob?.isActive == true) askedKind else resultsKind)) st.searchedQuery?.let(::search)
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

    /** "iem", "headphone" or null for both: narrows the library lists, and searches online again if a search was made. */
    fun setKind(kind: String?) {
        if (kind == _ui.value.kind) return
        _ui.update { it.copy(kind = kind) }
        if (_ui.value.tab != SharedPresetTab.Online) scope.launch { refreshLocal() }
        // the search that is shown, not whatever is in the field by now
        else _ui.value.searchedQuery?.let(::search)
    }

    fun searchOnline() {
        val q = _ui.value.query.trim()
        if (q.isNotEmpty()) search(q)
    }

    private fun search(q: String) {
        val st = _ui.value
        searchJob?.cancel()
        askedKind = st.kind
        searchJob = scope.launch {
            _ui.update { it.copy(loading = true, error = null, searchedQuery = q, progress = "Searching online…") }
            try {
                val res = polling { engine.onlineSearch(q, st.source, st.kind) }
                resultsKind = st.kind
                _ui.update {
                    val found = it.copy(loading = false, progress = "", results = res)
                    // what is selected on another tab (a preset just imported or picked) stays
                    if (it.tab != SharedPresetTab.Online) found
                    else found.copy(selectedOnline = res.firstOrNull(), selectedPreset = null, previewInLibrary = false)
                }
            } catch (e: CancellationException) {
                throw e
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
                val preview = polling { engine.onlinePreview(item.raw) }
                _ui.update { st ->
                    if (st.selectedOnline?.raw == item.raw) st.copy(loading = false, progress = "", selectedPreset = preview, previewInLibrary = false)
                    else st.copy(loading = false, progress = "")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { st ->
                    if (st.selectedOnline?.raw == item.raw) st.copy(loading = false, progress = "", error = e.message ?: "Couldn't preview preset.")
                    else st
                }
            }
        }
    }

    fun saveOnlineToLibrary(item: OnlineResultDto) {
        scope.launch {
            try {
                val saved = polling { engine.onlineOpen(item.raw) }
                _ui.update { it.copy(progress = "") }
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
                val (saved, warnings) = withContext(io) {
                    val doc = engine.eqFromFit(kind)
                    val json = Engine.json.encodeToString(EqDocument.serializer(), doc.copy(warnings = emptyList()))
                    engine.presetsSave(name, json, presetKind) to doc.warnings
                }
                val msg = (listOf("Saved \u201c${saved.name}\u201d to My Library.") + warnings).joinToString(" ")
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

    /** Saves an EQ from the editor to the library under [name]. */
    fun saveDocument(name: String, doc: EqDocument, onResult: (String) -> Unit = {}) {
        scope.launch {
            try {
                val json = Engine.json.encodeToString(EqDocument.serializer(), doc.copy(warnings = emptyList()))
                val saved = withContext(io) { engine.presetsSave(name, json, "") }
                _ui.update { it.copy(selectedPreset = saved, previewInLibrary = true, message = "Saved \u201c${saved.name}\u201d to My Library.") }
                onResult("Saved \u201c${saved.name}\u201d to My Library.")
                refreshLocal()
            } catch (e: Exception) {
                val err = e.message ?: "Couldn't save preset."
                _ui.update { it.copy(error = err) }
                onResult(err)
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

    /** Asks for a library (.json) or one preset (.txt) and brings it into My Library. Nothing there is replaced. */
    fun importFrom(files: FilePicker) {
        scope.launch {
            when (val r = files.openText("Import presets", listOf("txt", "json"))) {
                is OpenResult.Picked -> importFile(r.value.name, r.value.text)
                is OpenResult.Failed -> fail("Couldn't open the file: ${r.message}")
                OpenResult.Cancelled -> Unit
            }
        }
    }

    /** A `.json` library, or else one preset's text. */
    fun importFile(fileName: String, text: String) {
        val plain = text.removePrefix("\uFEFF")
        if (!fileName.endsWith(".json", ignoreCase = true)) return importText(fileName, plain)
        scope.launch {
            try {
                val res = withContext(io) { engine.presetsImportAll(plain) }
                val count = "${res.added} ${if (res.added == 1) "preset" else "presets"}"
                imported("Imported $count; ${res.skipped} already in My Library.", res.warnings)
                refreshLocal()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e.message ?: "Couldn't import the presets.")
            }
        }
    }

    /** [fileName]'s text as a new preset, named after the file without its ending. */
    fun importText(fileName: String, text: String) {
        val name = fileName.substringBeforeLast('.').trim().ifEmpty { "Imported EQ" }
        scope.launch {
            try {
                val res = withContext(io) { engine.presetsImportTextResult(name, text) }
                // shown and selected: nothing that narrows the lists may leave another preset standing in for it
                localJob?.cancel()
                previewJob?.cancel()
                _ui.update {
                    it.copy(
                        tab = SharedPresetTab.Library, kind = null, query = "", selectedPreset = res.preset,
                        selectedOnline = null, previewInLibrary = true, loading = searchJob?.isActive == true,
                    )
                }
                imported("Imported \u201c${res.preset.name}\u201d.", res.warnings)
                refreshLocal()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e.message ?: "Couldn't import preset.")
            }
        }
    }

    private fun imported(headline: String, warnings: List<String>) = _ui.update {
        it.copy(message = headline, error = null, importReport = ImportReport(headline, warnings).takeIf { warnings.isNotEmpty() })
    }

    fun dismissImportReport() = _ui.update { it.copy(importReport = null) }

    /** The library as one .json file: [which] is "all" or "favourites". */
    fun exportLibraryTo(files: FilePicker, which: String) {
        if (which == "favourites" && _ui.value.library.none { it.favourite }) {
            say("No favourites yet. Use the star on a preset to add it here.")
            return
        }
        scope.launch {
            try {
                save(files, withContext(io) { engine.presetsExportAll(which) }, "json", "Saved the presets.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e.message ?: "Couldn't export the presets.")
            }
        }
    }

    /** One preset's EQ as a text file in [format] (see [PRESET_FORMATS]). */
    fun exportPresetTo(files: FilePicker, preset: PresetDto, format: String) {
        scope.launch { exportPreset(preset, format)?.let { save(files, it, "txt", "Saved the preset.") } }
    }

    /** [saved] names no file: the dialog may have been given another name than the one suggested. */
    private suspend fun save(files: FilePicker, file: ExportedFile, extension: String, saved: String) {
        when (val r = files.saveText(file.name, file.text, listOf(extension))) {
            SaveResult.Saved -> say(saved)
            is SaveResult.Failed -> fail("Couldn't save the file: ${r.message}")
            SaveResult.Cancelled -> _ui.update { it.copy(message = null, error = null) }
        }
    }

    private fun say(text: String) = _ui.update { it.copy(message = text, error = null) }
    private fun fail(text: String) = _ui.update { it.copy(error = text, message = null) }

    /** Runs a slow online [call] while showing what the engine says it is doing. */
    private suspend fun <T> polling(call: () -> T): T = coroutineScope {
        val poll = launch {
            while (true) {
                delay(PROGRESS_MS)
                val text = withContext(io) { runCatching { engine.onlineProgress() }.getOrDefault("") }
                if (text.isNotBlank()) _ui.update { it.copy(progress = text) }
            }
        }
        try {
            withContext(io) { call() }
        } finally {
            poll.cancel()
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
                val shown = if (cur.kind == null) filtered else filtered.filter { it.kind == cur.kind }
                val keepSel = cur.selectedPreset?.takeIf { sel -> !cur.previewInLibrary || shown.any { it.key == sel.key } }
                    ?: shown.firstOrNull()
                cur.copy(library = all, items = shown, selectedPreset = keepSel, previewInLibrary = cur.previewInLibrary || cur.selectedOnline == null)
            }
        } catch (e: Exception) {
            _ui.update { it.copy(error = e.message ?: "Couldn't load presets.") }
        }
    }
}
