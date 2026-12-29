package app.squigmatch.shared.apo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.squigmatch.shared.ui.components.LocalSmInDialog
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmTokens

/** Settings' Equalizer APO part: the folder, which output uses which profile, and "Remove" for each. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ApoOutputsSection(
    ui: ApoOutputsUi,
    /** The folder the user chose; null: the installed one. */
    chosenFolder: String?,
    onChooseFolder: () -> Unit,
    onUseInstalled: () -> Unit,
    onRemove: (ApoAssignmentDto) -> Unit,
) {
    val t = LocalSmTokens.current
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        SmText("Equalizer APO", size = 13.5.sp, weight = FontWeight.SemiBold)
        val folder = when {
            ui.checkFailed -> "Couldn't check Equalizer APO."
            ui.found == null -> "Checking Equalizer APO…"
            ui.found -> (if (chosenFolder != null) "Chosen folder: " else "Found at ") + ui.configDir
            chosenFolder != null -> "The chosen folder isn't there: $chosenFolder"
            else -> "Equalizer APO's config folder was not found on this PC."
        }
        SmText(folder, color = t.tx2, size = 12.sp, maxLines = 3)
        if (ui.found == true && !ui.hasConfig) Warning("There is no config.txt in this folder. Check that it is Equalizer APO's config folder.")
        if (ui.found == true && !ui.readable) Warning("SquigMatch can't read its own lines in config.txt, so nothing can be listed or removed. Fix or remove them by hand.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SmButton("Choose folder…", onChooseFolder, enabled = !ui.removing)
            if (chosenFolder != null) SmButton("Use the installed folder", onUseInstalled, enabled = !ui.removing)
        }
        if (ui.found == true && ui.readable) {
            if (ui.assignments.isEmpty()) {
                SmText("No output has a SquigMatch profile yet.", color = t.tx2, size = 12.sp, maxLines = 2)
            } else {
                SmText("Profiles in use", color = t.tx2, size = 11.5.sp)
                ui.assignments.forEach { row ->
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            SmText(row.name, size = 12.5.sp, maxLines = 2)
                            SmText(row.file, color = t.tx2, size = 11.5.sp, maxLines = 2)
                        }
                        SmButton("Remove", { onRemove(row) }, enabled = !ui.removing, contentDescription = "Remove the profile for ${row.label}")
                    }
                }
            }
        }
        ui.message?.let { SmText(it, size = 12.sp, maxLines = 4) }
    }
}

/** "Remove?" and, where Windows refused the write, "as administrator?". */
@Composable
fun ApoRemoveDialog(ui: ApoOutputsUi, onRemove: () -> Unit, onAdmin: () -> Unit, onDismiss: () -> Unit) {
    val row = ui.confirm ?: return
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 440.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                if (ui.askAdmin != null) {
                    SmText("Administrator permission needed", size = 16.sp, weight = FontWeight.SemiBold, maxLines = 3)
                    if (ui.admin) Line("Waiting for Windows. If you don't see its question, look for it on the taskbar.")
                    else Warning(ui.askAdmin)
                } else {
                    SmText("Remove the profile for ${row.name}?", size = 16.sp, weight = FontWeight.SemiBold, maxLines = 4)
                    Line("Equalizer APO will stop using ${row.file} for it. The file itself stays in the folder, and config.txt is copied first.")
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    SmButton("Cancel", onDismiss, enabled = !ui.removing)
                    if (ui.askAdmin != null) SmButton("Continue as administrator", onAdmin, kind = SmButtonKind.Primary, enabled = !ui.removing)
                    else SmButton("Remove profile", onRemove, kind = SmButtonKind.Primary, enabled = !ui.removing)
                }
            }
        }
    }
}
