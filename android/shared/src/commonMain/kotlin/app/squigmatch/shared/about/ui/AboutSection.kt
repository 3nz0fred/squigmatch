package app.squigmatch.shared.about.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.onPlaced
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.about.AboutViewModel
import app.squigmatch.shared.device.catalogueLine
import app.squigmatch.shared.ui.components.SmButton
import app.squigmatch.shared.ui.components.SmButtonKind
import app.squigmatch.shared.ui.components.SmSegmented
import app.squigmatch.shared.ui.components.SmSwitchRow
import app.squigmatch.shared.ui.components.SmText
import app.squigmatch.shared.ui.tokens.LocalSmTokens

private val CHANNELS = listOf("stable" to "Stable", "beta" to "Beta")

/** About and updates, as a section of a settings screen. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun AboutSection(vm: AboutViewModel) {
    val ui by vm.ui.collectAsState()
    val saved by vm.settings.settings.collectAsState()
    val t = LocalSmTokens.current
    LaunchedEffect(vm) { vm.load() }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SmText("About & updates", size = 13.5.sp, weight = FontWeight.SemiBold)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            SmText(
                ui.info?.let { "SquigMatch ${it.version} · ${it.licence} licence" } ?: "SquigMatch",
                Modifier.weight(1f), size = 12.5.sp, maxLines = 2,
            )
            SmButton("GitHub", { vm.openProject() }, enabled = ui.info != null, contentDescription = "GitHub project page")
            SmButton("Notices", { vm.openNotices() }, enabled = ui.info != null, contentDescription = "Third-party notices")
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            SmText("Update channel", color = t.tx2, size = 12.5.sp)
            SmSegmented(
                options = CHANNELS.map { it.second },
                selected = CHANNELS.indexOfFirst { it.first == saved.updateChannel }.coerceAtLeast(0),
                onSelect = { vm.setChannel(CHANNELS[it].first) },
            )
        }
        SmSwitchRow(
            "Check for updates on start", saved.checkUpdatesOnStart, vm::setCheckOnStart,
            hint = "New versions and the supported-device list. Nothing is installed.",
        )
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            SmButton(if (ui.checking) "Checking…" else "Check now", { vm.check() }, enabled = !ui.checking)
            if (ui.update != null) SmButton("Open release page", { vm.openUpdate() }, kind = SmButtonKind.Primary)
            ui.message?.let { SmText(it, color = t.tx2, size = 12.sp, maxLines = 4) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val list = ui.catalogue
            SmText(
                when {
                    ui.checkingDevices -> "Supported devices: checking…"
                    list == null -> "Supported devices"
                    else -> "Supported devices: ${catalogueLine(list).removePrefix("Device ").replaceFirstChar { it.lowercase() }}" + (list.error?.let { ". $it" } ?: "")
                },
                Modifier.weight(1f), color = if (list?.error != null) t.bad else t.tx2, size = 12.sp, maxLines = 4,
            )
            SmButton("Check for new devices", { vm.checkDevices() }, icon = Icons.Rounded.Refresh, enabled = !ui.checkingDevices)
        }
        ui.linkError?.let {
            // About is the last section: when Settings was opened to say this, it is scrolled to
            val inSight = remember { BringIntoViewRequester() }
            var placed by remember { mutableStateOf(false) }   // before that there is nothing to scroll to
            LaunchedEffect(it, placed) {
                if (!placed) return@LaunchedEffect
                withFrameNanos { }   // and the settings window around it has its size only then
                inSight.bringIntoView()
            }
            SmText(it, Modifier.bringIntoViewRequester(inSight).onPlaced { placed = true }, color = t.bad, size = 12.sp, maxLines = 3)
        }
    }
}
