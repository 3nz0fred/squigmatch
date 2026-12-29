package app.squigmatch.shared.apo

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EqDocument
import app.squigmatch.shared.device.resultUnknown
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * The open "Push to Equalizer APO" question: [preview] null when none; [askReplace]: the second one; [askAdmin]:
 * Windows refused the write and nothing changed (the engine's words), so "as administrator?" is asked.
 */
data class ApoPushUi(
    val preview: ApoPreviewDto? = null,
    val askReplace: Boolean = false,
    val askAdmin: String? = null,
    /** The push under way asks Windows for administrator permission. */
    val admin: Boolean = false,
    val busy: Boolean = false,
    /** The profile is being written: the window stays open for it. */
    val pushing: Boolean = false,
    /** Why the last push failed, until the user has seen it or a new one starts. */
    val failure: String? = null,
    /** The profile name and output ("": all of them) being asked about, and the outputs to choose from. */
    val name: String = "",
    val outputGuid: String = "",
    val outputs: List<ApoOutputChoice> = emptyList(),
    /** Why there is no preview for this name and output: choose another. */
    val previewError: String? = null,
    /** The preview is being looked up for a changed name or output: nothing can be confirmed. */
    val checking: Boolean = false,
    /** The config folder the user chose, when the question is about one. */
    val folder: String? = null,
    /** Why the question is asked again: what it showed changed before the push. */
    val notice: String? = null,
) {
    val failed: Boolean get() = failure != null
    /** The question is on screen. */
    val open: Boolean get() = preview != null || previewError != null
}

/** Problems that another name or output gets round, so the question stays open for them. */
private val CHOOSABLE = setOf("apo_reaches_nothing", "apo_reserved_name", "apo_encoding")

/** Both "Push to APO" buttons: preview, ask, push. */
class ApoPushViewModel(
    private val engine: Engine,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** The config folder the user chose; null: the installed one. */
    private val configDir: () -> String? = { null },
    /** How long typing has to stop before the preview is looked up again. */
    private val debounceMs: Long = 250,
) {
    private val _ui = MutableStateFlow(ApoPushUi())
    val ui: StateFlow<ApoPushUi> = _ui.asStateFlow()

    /** One question: the EQ and folder are fixed, the name and output can be changed until the push. */
    private class Asked(val json: String, var name: String, val dir: String?, val say: (String) -> Unit) {
        var guid: String? = null
        /** The answer to "Replace file?", kept for the push as administrator. */
        var overwrite = false
    }

    private var asked: Asked? = null
    private var looking: Job? = null
    private var turn = 0   // only the latest look-up is shown

    /** Looks at what pushing [eq] as [name] would do and opens the question. [say] gets the result or the problem. */
    fun request(name: String, say: (String) -> Unit, eq: () -> EqDocument) {
        if (_ui.value.busy) return
        stopLooking()
        _ui.update { ApoPushUi(busy = true) }
        scope.launch {
            try {
                _ui.value = withContext(io) {
                    val a = Asked(Engine.json.encodeToString(EqDocument.serializer(), eq()), name, configDir(), say)
                    val status = runCatching { Engine.json.decodeFromJsonElement(ApoStatusDto.serializer(), engine.apoDeskStatus(a.dir)) }
                        .getOrNull() ?: ApoStatusDto()
                    val open = ApoPushUi(name = name, outputs = apoOutputChoices(status), folder = a.dir)
                    asked = a
                    try {
                        open.copy(preview = preview(a))
                    } catch (e: Exception) {
                        val message = e.message ?: "Push to APO failed."
                        if (status.found == false) throw Engine.EngineError("$message You can choose the folder in Settings.")
                        if (engine.problemDetails(message)?.code !in CHOOSABLE) throw e
                        open.copy(previewError = message)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.value = ApoPushUi()
                say(e.message ?: "Push to APO failed.")
            }
        }
    }

    /** Another output ("": all of them) for the open question. */
    fun chooseOutput(guid: String) = change(0) { it.copy(outputGuid = guid) }

    /** Another profile name for the open question. */
    fun rename(name: String) = change(debounceMs) { it.copy(name = name) }

    /** Whatever was agreed to was about the old name or output: ask again from a new preview. */
    private fun change(waitMs: Long, edit: (ApoPushUi) -> ApoPushUi) {
        val a = asked ?: return
        if (_ui.value.busy || !_ui.value.open) return
        stopLooking()
        val mine = turn
        _ui.update { edit(it).copy(checking = true, askReplace = false, askAdmin = null, notice = null) }
        a.name = _ui.value.name
        a.guid = _ui.value.outputGuid.ifEmpty { null }
        a.overwrite = false
        looking = scope.launch {
            delay(waitMs)
            val result = withContext(io) { runCatching { preview(a) } }
            if (mine != turn) return@launch
            _ui.update {
                // an error keeps the last preview's place empty, so it can't be confirmed
                it.copy(preview = result.getOrNull(), previewError = result.exceptionOrNull()?.let { e -> e.message ?: "Push to APO failed." }, checking = false)
            }
        }
    }

    private fun preview(a: Asked) = engine.apoDeskPreview(a.json, a.name, a.guid, a.dir)

    private fun stopLooking() {
        turn++
        looking?.cancel()
    }

    /** "Push": a file SquigMatch didn't write gets its own question first. */
    fun confirm() {
        val preview = _ui.value.preview ?: return
        if (_ui.value.busy || _ui.value.checking || _ui.value.askAdmin != null) return
        if (preview.needsOverwrite) _ui.update { it.copy(askReplace = true) } else push(overwrite = false)
    }

    /** "Replace file", after the second question. */
    fun confirmReplace() {
        if (_ui.value.askReplace && !_ui.value.busy) push(overwrite = true)
    }

    /** "Continue as administrator": Windows asks next. */
    fun confirmAdmin() {
        val a = asked ?: return
        if (_ui.value.askAdmin != null && !_ui.value.busy) push(a.overwrite, allowAdmin = true)
    }

    fun cancel() {
        if (_ui.value.busy) return
        if (_ui.value.askAdmin != null) asked?.say?.invoke("Nothing was changed.")
        stopLooking()
        asked = null
        _ui.value = ApoPushUi()
    }

    fun dismissFailure() = _ui.update { it.copy(failure = null) }

    private fun push(overwrite: Boolean, allowAdmin: Boolean = false) {
        val a = asked ?: return
        a.overwrite = overwrite
        val seen = _ui.value.preview?.seen?.ifEmpty { null }
        _ui.update { it.copy(busy = true, pushing = true, admin = allowAdmin, notice = null) }
        scope.launch {
            try {
                val res = withContext(io) { engine.apoDeskPush(a.json, a.name, a.guid, overwrite = overwrite, allowAdmin = allowAdmin, configDir = a.dir, seen = seen) }
                val said = res["message"]?.jsonPrimitive?.contentOrNull
                if (res["needs_admin"]?.jsonPrimitive?.booleanOrNull == true)
                    _ui.update { it.copy(busy = false, pushing = false, admin = false, askReplace = false, askAdmin = said ?: "Nothing was changed.") }
                else finish(a, said ?: "Pushed to Equalizer APO.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val code = withContext(io) { runCatching { engine.problemDetails(e.message.orEmpty())?.code }.getOrNull() }
                if (code == "apo_changed_since_preview") {
                    showAgain(a, e.message.orEmpty())
                    return@launch
                }
                // the file may have appeared since the preview: look again and ask
                val again = if (code != "apo_foreign_file") null else withContext(io) { runCatching { preview(a) }.getOrNull() }
                if (again != null && !overwrite) _ui.update { it.copy(preview = again, busy = false, pushing = false, admin = false, askAdmin = null, askReplace = true) }
                else finish(a, failureText(e), failed = true)
            }
        }
    }

    /** Nothing was written: show what a push would do now; what was agreed to before no longer counts. */
    private suspend fun showAgain(a: Asked, why: String) {
        a.overwrite = false
        val result = withContext(io) { runCatching { preview(a) } }
        _ui.update {
            it.copy(
                preview = result.getOrNull(), previewError = result.exceptionOrNull()?.let { e -> e.message ?: "Push to APO failed." },
                notice = why, busy = false, pushing = false, admin = false, askReplace = false, askAdmin = null,
            )
        }
    }

    private fun failureText(e: Exception): String = if (!resultUnknown(e)) e.message ?: "Push to APO failed."
    else "SquigMatch got no answer, so it isn't known whether Equalizer APO was updated. Check what is playing.\n${e.message.orEmpty()}"

    private fun finish(a: Asked, message: String, failed: Boolean = false) {
        asked = null
        _ui.value = ApoPushUi(failure = message.takeIf { failed })
        a.say(message)
    }
}
