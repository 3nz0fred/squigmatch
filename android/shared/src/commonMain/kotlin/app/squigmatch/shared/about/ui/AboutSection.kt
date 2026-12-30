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
import app.squigmatch.shared.about.AboutUi
import app.squigmatch.shared.about.AboutViewModel
import app.squigmatch.shared.about.UpdateProgressDto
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
            hint = "New versions and the supported-device list. Nothing is installed by itself.",
        )
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            SmButton(if (ui.checking) "Checking…" else "Check now", { vm.check() }, enabled = !ui.checking && ui.downloading == null)
            if (ui.update != null) SmButton(if (vm.canInstall) "What's new" else "Open release page", { vm.openUpdate() }, kind = if (vm.canInstall) SmButtonKind.Plain else SmButtonKind.Primary)
            ui.message?.let { SmText(it, color = t.tx2, size = 12.sp, maxLines = 4) }
        }
        if (vm.canInstall) InstallRow(vm, ui)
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
        ui.linkError?.let { SmText(it, Modifier.scrolledTo(it), color = t.bad, size = 12.sp, maxLines = 3) }
    }
}

/** About is the last section: when Settings was opened to show this, it is scrolled to. Null: not now. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.scrolledTo(reason: Any?): Modifier {
    val inSight = remember { BringIntoViewRequester() }
    var placed by remember { mutableStateOf(false) }   // before that there is nothing to scroll to
    LaunchedEffect(reason, placed) {
        if (!placed || reason == null) return@LaunchedEffect
        withFrameNanos { }   // and the settings window around it has its size only then
        inSight.bringIntoView()
    }
    return bringIntoViewRequester(inSight).onPlaced { placed = true }
}

/** "45 of 124 MB". */
internal fun megabytes(p: UpdateProgressDto): String {
    fun mb(bytes: Long) = bytes / 1_000_000
    return p.total?.let { "${mb(p.done)} of ${mb(it)} MB" } ?: "${mb(p.done)} MB"
}

/** Download, then restart and update: two separate choices. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstallRow(vm: AboutViewModel, ui: AboutUi) {
    val t = LocalSmTokens.current
    val version = ui.update?.version
    if (version == null && ui.downloading == null && ui.updateError == null) return
    FlowRow(Modifier.scrolledTo(ui.updateError ?: true.takeIf { ui.reveal }).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        when {
            ui.downloading != null -> {
                SmButton("Cancel", vm::cancelDownload, contentDescription = "Cancel the download")
                SmText("Downloading: ${megabytes(ui.downloading)}", color = t.tx2, size = 12.sp)
            }
            ui.ready != null -> {
                SmButton("Restart and update", vm::restartAndUpdate, kind = SmButtonKind.Primary, enabled = !ui.installing)
                SmText("SquigMatch closes, installs ${ui.ready} and opens again.", color = t.tx2, size = 12.sp, maxLines = 3)
            }
            version != null -> SmButton("Download $version", vm::download, kind = SmButtonKind.Primary, enabled = !ui.checking)
        }
        ui.updateError?.let { SmText(it, color = t.bad, size = 12.sp, maxLines = 4) }
    }
}
