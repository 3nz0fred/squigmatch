package app.squigmatch.android.platform

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import app.squigmatch.shared.platform.Clipboard
import app.squigmatch.shared.platform.FilePicker
import app.squigmatch.shared.platform.OpenResult
import app.squigmatch.shared.platform.PickedBytes
import app.squigmatch.shared.platform.PickedText
import app.squigmatch.shared.platform.PlatformServices
import app.squigmatch.shared.platform.SaveResult
import app.squigmatch.shared.platform.SettingsFiles
import app.squigmatch.shared.platform.SettingsStore
import app.squigmatch.shared.platform.ShareOutcome
import app.squigmatch.shared.platform.Sharer
import app.squigmatch.shared.platform.UrlOpener
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** The SharedPreferences files today's Android app already uses. Do not rename: saved values live under these names. */
object PrefFiles {
    const val SETTINGS = "squigmatch_settings"
    const val UI = "squigmatch_ui"
    const val DEVICE_EQ = "device_eq"
    const val EQ_HINTS = "eq_hints"
}

/** Every key of those files, as the existing code writes them (the inventory the compatibility tests check). */
object PrefKeys {
    val settings = listOf(
        "theme", "dynamic_colour", "theme_id", "style", "update_channel", "check_updates_on_start",
        "default_tab", "default_smooth", "default_bands", "default_device", "default_max_out", "default_shelves",
        "default_layer", "profiles",
    )
    const val GRAPH_COLOURS = "graph_colours"      // in PrefFiles.UI
    const val SHOW_ALL_USB = "show_all_usb"        // in PrefFiles.DEVICE_EQ
    const val SHOW_BLUETOOTH = "show_bluetooth"    // in PrefFiles.DEVICE_EQ
    const val KNOB_GESTURE = "knob_gesture"        // in PrefFiles.EQ_HINTS
}

/** A [SettingsStore] over one SharedPreferences file: the same file, keys and native types as before. */
class AndroidSettingsStore(private val prefs: SharedPreferences) : SettingsStore {
    private inline fun <T> read(key: String, get: () -> T): T? =
        if (!prefs.contains(key)) null else try { get() } catch (e: ClassCastException) { null }

    override fun contains(key: String) = prefs.contains(key)
    override fun getString(key: String): String? = read(key) { prefs.getString(key, null) }
    override fun getBoolean(key: String): Boolean? = read(key) { prefs.getBoolean(key, false) }
    override fun getInt(key: String): Int? = read(key) { prefs.getInt(key, 0) }
    override fun getLong(key: String): Long? = read(key) { prefs.getLong(key, 0L) }
    override fun getFloat(key: String): Float? = read(key) { prefs.getFloat(key, 0f) }

    private fun edit(key: String, value: Any?) {
        prefs.edit().apply {
            when (value) {
                null -> remove(key)
                is String -> putString(key, value)
                is Boolean -> putBoolean(key, value)
                is Int -> putInt(key, value)
                is Long -> putLong(key, value)
                is Float -> putFloat(key, value)
            }
        }.apply()
    }

    override fun putString(key: String, value: String?) = edit(key, value)
    override fun putBoolean(key: String, value: Boolean?) = edit(key, value)
    override fun putInt(key: String, value: Int?) = edit(key, value)
    override fun putLong(key: String, value: Long?) = edit(key, value)
    override fun putFloat(key: String, value: Float?) = edit(key, value)
    override fun remove(key: String) = edit(key, null)
}

class AndroidSettingsFiles(private val prefsFor: (String) -> SharedPreferences) : SettingsFiles {
    constructor(context: Context) : this({ name -> context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE) })

    override fun open(name: String): SettingsStore = AndroidSettingsStore(prefsFor(name))

    companion object {
        @Volatile private var process: AndroidSettingsFiles? = null

        /** The one settings-files object of this process: its [app.squigmatch.shared.settings.appSettings] is the one repository every screen and view model shares. */
        fun of(context: Context): AndroidSettingsFiles =
            process ?: synchronized(this) { process ?: AndroidSettingsFiles(context.applicationContext).also { process = it } }
    }
}

/** Launches the system's document screens and returns the chosen address as text (a content:// URI). The Activity side is [ActivityResultBridge]. */
interface DocumentLauncher {
    suspend fun pickToOpen(mimeTypes: List<String>): String?
    suspend fun pickToCreate(mimeType: String, suggestedName: String): String?
}

/** Reads and writes the chosen documents. Blocking: callers run it off the main thread. */
interface DocumentIo {
    fun displayName(uri: String): String
    fun readBytes(uri: String): ByteArray
    fun writeBytes(uri: String, bytes: ByteArray)
}

class ContentResolverIo(private val context: Context) : DocumentIo {
    override fun displayName(uri: String): String = Uri.parse(uri).let { uri ->
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: uri.lastPathSegment.orEmpty()
        }

