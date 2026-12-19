package app.squigmatch.android

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.res.Configuration
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.squigmatch.android.chart.ChartData
import app.squigmatch.android.ui.AppSettings
import app.squigmatch.android.ui.KindStates
import app.squigmatch.android.ui.LimitField
import app.squigmatch.android.ui.Profile
import app.squigmatch.android.ui.SettingsRepository
import app.squigmatch.android.ui.theme.StyleAssets
import app.squigmatch.android.ui.theme.StyleSpecs
import app.squigmatch.android.ui.theme.ThemeController
import app.squigmatch.android.ui.theme.fallbackThemeIdIfUnreadable
import app.squigmatch.android.ui.profileSettings
import app.squigmatch.android.ui.sameCurve
import app.squigmatch.android.update.Release
import app.squigmatch.android.update.UpdateCheck
import app.squigmatch.android.update.UpdateVerificationException
import app.squigmatch.android.update.Updater
import app.squigmatch.android.update.isNewer
import app.squigmatch.android.update.pickRelease
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import app.squigmatch.android.device.CatalogueStatusDto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val SOURCE = "source"
const val TARGET = "target"
val SIDES = listOf(SOURCE, TARGET)
val KINDS = listOf("iem" to "IEMs", "headphone" to "Headphones")

/** Per-side search box state (the engine only knows what's loaded). */
data class SearchState(val text: String = "", val hits: List<SearchHit> = emptyList(), val searching: Boolean = false)

data class UiState(
    val kind: String = "iem",
    val engine: EngineState? = null,
    val indexReady: Boolean = false,
    val status: String = "Starting…",
    val search: Map<String, SearchState> = SIDES.associateWith { SearchState() },
    val loading: Set<String> = emptySet(),          // sides downloading right now
    val fitting: Boolean = false,
    val fitProgress: FitProgress? = null,
    val error: String? = null,                      // shown once as a snackbar
    val chart: ChartData? = null,
    val targetCurves: List<CurveEntry>? = null,     // null until the list has been asked for
    val curvesLoading: Boolean = false,
    val updateCheck: UpdateCheck = UpdateCheck.Idle,
    val startupUpdate: Release? = null,             // found when the app started; shown once as a snackbar
    val needsInstallPermission: Boolean = false,    // Android must allow installs before the update can run
    val installPending: Boolean = false,            // waiting for that permission, then download
    val downloading: Boolean = false,
    val downloadProgress: Float? = null,            // 0..1, null while the size is unknown
) {
    fun searchOf(side: String) = search[side] ?: SearchState()
}

/** The "Supported devices" row of Settings. */
data class CatalogueUi(val status: CatalogueStatusDto? = null, val checking: Boolean = false)

/**
 * Everything the screen shows and does. Engine calls block (downloads, fits), so they run on
 * [Dispatchers.IO]; the screen only ever reads [state].
 */
