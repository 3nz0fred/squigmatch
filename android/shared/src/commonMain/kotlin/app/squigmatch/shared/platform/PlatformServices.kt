package app.squigmatch.shared.platform

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * A named group of saved values (on Android one SharedPreferences file, on desktop one object inside settings.json).
 * Reads return null when the key is missing or holds a different type; nothing here throws on damaged data.
 */
interface SettingsStore {
    fun contains(key: String): Boolean
    fun getString(key: String): String?
    fun getBoolean(key: String): Boolean?
    fun getInt(key: String): Int?
    fun getLong(key: String): Long?
    fun getFloat(key: String): Float?

    fun putString(key: String, value: String?)
    fun putBoolean(key: String, value: Boolean?)
    fun putInt(key: String, value: Int?)
    fun putLong(key: String, value: Long?)
    fun putFloat(key: String, value: Float?)
    fun remove(key: String)
}

/** Opens a [SettingsStore] by file name. Android keeps today's file names ("squigmatch_settings", ...). */
fun interface SettingsFiles {
    fun open(name: String): SettingsStore

    /**
     * Where the saved values are written, when that must not be the caller's thread (desktop: a file write must stay off the
     * window thread); null writes on the calling thread (Android's SharedPreferences apply in the background themselves).
     * One thread, so writes land in the order they were made.
     */
    val writeExecutor: java.util.concurrent.Executor? get() = null

    /** A save that failed is tried once more, on [writeExecutor]: for quitting. */
    fun retryFailedSave() {}
}

class PickedText(val name: String, val text: String)

class PickedBytes(val name: String, val bytes: ByteArray)

/** What opening a file came to: the file, the user backing out (say nothing), or a failure to read it (say [Failed.message]). */
sealed interface OpenResult<out T> {
    data class Picked<T>(val value: T) : OpenResult<T>
    data object Cancelled : OpenResult<Nothing>
    data class Failed(val message: String) : OpenResult<Nothing>
}

/** What saving a file came to: written, the user backing out (say nothing), or a failure to write it. */
sealed interface SaveResult {
    data object Saved : SaveResult
    data object Cancelled : SaveResult
    data class Failed(val message: String) : SaveResult
}

/**
 * Pick and save files. Every call suspends without blocking the caller's thread (the UI thread on both platforms) and
 * says what happened with an [OpenResult] or [SaveResult]; a cancel is not a failure. [extensions] are lower-case without
 * the dot ("txt", "csv"); empty means any.
 */
interface FilePicker {
    suspend fun openTexts(title: String, extensions: List<String>): List<OpenResult<PickedText>> =
        listOf(openText(title, extensions))
    suspend fun openText(title: String, extensions: List<String> = emptyList()): OpenResult<PickedText>
    suspend fun openBytes(title: String, extensions: List<String> = emptyList()): OpenResult<PickedBytes>
    suspend fun saveText(suggestedName: String, text: String, extensions: List<String> = emptyList()): SaveResult
    suspend fun saveBytes(suggestedName: String, bytes: ByteArray, extensions: List<String> = emptyList()): SaveResult
}

interface Clipboard {
    fun copyText(label: String, text: String)
    fun readText(): String?
}

enum class ShareOutcome {
    /** The system share sheet was opened. */
    Shared,
    /** There is no share sheet here: the text went to the clipboard instead, so the UI should say so (a tooltip). */
    CopiedInstead,
    Failed,
}

interface Sharer {
    fun shareText(title: String, text: String): ShareOutcome
}

interface UrlOpener {
    /** Opens an http or https address in the default browser; false when it could not be opened. */
    fun open(url: String): Boolean
}

class PlatformServices(
    val settings: SettingsFiles,
    val files: FilePicker,
    val clipboard: Clipboard,
    val sharer: Sharer,
    val urls: UrlOpener,
)

/** The services of the running app; provided once at the root of each app. */
val LocalPlatformServices = staticCompositionLocalOf<PlatformServices> {
    error("PlatformServices were not provided")
}

/** Map extensions to the file chooser's accepted-types list, shared by both platforms' tests. */
internal fun normalizedExtensions(extensions: List<String>): List<String> =
    extensions.map { it.trim().trimStart('.').lowercase() }.filter { it.isNotEmpty() }.distinct()
