package app.squigmatch.shared.listen

import app.squigmatch.shared.Engine
import app.squigmatch.shared.EqDocument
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** [source]: what is playing, "iem", "headphone" or "editor". */
data class ListenUi(val playing: Boolean = false, val source: String = "")

/**
 * The A/B preview. While it plays, [follow] is told the EQ on screen; a changed one is sent after [delayMs] without
 * further changes, so dragging a band doesn't flood the engine.
 */
class ListenController(
    private val engine: Engine,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val delayMs: Long = 250,
    private val say: (String) -> Unit,
) {
    private val _ui = MutableStateFlow(ListenUi())
    val ui: StateFlow<ListenUi> = _ui.asStateFlow()

    private val order = Mutex()
    private var sent: EqDocument? = null
    private var pending: Job? = null

    fun start(source: String, eq: EqDocument, mode: String, sound: String, loudnessMatch: Boolean) = run("Audio preview unavailable.") {
        engine.abDeskStart(json(eq), mode, sound, loudnessMatch)
        sent = eq
        _ui.value = ListenUi(true, source)
    }

    suspend fun afterResume() {
        pending?.cancel()
        order.withLock {
            try {
                withContext(io) { engine.call("after_resume") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Could not refresh the engine after resume.")
            } finally {
                sent = null
                _ui.value = ListenUi()
            }
        }
    }

    fun stop() {
        pending?.cancel()
        _ui.update { it.copy(playing = false) }
        run("Couldn't stop the preview.") { engine.abDeskStop() }
    }

    /** The screen now shows [source] with [eq] (null: it has nothing to play). */
    fun follow(source: String, eq: EqDocument?) {
        pending?.cancel()
        if (!_ui.value.playing) return
        pending = scope.launch {
            delay(delayMs)
            if (eq == null) {
                stop()
                say("Listening stopped: there is no EQ to play here yet.")
                return@launch
            }
            _ui.update { it.copy(source = source) }
            order.withLock { send(eq) }
        }
    }

    /** One changed EQ, tried three times; [sent] holds only an EQ known to have arrived, so a later change can't be skipped. */
    private suspend fun send(eq: EqDocument) {
        if (eq == sent) return
        for (attempt in 1..3) {
            try {
                sent = null   // the engine may take it even if this send is cancelled or gets no answer
                withContext(io) { engine.abDeskSet(eqJson = json(eq)) }
                sent = eq
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attempt == 3) say(e.message ?: "Couldn't send the changed EQ to the preview.")
                else delay(delayMs)
            }
        }
    }

    suspend fun loadSignal(pick: suspend () -> String?): String? {
        val path = pick() ?: return null
        order.withLock { withContext(io) { engine.abDeskLoadFile(path) } }
        return path.substringAfterLast('/').substringAfterLast(92.toChar())
    }

    /** A new mode, test sound or level matching, in order with the other calls. */
    fun set(mode: String? = null, sound: String? = null, loudnessMatch: Boolean? = null) {
        if (!_ui.value.playing) return
        run("Couldn't change the preview.") { engine.abDeskSet(mode = mode, source = sound, loudnessMatch = loudnessMatch) }
    }

    /** The new engine isn't playing anything. */
    fun engineRestarted() {
        pending?.cancel()
        sent = null
        if (!_ui.value.playing) return
        _ui.update { it.copy(playing = false) }
        say("Listening stopped because the engine restarted. Press play to listen again.")
    }

    private fun json(eq: EqDocument) = Engine.json.encodeToString(EqDocument.serializer(), eq)

    /** Engine calls one after the other, in the order they were asked for. */
    private fun run(failed: String, call: () -> Unit) {
        scope.launch {
            order.withLock {
                try {
                    withContext(io) { call() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    say(e.message ?: failed)
                }
            }
        }
    }
}
