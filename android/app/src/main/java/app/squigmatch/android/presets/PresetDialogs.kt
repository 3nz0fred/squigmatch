package app.squigmatch.android.presets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.squigmatch.shared.match.ui.SAVE_KINDS
import app.squigmatch.shared.ui.components.LocalSmInDialog
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmChip
import app.squigmatch.shared.ui.components.SmField
import app.squigmatch.shared.ui.components.SmLabelled
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens

/** Rename a preset: a name field with Rename and Cancel. */
@Composable
fun RenamePresetDialog(current: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by rememberSaveable(current) { mutableStateOf(current) }
    val save = { if (text.isNotBlank()) onConfirm(text.trim()) }
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 400.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 12.dp, opaque = true) {
                SmText("Rename preset", size = 16.sp, weight = FontWeight.SemiBold)
                SmLabelled("Name") {
                    SmField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier.fillMaxWidth(),
                        mono = false,
                        align = TextAlign.Start,
                        label = "Name",
                        onEnter = save,
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    SmButton("Cancel", onDismiss)
                    SmButton("Rename", save, kind = SmButtonKind.Primary, enabled = text.isNotBlank())
                }
            }
        }
    }
}

/** Confirms a delete: the preset leaves My Library and cannot be brought back. */
@Composable
fun ConfirmDeletePresetDialog(name: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 400.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 12.dp, opaque = true) {
                SmText("Delete preset?", size = 16.sp, weight = FontWeight.SemiBold)
                SmText("“$name” will be removed from My Library. This can't be undone.", color = t.tx2, size = d.small, maxLines = 4)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    SmButton("Cancel", onDismiss)
                    SmButton("Delete", onConfirm, kind = SmButtonKind.Primary)
                }
            }
        }
    }
}

/** What an import did: the headline, then each line the engine skipped or warned about. */
@Composable
fun ImportReportDialog(report: ImportReport, onDismiss: () -> Unit) {
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 440.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                SmText("Import finished", size = 16.sp, weight = FontWeight.SemiBold)
                androidx.compose.foundation.layout.Column(
                    Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SmText(report.headline, maxLines = 4)
                    if (report.warnings.isNotEmpty()) {
                        SmText(
                            "${report.warnings.size} ${if (report.warnings.size == 1) "note" else "notes"}:",
                            size = d.small, weight = FontWeight.SemiBold,
                        )
                        report.warnings.forEach {
                            SmText("• $it", color = t.tx2, size = d.small, maxLines = 4)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    SmButton("OK", onDismiss, kind = SmButtonKind.Primary)
                }
            }
        }
    }
}

/**
 * Save the current EQ as a preset: a name and what it is for. [onSave] gets the trimmed name and the kind
 * ("" when not set).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SavePresetDialog(onDismiss: () -> Unit, onSave: (name: String, kind: String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("My preset") }
    var kind by rememberSaveable { mutableStateOf("") }
    val save = { if (name.isNotBlank()) onSave(name.trim(), kind) }
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 420.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 12.dp, opaque = true) {
                SmText("Save as preset", size = 16.sp, weight = FontWeight.SemiBold)
                SmLabelled("Name") {
                    SmField(
                        value = name,
                        onValueChange = { name = it },
                        modifier = Modifier.fillMaxWidth(),
                        mono = false,
                        align = TextAlign.Start,
                        label = "Name",
                        onEnter = save,
                    )
                }
                SmLabelled("Kind") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        SAVE_KINDS.forEach { (key, label) ->
                            SmChip(label, selected = kind == key, onClick = { kind = key })
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    SmButton("Cancel", onDismiss)
                    SmButton("Save", save, kind = SmButtonKind.Primary, enabled = name.isNotBlank())
                }
            }
        }
    }
}
