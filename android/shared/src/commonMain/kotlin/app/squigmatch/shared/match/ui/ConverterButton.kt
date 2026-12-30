package app.squigmatch.shared.match.ui

import androidx.compose.foundation.layout.*
import androidx.compose.ui.unit.dp
import app.squigmatch.shared.ui.components.SmField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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

/**
 * The converter's control on the Match page: "Load converter..." while none is installed (as Android's warning offers it), and
 * "Remove converter" (after a question, as Android's settings ask) once one is. What is installed is asked of the engine off the
 * window thread, and again after every change.
 */
@Composable
fun ConverterControl(engine: Engine, onChanged: () -> Unit, modifier: Modifier = Modifier) {
    val files = LocalPlatformServices.current.files
    val scope = rememberCoroutineScope()
    var installed by remember(engine) { mutableStateOf<Boolean?>(null) }
    var asking by remember { mutableStateOf(false) }
    val changed = rememberUpdatedState(onChanged)
    var version by remember { mutableStateOf(0) }
    val flow = remember(engine, files) { ConverterFlow(engine, files, Dispatchers.IO) { version++; changed.value() } }
    LaunchedEffect(flow, version) { installed = flow.installed() }
    when (installed) {
        null -> Unit
        false -> LoadConverterButton(engine, { version++; changed.value() }, modifier)
        true -> {
            SmButton("Remove converter", { asking = true }, modifier)
            if (asking) MatchDialog(
                title = "Remove the converter?", onDismiss = { asking = false },
                buttons = {
                    SmButton("Cancel", { asking = false })
                    SmButton("Remove", { asking = false; scope.launch { flow.remove() } })   // plain, as Android's text button: removing is not the accent action
                },
            ) { SmText("IEM measurements from different rigs will not be matched again until you load one.", maxLines = 4) }
            flow.error?.let { message ->
                MatchDialog(title = "Rig converter", onDismiss = flow::dismissError, buttons = { SmButton("OK", flow::dismissError, kind = SmButtonKind.Primary) }) { SmText(message, maxLines = 6) }
            }
        }
    }
}

@Composable
fun ConverterCard(engine: Engine, onChanged: () -> Unit) {
    val files = LocalPlatformServices.current.files
    val scope = rememberCoroutineScope()
    val changed = rememberUpdatedState(onChanged)
    var version by remember { mutableStateOf(0) }
    val flow = remember(engine, files) { ConverterFlow(engine, files, Dispatchers.IO) { version++; changed.value() } }
    var info by remember { mutableStateOf<app.squigmatch.shared.compare.CmpConverter?>(null) }
    var form by remember { mutableStateOf(false) }
    var a by remember { mutableStateOf("") }
    var b by remember { mutableStateOf("") }
    LaunchedEffect(engine, version) {
        info = kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { engine.rigConverter() }.getOrNull() }
    }
    LaunchedEffect(flow.building) {
        while (flow.building) { kotlinx.coroutines.delay(400); flow.poll() }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SmText("711 ↔ 5128 rig converter")
        info?.takeIf { it.installed }?.let { SmText(it.source, maxLines = 3) }
        if (!form) {
            ConverterControl(engine, { version++; changed.value() })
            if (info?.installed == true) LoadConverterButton(engine, { version++; changed.value() })
            SmButton("Build converter…", { form = true })
        } else if (flow.building) {
            SmText(flow.progress, maxLines = 3)
            SmButton("Cancel", { flow.cancel(); form = false })
        } else {
            SmText("Enter the public HTTPS data folders from one reviewer. Building downloads up to 60 pairs of IEM measurements.", maxLines = 5)
            SmText("711 data URL")
            SmField(a, { a = it }, Modifier.fillMaxWidth(), mono = false)
            SmText("5128 data URL")
            SmField(b, { b = it }, Modifier.fillMaxWidth(), mono = false)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmButton("Build", { scope.launch { flow.build(a, b) } }, enabled = a.isNotBlank() && b.isNotBlank())
                SmButton("Cancel", { flow.cancel(); form = false })
            }
        }
    }
    if (flow.waiting != null) MatchDialog("Use this rig converter?", flow::cancel, {
        SmButton("Cancel", flow::cancel)
        SmButton(CONVERTER_ACK_BUTTON, { scope.launch { flow.accept(); form = false } }, kind = SmButtonKind.Primary)
    }) {
        SmText(flow.summary, maxLines = 4)
        SmText(CONVERTER_ACK_FALLBACK, maxLines = 8)
    }
    flow.error?.let {
        MatchDialog("Rig converter", flow::dismissError, { SmButton("OK", flow::dismissError) }) { SmText(it, maxLines = 6) }
    }
}
