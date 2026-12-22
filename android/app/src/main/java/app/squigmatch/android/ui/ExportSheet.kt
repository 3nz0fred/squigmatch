package app.squigmatch.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.ExportedFile
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmChip
import app.squigmatch.shared.ui.components.SmDropdown
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Take an EQ out of the app: pick a [format], then Save (a file), Share (to another app) or Copy (to the clipboard).
 * One sheet for the EQ in the editor (Match shows [ExportActions] inline instead). [export] gives the file text for
 * a format key (or null, having said why); [say] shows a line in the app's snackbar; [onDismiss] closes the sheet.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ExportSheet(
    title: String,
    formats: List<Pair<String, String>>,
    format: String,
    onFormat: (String) -> Unit,
    ready: Boolean,
    export: suspend (String) -> ExportedFile?,
    say: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val t = LocalSmTokens.current
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    ModalBottomSheet(
        containerColor = t.s1,
        contentColor = t.tx,
        onDismissRequest = onDismiss, sheetState = sheetState,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SmText(title, size = 20.sp, weight = FontWeight.SemiBold)
            ExportActions(formats, format, onFormat, ready, export, say, onDone = onDismiss, chips = false)
        }
    }
}

/**
 * The format picker and the Save / Share / Copy buttons, with no frame of their own. [chips] shows every format as
 * a chip (Match, so no format is hidden); otherwise a dropdown. [onDone] runs after a successful action.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun ExportActions(
    formats: List<Pair<String, String>>,
    format: String,
    onFormat: (String) -> Unit,
    ready: Boolean,
    export: suspend (String) -> ExportedFile?,
    say: (String) -> Unit,
    onDone: () -> Unit = {},
    chips: Boolean = true,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val chosen = formats.firstOrNull { it.first == format } ?: formats.firstOrNull()
    var pending by remember { mutableStateOf<ExportedFile?>(null) }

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
                say(if (ok) "Saved ${file.name}." else "Could not save ${file.name}.")
                if (ok) onDone()
            }
        }
    }

    fun withExport(action: (ExportedFile) -> Unit) {
        val f = chosen ?: return
        scope.launch { export(f.first)?.let(action) }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (chips) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                formats.forEach { (key, label) ->
                    SmChip(label, selected = chosen?.first == key, onClick = { onFormat(key) })
                }
            }
        } else {
            SmDropdown(
                label = "Format",
                value = chosen?.second ?: "",
                options = formats,
                optionLabel = { it.second },
                onSelect = { onFormat(it.first) },
                modifier = Modifier.fillMaxWidth(),
                enabled = formats.isNotEmpty(),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmButton(
                text = "Save",
                onClick = { withExport { pending = it; saver.launch(it.name) } },
                kind = SmButtonKind.Primary,
                icon = Icons.Rounded.Save,
                enabled = ready && chosen != null,
                modifier = Modifier.weight(1f),
                horizontalPadding = 8.dp,
            )
            SmButton(
                text = "Share",
                onClick = {
                    withExport { f ->
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, f.name)
                            putExtra(Intent.EXTRA_TEXT, f.text)
                        }
                        context.startActivity(Intent.createChooser(send, f.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        say("Shared ${f.name}.")
                        onDone()
                    }
                },
                kind = SmButtonKind.Tonal,
                icon = Icons.Rounded.Share,
                enabled = ready && chosen != null,
                modifier = Modifier.weight(1f),
                horizontalPadding = 8.dp,
            )
            SmButton(
                text = "Copy",
                onClick = {
                    withExport { f ->
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText(f.name, f.text))
                        say("Copied ${f.name} to the clipboard.")
                        onDone()
                    }
                },
                kind = SmButtonKind.Tonal,
                icon = Icons.Rounded.ContentCopy,
                enabled = ready && chosen != null,
                modifier = Modifier.weight(1f),
                horizontalPadding = 8.dp,
            )
        }
    }
}
