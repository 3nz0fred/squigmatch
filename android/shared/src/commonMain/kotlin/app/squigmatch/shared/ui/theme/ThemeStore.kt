package app.squigmatch.shared.ui.theme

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
 * load. A file that is not JSON at all is moved aside to "themes.json.bad" (then ".bad2", ...) and the list starts
 * empty with a message; single entries that are bad are skipped with a message, and the file is copied aside before
 * the first save drops them. A file that can't be read is left alone: saving fails until a [load] has read it.
 */
class ThemeStore(private val file: File) {
    /** The last [load] could not read the file, so what is in it is not known. */
    var unread = false
        private set
    /** The file on disk holds something that is in no copy yet. */
    private var uncopied = false

    fun load(): StoredThemes {
        unread = false
        uncopied = false
        if (!file.exists()) return StoredThemes(emptyList())
        var text: String? = null
        for (attempt in 1..3) {   // another program may hold the file for a moment
            text = runCatching { file.readText() }.getOrNull()
            if (text != null) break
            Thread.sleep(100)
        }
        if (text == null) {
            unread = true
            return StoredThemes(emptyList(), UNREAD_MESSAGE)
        }
        val root = runCatching { JSON.parseToJsonElement(text) as? JsonObject }.getOrNull()
        val list = root?.get("themes") as? JsonArray
        if (list == null) {
            uncopied = !runCatching { file.renameTo(aside()) }.getOrDefault(false)
            return StoredThemes(emptyList(), "Your saved themes could not be read, so they were reset.")
        }
        val seen = HashSet<String>()
        var skipped = 0
        val themes = list.mapNotNull { item ->
            val spec = ThemeSpecs.clean(item)?.copy(id = null, legacy = false)      // an explicitly saved level stays
            if (spec == null || !seen.add(spec.name.lowercase()) || seen.size > MAX_THEMES) { skipped++; null } else spec
        }
        uncopied = skipped > 0
        return StoredThemes(themes, if (skipped > 0) "$skipped saved theme(s) could not be read and were skipped." else null)
    }

    /** Each damaged or incomplete file gets its own copy: an earlier one is never replaced. */
    private fun aside(): File = generateSequence(1) { it + 1 }
        .map { File(file.parentFile, file.name + if (it == 1) ".bad" else ".bad$it") }.first { !it.exists() }

    /** The new list is written beside the file and then takes its place: a save that fails leaves the old file. */
    fun save(themes: List<ThemeSpec>): Boolean = !unread && try {
        if (uncopied) {
            if (file.exists()) file.copyTo(aside())
            uncopied = false
        }
        val root = JsonObject(mapOf("version" to JsonPrimitive(1), "themes" to JsonArray(themes.map { it.toJson() })))
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(JSON.encodeToString(JsonObject.serializer(), root))
        replace(tmp, file)
        true
    } catch (e: Throwable) {   // also the missing java.nio classes of Android 7, which only a failed rename reaches
        false
    }

    /**
     * Android's rename replaces a file in one step; Windows refuses to, so the desktop needs [java.nio.file.Files.move].
     * It must be ATOMIC_MOVE: a plain replacing move deletes the old file before it renames the new one.
     */
    private fun replace(from: File, to: File) {
        if (from.renameTo(to)) return
        java.nio.file.Files.move(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        const val MAX_THEMES = 50
        const val UNREAD_MESSAGE = "Your saved themes could not be read, so nothing is saved over them."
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

    /** [base], or [base] with the first number that makes a new name: what a new theme is called. */
    fun freeName(themes: List<ThemeSpec>, base: String): String =
        generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { !nameTaken(themes, it) }

    fun duplicateName(themes: List<ThemeSpec>, base: String): String {
        // The base is shortened, never the ending, so every number makes a new name.
        fun named(ending: String) = clean(base).take(ThemeSpecs.MAX_NAME - ending.length).trimEnd() + ending
        var name = named(" copy")
        var i = 2
        while (nameTaken(themes, name)) name = named(" copy ${i++}")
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
