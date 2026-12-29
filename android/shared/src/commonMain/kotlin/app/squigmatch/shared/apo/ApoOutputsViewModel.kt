package app.squigmatch.shared.apo

import app.squigmatch.shared.Engine
import app.squigmatch.shared.device.resultUnknown
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
 * Settings' list of the outputs that use a SquigMatch profile. [confirm]: the row "Remove" was pressed on, being asked
 * about; [askAdmin]: Windows refused the write and nothing changed (the engine's words).
 */
data class ApoOutputsUi(
    val loading: Boolean = false,
    /** Null until the folder has been looked at. */
    val found: Boolean? = null,
    val configDir: String = "",
    val hasConfig: Boolean = true,
    val readable: Boolean = true,
    val assignments: List<ApoAssignmentDto> = emptyList(),
    val confirm: ApoAssignmentDto? = null,
    val askAdmin: String? = null,
    /** config.txt is being written: the window stays open for it. */
    val removing: Boolean = false,
    /** The removal under way asks Windows for administrator permission. */
    val admin: Boolean = false,
    /** How the last removal ended, when it went well or was given up. */
    val message: String? = null,
    /** Why the last removal failed, until the user has seen it. */
    val failure: String? = null,
    val checkFailed: Boolean = false,
) {
    val failed: Boolean get() = failure != null
}

class ApoOutputsViewModel(
    private val engine: Engine,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** The config folder the user chose; null: the installed one. */
    private val configDir: () -> String? = { null },
) {
    private val _ui = MutableStateFlow(ApoOutputsUi())
    val ui: StateFlow<ApoOutputsUi> = _ui.asStateFlow()

    private var listedDir: String? = null   // the folder the list on screen came from: a removal writes there
    private var askedDir: String? = null    // the same for the row being asked about, whatever is listed by then
    private var turn = 0

    /** Reads the folder again. */
    fun load() {
        if (_ui.value.removing) return
        _ui.update { it.copy(message = null) }
        scope.launch { read() }
    }

    private suspend fun read() {
        val mine = ++turn
        val dir = configDir()
        // another folder's rows are not left there to be pressed while this one is looked at
        _ui.update { if (dir == listedDir) it.copy(loading = true) else it.copy(loading = true, found = null, assignments = emptyList()) }
        val status = withContext(io) {
            runCatching { Engine.json.decodeFromJsonElement(ApoStatusDto.serializer(), engine.apoDeskStatus(dir)) }.getOrNull()
        }
        if (mine != turn) return
        listedDir = dir
        _ui.update {
            if (status == null) it.copy(loading = false, checkFailed = true, found = null, assignments = emptyList())
            else it.copy(
                loading = false, checkFailed = false, found = status.found == true, configDir = status.configDir,
                hasConfig = status.hasConfig, readable = status.blockReadable, assignments = status.assignments,
            )
        }
    }

    /** "Remove" on a row: ask first. */
    fun ask(row: ApoAssignmentDto) {
        if (_ui.value.removing) return
        askedDir = listedDir
        _ui.update { it.copy(confirm = row, askAdmin = null, message = null) }
    }

    fun confirm() {
        if (_ui.value.askAdmin == null) remove(allowAdmin = false)
    }

    /** "Continue as administrator": Windows asks next. */
    fun confirmAdmin() {
        if (_ui.value.askAdmin != null) remove(allowAdmin = true)
    }

    fun cancel() {
        if (_ui.value.removing) return
        _ui.update { it.copy(confirm = null, askAdmin = null, message = if (it.askAdmin != null) "Nothing was changed." else it.message) }
    }

    fun dismissFailure() = _ui.update { it.copy(failure = null) }

    private fun remove(allowAdmin: Boolean) {
        val row = _ui.value.confirm ?: return
        if (_ui.value.removing) return
        val dir = askedDir
        _ui.update { it.copy(removing = true, admin = allowAdmin, message = null, failure = null) }
        scope.launch {
            var failure: String? = null
            var message: String? = null
            try {
                val res = withContext(io) { engine.apoDeskRemove(row.guid, row.file, allowAdmin, dir) }
                val said = res["message"]?.jsonPrimitive?.contentOrNull
                if (res["needs_admin"]?.jsonPrimitive?.booleanOrNull == true) {
                    _ui.update { it.copy(removing = false, admin = false, askAdmin = said ?: "Nothing was changed.") }
                    return@launch
                }
                if (res["ok"]?.jsonPrimitive?.booleanOrNull == true) message = said ?: "Removed."
                else failure = said ?: "Nothing was removed."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = if (!resultUnknown(e)) e.message ?: "Nothing was removed."
                else "SquigMatch got no answer, so it isn't known whether Equalizer APO was updated. Check what is playing.\n${e.message.orEmpty()}"
            }
            _ui.update { it.copy(confirm = null, askAdmin = null, message = message, failure = failure) }
            read()   // what is assigned now, whatever happened
            _ui.update { it.copy(removing = false, admin = false) }
        }
    }
}
