package app.squigmatch.shared.apo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.squigmatch.shared.ui.components.LocalSmInDialog
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmDropdown
import app.squigmatch.shared.ui.components.SmField
import app.squigmatch.shared.ui.components.SmLabelled
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmTokens

/**
 * The questions before a push: for which output and under what name, what it will change, (separately) whether to
 * replace someone else's file, and, where Windows refused the write, whether to go on as administrator.
 */
@Composable
fun ApoPushDialog(
    ui: ApoPushUi,
    onConfirm: () -> Unit,
    onReplace: () -> Unit,
    onAdmin: () -> Unit,
    onDismiss: () -> Unit,
    onOutput: (String) -> Unit = {},
    onName: (String) -> Unit = {},
) {
    if (!ui.open) return
    val p = ui.preview
    val t = LocalSmTokens.current
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 480.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                // the field keeps its own text: the state comes back a frame later, which would move the cursor
                var name by remember { mutableStateOf(ui.name) }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
                    if (ui.askAdmin != null) {
                        SmText("Administrator permission needed", size = 16.sp, weight = FontWeight.SemiBold, maxLines = 3)
                        if (ui.admin) Line("Waiting for Windows. If you don't see its question, look for it on the taskbar.")
                        else Warning(ui.askAdmin)
                        p?.let { Line("File: ${it.file}") }
                    } else if (ui.askReplace && p != null) {
                        SmText("Replace ${p.file}?", size = 16.sp, weight = FontWeight.SemiBold, maxLines = 3)
                        Warning("${p.file} is already in the Equalizer APO folder and SquigMatch didn't write it.")
                        Line("A copy of it is saved before it is replaced.")
                    } else {
                        SmText("Push to Equalizer APO?", size = 16.sp, weight = FontWeight.SemiBold)
                        ui.notice?.let { Warning(it) }
                        ui.folder?.let { Line("Folder: $it") }
                        if (ui.outputs.isNotEmpty()) {
                            SmDropdown(
                                value = ui.outputs.firstOrNull { it.guid == ui.outputGuid }?.label.orEmpty(),
                                options = ui.outputs,
                                optionLabel = { it.label },
                                onSelect = { onOutput(it.guid) },
                                label = "Output",
                                enabled = !ui.busy,
                            )
                        }
                        SmLabelled("Profile name") {
                            SmField(
                                name, { name = it; onName(it) }, Modifier.fillMaxWidth(), mono = false, align = TextAlign.Start,
                                enabled = !ui.busy, label = "Profile name",
                            )
                        }
                        SmText("Only connected outputs are listed: plug one in to give it its own profile.", color = t.tx2, size = 11.5.sp, maxLines = 3)
                        ui.previewError?.let { Warning(it) }
                        if (p != null) {
                            Line("File: ${p.file}")
                            if (p.usesFile.isNotEmpty()) Line("Changes the sound of: ${p.usesFile.joinToString(", ")}")
                            if (p.keepsOwn.isNotEmpty()) Line("Keep their own profile: " + p.keepsOwn.joinToString(", ") { "${it.label} (${it.file})" })
                            if (p.notInstalled.isNotEmpty()) Warning("Equalizer APO isn't installed on: ${p.notInstalled.joinToString(", ")}")
                            if (!p.hasConfig) Warning(
                                "There is no config.txt in Equalizer APO's folder. SquigMatch will create one; check that " +
                                    "Equalizer APO is set up to read it.",
                            )
                            else if (p.firstTime) Line("SquigMatch will add its own lines to config.txt; a copy is saved first.")
                            if (p.needsOverwrite) Warning("${p.file} exists and SquigMatch didn't write it. You will be asked before it is replaced.")
                            p.otherWarnings().forEach { Warning(it) }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    SmButton("Cancel", onDismiss, enabled = !ui.busy)
                    Spacer(Modifier.width(8.dp))
                    if (ui.askAdmin != null) SmButton("Continue as administrator", onAdmin, kind = SmButtonKind.Primary, enabled = !ui.busy)
                    else if (ui.askReplace) SmButton("Replace file", onReplace, kind = SmButtonKind.Primary, enabled = !ui.busy)
                    else SmButton("Push", onConfirm, kind = SmButtonKind.Primary, enabled = !ui.busy && !ui.checking && p != null)
                }
            }
        }
    }
}

@Composable
internal fun Line(text: String) = SmText(text, size = 12.5.sp, maxLines = 6)

@Composable
internal fun Warning(text: String) = Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Top) {
    Icon(Icons.Rounded.WarningAmber, null, tint = LocalSmTokens.current.warn, modifier = Modifier.size(16.dp))
    SmText(text, size = 12.5.sp, maxLines = 8)
}
