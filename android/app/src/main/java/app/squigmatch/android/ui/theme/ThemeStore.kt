package app.squigmatch.android.ui.theme

import android.app.Application
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

/** What [ThemeStore.load] found: the themes that were readable, and a message when something was not. */
data class StoredThemes(val themes: List<ThemeSpec>, val message: String? = null)

/**
 * The user's own colour themes, saved as one JSON file ("themes.json" in the app's files directory), the same way
 * the PC app keeps them in ui.json: `{"version": 1, "themes": [{name, seed, ...}]}`. Everything is validated on
 * load. A file that is not JSON at all is renamed to "themes.json.bad" and the list starts empty with a message;
 * single entries that are bad are skipped with a message.
 */
class ThemeStore(private val file: File) {
    fun load(): StoredThemes {
        if (!file.exists()) return StoredThemes(emptyList())
        val root = try {
            JSON.parseToJsonElement(file.readText()) as? JsonObject
        } catch (e: Exception) {
            null
        }
        val list = root?.get("themes") as? JsonArray
        if (list == null) {
            runCatching { file.renameTo(File(file.parentFile, file.name + ".bad")) }
            return StoredThemes(emptyList(), "Your saved themes could not be read, so they were reset.")
        }
        val seen = HashSet<String>()
        var skipped = 0
        val themes = list.mapNotNull { item ->
            val spec = ThemeSpecs.clean(item)?.copy(id = null, legacy = false)      // an explicitly saved level stays
            if (spec == null || !seen.add(spec.name.lowercase()) || seen.size > MAX_THEMES) { skipped++; null } else spec
        }
        return StoredThemes(themes, if (skipped > 0) "$skipped saved theme(s) could not be read and were skipped." else null)
    }

    fun save(themes: List<ThemeSpec>): Boolean = try {
        val root = JsonObject(mapOf("version" to JsonPrimitive(1), "themes" to JsonArray(themes.map { it.toJson() })))
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(JSON.encodeToString(JsonObject.serializer(), root))
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) } else true
    } catch (e: Exception) {
        false
    }

    companion object {
        const val MAX_THEMES = 50
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}

/** Pure list operations behind Save as / Rename / Duplicate / Delete, so they can be tested. Names are unique, ignoring case. */
object ThemeLibrary {
    fun clean(name: String): String = name.trim().take(ThemeSpecs.MAX_NAME)

    fun nameTaken(themes: List<ThemeSpec>, name: String, except: String? = null) =
        themes.any { it.name.equals(name, ignoreCase = true) && !it.name.equals(except, ignoreCase = true) }

    /**
     * Saves [spec] under [name] (replacing a theme of that name). Null when the name is empty or the list is full. The copy
     * derives its colourfulness (a copy of a preset does not keep the preset's level) unless [level] (0-3) says otherwise.
     */
    fun saveAs(themes: List<ThemeSpec>, name: String, spec: ThemeSpec, level: Int? = null): List<ThemeSpec>? {
        val n = clean(name)
        if (n.isEmpty()) return null
        val others = themes.filterNot { it.name.equals(n, ignoreCase = true) }
        if (others.size >= ThemeStore.MAX_THEMES) return null
        return (others + spec.copy(name = n, id = null, legacy = false, level = level?.takeIf { it in 0..3 })).sortedBy { it.name.lowercase() }
    }

    /** Null when [to] is empty or taken by another theme, or [from] does not exist. */
    fun rename(themes: List<ThemeSpec>, from: String, to: String): List<ThemeSpec>? {
        val n = clean(to)
        val spec = themes.firstOrNull { it.name == from } ?: return null
        if (n.isEmpty() || nameTaken(themes, n, except = from)) return null
        return (themes.filterNot { it.name == from } + spec.copy(name = n)).sortedBy { it.name.lowercase() }
    }

    fun duplicateName(themes: List<ThemeSpec>, base: String): String {
        var name = clean("$base copy")
        var i = 2
        while (nameTaken(themes, name)) name = clean("$base copy $i").also { i++ }
        return name
    }

    fun delete(themes: List<ThemeSpec>, name: String): List<ThemeSpec> = themes.filterNot { it.name == name }
}

/** The theme ids the settings store: "default", a preset's id, or "custom:<name>". */
const val CUSTOM_PREFIX = "custom:"

/** Presets and the user's themes, as the Settings screen and the theme editor use them. */
data class ThemeState(val presets: List<ThemeSpec> = emptyList(), val custom: List<ThemeSpec> = emptyList(), val message: String? = null) {
    /** Themes in Appearance gallery order: built-in presets (in themes.json order) followed by custom themes. */
    val gallery: List<ThemeSpec> get() = presets + custom

    fun find(id: String): ThemeSpec? =
        if (id.startsWith(CUSTOM_PREFIX)) custom.firstOrNull { it.name == id.removePrefix(CUSTOM_PREFIX) }
        else presets.firstOrNull { it.id == id }
}

/** Holds [ThemeState] and saves changes. Presets come from the shared themes.json packed into the app's assets. */
class ThemeController(app: Application) {
    private val store = ThemeStore(File(app.filesDir, "themes.json"))
    private val _state: MutableStateFlow<ThemeState>
    val state: StateFlow<ThemeState> get() = _state.asStateFlow()

    init {
        val presets = try {
            ThemeSpecs.presets(app.assets.open("themes.json").bufferedReader().use { it.readText() })
        } catch (e: Exception) {
            emptyList()
        }
        val stored = store.load()
        _state = MutableStateFlow(ThemeState(presets, stored.themes, stored.message))
    }

    /** Applies [change] to the user's themes and saves them; false when it was refused or the disk failed. */
    fun update(change: (List<ThemeSpec>) -> List<ThemeSpec>?): Boolean {
        val next = change(_state.value.custom) ?: return false
        if (!store.save(next)) {
            _state.value = _state.value.copy(message = "The theme could not be saved.")
            return false
        }
        _state.value = _state.value.copy(custom = next, message = null)
        return true
    }

    fun dismissMessage() { _state.value = _state.value.copy(message = null) }
}
