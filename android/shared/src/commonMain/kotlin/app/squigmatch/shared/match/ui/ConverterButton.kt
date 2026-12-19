package app.squigmatch.shared.match.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import app.squigmatch.shared.Engine
import app.squigmatch.shared.match.CONVERTER_ACK_BUTTON
import app.squigmatch.shared.match.CONVERTER_ACK_FALLBACK
import app.squigmatch.shared.match.ConverterFlow
import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * "Load converter...": picks a converter file, has the engine check it, shows the acknowledgement, installs it, then [onChanged]
 * (the page re-reads its state). The same flow and the same wording as Android's loader ([ConverterFlow]); the picker is the
 * platform's. Used by the desktop's result slot and its tools card.
 */
@Composable
fun LoadConverterButton(engine: Engine, onChanged: () -> Unit, modifier: Modifier = Modifier) {
    val files = LocalPlatformServices.current.files
    val scope = rememberCoroutineScope()
    val changed = rememberUpdatedState(onChanged)
    val flow = remember(engine, files) { ConverterFlow(engine, files, Dispatchers.IO) { changed.value() } }
    SmButton("Load converter\u2026", { scope.launch { flow.pick() } }, modifier)
    flow.waiting?.let {
        MatchDialog(
            title = "Use a rig converter?", onDismiss = flow::cancel,
            buttons = {
                SmButton("Cancel", flow::cancel)
                SmButton(CONVERTER_ACK_BUTTON, { scope.launch { flow.accept() } }, kind = SmButtonKind.Primary)
            },
        ) { SmText(CONVERTER_ACK_FALLBACK, maxLines = 8) }
    }
    flow.error?.let { message ->
        MatchDialog(title = "Rig converter", onDismiss = flow::dismissError, buttons = { SmButton("OK", flow::dismissError, kind = SmButtonKind.Primary) }) {
            SmText(message, maxLines = 6)
        }
    }
}
