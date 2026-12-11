package app.squigmatch.android.ui

import android.content.Context
import android.content.SharedPreferences
import app.squigmatch.android.CurveRef
import app.squigmatch.android.Limits
import app.squigmatch.android.Prefs
import app.squigmatch.android.ui.theme.StyleSpecs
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

data class AppSettings(
    val theme: String = "system",            // "system" | "light" | "dark" | "black"
    val dynamicColour: Boolean = true,
    val themeId: String = "default",         // colour theme: "default", a preset id, or "custom:<name>"
    val style: String = "current",           // visual style: "current" | "glass"
    val updateChannel: String = "stable",    // "stable" | "beta"
    val checkUpdatesOnStart: Boolean = true,
    val defaults: Defaults = Defaults(),
    val profiles: List<Profile> = emptyList(),
) {
    /** These settings with the visual style set to [name]; anything unknown becomes "current". */
    fun withStyle(name: String): AppSettings = copy(style = cleanStyle(name))

    companion object {
        /** A saved style value made safe: anything but "glass" (including null) is "current". */
        fun cleanStyle(raw: String?): String = if (raw == StyleSpecs.GLASS) StyleSpecs.GLASS else StyleSpecs.CURRENT
    }
}

/** Whether the Glass choice can be picked: only when its values were read. */
fun styleChoiceEnabled(values: app.squigmatch.android.ui.theme.GlassValues?): Boolean = values != null

/**
 * App settings in SharedPreferences "squigmatch_settings". Every read and write is guarded: a damaged
 * value falls back to its default instead of crashing.
 */
class SettingsRepository(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    /** Applies [change] to the current settings and saves the result. */
    fun update(change: (AppSettings) -> AppSettings) {
        val next = change(_settings.value)
        _settings.value = next
        write(next)
    }

    private fun read(): AppSettings = try {
        AppSettings(
            theme = prefs.getString(KEY_THEME, null)?.takeIf { it in THEMES } ?: "system",
            dynamicColour = prefs.getBoolean(KEY_DYNAMIC, true),
            themeId = prefs.getString(KEY_THEME_ID, null)?.takeIf { it.isNotBlank() && it.length <= 60 } ?: "default",
            style = AppSettings.cleanStyle(prefs.getString(KEY_STYLE, null)),
            updateChannel = prefs.getString(KEY_CHANNEL, null)?.takeIf { it == "stable" || it == "beta" } ?: "stable",
            checkUpdatesOnStart = prefs.getBoolean(KEY_CHECK_START, true),
            defaults = Defaults(
                tab = prefs.getString(KEY_TAB, null)?.takeIf { it == "iem" || it == "headphone" },
                smooth = optBool(KEY_SMOOTH),
                bands = optInt(KEY_BANDS)?.takeIf { it in 1..100 },
                device = prefs.getString(KEY_DEVICE, null),
                maxOut = optBool(KEY_MAX_OUT),
                shelves = optBool(KEY_SHELVES),
                layer = optBool(KEY_LAYER),
            ),
            profiles = readProfiles(),
        )
    } catch (e: Exception) {
        AppSettings()
    }

    private fun readProfiles(): List<Profile> {
        val text = prefs.getString(KEY_PROFILES, null) ?: return emptyList()
        return try {
            JSON.decodeFromString(ListSerializer(Profile.serializer()), text)
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun write(s: AppSettings) {
        prefs.edit().apply {
            putString(KEY_THEME, s.theme)
            putBoolean(KEY_DYNAMIC, s.dynamicColour)
            putString(KEY_THEME_ID, s.themeId)
            putString(KEY_STYLE, s.style)
            putString(KEY_CHANNEL, s.updateChannel)
            putBoolean(KEY_CHECK_START, s.checkUpdatesOnStart)
            putOptString(KEY_TAB, s.defaults.tab)
            putOptBool(KEY_SMOOTH, s.defaults.smooth)
            putOptInt(KEY_BANDS, s.defaults.bands)
            putOptString(KEY_DEVICE, s.defaults.device)
            putOptBool(KEY_MAX_OUT, s.defaults.maxOut)
            putOptBool(KEY_SHELVES, s.defaults.shelves)
            putOptBool(KEY_LAYER, s.defaults.layer)
            putString(KEY_PROFILES, JSON.encodeToString(ListSerializer(Profile.serializer()), s.profiles))
        }.apply()
    }

    private fun optInt(key: String): Int? = if (prefs.contains(key)) prefs.getInt(key, 0) else null
    private fun optBool(key: String): Boolean? = if (prefs.contains(key)) prefs.getBoolean(key, false) else null

    private fun SharedPreferences.Editor.putOptInt(key: String, v: Int?) = if (v == null) remove(key) else putInt(key, v)
    private fun SharedPreferences.Editor.putOptBool(key: String, v: Boolean?) = if (v == null) remove(key) else putBoolean(key, v)
    private fun SharedPreferences.Editor.putOptString(key: String, v: String?) = if (v == null) remove(key) else putString(key, v)

    companion object {
        private const val PREFS = "squigmatch_settings"
        private const val KEY_THEME = "theme"
        private const val KEY_DYNAMIC = "dynamic_colour"
        private const val KEY_THEME_ID = "theme_id"
        private const val KEY_STYLE = "style"
        private const val KEY_CHANNEL = "update_channel"
        private const val KEY_CHECK_START = "check_updates_on_start"
        private const val KEY_TAB = "default_tab"
        private const val KEY_SMOOTH = "default_smooth"
        private const val KEY_BANDS = "default_bands"
        private const val KEY_DEVICE = "default_device"
        private const val KEY_MAX_OUT = "default_max_out"
        private const val KEY_SHELVES = "default_shelves"
        private const val KEY_LAYER = "default_layer"
        private const val KEY_PROFILES = "profiles"
        val THEMES = listOf("system", "light", "dark", "black")
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
