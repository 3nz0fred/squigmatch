package app.squigmatch.shared.match.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.runtime.collectAsState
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
import app.squigmatch.shared.match.MatchViewModel
import app.squigmatch.shared.match.PendingImport
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmChip
import app.squigmatch.shared.ui.components.SmField
import app.squigmatch.shared.ui.components.LocalSmInDialog
import app.squigmatch.shared.ui.components.SmLabelled
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmTokens

/** A small modal question on the design system's panel: a [title], the [content], and [buttons] in a wrapping row under it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MatchDialog(title: String, onDismiss: () -> Unit, buttons: @Composable () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                SmPane(Modifier.widthIn(max = 520.dp).fillMaxWidth().semantics { paneTitle = title }, contentPadding = 20.dp, spacing = 14.dp, opaque = true) {
                    SmText(title, Modifier.semantics { heading() }, size = 20.sp, weight = FontWeight.SemiBold, maxLines = 3)
                    content()
                    FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp, Alignment.End), Arrangement.spacedBy(8.dp)) { buttons() }
                }
            }
        }
    }
}

/** A measurement file was picked for a side that already holds one: replace the side, or add the file to its average. */
@Composable
fun ImportQuestion(vm: MatchViewModel, pending: PendingImport) {
    val side = pending.side.key
    MatchDialog(
        title = "Import ${pending.name}", onDismiss = vm::cancelImport,
        buttons = {
            SmButton("Cancel", vm::cancelImport)
            SmButton("Replace", { vm.confirmImport(stack = false) })
            SmButton("Add to average", { vm.confirmImport(stack = true) }, kind = SmButtonKind.Primary)
        },
    ) { SmText("Replace the current $side, or add this file to the $side average?", maxLines = 4) }
}

/** The kinds a saved preset can be given: "" (not set), "iem" or "headphone". */
val SAVE_KINDS = listOf("" to "Not set", "iem" to "IEM", "headphone" to "Headphone")

/**
 * Save the current EQ as a preset: a name and what it is for. [onSave] gets the trimmed name and the kind
 * ("" when not set).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SavePresetDialog(onDismiss: () -> Unit, onSave: (name: String, kind: String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("My preset") }
    var kind by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val save = { if (name.isNotBlank()) onSave(name.trim(), kind) }
    MatchDialog(
        title = "Save as preset", onDismiss = onDismiss,
        buttons = {
            SmButton("Cancel", onDismiss)
            SmButton("Save", save, kind = SmButtonKind.Primary, enabled = name.isNotBlank())
        },
    ) {
        // inside the dialog's own content, where the field is composed (the window exists by then)
        LaunchedEffect(Unit) { focus.requestFocus() }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SmLabelled("Name") {
                SmField(
                    name, { name = it }, Modifier.fillMaxWidth(), mono = false, align = TextAlign.Start,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { save() }), onEnter = save,
                    label = "Name", focusRequester = focus,
                )
            }
            SmLabelled("Kind") {
                FlowRow(Modifier.padding(0.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(0.dp)) {
                    SAVE_KINDS.forEach { (key, label) -> SmChip(label, selected = kind == key, onClick = { kind = key }) }
                }
            }
        }
    }
}

/**
 * Profiles: saved fit setups (the bands, the device, the limits, the target curve...). Load one, rename or delete it, or save the
 * current settings as a new one. Shared with Android's settings; the desktop shows it from the Match page's tools card.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfilesDialog(vm: MatchViewModel, onDismiss: () -> Unit) {
    val app by vm.appSettings.collectAsState()
    var name by rememberSaveable { mutableStateOf("") }
    var renaming by remember { mutableStateOf<Long?>(null) }
    var renameText by remember { mutableStateOf("") }
    val profiles = app.profiles
    val tokens = LocalSmTokens.current
    val canSave = name.isNotBlank() && vm.state != null
    val save = { if (canSave) { vm.saveProfile(name.trim()); name = "" } }
    MatchDialog(
        title = "Profiles", onDismiss = onDismiss,
        buttons = { SmButton("Done", onDismiss, kind = SmButtonKind.Primary) },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (profiles.isEmpty()) SmText("No profiles yet. A profile keeps the fit settings and the target curve so you can come back to them.", color = tokens.tx2, maxLines = 4)
            profiles.forEach { p ->
                if (renaming == p.id) {
                    val done = { if (renameText.isNotBlank()) vm.renameProfile(p.id, renameText); renaming = null }
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        SmField(renameText, { renameText = it }, Modifier.weight(1f), mono = false, align = TextAlign.Start, onEnter = done, label = "Profile name")
                        SmButton("Rename", done, kind = SmButtonKind.Primary, enabled = renameText.isNotBlank())
                        SmButton("Cancel", { renaming = null })
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        SmText(p.name, Modifier.weight(1f), maxLines = 2)
                        SmButton("Load", { vm.loadProfile(p); onDismiss() }, enabled = !vm.fitting && vm.state != null)
                        SmButton("Rename", { renaming = p.id; renameText = p.name })
                        SmButton("Delete", { vm.deleteProfile(p.id) }, contentDescription = "Delete ${p.name}")
                    }
                }
            }
            SmLabelled("Save the current settings as") {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    SmField(name, { name = it }, Modifier.weight(1f), mono = false, align = TextAlign.Start, onEnter = save, label = "New profile name")
                    SmButton("Save", save, enabled = canSave)
                }
            }
        }
    }
}
