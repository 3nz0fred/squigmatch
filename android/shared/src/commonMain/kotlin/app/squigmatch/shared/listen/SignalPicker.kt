package app.squigmatch.shared.listen

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.ui.components.SmDropdown

class SignalChoice(val source: String, val file: String?, val loading: Boolean, val choose: (String) -> Unit)
val LocalSignalChoice = compositionLocalOf<SignalChoice?> { null }

@Composable
fun SignalPicker() {
    val state = LocalSignalChoice.current ?: return
    val options = listOf("pink_noise" to "Pink noise", "bass_transient" to "Bass transient",
        "harmonic_pad" to "Harmonic pad", "sine_sweep" to "Sine sweep") +
        listOfNotNull(state.file?.let { "custom_file" to it }, "pick" to "Your audio file…")
    SmDropdown(
        if (state.loading) "Loading…" else options.firstOrNull { it.first == state.source }?.second.orEmpty(),
        options, { it.second }, { state.choose(it.first) }, Modifier.width(166.dp), enabled = !state.loading,
    )
}