    override fun readBytes(uri: String): ByteArray = context.contentResolver.openInputStream(Uri.parse(uri))!!.use { it.readBytes() }

    override fun writeBytes(uri: String, bytes: ByteArray) {
        context.contentResolver.openOutputStream(Uri.parse(uri), "wt")!!.use { it.write(bytes) }
    }
}

/**
 * The one document request waiting for the system's answer. It belongs to the process (owned by [SwitchingServices]), not to an
 * Activity: when the Activity is recreated (a rotation) in the middle of a pick, the new Activity's launchers (registered with
 * the same keys in the same order) deliver the result here and the original caller resumes. One request at a time; a second
 * one resumes the first with null (Cancelled).
 *
 * Known limit (accepted for the beta): this lives in the process, so if the system kills the process while the picker is open, the
 * pick is lost (the app restarts without the pending request and the result has nobody to go to). The user just picks again.
 */
class PendingResult {
    private var pending: CancellableContinuation<String?>? = null

    /** The system's answer ([uri] null: backed out). Resumes the waiting caller, if any. */
    @Synchronized fun finish(uri: String?) {
        val p = pending
        pending = null
        if (p != null && p.isActive) p.resume(uri)
    }

    /** True while a request waits. */
    @Synchronized fun isWaiting(): Boolean = pending?.isActive == true

    suspend fun request(launch: () -> Unit): String? = suspendCancellableCoroutine { cont ->
        synchronized(this) {
            pending?.takeIf { it.isActive }?.resume(null)
            pending = cont
        }
        cont.invokeOnCancellation { synchronized(this) { if (pending === cont) pending = null } }
        launch()
    }
}

/**
 * Registers the open and create launchers once (build it in Activity.onCreate, before the Activity starts). The request that
 * waits for the answer is [pending], kept outside the Activity, so a new Activity's bridge can deliver the old one's result.
 */
class ActivityResultBridge(activity: ComponentActivity, private val pending: PendingResult = PendingResult()) : DocumentLauncher {
    private val opener: ActivityResultLauncher<Array<String>> =
        activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { pending.finish(it?.toString()) }
    private val creator: ActivityResultLauncher<Pair<String, String>> =
        activity.registerForActivityResult(CreateAnyDocument()) { pending.finish(it?.toString()) }

    override suspend fun pickToOpen(mimeTypes: List<String>): String? = pending.request { opener.launch(mimeTypes.toTypedArray()) }
    override suspend fun pickToCreate(mimeType: String, suggestedName: String): String? =
        pending.request { creator.launch(mimeType to suggestedName) }

    /** Create-document with the MIME type chosen per call: the input is (mime type, suggested name). */
    private class CreateAnyDocument : ActivityResultContract<Pair<String, String>, Uri?>() {
        override fun createIntent(context: Context, input: Pair<String, String>): Intent =
            Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(input.first).putExtra(Intent.EXTRA_TITLE, input.second)

        override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
            if (resultCode == Activity.RESULT_OK) intent?.data else null
    }
}

/** Open and save through the system document screens. File and extension to MIME mapping is [mimeFor]. */
class AndroidFilePicker(private val launcher: DocumentLauncher, private val io: DocumentIo) : FilePicker {
    override suspend fun openText(title: String, extensions: List<String>): OpenResult<PickedText> =
        when (val r = openBytes(title, extensions)) {
            is OpenResult.Picked -> OpenResult.Picked(PickedText(r.value.name, r.value.bytes.decodeToString()))
            OpenResult.Cancelled -> OpenResult.Cancelled
            is OpenResult.Failed -> r
        }

    override suspend fun openBytes(title: String, extensions: List<String>): OpenResult<PickedBytes> {
        val uri = launcher.pickToOpen(openMimes(extensions)) ?: return OpenResult.Cancelled
        return withContext(Dispatchers.IO) {
            try { OpenResult.Picked(PickedBytes(io.displayName(uri), io.readBytes(uri))) }
            catch (e: Exception) { OpenResult.Failed(e.message ?: "Could not read the file.") }
        }
    }

    override suspend fun saveText(suggestedName: String, text: String, extensions: List<String>): SaveResult =
        saveBytes(suggestedName, text.encodeToByteArray(), extensions)

    override suspend fun saveBytes(suggestedName: String, bytes: ByteArray, extensions: List<String>): SaveResult {
        val uri = launcher.pickToCreate(mimeFor(suggestedName, extensions), suggestedName) ?: return SaveResult.Cancelled
        return withContext(Dispatchers.IO) {
            try { io.writeBytes(uri, bytes); SaveResult.Saved }
            catch (e: Exception) { SaveResult.Failed(e.message ?: "Could not write the file.") }
        }
    }

