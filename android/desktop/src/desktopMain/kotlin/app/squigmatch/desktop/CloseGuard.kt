package app.squigmatch.desktop

import androidx.compose.foundation.layout.Arrangement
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
import app.squigmatch.shared.platform.SettingsFiles
import app.squigmatch.shared.settings.SettingsRepository
import app.squigmatch.shared.ui.components.LocalSmInDialog
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmTokens
import java.io.File

/** The last work before quitting, off the window thread: stop the engine, then get every setting onto disk. */
internal fun lastWork(shutDownEngine: () -> Unit, files: SettingsFiles, settings: SettingsRepository) {
    shutDownEngine()
    files.retryFailedSave()
    settings.flush()   // waits for the writer, the retry included
}

/**
 * The installed app's folder, or null for a copy that wasn't installed and so can't update itself. [launcher]: the
 * packaged app's own exe (`jpackage.app-path`).
 */
fun installedFolder(launcher: String?): File? =
    launcher?.let { File(it).absoluteFile.parentFile }?.takeIf { File(it, "unins000.exe").isFile && File(it, "app/SquigMatch.cfg").isFile }

/** What to do with a request to close the window. */
enum class CloseStep { Wait, Close, Stay }

/**
 * [busy] is the running device operation's line; [waited]: the window has been waiting for one; [failed]: it left a
 * problem on screen that the user has to see.
 */
fun closeStep(waited: Boolean, busy: String?, failed: Boolean): CloseStep = when {
    busy != null -> CloseStep.Wait
    waited && failed -> CloseStep.Stay
    else -> CloseStep.Close
}

/**
 * Why the window hasn't closed yet. [overdue]: the device hasn't answered for so long that closing anyway is offered
 * ([backup]: one was saved before writing). [closing]: the app is quitting, and the engine is being given its last wait.
 */
@Composable
fun CloseWaitDialog(
    busy: String,
    onKeepOpen: () -> Unit,
    overdue: Boolean = false,
    backup: Boolean = false,
    closing: Boolean = false,
    /** The change hasn't started: it waits for the device to answer something else. */
    waiting: Boolean = false,
    /** Windows is being asked for administrator permission: its answer can take minutes. */
    permission: Boolean = false,
    onCloseAnyway: () -> Unit = {},
) {
    val t = LocalSmTokens.current
    Dialog(onDismissRequest = { if (!closing) onKeepOpen() }) {
        CompositionLocalProvider(LocalSmInDialog provides true) {
            SmPane(Modifier.widthIn(max = 440.dp).fillMaxWidth(), contentPadding = 18.dp, spacing = 10.dp, opaque = true) {
                SmText(if (closing) "Closing…" else busy, size = 16.sp, weight = FontWeight.SemiBold, maxLines = 4)
                SmText(
                    when {
                        closing && permission -> "Windows may still be asking for permission, so this can take a few minutes."
                        closing -> "If the device is busy, this can take up to 35 seconds."
                        permission -> "SquigMatch will close once Windows has had your answer and the write has finished."
                        else -> "SquigMatch will close as soon as this has finished."
                    },
                    color = t.tx2, size = 12.5.sp, maxLines = 4,
                )
                if (closing) return@SmPane
                if (overdue) SmText(
                    if (waiting) "Closing anyway writes nothing."
                    else if (backup) "Closing anyway may leave the slot partly written. The backup saved before it can be restored next time."
                    else "Closing anyway may leave the change unfinished.",
                    color = t.warn, size = 12.5.sp, maxLines = 4,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    if (overdue) SmButton("Close anyway", onCloseAnyway)
                    SmButton("Keep open", onKeepOpen, kind = SmButtonKind.Primary)
                }
            }
        }
    }
}
