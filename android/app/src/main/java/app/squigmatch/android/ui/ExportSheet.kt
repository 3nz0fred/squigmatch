package app.squigmatch.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.squigmatch.android.EngineState
import app.squigmatch.android.ExportedFile
import app.squigmatch.android.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ExportCard(engine: EngineState, vm: MainViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var formatKey by rememberSaveable { mutableStateOf("") }
    val format = engine.formats.firstOrNull { it.key == formatKey } ?: engine.formats.firstOrNull()
    var pending by remember { mutableStateOf<ExportedFile?>(null) }
    val ready = engine.curves.filters.isNotEmpty() && format != null

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val file = pending
        pending = null
        if (uri != null && file != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(file.text.toByteArray()) }
                    }.isSuccess
                }
                vm.say(if (ok) "Saved ${file.name}." else "Could not save ${file.name}.")
            }
        }
    }

    fun withExport(action: (ExportedFile) -> Unit) {
        val f = format ?: return
        scope.launch { vm.export(f.key)?.let(action) }
    }

    SectionCard(
        title = "Export", subtitle = "Take the EQ to your player", modifier = modifier,
        container = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        DropdownField(
            label = "Format",
            value = format?.label ?: "",
            options = engine.formats,
            optionLabel = { it.label },
            onSelect = { formatKey = it.key },
            modifier = Modifier.fillMaxWidth(),
            enabled = engine.formats.isNotEmpty(),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { withExport { pending = it; saver.launch(it.name) } },
                enabled = ready, modifier = Modifier.weight(1f).heightIn(min = 56.dp),
            ) {
                Icon(Icons.Rounded.Save, null, Modifier.size(ButtonDefaults.IconSize))
                Text("Save", Modifier.padding(start = 6.dp), maxLines = 1)
            }
            FilledTonalButton(
                onClick = {
                    withExport { f ->
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, f.name)
                            putExtra(Intent.EXTRA_TEXT, f.text)
                        }
                        context.startActivity(Intent.createChooser(send, f.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        vm.say("Shared ${f.name}.")
                    }
                },
                enabled = ready, modifier = Modifier.weight(1f).heightIn(min = 56.dp),
            ) {
                Icon(Icons.Rounded.Share, null, Modifier.size(ButtonDefaults.IconSize))
                Text("Share", Modifier.padding(start = 6.dp))
            }
            FilledTonalButton(
                onClick = {
                    withExport { f ->
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText(f.name, f.text))
                        vm.say("Copied ${f.name} to the clipboard.")
                    }
                },
                enabled = ready, modifier = Modifier.weight(1f).heightIn(min = 56.dp),
            ) {
                Icon(Icons.Rounded.ContentCopy, null, Modifier.size(ButtonDefaults.IconSize))
                Text("Copy", Modifier.padding(start = 6.dp))
            }
        }
    }
}
