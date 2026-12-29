package app.squigmatch.android.ui

import androidx.compose.material3.SnackbarHostState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The editor's snackbar: a newer message takes the place of an open one, which would wait for Undo for ever. */
class EditorMessagesTest {
    private val message = MutableStateFlow<Pair<String, Boolean>?>(null)
    private val snackbar = SnackbarHostState()
    private var undone = 0

    private suspend fun shown(text: String) = withTimeout(2_000) {
        while (snackbar.currentSnackbarData?.visuals?.message != text) yield()
        snackbar.currentSnackbarData!!
    }

    @Test
    fun aNewMessageReplacesTheOpenOneAndItsUndoWorks() = runBlocking {
        val job = launch { showEditorMessages(message.filterNotNull(), snackbar, { message.value = null }) { undone++ } }
        message.value = "Replaced your EQ. First." to true
        shown("Replaced your EQ. First.")
        message.value = "Replaced your EQ. Wavelet fit within 0.3 dB." to true
        shown("Replaced your EQ. Wavelet fit within 0.3 dB.").performAction()
        withTimeout(2_000) { while (undone == 0) yield() }
        yield()
        assertEquals(1, undone, "the message it replaced undoes nothing")
        message.value = "Saved." to false
        assertEquals(null, shown("Saved.").visuals.actionLabel)
        job.cancel()
    }
}
