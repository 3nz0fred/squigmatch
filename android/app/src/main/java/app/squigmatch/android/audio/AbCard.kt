package app.squigmatch.android.audio

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.squigmatch.android.eq.EqBand
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmDropdown
import app.squigmatch.shared.ui.components.SmPane
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmSlider
import app.squigmatch.shared.ui.components.SmSwitchRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens

/**
 * "Listen": A/B the given EQ on a test signal or the user's own file (workspace._build_audio on Windows).
 * [owner] is a stable key for the place the card sits in, so two cards never both show Stop. [bands] and [preamp]
 * (dB, as the EQ would apply it) are re-published to the player whenever they change while this card plays.
 */
@Composable
fun AbCard(
    owner: String,
    bands: List<EqBand>,
    preamp: Double,
    modifier: Modifier = Modifier,
    framed: Boolean = true,
) {
    val context = LocalContext.current
    val ui by AbPlayer.ui.collectAsStateWithLifecycle()
    val mine = ui.owner == owner && ui.playing
    val t = LocalSmTokens.current
    val d = LocalSmDensity.current

    LaunchedEffect(owner, bands, preamp) { AbPlayer.updateEq(owner, bands, preamp) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) AbPlayer.loadFile(context, uri)
    }
    val openFile = { picker.launch(arrayOf("audio/*")) }

    val body: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    SmText("Listen", size = 16.sp, weight = FontWeight.SemiBold)
                    SmText("A/B with test sounds or your music", color = t.tx2, size = d.small, maxLines = 2)
                }
                if (ui.busy) CircularProgressIndicator(Modifier.size(20.dp), color = t.acText, strokeWidth = 2.dp)
                SmButton(
                    text = if (mine) "Stop" else "Play",
                    onClick = { if (mine) AbPlayer.stop() else AbPlayer.play(context, owner, bands, preamp) },
                    kind = SmButtonKind.Primary,
                    icon = if (mine) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    enabled = mine || ui.choice != AbChoice.File || ui.fileName != null,
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmDropdown(
                    value = if (ui.choice == AbChoice.File && ui.fileName != null) ui.fileName!! else ui.choice.label,
                    options = AbChoice.entries,
                    optionLabel = { it.label },
                    onSelect = { c ->
                        if (c == AbChoice.File && ui.fileName == null) openFile() else AbPlayer.setChoice(c)
                    },
                    modifier = Modifier.weight(1f),
                )
                SmButton(
                    text = "File…",
                    onClick = openFile,
                    icon = Icons.Rounded.FolderOpen,
                    contentDescription = "Choose audio file",
                )
            }

            val modes = AbMode.entries
            SmSegmented(
                options = modes.map { it.label },
                selected = modes.indexOf(ui.mode).coerceAtLeast(0),
                onSelect = { AbPlayer.setMode(modes[it]) },
                modifier = Modifier.fillMaxWidth(),
            )
            if (ui.mode == AbMode.Difference) {
                SmText(
                    "Plays only what the EQ changes: the EQ'd signal minus the original. This includes the EQ's phase shift, " +
                        "so it is not silent where the frequency response is flat.",
                    color = t.tx2, size = d.small, maxLines = 5,
                )
            }

            SmSwitchRow(
                label = "Match loudness (K-weighted)",
                hint = "Bypass is played as loud as the EQ'd signal, so louder doesn't win.",
                checked = ui.loudnessMatch,
                onCheckedChange = AbPlayer::setLoudnessMatch,
            )

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SmText("Level", size = d.body)
                SmSlider(
                    value = ui.levelDb, onValueChange = AbPlayer::setLevelDb, valueRange = -40f..0f,
                    modifier = Modifier.weight(1f),
                    contentDescription = "Level",
                )
                SmText("%.0f dB".format(ui.levelDb), size = d.small, mono = true)
            }
            ui.error?.let { SmText(it, color = t.bad, size = d.small, maxLines = 4) }
        }
    }

    if (framed) {
        SmPane(modifier.fillMaxWidth(), contentPadding = 14.dp) { body() }
    } else {
        Box(modifier) { body() }
    }
}
