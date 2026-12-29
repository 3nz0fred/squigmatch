package app.squigmatch.shared.platform

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * All settings of the desktop app in one JSON file, `{"<store name>": {"<key>": value}}`, in the app's home directory.
 * Writes go to a temp file that then replaces the real one, so a crash cannot leave half a file. A file that is not
 * valid JSON is moved aside to `<name>.bad` and everything starts empty. A file that can't be read (or moved aside)
 * starts empty too, but is copied aside before the first save replaces it; while that fails, saving fails.
 */
class DesktopSettingsFiles(private val file: File) : SettingsFiles {
    private val lock = Any()
    /** The file on disk holds something that is in no copy yet. */
    private var uncopied = false
    /** The last save didn't reach the disk. */
    private var unsaved = false
    private var root: Map<String, Map<String, JsonPrimitive>> = load()

    override fun open(name: String): SettingsStore = Store(name)

    private val writes: java.util.concurrent.Executor by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "settings-writer").apply { isDaemon = true } }
    }
    override val writeExecutor: java.util.concurrent.Executor get() = writes

    private fun load(): Map<String, Map<String, JsonPrimitive>> {
        if (!file.exists()) return emptyMap()
        var text: String? = null
        for (attempt in 1..5) {   // another program may hold the file for a moment
            text = runCatching { file.readText() }.getOrNull()
            if (text != null) break
            Thread.sleep(100)
        }
        val obj = text?.let { runCatching { JSON.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        if (obj == null) {
            uncopied = text == null || runCatching { Files.move(file.toPath(), aside().toPath()) }.isFailure
            return emptyMap()
        }
        return obj.mapNotNull { (store, v) ->
            val inner = v as? JsonObject ?: return@mapNotNull null
            store to inner.mapNotNull { (k, e) -> (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { k to it } }.toMap()
        }.toMap()
    }

    /** Each damaged or unread file gets its own copy: an earlier one is never replaced. */
    private fun aside(): File = generateSequence(1) { it + 1 }
        .map { File(file.parentFile, file.name + if (it == 1) ".bad" else ".bad$it") }.first { !it.exists() }

    override fun retryFailedSave() {
        writeExecutor.execute { synchronized(lock) { if (unsaved) runCatching { save() } } }
    }

    private fun save() {
        unsaved = true
        if (uncopied) {
            if (file.exists()) Files.copy(file.toPath(), aside().toPath())
            uncopied = false
        }
        val json = JsonObject(root.mapValues { (_, m) -> JsonObject(m) })
        file.absoluteFile.parentFile?.mkdirs()
        val tmp = File(file.absoluteFile.parentFile, file.name + ".tmp")
        tmp.writeText(JSON.encodeToString(JsonElement.serializer(), json))
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)   // replaces in one step: never deletes first
        unsaved = false
    }

    private inner class Store(private val name: String) : SettingsStore {
        private fun get(key: String): JsonPrimitive? = synchronized(lock) { root[name]?.get(key) }

        private fun put(key: String, value: JsonPrimitive?) = synchronized(lock) {
            val inner = (root[name] ?: emptyMap()).toMutableMap()
            if (value == null) inner.remove(key) else inner[key] = value
            root = root.toMutableMap().also { it[name] = inner }
            save()
        }

        override fun contains(key: String) = get(key) != null
        override fun getString(key: String): String? = get(key)?.takeIf { it.isString }?.content
        override fun getBoolean(key: String): Boolean? = get(key)?.takeIf { !it.isString }?.booleanOrNull
        override fun getInt(key: String): Int? = get(key)?.takeIf { !it.isString }?.intOrNull
        override fun getLong(key: String): Long? = get(key)?.takeIf { !it.isString }?.longOrNull
        override fun getFloat(key: String): Float? = get(key)?.takeIf { !it.isString }?.floatOrNull

        override fun putString(key: String, value: String?) = put(key, value?.let { JsonPrimitive(it) })
        override fun putBoolean(key: String, value: Boolean?) = put(key, value?.let { JsonPrimitive(it) })
        override fun putInt(key: String, value: Int?) = put(key, value?.let { JsonPrimitive(it) })
        override fun putLong(key: String, value: Long?) = put(key, value?.let { JsonPrimitive(it) })
        override fun putFloat(key: String, value: Float?) = put(key, value?.let { JsonPrimitive(it) })
        override fun remove(key: String) = put(key, null)
    }

    private companion object {
        val JSON = Json { prettyPrint = true }
    }
}
