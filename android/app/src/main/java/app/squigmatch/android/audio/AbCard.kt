package app.squigmatch.android.audio

import androidx.activity.compose.rememberLauncherForActivityResult
import app.squigmatch.android.ui.StyledSwitch
import app.squigmatch.android.ui.StyledSlider
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.squigmatch.android.eq.EqBand
import app.squigmatch.android.ui.theme.GlassCard
import app.squigmatch.android.ui.theme.buttonSheen
import app.squigmatch.android.ui.theme.glassTint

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
    var menu by remember { mutableStateOf(false) }

    LaunchedEffect(owner, bands, preamp) { AbPlayer.updateEq(owner, bands, preamp) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) AbPlayer.loadFile(context, uri)
    }
    val openFile = { picker.launch(arrayOf("audio/*")) }

    val body: @Composable () -> Unit = {
        Column(Modifier.padding(if (framed) 20.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Listen", style = MaterialTheme.typography.titleLarge)
                    Text("A/B with test sounds or your music", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (ui.busy) CircularProgressIndicator(Modifier.padding(end = 12.dp).size(22.dp), strokeWidth = 2.dp)
                Button(
                    onClick = { if (mine) AbPlayer.stop() else AbPlayer.play(context, owner, bands, preamp) },
                    modifier = Modifier.heightIn(min = 48.dp).buttonSheen(enabled = mine || ui.choice != AbChoice.File || ui.fileName != null),
                    enabled = mine || ui.choice != AbChoice.File || ui.fileName != null,
                ) {
                    Icon(if (mine) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, null, Modifier.size(ButtonDefaults.IconSize))
                    Text(if (mine) "Stop" else "Play", Modifier.padding(start = 6.dp))
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    OutlinedButton(onClick = { menu = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(
                            if (ui.choice == AbChoice.File && ui.fileName != null) ui.fileName!! else ui.choice.label,
                            Modifier.weight(1f), maxLines = 1,
                        )
                        Icon(Icons.Rounded.ArrowDropDown, null)
                    }
                    DropdownMenu(
                        containerColor = glassTint(MenuDefaults.containerColor),
                        expanded = menu, onDismissRequest = { menu = false }) {
                        AbChoice.entries.forEach { c ->
                            DropdownMenuItem(
                                text = { Text(c.label) },
                                onClick = {
                                    menu = false
                                    if (c == AbChoice.File && ui.fileName == null) openFile() else AbPlayer.setChoice(c)
                                },
                            )
                        }
                    }
                }
                TextButton(onClick = openFile) { Text("Choose file…") }
            }

            val modes = AbMode.entries
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                modes.forEachIndexed { i, m ->
                    SegmentedButton(
                        selected = ui.mode == m,
                        onClick = { AbPlayer.setMode(m) },
                        shape = SegmentedButtonDefaults.itemShape(i, modes.size),
                    ) { Text(m.label, maxLines = 1) }
                }
            }
            if (ui.mode == AbMode.Difference) {
                Text(
                    "Plays only what the EQ changes: the EQ'd signal minus the original. This includes the EQ's phase shift, " +
                        "so it is not silent where the frequency response is flat.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Match loudness (K-weighted)", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Bypass is played as loud as the EQ'd signal, so louder doesn't win.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StyledSwitch(checked = ui.loudnessMatch, onCheckedChange = AbPlayer::setLoudnessMatch)
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Level", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(end = 12.dp))
                StyledSlider(
                    value = ui.levelDb, onValueChange = AbPlayer::setLevelDb, valueRange = -40f..0f,
                    modifier = Modifier.weight(1f),
                )
                Text("%.0f dB".format(ui.levelDb), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 12.dp))
            }
            ui.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
    }

    if (framed) {
        GlassCard(
            modifier = modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            container = MaterialTheme.colorScheme.surfaceContainerLow,
        ) { body() }
    } else {
        Box(modifier) { body() }
    }
}
