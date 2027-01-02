package app.squigmatch.shared.settings

import app.squigmatch.shared.CurveRef
import app.squigmatch.shared.Limits
import app.squigmatch.shared.Prefs
import app.squigmatch.shared.ui.theme.StyleSpecs
import app.squigmatch.shared.platform.SettingsFiles
import app.squigmatch.shared.platform.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * A saved fit setup: every fit setting, the limits and the target curve (as the PC app's profiles). [id] stays
 * the same when the profile is renamed. The fields added after the first release are null in older profiles,
 * which then leave those settings as they are when loaded.
 */
@Serializable
data class Profile(
    val id: Long,
    val name: String,
    val bands: Int = 10,
    val device: String = "",
    val maxOut: Boolean = false,
    val shelves: Boolean = true,
    val layer: Boolean = true,
    val prefs: Prefs = Prefs(),
    val limits: Limits? = null,
    val smoothing: Boolean? = null,
    val agreement: Boolean? = null,
    val normMode: String? = null,
    val normHz: Int? = null,
    val rigComp: Boolean? = null,
    val targetCurve: CurveRef? = null,
)

/** What the app starts with. A null value means "leave the engine's own setting alone". */
data class Defaults(
    val tab: String? = null,            // "iem" | "headphone": the tab the app opens on
    val smooth: Boolean? = null,
    val bands: Int? = null,
    val device: String? = null,
    val maxOut: Boolean? = null,
    val shelves: Boolean? = null,
    val layer: Boolean? = null,
)

/** What the engine starts with when no default was saved (squigmatch_mobile/session.py; tests/test_engine_start.py compares them). */
object EngineStart {
    const val BANDS = 10
    const val MAX_OUT = false
    const val SHELVES = true
    const val SMOOTH = true
    const val LAYER = true
}

data class AppSettings(
    val theme: String = "system",            // "system" | "light" | "dark" | "black"
    val dynamicColour: Boolean = true,
    val themeId: String = "default",         // colour theme: "default", a preset id, or "custom:<name>"
    val themeChosen: Boolean = false,        // a colour theme has been saved: tells a chosen "default" (Slate) from never set
    val style: String = "current",           // visual style: "current" | "glass"
    val updateChannel: String = "stable",    // "stable" | "beta"
    val checkUpdatesOnStart: Boolean = true,
    val defaults: Defaults = Defaults(),
    val profiles: List<Profile> = emptyList(),
    /** The Equalizer APO config folder the user chose (PC only); null: the installed one. */
    val apoFolder: String? = null,
    /** Windows list visibility only. Never grants permission or chooses a device. */
    val showAllUsb: Boolean = false,
) {
    /** These settings with the visual style set to [name]; anything unknown becomes "current". */
    fun withStyle(name: String): AppSettings = copy(style = cleanStyle(name))

    companion object {
        /** A saved style value made safe: anything but "glass" (including null) is "current". */
        fun cleanStyle(raw: String?): String = if (raw == StyleSpecs.GLASS) StyleSpecs.GLASS else StyleSpecs.CURRENT
    }
}

/** Whether the Glass choice can be picked: only when its values were read. */
fun styleChoiceEnabled(values: app.squigmatch.shared.ui.theme.GlassValues?): Boolean = values != null

/**
 * App settings in the store "squigmatch_settings" (on Android the SharedPreferences file of that name, with the same keys and
 * native types as before; on desktop an object of that name in settings.json). Every read and write is guarded: a damaged
 * value falls back to its default instead of crashing.
 */
class SettingsRepository(private val prefs: SettingsStore, private val writer: java.util.concurrent.Executor? = null) {
    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    /** Applies [change] to the current settings and saves the result. */
    fun update(change: (AppSettings) -> AppSettings) = synchronized(this) {
        val before = _settings.value
        val next = change(before)
        _settings.value = next                      // reads see the change at once
        if (writer == null) write(before, next) else writer.execute { runCatching { write(before, next) } }   // the file write may go elsewhere
    }

    /** Waits until every write handed to the writer has been done (view model cleared, app closing). */
    fun flush() {
        val w = writer ?: return
        val done = java.util.concurrent.CountDownLatch(1)
        w.execute { done.countDown() }
        done.await(5, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun read(): AppSettings = try {
        AppSettings(
            theme = prefs.getString(KEY_THEME)?.takeIf { it in THEMES } ?: "system",
            dynamicColour = prefs.getBoolean(KEY_DYNAMIC) ?: true,
            themeId = prefs.getString(KEY_THEME_ID)?.takeIf { it.isNotBlank() && it.length <= 60 } ?: "default",
            themeChosen = !prefs.getString(KEY_THEME_ID).isNullOrBlank(),
            style = AppSettings.cleanStyle(prefs.getString(KEY_STYLE)),
            updateChannel = prefs.getString(KEY_CHANNEL)?.takeIf { it == "stable" || it == "beta" } ?: "stable",
            checkUpdatesOnStart = prefs.getBoolean(KEY_CHECK_START) ?: true,
            defaults = Defaults(
                tab = prefs.getString(KEY_TAB)?.takeIf { it == "iem" || it == "headphone" },
                smooth = prefs.getBoolean(KEY_SMOOTH),
                bands = prefs.getInt(KEY_BANDS)?.takeIf { it in 1..100 },
                device = prefs.getString(KEY_DEVICE),
                maxOut = prefs.getBoolean(KEY_MAX_OUT),
                shelves = prefs.getBoolean(KEY_SHELVES),
                layer = prefs.getBoolean(KEY_LAYER),
            ),
            profiles = readProfiles(),
            showAllUsb = prefs.getBoolean(KEY_SHOW_ALL_USB) ?: false,
            apoFolder = prefs.getString(KEY_APO_FOLDER)?.takeIf { it.isNotBlank() },
        )
    } catch (e: Exception) {
        AppSettings()
    }

    private fun readProfiles(): List<Profile> {
        val text = prefs.getString(KEY_PROFILES) ?: return emptyList()
        return try {
            JSON.decodeFromString(ListSerializer(Profile.serializer()), text)
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * Writes what differs between [a] and [b] (one file write per changed key on desktop, so not everything every time).
     * A save that fails doesn't stop the other keys, so trying again has them all; the first failure is thrown.
     */
    private fun write(a: AppSettings, b: AppSettings) {
        var failed: Exception? = null
        fun save(differs: Boolean, put: () -> Unit) {
            if (differs) try { put() } catch (e: Exception) { if (failed == null) failed = e }
        }
        save(a.theme != b.theme) { prefs.putString(KEY_THEME, b.theme) }
        save(a.dynamicColour != b.dynamicColour) { prefs.putBoolean(KEY_DYNAMIC, b.dynamicColour) }
        save(a.themeId != b.themeId || a.themeChosen != b.themeChosen) { prefs.putString(KEY_THEME_ID, b.themeId) }
        save(a.style != b.style) { prefs.putString(KEY_STYLE, b.style) }
        save(a.updateChannel != b.updateChannel) { prefs.putString(KEY_CHANNEL, b.updateChannel) }
        save(a.checkUpdatesOnStart != b.checkUpdatesOnStart) { prefs.putBoolean(KEY_CHECK_START, b.checkUpdatesOnStart) }
        // a null default removes its key: "leave the engine's own setting alone"
        save(a.defaults.tab != b.defaults.tab) { prefs.putString(KEY_TAB, b.defaults.tab) }
        save(a.defaults.smooth != b.defaults.smooth) { prefs.putBoolean(KEY_SMOOTH, b.defaults.smooth) }
        save(a.defaults.bands != b.defaults.bands) { prefs.putInt(KEY_BANDS, b.defaults.bands) }
        save(a.defaults.device != b.defaults.device) { prefs.putString(KEY_DEVICE, b.defaults.device) }
        save(a.defaults.maxOut != b.defaults.maxOut) { prefs.putBoolean(KEY_MAX_OUT, b.defaults.maxOut) }
        save(a.defaults.shelves != b.defaults.shelves) { prefs.putBoolean(KEY_SHELVES, b.defaults.shelves) }
        save(a.defaults.layer != b.defaults.layer) { prefs.putBoolean(KEY_LAYER, b.defaults.layer) }
        save(a.profiles != b.profiles) { prefs.putString(KEY_PROFILES, JSON.encodeToString(ListSerializer(Profile.serializer()), b.profiles)) }
        save(a.showAllUsb != b.showAllUsb) { prefs.putBoolean(KEY_SHOW_ALL_USB, b.showAllUsb) }
        save(a.apoFolder != b.apoFolder) { prefs.putString(KEY_APO_FOLDER, b.apoFolder) }
        failed?.let { throw it }
    }

    companion object {
        /** The store's name: the SharedPreferences file today's Android app already uses. Do not rename. */
        const val PREFS = "squigmatch_settings"
        private const val KEY_THEME = "theme"
        private const val KEY_DYNAMIC = "dynamic_colour"
        private const val KEY_THEME_ID = "theme_id"
        private const val KEY_STYLE = "style"
        const val KEY_SHOW_ALL_USB = "device_show_all_usb"
        const val KEY_CHANNEL = "update_channel"
        const val KEY_CHECK_START = "check_updates_on_start"
        private const val KEY_TAB = "default_tab"
        private const val KEY_SMOOTH = "default_smooth"
        private const val KEY_BANDS = "default_bands"
        private const val KEY_DEVICE = "default_device"
        private const val KEY_MAX_OUT = "default_max_out"
        private const val KEY_SHELVES = "default_shelves"
        private const val KEY_LAYER = "default_layer"
        private const val KEY_PROFILES = "profiles"
        private const val KEY_APO_FOLDER = "apo_folder"
        val THEMES = listOf("system", "light", "dark", "black")
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}

private val repositories = java.util.WeakHashMap<SettingsFiles, SettingsRepository>()

/**
 * The app settings repository over these files' "squigmatch_settings" store. There is exactly one per [SettingsFiles]
 * (made on the first call, the same instance after): two repositories over one store would each keep a stale copy of
 * the profiles and defaults, so every view model and screen of an app must get its repository from here.
 */
fun SettingsFiles.appSettings(): SettingsRepository = synchronized(repositories) {
    repositories.getOrPut(this) { SettingsRepository(open(SettingsRepository.PREFS), writeExecutor) }
}
