package app.squigmatch.android.compare

import app.squigmatch.android.AndroidEngine
import app.squigmatch.android.rigConverter
import app.squigmatch.android.rigConverterImport
import app.squigmatch.android.rigConverterRemove

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.squigmatch.android.Engine
import app.squigmatch.android.ui.readPickedFile
import app.squigmatch.android.ui.theme.GlassSurface
import app.squigmatch.android.ui.theme.SheenButton
import app.squigmatch.android.ui.theme.glassTint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The 711 <-> 5128 rig converter on the phone. The rules (what a valid file is, that the user must acknowledge first)
// live in the engine (rigs.py, bridge rig_converter*); this file is the file picker and the dialogs. A conversion is an
// average difference between two rigs, so the user is told so, in plain words, before it is switched on.

/** Marks the engine's "confirm first" refusal, so a valid file is told apart from a broken one. */
internal fun needsAcknowledgement(message: String?): Boolean = message?.contains("confirm", ignoreCase = true) == true

/**
 * "Load converter…": picks a JSON file, has the engine validate it, shows the acknowledgement, and installs it.
 * [onChanged] runs after the converter was installed. [content] draws the trigger and calls [launch] when tapped.
 */
@Composable
fun ConverterLoader(onChanged: () -> Unit, content: @Composable (launch: () -> Unit) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var waiting by remember { mutableStateOf<String?>(null) }    // the file's text, valid, waiting for "I understand"
    var error by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.IO) { runCatching { readPickedFile(context, uri).second }.getOrNull() }
            if (text == null) { error = "Could not read that file."; return@launch }
            // Validate first (without the acknowledgement): a broken file is explained, a good one asks for the OK.
            val outcome = withContext(Dispatchers.IO) { runCatching { AndroidEngine.get(context).rigConverterImport(text, false) } }
            outcome.onSuccess { error = "That converter was not accepted." }
                .onFailure { if (needsAcknowledgement(it.message)) waiting = text else error = it.message ?: "That is not a converter file." }
        }
    }

    content { picker.launch(arrayOf("application/json", "text/plain", "*/*")) }

    waiting?.let { text ->
        AlertDialog(
            containerColor = glassTint(AlertDialogDefaults.containerColor),
            onDismissRequest = { waiting = null },
            title = { Text("Use a rig converter?") },
            text = { Text(CONVERTER_ACK_FALLBACK) },
            confirmButton = {
                TextButton(onClick = {
                    waiting = null
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { runCatching { AndroidEngine.get(context).rigConverterImport(text, true) } }
                        r.onSuccess { onChanged() }.onFailure { error = it.message ?: "The converter could not be installed." }
                    }
                }) { Text(CONVERTER_ACK_BUTTON) }
            },
            dismissButton = { TextButton(onClick = { waiting = null }) { Text("Cancel") } },
        )
    }
    error?.let { message ->
        AlertDialog(
            containerColor = glassTint(AlertDialogDefaults.containerColor),
            onDismissRequest = { error = null },
            title = { Text("Rig converter") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { error = null }) { Text("OK") } },
        )
    }
}

/** The rig message's action: a "Load converter…" button, or nothing when one is installed. */
@Composable
fun LoadConverterButton(installed: Boolean, onChanged: () -> Unit, modifier: Modifier = Modifier) {
    if (installed) return
    ConverterLoader(onChanged) { launch ->
        OutlinedButton(onClick = launch, modifier = modifier) { Text("Load converter…") }
    }
}

/** A small persistent badge, e.g. "converted 711→5128". */
@Composable
fun ConvertedBadge(text: String, modifier: Modifier = Modifier) {
    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.secondaryContainer, modifier = modifier) {
        Text(
            text, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

/** Settings: what is installed, Load converter…, Remove converter. */
@Composable
fun ConverterSettingsCard(onChanged: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<CmpConverter?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }
    suspend fun reload() {
        info = withContext(Dispatchers.IO) { runCatching { AndroidEngine.get(context).rigConverter() }.getOrNull() }
    }
    LaunchedEffect(Unit) { reload() }

    GlassSurface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Rig converter (711 ↔ 5128)", style = MaterialTheme.typography.titleMedium)
            Text(
                if (info?.installed == true) {
                    "Installed: ${info?.source}. Curves converted with it carry a “converted 711→5128” badge."
                } else {
                    "None installed. IEM measurements from different rigs are not matched, and target curves from another rig are used as they are."
                },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ConverterLoader(onChanged = { scope.launch { reload(); onChanged() } }) { launch ->
                    SheenButton(onClick = launch) { Text("Load converter…") }
                }
                if (info?.installed == true) OutlinedButton(onClick = { confirmRemove = true }) { Text("Remove converter") }
            }
        }
    }
    if (confirmRemove) {
        AlertDialog(
            containerColor = glassTint(AlertDialogDefaults.containerColor),
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove the converter?") },
            text = { Text("IEM measurements from different rigs will not be matched again until you load one.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    scope.launch {
                        withContext(Dispatchers.IO) { runCatching { AndroidEngine.get(context).rigConverterRemove() } }
                        reload(); onChanged()
                    }
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }
}