    companion object {
        private val KNOWN = mapOf(
            "txt" to "text/plain", "csv" to "text/csv", "json" to "application/json", "wav" to "audio/wav",
            "png" to "image/png", "mp3" to "audio/mpeg", "flac" to "audio/flac", "zip" to "application/zip", "xml" to "application/xml",
        )

        fun mimeFor(name: String, extensions: List<String>): String {
            val ext = name.substringAfterLast('.', "").lowercase().ifEmpty { extensions.firstOrNull()?.trimStart('.')?.lowercase().orEmpty() }
            return KNOWN[ext] ?: "application/octet-stream"
        }

        /** The types to offer when opening: the known ones for the extensions, plus a catch-all as the old screens did. */
        fun openMimes(extensions: List<String>): List<String> =
            (extensions.mapNotNull { KNOWN[it.trimStart('.').lowercase()] } + "*/*").distinct()
    }
}

class AndroidClipboard(private val context: Context) : Clipboard {
    private val manager get() = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    override fun copyText(label: String, text: String) {
        manager.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    override fun readText(): String? = runCatching {
        manager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
    }.getOrNull()
}

class AndroidSharer(private val context: Context) : Sharer {
    override fun shareText(title: String, text: String): ShareOutcome = runCatching {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        context.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        ShareOutcome.Shared
    }.getOrDefault(ShareOutcome.Failed)
}

class AndroidUrlOpener(private val context: Context) : UrlOpener {
    override fun open(url: String): Boolean {
        val uri = runCatching { Uri.parse(url.trim()) }.getOrNull() ?: return false
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return false
        return runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
    }
}

/** Build in Activity.onCreate (the launchers must be registered before the Activity starts). */
fun androidPlatformServices(activity: ComponentActivity, pending: PendingResult = PendingResult()): PlatformServices {
    val app = activity.applicationContext
    return PlatformServices(
        settings = AndroidSettingsFiles.of(app),
        files = AndroidFilePicker(ActivityResultBridge(activity, pending), ContentResolverIo(app)),
        clipboard = AndroidClipboard(app),
        sharer = AndroidSharer(app),
        urls = AndroidUrlOpener(app),
    )
}

/**
 * The services the Match view models hold. The view models live across a screen rotation but the file-picker launchers belong
 * to one Activity, so the view models get these stable ones, which pass every call to the services of the Activity that is
 * showing now ([attach], from onCreate). Between an Activity finishing and the next one starting a pick says so and a save
 * fails, instead of waiting for a screen that will not answer; a rotation is not that case (the new Activity attaches at once and the
 * request waiting is kept, see [pending]). Settings, the clipboard and the URL opener do not need an
 * Activity and are the process's own.
 */
class SwitchingServices(
    settings: SettingsFiles, clipboard: Clipboard, sharer: Sharer, urls: UrlOpener,
) {
    @Volatile private var current: PlatformServices? = null

    /** The document request that is waiting for the system (see [PendingResult]); every Activity's launchers deliver to it. */
    val pending = PendingResult()

    /** The Activity now on screen: its services take over from the last one's. */
    fun attach(services: PlatformServices) { current = services }

    /**
     * The Activity is going away for good (finishing, not a rotation): a request still waiting is answered as cancelled, and
     * its services are dropped so the old Activity is not held.
     */
    fun detach(services: PlatformServices) {
        // only the Activity on screen may cancel the pick: a second instance finishing must not cancel the live one's
        if (current !== services) return
        current = null
        pending.finish(null)
    }

    private val noScreen = "The app has no screen to ask on (it is closing)."

    val services: PlatformServices = PlatformServices(
        settings = settings,
        files = object : FilePicker {
            override suspend fun openText(title: String, extensions: List<String>): OpenResult<PickedText> =
                current?.files?.openText(title, extensions) ?: OpenResult.Failed(noScreen)
            override suspend fun openBytes(title: String, extensions: List<String>): OpenResult<PickedBytes> =
                current?.files?.openBytes(title, extensions) ?: OpenResult.Failed(noScreen)
            override suspend fun saveText(suggestedName: String, text: String, extensions: List<String>): SaveResult =
                current?.files?.saveText(suggestedName, text, extensions) ?: SaveResult.Failed(noScreen)
            override suspend fun saveBytes(suggestedName: String, bytes: ByteArray, extensions: List<String>): SaveResult =
                current?.files?.saveBytes(suggestedName, bytes, extensions) ?: SaveResult.Failed(noScreen)
        },
        clipboard = clipboard,
        sharer = sharer,
        urls = urls,
    )

    companion object {
        @Volatile private var process: SwitchingServices? = null

        /** The one of this process. */
        fun of(context: Context): SwitchingServices =
            process ?: synchronized(this) {
                process ?: context.applicationContext.let { app ->
                    SwitchingServices(AndroidSettingsFiles.of(app), AndroidClipboard(app), AndroidSharer(app), AndroidUrlOpener(app))
                }.also { process = it }
            }
    }
}
