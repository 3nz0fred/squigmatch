package app.squigmatch.shared.match

import app.squigmatch.shared.CurveEntry
import app.squigmatch.shared.Curves
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import app.squigmatch.shared.EngineJson
import app.squigmatch.shared.EngineState
import app.squigmatch.shared.ExportedFile
import app.squigmatch.shared.Filter
import app.squigmatch.shared.FitOutcome
import app.squigmatch.shared.Format
import app.squigmatch.shared.SideState
import app.squigmatch.shared.platform.Clipboard
import app.squigmatch.shared.platform.FilePicker
import app.squigmatch.shared.platform.InMemorySettingsStore
import app.squigmatch.shared.platform.OpenResult
import app.squigmatch.shared.platform.PickedBytes
import app.squigmatch.shared.platform.SaveResult
import app.squigmatch.shared.platform.PickedText
import app.squigmatch.shared.platform.PlatformServices
import app.squigmatch.shared.platform.SettingsFiles
import app.squigmatch.shared.platform.ShareOutcome
import app.squigmatch.shared.platform.Sharer
import app.squigmatch.shared.platform.UrlOpener
import app.squigmatch.shared.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** An engine that records every call and answers from [state]; a function named in [failing] throws like the real bridge does. */
internal open class FakeBridge : EngineBridge {
    val calls: MutableList<Pair<String, List<Any?>>> = java.util.concurrent.CopyOnWriteArrayList()
    var state = EngineState(indexCount = 100, formats = listOf(Format("apo", "Equalizer APO"), Format("wavelet", "Wavelet")))
    val failing = mutableSetOf<String>()
    var curves = listOf(CurveEntry(7, "Harman IE 2019", "Harman IE 2019"), CurveEntry(9, "Diffuse field", "Diffuse field"))
    var exported = ExportedFile("Match.txt", "Preamp: -3 dB")
    var fitOutcome = FitOutcome(ok = true, state = null)
    /** Runs inside a call, as the real bridge does when it restarts the worker (on the calling thread). */
    var during: ((String) -> Unit)? = null
    val json = EngineJson.json

    fun names() = calls.map { it.first }
    fun callsOf(fn: String) = calls.filter { it.first == fn }
    fun settingsSent(): List<JsonObject> = callsOf("set_settings").map { Json.parseToJsonElement(it.second[1].toString()).jsonObject }

    override fun call(fn: String, args: List<Any?>): String {
        calls += fn to args
        during?.invoke(fn)
        if (fn in failing) throw Engine.EngineError("$fn failed")
        return when (fn) {
            "load_index" -> """{"count":1}"""
            "progress" -> ""
            "search" -> "[]"
            "target_curves", "target_curve_list" -> json.encodeToString(ListSerializer(CurveEntry.serializer()), curves)
            "export" -> json.encodeToString(ExportedFile.serializer(), exported)
            "fit_progress" -> "{}"
            "fit" -> json.encodeToString(FitOutcome.serializer(), fitOutcome.copy(state = fitOutcome.state))
            "set_connected_device", "stop" -> "null"
            "browse_brands" -> """["Moondrop","Truthear"]"""
            else -> json.encodeToString(EngineState.serializer(), state)
        }
    }
}

internal class FakePicker : FilePicker {
    var nextOpen: OpenResult<PickedText> = OpenResult.Cancelled
    var nextText: PickedText?
        get() = (nextOpen as? OpenResult.Picked)?.value
        set(v) { nextOpen = if (v == null) OpenResult.Cancelled else OpenResult.Picked(v) }
    var saveOutcome: SaveResult = SaveResult.Saved
    var saveThrows: Throwable? = null
    val saved = mutableListOf<Triple<String, String, List<String>>>()
    val opened = mutableListOf<Pair<String, List<String>>>()
    override suspend fun openText(title: String, extensions: List<String>): OpenResult<PickedText> { opened += title to extensions; return nextOpen }
    override suspend fun openBytes(title: String, extensions: List<String>): OpenResult<PickedBytes> = OpenResult.Cancelled
    override suspend fun saveText(suggestedName: String, text: String, extensions: List<String>): SaveResult { saveThrows?.let { throw it }; saved += Triple(suggestedName, text, extensions); return saveOutcome }
    override suspend fun saveBytes(suggestedName: String, bytes: ByteArray, extensions: List<String>): SaveResult = SaveResult.Cancelled
}

internal class FakeClipboard : Clipboard {
    var text: String? = null
    var label: String? = null
    override fun copyText(label: String, text: String) { this.label = label; this.text = text }
    override fun readText(): String? = text
}

internal class FakeSharer(var outcome: ShareOutcome = ShareOutcome.Shared) : Sharer {
    val shared = mutableListOf<Pair<String, String>>()
    override fun shareText(title: String, text: String): ShareOutcome { shared += title to text; return outcome }
}

internal class Rig(
    val replay: ReplayPolicy = ReplayPolicy.Replay,
    val store: InMemorySettingsStore = InMemorySettingsStore(),
    val bridge: FakeBridge = FakeBridge(),
    val picker: FakePicker = FakePicker(),
    val clipboard: FakeClipboard = FakeClipboard(),
    val sharer: FakeSharer = FakeSharer(),
    kind: String = "iem",
    val uiDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Unconfined,
    io: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Unconfined,
    val repo: SettingsRepository = SettingsRepository(store),
    collectMessages: Boolean = true,
) {
    val scope = CoroutineScope(SupervisorJob() + uiDispatcher)
    val services = PlatformServices(
        settings = SettingsFiles { store }, files = picker, clipboard = clipboard, sharer = sharer,
        urls = object : UrlOpener { override fun open(url: String) = false },
    )
    val vm = MatchViewModel(Engine(bridge), scope, io, kind, replay, services, repo, now = { 1234L })
    val messages = mutableListOf<String>().also { list -> if (collectMessages) scope.launch { vm.messages.collect { list += it } } }
    fun started() = apply { on { start() } }
    /** Runs [block] on the view model like the UI does (its dispatcher), so a threaded test never touches its state from the JUnit thread. */
    fun <T> on(block: MatchViewModel.() -> T): T = kotlinx.coroutines.runBlocking(uiDispatcher) { vm.block() }
    /** A drain barrier: the calls already asked for have started, and every one waiting for its turn has finished and shown its result. */
    fun drain() { on { }; kotlinx.coroutines.runBlocking { vm.awaitIdle() }; on { } }
    fun close() = scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
}

internal fun loadedSide(short: String = "Blessing 2", variant: Int = 0, every: Boolean = false) =
    SideState(loaded = true, describe = short, short = short, variants = listOf("Default", "Alt"), variant = variant, every = every)

internal fun fittedCurves() = Curves(filters = listOf(Filter("PK", 100.0, 2.0, 1.0)), preamp = -2.0, errorBefore = 2.0, errorAfter = 0.4)