class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = SettingsRepository(app)
    private val _state = MutableStateFlow(UiState(kind = repo.settings.value.defaults.tab ?: "iem"))
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** The app's own settings (theme, defaults, profiles, updates), saved between launches. */
    val settings: StateFlow<AppSettings> = repo.settings

    /** Colour themes: the built-in presets and the user's own saved ones. */
    val themes = ThemeController(app)

    /** The shared Glass values (styles.json), read once; null when missing or broken, which leaves Glass unavailable. */
    val glassValues = StyleAssets.load(app)

    private val _catalogue = MutableStateFlow(CatalogueUi())
    /** The device list shown in Settings (loaded when Settings asks for it). */
    val catalogue: StateFlow<CatalogueUi> = _catalogue.asStateFlow()

    /** The kinds that have a fitted EQ right now (the Device screen offers their "last fit" as a source to write). */
    private val _fitKinds = MutableStateFlow<Set<String>>(emptySet())
    val fitKinds: StateFlow<Set<String>> = _fitKinds.asStateFlow()

    // Switching IEMs / Headphones keeps the other kind's page as it was (the engine keeps its session too).
    private val kindStates = KindStates<UiState>()
    private val kindLoaded = KindStates<Map<String, Loaded>>()

    private var engine: Engine? = null
    private val startupDone = CompletableDeferred<Unit>()
    private val connectedLock = Mutex()
    private val searchJobs = mutableMapOf<String, Job>()
    private val loadJobs = mutableMapOf<String, Job>()

    init {
        val current = repo.settings.value
        if (resolveFallback(current) != current) repo.update(::resolveFallback)
        viewModelScope.launch {
            val e = io { Engine.get(getApplication()) }
            if (e == null) {
                _state.update { it.copy(status = "The engine couldn't start. Restart the app.", indexReady = false) }
                return@launch
            }
            engine = e
            refresh()
            try {
                applyStartupDefaults()
            } finally {
                startupDone.complete(Unit) // the connected device is pushed only after the defaults, so it wins
            }
            loadIndex()
        }
        if (repo.settings.value.checkUpdatesOnStart) checkForUpdates(startup = true)
    }

    private val kind get() = _state.value.kind

    // ------------------------------------------------------------------ index
    private fun loadIndex(force: Boolean = false) {
        val k = kind
        viewModelScope.launch {
            _state.update { it.copy(indexReady = false) }
            val poll = pollStatus(k)
            val result = io { engine!!.loadIndex(k, force) }
            poll.cancel()
            if (k != kind) return@launch
            if (result != null) {
                val s = io { engine!!.state(k) }
                _state.update {
                    it.copy(indexReady = true, engine = s ?: it.engine,
                        status = "${"%,d".format(s?.indexCount ?: 0)} ${s?.nounPlural ?: "IEMs"} ready. Search below.")
                }
                SIDES.forEach { side -> if (_state.value.searchOf(side).text.length >= 2) search(side, _state.value.searchOf(side).text) }
            }
        }
    }

    fun loadCatalogue() {
        viewModelScope.launch {
            io(report = false) { engine!!.hwCatalogueStatus() }?.let { s -> _catalogue.update { it.copy(status = s) } }
        }
    }

    fun checkCatalogue() {
        if (_catalogue.value.checking) return
        _catalogue.update { it.copy(checking = true) }
        viewModelScope.launch {
            val s = io { engine!!.hwCatalogueRefresh(true) }
            _catalogue.update { it.copy(checking = false, status = s ?: it.status) }
        }
    }

    fun reindex() = loadIndex(force = true)

    fun setKind(newKind: String) {
        val old = kind
        if (newKind == old) return
        searchJobs.values.forEach { it.cancel() }; searchJobs.clear()
        loadJobs.values.forEach { it.cancel() }; loadJobs.clear()
        // The page of the kind we leave is kept; a running fit goes on in the engine and shows when we come back.
        val parked = _state.value.copy(loading = emptySet(), fitting = false, fitProgress = null)
        val back = kindStates.swap(old, parked, newKind)
        val backLoaded = kindLoaded.swap(old, loaded.toMap(), newKind)
        loaded.clear(); backLoaded?.let { loaded.putAll(it) }
        // Per-kind state comes back (or starts fresh); app-wide state (updates, downloads) carries over.
        _state.update {
            (back ?: UiState(kind = newKind, status = "Loading…")).copy(
                kind = newKind,
                updateCheck = it.updateCheck, startupUpdate = it.startupUpdate,
                needsInstallPermission = it.needsInstallPermission, installPending = it.installPending,
                downloading = it.downloading, downloadProgress = it.downloadProgress, error = it.error,
            )
        }
        viewModelScope.launch { refresh(); if (back?.indexReady != true) loadIndex() }
    }

    // ------------------------------------------------------------------ choosing
    fun search(side: String, text: String) {
        _state.update { s -> s.copy(search = s.search + (side to s.searchOf(side).copy(text = text))) }
        searchJobs[side]?.cancel()
        if (text.trim().length < 2) {
            setHits(side, emptyList())
            return
        }
        searchJobs[side] = viewModelScope.launch {
            delay(250)  // wait for typing to pause
            if (!_state.value.indexReady) return@launch
            setSearching(side, true)
            val hits = io(report = false) { engine!!.search(kind, text) } ?: emptyList()
            if (isActive) setHits(side, hits)
        }
    }

    private fun setHits(side: String, hits: List<SearchHit>) = _state.update { s ->
        s.copy(search = s.search + (side to s.searchOf(side).copy(hits = hits, searching = false)))
    }

    private fun setSearching(side: String, on: Boolean) = _state.update { s ->
        s.copy(search = s.search + (side to s.searchOf(side).copy(searching = on)))
    }

    /** What a side was loaded from, so Variant / Every-reviewer can reload it: an index id, or a saved item. */
    private sealed interface Loaded {
        data class Hit(val id: Int) : Loaded
        data class Saved(val label: String, val list: String) : Loaded
    }

    private val loaded = mutableMapOf<String, Loaded>()

    /** The id the engine's load() takes for [side]'s source (negative = saved item -(id + 1)), or null. */
    private fun loadId(side: String): Int? = when (val l = loaded[side]) {
        is Loaded.Hit -> l.id
        is Loaded.Saved ->
            _state.value.engine?.saved?.firstOrNull { it.label == l.label && it.list == l.list }?.let { -it.id - 1 }
        null -> null
    }

    /** Load a search hit (variant 0, or every reviewer's median when [every]). */
    fun pick(side: String, hit: SearchHit) {
        _state.update { s -> s.copy(search = s.search + (side to SearchState())) }
        load(side, Loaded.Hit(hit.id)) { engine!!.load(kind, side, hit.id, 0, currentEvery(side)) }
    }

    fun setVariant(side: String, index: Int) {
        val id = loadId(side) ?: return
        load(side, loaded[side]) { engine!!.load(kind, side, id, index, currentEvery(side)) }
    }

    fun setEvery(side: String, every: Boolean) {
        val id = loadId(side) ?: return
        val variant = _state.value.engine?.side(side)?.variant ?: 0
        load(side, loaded[side]) { engine!!.load(kind, side, id, variant, every) }
    }

    fun loadSaved(side: String, item: SavedItem) {
        load(side, Loaded.Saved(item.label, item.list)) { engine!!.loadSaved(kind, side, item.id) }
    }

    // ---- hand-offs with the Compare tab

    /**
     * What Compare can add for [side] as it is now: an index entry with its variant, or the target curve. Null when
     * the side holds nothing Compare can find again (empty, a saved item or a local file): the caller says so.
     */
    fun compareRequest(side: String): app.squigmatch.android.compare.CompareAdd? {
        val e = _state.value.engine ?: return null
        if (side == TARGET) e.settings.targetCurve?.let { return app.squigmatch.android.compare.CompareAdd.Target(kind, it) }
        val id = loadId(side) ?: return null       // negative = a saved item, which cmp_add takes too
        return app.squigmatch.android.compare.CompareAdd.Entry(kind, id, e.side(side).variant)
    }

    /** "Use as source / target" on a Compare curve: puts it on [side] of the current kind's Match. */
    fun useCompareCurve(curveId: String, side: String) {
        load(side, null) { engine!!.cmpToMatch(curveId, kind, side) }
    }

    private fun currentEvery(side: String) = _state.value.engine?.side(side)?.every ?: false

    private fun load(side: String, ref: Loaded?, call: () -> EngineState) {
        loadJobs[side]?.cancel()
        val k = kind
        loadJobs[side] = viewModelScope.launch {
            _state.update { it.copy(loading = it.loading + side) }
            val poll = pollStatus(k)
            val s = io { call() }
            poll.cancel()
            _state.update { it.copy(loading = it.loading - side) }
            if (s != null && k == kind) {
                if (ref != null) loaded[side] = ref else loaded.remove(side)
                apply(s, "${side.replaceFirstChar { it.uppercase() }} loaded.")
            }
        }
    }

    // ---- Windows parity: import a file, stack measurements, browse the library (additive; the SideCard uses these)

    /** A picked .txt / .csv file as the side ([stack] false) or added to the side's average ([stack] true). */
    fun importLocal(side: String, fileName: String, text: String, stack: Boolean) {
        load(side, null) { engine!!.loadLocal(kind, side, app.squigmatch.android.ui.fileStem(fileName), text, if (stack) "stack" else "replace") }
    }

    /** + Stack: adds one variant of an index entry to the side's average (the entry is loaded if the side is empty). */
    fun stackAdd(side: String, id: Int, variant: Int = 0) {
        _state.update { s -> s.copy(search = s.search + (side to SearchState())) }
        load(side, if (_state.value.engine?.side(side)?.loaded == true) loaded[side] else Loaded.Hit(id)) {
            engine!!.stackAdd(kind, side, id, variant)
        }
    }

    /** Stack all: every reviewer's measurement of the loaded model, as a median. */
    fun stackAll(side: String) = load(side, loaded[side]) { engine!!.stackAll(kind, side) }

    fun stackRemove(side: String, index: Int) = load(side, loaded[side]) { engine!!.stackRemove(kind, side, index) }

    fun stackClear(side: String) {
        load(side, null) { engine!!.stackClear(kind, side) }
    }

    /** The library browser's rows (no network); null when the engine failed (the message is shown). */
    suspend fun browse(filters: app.squigmatch.android.ui.BrowseFilters, limit: Int? = null) =
        io(report = false) { engine!!.browse(kind, filters, limit) }

    suspend fun browseBrands(scope: String): List<String> = io(report = false) { engine!!.browseBrands(kind, scope) } ?: emptyList()

    /** Picks a browser row for [side]: replaces the side, or adds to its stack when [stack]. */
    fun pickRow(side: String, row: app.squigmatch.android.ui.BrowseRow, stack: Boolean) {
        if (row.isSaved) {
            val item = _state.value.engine?.saved?.firstOrNull { it.id == row.savedId } ?: return
            if (stack) say("Stack from the index: saved items can only replace the $side.")
            loadSaved(side, item)
        } else if (stack) {
            stackAdd(side, row.id, row.variant)
        } else {
            _state.update { s -> s.copy(search = s.search + (side to SearchState())) }
            load(side, Loaded.Hit(row.id)) { engine!!.load(kind, side, row.id, row.variant, false) }
        }
    }

    fun swap() {
        val e = _state.value.engine
        if (e?.settings?.targetCurve != null) {   // a target curve can't be the source (there is no IEM to EQ)
            say("Not swapped: the target is a target curve, which can't be the source (there is no ${e.noun} to EQ).")
            return
        }
        mutate("Swapped.") { engine!!.swap(kind) }
        val a = loaded[SOURCE]; val b = loaded[TARGET]
        loaded.clear(); a?.let { loaded[TARGET] = it }; b?.let { loaded[SOURCE] = it }
    }

    fun toggleList(side: String, list: String) {
        mutate(null) { engine!!.toggleList(kind, side, list) }
        if (side == TARGET) refreshCurveList()
    }

    // ------------------------------------------------------------------ settings
    fun setBands(n: Int) = settings { put("n_bands", n) }
    fun setDevice(name: String) = settings { put("device", name) }

    /** The Device tab's selected EQ device ([raw]: its hw_identify JSON) for the Fit device lists; null when there is none. */
    fun setConnectedDevice(raw: String?) {
        viewModelScope.launch {
            startupDone.await()
            connectedLock.withLock {     // one push at a time, in the order they came
                io(report = false) { engine!!.setConnectedDevice(raw) } ?: return@withLock
                refresh()
            }
        }
    }
    fun setShelves(on: Boolean) = settings { put("use_shelves", on) }
    fun setMaxOut(on: Boolean) = settings { put("max_out", on) }
    fun setLayer(on: Boolean) = settings { put("layer_prefs", on) }
    fun setPref(key: String, value: Double) = settings {
        put("prefs", buildJsonObject { put(key, JsonPrimitive(value)) })
    }
    /** Sets tilt, bass, treble and ear gain back to flat. */
    fun resetPrefs() = settings {
        put("prefs", buildJsonObject { PREF_KEYS.forEach { put(it, JsonPrimitive(0.0)) } })
    }
    fun setSmoothing(on: Boolean) = settings { put("smoothing", on) }
    fun setAgreement(on: Boolean) = settings { put("agreement", on) }
    fun setRigComp(on: Boolean) = settings { put("rig_comp", on) }
    fun setNormMode(mode: String) = settings { put("norm_mode", mode) }
    fun setNormHz(hz: Int) = settings { put("norm_hz", hz) }
    fun setLimit(field: LimitField, value: Double) = settings {
        put("limits", buildJsonObject { put(field.key, JsonPrimitive(value)) })
    }

    // ------------------------------------------------------------------ target curves
    /** Asks for the target-curve list (the first time it needs the network); [force] downloads it again. */
    fun loadTargetCurves(force: Boolean = false) {
        val s = _state.value
        if (s.curvesLoading || (!force && s.targetCurves != null)) return
        val k = kind
        viewModelScope.launch {
            _state.update { it.copy(curvesLoading = true) }
            val poll = pollStatus(k)
            val list = io { engine!!.targetCurves(k, force) }
            poll.cancel()
            if (k == kind) _state.update { it.copy(curvesLoading = false, targetCurves = list ?: it.targetCurves ?: emptyList()) }
        }
    }

    /** Makes a target curve the target. */
    fun pickCurve(curve: CurveEntry) {
        load(TARGET, null) { engine!!.loadCurve(kind, curve.id) }
    }

    /** After a star changes: the same list with the starred curves first. */
    private fun refreshCurveList() {
        if (_state.value.targetCurves == null) return
        val k = kind
        viewModelScope.launch {
            val list = io(report = false) { engine!!.targetCurveList(k) }
            if (list != null && k == kind) _state.update { it.copy(targetCurves = list) }
        }
    }

    private fun settings(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) {
        val json = buildJsonObject(block)
        mutate(null) { engine!!.setSettings(kind, json) }
    }

    /** Once, when the engine has loaded: the saved defaults that differ from the engine's settings. */
    private suspend fun applyStartupDefaults() {
        val d = repo.settings.value.defaults
        val current = _state.value.engine?.settings ?: return
        val changes = buildJsonObject {
            d.bands?.takeIf { it != current.wish.nBands }?.let { put("n_bands", it) }
            d.device?.takeIf { it != current.device }?.let { put("device", it) }
            d.maxOut?.takeIf { it != current.maxOut }?.let { put("max_out", it) }
            d.shelves?.takeIf { it != current.useShelves }?.let { put("use_shelves", it) }
            d.smooth?.takeIf { it != current.smoothing }?.let { put("smoothing", it) }
            d.layer?.takeIf { it != current.layerPrefs }?.let { put("layer_prefs", it) }
        }
        if (changes.isNotEmpty()) {
            val s = io { engine!!.setSettings(kind, changes) } ?: return
            apply(s, null)
        }
    }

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

    fun setDefaultTab(tab: String) = repo.update { s -> s.copy(defaults = s.defaults.copy(tab = tab)) }
    fun setDefaultSmooth(on: Boolean) = repo.update { s -> s.copy(defaults = s.defaults.copy(smooth = on)) }
    fun setDefaultBands(n: Int) = repo.update { s -> s.copy(defaults = s.defaults.copy(bands = n)) }
    fun setDefaultDevice(name: String) = repo.update { s -> s.copy(defaults = s.defaults.copy(device = name)) }
    fun setDefaultMaxOut(on: Boolean) = repo.update { s -> s.copy(defaults = s.defaults.copy(maxOut = on)) }
    fun setDefaultShelves(on: Boolean) = repo.update { s -> s.copy(defaults = s.defaults.copy(shelves = on)) }
    fun setDefaultLayer(on: Boolean) = repo.update { s -> s.copy(defaults = s.defaults.copy(layer = on)) }

    /** Saves the engine's current settings under [name]. */
    fun saveProfile(name: String) {
        val s = _state.value.engine?.settings ?: return
        val profile = Profile(
            id = System.currentTimeMillis(), name = name.trim(), bands = s.wish.nBands, device = s.device,
            maxOut = s.maxOut, shelves = s.shelvesWish, layer = s.layerPrefs, prefs = s.prefs,
            limits = s.wish.limits, smoothing = s.smoothing, agreement = s.agreement, normMode = s.normMode,
            normHz = s.normHz, rigComp = s.rigComp, targetCurve = s.targetCurve,
        )
        repo.update { cur -> cur.copy(profiles = cur.profiles + profile) }
        say("Saved profile ${profile.name}.")
    }

    fun renameProfile(id: Long, name: String) = repo.update { s ->
        s.copy(profiles = s.profiles.map { if (it.id == id) it.copy(name = name.trim()) else it })
    }

    fun deleteProfile(id: Long) = repo.update { s -> s.copy(profiles = s.profiles.filterNot { it.id == id }) }

    /** Applies a saved profile to the engine (one settings call, so the result is consistent). */
    fun loadProfile(p: Profile) {
        val k = kind
        viewModelScope.launch {
            val s = io { engine!!.setSettings(k, profileSettings(p)) }
            if (s == null || k != kind) return@launch
            apply(s, "Loaded ${p.name}.")
            // The target curve comes after the settings (it downloads); a profile from before curves has none.
            val ref = p.targetCurve
            if (ref != null && !sameCurve(s.settings.targetCurve, ref)) {
                load(TARGET, null) { engine!!.loadCurveRef(k, ref) }
            }
        }
    }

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
                    Updater.download(app, release, { sums, sig, name -> Engine.get(app).updateExpectedSha256(sums, sig, name) }) { p ->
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

    // ------------------------------------------------------------------ fitting
    fun fit() {
        if (_state.value.fitting) return
        val k = kind
        viewModelScope.launch {
            _state.update { it.copy(fitting = true, fitProgress = null) }
            val poll = launch {
                while (isActive) {
                    val p = io(report = false) { engine!!.fitProgress(k) }
                    // The EQ so far is shown on the chart while the bands are added (the fit's live preview).
                    if (p != null && k == kind) _state.update {
                        it.copy(fitProgress = p, status = fitStatus(p), chart = it.chart?.withPreviewEq(p.eq) ?: it.chart)
                    }
                    delay(200)
                }
            }
            val outcome = io { engine!!.fit(k) }
            poll.cancel()
            _state.update { it.copy(fitting = false) }
            if (k != kind) return@launch
            if (outcome == null) { refresh(); return@launch }   // the fit failed: drop the preview
            outcome.state?.let { apply(it, outcome.message) }
            if (!outcome.ok) _state.update { it.copy(error = outcome.message, status = outcome.message) }
        }
    }

    private fun fitStatus(p: FitProgress) =
        if (p.rmse != null) "Fitting: ${p.stage}, error %.2f dB (%.1f s)".format(p.rmse, p.elapsed) else "Fitting…"

    fun stop() {
        viewModelScope.launch { io { engine!!.stop(kind) } }
        _state.update { it.copy(status = "Stopping…") }
    }

    /** The EQ file for [format], or null (with a message) when there's nothing to export yet. */
    suspend fun export(format: String): ExportedFile? = io { engine!!.export(kind, format) }

    fun say(text: String) = _state.update { it.copy(status = text) }
    fun errorShown() = _state.update { it.copy(error = null) }

    // ------------------------------------------------------------------ plumbing
    private fun mutate(message: String?, call: () -> EngineState) {
        val k = kind
        viewModelScope.launch {
            val s = io { call() }
            if (s != null && k == kind) apply(s, message)
        }
    }

    /** Re-read the Match state (after the rig converter was installed or removed). */
    fun refreshState() { viewModelScope.launch { refresh() } }

    private suspend fun refresh() {
        val s = io { engine!!.state(kind) } ?: return
        apply(s, null)
    }

    private fun apply(s: EngineState, message: String?) {
        _state.update { it.copy(engine = s, chart = s.curves.toChartData(), status = message ?: it.status) }
        val k = kind
        _fitKinds.update { if (s.curves.filters.isNotEmpty()) it + k else it - k }
    }

    private fun pollStatus(k: String): Job = viewModelScope.launch {
        while (isActive) {
            val msg = io(report = false) { engine!!.progress(k) }
            if (!msg.isNullOrBlank() && k == kind) _state.update { it.copy(status = msg) }
            delay(300)
        }
    }

    /** Run a blocking engine call off the main thread; errors become a snackbar (unless [report] is false). */
    private suspend fun <T> io(report: Boolean = true, block: () -> T): T? = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: Exception) {
            if (report) _state.update { it.copy(error = e.message ?: "Something went wrong.", status = e.message ?: "") }
            null
        }
    }
}

private val PREF_KEYS = listOf("tilt", "bass", "treble", "eargain")
