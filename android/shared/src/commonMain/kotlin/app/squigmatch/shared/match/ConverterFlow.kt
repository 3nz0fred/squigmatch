package app.squigmatch.shared.match

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.squigmatch.shared.Engine
import app.squigmatch.shared.platform.FilePicker
import app.squigmatch.shared.platform.OpenResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** What the converter screens say before a conversion is switched on. */
const val CONVERTER_ACK_FALLBACK =
    "A 711 \u2192 5128 conversion is an average difference between two rigs. It can be several dB off for a particular " +
        "IEM, especially above about 5 kHz and with deep insertion. Use it for rough matching, not as a measurement."
const val CONVERTER_ACK_BUTTON = "I understand, use it"

/** Marks the engine's "confirm first" refusal, so a valid file is told apart from a broken one. */
fun needsAcknowledgement(message: String?): Boolean = message?.contains("confirm", ignoreCase = true) == true

/**
 * The rig converter import (711 <-> 5128), as Android does it and for any platform with a file picker: pick a JSON file, have the
 * engine validate it without the acknowledgement (a broken file is explained; a good one asks to be acknowledged), then install it
 * once the user has acknowledged. The rules live in the engine (rigs.py); this only sequences the calls. Engine calls run on [io].
 */
class ConverterFlow(
    private val engine: Engine,
    private val files: FilePicker,
    private val io: CoroutineContext,
    private val onChanged: () -> Unit,
) {
    /** The file's text, valid, waiting for the user's "I understand". */
    var waiting by mutableStateOf<String?>(null); private set
    var error by mutableStateOf<String?>(null); private set

    /** Whether a converter is installed (asked of the engine off the caller's thread); false when it cannot be told. */
    suspend fun installed(): Boolean = withContext(io) { runCatching { engine.rigConverter().installed } }.let { r ->
        r.exceptionOrNull()?.let { if (it is CancellationException) throw it }
        r.getOrDefault(false)
    }

    var building by mutableStateOf(false); private set
    var progress by mutableStateOf(""); private set
    var summary by mutableStateOf(""); private set
    private var generation = 0

    suspend fun build(a: String, b: String) {
        if (building) return
        val request = ++generation
        waiting = null
        error = null
        summary = ""
        building = true
        progress = "Reading both databases…"
        try {
            val text = withContext(io) { engine.deriveConverter(a, b) }
            if (generation != request) return
            val result = kotlinx.serialization.json.Json.parseToJsonElement(text).jsonObject
            summary = result.getValue("source").jsonPrimitive.content
            waiting = text
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (generation == request) error = e.message ?: "Build failed." }
        finally { if (generation == request) building = false }
    }

    suspend fun poll() {
        val request = generation
        val text = try { withContext(io) { engine.deriveProgress() } }
        catch (e: CancellationException) { throw e } catch (_: Exception) { return }
        if (building && generation == request && text.isNotBlank()) progress = text
    }

    suspend fun pick() {
        try {
            when (val r = files.openText("Load a rig converter", listOf("json", "txt"))) {
                OpenResult.Cancelled -> return
                is OpenResult.Failed -> error = "Could not read that file."
                is OpenResult.Picked -> {
                    val text = r.value.text
                    val outcome = withContext(io) { runCatching { engine.rigConverterImport(text, false) } }
                    outcome.exceptionOrNull()?.let { if (it is CancellationException) throw it }
                    outcome.onSuccess { error = "That converter was not accepted." }
                        .onFailure { if (needsAcknowledgement(it.message)) waiting = text else error = it.message ?: "That is not a converter file." }
                }
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.message ?: "Could not read that file." }
    }

    /** Removes the installed converter, then tells the page. */
    suspend fun remove() {
        val r = withContext(io) { runCatching { engine.rigConverterRemove() } }
        r.exceptionOrNull()?.let { if (it is CancellationException) throw it }
        r.onSuccess { onChanged() }.onFailure { error = it.message ?: "The converter could not be removed." }
    }

    suspend fun accept() {
        val text = waiting ?: return
        waiting = null
        val r = withContext(io) { runCatching { engine.rigConverterImport(text, true) } }
        r.exceptionOrNull()?.let { if (it is CancellationException) throw it }
        r.onSuccess { onChanged() }.onFailure { error = it.message ?: "The converter could not be installed." }
    }

    fun cancel() { generation++; waiting = null; building = false; summary = "" }
    fun dismissError() { error = null }
}
