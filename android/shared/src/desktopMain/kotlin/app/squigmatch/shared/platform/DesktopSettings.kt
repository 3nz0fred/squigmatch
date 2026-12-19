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
 * valid JSON is moved aside to `<name>.bad` and everything starts empty.
 */
class DesktopSettingsFiles(private val file: File) : SettingsFiles {
    private val lock = Any()
    private var root: Map<String, Map<String, JsonPrimitive>> = load()

    override fun open(name: String): SettingsStore = Store(name)

    private val writes: java.util.concurrent.Executor by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "settings-writer").apply { isDaemon = true } }
    }
    override val writeExecutor: java.util.concurrent.Executor get() = writes

    private fun load(): Map<String, Map<String, JsonPrimitive>> {
        if (!file.exists()) return emptyMap()
        val obj = try {
            JSON.parseToJsonElement(file.readText()) as? JsonObject
        } catch (e: Exception) {
            null
        }
        if (obj == null) {
            runCatching { Files.move(file.toPath(), File(file.parentFile, file.name + ".bad").toPath(), StandardCopyOption.REPLACE_EXISTING) }
            return emptyMap()
        }
        return obj.mapNotNull { (store, v) ->
            val inner = v as? JsonObject ?: return@mapNotNull null
            store to inner.mapNotNull { (k, e) -> (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { k to it } }.toMap()
        }.toMap()
    }

    private fun save() {
        val json = JsonObject(root.mapValues { (_, m) -> JsonObject(m) })
        file.absoluteFile.parentFile?.mkdirs()
        val tmp = File(file.absoluteFile.parentFile, file.name + ".tmp")
        tmp.writeText(JSON.encodeToString(JsonElement.serializer(), json))
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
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
